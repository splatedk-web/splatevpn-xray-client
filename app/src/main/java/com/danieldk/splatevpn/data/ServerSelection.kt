package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.joinAll

internal fun stabilityImproves(current: Long, candidate: Long, currentCost: Long, candidateCost: Long,
                               minMsSaved: Long, minRatio: Float): Boolean =
    current > 0 && candidate > 0 && currentCost != Long.MAX_VALUE && candidateCost != Long.MAX_VALUE &&
        candidate <= current.coerceAtMost(60_000) + maxOf(100L, current / 2) &&
        latencyImproves(currentCost, candidateCost, minMsSaved, minRatio)

/**
 * Early-exit score threshold scaled to the active metric's scoring space:
 * - DOWNLOAD uses downloadCandidateScore (~1_000_000 / Mbps => <= 25_000 is ~40+ Mbps).
 * - VIDEO uses profileCost (~100..1200 => <= 150 is ~25-30+ Mbps with low RTT/jitter).
 */
internal fun balancerEarlyExitScore(
    metric: BalancerMetric,
    measureDownload: Boolean,
    hasPreferredCountry: Boolean
): Long {
    if (!measureDownload || hasPreferredCountry) return 0L
    return when (metric) {
        BalancerMetric.DOWNLOAD -> 25_000L
        BalancerMetric.VIDEO -> 150L
        else -> 0L
    }
}

/**
 * Background optimization decision for weighted profileCost metrics (GAMING, VIDEO, ADAPTIVE).
 * Compares composite profileCost improvement while bounding raw latency regression per profile.
 */
internal fun weightedMetricImproves(
    metric: BalancerMetric,
    currentPing: Long,
    candidatePing: Long,
    currentCost: Long,
    candidateCost: Long,
    minMsSaved: Long,
    minRatio: Float
): Boolean {
    if (!metric.weighted || currentPing <= 0 || candidatePing <= 0) return false
    if (currentCost == Long.MAX_VALUE || candidateCost == Long.MAX_VALUE) return false
    val cappedCurrent = currentPing.coerceAtMost(60_000)
    val maxAllowedPing = when (metric) {
        BalancerMetric.GAMING -> cappedCurrent + maxOf(40L, cappedCurrent / 4)
        BalancerMetric.VIDEO -> cappedCurrent + maxOf(150L, cappedCurrent / 2)
        else -> cappedCurrent + maxOf(100L, cappedCurrent / 2)
    }
    return candidatePing <= maxAllowedPing &&
        latencyImproves(currentCost, candidateCost, minMsSaved, minRatio)
}

internal fun latencyImproves(current: Long, candidate: Long, minMsSaved: Long, minRatio: Float): Boolean {
    if (candidate <= 0 || current <= candidate) return false
    val saved = current - candidate
    return saved >= minMsSaved && saved.toFloat() / current >= minRatio
}

/** Bound discovery independently of pool size. Known reserves bypass TCP discovery; UDP profiles skip TCP probing without disabling TCP prefiltering. */
internal suspend fun <T> prefilterBalancerCandidates(
    candidates: List<T>, targetCount: Int, timeoutMs: Long,
    bypass: (T) -> Boolean,
    skipTcp: (T) -> Boolean = { false },
    onTcpFailed: ((T) -> Unit)? = null,
    measure: suspend (T) -> Long
): List<T> {
    if (candidates.size <= targetCount) return candidates
    val (ready, pending) = candidates.partition(bypass)
    if (ready.isNotEmpty()) return (ready + pending).take(targetCount)
    val (udpOnly, tcpCandidates) = pending.partition(skipTcp)
    if (tcpCandidates.isEmpty()) return udpOnly.take(targetCount)
    val responsive = java.util.concurrent.ConcurrentLinkedQueue<Pair<T, Long>>()
    val responsiveCount = AtomicInteger()
    val next = AtomicInteger()
    withTimeoutOrNull(timeoutMs) {
        coroutineScope {
            List(minOf(32, tcpCandidates.size)) {
                launch {
                    while (responsiveCount.get() < targetCount * 2) {
                        val node = tcpCandidates.getOrNull(next.getAndIncrement()) ?: break
                        val ping = measure(node)
                        if (ping > 0) {
                            responsive.add(node to ping)
                            responsiveCount.incrementAndGet()
                        } else {
                            onTcpFailed?.invoke(node)
                        }
                    }
                }
            }.joinAll()
        }
    }
    val preferredTcp = responsive.sortedBy { it.second }.map { it.first }
    return if (preferredTcp.isNotEmpty()) {
        (udpOnly.take(targetCount / 2) + preferredTcp + udpOnly.drop(targetCount / 2)).take(targetCount)
    } else {
        (udpOnly + tcpCandidates).take(targetCount)
    }
}

internal const val UI_REAL_DELAY_TIMEOUT_MS = 4000
internal const val ANTI_DPI_TIMEOUT_BONUS_MS = 1500
internal const val ANTI_DPI_PING_PARALLELISM = MAX_PING_CONCURRENCY
internal const val BALANCER_URGENT_REAL_DELAY_TIMEOUT_MS = 3800
internal const val BALANCER_NORMAL_REAL_DELAY_TIMEOUT_MS = 4500
internal const val BALANCER_FALLBACK_REAL_DELAY_TIMEOUT_MS = 6500

/** Fast primary scan trims blackhole stalls; slow fallback applies only after fast discovery yields no nodes. */
internal fun latencyAllowanceMs(recent: List<Long>): Int {
    if (recent.size < 3) return 0
    val sorted = recent.sorted()
    val median = sorted[(sorted.size - 1) / 2].coerceIn(1L, 2000L)
    // Ignore one isolated stall. Allow extra time for repeatable tail latency.
    val spread = (sorted[sorted.lastIndex - 1].coerceIn(1L, 2000L) - median).coerceAtLeast(0L)
    return ((median - 150).coerceAtLeast(0L) * 2 + spread * 2).coerceAtMost(1500L).toInt()
}

internal fun balancerRealDelayTimeoutMs(
    urgent: Boolean, allowSlowFallback: Boolean = false, recent: List<Long> = emptyList()
): Int = when {
    allowSlowFallback -> BALANCER_FALLBACK_REAL_DELAY_TIMEOUT_MS
    urgent -> BALANCER_URGENT_REAL_DELAY_TIMEOUT_MS + latencyAllowanceMs(recent).coerceAtMost(900)
    else -> BALANCER_NORMAL_REAL_DELAY_TIMEOUT_MS + latencyAllowanceMs(recent)
}

internal fun balancerSelectionBudgetMillis(urgent: Boolean, extended: Boolean): Long =
    if (urgent) {
        if (extended) 40_000L else 30_000L
    } else {
        if (extended) 90_000L else 45_000L
    }

/** Remember attempted profiles across bounded searches, including cancelled/slow probes. */
internal class CandidateDiscoveryRotation {
    private var network: Long? = null
    private var sequence = 0L
    private val attempts = mutableMapOf<String, Long>()

    @Synchronized fun order(nodes: List<ServerNode>, networkKey: Long?, verified: Set<String>,
        recovery: Set<String> = emptySet()): List<ServerNode> {
        if (network != networkKey) { network = networkKey; attempts.clear(); sequence = 0 }
        return nodes.sortedWith(compareBy<ServerNode> { it.id !in recovery }
            .thenBy { it.id !in verified }.thenBy { attempts[it.id] ?: 0L })
    }

    @Synchronized fun started(id: String) { attempts[id] = ++sequence }
}

/** TCP discovers likely candidates; it must never exclude other profiles from HTTPS verification. */
internal fun <T> completeDiscoveryQueue(
    preferred: List<T>,
    all: List<T>,
    deprioritized: Set<T> = emptySet()
): List<T> {
    if (deprioritized.isEmpty()) return (preferred + all).distinct()
    val preferredSet = preferred.toHashSet()
    val (failedPreferred, goodPreferred) = preferred.partition { it in deprioritized }
    val (failedRest, goodRest) = all.filter { it !in preferredSet }.partition { it in deprioritized }
    return (goodPreferred + goodRest + failedPreferred + failedRest).distinct()
}

/** Collect a short comparison window after the first success, then cancel slow failures. */
internal suspend fun <T> selectResponsiveCandidate(
    candidates: List<T>,
    settleMs: Long = 250L,
    parallelism: Int = 4,
    score: (T, Long) -> Long,
    headStartWorkers: Int = 0,
    headStartMs: Long = 350L,
    alwaysCompare: Boolean = false,
    earlyExitScore: Long = 0L,
    minComparisonsForEarlyExit: Int = 2,
    budgetMs: Long = Long.MAX_VALUE,
    measure: suspend (T) -> Long
): Pair<T, Long>? = coroutineScope {
    if (candidates.isEmpty()) return@coroutineScope null
    val workerCount = minOf(candidates.size, parallelism.coerceAtLeast(1))
    val results = Channel<Pair<T, Long>>(minOf(candidates.size, (workerCount * 4).coerceAtLeast(32)))
    val next = AtomicInteger()
    val jobs = List(workerCount) { worker ->
        launch {
            if (headStartWorkers > 0 && worker >= headStartWorkers) delay(headStartMs)
            while (true) {
                val candidate = candidates.getOrNull(next.getAndIncrement()) ?: break
                val ping = try { measure(candidate) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { -1L }
                results.send(candidate to ping)
            }
        }
    }
    try {
        var remaining = candidates.size
        var best: Pair<T, Long>? = null
        var bestScore = Long.MAX_VALUE
        var successes = 0
        // Keep completed results if the discovery budget runs out during comparison.
        withTimeoutOrNull(budgetMs) {
            while (remaining > 0 && best == null) {
                val result = results.receive()
                remaining--
                if (result.second > 0) {
                    best = result
                    bestScore = score(result.first, result.second)
                    successes = 1
                }
            }
            val shouldCompare = best != null && remaining > 0 &&
                (alwaysCompare || bestScore > 85L) &&
                !(earlyExitScore > 0L && successes >= minComparisonsForEarlyExit && bestScore <= earlyExitScore)
            if (shouldCompare) {
                withTimeoutOrNull(settleMs) {
                    while (remaining > 0) {
                        val result = results.receive()
                        remaining--
                        if (result.second > 0) {
                            successes++
                            val candidateScore = score(result.first, result.second)
                            if (candidateScore < bestScore) {
                                best = result
                                bestScore = candidateScore
                            }
                            if (earlyExitScore > 0L && successes >= minComparisonsForEarlyExit && bestScore <= earlyExitScore) {
                                break
                            }
                        }
                        if (remaining.toFloat() / candidates.size < 0.2f) break
                    }
                }
            }
        }
        best
    } finally {
        jobs.forEach { it.cancel() }
        results.close()
    }
}

internal fun diversityBucketKey(address: String): String {
    val clean = address.trim().lowercase().removeSuffix(".").removePrefix("[").removeSuffix("]")
    val ipv4 = clean.split('.')
    if (ipv4.size == 4 && ipv4.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }) {
        return "v4:${ipv4[0]}.${ipv4[1]}"
    }
    if (clean.contains(':')) {
        val parts = clean.split(':').filter { it.isNotEmpty() }
        if (parts.size >= 2) return "v6:${parts[0]}:${parts[1]}"
        return "v6:$clean"
    }
    val labels = clean.split('.').filter { it.isNotEmpty() }
    if (labels.size >= 3) {
        val last = labels.last()
        val prev = labels[labels.size - 2]
        if (last.length == 2 && prev in setOf("co", "com", "org", "net", "gov", "edu")) {
            return "host:${labels.takeLast(3).joinToString(".")}"
        }
        return "host:${labels.takeLast(2).joinToString(".")}"
    }
    return "host:$clean"
}

/** Try independent subnets/hosts first so dozens of profiles on one throttled hoster cannot block discovery. */
internal fun diverseBalancerCandidates(nodes: List<ServerNode>): List<ServerNode> {
    val groups = ArrayDeque(nodes.groupBy { diversityBucketKey(it.address) }.values.map { it.iterator() })
    return buildList(nodes.size) {
        while (groups.isNotEmpty()) {
            val group = groups.removeFirst()
            add(group.next())
            if (group.hasNext()) groups.addLast(group)
        }
    }
}

/** Give different transports a first-wave slot, retaining endpoint diversity within each transport. */
internal fun protocolDiverseCandidates(nodes: List<ServerNode>): List<ServerNode> {
    val groups = ArrayDeque(nodes.groupBy { it.protocol.lowercase() }.values.map { diverseBalancerCandidates(it).iterator() })
    return buildList(nodes.size) {
        while (groups.isNotEmpty()) {
            val group = groups.removeFirst()
            add(group.next())
            if (group.hasNext()) groups.addLast(group)
        }
    }
}

/**
 * Selects a warm-standby probe batch prioritizing nodes whose /24 subnet/host bucket and protocol
 * are not already covered by the active server or existing warm reserves, so a single hoster or
 * transport outage cannot take down both primary and standby simultaneously.
 */
internal fun selectDiverseStandbyPool(
    candidates: List<ServerNode>,
    coveredBuckets: Set<String>,
    coveredProtocols: Set<String>,
    limit: Int
): List<ServerNode> {
    if (candidates.isEmpty() || limit <= 0) return emptyList()
    val picked = ArrayList<ServerNode>(minOf(limit, candidates.size))
    val usedIds = HashSet<String>()
    val seenBuckets = coveredBuckets.toMutableSet()
    val seenProtocols = coveredProtocols.toMutableSet()

    // Pass 1: novel subnet/host AND novel protocol
    for (node in candidates) {
        if (picked.size >= limit) break
        val bucket = diversityBucketKey(node.address)
        val proto = node.protocol.lowercase()
        if (bucket !in seenBuckets && proto !in seenProtocols && usedIds.add(node.id)) {
            picked.add(node)
            seenBuckets.add(bucket)
            seenProtocols.add(proto)
        }
    }
    // Pass 2: novel subnet/host (different hoster/ASN even if same protocol)
    for (node in candidates) {
        if (picked.size >= limit) break
        val bucket = diversityBucketKey(node.address)
        if (bucket !in seenBuckets && usedIds.add(node.id)) {
            picked.add(node)
            seenBuckets.add(bucket)
            seenProtocols.add(node.protocol.lowercase())
        }
    }
    // Pass 3: backfill remaining slots from protocol-diverse ordering
    if (picked.size < limit) {
        for (node in protocolDiverseCandidates(candidates)) {
            if (picked.size >= limit) break
            if (usedIds.add(node.id)) picked.add(node)
        }
    }
    return picked
}

/** Throughput remains the main metric; instability and high latency reduce its value. */
internal fun downloadCandidateScore(mbps: Double?, delayMs: Long, effectiveDelayMs: Long): Long {
    if (mbps == null || !mbps.isFinite() || mbps <= 0.0)
        return Long.MAX_VALUE / 2 + effectiveDelayMs.coerceIn(1L, 1_000_000L)
    if (effectiveDelayMs == Long.MAX_VALUE) return Long.MAX_VALUE
    val effectiveMbps = mbps.coerceAtLeast(0.01)
    val instability = ((effectiveDelayMs - delayMs).coerceAtLeast(0) / 400.0).coerceAtMost(1.5)
    val latency = (delayMs / 2000.0).coerceIn(0.0, .25)
    return (1_000_000.0 / effectiveMbps * (1.0 + instability + latency)).toLong().coerceIn(1, Long.MAX_VALUE / 4)
}

/** Stable tier + intra-tier rank so healthy high-latency nodes always outrank untested and failed nodes. */
internal data class BalancerLatencyRank(val availabilityTier: Int, val detailScore: Long) : Comparable<BalancerLatencyRank> {
    override fun compareTo(other: BalancerLatencyRank): Int {
        val tierDiff = availabilityTier.compareTo(other.availabilityTier)
        return if (tierDiff != 0) tierDiff else detailScore.compareTo(other.detailScore)
    }
}

internal fun balancerLatencyRank(
    hasFreshSuccess: Boolean,
    rawPing: Long,
    effectivePing: Long,
    geoTier: Int
): BalancerLatencyRank = when {
    hasFreshSuccess && effectivePing < Long.MAX_VALUE -> {
        val clamped = effectivePing.coerceIn(1L, 1_000_000L)
        BalancerLatencyRank(0, (clamped / 35L) * 1000L + geoTier * 100L + (clamped % 35L))
    }
    rawPing > 0 && effectivePing < Long.MAX_VALUE -> {
        val clamped = effectivePing.coerceIn(1L, 1_000_000L)
        BalancerLatencyRank(1, (clamped / 35L) * 1000L + geoTier * 100L + (clamped % 35L))
    }
    rawPing == 0L -> BalancerLatencyRank(2, geoTier.toLong())
    else -> BalancerLatencyRank(3, geoTier.toLong())
}

/** Revisit at most two quarantined nodes when recovery probing is requested. */
internal fun eligibleBalancerCandidates(
    servers: List<ServerNode>, excludedIds: Set<String>, disabledSubIds: Set<String>,
    quality: ServerQualityTracker, includeRecovery: Boolean = true
): List<ServerNode> {
    val allowed = servers.filter { it.id !in excludedIds && it.subId !in disabledSubIds }
    val quarantined = allowed.filter { quality.isQuarantined(it.id) }.mapTo(linkedSetOf()) { it.id }
    val retries = if (includeRecovery) quality.recoveryCandidates(quarantined) else emptySet()
    return allowed.filter { it.id !in quarantined || it.id in retries }
}
