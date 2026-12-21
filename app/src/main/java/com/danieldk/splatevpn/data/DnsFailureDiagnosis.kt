package com.danieldk.splatevpn.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Compare resolvers through the same VPN; ordinary HTTP may depend on the failed resolver. */
internal suspend fun confirmDnsFailure(
    selected: DnsProviderEndpoint,
    candidates: List<DnsProviderEndpoint>,
    current: () -> Boolean,
    check: suspend (DnsProviderEndpoint) -> DnsProviderCheckResult?
): DnsProviderCheckResultWithEndpoint? =
    DnsRace().compare(selected, candidates, current, check) { _, _ -> }

internal data class DnsProviderCheckResultWithEndpoint(val endpoint: DnsProviderEndpoint, val latencyMs: Long?)

internal class DnsRace(private val historical: (String) -> Long? = { null }) {
    private val samples = mutableMapOf<String, List<Pair<Long, Long>>>()
    @Synchronized fun score(key: String, result: DnsProviderCheckResult, now: Long): Long {
        val values = (samples[key].orEmpty().filter { now - it.first in 0..900_000 } +
            (now to (result.latencyMs ?: 5000L))).takeLast(24)
        samples[key] = values
        val times = values.map { it.second }
        val recent = times.average().toLong() + (times.max() - times.min()) / 4
        return historical(key)?.let { (recent * 3 + it) / 4 } ?: recent
    }

    suspend fun compare(selected: DnsProviderEndpoint, candidates: List<DnsProviderEndpoint>,
                        current: () -> Boolean, check: suspend (DnsProviderEndpoint) -> DnsProviderCheckResult?,
                        record: (DnsProviderEndpoint, DnsProviderCheckResult) -> Unit): DnsProviderCheckResultWithEndpoint? {
        suspend fun probe(endpoint: DnsProviderEndpoint): DnsProviderCheckResult? {
            currentCoroutineContext().ensureActive()
            if (!current()) return null
            val result = check(endpoint) ?: return null
            if (!current()) return null
            record(endpoint, result)
            return result
        }
        val first = probe(selected) ?: return null
        if (first.status != DnsProviderCheckStatus.FAILED) return null
        val ranked = coroutineScope {
            candidates.distinctBy { it.key }.filter { it.key != selected.key }.take(4).map { endpoint ->
                async {
                    val result = probe(endpoint) ?: return@async null
                    val cost = score(endpoint.key, result, System.currentTimeMillis())
                    if (result.status == DnsProviderCheckStatus.AVAILABLE) endpoint to cost else null
                }
            }.awaitAll().filterNotNull().sortedBy { it.second }
        }
        if (ranked.isEmpty() || probe(selected)?.status != DnsProviderCheckStatus.FAILED) return null
        for ((endpoint, _) in ranked) {
            val result = probe(endpoint) ?: return null
            if (result.status == DnsProviderCheckStatus.AVAILABLE)
                return DnsProviderCheckResultWithEndpoint(endpoint, result.latencyMs)
        }
        return null
    }
}
