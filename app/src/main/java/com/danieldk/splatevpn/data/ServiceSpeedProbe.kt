package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LocalProxyAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.TimeUnit

data class ServiceSpeedResult(
    val serviceId: String,
    val title: String,
    val reachable: Boolean,
    val ttfbMs: Long? = null,
    val speedMbps: Double? = null,
    val detail: String = "",
    val viaVpn: Boolean = false
)

/**
 * Measures real Time-To-First-Byte (TTFB) and chunk download bitrate for YouTube, Telegram,
 * OpenAI, and Cloudflare CDN through the active VPN tunnel (or directly when VPN is off).
 */
object ServiceSpeedProbe {

    private val baseClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    suspend fun measureAll(useVpnIfActive: Boolean = true): List<ServiceSpeedResult> = withContext(Dispatchers.IO) {
        val tunnelClient = if (useVpnIfActive && LocalProxyAccess.isAvailable) {
            runCatching { LocalProxyAccess.socksClient(baseClient) }.getOrNull()
        } else null
        val viaVpn = tunnelClient != null
        val client = tunnelClient ?: baseClient
        coroutineScope {
            val yt = async { measureTtfb(client, "youtube", "YouTube", "https://www.youtube.com/generate_204", viaVpn) }
            val tg = async { measureTtfb(client, "telegram", "Telegram Web", "https://web.telegram.org/", viaVpn) }
            val ai = async { measureTtfb(client, "openai", "OpenAI API", "https://api.openai.com/v1/models", viaVpn) }
            val cdn = async { measureThroughput(client, "cdn", "Cloudflare CDN (1 MB)", "https://speed.cloudflare.com/__down?bytes=1000000", viaVpn) }
            listOf(yt.await(), tg.await(), ai.await(), cdn.await())
        }
    }

    private fun shortError(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "timeout"
        is java.net.UnknownHostException -> "dns error"
        is javax.net.ssl.SSLException -> "tls error"
        is java.net.ConnectException -> "refused"
        else -> "error"
    }

    private fun measureTtfb(client: OkHttpClient, id: String, title: String, url: String, viaVpn: Boolean): ServiceSpeedResult {
        val start = android.os.SystemClock.elapsedRealtime()
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0")
                .build()
            client.newCall(req).execute().use { resp ->
                val ttfb = (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
                // OpenAI returns 401 without auth key, which still proves clean reachability without geo-block 403
                val ok = resp.code in 200..399 || resp.code == 401
                ServiceSpeedResult(
                    serviceId = id,
                    title = title,
                    reachable = ok,
                    ttfbMs = ttfb,
                    detail = "HTTP ${resp.code}",
                    viaVpn = viaVpn
                )
            }
        } catch (e: Exception) {
            ServiceSpeedResult(id, title, reachable = false, detail = shortError(e), viaVpn = viaVpn)
        }
    }

    private fun measureThroughput(client: OkHttpClient, id: String, title: String, url: String, viaVpn: Boolean): ServiceSpeedResult {
        val start = android.os.SystemClock.elapsedRealtime()
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                val ttfb = (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
                if (!resp.isSuccessful) return ServiceSpeedResult(id, title, false, ttfb, detail = "HTTP ${resp.code}", viaVpn = viaVpn)
                val body = resp.body ?: return ServiceSpeedResult(id, title, false, ttfb, detail = "empty", viaVpn = viaVpn)
                val dlStart = System.nanoTime()
                var totalBytes = 0L
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { stream ->
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        totalBytes += n
                    }
                }
                if (totalBytes != 1_000_000L) return ServiceSpeedResult(id, title, false, ttfb, detail = "$totalBytes/1000000 B", viaVpn = viaVpn)
                val elapsedSec = (System.nanoTime() - dlStart).coerceAtLeast(1) / 1_000_000_000.0
                val mbps = (totalBytes * 8.0) / (elapsedSec * 1_000_000.0)
                ServiceSpeedResult(
                    serviceId = id,
                    title = title,
                    reachable = resp.isSuccessful && totalBytes > 0,
                    ttfbMs = ttfb,
                    speedMbps = mbps,
                    detail = String.format(java.util.Locale.US, "%.1f Mbps", mbps),
                    viaVpn = viaVpn
                )
            }
        } catch (e: Exception) {
            ServiceSpeedResult(id, title, reachable = false, detail = shortError(e), viaVpn = viaVpn)
        }
    }
}
