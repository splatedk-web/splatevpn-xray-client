package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AntiDpiQuickActionTest {
    private val saved = IgareckRuntime.Status(activated = false, running = false, profile = "", failure = "",
        paired = true, searching = false, activationBusy = false, activationFailed = false, awaitingUsb = false,
        pairingPort = 0, wifiConnected = true, wirelessEnabled = 1, startRequest = 0L,
        startComplete = true, startFailure = "", adbTapCompatible = true)
    private fun action(status: IgareckRuntime.Status, mode: ChainProxyMode = ChainProxyMode.IGARECK) =
        antiDpiAction(mode, HybridBypassEngine.ADB_NFQWS2, status)

    @Test fun savedPairingNeedsNoWizard() {
        assertEquals(AntiDpiAction.RECONNECT, action(saved))
        assertEquals(AntiDpiAction.RECONNECT, action(saved.copy(wirelessEnabled = -1)))
        assertEquals(AntiDpiAction.RECONNECT, action(saved.copy(wirelessEnabled = 0, wirelessCanEnable = true)))
        assertEquals(AntiDpiAction.READY, action(saved.copy(activated = true, wifiConnected = false)))
        assertEquals(AntiDpiAction.ACTIVE, action(saved.copy(activated = true, running = true)))
        assertEquals(AntiDpiAction.BUSY, action(saved.copy(activationBusy = true)))
    }

    @Test fun systemAccessAndAndroid17Picker() {
        assertEquals(AntiDpiAction.NETWORK_ACCESS, action(saved.copy(networkPermission = false, wifiConnected = false)))
        assertEquals(AntiDpiAction.WIFI, action(saved.copy(wifiConnected = false)))
        assertEquals(AntiDpiAction.WIRELESS, action(saved.copy(wirelessEnabled = 0)))
        assertEquals(AntiDpiAction.SETUP, action(saved.copy(paired = false, pairingRequired = true)))
        val restricted = saved.copy(adbLocalNetworkDenied = true, adbPickerAvailable = true)
        assertEquals(AntiDpiAction.PICK_DEVICE, action(restricted))
        assertEquals(AntiDpiAction.RECONNECT, action(restricted.copy(configuredConnectPort = 45678)))
        assertEquals(AntiDpiAction.RECONNECT, action(restricted.copy(connectPort = 45678)))
    }

    @Test fun doesNotReplaceOtherModesOrStartAnUnconfiguredModule() {
        assertEquals(AntiDpiAction.HIDDEN, action(saved, ChainProxyMode.LOCAL_SOCKS))
        assertEquals(AntiDpiAction.HIDDEN, action(saved, ChainProxyMode.VPN_OVER_TOR))
        assertEquals(AntiDpiAction.HIDDEN, action(saved.copy(paired = false), ChainProxyMode.OFF))
        assertEquals(AntiDpiAction.HIDDEN, action(saved, ChainProxyMode.OFF))
        assertEquals(AntiDpiAction.HIDDEN, action(saved.copy(activated = true), ChainProxyMode.OFF))
        assertEquals(AntiDpiAction.HIDDEN, action(saved.copy(activationBusy = true), ChainProxyMode.OFF))
        assertEquals(AntiDpiAction.HIDDEN, action(saved.copy(activated = true, running = true), ChainProxyMode.OFF))
        assertEquals(AntiDpiAction.ROOT, antiDpiAction(ChainProxyMode.IGARECK, HybridBypassEngine.ROOT_NFQWS2, saved))
        assertEquals(AntiDpiAction.READY, antiDpiAction(ChainProxyMode.IGARECK, HybridBypassEngine.SOCKET_ZERO_ROOT, saved))
    }
}
