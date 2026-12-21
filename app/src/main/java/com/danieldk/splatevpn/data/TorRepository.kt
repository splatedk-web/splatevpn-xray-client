package com.danieldk.splatevpn.data

import android.content.Context
import android.util.AtomicFile
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TorRepository internal constructor(
    private val context: Context,
    private val fetchSubscription: suspend (String, String, Boolean) -> SubscriptionResponse
) {
    @Inject
    constructor(@ApplicationContext context: Context, transport: SubscriptionTransport,
        settings: SettingsManager = SettingsManager(context), antiDpi: SubscriptionAntiDpi? = null) : this(context,
        { url, agent, viaVpn -> transport.fetchWithFallback(url, agent, viaVpn, settings, antiDpi) })

    private val file = AtomicFile(File(context.noBackupFilesDir, "tor-settings.json"))
    private val gson = Gson()
    private val mutex = Mutex()
    private val updateMutex = Mutex()
    private var loaded = false
    private val _settings = MutableStateFlow(TorSettings())
    val settings = _settings.asStateFlow()
    private val _storageError = MutableStateFlow<String?>(null)
    val storageError = _storageError.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            val loadedSettings = load()
            if (_storageError.value == null &&
                loadedSettings.bridges.isEmpty() &&
                loadedSettings.bridgeSubscriptions.isNotEmpty()
            ) {
                ensureBridgesReady()
            }
        }
    }

    fun current(): TorSettings = settings.value

    suspend fun load(): TorSettings = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        _settings.value
    } }

    /**
     * Ensures at least one bridge list is downloaded when the user has bridge subscriptions
     * configured (e.g. default TOR_TOP100_SUBSCRIPTION on first install) but zero cached bridges.
     */
    suspend fun ensureBridgesReady(): TorSettings {
        val current = load()
        if (current.bridges.isNotEmpty() || current.bridgeSubscriptions.isEmpty()) return current
        for (source in current.bridgeSubscriptions) {
            if (source.bridges.isNotEmpty()) continue
            val res = updateSubscription(source.url, null, SubscriptionUpdate.INITIAL_LOAD)
            if (res.isSuccess && (res.getOrNull() ?: 0) > 0) {
                return load()
            }
        }
        return load()
    }

    private fun loadLocked() {
        if (loaded) return
        try {
            if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
                val json = file.openRead().use { it.readLimited(TorConfigParser.MAX_BYTES).toString(Charsets.UTF_8) }
                _settings.value = TorConfigParser.parseSavedSettings(json)
                    .withDefaultBridgeSubscription()
                    .withAutomaticBridges()
                TorSubscriptionWorker.schedule(context, _settings.value.autoUpdate && _settings.value.bridgeSubscriptions.isNotEmpty())
            } else {
                _settings.value = TorSettings().withDefaultBridgeSubscription()
            }
        } catch (_: Exception) {
            // Keep the unreadable original for recovery; never silently replace it on app launch.
            _storageError.value = "Saved Tor settings could not be read. Save valid settings to replace them."
        }
        loaded = true
    }

    suspend fun save(value: TorSettings) = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        persistLocked(TorConfigParser.validate(value).withDefaultBridgeSubscription())
    } }

    suspend fun toggleFavoriteBridge(bridge: String): Boolean = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        val current = _settings.value
        val normalized = runCatching { TorConfigParser.validateBridge(bridge) }.getOrNull() ?: return@withLock false
        if (normalized !in current.bridges) return@withLock false
        val isNowFavorite = normalized !in current.favoriteBridges
        val updatedFavorites = if (isNowFavorite) current.favoriteBridges + normalized
            else current.favoriteBridges.filterNot { it == normalized }
        persistLocked(TorConfigParser.validate(current.copy(favoriteBridges = updatedFavorites)))
        isNowFavorite
    } }

    suspend fun removeSubscription(url: String) = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        val current = _settings.value
        val remaining = current.bridgeSubscriptions.filterNot { it.url == url }
        if (remaining.size != current.bridgeSubscriptions.size) {
            persistLocked(current.withBridgeSources(remaining))
        }
    } }

    suspend fun removeManualBridge(bridge: String) = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        val current = _settings.value
        val manual = current.manualBridges()
        val remaining = manual.filterNot { it == bridge }
        if (remaining.size != manual.size) {
            persistLocked(current.withBridgeSources(manual = remaining))
        }
    } }

    suspend fun clearManualBridges() = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        val current = _settings.value
        if (current.manualBridges().isNotEmpty()) {
            persistLocked(current.withBridgeSources(manual = emptyList()))
        }
    } }

    suspend fun addTop100Subscription() = withContext(Dispatchers.IO) { mutex.withLock {
        loadLocked()
        val current = _settings.value
        if (current.bridgeSubscriptions.none { it.url == TOR_TOP100_SUBSCRIPTION }) {
            require(current.bridgeSubscriptions.size < TorConfigParser.MAX_SUBSCRIPTIONS) { "Too many Tor subscriptions" }
            val source = TorBridgeSubscription(TOR_TOP100_SUBSCRIPTION, emptyList())
            persistLocked(current.copy(bridgeSubscriptions = listOf(source) + current.bridgeSubscriptions))
        }
    } }

    /** Fetches fresh official bridges from Tor Moat / Circumvention API (#19) and merges them into manual bridges. */
    suspend fun fetchMoatBridges(countryCode: String? = null, frontHost: String? = null): Result<Int> = withContext(Dispatchers.IO) {
        val fetched = TorMoatClient.fetchBridges(countryCode = countryCode, frontHost = frontHost)
        val moat = fetched.getOrElse { return@withContext Result.failure(it) }
        mutex.withLock {
            loadLocked()
            val current = _settings.value
            val mergedManual = (moat.bridges + current.manualBridges()).distinct().take(TorConfigParser.MAX_BRIDGES)
            persistLocked(current.withBridgeSources(manual = mergedManual).copy(useBridges = true))
            Result.success(moat.bridges.size)
        }
    }

    private fun persistLocked(value: TorSettings) {
        val effective = value.withAutomaticBridges()
        val bytes = gson.toJson(effective).toByteArray(Charsets.UTF_8)
        require(bytes.size <= TorConfigParser.MAX_BYTES) { "Tor settings exceed 1 MB" }
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        _storageError.value = null
        _settings.value = effective
        TorSubscriptionWorker.schedule(context, value.autoUpdate && value.bridgeSubscriptions.isNotEmpty())
    }

    suspend fun importText(text: String): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val imported = TorConfigParser.parsePasted(text)
            mutex.withLock {
                loadLocked()
                persistLocked(applyImport(_settings.value, imported))
            }
            Result.success(imported.bridges.size)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    private enum class SubscriptionUpdate { IMPORT, REFRESH, INITIAL_LOAD }

    suspend fun updateSubscription(url: String, settingsOverride: TorSettings? = null): Result<Int> =
        updateSubscription(url, settingsOverride, SubscriptionUpdate.IMPORT)

    suspend fun refreshSubscription(url: String): Result<Int> =
        updateSubscription(url, null, SubscriptionUpdate.REFRESH)

    private suspend fun updateSubscription(
        url: String,
        settingsOverride: TorSettings?,
        mode: SubscriptionUpdate
    ): Result<Int> = withContext(Dispatchers.IO) {
        updateMutex.withLock {
            try {
                NetworkAccessPolicy.requireUpdates(context)
                val before = load()
                val normalized = TorConfigParser.normalizeSubscriptionUrl(url)
                val existing = before.bridgeSubscriptions.firstOrNull { it.url == normalized }
                val shouldDownload = when (mode) {
                    SubscriptionUpdate.IMPORT -> true
                    SubscriptionUpdate.REFRESH -> existing != null && before.autoUpdate
                    SubscriptionUpdate.INITIAL_LOAD -> existing != null && before.bridges.isEmpty()
                }
                if (!shouldDownload) {
                    return@withLock Result.success(0)
                }
                val viaVpn = context.getSharedPreferences("splate_prefs", Context.MODE_PRIVATE)
                    .getBoolean("source_downloads_via_vpn", false)
                var fetchedImport: TorImport? = null
                var lastFailure: Exception? = null
                for (candidateUrl in torBridgeSubscriptionCandidates(normalized)) {
                    try {
                        val response = NetworkAccessPolicy.withUpdates(context) {
                            fetchSubscription(candidateUrl, "SplateVPN-Tor/1.0", viaVpn)
                        }
                        if (!response.isSuccessful) throw SubscriptionHttpException(response.code)
                        fetchedImport = TorConfigParser.parseSubscription(response.content)
                        break
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (isSubscriptionCertificateFailure(error) ||
                            error is SubscriptionDowngradeException ||
                            error is SecurityException ||
                            (error is SubscriptionHttpException && error.status in setOf(401, 403, 407, 451))
                        ) throw error
                        lastFailure = error
                    }
                }
                val imported = fetchedImport ?: throw (lastFailure ?: IllegalArgumentException("Tor subscription unavailable"))
                mutex.withLock {
                    loadLocked()
                    val latest = _settings.value
                    if (mode == SubscriptionUpdate.INITIAL_LOAD) {
                        if (latest.bridges.isNotEmpty() ||
                            latest.bridgeSubscriptions.none { it.url == normalized && it.bridges.isEmpty() }
                        ) {
                            return@withLock Result.success(0)
                        }
                    } else {
                        check(latest.copy(favoriteBridges = emptyList()) == before.copy(favoriteBridges = emptyList())) {
                            "Tor settings changed during download. Retry the import."
                        }
                    }
                    val base = settingsOverride ?: latest
                    val draft = base.copy(favoriteBridges = latest.favoriteBridges)
                    val source = TorBridgeSubscription(normalized, imported.bridges.ifEmpty { existing?.bridges.orEmpty() })
                    val sources = if (existing == null) base.bridgeSubscriptions + source
                        else base.bridgeSubscriptions.map { if (it.url == normalized) source else it }
                    val merged = draft.withBridgeSources(sources)
                    val wasDownloaded = existing != null &&
                        (existing.url != TOR_TOP100_SUBSCRIPTION || existing.bridges.isNotEmpty())
                    val updated = if (mode != SubscriptionUpdate.IMPORT || (wasDownloaded && settingsOverride == null)) merged else merged.copy(
                        useBridges = imported.useBridges ?: (imported.bridges.isNotEmpty() || merged.useBridges),
                        directOnly = imported.useBridges?.let { !it } ?: merged.directOnly,
                        entryNodes = imported.entryNodes ?: merged.entryNodes,
                        exitNodes = imported.exitNodes ?: merged.exitNodes,
                        excludeNodes = imported.excludeNodes ?: merged.excludeNodes,
                        strictNodes = imported.strictNodes ?: merged.strictNodes
                    )
                    persistLocked(TorConfigParser.validate(updated.copy(
                        lastImportSkipped = imported.skippedBridges,
                        lastUpdatedAt = System.currentTimeMillis()
                    )))
                }
                Result.success(imported.bridges.size)
            } catch (error: CancellationException) { throw error
            } catch (error: Exception) { Result.failure(error) }
        }
    }

    private fun applyImport(before: TorSettings, imported: TorImport): TorSettings = TorConfigParser.validate(
        before.withBridgeSources(manual = before.manualBridges() + imported.bridges).copy(
            lastImportSkipped = imported.skippedBridges,
            useBridges = imported.useBridges ?: (imported.bridges.isNotEmpty() || before.useBridges),
            directOnly = imported.useBridges?.let { !it } ?: before.directOnly,
            entryNodes = imported.entryNodes ?: before.entryNodes,
            exitNodes = imported.exitNodes ?: before.exitNodes,
            excludeNodes = imported.excludeNodes ?: before.excludeNodes,
            strictNodes = imported.strictNodes ?: before.strictNodes
        )
    )
}
