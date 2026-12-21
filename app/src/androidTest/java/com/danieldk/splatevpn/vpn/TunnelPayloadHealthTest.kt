package com.danieldk.splatevpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import android.os.Build
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Runs the app's real health check against local TLS responses, without external services. */
class TunnelPayloadHealthTest {
    @Test fun alive204CannotHidePayloadStoppedAfter16KiB() = runBlocking {
        Endpoint(initialBodyBytes = 16_384, declaredBytes = 24_576).use { endpoint ->
            withEndpoint(endpoint) {
                assertFalse("A working 204 must not hide a download stopped after 16 KiB",
                    it.performHealthCheck(timeoutMs = 2_000))
                assertTrue("The health check must exercise a larger download", endpoint.payloadRequests.get() > 0)
            }
        }
    }

    @Test fun normalPayloadKeepsHealthyConnection() = runBlocking {
        Endpoint(initialBodyBytes = 24_576, declaredBytes = 24_576).use { endpoint ->
            withEndpoint(endpoint) {
                assertTrue(it.performHealthCheck(timeoutMs = 2_000))
                assertTrue("Health must be established by downloaded bytes", endpoint.payloadRequests.get() > 0)
            }
        }
    }

    @Test fun forcedChecksAndNewNetworkCannotReuseOldPayloadProof() = runBlocking {
        Endpoint(initialBodyBytes = 24_576, declaredBytes = 24_576).use { endpoint ->
            withEndpoint(endpoint) { status ->
                assertTrue(status.performHealthCheck(timeoutMs = 2_000))
                endpoint.bodyBytes = 16_384
                assertTrue("A successful proof may be reused briefly by routine monitoring",
                    status.performHealthCheck(timeoutMs = 2_000))
                val beforeForced = endpoint.payloadRequests.get()
                val partialBeforeForced = endpoint.partialResponses.get()
                assertFalse("A suspected failure must bypass the cached proof",
                    status.performHealthCheck(timeoutMs = 2_000, forcePayload = true))
                assertTrue("A forced check must request another payload", endpoint.payloadRequests.get() > beforeForced)
                assertTrue("The fixture must send a new partial 16 KiB response",
                    endpoint.partialResponses.get() > partialBeforeForced)
                endpoint.bodyBytes = 24_576
                assertTrue(status.performHealthCheck(timeoutMs = 2_000))
                endpoint.bodyBytes = 16_384
                status.invalidateNetworkChecks()
                val beforeNewNetwork = endpoint.payloadRequests.get()
                assertFalse("A new network/session must get its own payload proof",
                    status.performHealthCheck(timeoutMs = 2_000))
                assertTrue("Network invalidation must request a new payload", endpoint.payloadRequests.get() > beforeNewNetwork)
            }
        }
    }

    @Test fun stalled16KiBDownloadStopsPromptlyWhenHealthCheckIsCancelled() = runBlocking {
        Endpoint(initialBodyBytes = 16_384, declaredBytes = 24_576, stallAfterBody = true).use { endpoint ->
            withEndpoint(endpoint) { status ->
                val pending = async { status.performHealthCheck(timeoutMs = 20_000, forcePayload = true) }
                withTimeout(3_000) { endpoint.payloadStarted.await() }
                val started = System.nanoTime()
                pending.cancelAndJoin()
                assertTrue(pending.isCancelled)
                assertTrue("Cancellation must release the stalled payload check promptly",
                    (System.nanoTime() - started) / 1_000_000 < 1_500)
                assertEquals(-1L, status.rttMs.value)
            }
        }
    }

    @Test fun stalled16KiBDownloadFailsWithinTheHealthCheckBudget() = runBlocking {
        Endpoint(initialBodyBytes = 16_384, declaredBytes = 24_576, stallAfterBody = true).use { endpoint ->
            withEndpoint(endpoint) { status ->
                val started = System.nanoTime()
                assertFalse(status.performHealthCheck(timeoutMs = 2_000, forcePayload = true))
                assertTrue(endpoint.payloadRequests.get() > 0)
                assertTrue("The small response and stalled payload share one overall deadline",
                    (System.nanoTime() - started) / 1_000_000 < 3_000)
            }
        }
    }

    private suspend fun withEndpoint(endpoint: Endpoint, block: suspend (VpnStatusManager) -> Unit) {
        assumeTrue("Global proxy fixtures require an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse("Do not replace an active VPN runtime", SplateVpnService.isServiceActive || LocalProxyAccess.isAvailable)
        // Redirect only this test process's connectivity client. The fixture keeps TLS verification enabled.
        val clientField = TunnelProbe::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
        val previous = clientField.get(null)
        val fixtureClient = endpoint.client.newBuilder().addInterceptor { chain ->
            val small = chain.request().url.encodedPath.endsWith("generate_204")
            chain.proceed(chain.request().newBuilder()
                .url("${endpoint.url}/${if (small) "generate_204" else "payload"}").build())
        }.build()
        val token = LocalProxyAccess.publish(credentials = null, socksPort = endpoint.port, alive = { true })
        val status = VpnStatusManager(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            clientField.set(null, fixtureClient)
            status.setState(VpnState.CONNECTED)
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", endpoint.port))
            val ping = TunnelProbe.measure(proxy, TunnelProbe.PRIMARY_URL, 2_000,
                fallbackUrl = TunnelProbe.FALLBACK_URL, priority = true, client = fixtureClient)
            assertTrue("Local SOCKS/TLS 204 fixture failed: ${endpoint.errors}", ping > 0)
            block(status)
        } finally {
            status.setState(VpnState.DISCONNECTED)
            clientField.set(null, previous)
            LocalProxyAccess.revoke(token)
        }
    }

    private class Endpoint(initialBodyBytes: Int, private val declaredBytes: Int,
        private val stallAfterBody: Boolean = false) : Closeable {
        @Volatile var bodyBytes = initialBodyBytes
        private val certificate = HeldCertificate.Builder().commonName("localhost")
            .addSubjectAlternativeName("127.0.0.1").build()
        private val serverTrust = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        private val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        val port: Int get() = listener.localPort
        val url: String get() = "https://127.0.0.1:$port"
        val payloadRequests = AtomicInteger()
        val partialResponses = AtomicInteger()
        val payloadStarted = CompletableDeferred<Unit>()
        val errors = ConcurrentLinkedQueue<String>()
        init {
            Thread {
                while (!listener.isClosed) {
                    val socket = try { listener.accept() } catch (_: Exception) { break }
                    sockets.add(socket)
                    Thread {
                        try {
                            socket.use {
                                it.soTimeout = 3_000
                                val input = DataInputStream(it.getInputStream())
                                check(input.readUnsignedByte() == 5)
                                val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                                check(methods.any { method -> method.toInt() == 0 })
                                it.getOutputStream().apply { write(byteArrayOf(5, 0)); flush() }
                                check(input.readUnsignedByte() == 5)
                                check(input.readUnsignedByte() == 1)
                                input.readUnsignedByte()
                                when (input.readUnsignedByte()) {
                                    1 -> input.readFully(ByteArray(4))
                                    3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                                    4 -> input.readFully(ByteArray(16))
                                    else -> error("Unsupported SOCKS address")
                                }
                                input.readUnsignedShort()
                                it.getOutputStream().apply {
                                    write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); flush()
                                }
                                val tls = serverTrust.sslContext().socketFactory.createSocket(it, "127.0.0.1", port, false)
                                    as javax.net.ssl.SSLSocket
                                tls.useClientMode = false
                                tls.soTimeout = 3_000
                                tls.startHandshake()
                                val reader = tls.getInputStream().bufferedReader()
                                val request = reader.readLine().orEmpty()
                                while (!reader.readLine().isNullOrEmpty()) { }
                                val small = "/generate_204 " in request
                                if (!small) payloadRequests.incrementAndGet()
                                val output = tls.getOutputStream()
                                output.write(if (small) "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                                    else "HTTP/1.1 206 Partial Content\r\nContent-Length: $declaredBytes\r\nConnection: close\r\n\r\n".toByteArray())
                                if (!small) {
                                    val responseBytes = this@Endpoint.bodyBytes
                                    if (responseBytes < declaredBytes) partialResponses.incrementAndGet()
                                    output.write(ByteArray(responseBytes) { 0x5A })
                                }
                                output.flush()
                                if (!small) {
                                    payloadStarted.complete(Unit)
                                    if (stallAfterBody) tls.getInputStream().read()
                                }
                            }
                        } catch (error: Exception) {
                            errors.add("${error.javaClass.simpleName}: ${error.message}")
                            if (error !is java.net.SocketException && error !is java.io.EOFException &&
                                error !is java.net.SocketTimeoutException) {
                                android.util.Log.e("TunnelPayloadHealthTest", "Local fixture failed", error)
                            }
                        }
                    }.apply { isDaemon = true; start() }
                }
            }.apply { isDaemon = true; start() }
        }
        override fun close() {
            listener.close()
            sockets.forEach { runCatching { it.close() } }
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }
}
