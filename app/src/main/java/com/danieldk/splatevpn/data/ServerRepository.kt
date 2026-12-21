package com.danieldk.splatevpn.data
import kotlinx.coroutines.async

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import com.danieldk.splatevpn.SplateConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val IGARECK_PROBE_HTTP_MS = 2_000
private const val IGARECK_PROBE_PAYLOAD_MS = 2_500

@Singleton
class ServerRepository @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val serverDao: ServerDao,
    private val subscriptionDao: SubscriptionDao,
    private val settingsManager: SettingsManager,
    private val autoBackupManager: AutoBackupManager,
    private val database: AppDatabase,
    private val probes: ServerProbeRepository,
    private val performance: CandidatePerformanceRepository,
    private val selection: ServerSelectionCoordinator,
    private val subscriptionsRepository: SubscriptionRepository
) {
    private val TAG = "ServerRepository"
    private val presetInitializationMutex = Mutex()
    internal suspend fun verifyGroup(nodes: List<ServerNode>): Map<String, Long> =
        probes.probeBatchRealDelay(nodes, timeoutMs = 5000, requirePayload = true, useBalancerGate = true)

    internal suspend fun verifyEgress(node: ServerNode, goal: BalancerGoal?) =
        probes.probeBalancerCandidate(node, timeoutMs = 5000, requirePayload = true) { _, port, access, checked ->
            goal == null || performance.qualifyWithOpenTunnel(node, port, access,
                BalancerPreferences(goals = setOf(goal)), checked)?.passedRecently(goal) == true
        } > 0

    val activePingIds get() = probes.activePingIds
    val sessionPingResults get() = probes.sessionPingResults
    val verifiedDelays get() = probes.verifiedDelays
    internal val serviceProgress get() = selection.serviceProgress
    val candidateMeasurements get() = performance.measurements
    fun candidateMeasurement(node: ServerNode) = performance.fresh(node, settingsManager.getBalancerPreferences().copy(metric = BalancerMetric.LATENCY))
    internal fun rememberedCountry(node: ServerNode, now: Long = System.currentTimeMillis()): String? =
        performance.rememberedCountry(node, now)
    internal fun recordObservedExitCountry(node: ServerNode, countryCode: String?) =
        performance.recordObservedExitCountry(node, countryCode)
    internal fun matchesGeoIpCountry(node: ServerNode, countryCode: String): Boolean =
        performance.geoIpMatcher(countryCode)?.matchesAddress(node.address) == true
    internal fun speedBudgetResumesAt() = performance.speedBudgetResumesAt()
    internal fun candidateMeasurementSnapshot(nodes: List<ServerNode>) = performance.freshSnapshot(nodes)
    internal suspend fun prefilterQuickServers(nodes: List<ServerNode>, targetCount: Int = 18): List<ServerNode> =
        selection.prefilterForQuickRefresh(nodes, targetCount)
    internal suspend fun testQuickServersRealDelay(nodes: List<ServerNode>, targetWorkingCount: Int = 10): List<ServerNode> =
        probes.testQuickServersRealDelay(nodes, targetWorkingCount)
    internal suspend fun qualifyQuickServers(nodes: List<ServerNode>): Unit = kotlinx.coroutines.coroutineScope {
        val prefs = settingsManager.getBalancerPreferences()
        nodes.filter { probes.hasFreshTunnelProof(it, 60_000) }.take(10).map { node -> async {
            performance.qualify(node, prefs, refreshCountry = true)
        } }.forEach { it.await() }
    }

    val allServers: Flow<List<ServerNode>> = serverDao.observeServerList(database)
    val selectedServer: Flow<ServerNode?> = serverDao.getSelectedServer().onEach { selected ->
        // Refresh the widget cache after startup and subscription renames as well as manual selection.
        val name = selected?.name.orEmpty()
        if (settingsManager.getSelectedServerName() != name) settingsManager.setSelectedServerName(name)
    }
    val updatingSubscriptionIds get() = subscriptionsRepository.updatingIds
    val allSubscriptions: Flow<List<SubscriptionEntity>> = subscriptionDao.getAllSubscriptions()

    private fun readAssetString(filename: String): String {
        return try {
            context.assets.open(filename).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read asset $filename: ${e.message}")
            ""
        }
    }

    /**
     * Инициализирует репозиторий:
     * 1. Пытается восстановить пользовательские серверы из локального автобэкапа, если БД пуста.
     * 2. Инициализирует локальные снимки встроенных подписок, включая три источника белых списков.
     */
    suspend fun initDefaultServers(restoreMissingPresets: Boolean = false) = withContext(Dispatchers.IO) {
        val restoredCount = autoBackupManager.tryAutoRestoreIfEmpty()
        if (restoredCount > 0) {
            Log.i(TAG, "initDefaultServers: Автоматически восстановлено $restoredCount узлов из резервной копии!")
        }
        val subscriptions = subscriptionDao.getAllSubscriptionsSync()
        val retiredIds = retiredWtpnIds(subscriptions)
        if (subscriptions.any { it.id in retiredIds } || serverDao.hasServersInSubscription(SplateConstants.PRESET_SUB_SPONSOR_ID)) {
            deleteFolders(retiredIds, deletePersonal = false)
        }
        subscriptionsRepository.pruneExpiredRetainedNodes()
        if (!settingsManager.needsOnboarding.value) initPresetSubscriptions(restoreMissing = restoreMissingPresets)
    }

    suspend fun initPresetSubscriptions(forceRefresh: Boolean = false, restoreMissing: Boolean = false, refreshFromNetwork: Boolean = true) = withContext(Dispatchers.IO) {
        try {
            presetInitializationMutex.withLock { initPresetSubscriptionsLocked(forceRefresh, restoreMissing, refreshFromNetwork) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "initPresetSubscriptions failed", e)
        }
    }

    private suspend fun initPresetSubscriptionsLocked(forceRefresh: Boolean, restoreMissing: Boolean, refreshFromNetwork: Boolean): Int {
        val initialized = mapOf(
            PresetGroup.LEGACY to settingsManager.hasInitializedPresetSubscriptions(),
            PresetGroup.UNIVERSAL to settingsManager.hasInitializedUniversalWhitelist(),
            PresetGroup.EXPANDED_WHITELISTS to settingsManager.hasInitializedExpandedWhitelists(),
            PresetGroup.BLACK_LISTS to settingsManager.hasInitializedBlackLists(),
            PresetGroup.RKP to settingsManager.hasInitializedRkpSubscriptions(),
            PresetGroup.SPLATE to settingsManager.hasInitializedSplateSubscriptions()
        )
        val presets = builtInSubscriptions.filter {
            it.group == PresetGroup.SPLATE || settingsManager.regionalPresetsEnabled() || restoreMissing || forceRefresh
        }
        val migratedPresetIds = runCatching {
            database.withTransaction {
                subscriptionDao.getAllSubscriptionsSync()
                    .mapNotNull { legacy ->
                        val updatedUrl = replacementPresetUrl(legacy.id, legacy.url) ?: return@mapNotNull null
                        subscriptionDao.updateSubscriptionDetails(legacy.id, legacy.name, updatedUrl)
                        legacy.id
                    }
            }
        }.getOrDefault(emptyList())
        if (migratedPresetIds.isNotEmpty()) {
            autoBackupManager.backupToVault()
            if (refreshFromNetwork && settingsManager.getAutoUpdateInterval() != "off") {
                com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch(Dispatchers.IO) {
                    for (id in migratedPresetIds) {
                        try {
                            val sub = subscriptionDao.getSubscriptionById(id)
                            if (sub?.autoUpdate == true) updateSubscription(id)
                        } catch (e: CancellationException) { throw e
                        } catch (_: Exception) {
                            Log.w(TAG, "Background update after preset URL migration failed")
                        }
                    }
                }
            }
        }
        if (!forceRefresh && !restoreMissing && presets.all { initialized[it.group] == true }) return 0

        val (updateIds, restoredCount) = database.withTransaction {
            val updates = mutableListOf<String>()
            var inserted = 0
            val subscriptions = subscriptionDao.getAllSubscriptionsSync()
            for (preset in presets) {
                val existing = preset.findExisting(subscriptions)
                val newGroup = initialized[preset.group] != true
                if (existing == null && (newGroup || restoreMissing || forceRefresh)) {
                    val nodes = if (preset.asset.isBlank()) emptyList() else try {
                        parseUsableSubscription(readAssetString(preset.asset), preset.id, preset.name).also {
                            if (it.isEmpty()) Log.w(TAG, "Bundled subscription has no valid nodes: ${preset.id}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot read bundled subscription: ${preset.id}", e)
                        emptyList()
                    }
                    // An APK snapshot is available offline, but is not a successful network update.
                    subscriptionDao.insertSubscription(SubscriptionEntity(
                        id = preset.id, name = preset.name, url = preset.url, lastUpdated = 0L,
                        nodeCount = nodes.size, autoUpdate = true
                    ))
                    serverDao.insertServers(nodes)
                    updates += preset.id
                    inserted++
                } else if (existing != null && (newGroup || forceRefresh)) {
                    // Keep edited URLs, names, switches, node IDs and the selected server.
                    // Restoring presets only re-creates missing sources; existing data stays
                    // usable until a fully parsed network response replaces it transactionally.
                    updates += existing.id
                }
            }
            if (serverDao.getSelectedServerSync() == null) {
                serverDao.getFirstPresetSelectionId()?.let { serverDao.setActiveServer(it) }
            }
            updates to inserted
        }
        if (presets.any { it.group == PresetGroup.LEGACY }) settingsManager.setInitializedPresetSubscriptions(true)
        if (presets.any { it.group == PresetGroup.UNIVERSAL }) settingsManager.setInitializedUniversalWhitelist()
        if (presets.any { it.group == PresetGroup.EXPANDED_WHITELISTS }) settingsManager.setInitializedExpandedWhitelists()
        if (presets.any { it.group == PresetGroup.BLACK_LISTS }) settingsManager.setInitializedBlackLists()
        if (presets.any { it.group == PresetGroup.RKP }) settingsManager.setInitializedRkpSubscriptions()
        if (presets.any { it.group == PresetGroup.SPLATE }) settingsManager.setInitializedSplateSubscriptions()
        autoBackupManager.backupToVault()

        if (refreshFromNetwork && (forceRefresh || settingsManager.getAutoUpdateInterval() != "off")) {
            com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch(Dispatchers.IO) {
                for (id in updateIds.distinct()) {
                    try {
                        val subscription = subscriptionDao.getSubscriptionById(id)
                        if (subscription?.autoUpdate == true) updateSubscription(id)
                    } catch (e: CancellationException) { throw e
                    } catch (_: Exception) {
                        Log.w(TAG, "Background update of built-in subscription failed")
                    }
                }
            }
        }
        return restoredCount
    }

    suspend fun restorePresetSubscriptions(refreshFromNetwork: Boolean = true): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val count = presetInitializationMutex.withLock {
                initPresetSubscriptionsLocked(forceRefresh = true, restoreMissing = true, refreshFromNetwork)
            }
            Result.success(count)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Restore preset subscriptions failed", e)
            Result.failure(e)
        }
    }

    suspend fun setActiveServer(id: String) {
        settingsManager.invalidateServerSelection()
        withContext(Dispatchers.IO) {
        if (serverDao.getServerById(id)?.let { settingsManager.isServerEnabled(it) } != true) return@withContext
        serverDao.setActiveServer(id)
        serverDao.getSelectedServerSync()?.let {
            settingsManager.setSelectedServerName(it.name)
        }
        }
    }

    suspend fun getActiveServerSync(): ServerNode? = withContext(Dispatchers.IO) {
        val selected = serverDao.getSelectedServerSync()
        val disabledSubIds = subscriptionDao.getAllSubscriptionsSync().filter { !it.enabled }.map { it.id }.toSet()
        if (selected != null && settingsManager.isServerEnabled(selected) && selected.subId !in disabledSubIds) {
            return@withContext selected
        }
        val disabled = settingsManager.disabledServerIds.value
        val now = System.currentTimeMillis()
        val fallback = serverDao.getAllServersSync().firstOrNull { it.subId !in disabledSubIds && settingsManager.isServerEnabled(it, disabled, now) }
        if (fallback != null && fallback.id != selected?.id) {
            serverDao.setActiveServer(fallback.id)
            settingsManager.setSelectedServerName(fallback.name)
        }
        fallback
    }

    suspend fun addServerFromLink(link: String): Boolean = withContext(Dispatchers.IO) {
        val count = addServersFromLinks(link)
        count > 0
    }

    suspend fun addServersFromLinks(text: String): Int = withContext(Dispatchers.IO) {
        val importPayload = LinkParser.unwrapImportLink(text) ?: text
        val nodes = LinkParser.parseBatch(importPayload, subId = "custom", subName = "Пользовательские")
        if (nodes.isNotEmpty()) {
            // Validate the entire batch before writing anything; keep saved profiles untouched on error.
            nodes.forEach { probes.validateImportedProfile(it) }
            database.withTransaction {
                val all = serverDao.getAllServersSync()
                val toInsert = if (all.isEmpty()) {
                    nodes.mapIndexed { idx, node -> if (idx == 0) node.copy(isSelected = true) else node }
                } else {
                    nodes
                }
                serverDao.insertServers(toInsert)
            }
            autoBackupManager.backupToVault()
            nodes.size
        } else {
            AmneziaWg.checkNotUnsupportedApiKey(importPayload)
            0
        }
    }

    suspend fun deleteServer(id: String) = deleteServers(listOf(id))

    suspend fun restoreServer(server: ServerNode, select: Boolean = false) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val hasSelected = serverDao.getSelectedServerSync() != null
            val node = server.copy(isSelected = select || !hasSelected)
            serverDao.insertServers(listOf(node))
            if (select) serverDao.setActiveServer(node.id)
        }
        autoBackupManager.backupToVault()
    }

    suspend fun deleteServers(ids: Collection<String>): Int = withContext(Dispatchers.IO) {
        val distinctIds = ids.asSequence().filter { it.isNotBlank() }.distinct().toList()
        if (distinctIds.isEmpty()) return@withContext 0
        autoBackupManager.deleteAndBackup {
            val chunks = distinctIds.chunked(500)
            val targets = chunks.flatMap { serverDao.getServersByIds(it) }
            chunks.forEach { serverDao.deleteServers(it) }
            targets.filterNot(QuickServerSelection::isPersonal).groupBy { it.subId }.forEach { (subId, removed) ->
                val subscription = subscriptionDao.getSubscriptionById(subId) ?: return@forEach
                val oldKeys = subscription.deletedNodeKeys.orEmpty().lineSequence().filter { it.isNotEmpty() }.toSet()
                val keys = oldKeys + removed.map(SubscriptionNodeMerger::deletionKey)
                val remaining = serverDao.getServersBySubIdSync(subId)
                subscriptionDao.insertSubscription(subscription.copy(deletedNodeKeys = keys.sorted().joinToString("\n"),
                    nodeCount = remaining.size, retainedNodeCount = remaining.count { it.isRetained }))
            }
            targets.size
        }
    }

    suspend fun updateServer(server: ServerNode) = withContext(Dispatchers.IO) {
        var connectionChanged = false
        database.withTransaction {
            val current = checkNotNull(serverDao.getServerById(server.id)) { "Server no longer exists" }
            require(!isProtectedWtpn(current.subId, subscriptionDao.getSubscriptionById(current.subId)?.url)) {
                "WTPN servers are managed by the subscription provider"
            }
            val candidate = ServerEditPolicy.prepare(current, server)
            val updated = if (SubscriptionNodeMerger.sameConnection(current, candidate)) {
                candidate.copy(lastVerifiedAt = current.lastVerifiedAt, lastVerificationFailedAt = current.lastVerificationFailedAt,
                    isRetained = current.isRetained, retainedAt = current.retainedAt)
            } else {
                probes.validateImportedProfile(candidate)
                connectionChanged = true
                candidate.copy(ping = 0, lastVerifiedAt = 0, lastVerificationFailedAt = 0,
                    isRetained = current.isRetained, retainedAt = current.retainedAt)
            }
            serverDao.updateServer(updated)
        }
        if (connectionChanged) probes.invalidateServerQuality(server.id)
        autoBackupManager.backupToVault()
    }

    suspend fun resetToDefault() = withContext(Dispatchers.IO) {
        autoBackupManager.deleteAndBackup {
            serverDao.clearAll()
            subscriptionDao.clearAll()
            subscriptionDao.clearUpdateHistory()
        }
        initPresetSubscriptions(forceRefresh = true)
    }

    fun invalidateAllServerQuality() = probes.invalidateAllServerQuality()
    suspend fun testPing(server: ServerNode) = probes.testPing(server)

    internal suspend fun igareckTuningSample(preferredId: String?): List<ServerNode> {
        val disabled = settingsManager.getDisabledServerIds()
        val now = System.currentTimeMillis()
        val pings = sessionPingResults.value
        val candidates = serverDao.getServersForBulkCheck()
            .filter { settingsManager.isServerEnabled(it, disabled, now) && IgareckController.supportsTuning(it) }
            .map { it.withSessionPing(pings) }
        return igareckProbeSample(candidates, preferredId)
    }

    internal suspend fun testIgareckSample(
        sample: List<ServerNode>,
        socksPort: Int? = null
    ): List<Long> = coroutineScope {
        val credentials = socksPort?.let { SocketDesyncRuntime.credentialsForPort(it) }
        if (sample.isEmpty()) {
            val active = if (socksPort != null) {
                ChainFrontOutbound.LocalSocks(
                    host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                    port = socksPort,
                    username = credentials?.username.orEmpty(),
                    password = credentials?.password.orEmpty(),
                    forceIpv4Targets = true
                )
            } else {
                ChainProxyConfig(mode = ChainProxyMode.IGARECK).localSocksOrNull()
                    ?: ChainFrontOutbound.LocalSocks(ChainProxyConfig.DEFAULT_SOCKS_HOST, ChainProxyConfig.IGARECK_SOCKS_PORT, forceIpv4Targets = true)
            }
            val activeCreds = if (active.username.isNotEmpty() || active.password.isNotEmpty()) {
                com.danieldk.splatevpn.vpn.LocalProxyCredentials(active.username, active.password)
            } else null
            return@coroutineScope listOf(NetworkAccessPolicy.withChecks(context) {
                settingsManager.requireChecksNetwork()
                measureIgareckSocks(active.port, credentials = activeCreds)
            })
        }
        val chain = if (socksPort == null) {
            ChainProxyConfig(mode = ChainProxyMode.IGARECK)
        } else {
            ChainProxyConfig(
                mode = ChainProxyMode.LOCAL_SOCKS,
                socksHost = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                socksPort = socksPort,
                socksUsername = credentials?.username.orEmpty(),
                socksPassword = credentials?.password.orEmpty(),
                forceIpv4Targets = true
            )
        }
        probes.withServerTunnelsBatch(
            servers = sample,
            timeoutMs = IGARECK_PROBE_HTTP_MS + IGARECK_PROBE_PAYLOAD_MS.toLong(),
            chainConfig = chain
        ) { _, port, localCreds ->
            measureIgareckSocks(port, localCreds)
        }.map { it ?: -1L }
    }

    private suspend fun measureIgareckSocks(
        port: Int,
        credentials: com.danieldk.splatevpn.vpn.LocalProxyCredentials?
    ): Long {
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port))
        val tunnelProbe = com.danieldk.splatevpn.vpn.TunnelProbe
        val delay = tunnelProbe.measure(proxy, tunnelProbe.PRIMARY_URL, IGARECK_PROBE_HTTP_MS, credentials = credentials)
        return if (delay > 0 && tunnelProbe.verifyPayload(proxy, IGARECK_PROBE_PAYLOAD_MS, credentials = credentials)) {
            delay
        } else -1L
    }
    suspend fun updateServerPingIfUnchanged(server: ServerNode, ping: Long) = probes.savePingIfUnchanged(server, ping)

    suspend fun updateServerPing(serverId: String, ping: Long) = probes.updateServerPing(serverId, ping)
    suspend fun testPingViaXray(testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL, timeoutMs: Int = 3000) = probes.testPingViaXray(testUrl, timeoutMs)
    suspend fun verifyPayloadViaXray(timeoutMs: Int = 3500): Boolean = probes.verifyPayloadViaXray(timeoutMs)
    suspend fun testRealDelay(server: ServerNode, testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL, timeoutMs: Int = UI_REAL_DELAY_TIMEOUT_MS) = probes.testRealDelay(server, testUrl, timeoutMs)
    suspend fun testServersRealDelay(servers: List<ServerNode>, onProgress: (Int, Int) -> Unit = { _, _ -> }): ServerPingSummary = probes.testServersRealDelay(servers, onProgress)
    suspend fun testAllRealDelays(onProgress: (Int, Int) -> Unit = { _, _ -> }): ServerPingSummary = probes.testAllRealDelays(onProgress)
    suspend fun testServersPing(
        servers: List<ServerNode>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = probes.testServersPing(servers, onProgress)
    suspend fun testAllPings(
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = probes.testAllPings(onProgress)
    suspend fun testSubscriptionPings(
        subId: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = probes.testSubscriptionPings(subId, onProgress)
    fun calculateEffectivePing(server: ServerNode, rawPing: Long, isCurrentlyActive: Boolean = false) = probes.calculateEffectivePing(server, rawPing, isCurrentlyActive)
    suspend fun recordTunnelSuccess(server: ServerNode, delayMs: Long, configuration: List<Any>, checkedNetwork: Long?) =
        probes.recordTunnelSuccess(server, delayMs, configuration, checkedNetwork)
    suspend fun recordServerFailure(
        server: ServerNode,
        confirmedOtherTunnelWorks: Boolean = false,
        reason: FailureReason = FailureReason.UNKNOWN
    ): Boolean = probes.recordServerFailure(server, confirmedOtherTunnelWorks = confirmedOtherTunnelWorks, reason = reason)
    fun requiresTlsFragment(serverId: String): Boolean = probes.requiresTlsFragment(serverId)
    internal fun adaptiveFragmentProfile(serverId: String): FragmentationProfile? = probes.adaptiveFragmentProfile(serverId)
    internal fun recordSessionStability(serverId: String, stableMinutes: Int) =
        probes.qualityTracker.recordSessionStability(serverId, stableMinutes)
    internal val qualityTracker: ServerQualityTracker get() = probes.qualityTracker
    fun qualifiesForGoal(server: ServerNode) = selection.qualifiesForGoal(server)

    internal suspend fun standbyCount() = selection.standbyCount()
    suspend fun refreshStandbyServers(excludeIds: Set<String> = emptySet(), sampleDownload: Boolean = false) =
        selection.refreshStandbyServers(excludeIds, sampleDownload)
    suspend fun activateAutoCandidate(candidate: ServerNode, expectedCurrent: ServerNode?, stillCurrent: () -> Boolean) =
        selection.activateAutoCandidate(candidate, expectedCurrent, stillCurrent)
    suspend fun getRankedCandidateServers(excludeIds: Set<String> = emptySet()) = selection.getRankedCandidateServers(excludeIds)
    suspend fun autoSelectFastestServer(
        excludeIds: Set<String> = emptySet(), urgent: Boolean = false, commitSelection: Boolean = true,
        reuseRecentSelection: Boolean = false, allowSpeedProbe: Boolean = true, allowSlowFallback: Boolean = false
    ) = selection.autoSelectFastestServer(excludeIds, urgent, commitSelection, reuseRecentSelection, allowSpeedProbe, allowSlowFallback)
    suspend fun findBetterServerIfAvailable(currentServer: ServerNode, currentPing: Long, excludeIds: Set<String> = emptySet(), minImprovementRatio: Float = 0.30f, minMsSaved: Long = 40L, verifyGoalOnly: Boolean = false) =
        selection.findBetterServerIfAvailable(currentServer, currentPing, excludeIds, minImprovementRatio, minMsSaved, verifyGoalOnly)
    internal suspend fun evaluateBetterServer(currentServer: ServerNode, currentPing: Long, excludeIds: Set<String> = emptySet(), minImprovementRatio: Float = 0.30f, minMsSaved: Long = 40L, verifyGoalOnly: Boolean = false) =
        selection.evaluateBetterServer(currentServer, currentPing, excludeIds, minImprovementRatio, minMsSaved, verifyGoalOnly)

    suspend fun importSubscription(subUrl: String, subTitle: String? = null) = subscriptionsRepository.importSubscription(subUrl, subTitle)
    fun subscriptionUpdateHistory(id: String) = subscriptionsRepository.updateHistory(id)
    suspend fun updateSubscription(subId: String) = subscriptionsRepository.updateSubscription(subId)
    suspend fun deleteSubscription(subId: String) = deleteFolders(setOf(subId), deletePersonal = false)

    suspend fun deleteFolders(subIds: Set<String>, deletePersonal: Boolean) = withContext(Dispatchers.IO) {
        autoBackupManager.deleteAndBackup {
            subIds.forEach { subId ->
                serverDao.deleteServersBySubId(subId)
                subscriptionDao.deleteSubscription(subId)
                subscriptionDao.deleteUpdateHistory(subId)
            }
            if (deletePersonal) {
                serverDao.getAllServersSync().filter(QuickServerSelection::isPersonal).map { it.id }
                    .chunked(500).forEach { serverDao.deleteServers(it) }
            }
        }
    }

    suspend fun setSubscriptionEnabled(subId: String, enabled: Boolean) = subscriptionsRepository.setSubscriptionEnabled(subId, enabled)
    suspend fun setSubscriptionsEnabled(subIds: Set<String>, enabled: Boolean) = subscriptionsRepository.setSubscriptionsEnabled(subIds, enabled)
    suspend fun applyRuListMode(mode: RuSubscriptionListMode): Boolean = subscriptionsRepository.applyRuListMode(mode)
    suspend fun setSubscriptionAutoUpdate(subId: String, autoUpdate: Boolean) = subscriptionsRepository.setSubscriptionAutoUpdate(subId, autoUpdate)
    suspend fun setSubscriptionRetention(subId: String, enabled: Boolean) = subscriptionsRepository.setSubscriptionRetention(subId, enabled)
    suspend fun purgeRetainedNodes(subId: String) = subscriptionsRepository.purgeRetainedNodes(subId)
    suspend fun pruneExpiredRetainedNodes() = subscriptionsRepository.pruneExpiredRetainedNodes()
    suspend fun setSubscriptionRulesEnabled(subId: String, enabled: Boolean, expectedRulesJson: String? = null) = subscriptionsRepository.setSubscriptionRulesEnabled(subId, enabled, expectedRulesJson)
    suspend fun editSubscription(subId: String, name: String, url: String, backup: String? = null) = subscriptionsRepository.editSubscription(subId, name, url, backup)
    suspend fun updateAllSubscriptions() = subscriptionsRepository.refreshSubscriptions(manual = false).updated
    suspend fun refreshSubscriptions(manual: Boolean) = subscriptionsRepository.refreshSubscriptions(manual)
}

internal fun ServerDao.observeServerList(database: AppDatabase): Flow<List<ServerNode>> =
    getAllServers().catch { error ->
        if (error !is IllegalStateException || error.message?.contains("from CursorWindow") != true) {
            throw error
        }
        Log.w("ServerRepository", "CursorWindow read failed, switching to paged snapshots")
        emitAll(database.invalidationTracker.createFlow("servers").map { readServerPages() })
    }
