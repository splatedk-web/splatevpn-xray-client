package com.danieldk.splatevpn.vpn

import org.junit.Assert.*
import org.junit.Test

class LinkRecoveryTest {
    @Test fun unstableOrSlowWifiDoesNotImmediatelyReplaceGoodMobile() {
        val mobile = UplinkSample(listOf(80, 90, 95))
        assertFalse(preferWifi(UplinkSample(listOf(-1, -1, 70)), mobile))
        assertFalse(preferWifi(UplinkSample(listOf(450, 600, 300)), mobile))
        assertTrue(preferWifi(UplinkSample(listOf(80, 75, 90)), mobile))
    }

    @Test fun payloadStallsAreRateLimited() {
        val b = MtuBackoff()
        assertTrue(b.onStall(1000, 1400))
        assertFalse(b.onStall(2000, 1340))
        assertTrue(b.onStall(62000, 1340))
        assertFalse(b.onStall(123000, 1280))
    }

    @Test fun mtuUsesUplinkAndOnlyRecentConfirmedLimit() {
        val h = LinkHistory(mtu = 1340, confirmed = 10)
        assertEquals(1340, h.automaticMtu(1500, 11))
        assertEquals(1280, h.automaticMtu(1350, 11))
        assertEquals(1400, h.automaticMtu(0, 9))
        assertEquals(1400, h.automaticMtu(9000, 86_400_011))
    }

    @Test fun packetErrorsNeedBurstAndBackoff() {
        val b = MtuBackoff()
        assertFalse(b.onError(0, 1400))
        assertFalse(b.onError(31000, 1400))
        assertFalse(b.onError(32000, 1400))
        assertTrue(b.onError(33000, 1400))
        assertEquals(1340, b.limit)
        repeat(5) { assertFalse(b.onError(34000, 1340)) }
        repeat(2) { assertFalse(b.onError(93000, 1300)) }
        assertTrue(b.onError(94000, 1300))
        assertEquals(1280, b.limit)
        repeat(4) { assertFalse(b.onError(180000, 1280)) }
    }

    @Test fun failedTransfersCountButDoNotPolluteLatency() {
        val h = (1..34).fold(LinkHistory()) { a, _ -> a.sample(-1) }.sample(90).sample(110).sample(100)
        assertEquals(32, h.samples.size)
        assertEquals(3, h.good.size)
        assertEquals(100L, h.median)
        assertEquals(15L, h.jitter)
    }

    @Test fun appErrorsAreIsolatedFromPrimaryAndStandby() {
        val detector = TunnelStallDetector()
        detector.dedicatedTags = setOf("dedicated-server-one")
        repeat(2) { assertNull(detector.recordXrayLogLine("[dedicated-server-one] i/o timeout")) }
        repeat(5) { assertNull(detector.recordXrayLogLine("[dedicated-server-two] i/o timeout")) }
        assertEquals("dedicated-server-one", detector.recordXrayLogLine("[dedicated-server-one] i/o timeout"))
        assertEquals(0, detector.recentPrimaryErrorCount())
    }

    @Test fun retryDeadlineDoesNotRestoreAnUnverifiedRoute() {
        var now = 0L
        val t = MultiEgressFailoverTracker { now }
        assertTrue(t.markFailed("app"))
        now = MultiEgressFailoverTracker.BASE_COOLDOWN_MS
        assertFalse(t.isFailedOver("app"))
        assertTrue(t.pending("app"))
        assertTrue(t.markFailed("app"))
        now += MultiEgressFailoverTracker.BASE_COOLDOWN_MS
        assertTrue(t.isFailedOver("app"))
        t.clearTag("app")
        assertFalse(t.pending("app"))
        t.markFailed("old-network")
        t.retain(setOf("new-network"))
        assertFalse(t.pending("old-network"))
    }
}
