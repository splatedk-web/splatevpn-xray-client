package com.danieldk.splatevpn.data

import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.vpn.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the server-list Real Delay path through the bundled Xray and local verified TLS. */
class ServerRealDelayPayloadTest {
    @Test fun cutoffRevokesGoodRealDelayInsteadOfPublishing204Latency() = runBlocking {
        Endpoint().use { endpoint ->
            withProbes(endpoint) { probes, node, database ->
                assertTrue("The fixture must initially pass normal Real Delay", probes.testRealDelay(node, timeoutMs = 3_000) > 0)
                assertTrue(probes.hasFreshTunnelProof(node))
                val control = node.copy(id = "payload-control", name = "Recent local control")
                database.serverDao().insertServer(control)
                assertTrue(probes.testRealDelay(control, timeoutMs = 3_000) > 0)
                endpoint.bodyBytes = 16_384

                assertEquals("A 204-only path must not publish a working server latency", -1L,
                    probes.testRealDelay(node, timeoutMs = 3_000))
                assertEquals(-1L, database.serverDao().getServerById(node.id)?.ping)
                assertFalse("The previous positive proof must be revoked", probes.hasFreshTunnelProof(node))
                assertTrue("Probe the bytes, not just the 204", endpoint.payloadRequests.get() > 0)
                assertTrue("The small HTTP check must still succeed", endpoint.smallRequests.get() >= 2)
            }
        }
    }

    @Test fun healthyRealDelayChecksPayloadWithoutCountingItsDownloadTimeAsRtt() = runBlocking {
        Endpoint().use { endpoint ->
            endpoint.payloadDelayMs = 450
            withProbes(endpoint) { probes, node, database ->
                val started = android.os.SystemClock.elapsedRealtime()
                val measured = probes.testRealDelay(node, timeoutMs = 3_000)
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                assertTrue("A normal download must pass", measured > 0)
                assertTrue("The payload delay must not inflate the shown RTT", elapsed - measured >= 400)
                assertEquals(measured, database.serverDao().getServerById(node.id)?.ping)
                assertTrue(probes.hasFreshTunnelProof(node))
                assertTrue("A positive Real Delay must include actual payload proof", endpoint.payloadRequests.get() > 0)
            }
        }
    }

    @Test fun slow204DoesNotStarvePayloadCheckBudget() = runBlocking {
        Endpoint().use { endpoint ->
            endpoint.smallDelayMs = 1_000
            endpoint.payloadDelayMs = 900
            withProbes(endpoint) { probes, node, database ->
                val measured = probes.testRealDelay(node, timeoutMs = 1_500)
                assertTrue("Payload verification must retain its own budget after a slow 204", measured >= 900L)
                assertEquals(measured, database.serverDao().getServerById(node.id)?.ping)
                assertTrue(probes.hasFreshTunnelProof(node))
            }
        }
    }

    private suspend fun withProbes(
        endpoint: Endpoint,
        block: suspend (ServerProbeRepository, ServerNode, AppDatabase) -> Unit
    ) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "real-delay-payload-${UUID.randomUUID()}").apply { mkdirs() }
        val preferences = mutableSetOf<String>()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) =
                (directory.name + "-" + name).let { preferences += it; app.getSharedPreferences(it, mode) }
        }
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val status = VpnStatusManager(context)
        val core = XrayCoreManager(context, AppLogManager(context), status, LiveConnectionTracker(), testHealthAdvisor(context, status))
        val settings = SettingsManager(context).apply { setChecksWifiOnly(false) }
        val probes = ServerProbeRepository(context, database.serverDao(), settings,
            javax.inject.Provider { status }, XrayConfigGenerator(), javax.inject.Provider { core }, PhysicalFailureEvidence(context, settings))
        val node = requireNotNull(LinkParser.parse("socks5://127.0.0.1:${endpoint.port}"))
            .copy(id = "payload-fixture", name = "Local payload fixture")
        val clientField = TunnelProbe::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
        val previousClient = clientField.get(null)
        val fixtureClient = endpoint.client.newBuilder().addInterceptor { chain ->
            val small = chain.request().url.encodedPath.endsWith("generate_204")
            chain.proceed(chain.request().newBuilder()
                .url("https://127.0.0.1:${endpoint.port}/${if (small) "generate_204" else "payload"}").build())
        }.build()
        try {
            database.serverDao().insertServer(node)
            clientField.set(null, fixtureClient)
            block(probes, node, database)
        } finally {
            clientField.set(null, previousClient)
            fixtureClient.connectionPool.evictAll()
            fixtureClient.dispatcher.executorService.shutdownNow()
            core.stopCore()
            database.close()
            preferences.forEach(app::deleteSharedPreferences)
            directory.deleteRecursively()
        }
    }

    private class Endpoint : Closeable {
        @Volatile var bodyBytes = 24_576
        @Volatile var smallDelayMs = 0L
        @Volatile var payloadDelayMs = 0L
        val payloadRequests = AtomicInteger()
        val smallRequests = AtomicInteger()
        private val certificate = HeldCertificate.Builder().commonName("localhost")
            .addSubjectAlternativeName("127.0.0.1").build()
        private val serverTrust = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        private val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        val port: Int get() = listener.localPort
        init {
            Thread {
                while (!listener.isClosed) {
                    val socket = try { listener.accept() } catch (_: Exception) { break }
                    sockets.add(socket)
                    Thread {
                        try {
                            socket.use {
                                it.soTimeout = 5_000
                                val input = DataInputStream(it.getInputStream())
                                val output = it.getOutputStream()
                                check(input.readUnsignedByte() == 5)
                                val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                                check(methods.any { method -> method.toInt() == 0 })
                                output.write(byteArrayOf(5, 0)); output.flush()
                                check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 1)
                                input.readUnsignedByte()
                                when (input.readUnsignedByte()) {
                                    1 -> input.readFully(ByteArray(4))
                                    3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                                    4 -> input.readFully(ByteArray(16))
                                    else -> error("Unsupported SOCKS address")
                                }
                                input.readUnsignedShort()
                                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); output.flush()
                                val tls = serverTrust.sslContext().socketFactory.createSocket(it, "127.0.0.1", port, false)
                                    as javax.net.ssl.SSLSocket
                                tls.useClientMode = false
                                tls.soTimeout = 5_000
                                tls.startHandshake()
                                val reader = tls.getInputStream().bufferedReader()
                                val request = reader.readLine().orEmpty()
                                while (!reader.readLine().isNullOrEmpty()) { }
                                val small = "/generate_204 " in request
                                if (small) smallRequests.incrementAndGet() else payloadRequests.incrementAndGet()
                                if (small && smallDelayMs > 0) Thread.sleep(smallDelayMs)
                                if (!small && payloadDelayMs > 0) Thread.sleep(payloadDelayMs)
                                tls.getOutputStream().apply {
                                    write(if (small) "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                                        else "HTTP/1.1 206 Partial Content\r\nContent-Length: 24576\r\nConnection: close\r\n\r\n".toByteArray())
                                    if (!small) write(ByteArray(bodyBytes) { 0x5A })
                                    flush()
                                }
                            }
                        } catch (_: Exception) { }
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
