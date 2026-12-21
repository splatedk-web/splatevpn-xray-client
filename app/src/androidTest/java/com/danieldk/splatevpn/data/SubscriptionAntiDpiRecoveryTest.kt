package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import javax.net.ssl.SSLSocket

class SubscriptionAntiDpiRecoveryTest {
    private fun fixture(test: suspend (AppDatabase, SettingsManager, AutoBackupManager, Context) -> Unit) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "subscription-antidpi-${UUID.randomUUID()}"
        val directory = File(app.cacheDir, name).apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            test(db, SettingsManager(context), AutoBackupManager(context, db.serverDao(), db.subscriptionDao(), AppLogManager(context), db), context)
        } finally {
            db.close()
            directory.deleteRecursively()
        }
    }

    /** A local SOCKS fixture serves a subscription for an unreachable direct endpoint. */
    private class AntiDpiProxy(
        private val content: String = "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#Recovered",
        private val tls: HandshakeCertificates? = null
    ) : Closeable {
        private val listener = ServerSocket(0)
        val port get() = listener.localPort
        @Volatile var requests = 0
        @Volatile var failure: Throwable? = null
        @Volatile var receivedHwid = false
        private val worker = Thread {
            try {
                listener.accept().use { socket ->
                    socket.soTimeout = 8_000
                    val input = DataInputStream(socket.getInputStream())
                    val output = socket.getOutputStream()
                    check(input.readUnsignedByte() == 5)
                    val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                    check(methods.contains(0))
                    output.write(byteArrayOf(5, 0)); output.flush()
                    check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 1)
                    input.readUnsignedByte()
                    when (input.readUnsignedByte()) {
                        1 -> input.readFully(ByteArray(4))
                        3 -> input.readFully(ByteArray(input.readUnsignedByte()))
                        4 -> input.readFully(ByteArray(16))
                        else -> error("Invalid SOCKS address")
                    }
                    input.readUnsignedShort()
                    output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 1)); output.flush()
                    val http = tls?.sslSocketFactory()?.createSocket(socket, "127.0.0.1", socket.port, true)?.let {
                        (it as SSLSocket).apply { useClientMode = false; startHandshake() }
                    } ?: socket
                    val reader = http.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                        if (line.startsWith("x-hwid:", ignoreCase = true) && line.substringAfter(':').isNotBlank()) receivedHwid = true
                    }
                    requests++
                    val body = content.toByteArray()
                    http.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body); flush()
                    }
                    if (http !== socket) http.close()
                }
            } catch (error: Throwable) {
                if (!listener.isClosed) failure = error
            }
        }.apply { isDaemon = true; start() }

        override fun close() { listener.close(); worker.join(1_000) }
    }

    private class DirectSource(private val cutoff: Boolean) : Closeable {
        private val listener = ServerSocket(0)
        val url get() = "http://127.0.0.1:${listener.localPort}/fixture"
        private val worker = Thread {
            try {
                listener.accept().use { socket ->
                    socket.soTimeout = 8_000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    val node = "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#Direct"
                    val body = if (cutoff) "x".repeat(32_768).toByteArray() else node.toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body, 0, if (cutoff) 16_384 else body.size); flush()
                    }
                }
            } catch (error: java.io.IOException) { if (!listener.isClosed) throw error }
        }.apply { isDaemon = true; start() }
        override fun close() { listener.close(); worker.join(1_000) }
    }

    @Test fun configuredAntiDpiRecoversSubscriptionWhenVpnIsOff() = fixture { db, settings, vault, _ ->
        AntiDpiProxy().use { proxy ->
            val unreachablePort = ServerSocket(0).use { it.localPort }
            val source = "http://127.0.0.1:$unreachablePort/private-fixture"
            settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
            settings.setSourceDownloadsViaVpn(false)
            settings.setSubscriptionHwidEnabled(source, true)
            db.subscriptionDao().insertSubscription(SubscriptionEntity("source", "Fixture", source))
            val repository = SubscriptionRepository(db.serverDao(), db.subscriptionDao(), settings, vault, db, SubscriptionTransport())

            val result = repository.updateSubscription("source")

            assertTrue("Configured Anti-DPI must carry the subscription without an active VPN; ${result.exceptionOrNull()?.javaClass?.simpleName}", result.isSuccess)
            assertEquals(1, result.getOrThrow())
            assertEquals(listOf("Recovered"), db.serverDao().getServersBySubIdSync("source").map { it.name })
            assertEquals(1, proxy.requests)
            assertFalse("Anti-DPI must not weaken the HTTPS-only HWID policy", proxy.receivedHwid)
            assertEquals(null, proxy.failure)
        }
    }

    @Test fun truncated16KiBDownloadRecoversThroughConfiguredAntiDpi() = fixture { db, settings, vault, _ ->
        DirectSource(cutoff = true).use { direct ->
            AntiDpiProxy().use { proxy ->
                settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
                db.subscriptionDao().insertSubscription(SubscriptionEntity("source", "Fixture", direct.url))
                val repository = SubscriptionRepository(db.serverDao(), db.subscriptionDao(), settings, vault, db, SubscriptionTransport())
                assertEquals(1, repository.updateSubscription("source").getOrThrow())
                assertEquals(listOf("Recovered"), db.serverDao().getServersBySubIdSync("source").map { it.name })
                assertEquals(1, proxy.requests)
                assertEquals(null, proxy.failure)
            }
        }
    }

    @Test fun normalDownloadDoesNotNeedToStartOrContactAntiDpi() = fixture { db, settings, vault, _ ->
        DirectSource(cutoff = false).use { direct ->
            AntiDpiProxy().use { proxy ->
                settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
                db.subscriptionDao().insertSubscription(SubscriptionEntity("source", "Fixture", direct.url))
                val repository = SubscriptionRepository(db.serverDao(), db.subscriptionDao(), settings, vault, db, SubscriptionTransport())
                assertEquals(1, repository.updateSubscription("source").getOrThrow())
                assertEquals(listOf("Direct"), db.serverDao().getServersBySubIdSync("source").map { it.name })
                assertEquals(0, proxy.requests)
                assertEquals(null, proxy.failure)
            }
        }
    }

    @Test fun torBridgeSubscriptionUsesTheSameAntiDpiRecoveryWithValidHttps() = fixture { _, settings, _, context ->
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val transport = SubscriptionTransport(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build())
        val bridge = "192.0.2.1:9001 0123456789ABCDEF0123456789ABCDEF01234567"
        AntiDpiProxy(bridge, serverTls).use { proxy ->
            val unreachablePort = ServerSocket(0).use { it.localPort }
            val source = "https://127.0.0.1:$unreachablePort/bridge-fixture"
            settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
            // Prevent a disposable fixture from downloading the real default public bridge list.
            File(context.noBackupFilesDir, "tor-settings.json").writeText(com.google.gson.Gson().toJson(
                TorSettings(defaultBridgeSubscriptionInitialized = true)))
            val repository = TorRepository(context, transport)

            assertEquals(1, repository.updateSubscription(source).getOrThrow())
            assertEquals(listOf(bridge), repository.current().bridges)
            assertEquals(listOf(bridge), repository.current().bridgeSubscriptions.single().bridges)
            assertEquals(1, proxy.requests)
            assertEquals(null, proxy.failure)
        }
    }

    @Test fun httpsAntiDpiRecoveryPreservesOptedInHwid() = fixture { db, settings, vault, _ ->
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val transport = SubscriptionTransport(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build())
        AntiDpiProxy(tls = serverTls).use { proxy ->
            val unreachablePort = ServerSocket(0).use { it.localPort }
            val source = "https://127.0.0.1:$unreachablePort/private-fixture"
            settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
            settings.setSubscriptionHwidEnabled(source, true)
            db.subscriptionDao().insertSubscription(SubscriptionEntity("source", "Fixture", source))
            val repository = SubscriptionRepository(db.serverDao(), db.subscriptionDao(), settings, vault, db, transport)
            assertEquals(1, repository.updateSubscription("source").getOrThrow())
            assertTrue("HTTPS source must retain its opted-in identity through Anti-DPI", proxy.receivedHwid)
            assertEquals(null, proxy.failure)
        }
    }

    @Test fun antiDpiCannotBypassAnUntrustedHttpsCertificate() = fixture { db, settings, vault, _ ->
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        AntiDpiProxy(tls = serverTls).use { proxy ->
            val unreachablePort = ServerSocket(0).use { it.localPort }
            val source = "https://127.0.0.1:$unreachablePort/private-fixture"
            settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS, socksPort = proxy.port))
            db.subscriptionDao().insertSubscription(SubscriptionEntity("source", "Fixture", source))
            val repository = SubscriptionRepository(db.serverDao(), db.subscriptionDao(), settings, vault, db, SubscriptionTransport())
            assertTrue(repository.updateSubscription("source").isFailure)
            assertEquals("TLS certificate error", db.subscriptionDao().getSubscriptionById("source")!!.lastError)
            assertTrue(db.serverDao().getServersBySubIdSync("source").isEmpty())
            assertEquals(0, proxy.requests)
        }
    }
}
