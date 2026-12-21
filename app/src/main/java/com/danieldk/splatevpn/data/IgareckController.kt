package com.danieldk.splatevpn.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal const val IGARECK_STARTING = "Anti-DPI: starting…"
internal const val IGARECK_TUNING = "Anti-DPI: finding a strategy…"
internal const val IGARECK_SETUP_REQUIRED = "Anti-DPI: connect the module from Home."
internal const val IGARECK_ACTIVATION_PENDING = "Anti-DPI: the network module is still connecting."
internal const val IGARECK_WIFI_REQUIRED = "Anti-DPI: waiting for trusted Wi-Fi."
internal const val IGARECK_DEBUGGING_OFF = "Anti-DPI: wireless debugging is off."

internal fun IgareckRuntime.Status.canReconnectAdb(background: Boolean): Boolean {
    if (!paired || pairingRequired || !networkPermission || adbLocalNetworkDenied ||
        !wifiConnected || activationBusy || awaitingUsb || activated) return false
    if (background) return restoreOnWifi && wirelessEnabled == 1
    return wirelessEnabled != 0 || wirelessCanEnable
}

/** Never enable debugging or retry a dismissed network prompt during background restoration. */
internal fun IgareckRuntime.Status.backgroundWifiWait(waitForWifi: Boolean): String? {
    if (!waitForWifi || !restoreOnWifi || !paired || pairingRequired || !networkPermission ||
        adbLocalNetworkDenied || activated || running || activationBusy || awaitingUsb
    ) return null
    return when {
        !wifiConnected -> IGARECK_WIFI_REQUIRED
        wirelessEnabled == 0 -> IGARECK_DEBUGGING_OFF
        else -> null
    }
}

internal const val IGARECK_START_FAILED = "Anti-DPI: the saved strategy could not start."
private const val DAY_MS = 24 * 60 * 60 * 1000L
private const val STRATEGY_SCAN_BUDGET_MS = 45_000L
private const val MANUAL_STRATEGY_SCAN_BUDGET_MS = 90_000L
private const val STRATEGY_START_TIMEOUT_MS = 15_000L
private const val STRATEGY_RESTORE_TIMEOUT_MS = 25_000L
private const val AUTOMATIC_MIN_COVERAGE_GAIN = 2

internal fun igareckTuningDue(lastCheckMs: Long, nowMs: Long): Boolean =
    lastCheckMs <= 0 || lastCheckMs > nowMs || nowMs - lastCheckMs >= DAY_MS

internal enum class IgareckTransport(val key: String) {
    WIFI("wifi"), CELLULAR("cellular"), ETHERNET("ethernet")
}

internal data class IgareckTuningNetwork(val network: Network, val transport: IgareckTransport?)

internal class IgareckStrategyHistory(private val preferences: SharedPreferences) {
    fun profileFor(transport: IgareckTransport?): String =
        profileFor(transport, HybridBypassEngine.ADB_NFQWS2)

    fun profileFor(transport: IgareckTransport?, engine: HybridBypassEngine): String {
        if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) {
            val saved = transport?.let { preferences.getString("socket_strategy_${it.key}", null) }
                ?: preferences.getString("socket_strategy", null)
            return if (SocketDesyncCatalog.isSocketProfile(saved)) saved!! else SocketDesyncCatalog.DEFAULT_ID
        }
        val saved = transport?.let { preferences.getString("tcp_strategy_${it.key}", null) }
            ?: preferences.getString("tcp_strategy", null)
        return if (saved != null && saved.startsWith("T")) saved else "T1"
    }

    fun saveProfile(transport: IgareckTransport?, profile: String) {
        val engine = if (SocketDesyncCatalog.isSocketProfile(profile)) {
            HybridBypassEngine.SOCKET_ZERO_ROOT
        } else {
            HybridBypassEngine.ADB_NFQWS2
        }
        saveProfile(transport, engine, profile)
    }

    fun saveProfile(transport: IgareckTransport?, engine: HybridBypassEngine, profile: String) {
        val prefix = if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) "socket_strategy" else "tcp_strategy"
        val key = transport?.let { "${prefix}_${it.key}" } ?: prefix
        preferences.edit().putString(key, profile).apply()
    }

    fun isDue(transport: IgareckTransport, nowMs: Long, engine: HybridBypassEngine = HybridBypassEngine.ADB_NFQWS2): Boolean {
        val key = if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) {
            "last_socket_sample_check_ms_${transport.key}"
        } else {
            "last_paired_sample_check_ms_${transport.key}"
        }
        return igareckTuningDue(preferences.getLong(key, 0), nowMs)
    }

    fun recordCheck(
        transport: IgareckTransport?,
        nowMs: Long,
        profile: String? = null,
        engine: HybridBypassEngine = HybridBypassEngine.ADB_NFQWS2
    ) {
        if (transport == null) {
            if (profile != null) saveProfile(null, engine, profile)
            return
        }
        val tsKey = if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) {
            "last_socket_sample_check_ms_${transport.key}"
        } else {
            "last_paired_sample_check_ms_${transport.key}"
        }
        val profKey = if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) {
            "socket_strategy_${transport.key}"
        } else {
            "tcp_strategy_${transport.key}"
        }
        preferences.edit().apply {
            putLong(tsKey, nowMs)
            if (profile != null) putString(profKey, profile)
        }.apply()
    }
}

internal class IgareckPreparationException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause), ExpectedOperationalError

/**
 * Coordinates the 3-tier Anti-DPI runtime (Root nfqws2, ADB nfqws2, Zero-Root SocketDesync)
 * shared by VPN, probes, Tor, SmartDNS, and the Phone/TV settings UI.
 */
@Singleton
class IgareckController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsManager,
    private val servers: ServerRepository
) {
    private val operations = Mutex()
    private val history = IgareckStrategyHistory(context.getSharedPreferences("igareck_ui", Context.MODE_PRIVATE))

    private val isTv: Boolean
        get() = IgareckRuntime.isTelevision(context)

    internal fun effectiveEngine(): HybridBypassEngine {
        val preferred = settings.getChainProxyConfig().engine
        val status = runCatching { IgareckRuntime.status(context) }.getOrNull()
        return if (status != null) {
            IgareckRuntime.resolveEffectiveEngine(preferred, status, isTv = isTv)
        } else if (!isTv && IgareckRuntime.isAdbNfqwsSupported) {
            HybridBypassEngine.ADB_NFQWS2
        } else {
            HybridBypassEngine.SOCKET_ZERO_ROOT
        }
    }

    internal fun profileFor(route: IgareckTuningNetwork?, engine: HybridBypassEngine = effectiveEngine()): String =
        history.profileFor(route?.transport, engine)

    internal fun currentSavedProfile(engine: HybridBypassEngine = effectiveEngine()): String =
        profileFor(tuningNetwork(), engine)

    internal fun saveProfile(
        profile: String,
        route: IgareckTuningNetwork? = tuningNetwork(),
        engine: HybridBypassEngine? = null
    ) {
        val targetEngine = engine ?: if (SocketDesyncCatalog.isSocketProfile(profile)) {
            HybridBypassEngine.SOCKET_ZERO_ROOT
        } else {
            HybridBypassEngine.ADB_NFQWS2
        }
        history.saveProfile(route?.transport, targetEngine, profile)
    }

    private fun recordCheck(route: IgareckTuningNetwork, engine: HybridBypassEngine, profile: String? = null) {
        history.recordCheck(route.transport, System.currentTimeMillis(), profile, engine)
    }

    internal suspend fun <T> serialized(action: suspend () -> T): T = operations.withLock { action() }

    internal suspend fun stopIfDisabled() = serialized {
        if (settings.getChainProxyConfig().mode != ChainProxyMode.IGARECK) {
            IgareckRuntime.stop(context)
        }
    }

    internal suspend fun stopIfIdle(): Boolean = serialized {
        withContext(Dispatchers.IO) {
            if (IgareckRuntime.isSupported && IgareckRuntime.status(context).anyRunning) {
                IgareckRuntime.stop(context)
                true
            } else {
                false
            }
        }
    }

    internal suspend fun applyProfileForCurrentEngine(profile: String, restart: Boolean = false) = serialized {
        applyProfileUnlocked(profile, restart)
    }

    internal suspend fun applyProfileUnlocked(profile: String, restart: Boolean = false) {
        withContext(Dispatchers.IO) {
            val engine = if (SocketDesyncCatalog.isSocketProfile(profile)) {
                HybridBypassEngine.SOCKET_ZERO_ROOT
            } else {
                val resolved = effectiveEngine()
                if (resolved == HybridBypassEngine.SOCKET_ZERO_ROOT) {
                    val st = IgareckRuntime.status(context)
                    when {
                        IgareckRuntime.isRootNfqwsSupported && st.rootActivated -> HybridBypassEngine.ROOT_NFQWS2
                        IgareckRuntime.isAdbNfqwsSupported && st.activated -> HybridBypassEngine.ADB_NFQWS2
                        else -> HybridBypassEngine.SOCKET_ZERO_ROOT
                    }
                } else {
                    resolved
                }
            }
            applyForEngine(engine, profile, timeoutMs = STRATEGY_RESTORE_TIMEOUT_MS, restart = restart)
        }
    }

    internal suspend fun prepare(
        target: ServerNode?,
        allowTuning: () -> Boolean,
        waitForWifi: Boolean = false,
        requireStandalone: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): Network? {
        if (!requireStandalone && settings.getChainProxyConfig().mode != ChainProxyMode.IGARECK) return null
        return serialized {
            val chainConfig = settings.getChainProxyConfig()
            if (!requireStandalone && chainConfig.mode != ChainProxyMode.IGARECK) return@serialized null
            try {
                withContext(Dispatchers.IO) {
                    var status = IgareckRuntime.status(context)
                    val tv = isTv
                    var engine = IgareckRuntime.resolveEffectiveEngine(chainConfig.engine, status, isTv = tv)
                    if (tv && ((engine == HybridBypassEngine.ADB_NFQWS2 &&
                                (!IgareckRuntime.isAdbNfqwsSupported || !status.adbTapCompatible)) ||
                            (engine == HybridBypassEngine.ROOT_NFQWS2 && !IgareckRuntime.isRootNfqwsSupported))) {
                        throw IgareckPreparationException(IGARECK_SETUP_REQUIRED)
                    }

                    engine = ensureEngineReady(engine, chainConfig.engine, status, waitForWifi, onProgress)
                    status = IgareckRuntime.status(context)
                    if (chainConfig.engine == HybridBypassEngine.AUTO &&
                        engine == HybridBypassEngine.ADB_NFQWS2 && status.adbEthernetUnavailable
                    ) engine = HybridBypassEngine.SOCKET_ZERO_ROOT

                    val route = tuningNetwork()
                    val original = profileFor(route, engine)
                    val transport = route?.transport
                    val isEngineRunning = isEngineRunning(status, engine)
                    val activeProfile = activeProfileForEngine(status, engine)

                    if (transport != null && allowTuning() && settings.areChecksAllowed() &&
                        history.isDue(transport, System.currentTimeMillis(), engine) &&
                        isEngineControllable(status, engine)
                    ) {
                        onProgress(IGARECK_TUNING)
                        tune(target?.id, route, engine, allowTuning)
                    } else if (!isEngineRunning || (isEngineControllable(status, engine) && activeProfile != original)) {
                        onProgress(IGARECK_STARTING)
                        try {
                            applyForEngine(engine, original, timeoutMs = STRATEGY_RESTORE_TIMEOUT_MS)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            val nowStatus = IgareckRuntime.status(context)
                            if (isEngineRunning(nowStatus, engine)) {
                                Log.w("Igareck", "Keeping running Anti-DPI proxy after background switch failure", error)
                            } else if (chainConfig.engine == HybridBypassEngine.AUTO && engine != HybridBypassEngine.SOCKET_ZERO_ROOT) {
                                Log.w("Igareck", "Falling back to Zero-Root SocketDesync after $engine start failure: ${error.message}")
                                val socketProfile = profileFor(route, HybridBypassEngine.SOCKET_ZERO_ROOT)
                                applyForEngine(HybridBypassEngine.SOCKET_ZERO_ROOT, socketProfile, timeoutMs = STRATEGY_RESTORE_TIMEOUT_MS)
                            } else if (engine == HybridBypassEngine.ADB_NFQWS2 && !nowStatus.activated) {
                                throw IgareckPreparationException(IGARECK_SETUP_REQUIRED, error)
                            } else {
                                throw error
                            }
                        }
                    } else if (engine == HybridBypassEngine.ROOT_NFQWS2) {
                        IgareckRuntime.rootRefreshUplink(context)
                    }
                    route?.network
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: IgareckPreparationException) {
                throw error
            } catch (error: Exception) {
                Log.e("Igareck", "Anti-DPI preparation failed: ${error.message}", error)
                throw IgareckPreparationException(IGARECK_START_FAILED, error)
            }
        }
    }

    private suspend fun ensureEngineReady(
        chosen: HybridBypassEngine,
        preferred: HybridBypassEngine,
        initialStatus: IgareckRuntime.Status,
        waitForWifi: Boolean,
        onProgress: (String) -> Unit
    ): HybridBypassEngine {
        return when (chosen) {
            HybridBypassEngine.SOCKET_ZERO_ROOT -> HybridBypassEngine.SOCKET_ZERO_ROOT

            HybridBypassEngine.ROOT_NFQWS2 -> {
                if (initialStatus.rootActivated) return HybridBypassEngine.ROOT_NFQWS2
                onProgress(IGARECK_STARTING)
                try {
                    IgareckRuntime.rootActivate(context)
                    HybridBypassEngine.ROOT_NFQWS2
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (preferred == HybridBypassEngine.AUTO) {
                        Log.w("Igareck", "Root Anti-DPI activation unavailable; falling back to Zero-Root SocketDesync", error)
                        HybridBypassEngine.SOCKET_ZERO_ROOT
                    } else {
                        throw IgareckPreparationException(error.message ?: IGARECK_SETUP_REQUIRED, error)
                    }
                }
            }

            HybridBypassEngine.ADB_NFQWS2 -> {
                if (initialStatus.activated) return HybridBypassEngine.ADB_NFQWS2
                if (initialStatus.running) {
                    IgareckRuntime.reattach(context)
                    if (awaitActivation(3_500)) return HybridBypassEngine.ADB_NFQWS2
                }
                onProgress(IGARECK_STARTING)
                try {
                    recoverActivation(waitForWifi)
                    HybridBypassEngine.ADB_NFQWS2
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (preferred == HybridBypassEngine.AUTO) {
                        Log.w("Igareck", "ADB Anti-DPI unavailable (${error.message}); falling back to Zero-Root SocketDesync")
                        HybridBypassEngine.SOCKET_ZERO_ROOT
                    } else {
                        throw error
                    }
                }
            }

            HybridBypassEngine.AUTO ->
                HybridBypassEngine.SOCKET_ZERO_ROOT
        }
    }

    private fun isEngineRunning(status: IgareckRuntime.Status, engine: HybridBypassEngine): Boolean = when (engine) {
        HybridBypassEngine.ROOT_NFQWS2 -> status.rootRunning
        HybridBypassEngine.ADB_NFQWS2 -> status.running
        HybridBypassEngine.SOCKET_ZERO_ROOT -> status.socketRunning
        HybridBypassEngine.AUTO -> status.anyRunning
    }

    private fun isEngineControllable(status: IgareckRuntime.Status, engine: HybridBypassEngine): Boolean = when (engine) {
        HybridBypassEngine.ROOT_NFQWS2 -> status.rootActivated
        HybridBypassEngine.ADB_NFQWS2 -> status.activated
        HybridBypassEngine.SOCKET_ZERO_ROOT -> true
        HybridBypassEngine.AUTO -> true
    }

    private fun activeProfileForEngine(status: IgareckRuntime.Status, engine: HybridBypassEngine): String = when (engine) {
        HybridBypassEngine.ROOT_NFQWS2 -> status.rootProfile
        HybridBypassEngine.ADB_NFQWS2 -> status.profile
        HybridBypassEngine.SOCKET_ZERO_ROOT -> status.socketProfile
        HybridBypassEngine.AUTO -> status.effectiveProfile
    }

    private suspend fun applyForEngine(
        engine: HybridBypassEngine,
        profile: String,
        timeoutMs: Long = STRATEGY_RESTORE_TIMEOUT_MS,
        restart: Boolean = false
    ) {
        when (engine) {
            HybridBypassEngine.ROOT_NFQWS2 -> {
                IgareckRuntime.rootApply(context, profile)
            }
            HybridBypassEngine.ADB_NFQWS2 -> {
                IgareckRuntime.apply(context, profile, timeoutMs = timeoutMs, restart = restart)
            }
            HybridBypassEngine.SOCKET_ZERO_ROOT, HybridBypassEngine.AUTO -> {
                IgareckRuntime.socketApply(context, profile, restart = restart)
            }
        }
    }

    private suspend fun recoverActivation(waitForWifi: Boolean) {
        IgareckRuntime.reattach(context)
        // Reattach an existing worker first. A saved pairing should not wait several seconds
        // for a worker that has already exited.
        if (awaitActivation(750)) return
        val status = IgareckRuntime.status(context)
        if (status.activated) return
        status.backgroundWifiWait(waitForWifi)?.let { throw IgareckPreparationException(it) }
        val activating = status.activationBusy || status.awaitingUsb
        val requestedReconnect = status.canReconnectAdb(waitForWifi)
        if (requestedReconnect) {
            IgareckRuntime.activate(context, IgareckRuntime.ActivationAction.RECONNECT)
        } else if (!activating) {
            throw IgareckPreparationException(IGARECK_SETUP_REQUIRED)
        }
        if (awaitActivation(18_000, failFast = true)) return
        val latest = IgareckRuntime.status(context)
        if (latest.activated) return
        latest.backgroundWifiWait(waitForWifi)?.let { throw IgareckPreparationException(it) }
        val pending = latest.activationBusy || latest.awaitingUsb || (requestedReconnect && !latest.activationFailed)
        throw IgareckPreparationException(if (pending) IGARECK_ACTIVATION_PENDING else IGARECK_SETUP_REQUIRED)
    }

    private suspend fun awaitActivation(timeoutMs: Long, failFast: Boolean = false): Boolean = withTimeoutOrNull(timeoutMs) {
        var sawBusy = false
        var ticks = 0
        while (true) {
            val current = IgareckRuntime.status(context)
            if (current.activated) return@withTimeoutOrNull true
            if (failFast) {
                sawBusy = sawBusy || current.activationBusy
                if (!current.activationBusy && !current.awaitingUsb && (sawBusy || ++ticks > 6) && current.activationFailed) {
                    return@withTimeoutOrNull false
                }
                if (!current.paired || !current.networkPermission || !current.wifiConnected) {
                    return@withTimeoutOrNull false
                }
            }
            delay(250)
        }
        false
    } ?: false

    internal fun tuningNetwork(): IgareckTuningNetwork? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = NetworkAccessPolicy.underlyingVpnNetwork() ?: connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        ) return null
        val transport = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> IgareckTransport.ETHERNET
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> IgareckTransport.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> IgareckTransport.CELLULAR
            else -> null
        }
        return IgareckTuningNetwork(network, transport)
    }

    internal suspend fun findStrategy(
        preferredId: String?,
        route: IgareckTuningNetwork,
        canScan: () -> Boolean,
        onAttempt: (profile: String, number: Int, total: Int) -> Unit
    ): IgareckStrategyScan = serialized {
        withContext(Dispatchers.IO) {
            val engine = effectiveEngine()
            scanAndApply(preferredId, route, engine, canScan, onAttempt = onAttempt)
        }
    }

    private suspend fun tune(
        preferredId: String?,
        route: IgareckTuningNetwork,
        engine: HybridBypassEngine,
        allowTuning: () -> Boolean
    ) {
        fun canTune() = allowTuning() && settings.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
            settings.areChecksAllowed() && tuningNetwork() == route
        try {
            scanAndApply(preferredId, route, engine, ::canTune, minimumCoverageGain = AUTOMATIC_MIN_COVERAGE_GAIN)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("Igareck", "Daily strategy check did not complete: ${error.message}", error)
            if (canTune()) recordCheck(route, engine)
            if (settings.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
                !isEngineRunning(IgareckRuntime.status(context), engine)
            ) {
                val fallbackProfile = profileFor(tuningNetwork() ?: route, engine)
                Log.w("Igareck", "Falling back to saved Anti-DPI strategy $fallbackProfile after tuning error")
                runCatching { IgareckRuntime.stopBatch(context) }
                try {
                    applyForEngine(engine, fallbackProfile, timeoutMs = STRATEGY_RESTORE_TIMEOUT_MS, restart = true)
                } catch (fallbackError: CancellationException) {
                    throw fallbackError
                } catch (fallbackError: Exception) {
                    fallbackError.addSuppressed(error)
                    throw fallbackError
                }
            }
        }
    }

    private suspend fun scanAndApply(
        preferredId: String?,
        route: IgareckTuningNetwork,
        engine: HybridBypassEngine,
        canScan: () -> Boolean,
        minimumCoverageGain: Int = 0,
        onAttempt: (String, Int, Int) -> Unit = { _, _, _ -> }
    ): IgareckStrategyScan {
        if (!canScan()) return IgareckStrategyScan(0, null)
        val original = profileFor(route, engine)
        val enabled = settings.getChainProxyConfig().mode == ChainProxyMode.IGARECK
        val isManual = minimumCoverageGain == 0
        val budgetMs = if (isManual) MANUAL_STRATEGY_SCAN_BUDGET_MS else STRATEGY_SCAN_BUDGET_MS
        val deadline = SystemClock.elapsedRealtime() + budgetMs
        var attemptedProfile: String? = null
        var startedProfile: String? = null
        var settled = false
        var failure: Exception? = null

        suspend fun applyProfile(
            profile: String,
            timeoutMs: Long = STRATEGY_RESTORE_TIMEOUT_MS,
            forceRestart: Boolean = false
        ) {
            val restart = forceRestart || attemptedProfile != startedProfile
            attemptedProfile = profile
            startedProfile = null
            applyForEngine(engine, profile, timeoutMs = timeoutMs, restart = restart)
            startedProfile = profile
        }

        try {
            val sample = servers.igareckTuningSample(preferredId)
            if (sample.isEmpty() || (!isManual && sample.size < minimumCoverageGain)) {
                if (enabled) applyProfile(original, STRATEGY_RESTORE_TIMEOUT_MS)
                settled = true
                return IgareckStrategyScan(sample.size, null)
            }
            val profiles = IgareckRuntime.profilesForEngine(context, engine)
            val rotation = System.currentTimeMillis() / DAY_MS
            val useBatch = sample.size >= minimumCoverageGain && profiles.size > 1
            val measuredSampleSize = if (useBatch) minOf(sample.size, IGARECK_BATCH_SAMPLE_SIZE) else sample.size
            val best = if (useBatch) {
                val candidates = if (engine == HybridBypassEngine.SOCKET_ZERO_ROOT) {
                    socketStrategyCandidates(profiles, original, isManual)
                } else if (isManual) {
                    igareckManualStrategyCandidates(profiles, original, rotation)
                } else {
                    igareckAutoTuningCandidates(profiles, original, rotation)
                }
                val batchSample = igareckProbeSample(sample, preferredId, IGARECK_BATCH_SAMPLE_SIZE)
                selectIgareckStrategyBatch(
                    candidates = candidates,
                    batchSize = IGARECK_BATCH_SIZE,
                    minBatchesBeforeEarlyStop = if (isManual) 2 else 1,
                    minimumCoverageGain = minimumCoverageGain,
                    beforeBatch = { batch, checkedCount, totalCount ->
                        settings.requireChecksNetwork()
                        onAttempt(batch.joinToString(", "), checkedCount + 1, totalCount)
                    },
                    startBatch = { batch ->
                        attemptedProfile = batch.first()
                        startedProfile = null
                        when (engine) {
                            HybridBypassEngine.SOCKET_ZERO_ROOT -> IgareckRuntime.socketStartBatch(context, batch)
                            HybridBypassEngine.ROOT_NFQWS2 -> {
                                val numbers = batch.mapNotNull { it.removePrefix("T").toIntOrNull() }.toIntArray()
                                require(numbers.isNotEmpty()) { "No numeric strategy IDs in $batch" }
                                IgareckRuntime.rootStartBatch(context, numbers)
                            }
                            HybridBypassEngine.ADB_NFQWS2, HybridBypassEngine.AUTO -> {
                                val numbers = batch.mapNotNull { it.removePrefix("T").toIntOrNull() }.toIntArray()
                                require(numbers.isNotEmpty()) { "No numeric strategy IDs in $batch" }
                                IgareckRuntime.startBatch(context, numbers)
                            }
                        }
                    },
                    measurePort = { profile, port ->
                        servers.testIgareckSample(batchSample, socksPort = port).also { measurements ->
                            Log.i("Igareck", "${route.transport} [$engine] $profile (port $port): ${measurements.count { it > 0 }}/${measurements.size} transfers passed")
                        }
                    },
                    stopBatch = {
                        IgareckRuntime.stopBatch(context)
                        attemptedProfile = null
                        startedProfile = null
                    },
                    keepScanning = canScan,
                    remainingBudgetMs = { deadline - SystemClock.elapsedRealtime() }
                )
            } else {
                val candidates = if (sample.size < minimumCoverageGain) listOf(original) else {
                    igareckStrategyCandidates(profiles, original, rotation)
                }
                selectIgareckStrategy(
                    candidates,
                    beforeAttempt = { index, profile ->
                        settings.requireChecksNetwork()
                        onAttempt(profile, index + 1, candidates.size)
                    },
                    start = { applyProfile(it, STRATEGY_START_TIMEOUT_MS) },
                    measure = {
                        servers.testIgareckSample(sample).also { measurements ->
                            Log.i("Igareck", "${route.transport} [$engine] $startedProfile: ${measurements.count { it > 0 }}/${measurements.size} transfers passed")
                        }
                    },
                    minimumCoverageGain = minimumCoverageGain,
                    requireNoBaselineRegression = true,
                    stopOnFullCoverage = true,
                    keepScanning = canScan,
                    remainingBudgetMs = { deadline - SystemClock.elapsedRealtime() }
                )
            }
            if (!canScan()) return IgareckStrategyScan(measuredSampleSize, null)
            if (enabled) applyProfile(best?.profile ?: original, STRATEGY_RESTORE_TIMEOUT_MS, forceRestart = useBatch)
            else if (attemptedProfile != null) IgareckRuntime.stop(context)
            if (!canScan()) return IgareckStrategyScan(measuredSampleSize, null)
            recordCheck(route, engine, best?.profile)
            settled = true
            Log.i("Igareck", "${route.transport} [$engine] strategy check: $original -> ${best?.profile ?: original}")
            if (enabled && best != null && best.profile != original) {
                settings.invalidateServerSelection()
                servers.invalidateAllServerQuality()
            }
            return IgareckStrategyScan(measuredSampleSize, best)
        } catch (error: Exception) {
            failure = error
            throw error
        } finally {
            if (!settled && (enabled || attemptedProfile != null)) withContext(NonCancellable) {
                try {
                    if (settings.getChainProxyConfig().mode == ChainProxyMode.IGARECK) {
                        applyProfile(profileFor(tuningNetwork() ?: route, engine), STRATEGY_RESTORE_TIMEOUT_MS, forceRestart = true)
                    } else if (attemptedProfile != null) {
                        IgareckRuntime.stop(context)
                    }
                } catch (error: Exception) {
                    failure?.addSuppressed(error)
                    if (isEngineRunning(IgareckRuntime.status(context), engine)) {
                        Log.w("Igareck", "Keeping running Anti-DPI proxy after strategy restore error", error)
                    } else if (failure == null) {
                        throw IgareckPreparationException(IGARECK_START_FAILED, error)
                    }
                }
            }
        }
    }

    private fun socketStrategyCandidates(profiles: List<String>, current: String, isManual: Boolean): List<String> {
        val available = profiles.distinct()
        val prioritized = SocketDesyncCatalog.recommendedIds.filter { it in available && it != current }
        val rest = available.filterNot { it == current || it in prioritized }
        return buildList {
            add(current)
            addAll(prioritized)
            if (isManual) addAll(rest) else addAll(rest.take(4))
        }
    }

    internal companion object {
        fun supportsTuning(server: ServerNode): Boolean =
            ChainProxyConfig.supportsChainingAsTarget(server) && server.fullConfigJson.isNullOrBlank()
    }
}
