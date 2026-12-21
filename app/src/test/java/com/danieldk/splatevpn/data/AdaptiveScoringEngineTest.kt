package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class AdaptiveScoringEngineTest {
    @Test fun ewmaAndJitterPenalizeUnstableLatency() {
        val engine = AdaptiveScoringEngine()
        repeat(5) { engine.recordLatency("stable", 100L) }
        listOf(100L, 100L, 100L, 100L, 900L).forEach { engine.recordLatency("jittery", it) }

        val stableScore = engine.score("stable", ScoringPriority.LATENCY, includeExploration = false)
        val jitteryScore = engine.score("jittery", ScoringPriority.LATENCY, includeExploration = false)
        assertTrue("Stable latency must outrank jittery bridge", stableScore > jitteryScore)
    }

    @Test fun partialProgressFeedbackPenalizesEarlyFatalMoreThanLateTimeout() {
        val engine = AdaptiveScoringEngine()
        engine.recordFailure("late-stall", progressPercent = 85, fatal = false)
        engine.recordFailure("early-refused", progressPercent = 5, fatal = true)

        val lateRel = engine.observationOf("late-stall")!!.reliability
        val earlyRel = engine.observationOf("early-refused")!!.reliability
        assertTrue("85% stall should keep higher reliability than 5% fatal refusal", lateRel > earlyRel)
    }

    @Test fun ucb1ExplorationBoostsUnsampledCandidates() {
        val engine = AdaptiveScoringEngine(explorationWeight = 0.20)
        repeat(20) {
            engine.recordSuccess("veteran", bootstrapMs = 8_000L)
            engine.recordLatency("veteran", 250L)
        }
        val withExploration = engine.score("newcomer", ScoringPriority.BALANCED, includeExploration = true)
        val withoutExploration = engine.score("newcomer", ScoringPriority.BALANCED, includeExploration = false)
        assertTrue("UCB1 must add a positive exploration bonus for unsampled candidates", withExploration > withoutExploration)
    }

    @Test fun speedPriorityRanksHigherThroughputFirst() {
        val engine = AdaptiveScoringEngine()
        engine.recordSpeed("fast", 12.0)
        engine.recordLatency("fast", 220L)
        engine.recordSpeed("slow", 0.6)
        engine.recordLatency("slow", 80L)

        val ranked = engine.rank(listOf("slow", "fast"), ScoringPriority.SPEED, includeExploration = false)
        assertEquals(listOf("fast", "slow"), ranked)
    }
}
