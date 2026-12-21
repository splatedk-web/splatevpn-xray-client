package com.danieldk.splatevpn.vpn

import org.junit.Assert.*
import org.junit.Test

class TvAppGateTest {
    @Test fun manualStopDoesNotTriggerRetryUntilExit() {
        val gate = TvAppGate()
        assertEquals(TvAppGate.Action.START, gate.step(true, true, 0))
        assertNull(gate.step(true, true, 2000))
        assertNull(gate.step(false, true, 3000))
        assertNull(gate.step(true, true, 10000))
        assertNull(gate.step(null, true, 30000))
        assertNull(gate.step(false, true, 31000))
        assertNull(gate.step(null, true, 45999))
        assertEquals(TvAppGate.Action.EXIT, gate.step(null, true, 46000))
        assertEquals(TvAppGate.Action.START, gate.step(true, true, 47000))
    }

    @Test fun existingConnectionIsNotReplaced() {
        val gate = TvAppGate()
        assertNull(gate.step(true, false, 0))
        assertNull(gate.step(true, true, 5000))
        assertNull(gate.step(null, true, 60000))
    }
}
