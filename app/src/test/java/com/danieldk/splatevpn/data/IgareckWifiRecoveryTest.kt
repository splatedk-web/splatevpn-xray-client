package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IgareckWifiRecoveryTest {
    private val paired = IgareckRuntime.Status(
        activated = false, running = false, profile = "", failure = "", paired = true,
        searching = false, activationBusy = false, activationFailed = false, awaitingUsb = false,
        pairingPort = 0, startRequest = 0L, startComplete = false, startFailure = "",
        wifiConnected = true, wirelessEnabled = 0
    )

    @Test fun automaticRecoveryHonorsPermissionsAndUserPause() {
        val ready = paired.copy(wirelessEnabled = 1)
        assertEquals(true, ready.canReconnectAdb(true))
        listOf(ready.copy(restoreOnWifi = false), ready.copy(wirelessEnabled = 0, wirelessCanEnable = true),
            ready.copy(networkPermission = false), ready.copy(adbLocalNetworkDenied = true),
            ready.copy(pairingRequired = true), ready.copy(wifiConnected = false),
            ready.copy(activationBusy = true), ready.copy(awaitingUsb = true), ready.copy(activated = true)
        ).forEach { assertEquals(false, it.canReconnectAdb(true)) }
    }

    @Test fun ethernetOnlyChangesAutomaticChoiceOnTv() {
        fun resolve(engine: HybridBypassEngine, wifi: Boolean) = IgareckRuntime.resolveEffectiveEngine(
            engine, paired.copy(activated = true, adbTapCompatible = wifi, hasPhysicalEth = !wifi),
            isTv = true, rootSupported = false, adbSupported = true)
        assertEquals(HybridBypassEngine.ADB_NFQWS2, resolve(HybridBypassEngine.AUTO, true))
        assertEquals(HybridBypassEngine.SOCKET_ZERO_ROOT, resolve(HybridBypassEngine.AUTO, false))
        assertEquals(HybridBypassEngine.ADB_NFQWS2, resolve(HybridBypassEngine.ADB_NFQWS2, false))
        assertEquals(HybridBypassEngine.ROOT_NFQWS2, resolve(HybridBypassEngine.ROOT_NFQWS2, true))
    }

    @Test fun bootWaitsUntilAndroidAllowsWifi() {
        assertEquals(IGARECK_WIFI_REQUIRED, paired.copy(wifiConnected = false).backgroundWifiWait(true))
        assertEquals(IGARECK_DEBUGGING_OFF, paired.backgroundWifiWait(true))
        assertEquals(IGARECK_DEBUGGING_OFF, paired.copy(wirelessCanEnable = true).backgroundWifiWait(true))
        assertNull(paired.copy(wirelessEnabled = 1).backgroundWifiWait(true))
    }

    @Test fun manualStartupAndDisabledRestoreKeepExistingSetupFlow() {
        assertNull(paired.backgroundWifiWait(false))
        assertNull(paired.copy(restoreOnWifi = false).backgroundWifiWait(true))
        assertNull(paired.copy(activated = true).backgroundWifiWait(true))
        assertNull(paired.copy(activationBusy = true).backgroundWifiWait(true))
    }

    @Test fun setupErrorsAreNotHiddenBehindWifiWait() {
        assertNull(paired.copy(paired = false).backgroundWifiWait(true))
        assertNull(paired.copy(pairingRequired = true).backgroundWifiWait(true))
        assertNull(paired.copy(adbLocalNetworkDenied = true).backgroundWifiWait(true))
        assertNull(paired.copy(networkPermission = false).backgroundWifiWait(true))
    }
}
