package com.danieldk.splatevpn.vpn

import org.junit.Assert.*
import org.junit.Test

class TorControlEventStreamTest {
    @Test fun parsesStatusClientBootstrapAndCircuitEstablished() {
        var now = 1000L
        val stream = TorControlEventStream { now }

        stream.onEvent("STATUS_CLIENT", "NOTICE BOOTSTRAP PROGRESS=45 TAG=loading_descriptors SUMMARY=\"Loading relay descriptors\"")
        assertFalse(stream.circuitEstablished.value)

        stream.onEvent("STATUS_CLIENT", "NOTICE CIRCUIT_ESTABLISHED")
        assertTrue(stream.circuitEstablished.value)

        stream.onEvent("STATUS_CLIENT", "NOTICE CIRCUIT_NOT_ESTABLISHED")
        assertFalse(stream.circuitEstablished.value)

        stream.onEvent("STATUS_CLIENT", "NOTICE BOOTSTRAP PROGRESS=100 TAG=done SUMMARY=\"Done\"")
        assertTrue(stream.circuitEstablished.value)
    }

    @Test fun tracksCircuitsBandwidthAndOrConnWithoutLeakingRawTarget() {
        var now = 2000L
        val stream = TorControlEventStream { now }

        stream.onEvent("CIRC", "42 BUILT \$AAA,\$BBB,\$CCC BUILD_FLAGS=NEED_CAPACITY")
        assertEquals(1, stream.activeCircuits.value.size)
        assertEquals("42", stream.activeCircuits.value.first().id)
        assertEquals(3, stream.activeCircuits.value.first().path.size)

        stream.onEvent("CIRC", "42 CLOSED")
        assertTrue(stream.activeCircuits.value.isEmpty())

        now = 3000L
        stream.onEvent("BW", "128000 16000")
        assertEquals(128_000L, stream.bandwidth.value.bytesReadPerSec)
        assertEquals(16_000L, stream.bandwidth.value.bytesWrittenPerSec)

        now = 4000L
        stream.onEvent("ORCONN", "198.51.100.10:443 CONNECTED")
        assertEquals(4000L, stream.lastOrConnConnectedAtMs)
        assertEquals(0L, stream.lastOrConnFailureAtMs)

        now = 5000L
        stream.onEvent("ORCONN", "198.51.100.10:443 FAILED REASON=TIMEOUT")
        assertEquals(5000L, stream.lastOrConnFailureAtMs)
    }

    @Test fun eventRelayRebindsToNewStreamWithoutMutatingConnectionListeners() {
        val first = TorControlEventStream { 1000L }
        val second = TorControlEventStream { 2000L }
        val relay = TorControlEventRelay(first)

        relay.onEvent("BW", "100 200")
        assertEquals(100L, first.bandwidth.value.bytesReadPerSec)
        assertEquals(0L, second.bandwidth.value.bytesReadPerSec)

        relay.rebind(second)
        relay.onEvent("BW", "300 400")
        assertEquals(100L, first.bandwidth.value.bytesReadPerSec)
        assertEquals(300L, second.bandwidth.value.bytesReadPerSec)
    }
}
