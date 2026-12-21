package com.danieldk.splatevpn.vpn
import org.junit.Assert.*
import org.junit.Test
class TorTrafficHealthCounterTest {
    @Test fun aLiveButStalledConnectionRequiresThreeTrafficFailures() {
        val health = TorTrafficHealthCounter<String>()
        assertFalse(health.record("wifi", "wifi", false))
        assertFalse(health.record("wifi", "wifi", false))
        assertTrue(health.record("wifi", "wifi", false))
    }
    @Test fun handoverAndAbsentNetworkCannotAccumulateFailures() {
        val health = TorTrafficHealthCounter<String>()
        repeat(2) { assertFalse(health.record("wifi", "wifi", false)) }
        assertFalse(health.record("wifi", "cell", false))
        repeat(2) { assertFalse(health.record("cell", "cell", false)) }
        assertFalse(health.record(null, null, false))
        repeat(2) { assertFalse(health.record("cell", "cell", false)) }
    }
    @Test fun successAndPausedChecksResetTheFailureSequence() {
        val health = TorTrafficHealthCounter<String>()
        repeat(2) { health.record("wifi", "wifi", false) }
        assertFalse(health.record("wifi", "wifi", true))
        repeat(2) { assertFalse(health.record("wifi", "wifi", false)) }
        health.reset()
        repeat(2) { assertFalse(health.record("wifi", "wifi", false)) }
    }

    @Test fun escalatingRecoverySeparatesExitFailureFromDeadBridgeOrConn() {
        val health = TorTrafficHealthCounter<String>()
        // With healthy ORCONN: 1st failure -> NONE (let circuit settle), 2nd -> ROTATE_CIRCUIT (NEWNYM), 3rd -> HOT_ROTATE_BRIDGE, 4th -> RESTART_TUNNEL
        assertEquals(TorRecoveryAction.NONE, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = true))
        assertEquals(TorRecoveryAction.ROTATE_CIRCUIT, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = true))
        assertEquals(TorRecoveryAction.HOT_ROTATE_BRIDGE, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = true))
        assertEquals(TorRecoveryAction.RESTART_TUNNEL, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = true))

        // Recovery resets escalation
        assertEquals(TorRecoveryAction.NONE, health.evaluateEscalation("wifi", "wifi", healthy = true, orConnHealthy = true))

        // Dead ORCONN escalates faster (2nd failure -> RESTART_TUNNEL)
        assertEquals(TorRecoveryAction.NONE, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = false))
        assertEquals(TorRecoveryAction.RESTART_TUNNEL, health.evaluateEscalation("wifi", "wifi", healthy = false, orConnHealthy = false))
    }
}
