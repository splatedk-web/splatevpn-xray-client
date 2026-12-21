package com.danieldk.splatevpn.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun InputStream.readLimited(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit + 1 - result.size()))
        if (count < 0) break
        require(result.size() + count <= limit) { "Response exceeds size limit" }
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}

class SubscriptionHttpException(val status: Int) : IOException("HTTP $status")
class SubscriptionDowngradeException : IOException("HTTPS subscription cannot redirect to HTTP")

/** Fully consumed response: no open socket can escape the cancellation boundary. */
data class SubscriptionResponse(val code: Int, val content: String, val headers: okhttp3.Headers) {
    // Scope decoded text to one response, including retries with a different source.
    internal val decodedContent by lazy {
        require(content.length <= SubscriptionTransport.MAX_BYTES) { "Subscription exceeds 8 MB" }
        LinkParser.decodeSubscriptionContent(content)
    }
    val isSuccessful get() = code in 200..299
    val message get() = "HTTP $code"
    fun header(name: String): String? = headers[name]
}

@Singleton
class SubscriptionTransport internal constructor(baseClient: OkHttpClient) {
    @Inject constructor() : this(com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient)
    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_NODES = LinkParser.MAX_SUBSCRIPTION_NODES
    }
    private val client = baseClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .addNetworkInterceptor { chain ->
            if (chain.call().request().url.isHttps && !chain.request().url.isHttps) throw SubscriptionDowngradeException()
            val request = chain.request()
            val identity = request.tag(SubscriptionIdentityRedirectState::class.java)
            chain.proceed(identity?.apply(request) ?: request)
        }.build()

    private val tunnelClient get() = com.danieldk.splatevpn.vpn.LocalProxyAccess.socksClient(client)

    suspend fun fetch(url: String, userAgent: String, viaVpn: Boolean = false): SubscriptionResponse =
        fetch(url, userAgent, viaVpn, null)

    suspend fun fetch(url: String, userAgent: String, viaVpn: Boolean, identity: SubscriptionRequestIdentity?): SubscriptionResponse =
        fetch(url, userAgent, if (viaVpn) tunnelClient else client, identity)

    internal suspend fun fetchViaProxy(url: String, userAgent: String, proxy: ChainFrontOutbound.LocalSocks,
        identity: SubscriptionRequestIdentity? = null): SubscriptionResponse =
        fetch(url, userAgent, subscriptionSocksClient(client, proxy), identity)

    private suspend fun fetch(url: String, userAgent: String, route: OkHttpClient,
        identity: SubscriptionRequestIdentity?): SubscriptionResponse = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("User-Agent", userAgent)
            .tag(SubscriptionIdentityRedirectState::class.java, identity?.redirectStateFor(url)).build()
        val call = route.newAsyncCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        val body = requireNotNull(it.body) { "Empty subscription response" }
                        require(body.contentLength() <= MAX_BYTES) { "Subscription exceeds 8 MB" }
                        // A denial remains terminal even if its response body is truncated or stalls.
                        SubscriptionResponse(it.code, "", it.headers).checkHwidAccess()
                        val content = try {
                            body.byteStream().use { stream -> stream.readLimited(MAX_BYTES) }
                        } catch (error: IOException) {
                            if (!it.isSuccessful) throw SubscriptionHttpException(it.code).apply { initCause(error) }
                            throw error
                        }
                        val mergedHeaders = okhttp3.Headers.Builder().apply {
                            val seen = hashSetOf<String>()
                            var current: Response? = it
                            while (current != null) {
                                val currentNames = hashSetOf<String>()
                                for (i in 0 until current.headers.size) {
                                    val name = current.headers.name(i)
                                    val key = name.lowercase()
                                    if (key !in seen) {
                                        add(name, current.headers.value(i))
                                        currentNames.add(key)
                                    }
                                }
                                seen.addAll(currentNames)
                                current = current.priorResponse
                            }
                        }.build()
                        SubscriptionResponse(it.code, content.toString(Charsets.UTF_8), mergedHeaders)
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Exception) { if (continuation.isActive) continuation.resumeWithException(error) }
            }
        })
    }
}
