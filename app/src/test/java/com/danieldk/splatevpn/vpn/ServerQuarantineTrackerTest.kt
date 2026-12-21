package com.danieldk.splatevpn.vpn

import org.junit.Assert.*
import org.junit.Test

class ServerQuarantineTrackerTest {
    @Test fun deadServerExpiresAfterQuarantineWindow() {
        var elapsed = 10_000L
        val tracker = ServerQuarantineTracker(wallClock = { elapsed }, deadServerClock = { elapsed })
        tracker.markDeadServer("node-1")
        assertTrue("node-1" in tracker.deadServerIds)

        elapsed += ServerQuarantineTracker.QUARANTINE_MS - 1L
        assertTrue("node-1" in tracker.deadServerIds)

        elapsed += 1L
        assertFalse("node-1" in tracker.deadServerIds)
    }

    @Test fun autoSwitchEnforcesCooldownAndSlidingWindowCap() {
        var now = 1_000_000L
        val tracker = ServerQuarantineTracker(wallClock = { now }, deadServerClock = { now })

        assertTrue(tracker.canAutoSwitch(isDeadNode = false))
        repeat(ServerQuarantineTracker.MAX_OPTIMIZE_SWITCHES_IN_WINDOW) {
            tracker.recordAutoSwitch()
            assertFalse("Immediate switch must respect cooldown", tracker.canAutoSwitch(isDeadNode = false))
            now += ServerQuarantineTracker.OPTIMIZE_COOLDOWN_MS + 1L
        }
        assertFalse("Sliding window cap must block further background optimizations", tracker.canAutoSwitch(isDeadNode = false))
        assertTrue("Dead-node failover must remain allowed after dead cooldown", tracker.canAutoSwitch(isDeadNode = true))

        now += ServerQuarantineTracker.SLIDING_WINDOW_MS + 1L
        assertTrue("Window expiration restores optimization eligibility", tracker.canAutoSwitch(isDeadNode = false))
    }

    @Test fun unmarkClearAndClockRollbackAreHandledSafely() {
        var now = 2_000_000L
        val tracker = ServerQuarantineTracker(wallClock = { now }, deadServerClock = { now })
        tracker.markDeadServer("n1")
        tracker.markDeadServer("n2")
        tracker.unmarkDeadServer("n1")
        assertFalse("n1" in tracker.deadServerIds)
        assertTrue("n2" in tracker.deadServerIds)

        tracker.recordAutoSwitch()
        assertEquals(1, tracker.consecutiveAutoSwitchCount)
        now -= 5_000L
        assertEquals("Wall-clock rollback must prune future-dated timestamps", 0, tracker.consecutiveAutoSwitchCount)

        tracker.clearDeadServers()
        assertTrue(tracker.deadServerIds.isEmpty())
        assertEquals(0L, tracker.lastAutoSwitchTimestamp)
    }
}
