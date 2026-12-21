package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class PerformanceStatsTest {
    private val stats = PerformanceStats()

    @Test fun onlyFirstSuccessCountsAndStopCancelsBothTimers() {
        stats.start(100)
        stats.success(99)
        assertNull(stats.snapshot().connect)
        stats.success(300)
        stats.success(500)
        stats.start(600)
        stats.lost(650)
        stats.stop()
        stats.success(700)
        assertEquals(Timing(200, 200, 1), stats.snapshot().connect)
        assertNull(stats.snapshot().recovery)
        stats.start(800)
        stats.success(900)
        assertEquals(150L, stats.snapshot().connect!!.averageMs)
    }

    @Test fun repeatedLossDoesNotRestartTheOutage() {
        stats.lost(200)
        stats.lost(500)
        stats.success(1200)
        stats.success(1500)
        assertEquals(Timing(1000, 1000, 1), stats.snapshot().recovery)
    }

    @Test fun backgroundCpuRequiresFiveSecondsAndOnlyCountsHiddenCalls() {
        stats.request()
        stats.background(100, 10)
        stats.request()
        stats.foreground(5099, 300)
        assertNull(stats.snapshot().cpuPercent)
        stats.background(6000, 300)
        stats.request()
        stats.foreground(16000, 550)
        stats.request()
        val sample = stats.snapshot()
        assertEquals(2.5, sample.cpuPercent!!, 0.001)
        assertEquals(10000L, sample.backgroundMs)
        assertEquals(2L, sample.backgroundCalls)
    }

    @Test fun deadlineAndDroppedReportsAreIndependentAndColdStartSurvivesReset() {
        stats.frame(16, 16, 8, 3, 120)
        stats.frame(17, 16, 8, 0, 300)
        stats.frame(33, 16, 8, 0, null)
        stats.frame(-1, 16, 8, 2, null)
        val sample = stats.snapshot()
        assertEquals(3L, sample.frames)
        assertEquals(4L, sample.missed)
        assertEquals(5L, sample.missingReports)
        stats.reset()
        assertEquals(120L, stats.snapshot().coldMs)
        assertEquals(0L, stats.snapshot().frames)
    }
}
