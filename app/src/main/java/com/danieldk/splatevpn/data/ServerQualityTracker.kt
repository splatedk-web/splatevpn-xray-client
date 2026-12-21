package com.danieldk.splatevpn.data

import kotlin.math.abs

enum class NodeHealthState {
    HEALTHY,
    DEGRADED,
    QUARANTINED,
    HALF_OPEN
}

enum class FailureReason(
    val quarantineMultiplier: Long,
    val progressPercent: Int,
    val fatal: Boolean
) {
    TIMEOUT(1L, progressPercent = 50, fatal = false),
    DPI_PAYLOAD_CUTOFF(2L, progressPercent = 40, fatal = false),
    TLS_HANDSHAKE(2L, progressPercent = 25, fatal = false),
    HTTP_REJECTED(2L, progressPercent = 60, fatal = false),
    TCP_UNREACHABLE(3L, progressPercent = 0, fatal = true),
    STALL_BLACKHOLE(2L, progressPercent = 30, fatal = false),
    UNKNOWN(1L, progressPercent = 25, fatal = false)
}

/** Only end-to-end HTTP successes count as verified; TCP latency is never proof of health. */
internal class ServerQualityTracker(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private data class Quality(
        var mean: Double = 0.0,
        var jitter: Double = 0.0,
        var successes: Int = 0,
        var failures: Int = 0,
        var lastSuccess: Long = Long.MIN_VALUE,
        var lastFailure: Long = Long.MIN_VALUE,
        var retryAfter: Long = Long.MIN_VALUE,
        var lastFailureReason: FailureReason = FailureReason.UNKNOWN,
        var lastSpeedSample: Long = Long.MIN_VALUE,
        var lastSuccessWallMs: Long = 0L,
        var stableSessionMinutes: Int = 0
    )

    private val history = mutableMapOf<String, Quality>()
    private val recoveryUntil = mutableMapOf<String, Long>()
    private val recoveryAttempt = mutableMapOf<String, Long>()
    private var networkKey: Long? = null
    private var activeFingerprint: String = "none"
    private var persistentStore: NetworkQualityStore? = null

    /** Unified EWMA / jitter / reliability / UCB1 scoring engine shared with VPN balancer ranking. */
    val scoringEngine = AdaptiveScoringEngine(clockMs = clock)

    @Synchronized
    fun attachPersistentStore(store: NetworkQualityStore) {
        persistentStore = store
    }

    @Synchronized
    fun onNetworkChanged(key: Long?, fingerprint: String? = null) {
        val nextFp = fingerprint?.takeIf { it.isNotBlank() && !it.endsWith("_unknown") } ?: "none"
        val identityChanged = nextFp != "none" && activeFingerprint != "none" && nextFp != activeFingerprint
        if (key != networkKey || identityChanged) {
            history.clear()
            recoveryUntil.clear()
            recoveryAttempt.clear()
            scoringEngine.clear()
            networkKey = key
            activeFingerprint = nextFp
            if (nextFp != "none") {
                restorePersistedNetworkLocked(nextFp)
            }
        } else if (nextFp != "none" && nextFp != activeFingerprint) {
            activeFingerprint = nextFp
            if (history.isEmpty()) {
                restorePersistedNetworkLocked(nextFp)
            }
        }
    }

    private fun restorePersistedNetworkLocked(fingerprint: String) {
        val store = persistentStore ?: return
        val records = store.snapshotForNetwork(fingerprint)
        for ((id, rec) in records) {
            scoringEngine.restore(rec)
            // Restore history without awarding a new successful tunnel check.
            if (id !in history && rec.rttEwmaMs > 0.0) {
                history[id] = Quality(
                    mean = rec.rttEwmaMs,
                    jitter = rec.jitterMs,
                    lastSuccessWallMs = rec.lastSuccessWallMs,
                    // A previous session's failure count must not escalate a first failure on reconnect.
                    failures = 0
                )
            }
        }
    }

    @Synchronized
    fun forget(id: String) {
        history.remove(id)
        scoringEngine.forget(id)
        persistentStore?.forget(id)
        recoveryUntil.remove(id)
        recoveryAttempt.remove(id)
    }

    @Synchronized
    fun clear() {
        history.clear()
        recoveryUntil.clear()
        recoveryAttempt.clear()
        scoringEngine.clear()
    }

    /** Bounded half-open probes. Quarantine ends only after verified success. */
    @Synchronized
    fun recoveryCandidates(allowed: Set<String>, limit: Int = 2): Set<String> {
        val now = clock()
        val active = allowed.filter { now < (recoveryUntil[it] ?: Long.MIN_VALUE) }.take(limit)
        val next = allowed.filter { it !in active && now - (recoveryAttempt[it] ?: history[it]?.lastFailure ?: now) >= 10_000L }
            .sortedBy { recoveryAttempt[it] ?: history[it]?.lastFailure ?: Long.MIN_VALUE }
            .take(limit - active.size)
        next.forEach {
            recoveryAttempt[it] = now
            recoveryUntil[it] = now + 30_000L
        }
        return (active + next).toSet()
    }

    @Synchronized
    fun canProbe(id: String): Boolean = !isQuarantined(id) || clock() < (recoveryUntil[id] ?: Long.MIN_VALUE)

    @Synchronized
    fun healthStateOf(id: String): NodeHealthState {
        val now = clock()
        if (isQuarantined(id)) {
            return if (now < (recoveryUntil[id] ?: Long.MIN_VALUE)) NodeHealthState.HALF_OPEN else NodeHealthState.QUARANTINED
        }
        val q = history[id] ?: return NodeHealthState.HEALTHY
        if (q.failures > 0 && now - q.lastFailure <= 300_000L) return NodeHealthState.DEGRADED
        if (q.jitter > 120.0 || q.mean > 450.0) return NodeHealthState.DEGRADED
        return NodeHealthState.HEALTHY
    }

    @Synchronized
    fun lastFailureReasonOf(id: String): FailureReason? = history[id]?.takeIf { it.failures > 0 }?.lastFailureReason

    @Synchronized
    fun recordSuccess(id: String, delayMs: Long) {
        if (delayMs <= 0) return
        val now = clock()
        val quality = history.getOrPut(id) { Quality() }
        recoveryUntil.remove(id)
        if (quality.successes > 0 && now - quality.lastSuccess !in 0..300_000L) {
            scoringEngine.forget(id)
            quality.stableSessionMinutes = 0
            quality.lastSpeedSample = Long.MIN_VALUE
        }
        if (quality.successes == 0 || now - quality.lastSuccess !in 0..300_000L) {
            quality.mean = delayMs.toDouble()
            quality.jitter = 0.0
            quality.successes = 0
        } else {
            quality.jitter = quality.jitter * 0.7 + abs(delayMs - quality.mean) * 0.3
            quality.mean = quality.mean * 0.7 + delayMs * 0.3
        }
        quality.successes++
        quality.lastSuccess = now
        quality.lastSuccessWallMs = System.currentTimeMillis()
        quality.retryAfter = Long.MIN_VALUE
        // A single good response does not erase recent flapping history.
        if (quality.failures > 0 && now - quality.lastFailure > 300_000L) quality.failures--

        scoringEngine.recordLatency(id, delayMs)
        scoringEngine.recordSuccess(id)
        persistLocked(id, quality)
    }

    @Synchronized
    fun recordSpeed(id: String, mbps: Double, checkedAt: Long) {
        if (!mbps.isFinite() || mbps <= 0.0) return
        val quality = history.getOrPut(id) { Quality() }
        if (checkedAt <= quality.lastSpeedSample) return
        quality.lastSpeedSample = checkedAt
        scoringEngine.recordSpeed(id, mbps)
    }

    @Synchronized
    fun recordSessionStability(id: String, stableMinutes: Int) {
        if (stableMinutes <= 0) return
        val quality = history.getOrPut(id) { Quality() }
        quality.stableSessionMinutes = (quality.stableSessionMinutes + stableMinutes).coerceAtMost(240)
        scoringEngine.recordSuccess(id)
    }

    @Synchronized
    fun recordFailure(id: String, reason: FailureReason = FailureReason.UNKNOWN) {
        val now = clock()
        recoveryUntil.remove(id)
        recoveryAttempt[id] = now
        val quality = history.getOrPut(id) { Quality() }
        if (quality.failures > 0 && now - quality.lastFailure > 600_000L) quality.failures = 0
        quality.failures = (quality.failures + 1).coerceAtMost(5)
        quality.lastFailure = now
        quality.lastFailureReason = reason
        quality.stableSessionMinutes = (quality.stableSessionMinutes / 2).coerceAtLeast(0)
        val baseBackoff = (60_000L shl (quality.failures - 1).coerceIn(0, 4)).coerceAtMost(300_000L)
        val scaledBackoff = (baseBackoff * reason.quarantineMultiplier).coerceAtMost(
            if (reason == FailureReason.UNKNOWN || reason == FailureReason.TIMEOUT) 300_000L else 600_000L
        )
        quality.retryAfter = now + scaledBackoff

        scoringEngine.recordFailure(id, progressPercent = reason.progressPercent, fatal = reason.fatal)
        persistLocked(id, quality)
    }

    @Synchronized
    fun unmarkQuarantine(id: String) {
        history[id]?.let {
            it.retryAfter = Long.MIN_VALUE
            it.failures = 0
        }
        recoveryUntil.remove(id)
    }

    private fun persistLocked(id: String, quality: Quality) {
        val store = persistentStore ?: return
        val fp = activeFingerprint
        if (fp.isBlank() || fp == "none") return
        val obs = scoringEngine.observationOf(id)
        store.upsert(
            fp,
            PersistedNodeQuality(
                serverId = id,
                rttEwmaMs = quality.mean,
                jitterMs = quality.jitter,
                reliability = obs?.reliability ?: 0.75,
                trials = obs?.trials ?: quality.successes,
                failures = quality.failures,
                lastSuccessWallMs = quality.lastSuccessWallMs
            )
        )
    }

    @Synchronized
    fun now(): Long = clock()

    /** Allow Stage 2 slow-network fallback to re-probe nodes that only failed the strict Stage 1 timeout. */
    @Synchronized
    fun releaseRecentQuarantine(sinceMs: Long) {
        history.values.forEach { quality ->
            if (quality.lastFailure >= sinceMs && quality.lastFailureReason == FailureReason.TIMEOUT) {
                quality.retryAfter = Long.MIN_VALUE
            }
        }
    }

    @Synchronized
    fun isQuarantined(id: String): Boolean =
        history[id]?.let { clock() < it.retryAfter } ?: false

    @Synchronized
    fun quarantinedCount(): Int {
        val now = clock()
        return history.values.count { now < it.retryAfter }
    }

    @Synchronized
    fun hasFreshSuccess(id: String, maxAgeMs: Long = 60_000L): Boolean =
        history[id]?.let {
            it.successes > 0 && it.lastSuccess > it.lastFailure &&
                clock() - it.lastSuccess <= maxAgeMs && !isQuarantined(id)
        } ?: false

    @Synchronized
    fun metricCost(id: String, delay: Long, metric: BalancerMetric, active: Boolean = false): Long {
        val base = score(id, delay, active, stability = metric == BalancerMetric.STABILITY || metric.weighted)
        return profileCost(metric, delay, base, scoringEngine.observationOf(id))
    }

    fun adaptiveScore(
        id: String,
        priority: ScoringPriority = ScoringPriority.BALANCED,
        includeExploration: Boolean = true
    ): Double = scoringEngine.score(id, priority = priority, includeExploration = includeExploration)

    @Synchronized
    fun recentLatencies(id: String): List<Long> {
        val q = history[id] ?: return emptyList()
        if (q.successes == 0 || clock() - q.lastSuccess !in 0..300_000L) return emptyList()
        return scoringEngine.observationOf(id)?.recentRttsMs.orEmpty()
    }

    @Synchronized
    fun score(id: String, latestDelayMs: Long, active: Boolean = false, stability: Boolean = false): Long {
        if (latestDelayMs <= 0 || isQuarantined(id)) return Long.MAX_VALUE
        val now = clock()
        val quality = history[id]
        val recent = quality != null && quality.successes > 0 && now - quality.lastSuccess <= 300_000L
        var score = if (recent) {
            quality!!.mean * 0.7 + latestDelayMs * 0.3 + quality.jitter * 1.5
        } else latestDelayMs.toDouble()
        if (stability) {
            val observation = scoringEngine.observationOf(id)
            val samples = recentLatencies(id)
            if (samples.size >= 3 && observation != null) {
                // A solitary outlier should matter less than a repeatedly slow tail.
                val sorted = samples.sorted()
                val median = sorted[(sorted.size - 1) / 2].toDouble()
                val repeatedSpread = sorted[sorted.lastIndex - 1] - median
                val jitter = minOf(observation.jitterMs(), repeatedSpread + 25.0)
                val reliabilityCost = (1.0 - observation.reliability) * 300.0
                score = median * 0.7 + latestDelayMs * 0.3 + jitter * 2 + reliabilityCost
            } else {
                // A single fast sample is not evidence of stability.
                score += (3 - samples.size) * 35.0
            }
        }
        if (quality != null && quality.failures > 0 && now - quality.lastFailure in 0..300_000L) {
            val reasonFactor = if (quality.lastFailureReason == FailureReason.DPI_PAYLOAD_CUTOFF ||
                quality.lastFailureReason == FailureReason.STALL_BLACKHOLE
            ) 1.35 else 1.0
            score += quality.failures * 180.0 * reasonFactor
        }
        // Small stability bonus for proven long-lived sessions without breaking fresh-node scoring.
        if (recent && quality != null && quality.stableSessionMinutes >= 10) {
            score -= (quality.stableSessionMinutes * 0.4).coerceAtMost(20.0)
        }
        if (score > 300.0) score += (score - 300.0) * 0.5
        if (active) score -= (score * 0.10).coerceAtMost(25.0)
        return score.toLong().coerceAtLeast(1L)
    }
}
