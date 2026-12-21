package com.danieldk.splatevpn.data

import kotlin.math.ln
import kotlin.math.sqrt

enum class ScoringPriority { LATENCY, SPEED, BALANCED }

data class CandidateObservation(
    val rttEwmaMs: Double? = null,
    val recentRttsMs: List<Long> = emptyList(),
    val speedEwmaMbps: Double? = null,
    val bootstrapEwmaMs: Double? = null,
    val reliability: Double = 0.75,
    val trials: Int = 0,
    val lastUpdatedMs: Long = 0L
) {
    /** Approximate p95 - p50 spread in milliseconds across recent RTT samples. */
    fun jitterMs(): Double {
        if (recentRttsMs.size < 2) return 0.0
        val sorted = recentRttsMs.sorted()
        val p50 = sorted[(sorted.size - 1) / 2].toDouble()
        // Nearest rank: flooring (n-1)*.95 misses the largest sample in every 12-value window.
        val p95 = sorted[(sorted.size * 95 + 99) / 100 - 1].toDouble()
        return (p95 - p50).coerceAtLeast(0.0)
    }
}

/**
 * Unified Adaptive Scoring Engine (#8, #9, #12, #33) shared across Tor bridges, VPN nodes,
 * and SmartDNS providers. Combines EWMA RTT/throughput, jitter penalty, partial-progress
 * reliability feedback, and UCB1 exploration bonus.
 */
class AdaptiveScoringEngine(
    private val ewmaAlpha: Double = 0.35,
    private val explorationWeight: Double = 0.12,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private val observations = linkedMapOf<String, CandidateObservation>()
    private var totalTrials: Long = 0L

    @Synchronized
    fun recordLatency(candidateId: String, rttMs: Long) {
        if (rttMs <= 0L) return
        val prev = observations[candidateId] ?: CandidateObservation()
        val nextEwma = prev.rttEwmaMs?.let { it * (1.0 - ewmaAlpha) + rttMs * ewmaAlpha } ?: rttMs.toDouble()
        observations[candidateId] = prev.copy(
            rttEwmaMs = nextEwma,
            recentRttsMs = (prev.recentRttsMs + rttMs).takeLast(12),
            lastUpdatedMs = clockMs()
        )
    }

    @Synchronized
    fun recordSpeed(candidateId: String, mbps: Double) {
        if (!mbps.isFinite() || mbps <= 0.0) return
        val prev = observations[candidateId] ?: CandidateObservation()
        val nextEwma = prev.speedEwmaMbps?.let { it * (1.0 - ewmaAlpha) + mbps * ewmaAlpha } ?: mbps
        observations[candidateId] = prev.copy(
            speedEwmaMbps = nextEwma,
            lastUpdatedMs = clockMs()
        )
    }

    @Synchronized
    fun recordSuccess(candidateId: String, bootstrapMs: Long? = null) {
        totalTrials++
        val prev = observations[candidateId] ?: CandidateObservation()
        val nextReliability = (prev.reliability * 0.75 + 0.25).coerceIn(0.05, 1.0)
        val nextBootstrap = if (bootstrapMs != null && bootstrapMs > 0L) {
            prev.bootstrapEwmaMs?.let { it * (1.0 - ewmaAlpha) + bootstrapMs * ewmaAlpha } ?: bootstrapMs.toDouble()
        } else prev.bootstrapEwmaMs
        observations[candidateId] = prev.copy(
            bootstrapEwmaMs = nextBootstrap,
            reliability = nextReliability,
            trials = prev.trials + 1,
            lastUpdatedMs = clockMs()
        )
    }

    /**
     * Partial Progress Feedback (#12):
     * A bridge that failed at 85% bootstrap receives a much smaller reliability penalty than one
     * that failed at 5% with a fatal refusal/identity error.
     */
    @Synchronized
    fun recordFailure(candidateId: String, progressPercent: Int = 0, fatal: Boolean = false) {
        totalTrials++
        val prev = observations[candidateId] ?: CandidateObservation()
        val progressFactor = (progressPercent.coerceIn(0, 100) / 100.0)
        val penaltyMultiplier = when {
            fatal -> 0.35
            progressPercent >= 70 -> 0.85
            progressPercent >= 25 -> 0.65
            else -> 0.45 + 0.20 * progressFactor
        }
        val nextReliability = (prev.reliability * penaltyMultiplier).coerceIn(0.02, 1.0)
        observations[candidateId] = prev.copy(
            reliability = nextReliability,
            trials = prev.trials + 1,
            lastUpdatedMs = clockMs()
        )
    }

    @Synchronized
    fun observationOf(candidateId: String): CandidateObservation? = observations[candidateId]

    /**
     * Computes composite score in [0..~1.3]:
     * Higher is better. Includes UCB1 exploration bonus for under-sampled candidates.
     */
    @Synchronized
    fun score(
        candidateId: String,
        priority: ScoringPriority = ScoringPriority.BALANCED,
        includeExploration: Boolean = true,
        transportBoost: Double = 1.0
    ): Double {
        val obs = observations[candidateId] ?: CandidateObservation()
        val rttScore = obs.rttEwmaMs?.let { rtt ->
            val effectiveRtt = rtt + obs.jitterMs() * 0.5
            1.0 / (1.0 + effectiveRtt / 250.0)
        } ?: 0.40
        val speedScore = obs.speedEwmaMbps?.let { mbps ->
            (mbps / (mbps + 4.0)).coerceIn(0.0, 1.0)
        } ?: 0.35
        val bootstrapScore = obs.bootstrapEwmaMs?.let { ms ->
            1.0 / (1.0 + ms / 10_000.0)
        } ?: 0.50

        val baseQuality = when (priority) {
            ScoringPriority.LATENCY -> 0.50 * rttScore + 0.15 * speedScore + 0.15 * bootstrapScore + 0.20 * obs.reliability
            ScoringPriority.SPEED -> 0.15 * rttScore + 0.55 * speedScore + 0.10 * bootstrapScore + 0.20 * obs.reliability
            ScoringPriority.BALANCED -> 0.30 * rttScore + 0.35 * speedScore + 0.15 * bootstrapScore + 0.20 * obs.reliability
        }
        val exploration = if (includeExploration && totalTrials > 0L) {
            explorationWeight * sqrt(ln(totalTrials.toDouble() + 1.0) / (obs.trials.toDouble() + 1.0))
        } else 0.0
        return (baseQuality * transportBoost.coerceIn(0.2, 2.0)) + exploration
    }

    @Synchronized
    fun rank(
        candidateIds: List<String>,
        priority: ScoringPriority = ScoringPriority.BALANCED,
        includeExploration: Boolean = true,
        transportBoostOf: (String) -> Double = { 1.0 }
    ): List<String> = candidateIds.sortedByDescending {
        score(it, priority, includeExploration, transportBoostOf(it))
    }

    @Synchronized
    fun forget(id: String) {
        totalTrials = (totalTrials - (observations.remove(id)?.trials ?: 0)).coerceAtLeast(0L)
    }

    @Synchronized
    internal fun restore(record: PersistedNodeQuality) {
        forget(record.serverId)
        val trials = record.trials.coerceIn(0, 10_000)
        observations[record.serverId] = CandidateObservation(
            rttEwmaMs = record.rttEwmaMs.takeIf { it.isFinite() && it > 0.0 },
            reliability = record.reliability.takeIf { it.isFinite() }?.coerceIn(0.02, 1.0) ?: 0.75,
            trials = trials
        )
        totalTrials += trials
    }

    @Synchronized
    fun clear() {
        observations.clear()
        totalTrials = 0L
    }
}

/** Lower is better. Missing speed is neutral for adaptive mode and costly for video. */
internal fun profileCost(metric: BalancerMetric, delay: Long, base: Long, obs: CandidateObservation?,
                         speed: Double? = obs?.speedEwmaMbps): Long {
    if (!metric.weighted || base >= Long.MAX_VALUE / 4 || delay <= 0) return base
    val jitter = obs?.jitterMs() ?: 0.0
    val reliability = obs?.reliability ?: 0.75
    val stable = base.coerceAtMost(10000).toDouble()
    val rtt = ((obs?.rttEwmaMs ?: delay.toDouble()) + delay) / 2
    val loss = 1000 * (1 - reliability)
    val startup = obs?.bootstrapEwmaMs ?: rtt
    val transfer = speed?.takeIf { it.isFinite() && it > 0 }?.let { 1200 / (1 + it / 4) }
        ?: if (metric == BalancerMetric.VIDEO) 1200.0 else 300.0
    val score = when (metric) {
        BalancerMetric.GAMING -> .15 * stable + .35 * rtt + .35 * jitter + .1 * loss + .05 * startup
        BalancerMetric.VIDEO -> .2 * stable + .05 * rtt + .5 * transfer + .1 * jitter + .1 * loss + .05 * startup
        BalancerMetric.ECONOMY -> .45 * stable + .15 * rtt + .3 * loss + .1 * startup
        else -> {
            val unstable = jitter > rtt / 2 || reliability < .8
            .3 * stable + .2 * rtt + (if (unstable) .05 else .2) * transfer +
                .15 * jitter + (if (unstable) .25 else .1) * loss + .05 * startup
        }
    }
    return score.toLong().coerceAtLeast(1)
}
