package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class ServerQualityTrackerTest {
    @Test fun repeatedSpikesMatterMoreThanOneOutlierInStabilityMode() {
        val tracker = ServerQualityTracker { 1000L }
        listOf(60L, 900L, 65L, 60L, 65L).forEach { tracker.recordSuccess("single", it) }
        listOf(60L, 900L, 65L, 800L, 65L).forEach { tracker.recordSuccess("repeat", it) }
        repeat(5) { tracker.recordSuccess("stable", 95) }
        val stable = tracker.score("stable", 95, stability = true)
        val single = tracker.score("single", 65, stability = true)
        val repeated = tracker.score("repeat", 65, stability = true)
        assertTrue(stable < single && single < repeated)
        assertTrue(stabilityImproves(65, 95, repeated, stable, 40, .3f))
        assertFalse(stabilityImproves(65, 600, repeated, stable, 40, .3f))
        assertFalse(stabilityImproves(65, 95, Long.MAX_VALUE, stable, 40, .3f))
    }

    @Test fun repeatedRankingCannotCountOneThroughputSampleTwice() {
        val quality = ServerQualityTracker { 1000L }
        quality.recordSpeed("id", 12.0, 10L)
        quality.recordSpeed("id", 20.0, 11L)
        val after = quality.scoringEngine.observationOf("id")
        repeat(10) { quality.recordSpeed("id", 20.0, 11L) }
        quality.recordSpeed("id", 1.0, 9L)
        assertEquals(after, quality.scoringEngine.observationOf("id"))
        quality.forget("id")
        assertNull(quality.scoringEngine.observationOf("id"))
    }

    @Test fun historyRetainsReliabilityButNeverInventsNewSamples() {
        val engine = AdaptiveScoringEngine()
        engine.restore(PersistedNodeQuality("id", 95.0, 5.0, .64, 12, 2, 1000L))
        val obs = requireNotNull(engine.observationOf("id"))
        assertEquals(.64, obs.reliability, 0.0001)
        assertEquals(12, obs.trials)
        assertTrue(obs.recentRttsMs.isEmpty())
        assertEquals(90.0, CandidateObservation(recentRttsMs = listOf(10L, 100L)).jitterMs(), .001)
    }

    @Test fun retryWithMoreTimeCannotReleasePayloadFailures() {
        val quality = ServerQualityTracker { 1000L }
        for (reason in FailureReason.entries) quality.recordFailure(reason.name, reason)
        quality.releaseRecentQuarantine(1000L)
        for (reason in FailureReason.entries) assertEquals(reason != FailureReason.TIMEOUT, quality.isQuarantined(reason.name))
    }

    @Test fun probeBudgetUsesRecentMeasurementsAndRemainsBounded() {
        var now = 1000L
        val quality = ServerQualityTracker { now }
        listOf(60L, 60L, 900L).forEach { quality.recordSuccess("id", it) }
        fun budget() = balancerRealDelayTimeoutMs(false, recent = quality.recentLatencies("id"))
        assertEquals(4500, budget())
        quality.recordSuccess("id", 750)
        quality.recordSuccess("id", 60)
        assertTrue(budget() in 4501..6000)
        assertEquals(6500, balancerRealDelayTimeoutMs(false, true, quality.recentLatencies("id")))
        now += 300_001
        assertEquals(4500, budget())
        quality.recordSuccess("id", 50)
        assertEquals(listOf(50L), quality.recentLatencies("id"))
    }

    @Test fun stabilityIsAValidSavedMetric() {
        NetworkPreferences.validate(mapOf("balancer_metric" to "STABILITY"))
        assertEquals(BalancerMetric.STABILITY, BalancerPreferences(metric = BalancerMetric.STABILITY).validated().metric)
    }

    @Test fun changedFingerprintOnTheSameHandleDropsOldObservations() {
        val tracker = ServerQualityTracker { 1000L }
        tracker.onNetworkChanged(7L, "wifi_a")
        tracker.recordSuccess("node", 100)
        tracker.onNetworkChanged(7L, "wifi_b")
        assertFalse(tracker.hasFreshSuccess("node"))
        assertNull(tracker.scoringEngine.observationOf("node"))
    }

    @Test fun exhaustedPoolCanRecheckWithoutWaitingForFiveMinuteQuarantine() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        repeat(5) { tracker.recordFailure("recovered") }
        assertTrue(tracker.recoveryCandidates(setOf("recovered")).isEmpty())
        now += 10_001
        assertEquals(setOf("recovered"), tracker.recoveryCandidates(setOf("recovered")))
        assertTrue(tracker.isQuarantined("recovered"))
        assertTrue(tracker.canProbe("recovered"))
        tracker.recordSuccess("recovered", 75)
        assertFalse(tracker.isQuarantined("recovered"))
    }

    @Test fun recoverySlotsAreBoundedAndCannotIncludeExcludedProfiles() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        (1..10).forEach { tracker.recordFailure("$it") }
        now += 10_001
        val allowed = (2..10).mapTo(hashSetOf()) { "$it" }
        val selected = tracker.recoveryCandidates(allowed)
        assertEquals(2, selected.size)
        assertFalse("1" in selected)
        selected.forEach { tracker.recordFailure(it) }
        assertTrue(tracker.recoveryCandidates(selected).isEmpty())
    }
    @Test fun changingNetworkClearsOldQuarantineAndLatencyHistory() {
        val tracker = ServerQualityTracker { 1000L }
        tracker.onNetworkChanged(1L)
        tracker.recordSuccess("good", 45)
        tracker.recordFailure("blockedOnWifi")
        tracker.onNetworkChanged(1L)
        assertTrue(tracker.isQuarantined("blockedOnWifi"))
        tracker.onNetworkChanged(2L)
        assertFalse(tracker.isQuarantined("blockedOnWifi"))
        assertFalse(tracker.hasFreshSuccess("good"))
        assertEquals(45L, tracker.score("blockedOnWifi", 45))
    }

    @Test fun jitteryFastNodeLosesToStableNode() {
        val tracker = ServerQualityTracker { 1000L }
        listOf(20L, 450L, 30L, 300L, 25L).forEach { tracker.recordSuccess("flaky", it) }
        repeat(5) { tracker.recordSuccess("stable", 100) }
        assertTrue(tracker.score("stable", 100) < tracker.score("flaky", 25))
    }

    @Test fun quarantineExpiresButRecentFailuresStillPenalizeRecovery() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        tracker.recordSuccess("flaky", 20)
        tracker.recordFailure("flaky")
        assertTrue(tracker.isQuarantined("flaky"))
        assertFalse(tracker.hasFreshSuccess("flaky"))
        now += 60_001L
        assertFalse(tracker.isQuarantined("flaky"))
        tracker.recordSuccess("flaky", 20)
        tracker.recordSuccess("stable", 100)
        assertTrue(tracker.score("flaky", 20) > tracker.score("stable", 100))
    }

    @Test fun repeatedFailuresIncreaseCooldownAndDoNotReselectFailedReserve() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        tracker.recordFailure("bad")
        now += 60_001L
        tracker.recordFailure("bad")
        now += 60_001L
        assertTrue(tracker.isQuarantined("bad"))
        now += 60_000L
        assertFalse(tracker.isQuarantined("bad"))
    }

    @Test fun staleMeasurementCannotServeAsWarmReserve() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        tracker.recordSuccess("reserve", 100)
        assertTrue(tracker.hasFreshSuccess("reserve"))
        now += 60_001L
        assertFalse(tracker.hasFreshSuccess("reserve"))
    }

    @Test fun poorHistoryEventuallyExpiresAndActiveBonusIsSmall() {
        var now = 1000L
        val tracker = ServerQualityTracker { now }
        tracker.recordFailure("recovered")
        now += 300_001L
        tracker.recordSuccess("recovered", 100)
        assertEquals(100L, tracker.score("recovered", 100))
        assertEquals(90L, tracker.score("recovered", 100, active = true))
    }
    @Test fun exclusionsAreNotRelaxedWhenEveryCandidateIsUnavailable() {
        val quality = ServerQualityTracker { 1000L }
        val nodes = listOf(
            ServerNode("dead", "Dead", "vless", "example.com", 443),
            ServerNode("disabled", "Disabled", "vless", "example.com", 443, subId = "off"),
            ServerNode("cooldown", "Cooldown", "vless", "example.com", 443)
        )
        quality.recordFailure("cooldown")
        assertTrue(eligibleBalancerCandidates(nodes, setOf("dead"), setOf("off"), quality).isEmpty())
    }

    @Test fun disabledSourcesStayExcludedEvenWithFreshGoodMeasurement() {
        val quality = ServerQualityTracker { 1000L }
        quality.recordSuccess("disabled", 10)
        val nodes = listOf(
            ServerNode("disabled", "Disabled", "vless", "example.com", 443, subId = "off"),
            ServerNode("good", "Good", "vless", "example.com", 443)
        )
        assertEquals(listOf("good"), eligibleBalancerCandidates(nodes, emptySet(), setOf("off"), quality).map { it.id })
    }

    @Test fun releaseRecentQuarantineUnblocksOnlyNodesFromTheFailedFastStage() {
        var now = 10_000L
        val tracker = ServerQualityTracker { now }
        tracker.recordFailure("old-dead")
        now += 5_000L
        val stage1Start = tracker.now()
        tracker.recordFailure("slow-candidate", FailureReason.TIMEOUT)

        assertTrue(tracker.isQuarantined("old-dead"))
        assertTrue(tracker.isQuarantined("slow-candidate"))

        tracker.releaseRecentQuarantine(stage1Start)
        assertTrue("Older quarantine must remain active", tracker.isQuarantined("old-dead"))
        assertFalse("Stage 1 timeout must be released for Stage 2 slow fallback", tracker.isQuarantined("slow-candidate"))
    }
}
