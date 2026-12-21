package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import javax.inject.Provider

/** Requires an already activated worker on the disposable emulator; never starts pairing. */
class SubscriptionIgareckRuntimeTest {
    private fun requireEmulator() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Native worker fixtures are restricted to an emulator" }
    }

    @Test fun activateUsbWorkerOnEmulator() = runBlocking {
        requireEmulator()
        assertTrue("The built-in native module must be packaged", IgareckRuntime.isSupported)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        IgareckRuntime.reattach(app)
        val retained = withTimeoutOrNull(1_500L) {
            while (!IgareckRuntime.status(app).activated) delay(100)
            true
        }
        if (retained == true) return@runBlocking
        IgareckRuntime.activate(app, IgareckRuntime.ActivationAction.USB)
        // Parent executes the app's one-use content://...usb/start script as emulator shell.
        withTimeout(45_000L) {
            while (!IgareckRuntime.status(app).awaitingUsb) delay(100)
            InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                putString("networkqa_usb", "ready")
            })
            while (!IgareckRuntime.status(app).activated) delay(100)
        }
        assertTrue(IgareckRuntime.status(app).activated)
    }

    private fun fixture(test: suspend (Context, SettingsManager, IgareckController, SubscriptionAntiDpi) -> Unit) = runBlocking {
        requireEmulator()
        assumeTrue("Built-in Anti-DPI is required", IgareckRuntime.isSupported)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        IgareckRuntime.reattach(app)
        withTimeout(1_500L) { while (!IgareckRuntime.status(app).activated) delay(100) }
        assertTrue("Activate the network worker on the disposable emulator first", IgareckRuntime.status(app).activated)
        val prefix = "subscription-native-${UUID.randomUUID()}"
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$prefix-$key", mode)
        }
        val settings = SettingsManager(context)
        settings.setChainProxyConfig(ChainProxyConfig(mode = ChainProxyMode.IGARECK))
        val servers = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val controller = IgareckController(context, settings, servers)
        val status = IgareckRuntime.status(context)
        android.util.Log.i("SplateRuntimeQA", "engine=" + (status.activeEngine ?: controller.effectiveEngine()) +
            " missingEthernet=" + status.adbEthernetUnavailable + " wired=" + status.hasPhysicalEth)
        test(context, settings, controller, SubscriptionAntiDpi(context, settings, Provider { controller }))
    }

    @Test fun temporaryNativeStrategyCarriesLargePayloadAndStops() = fixture { context, _, _, antiDpi ->
        assumeTrue("This fixture owns only a previously stopped strategy", !IgareckRuntime.status(context).anyRunning)
        ServerSocket(0).use { server ->
            val payload = "n".repeat(65_536)
            val worker = Thread {
                try { server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    val input = socket.getInputStream().bufferedReader()
                    while (!input.readLine().isNullOrEmpty()) { }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: ${payload.length}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(payload.toByteArray()); flush()
                    }
                } } catch (error: java.io.IOException) { if (!server.isClosed) throw error }
            }.apply { isDaemon = true; start() }
            var proxyPort = 0
            val response = antiDpi.withProxy { proxy ->
                proxyPort = proxy.port
                SubscriptionTransport().fetchViaProxy("http://127.0.0.1:${server.localPort}/fixture", "Splate-runtime-fixture", proxy)
            }
            assertEquals(payload, response.content)
            assertFalse("The temporary strategy must be stopped", IgareckRuntime.status(context).anyRunning)
            assertFalse("The temporary SOCKS listener must be closed", canConnect(proxyPort))
            assertTrue("Activation must remain available", IgareckRuntime.status(context).activated)
            worker.join(1_000)
        }
    }

    @Test fun cancellingNativeBorrowStopsOnlyTemporaryStrategy() = fixture { context, _, _, antiDpi ->
        assumeTrue(!IgareckRuntime.status(context).anyRunning)
        val started = CompletableDeferred<Int>()
        val proxyPort = kotlinx.coroutines.coroutineScope {
            val borrow = async { antiDpi.withProxy { started.complete(it.port); awaitCancellation() } }
            val port = withTimeout(20_000) { started.await() }
            borrow.cancelAndJoin()
            assertTrue(borrow.isCancelled)
            port
        }
        assertFalse(IgareckRuntime.status(context).anyRunning)
        assertFalse("Cancellation must close the temporary SOCKS listener", canConnect(proxyPort))
        assertTrue(IgareckRuntime.status(context).activated)
    }

    @Test fun existingNativeStrategyIsBorrowedWithoutRestartOrStop() = fixture { context, settings, controller, antiDpi ->
        assumeTrue(!IgareckRuntime.status(context).anyRunning)
        val engine = controller.effectiveEngine()
        val profile = controller.profileFor(controller.tuningNetwork(), engine)
        var ownedRequest: Long? = null
        try {
            when (engine) {
                HybridBypassEngine.SOCKET_ZERO_ROOT -> IgareckRuntime.socketApply(profile)
                HybridBypassEngine.ADB_NFQWS2 -> IgareckRuntime.apply(context, profile, timeoutMs = 12_000, onStart = { ownedRequest = it })
                HybridBypassEngine.ROOT_NFQWS2 -> IgareckRuntime.rootApply(context, profile)
                HybridBypassEngine.AUTO -> error("Expected a resolved engine")
            }
            val before = IgareckRuntime.status(context)
            val sharedSocket = SocketDesyncRuntime.runningInstance()
            antiDpi.withProxy {
                assertTrue("Expected live ephemeral port", it.port in 1024..65535)
                assertEquals(before.activePort, it.port)
            }
            val after = IgareckRuntime.status(context)
            assertEquals(engine, after.activeEngine)
            assertEquals(before.startRequest, after.startRequest)
            assertEquals(before.effectiveProfile, after.effectiveProfile)
            assertSame(sharedSocket, SocketDesyncRuntime.runningInstance())
            settings.setChainProxyConfig(ChainProxyConfig())
        } finally {
            if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) IgareckRuntime.socketStop()
            if (engine == HybridBypassEngine.ROOT_NFQWS2) IgareckRuntime.rootStop(context)
            if (IgareckRuntime.status(context).startRequest == ownedRequest) {
                IgareckRuntime.stopAdbAndWait(context)
                withTimeout(4_000L) {
                    while (IgareckRuntime.status(context).let { it.startRequest == ownedRequest && it.running }) delay(100)
                }
            }
        }
    }

    private fun canConnect(port: Int): Boolean =
        runCatching { Socket("127.0.0.1", port).use { it.isConnected } }.getOrDefault(false)
}
