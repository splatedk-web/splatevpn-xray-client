package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.TvAdbDiagnostics
import com.danieldk.splatevpn.data.IgareckTransport
import com.danieldk.splatevpn.ui.theme.EnglishAppStrings
import com.danieldk.splatevpn.ui.theme.RussianAppStrings
import com.danieldk.splatevpn.vpn.VpnState
import org.junit.Assert.*
import org.junit.Test

class TvAntiDpiStatusTest {
    private val idle = IgareckRuntime.Status(
        activated = false, running = false, profile = "", failure = "", paired = false,
        searching = false, activationBusy = false, activationFailed = false, awaitingUsb = false,
        pairingPort = 0, startRequest = 0, startComplete = true, startFailure = ""
    )

    private fun state(status: IgareckRuntime.Status?, enabled: Boolean = true, operation: Boolean = false,
                      failed: Boolean = false, vpn: VpnState = VpnState.DISCONNECTED) =
        tvAntiDpiState(enabled, status, operation, failed, vpn)

    @Test fun enabledPreferenceAndAuthorizedAdbDoNotImplyRunning() {
        assertEquals(TvAntiDpiState.CHECKING, state(null))
        assertEquals(TvAntiDpiState.STOPPED, state(idle))
        assertEquals(TvAntiDpiState.STOPPED, state(idle.copy(activated = true)))
        assertEquals(TvAntiDpiState.OFF, state(idle.copy(socketRunning = true), enabled = false))
    }

    @Test fun reportSeparatesPortFromAuthorizationAndOmitsRawFailures() {
        val snapshot = TvAdbDiagnostics("TV 192.0.2.45", "11", "armeabi-v7a", IgareckTransport.WIFI,
            HybridBypassEngine.ADB_NFQWS2, true,
            idle.copy(failure = "PRIVATE_LOG", activationDetail = "PRIVATE_COMMAND", startFailure = "PRIVATE_KEY"),
            true, true, "authorization", 12345000L)
        val report = snapshot.report(EnglishAppStrings())
        assertTrue(report.contains("5555 open — Yes"))
        assertTrue(report.contains("Not approved"))
        assertTrue(report.contains("Wi-Fi"))
        assertTrue(snapshot.report(RussianAppStrings()).contains("Разрешение не получено"))
        assertFalse(report.contains("PRIVATE"))
        assertFalse(report.contains("192.0.2.45"))
        assertFalse(snapshot.copy(lastResult = "UNEXPECTED_SECRET").report(EnglishAppStrings()).contains("UNEXPECTED_SECRET"))
    }

    @Test fun unrelatedListenerDoesNotTurnManualModeGreen() {
        val state = tvAntiDpiState(true, idle.copy(socketRunning = true), false, false,
            VpnState.DISCONNECTED, HybridBypassEngine.ADB_NFQWS2)
        assertEquals(TvAntiDpiState.STOPPED, state)
    }

    @Test fun usesActualEngine() {
        assertEquals(TvAntiDpiState.SOCKET, state(idle.copy(socketRunning = true)))
        assertEquals(TvAntiDpiState.ADB, state(idle.copy(running = true)))
        assertEquals(TvAntiDpiState.ROOT, state(idle.copy(rootRunning = true)))
    }

    @Test fun firstAuthorizationHasPriorityEvenBeforeConfigIsSaved() {
        assertEquals(TvAntiDpiState.AUTHORIZE, state(idle.copy(plainAdbStage = "authorization"),
            enabled = false, operation = true))
        assertEquals(TvAntiDpiState.STARTING, state(idle.copy(plainAdbStage = "starting"), enabled = false))
        assertEquals(TvAntiDpiState.ERROR, state(idle, enabled = false, failed = true))
    }

    @Test fun distinguishesRecoveryAndFailure() {
        assertEquals(TvAntiDpiState.RESTORING, state(idle, vpn = VpnState.RECONNECTING))
        assertEquals(TvAntiDpiState.ERROR, state(idle.copy(startFailure = "failed")))
        assertEquals(TvAntiDpiState.STARTING, state(idle.copy(startRequest = 1L, startComplete = false)))
    }
}
