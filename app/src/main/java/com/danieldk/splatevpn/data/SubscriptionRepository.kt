package com.danieldk.splatevpn.data

import android.util.Log
import android.security.NetworkSecurityPolicy
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SubscriptionRepository @Inject constructor(
    private val serverDao: ServerDao,
    private val subscriptionDao: SubscriptionDao,
    private val settingsManager: SettingsManager,
    private val autoBackupManager: AutoBackupManager,
    private val database: AppDatabase,
    private val transport: SubscriptionTransport,
    private val hwidStore: SubscriptionHwidStore = settingsManager.subscriptionHwidStore,
    private val antiDpi: SubscriptionAntiDpi? = null
) {
    private val TAG = "SubscriptionRepository"
    private val updateLocks = Array(64) { Mutex() }
    private val _updatingIds = MutableStateFlow<Set<String>>(emptySet())
    val updatingIds = _updatingIds.asStateFlow()
    private fun sourceLoader(sourceUrl: String, metadata: SubscriptionMetadata = SubscriptionMetadata()): SubscriptionSourceLoader {
        val identity = if (settingsManager.isSubscriptionHwidEnabled(sourceUrl)) {
            val profile = settingsManager.getSubscriptionDeviceProfile(sourceUrl)
            val hwid = profile.hwid ?: hwidStore.idForSource(sourceUrl)
            SubscriptionRequestIdentity(
                sourceUrl = sourceUrl,
                hwid = hwid,
                deviceOs = profile.deviceOs ?: DEFAULT_DEVICE_OS,
                osVersion = profile.osVersion ?: defaultOsVersion(),
                deviceModel = profile.deviceModel ?: defaultDeviceModel()
            )
        } else null
        val backups = listOf(metadata.manualFallbackUrl, SubscriptionMetadata.fragmentFallback(sourceUrl), metadata.fallbackUrl)
            .filter { it.isNotBlank() && it != sourceUrl.substringBefore('#') }.distinct()
        return SubscriptionSourceLoader(candidates = { (subscriptionSourceCandidates(it) + backups).distinct() }, fetch = { url, agent, viaVpn ->
            transport.fetchWithFallback(url, agent, viaVpn, settingsManager, antiDpi, identity?.takeIf {
                val primary = sourceUrl.toHttpUrlOrNull()
                val target = url.toHttpUrlOrNull()
                primary != null && target != null && primary.scheme == target.scheme && primary.host == target.host && primary.port == target.port
            })
        }, deviceBound = identity != null, userAgent = settingsManager.getSubscriptionUserAgent(sourceUrl) ?: SubscriptionUserAgent.AUTO)
    }
    fun updateHistory(id: String) = subscriptionDao.updateHistory(id)

    private suspend fun recordResult(before: SubscriptionEntity, error: String, retryable: Boolean) {
        database.withTransaction {
            val latest = subscriptionDao.getSubscriptionById(before.id) ?: return@withTransaction
            subscriptionDao.recordUpdateResult(before.id, error, retryable, before.nodeCount)
            subscriptionDao.insertUpdateEvent(SubscriptionUpdateEvent(subscriptionId = before.id,
                attemptedAt = latest.lastAttemptAt, successful = error.isEmpty(), previousNodeCount = before.nodeCount,
                nodeCount = latest.nodeCount, error = error, retryable = retryable))
            subscriptionDao.trimUpdateHistory(before.id)
        }
    }

    suspend fun updateSubscription(subId: String): Result<Int> = updateLocks[(subId.hashCode() and Int.MAX_VALUE) % updateLocks.size].withLock {
        if (!settingsManager.areUpdatesAllowed()) return@withLock Result.failure(WifiRequiredException())
        val before = subscriptionDao.getSubscriptionById(subId)
            ?: return@withLock Result.failure(IllegalArgumentException("Subscription not found"))
        _updatingIds.update { it + subId }
        try {
            val attemptedAt = System.currentTimeMillis()
            subscriptionDao.recordAttempt(subId, attemptedAt)
            val result = try {
                updateSubscriptionInternal(subId)
            } catch (error: CancellationException) {
                withContext(NonCancellable) { recordResult(before, "Update interrupted", true) }
                throw error
            }
            val error = result.exceptionOrNull()
            withContext(NonCancellable) {
                if (error is WifiRequiredException) {
                    subscriptionDao.restoreUpdateAttempt(subId, attemptedAt, before.lastAttemptAt, before.lastError, before.lastFailureRetryable)
                } else {
                    recordResult(before, if (error == null) "" else subscriptionFailureLabel(error),
                        error != null && isRetryableSubscriptionFailure(error))
                }
            }
            if (error !is WifiRequiredException) autoBackupManager.backupToVault()
            result
        } finally {
            _updatingIds.update { it - subId }
        }
    }
    private suspend fun parseSubscriptionRules(content: String, viaVpn: Boolean): SubscriptionRoutingRules.Parsed {
        val providers = SubscriptionRoutingRules.extractDecodedProviders(content)
        if (providers.isEmpty()) return SubscriptionRoutingRules.parseDecoded(content)
        val gate = Semaphore(4)
        val payloads = coroutineScope {
            providers.map { provider ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        try {
                            val response = withTimeoutOrNull(20_000L) {
                                transport.fetchWithFallback(
                                    url = provider.url,
                                    userAgent = SubscriptionUserAgent.CLASH.header ?: "ClashMeta/1.18.0",
                                    viaVpn = viaVpn,
                                    settings = settingsManager,
                                    antiDpi = antiDpi,
                                    identity = null
                                )
                            }
                            if (response != null && response.isSuccessful && response.content.length <= SubscriptionRoutingRules.MAX_PROVIDER_BYTES) {
                                provider.name to response.content
                            } else null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Rule provider '${provider.name}' fetch failed: ${e.javaClass.simpleName}")
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }
        return SubscriptionRoutingRules.parseDecoded(content, payloads)
    }

    private fun validateSubscriptionUrl(url: String) {
        val parsed = requireNotNull(url.toHttpUrlOrNull()) { "Некорректный URL подписки" }
        require(parsed.isHttps || NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(parsed.host)) {
            "Для этого источника нужна HTTPS-ссылка. Запросите её у провайдера подписки."
        }
    }

    suspend fun importSubscription(subUrl: String, subTitle: String? = null): Result<Int> = withContext(Dispatchers.IO) {
        try {
            settingsManager.requireUpdatesNetwork()
            val input = subUrl.trim()
            if (input.isBlank()) {
                return@withContext Result.failure(Exception("URL подписки пуст"))
            }
            if (LinkParser.isUnsupportedEncryptedSubscriptionLink(input)) {
                return@withContext Result.failure(
                    Exception("Этот формат шифрования подписки пока не поддерживается. Запросите у провайдера обычную HTTPS-ссылку или INCY crypt1.")
                )
            }
            val incy = if (IncyLinkCodec.isSupportedLink(input)) IncyLinkCodec.decode(input) else null
            val trimmedUrl = LinkParser.normalizeSubscriptionUrl(input)
                ?: return@withContext Result.failure(Exception("Ожидается HTTPS/HTTP-ссылка подписки или ссылка Happ/INCY с такой ссылкой внутри"))
            require(!isProtectedWtpn("", trimmedUrl)) { "Подписка WTPN больше не поддерживается" }
            validateSubscriptionUrl(trimmedUrl)

            Log.d(TAG, "importSubscription: Fetching subscription")
            val parsedHost = try { java.net.URI(trimmedUrl).host } catch (e: Exception) { null }
            val subId = UUID.randomUUID().toString()
            fun responseName(response: SubscriptionResponse): String = subTitle?.takeIf { it.isNotBlank() && it != trimmedUrl }
                ?: SubscriptionMetadata.from(response).title.takeIf { it.isNotBlank() }
                ?: incy?.name
                ?: parsedHost
                ?: "Подписка"
            val viaVpn = settingsManager.isSourceDownloadsViaVpn()
            val loaded = sourceLoader(trimmedUrl).load(trimmedUrl, viaVpn) { response ->
                response.usableNodesFor(subId, responseName(response))
            }
            settingsManager.recordResolvedSubscriptionUserAgent(trimmedUrl, loaded.resolvedUserAgent)
            val subName = responseName(loaded.response)
            val nodes = loaded.nodes
            val importedRules = parseSubscriptionRules(loaded.response.decodedContent, viaVpn)
            val userInfo = SubscriptionUserInfo.from(loaded.response)
            if (loaded.usedFallback) Log.i(TAG, "importSubscription: Использован резервный источник")
            Log.i(TAG, "importSubscription: Total parsed nodes = ${nodes.size}")

            require(nodes.size <= SubscriptionTransport.MAX_NODES) { "Too many subscription nodes" }
            if (nodes.isNotEmpty()) {
                database.withTransaction {
                    val hasExistingServers = serverDao.countServers() > 0
                    val firstUsable = nodes.firstOrNull { it.address != "127.0.0.1" && it.address != "0.0.0.0" && it.port > 0 } ?: nodes.firstOrNull()
                    val toInsert = if (!hasExistingServers) {
                        nodes.map { node -> if (node.id == firstUsable?.id) node.copy(isSelected = true) else node }
                    } else {
                        nodes
                    }
                    serverDao.insertServers(toInsert)
                    val hasValidRules = importedRules.json.isNotEmpty() && importedRules.skipped == 0
                    subscriptionDao.insertSubscription(
                        SubscriptionEntity(
                            id = subId,
                            name = subName,
                            publisherMetadataJson = SubscriptionMetadata.from(loaded.response).let { if (loaded.usedFallback) it.copy(fallbackUrl = "") else it }.encode(),
                            url = if (incy != null) input else trimmedUrl,
                            lastUpdated = System.currentTimeMillis(),
                            nodeCount = nodes.size,
                            autoUpdate = true,
                            useSubscriptionRules = hasValidRules,
                            importedRulesJson = importedRules.json,
                            importedRulesSkipped = importedRules.skipped,
                            uploadBytes = userInfo.upload,
                            downloadBytes = userInfo.download,
                            totalBytes = userInfo.total,
                            expireTimestamp = userInfo.expire
                        )
                    )
                }
                settingsManager.setSubscriptionUrl(if (incy != null) input else trimmedUrl)
                autoBackupManager.backupToVault()
                Result.success(nodes.size)
            } else {
                Log.e(TAG, "importSubscription: No valid nodes parsed")
                Result.failure(Exception("В подписке не найдено подходящих узлов (VLESS, VMess, SS, Trojan, Clash)"))
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            val url = LinkParser.normalizeSubscriptionUrl(subUrl) ?: subUrl
            Log.e(TAG, "importSubscription failed for ${safeSubscriptionHost(url)}: ${subscriptionFailureLogSummary(e)}")
            Result.failure(subscriptionNetworkError(e, url))
        }
    }

    private suspend fun updateSubscriptionInternal(subId: String): Result<Int> = withContext(Dispatchers.IO) {
        var diagnosticUrl = ""
        try {
            val sub = database.withTransaction {
                val current = subscriptionDao.getSubscriptionById(subId)
                    ?: return@withTransaction null
                val updatedUrl = replacementPresetUrl(current.id, current.url) ?: return@withTransaction current
                subscriptionDao.updateSubscriptionDetails(current.id, current.name, updatedUrl)
                current.copy(url = updatedUrl)
            } ?: return@withContext Result.failure(Exception("Подписка не найдена"))
            diagnosticUrl = sub.url

            if (sub.url.isBlank()) {
                return@withContext Result.failure(Exception("У подписки нет URL для обновления"))
            }

            if (LinkParser.isUnsupportedEncryptedSubscriptionLink(sub.url)) {
                return@withContext Result.failure(Exception("Этот формат шифрования подписки пока не поддерживается. Запросите у провайдера обычную HTTPS-ссылку или INCY crypt1."))
            }
            val trimmedUrl = LinkParser.normalizeSubscriptionUrl(sub.url)
                ?: return@withContext Result.failure(Exception("Некорректный URL подписки"))
            diagnosticUrl = trimmedUrl
            validateSubscriptionUrl(trimmedUrl)
            Log.d(TAG, "updateSubscription: Fetching subscription")
            val viaVpn = settingsManager.isSourceDownloadsViaVpn()
            val loaded = sourceLoader(trimmedUrl, SubscriptionMetadata.decode(sub.publisherMetadataJson)).load(trimmedUrl, viaVpn) { response ->
                response.usableNodesFor(sub.id, SubscriptionMetadata.from(response).displayName(sub))
            }
            settingsManager.recordResolvedSubscriptionUserAgent(trimmedUrl, loaded.resolvedUserAgent)
            var nodes = loaded.nodes
            val importedRules = parseSubscriptionRules(loaded.response.decodedContent, viaVpn)
            val userInfo = SubscriptionUserInfo.from(loaded.response)
            if (loaded.usedFallback) Log.i(TAG, "updateSubscription: Использован резервный источник")
            require(nodes.size <= SubscriptionTransport.MAX_NODES) { "Too many subscription nodes" }
            if (nodes.isNotEmpty()) {
                val saved = database.withTransaction {
                    val latestSub = subscriptionDao.getSubscriptionById(sub.id)
                        ?: return@withTransaction false
                    val previous = SubscriptionMetadata.decode(latestSub.publisherMetadataJson)
                    val incoming = SubscriptionMetadata.from(loaded.response)
                    val metadata = incoming.copy(manualFallbackUrl = previous.manualFallbackUrl,
                        fallbackUrl = if (loaded.usedFallback) previous.fallbackUrl else incoming.fallbackUrl)
                    val updatedName = metadata.displayName(latestSub)
                    check(latestSub.url == sub.url) { "Subscription URL changed. Please update again." }
                    val excluded = latestSub.deletedNodeKeys.orEmpty().lineSequence().filter { it.isNotEmpty() }.toHashSet()
                    fun withoutDeleted(candidates: List<ServerNode>) = if (excluded.isEmpty()) candidates
                        else candidates.filterNot { SubscriptionNodeMerger.deletionKey(it) in excluded }
                    val previousNodes = serverDao.getServersBySubIdSync(sub.id)
                    nodes = SubscriptionNodeMerger.merge(withoutDeleted(previousNodes), withoutDeleted(nodes),
                        retainWorkingNodes = latestSub.retainWorkingNodes)
                        .map { if (it.subName == updatedName) it else it.copy(subName = updatedName) }
                    val changes = SubscriptionNodeMerger.changes(previousNodes, nodes)
                    changes.removedIds.chunked(500).forEach { serverDao.deleteServers(it) }
                    if (changes.writes.isNotEmpty()) serverDao.insertServers(changes.writes)
                    if (latestSub.enabled && nodes.isNotEmpty() && serverDao.getSelectedServerSync() == null) {
                        val fallback = nodes.firstOrNull { it.address != "127.0.0.1" && it.address != "0.0.0.0" && it.port > 0 } ?: nodes.first()
                        serverDao.setActiveServer(fallback.id)
                    }
                    val hasValidRules = importedRules.json.isNotEmpty() && importedRules.skipped == 0
                    val hadPreviousValidRules = latestSub.importedRulesJson.isNotEmpty() && latestSub.importedRulesSkipped == 0
                    subscriptionDao.insertSubscription(
                        latestSub.copy(
                            lastUpdated = System.currentTimeMillis(),
                            nodeCount = nodes.size,
                            retainedNodeCount = nodes.count { it.isRetained },
                            importedRulesJson = importedRules.json,
                            importedRulesSkipped = importedRules.skipped,
                            useSubscriptionRules = hasValidRules && (latestSub.useSubscriptionRules || !hadPreviousValidRules),
                            name = updatedName,
                            publisherMetadataJson = metadata.encode(),
                            uploadBytes = if (userInfo.present) userInfo.upload else latestSub.uploadBytes,
                            downloadBytes = if (userInfo.present) userInfo.download else latestSub.downloadBytes,
                            totalBytes = if (userInfo.present) userInfo.total else latestSub.totalBytes,
                            expireTimestamp = if (userInfo.present) userInfo.expire else latestSub.expireTimestamp
                        )
                    )
                    true
                }
                if (!saved) return@withContext Result.failure(Exception("Подписка удалена во время обновления"))
                Result.success(nodes.size)
            } else {
                Result.failure(Exception("В обновлении не найдено подходящих узлов"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "updateSubscription failed for ${safeSubscriptionHost(diagnosticUrl)}: ${subscriptionFailureLogSummary(e)}")
            Result.failure(subscriptionNetworkError(e, diagnosticUrl))
        }
    }

    suspend fun setSubscriptionEnabled(subId: String, enabled: Boolean) = setSubscriptionsEnabled(setOf(subId), enabled)

    suspend fun setSubscriptionsEnabled(subIds: Set<String>, enabled: Boolean) = withContext(Dispatchers.IO) {
        database.withTransaction { subIds.forEach { subscriptionDao.updateSubscriptionEnabled(it, enabled) } }
        autoBackupManager.backupToVault()
    }

    /**
     * Switches built-in RU list mode without touching personal subscriptions or WTPN:
     * - BLACKLIST (ЧС, default): enables all built-in RU presets (both blacklist and whitelist).
     * - WHITELIST (БС): enables whitelist presets and disables blacklist presets.
     */
    suspend fun applyRuListMode(mode: RuSubscriptionListMode): Boolean = withContext(Dispatchers.IO) {
        val enableIds = if (mode == RuSubscriptionListMode.BLACKLIST) {
            RU_BLACKLIST_PRESET_IDS + RU_WHITELIST_PRESET_IDS
        } else {
            RU_WHITELIST_PRESET_IDS
        }
        val disableIds = if (mode == RuSubscriptionListMode.BLACKLIST) {
            emptySet()
        } else {
            RU_BLACKLIST_PRESET_IDS
        }
        val all = subscriptionDao.getAllSubscriptionsSync()
        var changed = false
        database.withTransaction {
            for (sub in all) {
                val desired = when (sub.id) {
                    in enableIds -> true
                    in disableIds -> false
                    else -> continue
                }
                if (sub.enabled != desired) {
                    subscriptionDao.updateSubscriptionEnabled(sub.id, desired)
                    changed = true
                }
            }
        }
        if (changed) autoBackupManager.backupToVault()
        changed
    }

    suspend fun setSubscriptionAutoUpdate(subId: String, autoUpdate: Boolean) = withContext(Dispatchers.IO) {
        subscriptionDao.updateSubscriptionAutoUpdate(subId, autoUpdate)
        autoBackupManager.backupToVault()
    }

    /** Disabling the reserve removes its stale provider entries immediately. */
    suspend fun setSubscriptionRetention(subId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        val update: suspend () -> Unit = {
            database.withTransaction {
                subscriptionDao.updateSubscriptionRetention(subId, enabled)
                if (!enabled) purgeRetainedNodesInternal(subId)
            }
        }
        if (enabled) { update(); autoBackupManager.backupToVault() }
        else autoBackupManager.deleteAndBackup { update() }
    }

    suspend fun purgeRetainedNodes(subId: String): Int = withContext(Dispatchers.IO) {
        var removed = 0
        autoBackupManager.deleteAndBackup {
            database.withTransaction { removed = purgeRetainedNodesInternal(subId) }
        }
        removed
    }

    suspend fun pruneExpiredRetainedNodes() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        var changed = false
        database.withTransaction {
            val retainedBySub = serverDao.getRetainedServersSync().groupBy { it.subId }
            for (sub in subscriptionDao.getAllSubscriptionsSync()) {
                val retained = retainedBySub[sub.id] ?: continue
                val expired = retained.filter { !sub.retainWorkingNodes || !SubscriptionNodeMerger.canRetain(it, now) }
                if (expired.isEmpty()) continue
                val nodes = serverDao.getServersBySubIdSync(sub.id)
                val expiredIds = expired.mapTo(hashSetOf()) { it.id }
                expiredIds.chunked(500).forEach { serverDao.deleteServers(it) }
                val remaining = nodes.filterNot { it.id in expiredIds }
                subscriptionDao.insertSubscription(sub.copy(nodeCount = remaining.size,
                    retainedNodeCount = remaining.count { it.isRetained }))
                changed = true
            }
            if (serverDao.getSelectedServerSync() == null) {
                serverDao.getAllServersSync().firstOrNull()?.let { serverDao.setActiveServer(it.id) }
            }
        }
        if (changed) autoBackupManager.backupToVault()
    }

    private suspend fun purgeRetainedNodesInternal(subId: String): Int {
        val sub = subscriptionDao.getSubscriptionById(subId) ?: return 0
        val nodes = serverDao.getServersBySubIdSync(subId)
        val retained = nodes.filter { it.isRetained }
        retained.map { it.id }.chunked(500).forEach { serverDao.deleteServers(it) }
        val remaining = nodes.filterNot { it.isRetained }
        if (serverDao.getSelectedServerSync() == null) {
            (remaining.firstOrNull() ?: serverDao.getAllServersSync().firstOrNull())?.let { serverDao.setActiveServer(it.id) }
        }
        subscriptionDao.insertSubscription(sub.copy(nodeCount = remaining.size, retainedNodeCount = 0))
        return retained.size
    }

    suspend fun setSubscriptionRulesEnabled(subId: String, enabled: Boolean, expectedRulesJson: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            database.withTransaction {
                val sub = requireNotNull(subscriptionDao.getSubscriptionById(subId)) { "Subscription not found" }
                if (enabled) {
                    val current = SubscriptionRoutingRules.validateStored(sub.importedRulesJson)
                    require(sub.importedRulesSkipped == 0 && SubscriptionRoutingRules.preview(current).isNotEmpty()) {
                        "Subscription has no complete supported routing rules"
                    }
                    if (expectedRulesJson != null) require(current == SubscriptionRoutingRules.validateStored(expectedRulesJson)) {
                        "Subscription rules changed. Review the updated rules before enabling them."
                    }
                }
                subscriptionDao.updateSubscriptionRulesEnabled(subId, enabled)
            }
            autoBackupManager.backupToVault()
            Result.success(Unit)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    suspend fun editSubscription(subId: String, name: String, url: String, backup: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            require(name.isNotBlank()) { "Subscription name is required" }
            val normalized = LinkParser.normalizeSubscriptionUrl(url)
            val validUrl = normalized?.let { runCatching { java.net.URI(it).host?.isNotBlank() == true }.getOrDefault(false) } == true
            require(validUrl || LinkParser.isUnsupportedEncryptedSubscriptionLink(url)) { "Invalid subscription URL" }
            val storedUrl = if (IncyLinkCodec.isSupportedLink(url)) url.trim() else normalized ?: url.trim()
            database.withTransaction {
                val existing = checkNotNull(subscriptionDao.getSubscriptionById(subId)) { "Subscription no longer exists" }
                if (existing.url != storedUrl && normalized != null) validateSubscriptionUrl(normalized)
                val original = if (existing.url == storedUrl) SubscriptionMetadata.decode(existing.publisherMetadataJson) else SubscriptionMetadata()
                val fallback = backup?.let { SubscriptionMetadata.safeFallback(it) } ?: original.manualFallbackUrl
                require(backup.isNullOrBlank() || fallback.isNotBlank()) { "Invalid fallback HTTPS URL" }
                subscriptionDao.insertSubscription(existing.copy(name = name.trim(), url = storedUrl,
                    publisherMetadataJson = original.copy(manualFallbackUrl = fallback).encode()))
                if (existing.url != storedUrl) {
                    val latest = requireNotNull(subscriptionDao.getSubscriptionById(subId))
                    subscriptionDao.insertSubscription(latest.copy(useSubscriptionRules = false,
                        importedRulesJson = "", importedRulesSkipped = 0))
                    purgeRetainedNodesInternal(subId)
                }
                serverDao.updateSubscriptionName(subId, name.trim())
            }
            autoBackupManager.backupToVault()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun updateAllSubscriptions(): Int = refreshSubscriptions(manual = false).updated

    private val refreshMutex = Mutex()

    suspend fun hasDueSubscriptions(nowMs: Long = System.currentTimeMillis()): Boolean = withContext(Dispatchers.IO) {
        val interval = settingsManager.getAutoUpdateInterval()
        if (!SubscriptionUpdatePolicy.canRun(interval, settingsManager.needsOnboarding.value, settingsManager.canUseNetworkSettings())) {
            return@withContext false
        }
        subscriptionsToUpdate(subscriptionDao.getAllSubscriptionsSync(), manual = false)
            .any { SubscriptionUpdatePolicy.isDue(it, interval, nowMs) }
    }

    suspend fun refreshSubscriptions(manual: Boolean, retryOnly: Boolean = false, dueOnly: Boolean = false): SubscriptionUpdateReport =
        withContext(Dispatchers.IO) { refreshMutex.withLock {
            val interval = settingsManager.getAutoUpdateInterval()
            if (!manual && (interval == "off" || dueOnly && !SubscriptionUpdatePolicy.canRun(interval,
                    settingsManager.needsOnboarding.value, settingsManager.canUseNetworkSettings()))) {
                return@withLock SubscriptionUpdateReport(0, emptyList())
            }
            if (!settingsManager.areUpdatesAllowed()) {
                if (manual || dueOnly) throw WifiRequiredException()
                return@withLock SubscriptionUpdateReport(0, emptyList())
            }
            val eligible = subscriptionsToUpdate(subscriptionDao.getAllSubscriptionsSync(), manual)
                .filter { !dueOnly || manual || SubscriptionUpdatePolicy.isDue(it, interval, System.currentTimeMillis()) }
            val subs = eligible.filter { !retryOnly || (it.lastError.isNotBlank() && it.lastFailureRetryable) }
            var totalUpdated = 0
            var retryableFailures = 0
            val failures = mutableListOf<Pair<String, String>>()
            if (retryOnly) eligible.filter { it.lastError.isNotBlank() && !it.lastFailureRetryable }
                .forEach { failures += it.name to it.lastError }
            for (candidate in subs) {
                // A user can disable auto-update or the schedule while an earlier download runs.
                val currentInterval = settingsManager.getAutoUpdateInterval()
                if (!manual && (currentInterval == "off" || dueOnly && !SubscriptionUpdatePolicy.canRun(currentInterval,
                        settingsManager.needsOnboarding.value, settingsManager.canUseNetworkSettings()))) break
                val sub = subscriptionDao.getSubscriptionById(candidate.id) ?: continue
                if (sub.url.isBlank() || !manual && !sub.autoUpdate) continue
                if (retryOnly && (sub.lastError.isBlank() || !sub.lastFailureRetryable)) continue
                if (dueOnly && !manual && !SubscriptionUpdatePolicy.isDue(sub, currentInterval, System.currentTimeMillis())) continue
                val res = updateSubscription(sub.id)
                if (dueOnly && res.exceptionOrNull() is WifiRequiredException) throw WifiRequiredException()
                if (res.isSuccess) {
                    totalUpdated++
                } else {
                    if (isRetryableSubscriptionFailure(res.exceptionOrNull()!!)) retryableFailures++
                    failures += sub.name to (res.exceptionOrNull()?.localizedMessage ?: "Update failed")
                }
            }
            if (totalUpdated > 0) settingsManager.setLastAutoUpdateTime(System.currentTimeMillis())
            SubscriptionUpdateReport(totalUpdated, failures, retryableFailures)
        } }
}

private val SUBSCRIPTION_LOG_URL_REGEX = Regex("""(?i)\b[a-z][a-z0-9+.-]*://[^\s<>"']+""")

private fun subscriptionHostOrNull(url: String): String? = try {
    java.net.URI(url).host?.takeIf { it.isNotBlank() }
} catch (_: Exception) {
    null
}

internal fun safeSubscriptionHost(url: String): String = subscriptionHostOrNull(url) ?: "сервер подписки"

private fun sanitizeSubscriptionLogDetail(raw: String?): String = raw.orEmpty()
    .replace(SUBSCRIPTION_LOG_URL_REGEX, "[url]")
    .replace('\n', ' ')
    .replace('\r', ' ')
    .trim()
    .take(160)

private fun formatThrowableChain(error: Throwable): String =
    generateSequence(error) { it.cause }.take(12).joinToString(" -> ") { item ->
        when (item) {
            is SubscriptionHttpException -> "SubscriptionHttpException(${item.status})"
            else -> {
                val detail = sanitizeSubscriptionLogDetail(item.message)
                if (detail.isEmpty()) item.javaClass.simpleName else "${item.javaClass.simpleName}($detail)"
            }
        }
    }

/** Summarizes the cause chain and suppressed route errors without exposing subscription URLs or tokens. */
internal fun subscriptionFailureLogSummary(error: Throwable): String {
    val primary = formatThrowableChain(error)
    val suppressed = generateSequence(error) { it.cause }.take(12)
        .flatMap { it.suppressed.asSequence() }
        .distinct()
        .take(4)
        .map(::formatThrowableChain)
        .toList()
    return if (suppressed.isEmpty()) primary else "$primary; suppressed=[${suppressed.joinToString("; ")}]"
}

private fun classifySubscriptionIoReason(causes: List<Throwable>): String? {
    causes.firstNotNullOfOrNull { it as? SubscriptionHttpException }?.let {
        return "сервер вернул HTTP ${it.status}"
    }
    return when {
        causes.any { it.message == "VPN must be connected for this request" } ->
            "включена «Загрузка только через VPN», но VPN не подключён"
        causes.any { it.message == "VPN connection changed" } ->
            "VPN-подключение изменилось во время загрузки"
        causes.any { it is SubscriptionDowngradeException } ->
            "сервер перенаправил HTTPS на небезопасный HTTP"
        causes.any { it is java.net.UnknownHostException } ->
            "ошибка DNS (не удалось определить адрес)"
        causes.any {
            it is java.net.SocketTimeoutException ||
                (it is java.io.InterruptedIOException && it.message?.contains("timeout", ignoreCase = true) == true)
        } -> "превышено время ожидания"
        causes.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException } ->
            "не удалось подключиться к серверу"
        causes.any { it is java.io.EOFException || it is javax.net.ssl.SSLException || it is java.net.SocketException } ->
            "обрыв соединения"
        causes.any { it is java.net.UnknownServiceException } ->
            "небезопасное HTTP-подключение запрещено политикой сети"
        else -> null
    }
}

internal fun subscriptionNetworkError(error: Throwable, url: String): Exception {
    if (error is WifiRequiredException) return error
    if (error is SubscriptionHwidException) return error
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    val host = subscriptionHostOrNull(url)
    val hostLabel = host ?: "сервер подписки"
    return when {
        causes.any { it is java.util.concurrent.RejectedExecutionException } ->
            IOException("Не удалось запустить загрузку. Полностью перезапустите SplateVPN и повторите попытку.", error)
        causes.any { it is java.security.cert.CertificateExpiredException } ->
            IOException("TLS-сертификат сервера $hostLabel истёк. Обновите сертификат на сервере подписки.", error)
        isSubscriptionCertificateFailure(error) -> IOException(
            "Сертификат HTTPS сервера $hostLabel не прошёл проверку. Проверьте его срок действия, цепочку доверия и имя домена.",
            error
        )
        else -> {
            val suppressedCauses = causes.flatMap { it.suppressed.asSequence() }
                .flatMap { generateSequence(it) { next -> next.cause }.take(12) }
            val reason = classifySubscriptionIoReason(causes)
                ?: classifySubscriptionIoReason(suppressedCauses)
            if (reason != null) {
                val suffix = if (host != null) " ($host)" else ""
                IOException("Ошибка загрузки подписки: $reason$suffix", error)
            } else if (error is IOException) {
                val suffix = if (host != null) " ($host)" else ""
                val root = causes.lastOrNull()?.javaClass?.simpleName ?: error.javaClass.simpleName
                IOException("Ошибка загрузки подписки: сетевая ошибка — $root$suffix", error)
            } else {
                Exception(error.message ?: "Некорректные данные подписки", error)
            }
        }
    }
}
