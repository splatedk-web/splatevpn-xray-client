package com.danieldk.splatevpn.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

class AdbPlatformTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val platform = Class.forName("com.igareck.antidpi.AdbPlatformDiscovery")
    private fun call(name: String, vararg args: Pair<Class<*>, Any>) =
        platform.getDeclaredMethod(name, *args.map { it.first }.toTypedArray()).apply { isAccessible = true }
            .invoke(null, *args.map { it.second }.toTypedArray())

    @Test fun tvLocalAdbWaitsForPermissionPastFifteenSecondsAndCancelsCleanly() = runBlocking {
        // Only a disposable emulator, never the system ADB listener. The local fixture
        // requests authorization but never grants it or starts a worker.
        org.junit.Assume.assumeTrue(Build.MODEL.contains("sdk", ignoreCase = true) ||
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val initial = IgareckRuntime.status(context)
        check(!initial.activated && !initial.activationBusy)
        val protocol = Class.forName("io.github.muntashirakon.adb.AdbProtocol")
        val challenge = protocol.getDeclaredMethod("generateAuth", Int::class.javaPrimitiveType, ByteArray::class.java)
            .apply { isAccessible = true }.invoke(null, 1, ByteArray(20)) as ByteArray
        val parse = Class.forName("io.github.muntashirakon.adb.AdbProtocol\$Message")
            .getDeclaredMethod("parse", java.io.InputStream::class.java, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType).apply { isAccessible = true }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 10000
            val activation = launch(Dispatchers.IO) { IgareckRuntime.activatePlainAdb(context, server.localPort) }
            try {
                server.accept().use { peer ->
                    peer.soTimeout = 5000
                    fun consume() { parse.invoke(null, peer.getInputStream(), 0x01000001, 1024 * 1024) }
                    consume()
                    repeat(2) {
                        peer.getOutputStream().write(challenge)
                        consume()
                    }
                    delay(16_000)
                    val waiting = IgareckRuntime.status(context)
                    assertTrue(activation.isActive)
                    assertTrue(waiting.activationBusy)
                    assertEquals("authorization", waiting.plainAdbStage)
                    assertFalse(waiting.awaitingUsb)
                    assertFalse(waiting.activationDetail.contains("USB"))
                    withTimeout(3000) { activation.cancelAndJoin() }
                }
            } finally {
                activation.cancelAndJoin()
            }
            val after = IgareckRuntime.status(context)
            assertFalse(after.activationBusy)
            assertFalse(after.awaitingUsb)
            assertFalse(after.activated)
            assertEquals("", after.plainAdbStage)
        }
    }

    @Test fun localOnlyAndPickerAvailability() {
        val available = call("isAvailable")
        assertEquals(Build.VERSION.SDK_INT >= 37, available)
        @Suppress("DEPRECATION")
        fun own(host: String): Boolean {
            val answer = NsdServiceInfo().apply { setHost(InetAddress.getByName(host)); port = 45678 }
            return call("isOwnService", Context::class.java to context, NsdServiceInfo::class.java to answer) as Boolean
        }
        assertTrue(own("127.0.0.1"))
        assertTrue(own("::1"))
        assertFalse(own("192.0.2.120"))
        assertFalse(own("2001:db8::12"))
        val local = call("wifiAddresses", Context::class.java to context) as List<*>
        local.filterIsInstance<InetAddress>().forEach { assertTrue(own(requireNotNull(it.hostAddress))) }
    }

    @Test fun approvedDiscoveryStartsAndStopsOnAndroid17() {
        if (Build.VERSION.SDK_INT < 37) return
        val manager = requireNotNull(context.getSystemService(NsdManager::class.java))
        val started = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        var error: Int? = null
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = started.countDown()
            override fun onDiscoveryStopped(type: String) = stopped.countDown()
            override fun onStartDiscoveryFailed(type: String, code: Int) { error = code; started.countDown() }
            override fun onStopDiscoveryFailed(type: String, code: Int) { error = code; stopped.countDown() }
            override fun onServiceFound(service: NsdServiceInfo) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
        }
        call("discoverApproved", NsdManager::class.java to manager,
            Executor::class.java to context.mainExecutor, NsdManager.DiscoveryListener::class.java to listener)
        try {
            assertTrue("NSD start timed out", started.await(5, TimeUnit.SECONDS))
            assertNull("NSD start error", error)
        } finally {
            if (error == null) manager.stopServiceDiscovery(listener)
        }
        assertTrue("NSD stop timed out", stopped.await(5, TimeUnit.SECONDS))
        assertNull("NSD stop error", error)
    }

    @Test fun approvedDiscoveryBuildsOnAndroid17() {
        if (Build.VERSION.SDK_INT < 37) return
        val api = Class.forName("com.igareck.antidpi.AdbPlatformDiscovery\$Api37")
        val methods = api.getDeclaredField("METHODS").apply { isAccessible = true }.get(null)
        val make = api.getDeclaredMethod("request", String::class.java).apply { isAccessible = true }
        for (flag in listOf("FLAG_USER_APPROVED_ONLY", "FLAG_SHOW_PICKER")) {
            val request = make.invoke(methods, flag)
            assertNotNull(request)
        }
    }
}
