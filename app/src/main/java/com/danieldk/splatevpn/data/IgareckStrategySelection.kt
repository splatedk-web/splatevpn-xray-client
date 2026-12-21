package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val IGARECK_SAMPLE_SIZE = 8
internal const val IGARECK_BATCH_SAMPLE_SIZE = 8
internal const val IGARECK_BATCH_SIZE = 5

internal val IGARECK_RECOMMENDED_PROFILES = setOf(
    "T481", "T482", "T1", "T20", "T21", "T22", "T33", "T4", "T14", "T26", "T38", "T6"
)

private val DIVERSE_GOLDEN_PROFILES = listOf(
    "T481", "T20", "T6", "T482", "T21",
    "T22", "T33", "T14", "T38", "T4",
    "T26", "T1", "T17", "T30", "T42", "T10"
)

internal data class IgareckStrategyResult(val profile: String, val reachable: Int, val medianDelayMs: Long) {
    fun improvesOn(other: IgareckStrategyResult): Boolean =
        improvesOn(other, candidatePreferredOk = false, bestPreferredOk = false)

    internal fun improvesOn(
        other: IgareckStrategyResult,
        candidatePreferredOk: Boolean,
        bestPreferredOk: Boolean
    ): Boolean {
        if (reachable != other.reachable) return reachable > other.reachable
        if (candidatePreferredOk != bestPreferredOk) return candidatePreferredOk
        val candRecommended = profile in IGARECK_RECOMMENDED_PROFILES
        val otherRecommended = other.profile in IGARECK_RECOMMENDED_PROFILES
        if (candRecommended != otherRecommended) return candRecommended
        return medianDelayMs < other.medianDelayMs
    }
}

internal data class IgareckStrategyScan(val serversChecked: Int, val best: IgareckStrategyResult?)

internal fun igareckStrategyCandidates(profiles: List<String>, current: String, rotation: Long): List<String> {
    val alternatives = profiles.distinct().filterNot { it == current }
    val rotating = alternatives.drop(1)
    return buildList {
        add(current)
        alternatives.firstOrNull()?.let(::add)
        if (rotating.isNotEmpty()) add(rotating[rotation.mod(rotating.size.toLong()).toInt()])
    }
}

/** Diverse top-performing Golden strategies for background auto-tuning (2 parallel batches = 10 strategies).
 * Falls back to non-Golden profiles only if fewer than 10 Golden profiles are available. */
internal fun igareckAutoTuningCandidates(profiles: List<String>, current: String, rotation: Long): List<String> {
    val distinct = profiles.distinct()
    val available = distinct.toHashSet()
    val prioritized = DIVERSE_GOLDEN_PROFILES.filter { it in available && it != current }
    val extra = distinct.filterNot { it == current || it in prioritized }
    val fixed = prioritized.take(7)
    val rotatingPriority = prioritized.drop(fixed.size)
    return buildList {
        add(current)
        addAll(fixed)
        if (rotatingPriority.isNotEmpty()) {
            val need = minOf(10 - size, rotatingPriority.size)
            val start = rotation.mod(rotatingPriority.size.toLong()).toInt()
            repeat(need) { offset ->
                add(rotatingPriority[(start + offset) % rotatingPriority.size])
            }
        }
        if (size < 10 && extra.isNotEmpty()) {
            val start = rotation.mod(extra.size.toLong()).toInt()
            repeat(minOf(10 - size, extra.size)) { offset ->
                add(extra[(start + offset) % extra.size])
            }
        }
    }
}

internal fun igareckManualStrategyCandidates(profiles: List<String>, current: String, rotation: Long): List<String> {
    val distinct = profiles.distinct()
    val available = distinct.toHashSet()
    val prioritized = DIVERSE_GOLDEN_PROFILES.filter { it in available && it != current }
    val otherGolden = (1..45).map { "T$it" }.filter { it in available && it != current && it !in prioritized }
    val silver = distinct.filterNot { it == current || it in prioritized || it in otherGolden }
    return buildList {
        add(current)
        addAll(prioritized)
        addAll(otherGolden)
        if (silver.isNotEmpty()) {
            val startIdx = rotation.mod(silver.size.toLong()).toInt()
            val silverPickCount = minOf(5, silver.size)
            val step = (silver.size / silverPickCount).coerceAtLeast(1)
            for (i in 0 until silverPickCount) {
                add(silver[(startIdx + i * step) % silver.size])
            }
        }
    }
}

internal fun igareckProbeSample(
    nodes: List<ServerNode>, preferredId: String?, sampleSize: Int = IGARECK_SAMPLE_SIZE
): List<ServerNode> {
    fun endpoint(server: ServerNode) = server.address.trim().lowercase().removeSuffix(".") to server.port
    val preferred = nodes.firstOrNull { it.id == preferredId }
    val remaining = if (preferred == null) nodes else nodes.filter { endpoint(it) != endpoint(preferred) }
    val ordered = (listOfNotNull(preferred) + remaining).sortedWith(
        compareBy<ServerNode> { it.id != preferredId }.thenBy { endpoint(it).hashCode() }
    )
    val (failed, other) = ordered.partition { it.ping < 0 }
    val hard = protocolDiverseCandidates(failed.distinctBy(::endpoint))
    val controls = protocolDiverseCandidates(other.sortedBy { it.ping == 0L && it.id != preferredId }.distinctBy(::endpoint))
    val controlEndpoints = controls.mapTo(hashSetOf(), ::endpoint)
    val distinctFailures = hard.filterNot { endpoint(it) in controlEndpoints }
    val failuresBudget = (sampleSize + 1) / 2
    val controlsBudget = sampleSize / 2
    return (distinctFailures.take(failuresBudget) + controls.take(controlsBudget) +
        distinctFailures.drop(failuresBudget) + controls.drop(controlsBudget))
        .sortedBy { it.id != preferredId }
        .take(sampleSize)
}

private fun preservesStrategyCoverage(
    measurements: List<Long>, baseline: List<Long>?, minimumGain: Int, requireNoRegression: Boolean
): Boolean {
    if (baseline == null) return minimumGain == 0
    if (measurements.size != baseline.size) return false
    if (measurements.count { it > 0 } - baseline.count { it > 0 } < minimumGain) return false
    return !requireNoRegression || baseline.indices.none { baseline[it] > 0 && measurements[it] <= 0 }
}

internal suspend fun selectIgareckStrategy(
    candidates: List<String>,
    beforeAttempt: (index: Int, profile: String) -> Unit,
    start: suspend (String) -> Unit,
    measure: suspend () -> List<Long>,
    minimumCoverageGain: Int = 0,
    requireNoBaselineRegression: Boolean = true,
    stopOnFullCoverage: Boolean = false,
    keepScanning: () -> Boolean = { true },
    remainingBudgetMs: () -> Long = { Long.MAX_VALUE }
): IgareckStrategyResult? {
    var best: IgareckStrategyResult? = null
    var bestPreferredOk = false
    var baseline: List<Long>? = null
    var started = false
    var firstFailure: Exception? = null
    for ((index, profile) in candidates.withIndex()) {
        if (!keepScanning() || remainingBudgetMs() <= 0) break
        beforeAttempt(index, profile)
        try {
            val startedInTime = withTimeoutOrNull(remainingBudgetMs()) {
                start(profile)
                true
            } ?: false
            if (!startedInTime) break
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (firstFailure == null) firstFailure = error
            continue
        }
        started = true
        if (!keepScanning()) break
        val measurements = withTimeoutOrNull(remainingBudgetMs()) { measure() } ?: break
        if (!keepScanning()) break
        if (index == 0) baseline = measurements
        val delays = measurements.filter { it > 0 }.sorted()
        if (delays.isEmpty()) continue
        if (index > 0 && !preservesStrategyCoverage(measurements, baseline, minimumCoverageGain, requireNoBaselineRegression)) continue
        val result = IgareckStrategyResult(
            profile, delays.size, (delays[delays.lastIndex / 2] + delays[delays.size / 2]) / 2
        )
        val preferredOk = measurements.firstOrNull()?.let { it > 0 } == true
        val previous = best
        if (previous == null || result.improvesOn(previous, preferredOk, bestPreferredOk)) {
            best = result
            bestPreferredOk = preferredOk
        }
        if (stopOnFullCoverage && delays.size == measurements.size && best == result) break
    }
    if (!started && firstFailure != null) {
        throw IllegalStateException("Не удалось запустить стратегии Anti-DPI", firstFailure)
    }
    return best
}

internal suspend fun selectIgareckStrategyBatch(
    candidates: List<String>,
    batchSize: Int = IGARECK_BATCH_SIZE,
    minBatchesBeforeEarlyStop: Int = 1,
    minimumCoverageGain: Int = 0,
    beforeBatch: (batch: List<String>, checkedCount: Int, totalCount: Int) -> Unit,
    startBatch: suspend (List<String>) -> Map<String, Int>,
    measurePort: suspend (profile: String, port: Int) -> List<Long>,
    stopBatch: suspend () -> Unit = {},
    keepScanning: () -> Boolean = { true },
    remainingBudgetMs: () -> Long = { Long.MAX_VALUE }
): IgareckStrategyResult? {
    var best: IgareckStrategyResult? = null
    var bestPreferredOk = false
    var started = false
    var attemptedStart = false
    var firstFailure: Exception? = null
    var checked = 0
    var completedBatches = 0
    val original = candidates.firstOrNull()
    var baseline: List<Long>? = null
    val batches = candidates.distinct().chunked(batchSize.coerceIn(1, IGARECK_BATCH_SIZE))
    try {
        for (batch in batches) {
            if (!keepScanning() || remainingBudgetMs() <= 0) break
            beforeBatch(batch, checked, candidates.size)
            val ports = try {
                attemptedStart = true
                withTimeoutOrNull(remainingBudgetMs()) { startBatch(batch) } ?: break
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (firstFailure == null) firstFailure = error
                checked += batch.size
                continue
            }
            started = true
            if (!keepScanning()) break
            val batchResults = withTimeoutOrNull(remainingBudgetMs()) {
                coroutineScope {
                    batch.mapNotNull { profile ->
                        val port = ports[profile] ?: return@mapNotNull null
                        async { profile to measurePort(profile, port) }
                    }.awaitAll()
                }
            } ?: break
            if (!keepScanning()) break
            checked += batch.size
            completedBatches++
            var fullCoverageReached = false
            for ((profile, measurements) in batchResults) {
                if (profile == original) baseline = measurements
                else if (!preservesStrategyCoverage(measurements, baseline, minimumCoverageGain, requireNoRegression = true)) continue
                val delays = measurements.filter { it > 0 }.sorted()
                if (delays.isEmpty()) continue
                val result = IgareckStrategyResult(
                    profile, delays.size, (delays[delays.lastIndex / 2] + delays[delays.size / 2]) / 2
                )
                val preferredOk = measurements.firstOrNull()?.let { it > 0 } == true
                val previous = best
                if (previous == null || result.improvesOn(previous, preferredOk, bestPreferredOk)) {
                    best = result
                    bestPreferredOk = preferredOk
                }
                if (delays.size == measurements.size) {
                    fullCoverageReached = true
                }
            }
            if (fullCoverageReached && completedBatches >= minBatchesBeforeEarlyStop) break
        }
    } finally {
        if (attemptedStart) {
            withContext(NonCancellable) {
                runCatching { stopBatch() }
            }
        }
    }
    if (!started && firstFailure != null) {
        throw IllegalStateException("Не удалось запустить стратегии Anti-DPI", firstFailure)
    }
    return best
}
