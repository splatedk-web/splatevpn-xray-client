package com.danieldk.splatevpn.data

enum class QuickServerSource { ALL, SUBSCRIPTIONS, PERSONAL }
data class VerifiedServerDelay(
    val profile: ServerNode,
    val delayMs: Long,
    val checkedAt: Long,
    val network: Long,
    val configuration: List<Any>,
    val payloadCheckedAt: Long? = null
) {
    fun readyForFailover(node: ServerNode, currentNetwork: Long?, config: List<Any>, now: Long): Boolean =
        payloadCheckedAt != null && now - payloadCheckedAt in 0..ServerProbeRepository.STANDBY_PROOF_FRESH_MS &&
            delayMs > 0 && network == currentNetwork && configuration == config && profile == QuickServerSelection.profile(node)
}
data class QuickServerCandidate(val server: ServerNode, val delayMs: Long, val checkedAt: Long)
data class QuickServerCatalog(val nodes: List<ServerNode>, val subscriptions: List<SubscriptionEntity>)

internal object QuickServerSelection {
    const val FRESH_FOR_MS = 10 * 60_000L
    // History only schedules a new REAL check. Leave room for previously untested nodes.
    fun recheckFirst(ordered: List<ServerNode>, targetCount: Int): List<ServerNode> {
        val limit = minOf(10, targetCount.coerceAtLeast(0))
        val responsive = ordered.filter { it.ping > 0 }
        val (verified, other) = responsive.partition { it.lastVerifiedAt > it.lastVerificationFailedAt }
        return (verified + other).distinctBy { it.id }.take(limit)
    }

    fun isPersonal(node: ServerNode) = node.subId.isBlank() || node.subId in setOf("custom", "builtin")
    fun profile(node: ServerNode) = node.copy(name = "", ping = 0, isSelected = false, subName = "",
        lastVerifiedAt = 0, lastVerificationFailedAt = 0, isRetained = false, retainedAt = 0)

    fun rank(candidates: List<QuickServerCandidate>, measured: Map<String, CandidateMeasurement>, prefs: BalancerPreferences,
        now: Long, stabilityCosts: Map<String, Long> = emptyMap()): List<QuickServerCandidate> = candidates.sortedWith(
        compareBy<QuickServerCandidate> { ExitCountry.priority(prefs.preferredCountry, measured[it.server.id]?.country) }
            .thenByDescending { if (prefs.metric == BalancerMetric.DOWNLOAD) measured[it.server.id]?.freshDownload(now) ?: -1.0 else 0.0 }
            .thenBy { stabilityCosts[it.server.id] ?: it.delayMs }
            .thenBy { it.delayMs }.thenBy { it.server.id })

    fun candidates(nodes: List<ServerNode>, proofs: Map<String, VerifiedServerDelay>, source: QuickServerSource,
        now: Long, network: Long?, configuration: List<Any>, limit: Int = 10, enabled: (ServerNode) -> Boolean): List<QuickServerCandidate> {
        if (network == null) return emptyList()
        return nodes.mapNotNull { node ->
            val proof = proofs[node.id] ?: return@mapNotNull null
            if (!enabled(node) || proof.network != network || proof.configuration != configuration || proof.delayMs <= 0 ||
                now - proof.checkedAt !in 0..FRESH_FOR_MS || profile(node) != proof.profile ||
                source == QuickServerSource.SUBSCRIPTIONS && isPersonal(node) ||
                source == QuickServerSource.PERSONAL && !isPersonal(node)) return@mapNotNull null
            QuickServerCandidate(node, proof.delayMs, proof.checkedAt)
        }.sortedWith(compareBy<QuickServerCandidate> { it.delayMs }.thenBy { it.server.id }).take(limit)
    }
}
