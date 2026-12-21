package com.danieldk.splatevpn.data

import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.ui.components.wirelessDebuggingConnectionPort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test

class IgareckRuntimeTest {
    @Test fun explicitSocketStartsOnModernPhoneWithoutPairing() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30 && android.os.Build.MODEL.contains("sdk", true))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val socket = HybridBypassEngine.SOCKET_ZERO_ROOT
        val before = IgareckRuntime.status(context)
        assumeTrue(!before.anyRunning && !IgareckRuntime.isTelevision(context))
        assertEquals(socket, IgareckRuntime.resolveEffectiveEngine(socket, before.copy(adbTapCompatible = true)))
        val profile = IgareckRuntime.profilesForEngine(context, socket).first()
        try {
            IgareckRuntime.socketApply(context, profile)
            val active = IgareckRuntime.status(context)
            assertEquals(true, active.socketRunning)
            assertEquals(profile, active.socketProfile)
            assertEquals(true, active.socketPort in 1..65535)
        } finally {
            IgareckRuntime.socketStop()
        }
        assertFalse(IgareckRuntime.status(context).socketRunning)
    }

    @Test fun acceptsPortAndPastedWirelessDebuggingAddress() {
        assertEquals(37895, wirelessDebuggingConnectionPort("37895"))
        assertEquals(37895, wirelessDebuggingConnectionPort(" 192.0.2.1:37895\n"))
        assertEquals(65535, wirelessDebuggingConnectionPort("[2001:db8::1]:65535"))
        assertEquals(0, wirelessDebuggingConnectionPort("192.0.2.1"))
        assertEquals(0, wirelessDebuggingConnectionPort("192.0.2.1:65536"))
        assertEquals(0, wirelessDebuggingConnectionPort("Unavailable:37895"))
        assertEquals(0, wirelessDebuggingConnectionPort("2001:db8::1024"))
    }

    @Test fun endpointTimeoutIsAvailableInSplateJournal() = runBlocking {
        assumeTrue(IgareckRuntime.isSupported)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val bridge = Class.forName("com.igareck.antidpi.SplateIgareckBridge")
        val report = bridge.getDeclaredMethod("reportAdbEndpointFailure", String::class.java)
        report.isAccessible = true
        val message = "test_endpoint_timeout=${System.nanoTime()}"
        report.invoke(null, message)
        withTimeout(5_000) {
            app.appLogManager.get().logsFlow.first { entries ->
                entries.any { it.tag == "ADB_ENDPOINT_TIMEOUT" && it.message == message }
            }
        }
        Unit
    }

    @Test fun packagedPairingCryptoCompletesNativeKeyExchange() {
        assumeTrue(IgareckRuntime.isSupported)
        val type = Class.forName("io.github.muntashirakon.crypto.spake2.Spake2Context")
        val role = Class.forName("io.github.muntashirakon.crypto.spake2.Spake2Role")
        val roles = requireNotNull(role.enumConstants)
        val constructor = type.getConstructor(role, ByteArray::class.java, ByteArray::class.java)
        val aliceName = "release-test-alice".toByteArray()
        val bobName = "release-test-bob".toByteArray()
        val alice = constructor.newInstance(roles[0], aliceName, bobName)
        val bob = constructor.newInstance(roles[1], bobName, aliceName)
        try {
            val generate = type.getMethod("generateMessage", ByteArray::class.java)
            val process = type.getMethod("processMessage", ByteArray::class.java)
            val password = "test-pairing-code".toByteArray()
            val aliceMessage = generate.invoke(alice, password) as ByteArray
            val bobMessage = generate.invoke(bob, password) as ByteArray
            org.junit.Assert.assertArrayEquals(process.invoke(alice, bobMessage) as ByteArray,
                process.invoke(bob, aliceMessage) as ByteArray)
        } finally {
            (alice as javax.security.auth.Destroyable).destroy()
            (bob as javax.security.auth.Destroyable).destroy()
        }
    }
    @Test fun supportedReleaseDevicesHaveBuiltInEngine() {
        val supportedDevice = android.os.Build.VERSION.SDK_INT >= 30 &&
            android.os.Build.SUPPORTED_ABIS.firstOrNull() in setOf("arm64-v8a", "armeabi-v7a", "x86_64")
        if (supportedDevice && !com.danieldk.splatevpn.BuildConfig.DEBUG) org.junit.Assert.assertTrue("Anti-DPI was excluded from this build", IgareckRuntime.isSupported)
    }
    @Test fun packagedCatalogueAndLoopbackRouteMatchOriginalEngine() {
        assumeTrue(IgareckRuntime.isSupported)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals((1..484).map { "T$it" }, IgareckRuntime.profiles(app))
        val bridge = Class.forName("com.igareck.antidpi.SplateIgareckBridge")
        assertEquals(IgareckRuntime.SETUP_ACTION, bridge.getField("SETUP_ACTION").get(null))
        val legacyScreens = listOf("MainActivity", "ActivationActivity", "UsbActivationActivity")
        assertFalse(legacyScreens.any { screen ->
            runCatching { Class.forName("com.igareck.antidpi.$screen", false, app.classLoader) }.isSuccess
        })
        val port = bridge.getField("SOCKS_PORT").getInt(null)
        val config = ChainProxyConfig(mode = ChainProxyMode.IGARECK)
        assertEquals(ChainFrontOutbound.LocalSocks("127.0.0.1", port, forceIpv4Targets = true), config.localSocksOrNull())
        val provider = app.packageManager.resolveContentProvider("${app.packageName}.usb", 0)
        assertNotNull(provider)
        assertEquals("android.permission.DUMP", provider?.readPermission)
        assertFalse(app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().contains("android.permission.WRITE_SECURE_SETTINGS"))
        IgareckRuntime.status(app)
    }
}
