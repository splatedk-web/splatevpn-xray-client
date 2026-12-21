package com.danieldk.splatevpn.data

import android.util.Log
import com.danieldk.splatevpn.SplateConstants
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withPermit

@Singleton
class ServerSelectionCoordinator @Inject constructor(
    private val serverDao: ServerDao,
    private val subscriptionDao: SubscriptionDao,
    private val settingsManager: SettingsManager,
    private val database: AppDatabase,
    private val probes: ServerProbeRepository,
    private val performance: CandidatePerformanceRepository
) {
    private val TAG = "ServerSelection"
    private fun selectionCost(server: ServerNode, delay: Long, metric: BalancerMetric, active: Boolean = false) =
        qualityTracker.metricCost(server.id, delay, metric, active)

    // Параметры двухэтапного балансировщика (TCP-префильтр -> Real Delay верификация)
    private val selectionMutex = Mutex()
    private val standbyRotation = StandbyProbeRotation()
    private val discoveryRotation = CandidateDiscoveryRotation()
    private val progress = kotlinx.coroutines.flow.MutableStateFlow<ServiceProgress?>(null)
    internal val serviceProgress: kotlinx.coroutines.flow.StateFlow<ServiceProgress?> = progress
    private val selectionHandoff = SelectionHandoff<AutoSelectionRequest, ServerNode>(selectionMutex)
    private data class AutoSelectionRequest(
        val excluded: Set<String>, val urgent: Boolean, val commit: Boolean, val revision: Long,
        val network: Long?, val probeSettings: List<Any>, val measureDownload: Boolean,
        val allowSlowFallback: Boolean = false
    )
    internal data class BetterServerDecision(val candidate: ServerNode?, val goalLost: Boolean)
    private val qualityTracker get() = probes.qualityTracker
    private val AUTO_SELECT_SHORTLIST_SIZE = 6
    private val AUTO_SELECT_TCP_TIMEOUT_MS = 1800
    private fun realDelayTimeoutMs(urgent: Boolean, allowSlowFallback: Boolean = false, server: ServerNode? = null) =
        balancerRealDelayTimeoutMs(urgent, allowSlowFallback, server?.let { qualityTracker.recentLatencies(it.id) }.orEmpty())

    private fun rememberSpeed(node: ServerNode, measurement: CandidateMeasurement?, now: Long) {
        val sample = measurement?.freshDownload(now) ?: return
        qualityTracker.recordSpeed(node.id, sample, measurement.downloadCheckedAt ?: return)
    }

    /** Background checks never change selection. Uses single-process batched Xray probing and /24 subnet diversity. */
    suspend fun refreshStandbyServers(excludeIds: Set<String> = emptySet(), sampleDownload: Boolean = false) = withContext(Dispatchers.IO) {
        if (selectionMutex.isLocked || !settingsManager.areChecksAllowed() || !probes.hasPhysicalInternet()) return@withContext
        val prefs = settingsManager.getBalancerPreferences()
        if (!settingsManager.isAutoSelectServer() || !prefs.maintainsStandby) return@withContext
        val selectedServer = serverDao.getSelectedServerSync()
        val selectedId = selectedServer?.id
        val nodes = getRankedCandidateServers(excludeIds + setOfNotNull(selectedId), includeRecovery = false)
        val now = System.currentTimeMillis()
        val network = probes.currentNetworkKey() ?: return@withContext
        val config = settingsManager.probeConfiguration()
        val proofs = probes.verifiedDelays.value
        val ready = nodes.filter { node ->
            proofs[node.id]?.readyForFailover(node, network, config, now) == true && qualifiesForStandby(node, prefs)
        }
        // Renew one known working exit before it expires, even when discovery has thousands of untested nodes.
        val (freshNodes, due) = ready.partition { node ->
            val checkedAt = proofs[node.id]?.payloadCheckedAt ?: return@partition false
            now - checkedAt < ServerProbeRepository.STANDBY_PROOF_FRESH_MS / 2
        }
        val renewal = due.firstOrNull()?.takeIf { freshNodes.isEmpty() }
        val fresh = ready.mapTo(hashSetOf()) { it.id }
        val batchCount = if (fresh.size < 2) 2 else 1
        val unmappedPool = if (fresh.size >= 2 && renewal == null) {
            nodes.filter { it.id !in fresh && performance.rememberedCountry(it, now) == null }
        } else {
            emptyList()
        }
        val rawPool = if (unmappedPool.isNotEmpty()) {
            standbyRotation.take(unmappedPool, emptySet(), now, count = 4)
        } else {
            standbyRotation.take(nodes, fresh, now, count = maxOf(batchCount * 4, 16))
        }
        val tcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
        val prefiltered = prefilterCandidates(
            rawPool,
            targetCount = maxOf(batchCount * 2, 6),
            urgent = true,
            onTcpFailed = { tcpFailed.add(it) }
        )
        val coveredBuckets = (listOfNotNull(selectedServer) + ready).mapTo(hashSetOf()) { diversityBucketKey(it.address) }
        val coveredProtocols = ready.mapTo(hashSetOf()) { it.protocol.lowercase() }
        val sources = (listOfNotNull(selectedServer) + ready).map { it.subId }.filter { it.isNotBlank() }.toSet()
        val orderedPool = completeDiscoveryQueue(prefiltered, rawPool, tcpFailed).filter { it.id != renewal?.id }
            .sortedBy { it.subId in sources }
        val batch = listOfNotNull(renewal) + selectDiverseStandbyPool(
            orderedPool, coveredBuckets, coveredProtocols, limit = if (renewal == null) batchCount else 1
        )
        val delays = probes.probeBatchRealDelay(
            servers = batch,
            timeoutMs = realDelayTimeoutMs(urgent = false),
            requirePayload = true,
            useBalancerGate = true
        )
        // Qualify sequentially during background standby refresh so we never open a burst of
        // parallel ephemeral SOCKS5 probe listeners on loopback while the VPN is connected.
        val verified = buildList {
            for (node in batch) {
                if ((delays[node.id] ?: -1L) <= 0L) continue
                val ok = if (prefs.needsCandidateQualification) {
                    performance.qualify(node, prefs.copy(metric = BalancerMetric.LATENCY), priority = true,
                        refreshCountry = prefs.preferredCountry.isNotEmpty())
                    qualifiesForStandby(node, prefs)
                } else {
                    if (performance.rememberedCountry(node, now) == null &&
                        performance.freshSnapshot(listOf(node))[node.id]?.country == null) {
                        performance.qualify(node, prefs.copy(metric = BalancerMetric.LATENCY), priority = true, refreshCountry = true)
                    }
                    true
                }
                if (ok) add(node)
            }
        }
        if (sampleDownload && prefs.metric.measuresSpeed && !selectionMutex.isLocked &&
            performance.speedBudgetResumesAt() == null) {
            verified.firstOrNull { performance.fresh(it, prefs) == null }?.let { candidate ->
                rememberSpeed(candidate, performance.qualify(candidate, prefs, priority = true), System.currentTimeMillis())
            }
        }
    }

    internal suspend fun standbyCount(): Int {
        val prefs = settingsManager.getBalancerPreferences()
        if (!settingsManager.isAutoSelectServer() || !prefs.maintainsStandby) return 0
        val selected = serverDao.getSelectedServerSync()?.id
        val nodes = getRankedCandidateServers(setOfNotNull(selected), includeRecovery = false)
        val now = System.currentTimeMillis()
        val network = probes.currentNetworkKey()
        val config = settingsManager.probeConfiguration()
        val proofs = probes.verifiedDelays.value
        return nodes.count { n ->
            proofs[n.id]?.readyForFailover(n, network, config, now) == true && qualifiesForStandby(n, prefs)
        }
    }

    private fun qualifiesForStandby(node: ServerNode, prefs: BalancerPreferences): Boolean {
        if (qualityTracker.isQuarantined(node.id)) return false
        if (!prefs.needsCandidateQualification) return true
        val result = performance.fresh(node, prefs.copy(metric = BalancerMetric.LATENCY)) ?: return false
        return prefs.preferredCountry.isEmpty() || result.country == prefs.preferredCountry
    }

    /** Commit only if the user has not disabled balancing, changed the node or removed its source. */
    suspend fun activateAutoCandidate(candidate: ServerNode, expectedCurrent: ServerNode?, stillCurrent: () -> Boolean): Boolean =
        database.withTransaction {
            val prefs = settingsManager.getBalancerPreferences()
            if (!stillCurrent() || !settingsManager.areChecksAllowed() || !probes.hasFreshTunnelProof(candidate) ||
                (prefs.needsServiceQualification && !qualifiesForGoal(candidate))) return@withTransaction false
            if (!settingsManager.isServerEnabled(candidate) || !settingsManager.isAutoSelectServer() ||
                serverDao.getSelectedServerSync()?.let(QuickServerSelection::profile) != expectedCurrent?.let(QuickServerSelection::profile)) {
                return@withTransaction false
            }
            val disabled = subscriptionDao.getAllSubscriptionsSync().filter { !it.enabled }.map { it.id }.toSet()
            val latest = serverDao.getServerById(candidate.id)
            if (candidate.subId in disabled || latest == null || QuickServerSelection.profile(latest) != QuickServerSelection.profile(candidate)) {
                return@withTransaction false
            }
            serverDao.setActiveServer(candidate.id)
            if (!stillCurrent()) throw CancellationException("Connection changed before automatic selection was committed")
            settingsManager.setSelectedServerName(candidate.name)
            true
        }

    /**
     * Возвращает отранжированный список доступных серверов (лучшие первые),
     * исключая временно недоступные узлы из excludeIds.
     */
    suspend fun getRankedCandidateServers(
        excludeIds: Set<String> = emptySet(),
        prioritizeRecovery: Boolean = true,
        includeRecovery: Boolean = true
    ): List<ServerNode> = withContext(Dispatchers.IO) {
        val disabled = subscriptionDao.getAllSubscriptionsSync().filter { !it.enabled }.map { it.id }.toSet()
        val prefs = settingsManager.getBalancerPreferences()
        val network = probes.currentNetworkKey() // Also expires quarantine/history from a different network.
        val configuration = performance.configuration()
        val now = System.currentTimeMillis()
        val measurements = performance.measurements.value
        val allServers = serverDao.getAllServersSync()
        val verifiedSnapshot = probes.verifiedDelays.value
        val disabledIds = settingsManager.disabledServerIds.value
        val allowed = allServers.filter {
            settingsManager.isServerEnabled(it, disabledIds, now) && it.id !in excludeIds && it.subId !in disabled
        }
        val nodes = eligibleBalancerCandidates(allowed, excludeIds, disabled, qualityTracker, includeRecovery = includeRecovery)
        val metadata = performance.freshSnapshot(nodes)
        val fresh = nodes.mapNotNull { node -> measurements[node.id]?.takeIf {
            it.matches(node, network, configuration, prefs.goals, now) &&
                (!prefs.metric.measuresSpeed || it.freshDownload(now) != null)
        }?.let { node.id to it } }.toMap()
        val recentFailures = nodes.filter { node -> measurements[node.id]?.let {
            !it.qualified && it.network == network && it.configuration == configuration && it.goals == prefs.goals &&
                it.profile == QuickServerSelection.profile(node) && now - it.checkedAt in 0..120_000L &&
                it.serviceFailure?.second !in setOf(ServiceVerdict.IO_ERROR, ServiceVerdict.TIMEOUT)
        } == true }.mapTo(hashSetOf()) { it.id }
        val routingRegion = settingsManager.getRoutingRegion()
        val clientCountry = java.util.Locale.getDefault().country.takeIf { it.isNotBlank() }
        val preferredGeoMatcher = if (prefs.preferredCountry.isNotEmpty()) {
            performance.geoIpMatcher(prefs.preferredCountry)
        } else null
        // Pre-compute an immutable snapshot of every sort key so live clock ticks or concurrent
        // qualityTracker mutations cannot violate TimSort's comparator contract.
        val scoringPriority = if (prefs.metric.measuresSpeed) ScoringPriority.SPEED else ScoringPriority.LATENCY
        data class RankSnapshot(
            val recoveryGroup: Boolean,
            val goalGroup: Int,
            val countryGroup: Int,
            val downloadScore: Long,
            val latencyRank: BalancerLatencyRank,
            val adaptivePenalty: Double
        )
        val snapshots = HashMap<String, RankSnapshot>(nodes.size * 2)
        for (node in nodes) {
            val quarantined = qualityTracker.isQuarantined(node.id)
            val hasFresh = qualityTracker.hasFreshSuccess(node.id)
            val measuredPing = verifiedSnapshot[node.id]?.takeIf { it.network == network && it.configuration == configuration && it.profile == QuickServerSelection.profile(node) && now - it.checkedAt in 0..QuickServerSelection.FRESH_FOR_MS && it.delayMs > 0 }?.delayMs ?: node.ping
            val effective = selectionCost(node, measuredPing, prefs.metric)
            val hintedCountry = ServerCountryHint.extractCountry(node)
            val geoTier = ServerCountryHint.geoTierForCountry(hintedCountry, routingRegion, clientCountry)
            val goalGroup = if (!prefs.needsServiceQualification && !prefs.metric.measuresSpeed || node.id in fresh) 0
                else if (node.id in recentFailures) 2 else 1
            val downloadScore = if (prefs.metric.measuresSpeed) {
                downloadCandidateScore(fresh[node.id]?.freshDownload(now), measuredPing, effective)
            } else 0L
            rememberSpeed(node, fresh[node.id], now)
            val knownExit = ExitCountry.normalize(metadata[node.id]?.country) ?: performance.rememberedCountry(node, now)
            val countryGroup = if (prefs.preferredCountry.isEmpty()) 0 else when {
                knownExit == prefs.preferredCountry -> 0
                knownExit != null -> 3
                preferredGeoMatcher?.matchesAddress(node.address) == true -> 0
                ExitCountry.normalize(hintedCountry) == prefs.preferredCountry -> 1
                else -> 2
            }
            // AdaptiveScoringEngine (EWMA + jitter + reliability + UCB1) breaks ties within equal tiers.
            val adaptiveScore = qualityTracker.adaptiveScore(node.id, priority = scoringPriority, includeExploration = true)
            snapshots[node.id] = RankSnapshot(
                recoveryGroup = if (prioritizeRecovery) !quarantined else quarantined,
                goalGroup = goalGroup,
                countryGroup = countryGroup,
                downloadScore = downloadScore,
                latencyRank = balancerLatencyRank(hasFresh, measuredPing, effective, geoTier),
                adaptivePenalty = -adaptiveScore
            )
        }
        nodes.sortedWith(
            compareBy<ServerNode> { snapshots.getValue(it.id).recoveryGroup }
                .thenBy { snapshots.getValue(it.id).goalGroup }
                .thenBy { snapshots.getValue(it.id).countryGroup }
                .thenBy { snapshots.getValue(it.id).downloadScore }
                .thenBy { snapshots.getValue(it.id).latencyRank }
                .thenBy { snapshots.getValue(it.id).adaptivePenalty }
        )
    }

    /** Prefer fresh, end-to-end verified reserves; exclusions are never relaxed on exhaustion. */
    suspend fun autoSelectFastestServer(
        excludeIds: Set<String> = emptySet(),
        urgent: Boolean = false,
        commitSelection: Boolean = true,
        reuseRecentSelection: Boolean = false,
        allowSpeedProbe: Boolean = true,
        allowSlowFallback: Boolean = false
    ): ServerNode? = settingsManager.withCheckNetwork {
        if (!probes.hasPhysicalInternet()) return@withCheckNetwork null
        val prefs = settingsManager.getBalancerPreferences()
        val measureDownload = allowSpeedProbe && prefs.metric.measuresSpeed
        val network = probes.currentNetworkKey() ?: return@withCheckNetwork null
        val request = AutoSelectionRequest(excludeIds.toSet(), urgent, commitSelection, settingsManager.selectionRevision(), network,
            settingsManager.probeConfiguration() + listOf(prefs.metric, prefs.goals, prefs.preferredCountry),
            measureDownload, allowSlowFallback)
        selectionHandoff.run(request, reuseRecentSelection, isValid = { previous ->
            val eligible = getRankedCandidateServers(excludeIds, includeRecovery = false).firstOrNull { it.id == previous.id }
            request.revision == settingsManager.selectionRevision() && network == probes.currentNetworkKey() &&
                eligible != null && qualityTracker.hasFreshSuccess(previous.id, 10_000L) && qualifiesForGoal(eligible) &&
                eligible.copy(ping = previous.ping, isSelected = previous.isSelected) == previous &&
                (!commitSelection || serverDao.getSelectedServerSync()?.id == previous.id)
        }, isNullValid = {
            request.revision == settingsManager.selectionRevision() && network == probes.currentNetworkKey() && probes.hasPhysicalInternet()
        }) {
            progress.value = prefs.goals.takeIf { it.isNotEmpty() }?.let { ServiceProgress(it) }
            val search = ServiceSearch(prefs.goals, progress)
            // Waiting for another caller no longer spends this search's own probe budget.
            val started = android.os.SystemClock.elapsedRealtime()
            val stage1StartClock = qualityTracker.now()
            Log.i(TAG, "autoSelect: начат поиск рабочего сервера (slowFallback=$allowSlowFallback)")
            val extended = measureDownload || prefs.needsCandidateQualification
            val totalBudgetMs = balancerSelectionBudgetMillis(urgent, extended)
            var found = withTimeoutOrNull(totalBudgetMs) {
                withContext(search) { selectFastestServerInternal(excludeIds, urgent, commitSelection, request.revision, allowSpeedProbe, allowSlowFallback) }
            }
            // Stage 2 fallback: if fast scan (<4.5s per probe) exhausted the pool with time left,
            // release Stage 1 quarantines and retry once with the wider slow-network timeout (6.5s).
            if (found == null && !allowSlowFallback && request.revision == settingsManager.selectionRevision() &&
                network == probes.currentNetworkKey() && probes.hasPhysicalInternet()) {
                val remainingMs = totalBudgetMs - (android.os.SystemClock.elapsedRealtime() - started)
                if (remainingMs >= 9_000L) {
                    Log.i(TAG, "autoSelect: быстрый проход не нашёл узлов; запускаем резервный проход с увеличенным таймаутом (${BALANCER_FALLBACK_REAL_DELAY_TIMEOUT_MS} мс)")
                    qualityTracker.releaseRecentQuarantine(stage1StartClock)
                    found = withTimeoutOrNull(remainingMs) {
                        withContext(search) { selectFastestServerInternal(excludeIds, urgent, commitSelection, request.revision, allowSpeedProbe, allowSlowFallback = true) }
                    }
                }
            }
            val result = found?.takeIf { request.revision == settingsManager.selectionRevision() && settingsManager.isServerEnabled(it) &&
                // For GENERAL goal the Real Delay itself is the proof; skip qualifiesForGoal to avoid a
                // race between recordTunnelSuccess (async StateFlow.update) and this post-filter.
                (!prefs.needsServiceQualification || qualifiesForGoal(it)) }
            Log.i(TAG, "autoSelect: поиск завершён за ${android.os.SystemClock.elapsedRealtime() - started} мс: " +
                if (result == null) "рабочий сервер не найден или истёк таймаут" else "сервер проверен")
            if (result != null) progress.value = null
            result
        }
    }

    private suspend fun selectFastestServerInternal(
        excludeIds: Set<String>, urgent: Boolean, commitSelection: Boolean, revision: Long,
        allowSpeedProbe: Boolean, allowSlowFallback: Boolean = false
    ): ServerNode? = withContext(Dispatchers.IO) {
        if (!probes.hasPhysicalInternet()) return@withContext null
        val ranked = getRankedCandidateServers(excludeIds, prioritizeRecovery = false)
        if (ranked.isEmpty()) return@withContext null
        // Never promote quarantined recovery candidates ahead of healthy nodes.
        val recovery = if (urgent || ranked.any { !qualityTracker.isQuarantined(it.id) }) {
            emptySet()
        } else {
            ranked.filter { qualityTracker.isQuarantined(it.id) }.mapTo(hashSetOf()) { it.id }
        }
        val allSubscriptions = subscriptionDao.getAllSubscriptionsSync()
        val isWhitelistMode = resolveRuListMode(allSubscriptions) == RuSubscriptionListMode.WHITELIST
        val sponsorUrl = SubscriptionHwidPolicy.canonicalUrl(SplateConstants.PRESET_SUB_SPONSOR_URL)
        val sponsorIds = allSubscriptions.filter {
            it.enabled && (it.id == SplateConstants.PRESET_SUB_SPONSOR_ID || (sponsorUrl != null && SubscriptionHwidPolicy.canonicalUrl(it.url) == sponsorUrl))
        }.mapTo(hashSetOf()) { it.id }
        val (sponsor, others) = ranked.partition { it.subId in sponsorIds }
        val currentSelected = serverDao.getSelectedServerSync()

        val prefs = settingsManager.getBalancerPreferences()
        val configuration = performance.configuration()
        val network = probes.currentNetworkKey() ?: return@withContext null
        suspend fun commit(candidate: ServerNode): Boolean = database.withTransaction {
            val selected = serverDao.getSelectedServerSync()
            val latest = serverDao.getServerById(candidate.id)
            if (revision != settingsManager.selectionRevision() || prefs != settingsManager.getBalancerPreferences() ||
                configuration != performance.configuration() || probes.currentNetworkKey() != network || !probes.hasPhysicalInternet() || !settingsManager.areChecksAllowed() ||
                selected?.id != currentSelected?.id || selected?.let(QuickServerSelection::profile) != currentSelected?.let(QuickServerSelection::profile) ||
                latest == null || QuickServerSelection.profile(latest) != QuickServerSelection.profile(candidate) ||
                !settingsManager.isServerEnabled(latest) || !probes.hasFreshTunnelProof(latest) ||
                (prefs.needsServiceQualification && !qualifiesForGoal(latest)) ||
                subscriptionDao.getAllSubscriptionsSync().any { it.id == latest.subId && !it.enabled }) return@withTransaction false
            if (commitSelection) {
                serverDao.setActiveServer(latest.id)
                settingsManager.setSelectedServerName(latest.name)
            }
            true
        }
        if (revision != settingsManager.selectionRevision()) return@withContext null

        // Only emergency recovery can use a recent payload check in place of a full discovery round.
        if (urgent && !commitSelection && !allowSpeedProbe && currentSelected?.id in excludeIds &&
            settingsManager.isAutoSelectServer() && prefs.maintainsStandby) {
            val now = System.currentTimeMillis()
            val proofs = probes.verifiedDelays.value
            for (node in ranked) {
                val proof = proofs[node.id] ?: continue
                if (!proof.readyForFailover(node, network, configuration, now) || !qualifiesForStandby(node, prefs)) continue
                if (commit(node) && probes.verifiedDelays.value[node.id]?.readyForFailover(
                        node, network, configuration, System.currentTimeMillis()) == true) {
                    Log.i(TAG, "Горячий резерв: выбран узел с проверенной передачей данных")
                    return@withContext node.copy(ping = proof.delayMs)
                }
            }
        }

        // A user-selected country takes precedence over source priority.
        if (prefs.preferredCountry.isNotEmpty()) {
            val metadata = performance.freshSnapshot(ranked)
            val geoMatcher = performance.geoIpMatcher(prefs.preferredCountry)
            val nowMs = System.currentTimeMillis()
            val rememberedByNode = ranked.associate { it.id to performance.rememberedCountry(it, nowMs) }
            val hintsByNode = ranked.associate { it.id to ServerCountryHint.extractCountry(it) }
            val countryMatches = ranked.associate { node -> node.id to ExitCountry.match(
                prefs.preferredCountry,
                metadata[node.id]?.country,
                rememberedByNode[node.id],
                geoMatcher?.matchesAddress(node.address) == true,
                hintsByNode[node.id]
            ) }
            val preferred = ranked.filter { countryMatches.getValue(it.id) < ExitCountry.Match.UNKNOWN }
                .sortedBy { countryMatches.getValue(it.id) }
            val unknown = ranked.filter { countryMatches[it.id] == ExitCountry.Match.UNKNOWN }
            if (preferred.isNotEmpty()) {
                val preferredVerified = preferred.filter { probes.hasFreshTunnelProof(it) }.mapTo(hashSetOf()) { it.id }
                val preferredCandidates = discoveryRotation.order(
                    protocolDiverseCandidates(preferred), network, preferredVerified, recovery
                )
                val tcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
                val preferredShortlist = prefilterCandidates(
                    preferredCandidates, targetCount = AUTO_SELECT_SHORTLIST_SIZE * 2, urgent = urgent, onTcpFailed = { tcpFailed.add(it) }
                )
                val verified = verifyShortlistByRealDelay(
                    discoveryRotation.order(
                        protocolDiverseCandidates(completeDiscoveryQueue(preferredShortlist, preferredCandidates, tcpFailed)),
                        network, preferredVerified, recovery
                    ),
                    currentSelected?.id,
                    urgent = urgent,
                    allowSpeedProbe = allowSpeedProbe,
                    allowSlowFallback = allowSlowFallback,
                    requirePreferredCountry = true,
                    budgetMs = if (urgent) 18_000L else 38_000L
                )
                if (verified != null && commit(verified.first)) return@withContext verified.first.copy(ping = verified.second)
            }

            val freshMeta = performance.freshSnapshot(preferred)
            val verifiedDelays = probes.verifiedDelays.value
            val workingPreferred = preferred.asSequence().filter { node ->
                val knownExit = freshMeta[node.id]?.country ?: performance.rememberedCountry(node)
                (knownExit == null || knownExit == prefs.preferredCountry) && probes.hasFreshTunnelProof(node) &&
                    (!prefs.needsServiceQualification || qualifiesForGoal(node))
            }.minWithOrNull(
                compareBy<ServerNode> { countryMatches.getValue(it.id) }
                    // The preferred list is already ordered by the selected quality metric.
                    .thenBy { if (prefs.metric == BalancerMetric.LATENCY) verifiedDelays[it.id]?.delayMs ?: Long.MAX_VALUE else 0L }
            )
            if (workingPreferred != null && commit(workingPreferred)) {
                val delayMs = verifiedDelays[workingPreferred.id]?.delayMs ?: workingPreferred.ping
                return@withContext workingPreferred.copy(ping = delayMs)
            }
            if (unknown.isNotEmpty()) {
                // Relay endpoints can be IP addresses or domains in a different country from the exit.
                // Probe truly unmeasured relays (especially unlabeled/CDN nodes) before nodes already cached as another country.
                val unknownVerified = unknown.filter { probes.hasFreshTunnelProof(it) }.mapTo(hashSetOf()) { it.id }
                val unprobedNoHint = unknown.filter { rememberedByNode[it.id] == null && hintsByNode[it.id] == null }
                val unprobedOtherHint = unknown.filter { rememberedByNode[it.id] == null && hintsByNode[it.id] != null }
                val rememberedOther = unknown.filter { rememberedByNode[it.id] != null }
                val orderedUnknown =
                    discoveryRotation.order(protocolDiverseCandidates(unprobedNoHint), network, unknownVerified, recovery) +
                    discoveryRotation.order(protocolDiverseCandidates(unprobedOtherHint), network, unknownVerified, recovery) +
                    discoveryRotation.order(protocolDiverseCandidates(rememberedOther), network, unknownVerified, recovery)
                val unknownTcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
                val unknownShortlist = prefilterCandidates(
                    orderedUnknown, targetCount = AUTO_SELECT_SHORTLIST_SIZE * 2, urgent = urgent, onTcpFailed = { unknownTcpFailed.add(it) }
                )
                val verifiedUnknown = verifyShortlistByRealDelay(
                    completeDiscoveryQueue(unknownShortlist, orderedUnknown, unknownTcpFailed),
                    currentSelected?.id,
                    urgent = urgent,
                    allowSpeedProbe = allowSpeedProbe,
                    allowSlowFallback = allowSlowFallback,
                    requirePreferredCountry = true,
                    budgetMs = if (urgent) 8_000L else 12_000L
                )
                if (verifiedUnknown != null && commit(verifiedUnknown.first)) {
                    return@withContext verifiedUnknown.first.copy(ping = verifiedUnknown.second)
                }
            }
            Log.w(TAG, "autoSelect: не удалось подобрать узел для '${prefs.preferredCountry}' (совпадений: ${preferred.size}, неизвестная страна: ${unknown.size}); переходим к резервным странам")
        }

        // 1. Каскадный выбор (Waterfall): первоочередная проверка узлов подписки WTPN
        if (sponsor.isNotEmpty()) {
            val sponsorVerified = sponsor.filter { probes.hasFreshTunnelProof(it) }.mapTo(hashSetOf()) { it.id }
            val sponsorCandidates = discoveryRotation.order(
                protocolDiverseCandidates(sponsor.sortedByDescending { !prefs.metric.weighted && prefs.metric != BalancerMetric.STABILITY && it.isHysteria2 && it.ping in 1..600L }), network, sponsorVerified, recovery)
            val extended = allowSpeedProbe && prefs.metric.measuresSpeed || prefs.needsCandidateQualification
            val budget = balancerSelectionBudgetMillis(urgent, extended)
            // Keep sponsor waterfall bounded (especially in WHITELIST/БС mode) so blocked sponsor nodes
            // never stall discovery of working whitelist servers for 15–45 seconds.
            val sponsorTimeoutMs = when {
                others.isEmpty() -> budget
                isWhitelistMode -> minOf(6_000L, budget / 4)
                extended -> minOf(15_000L, budget / 3)
                else -> minOf(12_000L, budget / 3)
            }
            val verifiedSponsor = withTimeoutOrNull(sponsorTimeoutMs) {
                val sponsorTcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
                val sponsorShortlist = prefilterCandidates(
                    sponsorCandidates,
                    targetCount = AUTO_SELECT_SHORTLIST_SIZE,
                    urgent = urgent || isWhitelistMode,
                    onTcpFailed = { sponsorTcpFailed.add(it) }
                )
                val allSponsorTcpDead = isWhitelistMode &&
                    others.isNotEmpty() &&
                    sponsorCandidates.none { it.usesUdpTransport } &&
                    sponsorTcpFailed.size >= sponsorCandidates.size
                if (allSponsorTcpDead) return@withTimeoutOrNull null
                Log.i(TAG, "autoSelect: [Waterfall] Проверка приоритетных узлов WTPN (${sponsorShortlist.size} узлов, whitelist=$isWhitelistMode)")
                verifyShortlistByRealDelay(
                    shortlist = discoveryRotation.order(
                        protocolDiverseCandidates(completeDiscoveryQueue(sponsorShortlist, sponsorCandidates, sponsorTcpFailed)),
                        network, sponsorVerified, recovery
                    ),
                    currentSelectedId = currentSelected?.id,
                    urgent = urgent,
                    headStartWorkers = 0,
                    allowSpeedProbe = allowSpeedProbe,
                    prioritizeHysteria = true,
                    allowSlowFallback = allowSlowFallback
                )
            }
            if (verifiedSponsor != null) {
                val (chosen, delayMs) = verifiedSponsor
                if (commit(chosen)) {
                    Log.i(TAG, "autoSelect: [Waterfall] Успешно выбран узел WTPN '${chosen.name}', ${delayMs}мс (протокол: ${chosen.protocol})")
                    return@withContext chosen.copy(ping = delayMs)
                }
            }
            Log.w(TAG, "autoSelect: [Waterfall] Ни один узел WTPN не прошёл проверку, переходим к резервным подпискам (${others.size} узлов)")
        }

        // 2. Вторичный этап: если WTPN пуст или ни один узел WTPN не ответил — проверяем остальные подписки
        if (others.isEmpty()) return@withContext null
        val otherVerified = others.filter { probes.hasFreshTunnelProof(it) }.mapTo(hashSetOf()) { it.id }
        val otherCandidates = discoveryRotation.order(protocolDiverseCandidates(others), network, otherVerified, recovery)
        val otherTcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
        val shortlist = prefilterCandidates(
            otherCandidates,
            targetCount = AUTO_SELECT_SHORTLIST_SIZE * 2,
            urgent = urgent,
            onTcpFailed = { otherTcpFailed.add(it) }
        )
        Log.i(TAG, "autoSelect: [Waterfall] Проверка резервных узлов (${shortlist.size} узлов, tcpFailed=${otherTcpFailed.size})")
        val verifiedOther = verifyShortlistByRealDelay(
            shortlist = discoveryRotation.order(
                protocolDiverseCandidates(completeDiscoveryQueue(shortlist, otherCandidates, otherTcpFailed)),
                network, otherVerified, recovery
            ),
            currentSelectedId = currentSelected?.id,
            urgent = urgent,
            headStartWorkers = 0,
            allowSpeedProbe = allowSpeedProbe,
            prioritizeHysteria = false, // Для сторонних подписок Hysteria НЕ имеет искусственного приоритета
            allowSlowFallback = allowSlowFallback
        ) ?: return@withContext null

        val (chosen, delayMs) = verifiedOther
        if (!commit(chosen)) return@withContext null
        Log.i(TAG, "autoSelect: [Waterfall] Выбран резервный узел '${chosen.name}', ${delayMs}мс (протокол: ${chosen.protocol})")
        chosen.copy(ping = delayMs)
    }

    /**
     * Fast TCP prefilter for Quick Server Picker refresh so dead/blackholed nodes in large/BS lists
     * don't consume the quick refresh slots.
     */
    internal suspend fun prefilterForQuickRefresh(
        candidates: List<ServerNode>,
        targetCount: Int = 18
    ): List<ServerNode> = withContext(Dispatchers.IO) {
        if (candidates.size <= targetCount) return@withContext candidates
        val recheck = QuickServerSelection.recheckFirst(candidates, targetCount)
        val remaining = targetCount - recheck.size
        if (remaining <= 0) return@withContext recheck
        val reserved = recheck.mapTo(hashSetOf()) { it.id }
        val pool = candidates.filterNot { it.id in reserved }
        val tcpFailed = java.util.concurrent.ConcurrentHashMap.newKeySet<ServerNode>()
        val preferred = prefilterBalancerCandidates(
            candidates = pool,
            targetCount = remaining,
            timeoutMs = 1200L,
            bypass = {
                probes.hasFreshTunnelProof(it, ServerProbeRepository.STANDBY_PROOF_FRESH_MS) ||
                    qualityTracker.hasFreshSuccess(it.id, 60_000L)
            },
            skipTcp = { it.usesUdpTransport },
            onTcpFailed = { tcpFailed.add(it) },
            measure = { TcpProbe.measure(it.address, it.port, 900) }
        )
        recheck + completeDiscoveryQueue(preferred, pool, tcpFailed).take(remaining)
    }

    /**
     * Fast parallel TCP prefilter: rapidly checks raw socket connectivity across candidates with concurrency 32.
     * Prioritizes responsive endpoints within 800–1200 ms and demotes dead TCP endpoints so Real Delay
     * never wastes full Xray startups on blackholed nodes while live/untested nodes remain.
     */
    private suspend fun prefilterCandidates(
        candidates: List<ServerNode>,
        targetCount: Int = AUTO_SELECT_SHORTLIST_SIZE * 2,
        urgent: Boolean = false,
        onTcpFailed: ((ServerNode) -> Unit)? = null
    ): List<ServerNode> = withContext(Dispatchers.IO) {
        prefilterBalancerCandidates(candidates, targetCount, if (urgent) 800L else 1200L,
            bypass = {
                probes.hasFreshTunnelProof(it, if (urgent) 60_000L else ServerProbeRepository.STANDBY_PROOF_FRESH_MS) ||
                    qualityTracker.hasFreshSuccess(it.id, if (urgent) 30_000L else 60_000L)
            },
            skipTcp = { it.usesUdpTransport },
            onTcpFailed = onTcpFailed,
            measure = { TcpProbe.measure(it.address, it.port, if (urgent) 750 else 900) })
    }

    /**
     * Этап 2: параллельная Real Delay верификация шорт-листа (HTTP 204 через изолированный Xray).
     * Возвращает узел с лучшим скором по реальной задержке либо null, если ни один не пропустил трафик.
     */
    private suspend fun verifyShortlistByRealDelay(
        shortlist: List<ServerNode>,
        currentSelectedId: String? = null,
        urgent: Boolean = false,
        tcpPrefilter: Boolean = false,
        headStartWorkers: Int = 0,
        allowSpeedProbe: Boolean = true,
        prioritizeHysteria: Boolean = false,
        allowSlowFallback: Boolean = false,
        requirePreferredCountry: Boolean = false,
        budgetMs: Long = Long.MAX_VALUE,
        onTcpFailure: (ServerNode) -> Unit = {}
    ): Pair<ServerNode, Long>? {
        val prefs = settingsManager.getBalancerPreferences()
        // Connection startup uses cached Mbps for ranking, but never waits for a new download.
        val measureDownload = allowSpeedProbe && prefs.metric.measuresSpeed
        val qualificationPrefs = if (measureDownload) prefs else prefs.copy(metric = BalancerMetric.LATENCY)
        // In Speed mode, test previously proven high-throughput servers first so fast nodes win quickly.
        val orderedShortlist = if (prefs.metric.measuresSpeed) {
            val cachedMbps = shortlist.associate { it.id to (performance.fresh(it, prefs)?.downloadMbps ?: -1.0) }
            shortlist.sortedByDescending { cachedMbps.getValue(it.id) }
        } else {
            shortlist
        }
        return selectResponsiveCandidate(orderedShortlist,
            alwaysCompare = prefs.metric.weighted || measureDownload || prefs.metric == BalancerMetric.STABILITY || prefs.preferredCountry.isNotEmpty(),
            settleMs = if (measureDownload) { if (urgent) 6_000L else 12_000L }
                else if (prefs.preferredCountry.isNotEmpty()) { if (urgent) 1_500L else 3_000L } else (if (urgent) 250L else 750L),
            earlyExitScore = balancerEarlyExitScore(prefs.metric, measureDownload, prefs.preferredCountry.isNotEmpty()),
            minComparisonsForEarlyExit = if (urgent) 2 else 3,
            parallelism = AUTO_SELECT_SHORTLIST_SIZE,
            headStartWorkers = headStartWorkers,
            budgetMs = budgetMs,
            score = { server, delay ->
                val effective = selectionCost(server, delay, prefs.metric, server.id == currentSelectedId)
                val baseScore = if (prefs.metric == BalancerMetric.DOWNLOAD)
                    downloadCandidateScore(performance.fresh(server, prefs)?.downloadMbps, delay, effective)
                else effective
                // Штрафуем заведомо деградировавшие узлы (>3000мс, например задушенный UDP/Hysteria2 под белыми списками).
                val penalizedScore = if (delay > 3000L && baseScore < Long.MAX_VALUE / 4) baseScore * 3L else baseScore
                // Hysteria 2 priority: применяется ИСКЛЮЧИТЕЛЬНО для здоровых узлов подписки WTPN (<= 600мс)
                val sourceScore = if (!prefs.metric.weighted && prefs.metric != BalancerMetric.STABILITY && prioritizeHysteria && server.isHysteria2 && delay in 1..600L && penalizedScore < Long.MAX_VALUE / 4) {
                    (penalizedScore * 0.35).toLong().coerceAtLeast(1L)
                } else {
                    penalizedScore
                }
                ExitCountry.score(prefs.preferredCountry,
                    performance.fresh(server, qualificationPrefs.copy(metric = BalancerMetric.LATENCY))?.country, sourceScore)
            }) { server ->
            if (kotlin.coroutines.coroutineContext[ServiceSearch]?.rejected(server.id) == true ||
                !settingsManager.isServerEnabled(server) || !qualityTracker.canProbe(server.id)) -1L
            else {
                val useTcp = tcpPrefilter && !server.usesUdpTransport &&
                    server.network.lowercase() !in setOf("xhttp", "splithttp", "ws", "grpc") && !probes.hasFreshTunnelProof(server)
                val tcp = if (useTcp) probes.pingActivity.track(server.id) {
                    TcpProbe.measure(server.address, server.port, AUTO_SELECT_TCP_TIMEOUT_MS)
                } else 1L
                if (tcp <= 0) { onTcpFailure(server); -1L }
                else if (!measureDownload && !prefs.needsCandidateQualification) {
                    val delay = measureRealDelaySafely(server, urgent, allowSlowFallback, requirePayload = true)
                    if (delay <= 0 || !settingsManager.isServerEnabled(server)) -1L else delay
                } else {
                    measureAndQualifySafely(server, urgent, allowSlowFallback, requirePayload = true) { delay, port, credentials, checkedContext ->
                        if (!settingsManager.isServerEnabled(server)) return@measureAndQualifySafely false
                        // Never waste speedGate & bandwidth probing sluggish >2.5s nodes in Speed mode.
                        val shouldProbeSpeed = measureDownload && delay <= 2500L
                        val needsQualification = prefs.needsCandidateQualification || shouldProbeSpeed
                        if (!needsQualification) return@measureAndQualifySafely true
                        val activeQualPrefs = if (shouldProbeSpeed) qualificationPrefs else prefs.copy(metric = BalancerMetric.LATENCY)
                        val qualified = performance.qualifyWithOpenTunnel(server, port, credentials, activeQualPrefs, checkedContext)
                        if (shouldProbeSpeed) rememberSpeed(server, qualified, System.currentTimeMillis())
                        // An exhausted speed budget must still allow a working, goal-verified tunnel.
                        val fallback = shouldProbeSpeed &&
                            performance.fresh(server, prefs.copy(metric = BalancerMetric.LATENCY)) != null
                        (qualified != null || fallback) && (!requirePreferredCountry ||
                            (qualified?.country ?: performance.freshSnapshot(listOf(server))[server.id]?.country) == prefs.preferredCountry)
                    }
                }
            }
        }
    }
    /**
     * Фоновая оптимизация балансировщика во время активной сессии VPN:
     * Ищет узел, который СУЩЕСТВЕННО лучше текущего.
     * Использует анти-флаппинг гистерезис: новый узел должен давать выигрыш >= [minImprovementRatio] (30%)
     * И уменьшать задержку минимум на [minMsSaved] (40мс).
     */
    suspend fun findBetterServerIfAvailable(
        currentServer: ServerNode,
        currentPing: Long,
        excludeIds: Set<String> = emptySet(),
        minImprovementRatio: Float = 0.30f,
        minMsSaved: Long = 40L,
        verifyGoalOnly: Boolean = false
    ): ServerNode? = evaluateBetterServer(
        currentServer, currentPing, excludeIds, minImprovementRatio, minMsSaved, verifyGoalOnly
    ).candidate

    internal suspend fun evaluateBetterServer(
        currentServer: ServerNode,
        currentPing: Long,
        excludeIds: Set<String> = emptySet(),
        minImprovementRatio: Float = 0.30f,
        minMsSaved: Long = 40L,
        verifyGoalOnly: Boolean = false
    ): BetterServerDecision = withContext(Dispatchers.IO) {
        if (!settingsManager.areChecksAllowed()) return@withContext BetterServerDecision(null, goalLost = false)
        val prefs = settingsManager.getBalancerPreferences()
        val currentQualification = if (prefs.needsServiceQualification || prefs.metric.measuresSpeed)
            performance.qualify(currentServer, if (verifyGoalOnly) prefs.copy(metric = BalancerMetric.LATENCY) else prefs,
                SpeedProbePurpose.BASELINE, priority = true) else null
        val goalMissing = prefs.needsServiceQualification &&
            performance.fresh(currentServer, prefs.copy(metric = BalancerMetric.LATENCY)) == null
        if (goalMissing) {
            val replacement = autoSelectFastestServer(
                excludeIds = excludeIds + currentServer.id, urgent = true,
                commitSelection = false, allowSpeedProbe = false
            )
            return@withContext BetterServerDecision(replacement, goalLost = true)
        }
        if (verifyGoalOnly) return@withContext BetterServerDecision(null, goalLost = false)
        if (prefs.metric.measuresSpeed && currentQualification?.downloadMbps == null) {
            return@withContext BetterServerDecision(null, goalLost = false)
        }
        var currentCountry = performance.freshSnapshot(listOf(currentServer))[currentServer.id]?.country
        if (prefs.preferredCountry.isNotEmpty() && currentCountry == null) {
            currentCountry = performance.qualify(
                currentServer,
                prefs.copy(metric = BalancerMetric.LATENCY),
                SpeedProbePurpose.BASELINE,
                priority = true,
                refreshCountry = true
            )?.country
        }
        val wantsCountryChange = prefs.preferredCountry.isNotEmpty() && currentCountry != prefs.preferredCountry
        if (prefs.metric == BalancerMetric.LATENCY && currentPing <= 65L && !wantsCountryChange) {
            // Текущий узел уже отличный (< 65мс), переключать нет смысла
            return@withContext BetterServerDecision(null, goalLost = false)
        }

        val sponsorUrl = SubscriptionHwidPolicy.canonicalUrl(SplateConstants.PRESET_SUB_SPONSOR_URL)
        val sponsorIds = subscriptionDao.getAllSubscriptionsSync().filter {
            it.enabled && (it.id == SplateConstants.PRESET_SUB_SPONSOR_ID || (sponsorUrl != null && SubscriptionHwidPolicy.canonicalUrl(it.url) == sponsorUrl))
        }.mapTo(hashSetOf()) { it.id }
        val isCurrentSponsor = currentServer.subId in sponsorIds

        val rankedCandidates = getRankedCandidateServers(excludeIds + currentServer.id, includeRecovery = false).filter {
            !qualityTracker.isQuarantined(it.id) &&
            // При активном узле WTPN не переключаемся в фоне на сторонние подписки
            (!isCurrentSponsor || it.subId in sponsorIds || prefs.preferredCountry.isNotEmpty())
        }
        if (rankedCandidates.isEmpty()) return@withContext BetterServerDecision(null, goalLost = false)

        val exploring = if (prefs.metric.measuresSpeed) discoveryRotation.order(
            protocolDiverseCandidates(rankedCandidates.filter { performance.fresh(it, prefs)?.freshDownload() == null }),
            probes.currentNetworkKey(), emptySet()).take(3) else emptyList()
        val candidateBatchSize = (5 + rankedCandidates.size / 20).coerceIn(5, 12)
        val topCandidates = (exploring + rankedCandidates).distinctBy { it.id }
            .let { if (isCurrentSponsor && prefs.metric != BalancerMetric.STABILITY) it.sortedByDescending { node -> node.isHysteria2 && node.ping in 1..600L } else it }
            .take(candidateBatchSize)

        val verified = verifyShortlistByRealDelay(
            shortlist = topCandidates,
            currentSelectedId = currentServer.id,
            prioritizeHysteria = isCurrentSponsor
        ) ?: return@withContext BetterServerDecision(null, goalLost = false)
        val (bestCandidate, bestRealDelay) = verified
        if (prefs.preferredCountry.isNotEmpty()) {
            val bestCountry = performance.freshSnapshot(listOf(bestCandidate))[bestCandidate.id]?.country
            if (currentCountry == prefs.preferredCountry && bestCountry != prefs.preferredCountry)
                return@withContext BetterServerDecision(null, goalLost = false)
            if (wantsCountryChange && bestCountry == prefs.preferredCountry)
                return@withContext BetterServerDecision(bestCandidate.copy(ping = bestRealDelay), goalLost = false)
        }

        if (prefs.metric == BalancerMetric.DOWNLOAD) {
            val baseline = currentQualification?.downloadMbps ?: return@withContext BetterServerDecision(null, goalLost = false)
            val measured = performance.fresh(bestCandidate, prefs)?.downloadMbps ?: return@withContext BetterServerDecision(null, goalLost = false)
            val currentCost = downloadCandidateScore(baseline, currentPing,
                selectionCost(currentServer, currentPing, prefs.metric, active = true))
            val candidateCost = downloadCandidateScore(measured, bestRealDelay,
                selectionCost(bestCandidate, bestRealDelay, prefs.metric))
            val chosen = bestCandidate.copy(ping = bestRealDelay).takeIf {
                measured >= baseline * (1 + minImprovementRatio) && measured - baseline >= 1.0 &&
                    candidateCost < currentCost
            }
            return@withContext BetterServerDecision(chosen, goalLost = false)
        }

        val currentScore = selectionCost(currentServer, currentPing, prefs.metric, active = true)
        val candidateScore = selectionCost(bestCandidate, bestRealDelay, prefs.metric)
        if (prefs.metric == BalancerMetric.STABILITY) {
            val improves = stabilityImproves(currentPing, bestRealDelay, currentScore, candidateScore, minMsSaved, minImprovementRatio)
            if (!improves) return@withContext BetterServerDecision(null, goalLost = false)
            // A planned switch needs repeated evidence. Emergency failover never waits for these probes.
            val network = probes.currentNetworkKey() ?: return@withContext BetterServerDecision(null, false)
            var confirmed = bestRealDelay
            repeat((3 - qualityTracker.recentLatencies(bestCandidate.id).size).coerceIn(0, 2)) {
                if (network != probes.currentNetworkKey() || !settingsManager.areChecksAllowed() ||
                    !settingsManager.isServerEnabled(bestCandidate)) return@withContext BetterServerDecision(null, false)
                confirmed = measureRealDelaySafely(bestCandidate, requirePayload = true)
                if (confirmed <= 0) return@withContext BetterServerDecision(null, false)
            }
            val cost = selectionCost(bestCandidate, confirmed, prefs.metric)
            val better = network == probes.currentNetworkKey() && qualityTracker.recentLatencies(bestCandidate.id).size >= 3 &&
                stabilityImproves(currentPing, confirmed, currentScore, cost, minMsSaved, minImprovementRatio)
            return@withContext BetterServerDecision(bestCandidate.copy(ping = confirmed).takeIf { better }, false)
        }

        if (prefs.metric.weighted) {
            if (prefs.metric == BalancerMetric.VIDEO && performance.fresh(bestCandidate, prefs)?.downloadMbps == null) {
                return@withContext BetterServerDecision(null, goalLost = false)
            }
            val improves = weightedMetricImproves(
                metric = prefs.metric,
                currentPing = currentPing,
                candidatePing = bestRealDelay,
                currentCost = currentScore,
                candidateCost = candidateScore,
                minMsSaved = minMsSaved,
                minRatio = minImprovementRatio
            )
            if (improves) {
                Log.i(TAG, "Подтверждено улучшение (${prefs.metric}): score $currentScore → $candidateScore (ping $currentPing → $bestRealDelay мс)")
                return@withContext BetterServerDecision(bestCandidate.copy(ping = bestRealDelay), goalLost = false)
            }
            return@withContext BetterServerDecision(null, goalLost = false)
        }

        if (latencyImproves(currentPing, bestRealDelay, minMsSaved, minImprovementRatio) &&
            latencyImproves(currentScore, candidateScore, minMsSaved, minImprovementRatio)) {
            Log.i(TAG, "Подтверждено улучшение задержки: $currentPing → $bestRealDelay мс")
            return@withContext BetterServerDecision(bestCandidate.copy(ping = bestRealDelay), goalLost = false)
        }

        BetterServerDecision(null, goalLost = false)
    }

    private suspend fun measureRealDelaySafely(
        server: ServerNode,
        urgent: Boolean = false,
        allowSlowFallback: Boolean = false,
        requirePayload: Boolean = false
    ): Long {
        val checkedNetwork = probes.currentNetworkKey()
        return try {
            discoveryRotation.started(server.id)
            if (requirePayload) {
                probes.probeBalancerCandidate(
                    server = server,
                    timeoutMs = realDelayTimeoutMs(urgent, allowSlowFallback, server),
                    requirePayload = true
                )
            } else {
                probes.testRealDelayForBalancer(server, timeoutMs = realDelayTimeoutMs(urgent, allowSlowFallback, server))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: WifiRequiredException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "autoSelect: Real Delay '${server.name}' завершился ошибкой: ${e.message}")
            if (checkedNetwork != null && probes.hasPhysicalInternet()) {
                probes.savePing(server.id, -1L)
                probes.recordServerFailure(server, checkedNetwork)
            }
            -1L
        }
    }

    private suspend fun measureAndQualifySafely(
        server: ServerNode,
        urgent: Boolean = false,
        allowSlowFallback: Boolean = false,
        requirePayload: Boolean = false,
        onVerifiedTunnel: suspend (Long, Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?, VerifiedTunnelContext) -> Boolean
    ): Long {
        val checkedNetwork = probes.currentNetworkKey()
        return try {
            discoveryRotation.started(server.id)
            probes.probeBalancerCandidate(
                server = server,
                timeoutMs = realDelayTimeoutMs(urgent, allowSlowFallback, server),
                requirePayload = requirePayload,
                onVerifiedTunnel = onVerifiedTunnel
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: WifiRequiredException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "autoSelect: Real Delay + Qualify '${server.name}' завершился ошибкой: ${e.message}")
            if (checkedNetwork != null && probes.hasPhysicalInternet()) {
                probes.savePing(server.id, -1L)
                probes.recordServerFailure(server, checkedNetwork)
            }
            -1L
        }
    }

    fun qualifiesForGoal(server: ServerNode): Boolean {
        val prefs = settingsManager.getBalancerPreferences()
        if (!prefs.needsServiceQualification) {
            return probes.hasFreshTunnelProof(server) || qualityTracker.hasFreshSuccess(server.id) || server.ping > 0
        }
        return probes.hasFreshTunnelProof(server) &&
            performance.fresh(server, prefs.copy(metric = BalancerMetric.LATENCY)) != null
    }

}
