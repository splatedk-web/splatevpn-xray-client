package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IgareckStrategySelectionTest {
    @Test fun cancelledBatchReleasesWorkerOnceAndNeverStartsNextBatch() = runBlocking {
        var starts = 0
        var stops = 0
        val error = runCatching {
            selectIgareckStrategyBatch(
                candidates = listOf("T1", "T2"), batchSize = 1,
                beforeBatch = { _, _, _ -> },
                startBatch = { starts++; it.associateWith { 1080 } },
                measurePort = { _, _ -> throw CancellationException("user stopped scan") },
                stopBatch = { stops++ }
            )
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, starts)
        assertEquals(1, stops)
    }

    @Test fun batchPastDeadlineCannotReplaceLastCompleteResult() = runBlocking {
        var budget = 10000L
        var stops = 0
        val best = selectIgareckStrategyBatch(
            candidates = listOf("T1", "T2"), batchSize = 1,
            beforeBatch = { _, _, _ -> },
            startBatch = { profiles ->
                if ("T2" in profiles) budget = 0L
                profiles.associateWith { 1080 }
            },
            measurePort = { profile, _ ->
                check(profile == "T1")
                listOf(70L, -1L)
            },
            remainingBudgetMs = { budget },
            stopBatch = { stops++ }
        )
        assertEquals(IgareckStrategyResult("T1", 1, 70L), best)
        assertEquals(1, stops)
    }

    @Test
    fun dailyCheckIsDueOnFirstUseAfter24HoursOrAfterClockCorrection() {
        val day = 86_400_000L
        val previous = 3 * day
        assertTrue(igareckTuningDue(0, previous))
        assertFalse(igareckTuningDue(previous, previous + day - 1))
        assertTrue(igareckTuningDue(previous, previous + day))
        assertTrue(igareckTuningDue(previous, previous - 1))
    }

    @Test
    fun expiredBudgetSkipsCurrentMeasurementAndKeepsEarlierResult() = runBlocking {
        var remainingMs = Long.MAX_VALUE
        val attempted = mutableListOf<String>()
        val best = selectIgareckStrategy(
            listOf("T1", "T2", "T3"),
            beforeAttempt = { _, profile -> attempted += profile },
            start = { if (it == "T2") remainingMs = 0 },
            measure = {
                check(attempted.last() == "T1")
                listOf(30L)
            },
            remainingBudgetMs = { remainingMs }
        )
        assertEquals(listOf("T1", "T2"), attempted)
        assertEquals(IgareckStrategyResult("T1", 1, 30), best)
    }

    @Test
    fun ignoresAnIncompleteSampleAtTheDeadline() = runBlocking {
        val attempted = mutableListOf<String>()
        val best = selectIgareckStrategy(
            listOf("T1", "T2"),
            beforeAttempt = { _, profile -> attempted += profile },
            start = {},
            measure = { if (attempted.last() == "T1") listOf(80L, -1L) else awaitCancellation() },
            remainingBudgetMs = { if (attempted.lastOrNull() == "T2") 100L else Long.MAX_VALUE }
        )
        assertEquals(listOf("T1", "T2"), attempted)
        assertEquals(IgareckStrategyResult("T1", 1, 80), best)
    }

    @Test
    fun startsWithTheSavedProfileAndRotatesOneOfTwoAlternatives() {
        val profiles = listOf("T1", "T2", "T3", "T4")
        assertEquals(listOf("T3", "T1", "T2"), igareckStrategyCandidates(profiles, "T3", 0))
        assertEquals(listOf("T3", "T1", "T4"), igareckStrategyCandidates(profiles, "T3", 1))
        assertEquals(listOf("T1"), igareckStrategyCandidates(listOf("T1"), "T1", 1))
    }

    @Test
    fun skipsFailedLaunchAndChoosesCoverageBeforePing() = runBlocking {
        var current = ""
        val attempts = mutableListOf<String>()
        val result = selectIgareckStrategy(
            candidates = listOf("T1", "T2", "T125", "T484"),
            beforeAttempt = { _, profile -> attempts += profile },
            start = { profile ->
                check(profile != "T1") { "Engine failed to start" }
                current = profile
            },
            measure = {
                when (current) {
                    "T2" -> listOf(-1L, -1L, -1L)
                    "T125" -> listOf(110L, 180L, 130L)
                    else -> listOf(20L, 25L, -1L)
                }
            }
        )
        assertEquals(listOf("T1", "T2", "T125", "T484"), attempts)
        assertEquals(IgareckStrategyResult("T125", 3, 130), result)
    }

    @Test
    fun usesMedianToBreakCoverageTiesAndKeepsTheCurrentProfileOnExactTies() = runBlocking {
        val readings = listOf(listOf(10L, 90L, -1L), listOf(40L, 60L, -1L), listOf(35L, 45L, -1L))
        suspend fun select(attempts: Int): IgareckStrategyResult? {
            val queue = readings.iterator()
            return selectIgareckStrategy(listOf("T1", "T4", "T6").take(attempts), { _, _ -> }, {}, { queue.next() })
        }
        assertEquals(IgareckStrategyResult("T1", 2, 50), select(2))
        assertEquals(IgareckStrategyResult("T6", 2, 40), select(3))
    }

    @Test
    fun rejectsAProfileThatLosesAnAlreadyWorkingServerEvenIfItsTotalIsHigher() = runBlocking {
        val measurements = listOf(listOf(100L, 120L, -1L, -1L), listOf(25L, -1L, 30L, 40L)).iterator()
        val best = selectIgareckStrategy(listOf("T1", "T2"), { _, _ -> }, {}, { measurements.next() })
        assertEquals(IgareckStrategyResult("T1", 2, 110), best)
    }

    @Test
    fun automaticallyChangesOnlyForTwoAdditionalWorkingServers() = runBlocking {
        val readings = mapOf(
            "T1" to listOf(100L, 120L, -1L, -1L),
            "T2" to listOf(10L, 15L, 20L, -1L),
            "T3" to listOf(110L, 130L, 150L, 190L)
        )
        suspend fun select(candidates: List<String>): IgareckStrategyResult? {
            var active = "T1"
            return selectIgareckStrategy(candidates, { _, _ -> }, { active = it },
                { readings.getValue(active) }, minimumCoverageGain = 2)
        }
        assertEquals(IgareckStrategyResult("T1", 2, 110), select(listOf("T1", "T2")))
        assertEquals(IgareckStrategyResult("T3", 4, 140), select(listOf("T1", "T2", "T3")))
    }

    @Test
    fun samplesPreviouslyFailedAndWorkingServersBeforeUnknownOnes() {
        val servers = (0..11).map { index ->
            ServerNode("s$index", "Server $index", if (index % 2 == 0) "vless" else "trojan",
                "s$index.example.test", 443, ping = when (index) {
                    in 0..4 -> -1L
                    in 5..9 -> 80L
                    else -> 0L
                })
        }
        val sample = igareckProbeSample(servers, preferredId = "s4")
        assertEquals(8, sample.size)
        assertEquals(4, sample.count { it.ping < 0 })
        assertEquals(4, sample.count { it.ping > 0 })
        assertEquals("s4", sample.first().id)
        assertEquals(setOf("vless", "trojan"), sample.take(4).map { it.protocol }.toSet())
    }

    @Test
    fun duplicateProfilesForOneEndpointCannotFillTheSample() {
        val failed = ServerNode("failed", "Failed", "vless", "SAME.example.test.", 443, ping = -1L)
        val working = ServerNode("working", "Working", "trojan", "same.example.test", 443, ping = 75L)
        val separate = failed.copy(id = "separate", address = "other.example.test")
        val duplicates = List(8) { failed.copy(id = "copy$it") }
        val sample = igareckProbeSample(duplicates + listOf(failed, working, separate), preferredId = null)
        assertEquals(listOf("separate", "working"), sample.map { it.id })
    }

    @Test
    fun batchSampleKeepsSelectedProfileAndWorkingControls() {
        val selected = ServerNode("selected", "Selected", "vless", "same.example.test", 443, ping = -1L)
        val duplicate = selected.copy(id = "other-profile", protocol = "trojan", ping = 75L)
        val servers = (1..10).map { index ->
            selected.copy(id = "s$index", address = "s$index.example.test", ping = if (index <= 5) -1L else 80L)
        }
        val sample = igareckProbeSample(servers + duplicate + selected, preferredId = selected.id, sampleSize = 5)
        assertEquals(selected.id, sample.first().id)
        assertEquals(2, sample.count { it.ping > 0 })
        assertEquals(1, sample.count { it.address == selected.address })
    }

    @Test
    fun preservesCancellationAndDoesNotTryAnotherProfile() = runBlocking {
        val cancelled = CancellationException("cancelled")
        val attempts = mutableListOf<String>()
        val failure = runCatching {
            selectIgareckStrategy(
                listOf("T1", "T2"),
                beforeAttempt = { _, profile -> attempts += profile },
                start = { throw cancelled },
                measure = { error("Unexpected probe") }
            )
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(cancelled.message, failure?.message)
        assertTrue(failure === cancelled || failure?.cause === cancelled)
        assertEquals(listOf("T1"), attempts)
    }

    @Test
    fun manualCandidatesPrioritizeDiverseGoldenProfilesIncludingT20() {
        val profiles = (1..50).map { "T$it" }
        val candidates = igareckManualStrategyCandidates(profiles, current = "T1", rotation = 0)
        assertEquals("T1", candidates.first())
        assertTrue(candidates.indexOf("T20") in 1..3)
        assertTrue(candidates.containsAll(listOf("T20", "T21", "T22", "T33")))
        assertEquals(candidates.distinct().size, candidates.size)
    }

    @Test
    fun manualModeAllowsHigherCoverageEvenWhenOneBaselineServerDrops() = runBlocking {
        val measurements = listOf(listOf(100L, 120L, -1L, -1L), listOf(25L, -1L, 30L, 40L)).iterator()
        val best = selectIgareckStrategy(
            listOf("T1", "T20"),
            { _, _ -> },
            {},
            { measurements.next() },
            requireNoBaselineRegression = false
        )
        assertEquals(IgareckStrategyResult("T20", 3, 30), best)
    }

    @Test
    fun stopsEarlyWhenFullCoverageIsReached() = runBlocking {
        val attempts = mutableListOf<String>()
        val readings = mapOf(
            "T1" to listOf(100L, -1L, -1L),
            "T20" to listOf(30L, 40L, 50L),
            "T21" to listOf(20L, 25L, 30L)
        )
        var current = "T1"
        val best = selectIgareckStrategy(
            listOf("T1", "T20", "T21"),
            beforeAttempt = { _, p -> attempts += p },
            start = { current = it },
            measure = { readings.getValue(current) },
            stopOnFullCoverage = true
        )
        assertEquals(listOf("T1", "T20"), attempts)
        assertEquals(IgareckStrategyResult("T20", 3, 40), best)
    }

    @Test
    fun batchScanTestsFiveAtATimeAndStopsOnFullCoverage() = runBlocking {
        val batches = mutableListOf<List<String>>()
        var stopped = false
        val candidates = (1..10).map { "T$it" }
        val best = selectIgareckStrategyBatch(
            candidates = candidates,
            batchSize = 5,
            beforeBatch = { batch, _, _ -> batches += batch },
            startBatch = { batch -> batch.withIndex().associate { (i, p) -> p to (20000 + i) } },
            measurePort = { profile, _ ->
                when (profile) {
                    "T1" -> listOf(100L, -1L, -1L)
                    "T4" -> listOf(30L, 40L, 50L)
                    else -> listOf(-1L, -1L, -1L)
                }
            },
            stopBatch = { stopped = true }
        )
        assertEquals(listOf(listOf("T1", "T2", "T3", "T4", "T5")), batches)
        assertEquals(IgareckStrategyResult("T4", 3, 40), best)
        assertTrue(stopped)
    }

    @Test
    fun autoBatchRequiresMinimumGainWithoutLosingWorkingNodes() = runBlocking {
        val measurements = mapOf(
            "T1" to listOf(100L, 110L, -1L, -1L, -1L),
            "T2" to listOf(-1L, 10L, 10L, 10L, 10L),
            "T3" to listOf(20L, 20L, 20L, -1L, -1L),
            "T4" to listOf(80L, 80L, 80L, 80L, -1L)
        )
        suspend fun choose(candidates: List<String>) = selectIgareckStrategyBatch(
            candidates = candidates,
            minimumCoverageGain = 2,
            beforeBatch = { _, _, _ -> },
            startBatch = { batch -> batch.withIndex().associate { (index, profile) -> profile to (20000 + index) } },
            measurePort = { profile, _ -> measurements.getValue(profile) }
        )
        assertEquals("T1", choose(listOf("T1", "T2", "T3"))?.profile)
        assertEquals("T4", choose(measurements.keys.toList())?.profile)
    }

    @Test
    fun autoTuningCandidatesCoverDiverseGoldenProfilesAndBatchRespectsMinBatches() = runBlocking {
        val profiles = (1..50).map { "T$it" }
        val autoCandidates = igareckAutoTuningCandidates(profiles, current = "T1", rotation = 0)
        assertEquals("T1", autoCandidates.first())
        assertEquals(10, autoCandidates.size)
        assertTrue(autoCandidates.containsAll(listOf("T20", "T21", "T22", "T33", "T14")))

        val batches = mutableListOf<List<String>>()
        val best = selectIgareckStrategyBatch(
            candidates = (1..15).map { "T$it" },
            batchSize = 5,
            minBatchesBeforeEarlyStop = 2,
            beforeBatch = { batch, _, _ -> batches += batch },
            startBatch = { batch -> batch.withIndex().associate { (i, p) -> p to (21000 + i) } },
            measurePort = { profile, _ ->
                when (profile) {
                    "T1" -> listOf(300L, 320L, 340L) // Full coverage in batch 1, but slow
                    "T6" -> listOf(40L, 50L, 60L)    // Full coverage in batch 2 (recommended), much faster
                    else -> listOf(-1L, -1L, -1L)
                }
            }
        )
        assertEquals(2, batches.size)
        assertEquals(IgareckStrategyResult("T6", 3, 50), best)
    }

    @Test
    fun backgroundRotationStaysWithinGoldenProfilesWhenEnoughAreAvailable() {
        val profiles = (1..484).map { "T$it" }
        val batches = (0L..31L).map { igareckAutoTuningCandidates(profiles, "T1", it) }
        assertTrue(batches.all { it.size == 10 && it.distinct().size == 10 && it.first() == "T1" })
        val covered = batches.flatten().toSet()
        assertTrue(covered.containsAll(listOf("T38", "T4", "T26", "T17", "T30", "T42", "T10")))
        assertFalse(covered.contains("T224"))
    }

    @Test
    fun tieBreakPrefersPreferredServerAndRecommendedProfileOverSilver() = runBlocking {
        // Equal reachable count (2/3): T1 (recommended, preferred=true) beats faster silver T224 (preferred=false).
        val readings = mapOf(
            "T1" to listOf(120L, 140L, -1L),
            "T224" to listOf(-1L, 30L, 40L)
        )
        var active = "T1"
        val best = selectIgareckStrategy(
            candidates = listOf("T1", "T224"),
            beforeAttempt = { _, _ -> },
            start = { active = it },
            measure = { readings.getValue(active) },
            requireNoBaselineRegression = false
        )
        assertEquals("T1", best?.profile)

        // Even when preferred server works on both, recommended T1 beats slightly faster silver T224 at equal coverage.
        val tieReadings = mapOf(
            "T224" to listOf(40L, 50L, -1L),
            "T1" to listOf(80L, 90L, -1L)
        )
        active = "T224"
        val tieBest = selectIgareckStrategy(
            candidates = listOf("T224", "T1"),
            beforeAttempt = { _, _ -> },
            start = { active = it },
            measure = { tieReadings.getValue(active) },
            requireNoBaselineRegression = false
        )
        assertEquals("T1", tieBest?.profile)
    }

    @Test
    fun batchScanStopsBatchEvenWhenStartBatchThrowsMidway() = runBlocking {
        var stopCalls = 0
        val failure = runCatching {
            selectIgareckStrategyBatch(
                candidates = listOf("T1", "T2", "T3"),
                batchSize = 3,
                beforeBatch = { _, _, _ -> },
                startBatch = { throw IllegalStateException("partial start failure") },
                measurePort = { _, _ -> error("should not measure") },
                stopBatch = { stopCalls++ }
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(1, stopCalls)
    }
}
