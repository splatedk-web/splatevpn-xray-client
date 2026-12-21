package com.danieldk.splatevpn.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.ServerRepository
import com.danieldk.splatevpn.data.probeConfiguration
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.LogEntry
import com.danieldk.splatevpn.data.ServerPingSummary
import com.danieldk.splatevpn.data.UpdateCheckResult
import com.danieldk.splatevpn.data.UpdateInfo
import com.danieldk.splatevpn.data.UpdateDownloadState
import com.danieldk.splatevpn.data.UpdateManager
import com.danieldk.splatevpn.vpn.VpnStatusManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.danieldk.splatevpn.data.withSessionPing
import com.danieldk.splatevpn.data.manualBridges
import com.danieldk.splatevpn.data.withBridgeSources
import com.danieldk.splatevpn.vpn.SplateVpnService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.stateIn
import com.danieldk.splatevpn.data.SpeedtestManager
import com.danieldk.splatevpn.data.SpeedtestState
import com.danieldk.splatevpn.data.BackupManager
import com.danieldk.splatevpn.data.forConnection
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.IgareckController
import com.danieldk.splatevpn.data.IgareckPreparationException
import com.danieldk.splatevpn.data.IGARECK_SETUP_REQUIRED
import com.danieldk.splatevpn.data.IGARECK_TUNING
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val serverRepository: ServerRepository,
    internal val settingsManager: SettingsManager,
    private val igareck: IgareckController,
    private val geoData: com.danieldk.splatevpn.data.GeoDataRepository,
    internal val vpnStatusManager: VpnStatusManager,
    internal val appLogManager: AppLogManager,
    private val updateManager: UpdateManager,
    private val tgWsProxyEngine: com.danieldk.splatevpn.vpn.TgWsProxyEngine,
    private val mtProtoProxyEngine: com.danieldk.splatevpn.vpn.MtProtoProxyEngine,
    private val lanRemoteControlServer: com.danieldk.splatevpn.vpn.LanRemoteControlServer,
    private val torBridgeBenchmark: com.danieldk.splatevpn.vpn.TorBridgeBenchmark,
    private val speedtestManager: SpeedtestManager,
    private val backupManager: BackupManager,
    private val autoBackupManager: com.danieldk.splatevpn.data.AutoBackupManager,
    private val liveConnectionTracker: com.danieldk.splatevpn.vpn.LiveConnectionTracker,
    private val lanShareManager: com.danieldk.splatevpn.vpn.LanShareManager,
    internal val trafficDetails: com.danieldk.splatevpn.data.TrafficDetails,
    private val trafficHistory: com.danieldk.splatevpn.data.TrafficHistory,
    private val connectionChecks: com.danieldk.splatevpn.data.ConnectionChecks,
    private val aiDnsAutoSelector: com.danieldk.splatevpn.data.AiDnsAutoSelector,
    private val adFilters: com.danieldk.splatevpn.data.AdFilterRepository,
    private val temporaryRouting: com.danieldk.splatevpn.data.TemporaryRouting,
    private val networkBindings: com.danieldk.splatevpn.data.NetworkProfileBindings,
    private val profileStore: com.danieldk.splatevpn.data.ConnectionProfiles,
    private val dnsProviderChecker: com.danieldk.splatevpn.data.DnsProviderChecker,
    private val dnsHealthAdvisor: com.danieldk.splatevpn.data.DnsHealthAdvisor,
    private val tunnelHealthAdvisor: com.danieldk.splatevpn.data.TunnelHealthAdvisor,
    private val torRepository: com.danieldk.splatevpn.data.TorRepository,
    private val torRuntime: com.danieldk.splatevpn.vpn.TorRuntime,
    private val torBridgeProbeRepository: com.danieldk.splatevpn.data.TorBridgeProbeRepository,
    val deviceTransferManager: com.danieldk.splatevpn.data.DeviceTransferManager,
    val webDavSyncManager: com.danieldk.splatevpn.data.WebDavSyncManager,
    val cloudBackupManager: com.danieldk.splatevpn.data.CloudBackupManager,
    val cloudBackupLinkImporter: com.danieldk.splatevpn.data.CloudBackupLinkImporter,
    val anonymousReports: com.danieldk.splatevpn.data.AnonymousReportStore,
    val tvPreferences: com.danieldk.splatevpn.data.TvPreferences
) : ViewModel() {
    val tvSettings = tvPreferences.state
    val lastFailoverNotice = vpnStatusManager.lastFailoverNotice
    fun clearFailoverNotice() = vpnStatusManager.clearFailoverNotice()
    fun updateTvSettings(transform: (com.danieldk.splatevpn.data.TvSettingsState) -> com.danieldk.splatevpn.data.TvSettingsState) {
        tvPreferences.update(transform)
    }
    fun applyTvAppSplitPreset(packages: Set<String>, includeOnly: Boolean) {
        settingsManager.setPerAppMode(if (includeOnly) "include" else "all")
        if (includeOnly) {
            viewModelScope.launch(Dispatchers.IO) {
                val installed = runCatching {
                    context.packageManager.getInstalledApplications(0).mapTo(hashSetOf()) { it.packageName }
                }.getOrDefault(emptySet())
                val matched = packages.filter { it in installed }.toSet()
                settingsManager.setPerAppPackages(if (matched.isNotEmpty()) matched else packages)
                emitReconnectIfVpnActive()
            }
        } else {
            emitReconnectIfVpnActive()
        }
    }
    val torSettings = torRepository.settings
    val torState = torRuntime.state
    val torStorageError = torRepository.storageError
    val torBridgeLatencies = torBridgeProbeRepository.bridgeLatencies
    val isProbingTorBridges = torBridgeProbeRepository.isProbing
    val torBridgeSpeeds = combine(torBridgeProbeRepository.bridgeSpeeds, torSettings) { _, settings ->
        torBridgeProbeRepository.speedsFor(settings,
            com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none")
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val torBridgeBenchmarkState = torBridgeBenchmark.state
    private var torBridgeProbeJob: Job? = null

    fun probeTorBridges(targetBridges: List<String>? = null) {
        val settings = torSettings.value
        val bridges = targetBridges ?: settings.bridges
        if (bridges.isEmpty()) return
        if (torBridgeProbeJob?.isActive == true) return
        if (!com.danieldk.splatevpn.data.NetworkAccessPolicy.hasPhysicalInternet(context)) {
            showNoInternetForChecks(willAutoRetry = false)
            return
        }
        torBridgeProbeJob = viewModelScope.launch {
            try { withChecksPolicy(Unit) {
                val network = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none"
                val speed = targetBridges == null && com.danieldk.splatevpn.data.TorBridgeMetric.fromId(settings.bridgeSelectionMetric) == com.danieldk.splatevpn.data.TorBridgeMetric.SPEED
                val transportFilter = if (targetBridges != null) "auto" else settings.bridgeTransport
                val delays = torBridgeProbeRepository.probeBridges(bridges, networkKey = network,
                    transport = transportFilter, totalBudgetMs = if (speed) 3500 else 8000)
                if (speed) torBridgeBenchmark.measure(
                    settings,
                    network,
                    delays,
                    refresh = true,
                    upstreamSocks = settingsManager.getChainProxyConfig().localSocksOrNull()
                )
                Unit
            } } catch (error: CancellationException) { throw error
            } catch (error: Exception) {
                appLogManager.w("Tor", "Bridge measurement failed: ${error.javaClass.simpleName}")
                val res = com.danieldk.splatevpn.ui.theme.localizedResources(
                    context,
                    com.danieldk.splatevpn.ui.theme.appLocale(settingsManager.getAppLanguage(), java.util.Locale.getDefault())
                )
                android.widget.Toast.makeText(context, res.getString(com.danieldk.splatevpn.R.string.tor_speed_unavailable),
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun toggleFavoriteTorBridge(bridge: String) {
        viewModelScope.launch {
            runCatching { torRepository.toggleFavoriteBridge(bridge) }
        }
    }

    fun cancelTorBridgeProbes() { torBridgeProbeJob?.cancel() }

    fun refreshTorCircuit() {
        viewModelScope.launch {
            torRuntime.newIdentity()
        }
    }
    enum class ServerConnectionMode { VPN, ANTI_DPI, TOR }

    val standaloneAntiDpiEnabled = settingsManager.standaloneAntiDpiFlow

    val activeConnectionMode: StateFlow<ServerConnectionMode> = combine(torSettings, standaloneAntiDpiEnabled) { tor, antiDpi ->
        when {
            tor.enabled -> ServerConnectionMode.TOR
            antiDpi -> ServerConnectionMode.ANTI_DPI
            else -> ServerConnectionMode.VPN
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ServerConnectionMode.VPN)

    private val requestedServerBrowserMode = kotlinx.coroutines.flow.MutableStateFlow<ServerConnectionMode?>(null)
    val serverBrowserMode: StateFlow<ServerConnectionMode> = combine(requestedServerBrowserMode, activeConnectionMode) { requested, saved ->
        requested ?: saved
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ServerConnectionMode.VPN)
    val serverBrowserTor: StateFlow<Boolean> = serverBrowserMode.map { it == ServerConnectionMode.TOR }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private var browserModeSyncJob: Job? = null

    private fun isConnectionIdle(state: com.danieldk.splatevpn.vpn.VpnState = vpnState.value): Boolean =
        state in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)

    private fun syncConnectionModeToBrowserTab(mode: ServerConnectionMode) {
        browserModeSyncJob?.cancel()
        browserModeSyncJob = viewModelScope.launch {
            if (!isConnectionIdle()) return@launch
            selectConnectionMode(mode)
        }
    }

    fun browseServerConnectionMode(mode: ServerConnectionMode) {
        requestedServerBrowserMode.value = mode
        if (isConnectionIdle() && activeConnectionMode.value != mode) {
            syncConnectionModeToBrowserTab(mode)
        }
    }

    fun browseServerMode(useTor: Boolean) {
        browseServerConnectionMode(if (useTor) ServerConnectionMode.TOR else ServerConnectionMode.VPN)
    }

    internal fun localizedMessage(ru: String, en: String, zh: String, fa: String): String {
        val lang = com.danieldk.splatevpn.ui.theme.appLocale(
            settingsManager.getAppLanguage(),
            java.util.Locale.getDefault()
        ).language
        return when (lang) {
            "ru" -> ru
            "zh" -> zh
            "fa" -> fa
            else -> en
        }
    }

    fun receiveDeviceTransferInvitation(raw: String): Boolean {
        if (!raw.trim().startsWith("splate-transfer://", ignoreCase = true)) return false
        viewModelScope.launch {
            deviceTransferManager.receiveInvitation(raw).onFailure {
                android.widget.Toast.makeText(
                    context,
                    localizedMessage(
                        ru = "SplateVPN: не удалось открыть перенос настроек. Проверьте Wi-Fi и срок действия QR.",
                        en = "SplateVPN: could not open settings transfer. Check Wi-Fi and QR expiration.",
                        zh = "SplateVPN：无法打开设置传输。请检查 Wi-Fi 及二维码是否过期。",
                        fa = "SplateVPN: امکان باز کردن انتقال تنظیمات وجود ندارد. وای‌فای و انقضای کد QR را بررسی کنید."
                    ),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        return true
    }
    private val torSelectionMutex = kotlinx.coroutines.sync.Mutex()

    /** One explicit mode action also works while the foreground activity is being recreated. */
    suspend fun selectConnectionMode(useTor: Boolean): Result<Unit> =
        selectConnectionMode(if (useTor) ServerConnectionMode.TOR else ServerConnectionMode.VPN)

    suspend fun selectConnectionMode(mode: ServerConnectionMode): Result<Unit> = torSelectionMutex.withLock {
        quickPreferenceSelectionJob?.cancel()
        val caller = kotlinx.coroutines.currentCoroutineContext()[Job]
        manualSelectionJob?.takeIf { it !== caller }?.let { it.cancel(); it.join() }
        settingsManager.invalidateServerSelection()
        val current = torRepository.load()
        val wantTor = mode == ServerConnectionMode.TOR
        val wantAntiDpi = mode == ServerConnectionMode.ANTI_DPI
        requestedServerBrowserMode.value = mode
        if (settingsManager.isStandaloneAntiDpiEnabled() != wantAntiDpi) {
            settingsManager.setStandaloneAntiDpiEnabled(wantAntiDpi)
        }
        if (current.enabled == wantTor) {
            if (vpnState.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)) {
                dispatchVpnReload()
            }
            return@withLock Result.success(Unit)
        }
        persistTorConnectionSettings(current.copy(enabled = wantTor))
    }

    suspend fun selectTorBridge(bridge: String, transport: String): Result<Unit> = torSelectionMutex.withLock {
        val current = torRepository.load()
        persistTorConnectionSettings(current.copy(useBridges = true, directOnly = false, selectedBridge = bridge, bridgeTransport = transport))
    }

    /** Select the VPN node before restarting out of Tor, without an intermediate Tor reload. */
    suspend fun selectVpnServer(id: String): Result<Unit> = torSelectionMutex.withLock {
        try {
            val caller = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            quickPreferenceSelectionJob?.takeIf { it !== caller }?.cancel()
            manualSelectionJob?.takeIf { it !== caller }?.let { it.cancel(); it.join() }
            settingsManager.invalidateServerSelection()
            selectServerJob?.takeIf { it !== caller }?.cancel()
            val candidate = serverRepository.allServers.first().firstOrNull { it.id == id }
            require(candidate != null && settingsManager.isServerEnabled(candidate)) { "Server is no longer available" }
            require(com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(candidate) ||
                serverRepository.allSubscriptions.first().any { it.id == candidate.subId && it.enabled }) { "Subscription is disabled" }
            settingsManager.setAutoSelectServer(false)
            com.danieldk.splatevpn.vpn.SplateVpnService.unmarkDeadServer(id)
            serverRepository.setActiveServer(id)
            check(serverRepository.getActiveServerSync()?.id == id) { "Server selection changed" }
            val current = torRepository.load()
            requestedServerBrowserMode.value = ServerConnectionMode.VPN
            if (settingsManager.isStandaloneAntiDpiEnabled()) settingsManager.setStandaloneAntiDpiEnabled(false)
            if (current.enabled) persistTorConnectionSettings(current.copy(enabled = false))
            else {
                if (vpnState.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)) {
                    context.startService(Intent(context, SplateVpnService::class.java).setAction("RELOAD"))
                }
                Result.success(Unit)
            }
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    suspend fun applyTorConnectionSettings(settings: com.danieldk.splatevpn.data.TorSettings): Result<Unit> =
        torSelectionMutex.withLock { persistTorConnectionSettings(settings) }

    val notificationPreferences = settingsManager.notificationPreferences
    fun setNotificationPreferences(value: com.danieldk.splatevpn.data.NotificationPreferences) {
        settingsManager.setNotificationPreferences(value)
        com.danieldk.splatevpn.data.AppDisguiseManager.syncStealthSurfaces(context, value.stealthNotification)
    }

    fun applyAppDisguise(option: com.danieldk.splatevpn.data.AppDisguise): Boolean = runCatching {
        com.danieldk.splatevpn.data.AppDisguiseManager.apply(context, option)
        com.danieldk.splatevpn.data.AppDisguiseManager.syncStealthSurfaces(
            context = context,
            stealthNotification = notificationPreferences.value.stealthNotification
        )
    }.isSuccess
    val multiEgressConfig = settingsManager.multiEgressConfig
    fun setMultiEgressConfig(value: com.danieldk.splatevpn.data.MultiEgressConfig) {
        if (value == multiEgressConfig.value) return
        settingsManager.setMultiEgressConfig(value)
        if (isConnected.value && !torSettings.value.enabled) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }
    val warpOutServerId = settingsManager.warpOutServerId
    fun setWarpOutServerId(serverId: String) {
        settingsManager.setWarpOutServerId(serverId)
        emitReconnectIfVpnActive()
    }
    val adTrackerCategories = settingsManager.adTrackerCategories
    fun setAdTrackerCategories(value: com.danieldk.splatevpn.data.AdTrackerCategories) {
        settingsManager.setAdTrackerCategories(value)
        emitReconnectIfVpnActive()
    }
    val uiCustomization = settingsManager.uiCustomization
    fun setUiCustomization(value: com.danieldk.splatevpn.data.UiCustomizationPreferences) {
        settingsManager.setUiCustomization(value)
        com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(context)
        com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(context)
    }
    val securityPreferences = settingsManager.securityPreferences
    fun setSecurityPreferences(value: com.danieldk.splatevpn.data.SecurityPreferences) =
        settingsManager.setSecurityPreferences(value)

    private val _appLockSession = MutableStateFlow(AppLockSession.initial(securityPreferences.value))
    internal val appLockSession: StateFlow<AppLockSession> = _appLockSession.asStateFlow()

    internal fun isAppLocked(): Boolean = _appLockSession.value.isLocked(securityPreferences.value)
    internal fun onCalculatorUnlocked() { _appLockSession.value = _appLockSession.value.onCalculatorUnlocked() }
    internal fun onBiometricUnlocked() { _appLockSession.value = _appLockSession.value.onBiometricUnlocked() }
    internal fun onDuressActivated() { _appLockSession.value = _appLockSession.value.onDuressActivated() }
    internal fun syncLockSessionWithPreferences(prefs: com.danieldk.splatevpn.data.SecurityPreferences) {
        _appLockSession.value = _appLockSession.value.syncWithPreferences(prefs)
    }
    internal fun onAppStopped(isChangingConfigurations: Boolean, nowMs: Long = System.currentTimeMillis()) {
        _appLockSession.value = _appLockSession.value.onAppStopped(securityPreferences.value, isChangingConfigurations, nowMs)
    }
    internal fun onAppStarted(nowMs: Long = System.currentTimeMillis()) {
        _appLockSession.value = _appLockSession.value.onAppStarted(securityPreferences.value, nowMs)
        if (com.danieldk.splatevpn.data.UpdateFilePolicy.shouldRecheckOnForeground(
                lastCheckedAtMs = lastUpdateCheckAtMs,
                lastResult = _updateCheckResult.value,
                hasAvailableUpdate = _updateInfo.value != null,
                nowMs = nowMs
            )
        ) {
            checkForUpdates()
        }
    }
    val tgWsState = tgWsProxyEngine.state
    fun startTgWs(
        port: Int = com.danieldk.splatevpn.vpn.TgWsProxyEngine.DEFAULT_PORT,
        mode: com.danieldk.splatevpn.vpn.TgWsTransportMode = com.danieldk.splatevpn.vpn.TgWsTransportMode.DIRECT,
        customWsUrl: String = ""
    ) {
        com.danieldk.splatevpn.vpn.TgWsProxyService.start(
            context = context,
            port = port,
            mode = mode,
            customWsUrl = customWsUrl
        )
    }
    fun stopTgWs() {
        com.danieldk.splatevpn.vpn.TgWsProxyService.stop(context)
        tgWsProxyEngine.stop()
    }
    fun exportTgWsLogs(): String = tgWsProxyEngine.exportLogs()
    fun clearTgWsLogs() { tgWsProxyEngine.clearLogs() }

    val mtProtoState = mtProtoProxyEngine.state
    fun startMtProtoProxy(allowLan: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) { mtProtoProxyEngine.start(allowLan = allowLan) }
    }
    fun stopMtProtoProxy() {
        viewModelScope.launch(Dispatchers.IO) { mtProtoProxyEngine.stop() }
    }
    fun regenerateMtProtoSecret(): String = mtProtoProxyEngine.regenerateSecret()
    val lanRemoteHostState = lanRemoteControlServer.state
    fun startLanRemoteHost() {
        viewModelScope.launch(Dispatchers.IO) { lanRemoteControlServer.start() }
    }
    fun stopLanRemoteHost() {
        viewModelScope.launch(Dispatchers.IO) { lanRemoteControlServer.stop() }
    }

    fun triggerPanicAction() {
        runCatching {
            val stopIntent = Intent(context, com.danieldk.splatevpn.vpn.SplateVpnService::class.java).apply {
                action = "STOP"
            }
            context.startService(stopIntent)
        }
        runCatching { com.danieldk.splatevpn.vpn.TgWsProxyService.stop(context) }
        runCatching { mtProtoProxyEngine.stop() }
        runCatching { lanRemoteControlServer.stop() }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.danieldk.splatevpn.data.IgareckRuntime.stop(context) }
            runCatching {
                val tor = torRepository.load()
                if (tor.enabled) torRepository.save(tor.copy(enabled = false))
            }
            runCatching {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.WebStorage.getInstance().deleteAllData()
            }
        }
        appLogManager.clear()
        liveConnectionTracker.clear()
    }

    fun generateFreeWarpNode(
        autoEnableWarpOut: Boolean = true,
        onResult: (Result<com.danieldk.splatevpn.data.ServerNode>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = com.danieldk.splatevpn.data.WarpAccountGenerator.generateAndScan()
            result.onSuccess { node ->
                serverRepository.restoreServer(node, select = false)
                if (autoEnableWarpOut) {
                    settingsManager.setWarpOutServerId(node.id)
                }
            }
            withContext(Dispatchers.Main) {
                onResult(result)
            }
        }
    }

    val regionalAppBypassPromptDismissed: StateFlow<Boolean> = settingsManager.regionalAppBypassPromptDismissed
    fun setRegionalAppBypassPromptEnabled(enabled: Boolean) {
        settingsManager.setRegionalAppBypassPromptDismissed(!enabled)
        if (!enabled) {
            com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.resetSessionThrottle()
            com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.cancel(context)
        } else {
            com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.resetSessionThrottle()
            viewModelScope.launch(Dispatchers.IO) {
                com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.notifyIfNeeded(context, settingsManager, force = true)
            }
        }
    }

    fun toggleConnectionFromServers() {
        if (vpnState.value in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)) {
            context.startActivity(com.danieldk.splatevpn.InternalActivityEntry.intent(context)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("OPEN_TAB", "servers").putExtra("AUTO_CONNECT", true))
        } else context.startService(Intent(context, SplateVpnService::class.java).setAction("STOP"))
    }

    private suspend fun persistTorConnectionSettings(settings: com.danieldk.splatevpn.data.TorSettings): Result<Unit> {
        return try {
            val safe = com.danieldk.splatevpn.data.TorConfigParser.validate(settings)
            if (safe.enabled && safe.useBridges) safe.forConnection()
            val before = torRepository.load()
            torRepository.save(safe)
            if (safe.enabled) cancelAiDnsSelection()
            val active = vpnState.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)
            if (active && (before.enabled || safe.enabled)) {
                context.startService(Intent(context, SplateVpnService::class.java).setAction("RESTART_MODE"))
            }
            Result.success(Unit)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    private fun canEditTor(requested: com.danieldk.splatevpn.data.TorSettings): Boolean =
        com.danieldk.splatevpn.data.canEditTorSettings(
            vpnState.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED),
            torSettings.value.enabled, requested.enabled)

    suspend fun saveTorSettings(settings: com.danieldk.splatevpn.data.TorSettings): Result<Unit> {
        if (!canEditTor(settings)) return Result.failure(IllegalStateException("Disconnect Tor before changing its active settings"))
        return try {
            torRepository.save(settings)
            if (settings.enabled) cancelAiDnsSelection()
            Result.success(Unit)
        }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) { Result.failure(error) }
    }

    suspend fun updateTorSubscription(url: String, settings: com.danieldk.splatevpn.data.TorSettings? = null): Result<Int> {
        if (settings != null && !canEditTor(settings)) return Result.failure(IllegalStateException("Disconnect Tor before updating its active settings"))
        return torRepository.updateSubscription(url, settings)
    }

    suspend fun removeTorSubscription(url: String): Result<Unit> {
        val current = torRepository.load()
        val remainingBridges = current.withBridgeSources(current.bridgeSubscriptions.filterNot { it.url == url }).bridges
        if (!canEditTor(current) && current.useBridges && remainingBridges.isEmpty()) {
            return Result.failure(IllegalStateException("Disconnect Tor before removing the last bridge source"))
        }
        return try {
            torRepository.removeSubscription(url)
            Result.success(Unit)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    suspend fun removeManualTorBridge(bridge: String): Result<Unit> = torSelectionMutex.withLock {
        val current = torRepository.load()
        val remainingManual = current.manualBridges().filterNot { it == bridge }
        val remainingBridges = current.withBridgeSources(manual = remainingManual).bridges
        if (!canEditTor(current) && current.useBridges && remainingBridges.isEmpty()) {
            return@withLock Result.failure(IllegalStateException("Disconnect Tor before removing the last bridge"))
        }
        try {
            torRepository.removeManualBridge(bridge)
            Result.success(Unit)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    suspend fun clearManualTorBridges(): Result<Unit> = torSelectionMutex.withLock {
        val current = torRepository.load()
        val remainingBridges = current.withBridgeSources(manual = emptyList()).bridges
        if (!canEditTor(current) && current.useBridges && remainingBridges.isEmpty()) {
            return@withLock Result.failure(IllegalStateException("Disconnect Tor before removing the last bridge source"))
        }
        try {
            torRepository.clearManualBridges()
            Result.success(Unit)
        } catch (error: CancellationException) { throw error
        } catch (error: Exception) { Result.failure(error) }
    }

    suspend fun addTorTop100Subscription(): Result<Unit> = try {
        torRepository.addTop100Subscription()
        Result.success(Unit)
    } catch (error: CancellationException) { throw error
    } catch (error: Exception) { Result.failure(error) }

    val tunnelHealthIssue: StateFlow<com.danieldk.splatevpn.data.TunnelHealthIssue?> = tunnelHealthAdvisor.issue
    val dnsHealthIssue: StateFlow<com.danieldk.splatevpn.data.DnsHealthIssue?> = tunnelHealthAdvisor.dnsIssue

    fun applyRecommendedDns() {
        if (tunnelHealthAdvisor.applyCandidate() && isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun applyFakeDnsRecommendation() {
        if (tunnelHealthAdvisor.applyFakeDns() && isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun dismissDnsHealthIssue() {
        tunnelHealthAdvisor.dismiss()
    }

    fun handleHealthIssuePrimaryAction(issue: com.danieldk.splatevpn.data.TunnelHealthIssue) {
        when (issue.kind) {
            com.danieldk.splatevpn.data.HealthIssueKind.NETWORK_UNAVAILABLE,
            com.danieldk.splatevpn.data.HealthIssueKind.CONNECTIVITY_UNVERIFIED -> tunnelHealthAdvisor.dismiss()
            com.danieldk.splatevpn.data.HealthIssueKind.TLS_FRAGMENTATION -> {
                if (tunnelHealthAdvisor.applyStandardFragmentation() &&
                    vpnStatusManager.state.value in setOf(com.danieldk.splatevpn.vpn.VpnState.CONNECTED, com.danieldk.splatevpn.vpn.VpnState.RECONNECTING)) {
                    viewModelScope.launch { _reconnectEvent.emit(Unit) }
                }
            }
            com.danieldk.splatevpn.data.HealthIssueKind.DNS_BLOCKED -> {
                if (issue.primaryActionId == "ENABLE_FAKEDNS") applyFakeDnsRecommendation()
                else if (issue.primaryActionId == "APPLY_DNS") applyRecommendedDns()
            }
            com.danieldk.splatevpn.data.HealthIssueKind.SILENT_BLACKHOLE,
            com.danieldk.splatevpn.data.HealthIssueKind.REALITY_TLS_FAILURE -> {
                tunnelHealthAdvisor.dismiss()
                viewModelScope.launch {
                    val currentId = vpnStatusManager.connectedServerId
                    val revision = settingsManager.selectionRevision()
                    val nextServer = serverRepository.autoSelectFastestServer(
                        excludeIds = com.danieldk.splatevpn.vpn.SplateVpnService.deadServerIds + setOfNotNull(currentId),
                        urgent = true,
                        commitSelection = false,
                        allowSpeedProbe = false
                    )
                    if (nextServer != null && revision == settingsManager.selectionRevision() && currentId == vpnStatusManager.connectedServerId) {
                        serverRepository.setActiveServer(nextServer.id)
                        _reconnectEvent.emit(Unit)
                    }
                }
            }
            com.danieldk.splatevpn.data.HealthIssueKind.MTU_FRAGMENTATION -> {
                settingsManager.setAutoMtu(false)
                settingsManager.setMtu(1280)
                tunnelHealthAdvisor.dismiss()
                if (isConnected.value) {
                    viewModelScope.launch { _reconnectEvent.emit(Unit) }
                }
            }
            com.danieldk.splatevpn.data.HealthIssueKind.GEO_BLOCKED_DOMAIN -> {
                val domain = issue.primaryActionExtra
                if (!domain.isNullOrBlank()) {
                    temporaryRouting.add(domain, app = false, outbound = "direct", durationMinutes = 1440)
                    tunnelHealthAdvisor.dismiss()
                    if (isConnected.value) {
                        viewModelScope.launch { _reconnectEvent.emit(Unit) }
                    }
                }
            }
            com.danieldk.splatevpn.data.HealthIssueKind.CAPTIVE_PORTAL -> {
                val intent = Intent(context, SplateVpnService::class.java).apply {
                    action = "PAUSE_VPN_120S"
                }
                context.startService(intent)
            }
            com.danieldk.splatevpn.data.HealthIssueKind.TIME_DESYNC -> {
                tunnelHealthAdvisor.dismiss()
                try {
                    val intent = Intent(android.provider.Settings.ACTION_DATE_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {}
            }
            com.danieldk.splatevpn.data.HealthIssueKind.ROUTING_LOOP -> {
                tunnelHealthAdvisor.dismiss()
            }
        }
    }

    fun handleHealthIssueSecondaryAction(issue: com.danieldk.splatevpn.data.TunnelHealthIssue) {
        when (issue.kind) {
            com.danieldk.splatevpn.data.HealthIssueKind.DNS_BLOCKED -> {
                applyFakeDnsRecommendation()
            }
            com.danieldk.splatevpn.data.HealthIssueKind.CAPTIVE_PORTAL -> {
                val portalUrl = issue.secondaryActionExtra ?: "http://connectivitycheck.gstatic.com/generate_204"
                try {
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(portalUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(browserIntent)
                } catch (_: Exception) {}
            }
            else -> {
                tunnelHealthAdvisor.dismiss()
            }
        }
    }

    private val _dnsProviderChecks = MutableStateFlow(com.danieldk.splatevpn.data.DnsProviderCheckState())
    val dnsProviderChecks = _dnsProviderChecks.asStateFlow()
    private var dnsProviderCheckJob: Job? = null
    private var dnsProviderCheckRevision = 0L
    init {
        viewModelScope.launch {
            vpnStatusManager.state.collect { clearDnsProviderChecks() }
        }
    }
    fun clearDnsProviderChecks() {
        dnsProviderCheckRevision++
        dnsProviderCheckJob?.cancel()
        _dnsProviderChecks.value = com.danieldk.splatevpn.data.DnsProviderCheckState()
    }
    fun cancelDnsProviderChecks() {
        dnsProviderCheckRevision++
        dnsProviderCheckJob?.cancel()
        _dnsProviderChecks.value = _dnsProviderChecks.value.copy(running = false,
            results = _dnsProviderChecks.value.results.filterValues {
                it.status !in setOf(com.danieldk.splatevpn.data.DnsProviderCheckStatus.WAITING, com.danieldk.splatevpn.data.DnsProviderCheckStatus.CHECKING)
            })
    }
    fun checkDnsProviders() {
        if (dnsProviderCheckJob?.isActive == true) return
        val vpnState = vpnStatusManager.state.value
        if (vpnState !in setOf(com.danieldk.splatevpn.vpn.VpnState.CONNECTED, com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED,
                com.danieldk.splatevpn.vpn.VpnState.FAILED)) return
        val session = vpnStatusManager.sessionToken
        val revision = ++dnsProviderCheckRevision
        val endpoints = com.danieldk.splatevpn.data.DnsProviderCatalog.endpoints(settingsManager.getCustomDohUrl())
            .filter { it.key != "custom" || it.address.isNotBlank() }
        val viaVpn = vpnState == com.danieldk.splatevpn.vpn.VpnState.CONNECTED
        _dnsProviderChecks.value = com.danieldk.splatevpn.data.DnsProviderCheckState(running = true, viaVpn = viaVpn,
            results = endpoints.associate { it.key to com.danieldk.splatevpn.data.DnsProviderCheckResult(com.danieldk.splatevpn.data.DnsProviderCheckStatus.WAITING) })
        dnsProviderCheckJob = viewModelScope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(3)
            try {
                coroutineScope {
                    endpoints.map { endpoint -> async {
                        gate.acquire()
                        try {
                            ensureActive()
                            if (revision != dnsProviderCheckRevision) return@async
                            _dnsProviderChecks.value = _dnsProviderChecks.value.copy(results = _dnsProviderChecks.value.results +
                                (endpoint.key to com.danieldk.splatevpn.data.DnsProviderCheckResult(com.danieldk.splatevpn.data.DnsProviderCheckStatus.CHECKING)))
                            val result = com.danieldk.splatevpn.data.NetworkAccessPolicy.withChecks(context) {
                                val rtt = if (viaVpn) vpnStatusManager.tunnelRttMsValue else 0L
                                val primary = dnsProviderChecker.check(endpoint, viaVpn, rtt)
                                if (settingsManager.isBlockIpv6() || primary.status != com.danieldk.splatevpn.data.DnsProviderCheckStatus.AVAILABLE)
                                    primary
                                else primary.copy(aaaa = dnsProviderChecker.check(endpoint, viaVpn, rtt, ipv6 = true).status ==
                                    com.danieldk.splatevpn.data.DnsProviderCheckStatus.AVAILABLE)
                            }
                            if (viaVpn && session != vpnStatusManager.sessionToken) return@async
                            if (revision == dnsProviderCheckRevision && viaVpn) insights.resolverSample(endpoint.key, result.latencyMs)
                            if (revision == dnsProviderCheckRevision) _dnsProviderChecks.value = _dnsProviderChecks.value.copy(
                                results = _dnsProviderChecks.value.results + (endpoint.key to result))
                        } finally { gate.release() }
                    } }.awaitAll()
                }
            } catch (error: com.danieldk.splatevpn.data.WifiRequiredException) { showWifiRequired()
            } finally {
                if (revision == dnsProviderCheckRevision) _dnsProviderChecks.value = _dnsProviderChecks.value.copy(running = false, completedAt = System.currentTimeMillis())
            }
        }
    }
    internal val settingsRecovery = settingsManager.recoveryNotice
    fun acceptRecoveredSettingsDefaults() = settingsManager.acceptRecoveredDefaults()
    fun dismissSettingsRecoveryNotice() = settingsManager.dismissRecoveryNotice()
    internal val networkPreferences = settingsManager.networkPreferences
    internal val activeRouting = vpnStatusManager.activeRouting
    suspend fun inspectDomain(host: String): Result<com.danieldk.splatevpn.data.DomainRouteMatch?> = withContext(Dispatchers.IO) {
        runCatching {
            val active = requireNotNull(vpnStatusManager.activeRouting.value) { "Connect VPN first" }
            val directory = requireNotNull(active.assetDirectory)
            com.danieldk.splatevpn.data.DomainRouteInspector.inspect(host, active.domainRules, java.io.File(directory))
        }
    }
    val temporaryExceptions = temporaryRouting.entries
    val networkProfileBindings = networkBindings.bindings
    suspend fun bindNetworkProfile(network: String, profile: String?, label: String) = withContext(Dispatchers.IO) { networkBindings.bind(network, profile, label) }
    suspend fun addTemporaryException(target: String, app: Boolean, outbound: String, minutes: Int): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            if (app && !settingsManager.isGlobalAppProxy() && settingsManager.getPerAppMode() == "include") {
                require((settingsManager.getPerAppPackages() - target).isNotEmpty()) { "Keep at least one VPN application" }
            }
            temporaryRouting.add(target, app, outbound, minutes)
            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    suspend fun removeTemporaryException(id: String) = withContext(Dispatchers.IO) { temporaryRouting.remove(id) }
    val connectionProfiles = profileStore.profiles
    val canUndoConnectionProfile = profileStore.canUndo
    suspend fun saveConnectionProfile(name: String): Result<Unit> = withContext(Dispatchers.IO) { runCatching { profileStore.save(name) } }
    suspend fun deleteConnectionProfile(id: String): Result<Unit> = withContext(Dispatchers.IO) { runCatching { profileStore.delete(id) } }
    fun connectionProfileTarget(id: String): Map<String, *> = profileStore.target(id)
    suspend fun applyConnectionProfile(id: String?, reviewed: Map<String, *>? = null): Result<Unit> {
        onManualAiSettingsChange()
        return runCatching {
            val changed = withContext(Dispatchers.IO) { if (id == null) profileStore.undo() else profileStore.apply(id, reviewed) }
            _perAppPackages.value = settingsManager.getPerAppPackages()
            _dnsProvider.value = settingsManager.getDnsProvider()
            _xhttpMode.value = settingsManager.getXhttpMode()
            _isBlockIpv6.value = settingsManager.isBlockIpv6()
            _isRouteOnlySniffing.value = settingsManager.isRouteOnlySniffing()
            if (changed && vpnStatusManager.state.value == com.danieldk.splatevpn.vpn.VpnState.CONNECTED) _reconnectEvent.emit(Unit)
        }.onFailure { if (it is CancellationException) throw it }
    }
    val trafficDays = trafficHistory.days
    val serviceChecks = connectionChecks.services
    val diagnostics = connectionChecks.diagnostics
    private var serviceCheckJob: Job? = null
    private var diagnosticsJob: Job? = null
    fun clearTrafficHistory() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            trafficDetails.clear()
            trafficHistory.clear()
        }
    }

    fun setTrafficDetails(value: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { trafficDetails.setEnabled(value) }
    }
    fun checkServices() {
        if (serviceCheckJob?.isActive == true) return
        serviceCheckJob = viewModelScope.launch { connectionChecks.checkServices() }
    }
    internal fun logNetworkInspection(report: com.danieldk.splatevpn.data.DpiInspectionReport) {
        report.items.forEach { appLogManager.i("Diagnostics", "${it.id}: ${it.status} · ${it.detail}") }
    }

    internal fun logServiceMeasurements(results: List<com.danieldk.splatevpn.data.ServiceSpeedResult>) {
        val via = results.firstOrNull()?.viaVpn?.let { if (it) "VPN" else "direct" } ?: "?"
        results.forEach { appLogManager.i("Diagnostics", "[$via] ${it.title}: ${it.detail}" + (it.ttfbMs?.let { ms -> " · $ms ms" } ?: "")) }
    }

    internal fun logExitAudit(viaVpn: Boolean, ip: String?, country: String?, ipv6: String?, latencyMs: Long?) {
        val route = if (viaVpn) "VPN" else "direct"
        val ipSummary = ip ?: "unavailable"
        val countrySummary = country ?: "-"
        val v6Summary = ipv6 ?: "none"
        val rttSummary = latencyMs?.let { " · ${it} ms" }.orEmpty()
        appLogManager.i("Diagnostics", "Exit check [$route]: ipv4=$ipSummary ($countrySummary), ipv6=$v6Summary$rttSummary")
    }

    fun diagnoseConnection() {
        if (diagnosticsJob?.isActive == true) return
        val node = selectedServer.value
        val tor = if (isConnected.value) vpnStatusManager.connectedServerId == "splate-tor" else torSettings.value.enabled
        diagnosticsJob = viewModelScope.launch { connectionChecks.diagnose(node, tor) }
    }
    fun cancelServiceChecks() { serviceCheckJob?.cancel() }
    fun cancelDiagnostics() { diagnosticsJob?.cancel() }

    val isShareLan: StateFlow<Boolean> = settingsManager.isShareLanFlow
    fun subscriptionUpdateHistory(id: String) = serverRepository.subscriptionUpdateHistory(id)
    val lanInterface: StateFlow<String> = settingsManager.lanInterfaceFlow
    fun getLanInterface() = settingsManager.getLanInterface()
    val lanAuthentication = settingsManager.lanAuthentication
    private fun emitReconnectIfVpnActive() {
        val activeState = vpnStatusManager.state.value in setOf(
            com.danieldk.splatevpn.vpn.VpnState.CONNECTED,
            com.danieldk.splatevpn.vpn.VpnState.RECONNECTING,
            com.danieldk.splatevpn.vpn.VpnState.STARTING_CORE
        )
        if (activeState) dispatchVpnReload()
    }
    fun setLanAuthenticationEnabled(enabled: Boolean) {
        settingsManager.setLanAuthenticationEnabled(enabled)
        emitReconnectIfVpnActive()
    }
    fun getLanPassword() = settingsManager.getLanPassword()
    fun setLanInterface(name: String) {
        settingsManager.setLanInterface(name)
        emitReconnectIfVpnActive()
    }
    fun rotateLanPassword(): String {
        val password = settingsManager.rotateLanPassword()
        emitReconnectIfVpnActive()
        return password
    }

    fun setShareLan(enabled: Boolean) {
        settingsManager.setShareLanEnabled(enabled)
        emitReconnectIfVpnActive()
    }

    fun reloadLanSharing() {
        emitReconnectIfVpnActive()
    }

    fun getActiveLanEndpoints(): List<com.danieldk.splatevpn.vpn.LanEndpoint> {
        return lanShareManager.getActiveLanEndpoints()
    }

    val liveConnections: StateFlow<List<com.danieldk.splatevpn.vpn.LiveConnection>> = liveConnectionTracker.connections
    val liveConnectionsTotalCount: StateFlow<Int> = liveConnectionTracker.totalCount
    val liveConnectionsActiveCount: StateFlow<Int> = liveConnectionTracker.activeCount
    val liveConnectionsHistoryCount: StateFlow<Int> = liveConnectionTracker.historyCount
    val liveConnectionsTotalHits: StateFlow<Int> = liveConnectionTracker.totalHits
    val liveConnectionsProxyCount: StateFlow<Int> = liveConnectionTracker.proxyCount
    val liveConnectionsDirectCount: StateFlow<Int> = liveConnectionTracker.directCount
    val liveConnectionsBlockCount: StateFlow<Int> = liveConnectionTracker.blockCount
    val liveConnectionsDnsCount: StateFlow<Int> = liveConnectionTracker.dnsCount
    val isLiveConnectionsPaused: StateFlow<Boolean> = liveConnectionTracker.isPaused

    fun clearLiveConnections() {
        liveConnectionTracker.clear()
    }

    fun togglePauseLiveConnections() {
        liveConnectionTracker.togglePause()
    }

    private val _selectedTab = MutableStateFlow(com.danieldk.splatevpn.ui.screens.AppTab.HOME)
    val selectedTab: StateFlow<com.danieldk.splatevpn.ui.screens.AppTab> = _selectedTab.asStateFlow()

    val uiMode: StateFlow<com.danieldk.splatevpn.data.AppUiMode> = settingsManager.uiModeFlow

    fun setUiMode(mode: com.danieldk.splatevpn.data.AppUiMode) {
        settingsManager.setUiMode(mode)
        if (mode.isSimple && _selectedTab.value !in com.danieldk.splatevpn.ui.screens.visibleAppTabs(mode)) {
            _selectedTab.value = com.danieldk.splatevpn.ui.screens.AppTab.HOME
        }
    }

    fun openAllServersInPro() {
        if (uiMode.value.isSimple) settingsManager.setUiMode(com.danieldk.splatevpn.data.AppUiMode.PRO)
        _selectedTab.value = com.danieldk.splatevpn.ui.screens.AppTab.SERVERS
    }

    fun openAppsInPro() {
        if (uiMode.value.isSimple) settingsManager.setUiMode(com.danieldk.splatevpn.data.AppUiMode.PRO)
        _selectedTab.value = com.danieldk.splatevpn.ui.screens.AppTab.APPS
    }

    // Полноэкранная заставка инициализации требуется исключительно при первом холодном запуске после установки,
    // пока предустановленные узлы распаковываются в базу данных Room.
    // Если база данных уже заполнена или туннель активен, экран загрузки не показывается, и главный экран открывается мгновенно.
    private val isInitialSetupNeeded: Boolean =
        !settingsManager.hasInitializedPresetSubscriptions() ||
        !settingsManager.hasInitializedUniversalWhitelist()

    private val _isStartupLoading = MutableStateFlow(isInitialSetupNeeded)
    val isStartupLoading: StateFlow<Boolean> = _isStartupLoading.asStateFlow()

    fun selectTab(tab: com.danieldk.splatevpn.ui.screens.AppTab) {
        val visible = com.danieldk.splatevpn.ui.screens.visibleAppTabs(uiMode.value)
        _selectedTab.value = if (tab in visible) tab else com.danieldk.splatevpn.ui.screens.AppTab.HOME
    }

    fun restoreFromAutoVault(onComplete: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val res = autoBackupManager.restoreFromVault()
            onComplete(res)
        }
    }

    private val backupUseCase by lazy {
        BackupUseCase(
            backupManager = backupManager,
            autoBackupManager = autoBackupManager,
            scope = viewModelScope,
            onBeforeImport = ::onManualAiSettingsChange,
            onImportSucceeded = {
                profileStore.reload()
                _perAppPackages.value = settingsManager.getPerAppPackages()
                _dnsProvider.value = settingsManager.getDnsProvider()
                _xhttpMode.value = settingsManager.getXhttpMode()
                _isBlockIpv6.value = settingsManager.isBlockIpv6()
                _isRouteOnlySniffing.value = settingsManager.isRouteOnlySniffing()
                if (isConnected.value) _reconnectEvent.emit(Unit)
            }
        )
    }

    private val subscriptionController by lazy {
        SubscriptionController(
            context = context,
            scope = viewModelScope,
            serverRepository = serverRepository,
            settingsManager = settingsManager,
            vpnStatusManager = vpnStatusManager,
            selectedServer = { selectedServer.value },
            isAutoSelect = { isAutoSelect.value },
            isConnected = { isConnected.value },
            stopVpnIfServerAffected = ::stopVpnIfServerAffected,
            emitReconnect = { _reconnectEvent.emit(Unit) },
            autoSelectFastestServer = { enableAutoBalancer -> autoSelectFastestServer(enableAutoBalancer = enableAutoBalancer) }
        )
    }

    suspend fun listDailyBackups(): List<com.danieldk.splatevpn.data.AutoBackupManager.DailyBackupEntry> =
        backupUseCase.listDailyBackups()

    fun restoreFromDailyBackup(dateKey: String, onComplete: (Result<Int>) -> Unit) =
        backupUseCase.restoreFromDailyBackup(dateKey, onComplete)

    fun hasAutoVaultBackup(): Boolean = backupUseCase.hasAutoVaultBackup()

    val logsFlow: StateFlow<List<LogEntry>> = appLogManager.logsFlow
    val errorsFlow: StateFlow<List<LogEntry>> = appLogManager.errorsFlow
    val persistedErrorsFlow: StateFlow<List<LogEntry>> = appLogManager.persistedErrorsFlow

    fun clearPersistedErrorHistory() = appLogManager.clearPersistedErrors()

    val vpnState: StateFlow<com.danieldk.splatevpn.vpn.VpnState> = vpnStatusManager.state
    private val releaseNotesTranslator by lazy { com.danieldk.splatevpn.data.ReleaseNotesTranslator(context) }
    internal suspend fun translateReleaseNotes(markdown: String, language: String): String =
        releaseNotesTranslator.translate(markdown, language)
    val vpnStatusMessage: StateFlow<String?> = combine(vpnStatusManager.statusMessage, settingsManager.appLanguageFlow) { message, language ->
        val resources = com.danieldk.splatevpn.ui.theme.localizedResources(context,
            com.danieldk.splatevpn.ui.theme.appLocale(language, java.util.Locale.getDefault()))
        com.danieldk.splatevpn.data.ConnectionStatusText.localize(message, resources)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val isConnected: StateFlow<Boolean> = vpnStatusManager.state
        .map { it == com.danieldk.splatevpn.vpn.VpnState.CONNECTED }
        .stateIn(viewModelScope, SharingStarted.Eagerly, vpnStatusManager.state.value == com.danieldk.splatevpn.vpn.VpnState.CONNECTED)
    val uploadSpeed: StateFlow<String> = vpnStatusManager.uploadSpeed
    val downloadSpeed: StateFlow<String> = vpnStatusManager.downloadSpeed
    val speedHistory: StateFlow<List<Float>> = vpnStatusManager.speedHistory
    val speedtestState: StateFlow<SpeedtestState> = speedtestManager.testState
    val countryFlag: StateFlow<String> = vpnStatusManager.countryFlag
    val countryName: StateFlow<String> = vpnStatusManager.countryName
    val activeExitCountry: StateFlow<String?> = vpnStatusManager.exitCountryCode
    val currentIp: StateFlow<String> = vpnStatusManager.currentIp
    val isDetectingIp: StateFlow<Boolean> = vpnStatusManager.isDetectingIp
    val activePingIds = serverRepository.activePingIds
    val rttMs: StateFlow<Long> = vpnStatusManager.rttMs
    internal val torRttMs: StateFlow<Long> = vpnStatusManager.torRttMs

    val isTlsFragment: StateFlow<Boolean> = settingsManager.isTlsFragmentFlow
    val tlsFragmentPreset: StateFlow<String> = settingsManager.tlsFragmentPresetFlow
    val tlsFragmentLength: StateFlow<String> = settingsManager.tlsFragmentLengthFlow
    val tlsFragmentInterval: StateFlow<String> = settingsManager.tlsFragmentIntervalFlow
    val tlsFragmentPackets: StateFlow<String> = settingsManager.tlsFragmentPacketsFlow

    val customDohUrl: StateFlow<String> = settingsManager.customDohUrlFlow
    val isMux: StateFlow<Boolean> = settingsManager.isMuxFlow
    val muxConcurrency: StateFlow<Int> = settingsManager.muxConcurrencyFlow

    internal val insights = vpnStatusManager.insights
    internal suspend fun standbyCount() = withContext(Dispatchers.IO) { serverRepository.standbyCount() }
    internal val connectedLabel get() = vpnStatusManager.connectedServerProfile?.name
    internal val tunnelLatency get() = vpnStatusManager.tunnelRttMsValue
    val autoMtu = settingsManager.autoMtu
    fun setAutoMtu(enabled: Boolean) {
        settingsManager.setAutoMtu(enabled)
        emitReconnectIfVpnActive()
    }
    val reserves = settingsManager.reserves
    fun setReserve(key: String, id: String?) {
        settingsManager.setReserves(if (id == null) reserves.value - key else reserves.value + (key to id))
        emitReconnectIfVpnActive()
    }
    val mtu = settingsManager.mtuFlow
    val tlsMixedSni = settingsManager.tlsMixedSni

    fun setMtu(value: Int) {
        if (value == settingsManager.getMtu()) return
        settingsManager.setMtu(value)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setTlsMixedSni(enabled: Boolean) {
        settingsManager.setTlsMixedSniEnabled(enabled)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setTlsFragment(enabled: Boolean) {
        settingsManager.setTlsFragmentEnabled(enabled)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setTlsFragmentPreset(preset: String) {
        settingsManager.setTlsFragmentPreset(preset)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setTlsFragmentCustomParams(length: String, interval: String, packets: String) {
        settingsManager.setTlsFragmentPreset("custom")
        settingsManager.setTlsFragmentLength(length)
        settingsManager.setTlsFragmentInterval(interval)
        settingsManager.setTlsFragmentPackets(packets)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setCustomDohUrl(url: String) {
        clearDnsProviderChecks()
        settingsManager.setCustomDohUrl(url)
        if (isConnected.value && _dnsProvider.value == "custom") {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setMux(enabled: Boolean) {
        settingsManager.setMuxEnabled(enabled)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun setMuxConcurrency(concurrency: Int) {
        settingsManager.setMuxConcurrency(concurrency)
        if (isConnected.value && isMux.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }


    fun startSpeedtest() {
        viewModelScope.launch {
            withChecksPolicy(Unit) { speedtestManager.startSpeedtest(); Unit }
        }
    }

    fun resetSpeedtest() {
        speedtestManager.reset()
    }

    suspend fun isBackupEncrypted(uri: android.net.Uri): Result<Boolean> = backupUseCase.isBackupEncrypted(uri)
    suspend fun exportBackup(uri: android.net.Uri, password: CharArray? = null): Result<Int> = backupUseCase.exportBackup(uri, password)
    suspend fun importBackup(uri: android.net.Uri, mode: BackupManager.ImportMode = BackupManager.ImportMode.MERGE, password: CharArray? = null): Result<Int> =
        backupUseCase.importBackup(uri, mode, password)

    // Session traffic and timing
    val sessionStartTime: StateFlow<Long> = vpnStatusManager.sessionStartTime
    val sessionStartElapsedMs: StateFlow<Long> = vpnStatusManager.sessionStartElapsedMs
    val sessionRxBytes: StateFlow<Long> = vpnStatusManager.sessionRxBytes
    val sessionTxBytes: StateFlow<Long> = vpnStatusManager.sessionTxBytes

    val allServers: StateFlow<List<ServerNode>> = com.danieldk.splatevpn.data.serverUiSnapshots(
        serverRepository.allServers, serverRepository.sessionPingResults)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allSubscriptions = serverRepository.allSubscriptions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val availableCountryCounts: StateFlow<Map<String, Int>> = combine(
        serverRepository.allServers,
        serverRepository.allSubscriptions,
        settingsManager.disabledServerIds,
        serverRepository.candidateMeasurements
    ) { nodes, subscriptions, disabledIds, measurements ->
        val enabledSubIds = subscriptions.filter { it.enabled }.mapTo(hashSetOf()) { it.id }
        val now = System.currentTimeMillis()
        val counts = HashMap<String, Int>()
        for (node in nodes) {
            if (!settingsManager.isServerEnabled(node, disabledIds, now)) continue
            if (!com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(node) && node.subId !in enabledSubIds) continue
            val code = com.danieldk.splatevpn.data.ExitCountry.normalize(measurements[node.id]?.country)
                ?: serverRepository.rememberedCountry(node, now)
                ?: continue
            counts[code] = (counts[code] ?: 0) + 1
        }
        counts
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val verifiedServerDelays = serverRepository.verifiedDelays
    internal val serviceProgress get() = serverRepository.serviceProgress
    val candidateMeasurements = serverRepository.candidateMeasurements
    internal fun speedBudgetResumesAt() = serverRepository.speedBudgetResumesAt()
    internal suspend fun quickCandidateMeasurements(nodes: List<ServerNode>) = withContext(Dispatchers.Default) {
        serverRepository.candidateMeasurementSnapshot(nodes)
    }
    val quickServerCatalog = combine(serverRepository.allServers, serverRepository.allSubscriptions) { nodes, subscriptions ->
        com.danieldk.splatevpn.data.QuickServerCatalog(nodes, subscriptions)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun quickServerSource(): com.danieldk.splatevpn.data.QuickServerSource = runCatching {
        com.danieldk.splatevpn.data.QuickServerSource.valueOf(context.getSharedPreferences("quick_server_picker", 0)
            .getString("source", "ALL") ?: "ALL")
    }.getOrDefault(com.danieldk.splatevpn.data.QuickServerSource.ALL)
    fun setQuickServerSource(source: com.danieldk.splatevpn.data.QuickServerSource) {
        context.getSharedPreferences("quick_server_picker", 0).edit().putString("source", source.name).apply()
    }
    internal suspend fun quickServerCandidates(nodes: List<ServerNode>, proofs: Map<String, com.danieldk.splatevpn.data.VerifiedServerDelay>,
        source: com.danieldk.splatevpn.data.QuickServerSource, now: Long,
        subscriptions: List<com.danieldk.splatevpn.data.SubscriptionEntity>): List<com.danieldk.splatevpn.data.QuickServerCandidate> = withContext(Dispatchers.Default) {
        val disabled = settingsManager.getDisabledServerIds()
        val dead = com.danieldk.splatevpn.vpn.SplateVpnService.deadServerIds
        val enabledSubscriptions = subscriptions.filter { it.enabled }.mapTo(hashSetOf()) { it.id }
        com.danieldk.splatevpn.data.QuickServerSelection.candidates(nodes, proofs, source, now,
            com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(context), settingsManager.probeConfiguration(), Int.MAX_VALUE) { node ->
            settingsManager.isServerEnabled(node, disabled, now) && node.id !in dead &&
                (com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(node) ||
                    node.subId in enabledSubscriptions) && serverRepository.qualifiesForGoal(node)
        }.let { candidates ->
            val prefs = settingsManager.getBalancerPreferences()
            val measured = serverRepository.candidateMeasurementSnapshot(candidates.map { it.server })
            val costs = if (prefs.metric.weighted || prefs.metric == com.danieldk.splatevpn.data.BalancerMetric.STABILITY) {
                candidates.associate { it.server.id to serverRepository.qualityTracker.metricCost(it.server.id, it.delayMs, prefs.metric) }
            } else emptyMap()
            com.danieldk.splatevpn.data.QuickServerSelection.rank(candidates, measured, prefs, now, costs)
        }
    }

    fun refreshQuickServers(source: com.danieldk.splatevpn.data.QuickServerSource = quickServerSource(), onFinished: () -> Unit = {}) {
        if (_isPinging.value) { onFinished(); return }
        pingChecksJob = viewModelScope.launch {
            _isPinging.value = true
            try {
                val nodes = quickServerCatalog.value?.nodes ?: serverRepository.allServers.first()
                val subscriptions = quickServerCatalog.value?.subscriptions ?: serverRepository.allSubscriptions.first()
                val orderedPool = withContext(Dispatchers.Default) {
                    val disabled = settingsManager.getDisabledServerIds()
                    val dead = com.danieldk.splatevpn.vpn.SplateVpnService.deadServerIds
                    val enabledSubscriptions = subscriptions.filter { it.enabled }.mapTo(hashSetOf()) { it.id }
                    val eligible = nodes.filter { node ->
                        settingsManager.isServerEnabled(node, disabled) && node.id !in dead &&
                            (com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(node) || node.subId in enabledSubscriptions) &&
                            (source == com.danieldk.splatevpn.data.QuickServerSource.ALL ||
                                (source == com.danieldk.splatevpn.data.QuickServerSource.PERSONAL && com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(node)) ||
                                (source == com.danieldk.splatevpn.data.QuickServerSource.SUBSCRIPTIONS && !com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(node)))
                    }
                    if (eligible.isEmpty()) return@withContext emptyList()

                    val proofs = verifiedServerDelays.value
                    val now = System.currentTimeMillis()
                    val net = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(context)
                    val probeConfig = settingsManager.probeConfiguration()

                    val needProbe = eligible.filter { node ->
                        val proof = proofs[node.id]
                        proof == null || proof.network != net || proof.configuration != probeConfig || com.danieldk.splatevpn.data.QuickServerSelection.profile(node) != proof.profile || (now - proof.checkedAt) !in 0..com.danieldk.splatevpn.data.QuickServerSelection.FRESH_FOR_MS
                    }

                    val prefs = settingsManager.getBalancerPreferences()
                    val measured = serverRepository.candidateMeasurementSnapshot(eligible)
                    val missingSpeed = if (prefs.metric.measuresSpeed) {
                        eligible.filter { measured[it.id]?.downloadMbps == null }.sortedBy { node ->
                            proofs[node.id]?.takeIf { it.network == net && it.configuration == probeConfig && now - it.checkedAt in 0..com.danieldk.splatevpn.data.QuickServerSelection.FRESH_FOR_MS }?.delayMs ?: Long.MAX_VALUE
                        }
                    } else emptyList()
                    val missingCountry = eligible.filter { measured[it.id]?.country == null }
                    val diverse = com.danieldk.splatevpn.data.protocolDiverseCandidates((missingSpeed + needProbe + missingCountry + eligible).distinctBy { it.id })
                    if (prefs.preferredCountry.isNotEmpty()) {
                        val (preferred, rest) = diverse.partition { node ->
                            com.danieldk.splatevpn.data.ExitCountry.priority(
                                prefs.preferredCountry,
                                measured[node.id]?.country ?: serverRepository.rememberedCountry(node, now),
                                if (serverRepository.matchesGeoIpCountry(node, prefs.preferredCountry)) prefs.preferredCountry
                                else com.danieldk.splatevpn.data.ServerCountryHint.extractCountry(node)
                            ) == 0
                        }
                        preferred + rest
                    } else {
                        diverse
                    }
                }
                if (orderedPool.isEmpty()) {
                    appLogManager.i("QuickPicker", "source=$source pool=0")
                    return@launch
                }
                withChecksPolicy(false) {
                    val toCheck = serverRepository.prefilterQuickServers(orderedPool, targetCount = 18)
                    val working = serverRepository.testQuickServersRealDelay(toCheck, targetWorkingCount = 10)
                    appLogManager.i("QuickPicker", "source=$source pool=${orderedPool.size} selected=${toCheck.size} priorPing=${toCheck.count { it.ping > 0 }} realOk=${working.size}")
                    val toQualify = (working + toCheck).distinctBy { it.id }
                    serverRepository.qualifyQuickServers(toQualify)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appLogManager.w("QuickPicker", "Refresh failed: ${e.javaClass.simpleName}")
            } finally {
                _isPinging.value = false
                onFinished()
            }
        }
    }

    val selectedServer: StateFlow<ServerNode?> = serverRepository.selectedServer
        .combine(serverRepository.sessionPingResults) { server, measured ->
            server?.withSessionPing(measured)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun sourceDownloadsViaVpn() = settingsManager.isSourceDownloadsViaVpn()
    val sourceDownloadsViaVpnState = settingsManager.sourceDownloadsViaVpnFlow
    val advancedRouting = settingsManager.advancedRouting
    private val advancedRulesGate = kotlinx.coroutines.sync.Mutex()
    fun domainSniffingEnabled() = settingsManager.isEnableSniffing()
    suspend fun saveAdvancedRoute(rule: com.danieldk.splatevpn.data.AdvancedRouteRule, enableDomainDetection: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) { advancedRulesGate.withLock {
        runCatching {
            val validated = com.danieldk.splatevpn.data.AdvancedRoutingRules.validate(rule)
            val current = com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(settingsManager.advancedRoutingJson())
            val next = if (current.any { it.id == validated.id }) current.map { if (it.id == validated.id) validated else it } else current + validated
            com.danieldk.splatevpn.vpn.AppFlowIdentityResolver.validatePackages(context,
                com.danieldk.splatevpn.data.AdvancedRoutingRules.packageNames(next))
            val encoded = com.danieldk.splatevpn.data.AdvancedRoutingRules.encode(next)
            val changed = com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(current) != com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(next)
            val needsDetection = com.danieldk.splatevpn.data.AdvancedRoutingRules.requiresDomainSniffing(next)
            require(!needsDetection || settingsManager.isEnableSniffing() || enableDomainDetection) {
                localizedMessage(
                    ru = "Разрешите определение доменов для составных правил",
                    en = "Enable domain detection for combined rules",
                    zh = "请为组合规则启用域名检测",
                    fa = "تشخیص دامنه را برای قوانین ترکیبی فعال کنید"
                )
            }
            if (needsDetection && enableDomainDetection) settingsManager.setEnableSniffing(true)
            settingsManager.storeAdvancedRouting(encoded)
            if (changed && isConnected.value && !torSettings.value.enabled) _reconnectEvent.emit(Unit)
        }.onFailure { if (it is CancellationException) throw it }
    } }
    suspend fun assignApplications(labels: Map<String, String>, target: String) = changeAdvancedRoutes { rules ->
        val existing = rules.filter(com.danieldk.splatevpn.data.MultiEgressConfig::isAppRule)
            .associateBy { it.packages.single() }
        val replacements = labels.mapValues { (pkg, label) ->
            existing[pkg]?.copy(targetServerId = target, enabled = true)
                ?: com.danieldk.splatevpn.data.MultiEgressConfig.appRule(pkg, label, target)
        }
        rules.map { rule ->
            if (com.danieldk.splatevpn.data.MultiEgressConfig.isAppRule(rule))
                replacements[rule.packages.single()] ?: rule else rule
        } + replacements.filterKeys { it !in existing }.values
    }

    suspend fun removeAdvancedRoute(id: String): Result<Unit> = changeAdvancedRoutes { list -> list.filterNot { it.id == id } }
    suspend fun moveAdvancedRoute(id: String, delta: Int): Result<Unit> = changeAdvancedRoutes { list ->
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) list else list.toMutableList().apply {
            val target = (index + delta.coerceIn(-1, 1)).coerceIn(0, lastIndex)
            add(target, removeAt(index))
        }
    }
    private suspend fun changeAdvancedRoutes(change: (List<com.danieldk.splatevpn.data.AdvancedRouteRule>) -> List<com.danieldk.splatevpn.data.AdvancedRouteRule>): Result<Unit> = withContext(Dispatchers.IO) { advancedRulesGate.withLock {
        runCatching {
            val current = com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(settingsManager.advancedRoutingJson())
            val next = change(current)
            val changed = com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(current) != com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(next)
            settingsManager.storeAdvancedRouting(com.danieldk.splatevpn.data.AdvancedRoutingRules.encode(next))
            if (changed && isConnected.value && !torSettings.value.enabled) _reconnectEvent.emit(Unit)
        }.onFailure { if (it is CancellationException) throw it }
    } }
    suspend fun resetAdvancedRoutes(): Result<Unit> = withContext(Dispatchers.IO) { advancedRulesGate.withLock {
        runCatching {
            settingsManager.storeAdvancedRouting("[]")
            if (isConnected.value && !torSettings.value.enabled) _reconnectEvent.emit(Unit)
        }.onFailure { if (it is CancellationException) throw it }
    } }
    val updatesWifiOnly = settingsManager.updatesWifiOnly
    val checksWifiOnly = settingsManager.checksWifiOnly
    fun setUpdatesWifiOnly(enabled: Boolean) = settingsManager.setUpdatesWifiOnly(enabled)
    fun setChecksWifiOnly(enabled: Boolean) = settingsManager.setChecksWifiOnly(enabled)
    private fun showWifiRequired() {
        android.widget.Toast.makeText(
            context,
            localizedMessage(
                ru = "В настройках разрешены проверки только по Wi-Fi. Сохранённые результаты не изменены.",
                en = "Wi-Fi is required by your check settings. Saved results were kept.",
                zh = "根据您的检查设置，仅允许通过 Wi-Fi 进行检查。已保留保存的结果。",
                fa = "طبق تنظیمات شما، بررسی‌ها فقط از طریق وای‌فای مجاز است. نتایج ذخیره‌شده حفظ شدند."
            ),
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
    internal suspend fun <T> withChecksPolicy(fallback: T, action: suspend () -> T): T = try {
        com.danieldk.splatevpn.data.NetworkAccessPolicy.withChecks(context, action)
    } catch (_: com.danieldk.splatevpn.data.WifiRequiredException) { showWifiRequired(); fallback }
    val localProxyAuthentication = settingsManager.localProxyAuthentication
    suspend fun getLocalProxyCredentials() = withContext(Dispatchers.IO) { settingsManager.getLocalProxyCredentials() }
    suspend fun saveLocalProxyCredentials(enabled: Boolean, username: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            settingsManager.setLocalProxyCredentials(username, password)
            settingsManager.setLocalProxyAuthenticationEnabled(enabled)
            if (isConnected.value) _reconnectEvent.emit(Unit)
        }.onFailure { if (it is CancellationException) throw it }
    }
    suspend fun regenerateLocalProxyCredentials() = withContext(Dispatchers.IO) {
        settingsManager.regenerateLocalProxyCredentials().also { if (isConnected.value) _reconnectEvent.emit(Unit) }
    }

    val chainProxyConfig = settingsManager.chainProxyConfig
    internal val igareckNeedsSetup = combine(vpnStatusManager.statusMessage, chainProxyConfig) { message, chain ->
        message == IGARECK_SETUP_REQUIRED && chain.mode == ChainProxyMode.IGARECK
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    suspend fun saveChainProxyConfig(config: ChainProxyConfig, restart: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = config.normalized()
            if (normalized.mode == com.danieldk.splatevpn.data.ChainProxyMode.LOCAL_SOCKS) {
                require(normalized.socksHost.isNotBlank()) { "Укажите адрес SOCKS5-прокси" }
                require(normalized.socksPort in 1..65535) { "Порт должен быть от 1 до 65535" }
            }
            val previous = settingsManager.getChainProxyConfig()
            settingsManager.setChainProxyConfig(normalized)
            if (previous.mode == ChainProxyMode.IGARECK && normalized.mode != ChainProxyMode.IGARECK) {
                if (IgareckRuntime.isAdbNfqwsSupported) {
                    runCatching {
                        if (IgareckRuntime.status(context).activationBusy) {
                            IgareckRuntime.activate(context, IgareckRuntime.ActivationAction.CANCEL)
                        }
                    }
                }
                runCatching { igareck.stopIfDisabled() }.onFailure {
                    if (it is CancellationException) throw it
                    android.util.Log.w("Igareck", "Unable to stop the local Anti-DPI listener", it)
                }
            } else if (previous.mode == ChainProxyMode.IGARECK &&
                normalized.mode == ChainProxyMode.IGARECK &&
                previous.engine != normalized.engine
            ) {
                runCatching { IgareckRuntime.stop(context) }
            }
            if (previous != normalized || restart) {
                serverRepository.invalidateAllServerQuality()
                val activeVpn = vpnStatusManager.state.value !in setOf(
                    com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED,
                    com.danieldk.splatevpn.vpn.VpnState.FAILED
                )
                if (activeVpn) {
                    if (torRepository.current().enabled &&
                        (previous.mode == ChainProxyMode.IGARECK || normalized.mode == ChainProxyMode.IGARECK)
                    ) {
                        context.startService(Intent(context, SplateVpnService::class.java).setAction("RESTART_MODE"))
                    } else if (isConnected.value) {
                        _reconnectEvent.emit(Unit)
                    } else {
                        context.startService(Intent(context, SplateVpnService::class.java).setAction("RELOAD"))
                    }
                }
            }
        }.onFailure { if (it is CancellationException) throw it }
    }

    private val _igareckBusy = MutableStateFlow(false)
    internal val igareckOperationRunning = _igareckBusy.asStateFlow()
    private var igareckOperationJob: Job? = null
    private var plainAdbOperationActive = false
    internal val igareckBusy = combine(_igareckBusy, vpnStatusManager.state) { busy, state ->
        busy || state in setOf(
            com.danieldk.splatevpn.vpn.VpnState.SELECTING_SERVER,
            com.danieldk.splatevpn.vpn.VpnState.STARTING_CORE,
            com.danieldk.splatevpn.vpn.VpnState.CONNECTING,
            com.danieldk.splatevpn.vpn.VpnState.HEALTH_CHECKING,
            com.danieldk.splatevpn.vpn.VpnState.RECONNECTING
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val _igareckFeedback = MutableStateFlow<String?>(null)
    internal val igareckFeedback = _igareckFeedback.asStateFlow()
    private val _plainAdbFailed = MutableStateFlow(false)
    internal val plainAdbFailed = _plainAdbFailed.asStateFlow()
    private var igareckFeedbackIsCancellation = false

    init {
        viewModelScope.launch {
            var previousState = vpnStatusManager.state.value
            vpnStatusManager.state.collect { state ->
                val transitionToActive = state in setOf(
                    com.danieldk.splatevpn.vpn.VpnState.SELECTING_SERVER,
                    com.danieldk.splatevpn.vpn.VpnState.STARTING_CORE,
                    com.danieldk.splatevpn.vpn.VpnState.CONNECTING,
                    com.danieldk.splatevpn.vpn.VpnState.CONNECTED
                )
                if (state != previousState && transitionToActive && igareckFeedbackIsCancellation) {
                    igareckFeedbackIsCancellation = false
                    _igareckFeedback.value = null
                }
                previousState = state
            }
        }
    }

    internal fun enableIgareck() = runIgareckOperation {
        saveChainProxyConfig(chainProxyConfig.value.copy(mode = ChainProxyMode.IGARECK)).getOrThrow()
    }

    internal suspend fun readTvAdbDiagnostics() = withContext(Dispatchers.IO) {
        com.danieldk.splatevpn.data.TvAdbDiagnostics.read(
            context, settingsManager.getChainProxyConfig(), igareck.tuningNetwork()?.transport
        )
    }

    internal fun retryTvAntiDpi() = runIgareckOperation {
        val config = chainProxyConfig.value
        if (config.mode != ChainProxyMode.IGARECK) return@runIgareckOperation
        if (vpnStatusManager.state.value in setOf(
                com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED
            )) {
            igareck.prepare(null, allowTuning = { false }, waitForWifi = true)
        } else {
            saveChainProxyConfig(config, restart = true).getOrThrow()
        }
    }

    internal fun reconnectAdbAntiDpi(
        enableAfter: Boolean = true,
        onFallbackToSetup: () -> Unit = {}
    ) = runIgareckOperation {
        _igareckFeedback.value = localizedMessage(
            "Подключаем модуль Anti-DPI по Wi-Fi…",
            "Connecting Anti-DPI module over Wi-Fi…",
            "正在通过 Wi-Fi 连接 Anti-DPI 模块…",
            "در حال اتصال ماژول Anti-DPI از طریق Wi-Fi…"
        )
        val activated = withContext(Dispatchers.IO) {
            runCatching { IgareckRuntime.reattach(context) }
            val initial = IgareckRuntime.status(context)
            if (initial.activated) return@withContext true
            if (!initial.activationBusy) {
                if (!initial.paired || initial.pairingRequired || !initial.networkPermission ||
                    !initial.wifiConnected || initial.adbLocalNetworkDenied ||
                    (initial.wirelessEnabled == 0 && !initial.wirelessCanEnable)
                ) {
                    return@withContext false
                }
                IgareckRuntime.activate(context, IgareckRuntime.ActivationAction.RECONNECT)
            }
            kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                var sawBusy = false
                var ticks = 0
                while (true) {
                    delay(250)
                    val check = IgareckRuntime.status(context)
                    if (check.activated) return@withTimeoutOrNull true
                    sawBusy = sawBusy || check.activationBusy
                    if (!check.activationBusy && !check.awaitingUsb && (sawBusy || ++ticks > 6) && check.activationFailed) {
                        return@withTimeoutOrNull false
                    }
                    if (!check.paired || !check.wifiConnected || !check.networkPermission) {
                        return@withTimeoutOrNull false
                    }
                }
                false
            } == true
        }
        if (activated) {
            if (enableAfter) {
                saveChainProxyConfig(chainProxyConfig.value.copy(mode = ChainProxyMode.IGARECK)).getOrThrow()
            }
            _igareckFeedback.value = null
        } else {
            _igareckFeedback.value = null
            withContext(Dispatchers.Main.immediate) { onFallbackToSetup() }
        }
    }

    internal fun setIgareckEngine(engine: com.danieldk.splatevpn.data.HybridBypassEngine) = runIgareckOperation {
        val current = chainProxyConfig.value
        val next = current.copy(engine = engine)
        saveChainProxyConfig(next, restart = current.mode == ChainProxyMode.IGARECK).getOrThrow()
        _igareckFeedback.value = null
    }

    internal fun activateRootAntiDpi(enableAfter: Boolean = true) = runIgareckOperation {
        _igareckFeedback.value = localizedMessage(
            "Запрашиваем Root-доступ (su) и запускаем nfqws2…",
            "Requesting Root access (su) and starting nfqws2…",
            "正在请求 Root 权限 (su) 并启动 nfqws2…",
            "در حال درخواست دسترسی Root (su) و راه‌اندازی nfqws2…"
        )
        IgareckRuntime.rootActivate(context)
        if (enableAfter) {
            val current = chainProxyConfig.value
            val nextEngine = if (current.engine == com.danieldk.splatevpn.data.HybridBypassEngine.ADB_NFQWS2 ||
                current.engine == com.danieldk.splatevpn.data.HybridBypassEngine.SOCKET_ZERO_ROOT
            ) {
                com.danieldk.splatevpn.data.HybridBypassEngine.ROOT_NFQWS2
            } else {
                current.engine
            }
            saveChainProxyConfig(
                current.copy(mode = ChainProxyMode.IGARECK, engine = nextEngine),
                restart = true
            ).getOrThrow()
        }
        _igareckFeedback.value = localizedMessage(
            "Root-модуль nfqws2 подключён",
            "Root nfqws2 module connected",
            "Root nfqws2 模块已连接",
            "ماژول Root nfqws2 متصل شد"
        )
    }

    internal fun shutdownRootAntiDpi() = runIgareckOperation {
        withContext(Dispatchers.IO) {
            IgareckRuntime.rootShutdown(context)
        }
        val current = chainProxyConfig.value
        if (current.engine == com.danieldk.splatevpn.data.HybridBypassEngine.ROOT_NFQWS2) {
            val nextMode = if (current.mode == ChainProxyMode.IGARECK) ChainProxyMode.OFF else current.mode
            saveChainProxyConfig(
                current.copy(mode = nextMode, engine = com.danieldk.splatevpn.data.HybridBypassEngine.AUTO)
            ).getOrThrow()
        }
        _igareckFeedback.value = localizedMessage(
            "Root-модуль отключён",
            "Root module disconnected",
            "Root 模块已断开",
            "ماژول Root قطع شد"
        )
    }

    internal fun activatePlainAdbAntiDpi(port: Int = 5555, enableAfter: Boolean = true) = runIgareckOperation(plainAdb = true) {
        _igareckFeedback.value = localizedMessage(
            "Подключаемся к локальному ADB:$port…",
            "Connecting to local ADB:$port…",
            "正在连接本地 ADB:$port…",
            "در حال اتصال به ADB:$port…"
        )
        val ready = withContext(Dispatchers.IO) { IgareckRuntime.status(context) }
        check(!ready.hasPhysicalEth) {
            localizedMessage("Обнаружен Ethernet-интерфейс. Для этого ТВ выберите «Без Root» или Root.",
                "Ethernet interface detected. Choose Zero-Root or Root.", "检测到以太网接口，请选择免 Root 或 Root。", "رابط اترنت شناسایی شد.")
        }
        check(ready.adbTapCompatible && IgareckRuntime.isAdbNfqwsSupported) {
            localizedMessage("ADB недоступен. Выберите «Без Root».", "ADB unavailable. Choose Zero-Root.",
                "ADB 不可用，请使用免 Root 模式。", "ADB در دسترس نیست")
        }
        if (!ready.activated) IgareckRuntime.activatePlainAdb(context, port)
        _igareckFeedback.value = null
        if (enableAfter) {
            saveChainProxyConfig(
                chainProxyConfig.value.copy(
                    mode = ChainProxyMode.IGARECK,
                    engine = com.danieldk.splatevpn.data.HybridBypassEngine.ADB_NFQWS2
                ),
                restart = true
            ).getOrThrow()
        }
        // Saving the engine only schedules a restart when a VPN is already active.
        if (enableAfter && vpnStatusManager.state.value in setOf(
                com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED
            )) {
            changeIgareckStrategy {
                val profile = igareck.currentSavedProfile(com.danieldk.splatevpn.data.HybridBypassEngine.ADB_NFQWS2)
                IgareckRuntime.apply(context, profile)
            }
        }
    }

    internal fun saveIgareckPreference(profile: String) {
        igareck.saveProfile(profile)
        _igareckFeedback.value = profile
    }

    internal fun currentIgareckProfile(): String = igareck.currentSavedProfile()

    internal fun currentIgareckProfile(engine: com.danieldk.splatevpn.data.HybridBypassEngine): String =
        igareck.currentSavedProfile(engine)

    internal fun currentIgareckEngine(): com.danieldk.splatevpn.data.HybridBypassEngine =
        igareck.effectiveEngine()

    internal fun applyIgareckStrategy(profile: String) = runIgareckOperation {
        changeIgareckStrategy {
            val route = igareck.tuningNetwork()
            igareck.applyProfileUnlocked(profile, restart = true)
            igareck.saveProfile(profile, route)
            saveChainProxyConfig(chainProxyConfig.value.copy(mode = ChainProxyMode.IGARECK), restart = true).getOrThrow()
        }
    }

    internal fun chooseIgareckStrategy() = runIgareckOperation {
        fun vpnDisconnected(): Boolean {
            val state = vpnStatusManager.state.value
            return state == com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED ||
                state == com.danieldk.splatevpn.vpn.VpnState.FAILED
        }
        fun checkVpnDisconnected() {
            check(vpnDisconnected()) {
                localizedMessage("Для подбора отключите VPN или Tor", "Turn off VPN or Tor to find a strategy",
                    "请断开 VPN 或 Tor 后再选择策略", "برای انتخاب روش، VPN یا Tor را قطع کنید.")
            }
        }
        checkVpnDisconnected()
        settingsManager.requireChecksNetwork()
        val route = checkNotNull(igareck.tuningNetwork()) {
            localizedMessage("Нет подключения к сети", "No network connection", "无网络连接", "اتصال شبکه برقرار نیست")
        }
        val startingMode = settingsManager.getChainProxyConfig().mode
        fun sameRoute() = igareck.tuningNetwork() == route && settingsManager.getChainProxyConfig().mode == startingMode
        val preferredId = serverRepository.selectedServer.first()?.id
        _igareckFeedback.value = IGARECK_TUNING
        val scan = igareck.findStrategy(preferredId, route,
            canScan = { vpnDisconnected() && settingsManager.areChecksAllowed() && sameRoute() }
        ) { profile, number, total ->
            val step = "$profile · $number/$total"
            _igareckFeedback.value = localizedMessage("Проверяем $step", "Testing $step", "正在测试 $step", "در حال بررسی $step")
        }
        checkVpnDisconnected()
        settingsManager.requireChecksNetwork()
        check(sameRoute()) {
            localizedMessage("Условия подключения изменились. Повторите подбор.",
                "Connection settings changed. Try finding a strategy again.", "连接条件已改变。请重新选择策略。",
                "شرایط اتصال تغییر کرد. دوباره روش را انتخاب کنید.")
        }
        val best = checkNotNull(scan.best) {
            localizedMessage("Стратегию не удалось подтвердить. Сохранён текущий профиль.",
                "No strategy was verified. The current profile was kept.", "未能验证任何策略。已保留当前配置。",
                "هیچ راهبردی تأیید نشد. پروفایل فعلی حفظ شد.")
        }
        val delay = best.medianDelayMs
        val count = "${best.reachable}/${scan.serversChecked}"
        _igareckFeedback.value = if (scan.serversChecked == 0) {
            localizedMessage("${best.profile} · ${delay} мс через Anti-DPI",
                "${best.profile} · ${delay} ms through Anti-DPI", "${best.profile} · Anti-DPI 延迟 ${delay} 毫秒",
                "${best.profile} · ${delay} میلی‌ثانیه از طریق Anti-DPI")
        } else {
            localizedMessage("${best.profile} · серверов доступно $count · $delay мс",
                "${best.profile} · $count servers reachable · $delay ms",
                "${best.profile} · $count 台服务器可用 · $delay 毫秒",
                "${best.profile} · $count سرور در دسترس · $delay میلی‌ثانیه")
        }
    }

    private suspend fun changeIgareckStrategy(operation: suspend () -> Unit) = igareck.serialized {
        val previous = withContext(Dispatchers.IO) { IgareckRuntime.status(context) }
        try {
            operation()
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    when {
                        previous.rootRunning && previous.rootProfile.isNotBlank() ->
                            IgareckRuntime.rootApply(context, previous.rootProfile)
                        previous.running && previous.profile.isNotBlank() ->
                            IgareckRuntime.apply(context, previous.profile)
                        previous.socketRunning && previous.socketProfile.isNotBlank() ->
                            IgareckRuntime.socketApply(context, previous.socketProfile)
                        else -> IgareckRuntime.stop(context)
                    }
                }.onFailure { error.addSuppressed(it) }
            }
            throw error
        }
    }

    internal fun stopIgareckStrategy() = runIgareckOperation {
        if (chainProxyConfig.value.mode == ChainProxyMode.IGARECK) {
            saveChainProxyConfig(chainProxyConfig.value.copy(mode = ChainProxyMode.OFF)).getOrThrow()
        } else {
            igareck.stopIfDisabled()
        }
    }

    internal fun cancelIgareckOperation(plainAdb: Boolean = false) {
        if (plainAdb && !plainAdbOperationActive) return
        val job = igareckOperationJob
        if (job?.isActive == true) {
            job.cancel()
            _igareckFeedback.value = if (plainAdbOperationActive) localizedMessage(
                "Подключение ADB отменено", "ADB connection cancelled", "ADB 连接已取消", "اتصال ADB لغو شد"
            ) else localizedMessage(
                "Подбор стратегии отменён",
                "Strategy scan cancelled",
                "已取消策略检测",
                "جستجوی راهبرد لغو شد"
            )
            return
        }
        if (plainAdb) return
        val state = vpnStatusManager.state.value
        if (state in setOf(
                com.danieldk.splatevpn.vpn.VpnState.SELECTING_SERVER,
                com.danieldk.splatevpn.vpn.VpnState.STARTING_CORE,
                com.danieldk.splatevpn.vpn.VpnState.CONNECTING,
                com.danieldk.splatevpn.vpn.VpnState.HEALTH_CHECKING,
                com.danieldk.splatevpn.vpn.VpnState.RECONNECTING
            )
        ) {
            viewModelScope.launch(Dispatchers.IO) {
                if (IgareckRuntime.isAdbNfqwsSupported) {
                    runCatching {
                        if (IgareckRuntime.status(context).activationBusy) {
                            IgareckRuntime.activate(context, IgareckRuntime.ActivationAction.CANCEL)
                        }
                    }
                }
            }
            val serviceAlive = com.danieldk.splatevpn.vpn.SplateVpnService.isServiceActive ||
                com.danieldk.splatevpn.vpn.SplateVpnService.isServiceRunning
            if (serviceAlive) {
                runCatching {
                    context.startService(Intent(context, SplateVpnService::class.java).setAction("STOP"))
                }.onFailure {
                    syncDisconnectedState()
                }
            } else {
                syncDisconnectedState()
            }
            igareckFeedbackIsCancellation = true
            _igareckFeedback.value = localizedMessage(
                "Подключение Anti-DPI отменено",
                "Anti-DPI connection cancelled",
                "已取消 Anti-DPI 连接",
                "اتصال Anti-DPI لغو شد"
            )
        }
    }

    private fun runIgareckOperation(plainAdb: Boolean = false, operation: suspend () -> Unit) {
        if (_igareckBusy.value) return
        _plainAdbFailed.value = false
        plainAdbOperationActive = plainAdb
        _igareckBusy.value = true
        igareckFeedbackIsCancellation = false
        _igareckFeedback.value = null
        igareckOperationJob = viewModelScope.launch {
            try {
                operation()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = error.localizedMessage ?: error.javaClass.simpleName
                val diagnostic = generateSequence<Throwable>(error) { it.cause }
                    .take(4)
                    .joinToString(" → ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
                appLogManager.w("IGARECK_SETTINGS", diagnostic)
                _plainAdbFailed.value = plainAdb
                _igareckFeedback.value = message
            } finally {
                plainAdbOperationActive = false
                _igareckBusy.value = false
                igareckOperationJob = null
            }
        }
    }

    suspend fun checkLocalSocksReachable(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) return@withContext false
        runCatching {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress(cleanHost, port), 700)
                true
            }
        }.getOrDefault(false)
    }
    fun setSourceDownloadsViaVpn(enabled: Boolean) = settingsManager.setSourceDownloadsViaVpn(enabled)
    val geoDataStatus = geoData.status
    private var geoDataActionJob: Job? = null

    fun updateGeoData() = runGeoDataAction { geoData.refresh() }
    fun rollbackGeoData() = runGeoDataAction { geoData.rollback() }

    private fun runGeoDataAction(action: suspend () -> Unit) {
        if (geoDataActionJob?.isActive == true || geoDataStatus.value.busy) return
        geoDataActionJob = viewModelScope.launch { action() }
    }
    val routingRegion = settingsManager.routingRegion
    val needsOnboarding = settingsManager.needsOnboarding
    private val tvSetupPreferences = com.danieldk.splatevpn.data.TvSetupPreferences(context)
    val tvTransferOfferPending = tvSetupPreferences.offerPending
    @Volatile private var onboardingCompletionInProgress = false
    suspend fun completeTvTransferOffer() = withContext(Dispatchers.IO) { tvSetupPreferences.finishOffer() }
    fun shouldDeferTvSetupConnection(): Boolean = com.danieldk.splatevpn.data.deferTvSetupConnection(
        com.danieldk.splatevpn.ui.screens.isTelevisionDevice(context), needsOnboarding.value, tvTransferOfferPending.value,
        startupPending = onboardingCompletionInProgress
    )
    fun showOnboarding() = settingsManager.showOnboarding()
    fun regionalPresetsEnabled() = settingsManager.regionalPresetsEnabled()
    internal fun completeOnboarding(language: String, region: String, mode: String, presets: Boolean,
        appRouting: com.danieldk.splatevpn.data.AppRoutingSelection? = null,
        onReady: () -> Unit = {}) {
        if (onboardingCompletionInProgress) return
        onboardingCompletionInProgress = true
        _isStartupLoading.value = true
        viewModelScope.launch {
            try {
                val before = com.danieldk.splatevpn.data.NetworkPreferences.capture(settingsManager.preferenceSnapshot())
                settingsManager.completeOnboarding(language, region, mode, presets, appRouting)
                _perAppPackages.value = settingsManager.getPerAppPackages()
                serverRepository.initDefaultServers(restoreMissingPresets = settingsManager.regionalPresetsEnabled())
                if (settingsManager.regionalPresetsEnabled()) {
                    val present = serverRepository.allSubscriptions.first()
                    check(!com.danieldk.splatevpn.data.hasMissingBuiltInSubscriptions(present)) {
                        "Preset subscriptions were not initialized"
                    }
                }
                if (isConnected.value && before != com.danieldk.splatevpn.data.NetworkPreferences.capture(settingsManager.preferenceSnapshot())) {
                    _reconnectEvent.emit(Unit)
                }
                withContext(Dispatchers.IO) {
                    tvSetupPreferences.afterOnboarding(com.danieldk.splatevpn.ui.screens.isTelevisionDevice(context))
                    com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.notifyIfNeeded(context, settingsManager)
                }
                onReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Onboarding initialization failed", e)
                settingsManager.showOnboarding()
                val res = com.danieldk.splatevpn.ui.theme.localizedResources(
                    context,
                    com.danieldk.splatevpn.ui.theme.appLocale(settingsManager.getAppLanguage(), java.util.Locale.getDefault())
                )
                android.widget.Toast.makeText(context, res.getString(com.danieldk.splatevpn.R.string.onboarding_preset_failed), android.widget.Toast.LENGTH_LONG).show()
            } finally {
                onboardingCompletionInProgress = false
                _isStartupLoading.value = false
            }
        }
    }
    fun setRoutingRegion(region: String) {
        settingsManager.setRoutingRegion(region)
        com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.resetSessionThrottle()
        viewModelScope.launch(Dispatchers.IO) {
            com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.notifyIfNeeded(context, settingsManager)
        }
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }
    val routingMode: StateFlow<String> = settingsManager.routingModeFlow
    val isGlobalAppProxy: StateFlow<Boolean> = settingsManager.isGlobalAppProxyFlow
    val perAppMode: StateFlow<String> = settingsManager.perAppModeFlow
    internal val appRouting = settingsManager.appRouting

    fun setPerAppMode(mode: String) {
        settingsManager.setPerAppMode(mode)
        _perAppPackages.value = settingsManager.getPerAppPackages()
        if (isConnected.value && !isGlobalAppProxy.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }
    val isAutoSelect: StateFlow<Boolean> = settingsManager.isAutoSelectFlow
    val balancerPreferences = settingsManager.balancerPreferences
    val glassTransparency = settingsManager.glassTransparency
    val glassBlurEnabled = settingsManager.glassBlurEnabled
    val performanceSettings = settingsManager.performanceSettings
    fun setUiAnimationsEnabled(enabled: Boolean) = settingsManager.setUiAnimationsEnabled(enabled)
    fun setDecorativeBackgroundEnabled(enabled: Boolean) = settingsManager.setDecorativeBackgroundEnabled(enabled)
    fun setGlassHighlightsEnabled(enabled: Boolean) = settingsManager.setGlassHighlightsEnabled(enabled)
    fun setLightUiMode() = settingsManager.setLightUiMode()
    fun restoreFullUiEffects() = settingsManager.restoreFullUiEffects()
    fun setGlassBlurEnabled(enabled: Boolean) = settingsManager.setGlassBlurEnabled(enabled)
    fun previewGlassTransparency(value: Float) = settingsManager.setGlassTransparency(value, persist = false)
    fun setGlassTransparency(value: Float) = settingsManager.setGlassTransparency(value)
    fun commitGlassTransparency() = settingsManager.setGlassTransparency(glassTransparency.value)
    fun setBalancerPreferences(value: com.danieldk.splatevpn.data.BalancerPreferences) = settingsManager.setBalancerPreferences(value)
    fun setQuickBalancerPreferences(value: com.danieldk.splatevpn.data.BalancerPreferences) {
        quickPreferenceSelectionJob?.cancel()
        settingsManager.setBalancerPreferences(value)
        val previousPings = pingChecksJob
        val previousSelection = manualSelectionJob
        previousPings?.cancel()
        previousSelection?.cancel()
        val revision = settingsManager.selectionRevision()
        quickPreferenceSelectionJob = viewModelScope.launch {
            previousPings?.join()
            previousSelection?.join()
            ensureActive()
            if (revision == settingsManager.selectionRevision() && !torSettings.value.enabled)
                autoSelectFastestServer(enableAutoBalancer = true)
        }
    }

    // Custom domain routing rules
    val customRoutes: StateFlow<List<Pair<String, String>>> = settingsManager.customRoutesFlow

    // Event to trigger VPN reconnect when server changes while connected
    private val _reconnectEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val reconnectEvent: SharedFlow<Unit> = _reconnectEvent.asSharedFlow()

    private val _installedApps = MutableStateFlow<List<com.danieldk.splatevpn.ui.screens.AppItem>>(emptyList())
    val installedApps: StateFlow<List<com.danieldk.splatevpn.ui.screens.AppItem>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _hasLoadedApps = MutableStateFlow(false)
    val hasLoadedApps: StateFlow<Boolean> = _hasLoadedApps.asStateFlow()

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    private val _openUpdateDialogRequested = MutableStateFlow(false)
    val openUpdateDialogRequested: StateFlow<Boolean> = _openUpdateDialogRequested.asStateFlow()

    @Volatile private var lastUpdateCheckAtMs: Long = 0L

    private val _updateCheckResult = MutableStateFlow<UpdateCheckResult?>(null)
    val updateCheckResult = _updateCheckResult.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    /** Download progress/state from UpdateManager */
    val updateDownloadState: StateFlow<UpdateDownloadState> = updateManager.downloadState

    fun loadInstalledApps(@Suppress("UNUSED_PARAMETER") context: android.content.Context = this.context, forceReload: Boolean = false) {
        if (_installedApps.value.size > 1 && !forceReload) {
            _hasLoadedApps.value = true
            return
        }
        // Claim before dispatching: repeated tab entries/Refresh share the in-flight load.
        if (!_isLoadingApps.compareAndSet(false, true)) return
        val appContext = this.context
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pm = appContext.packageManager
                val myPackage = appContext.packageName
                val icons = com.danieldk.splatevpn.ui.screens.AppIconCache(pm)
                val items = pm.getInstalledApplications(0).mapNotNull { info ->
                    if (info.packageName == myPackage) return@mapNotNull null
                    val system = info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
                    val updated = info.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
                    val hidden = system && pm.getLaunchIntentForPackage(info.packageName) == null &&
                        pm.getLeanbackLaunchIntentForPackage(info.packageName) == null
                    if (hidden && !updated) return@mapNotNull null
                    com.danieldk.splatevpn.ui.screens.AppItem(
                        name = pm.getApplicationLabel(info).toString(),
                        packageName = info.packageName,
                        iconCache = icons,
                        isSystem = hidden
                    )
                }.sortedWith(compareBy({ it.sortName }, { it.packageName }))
                _installedApps.value = items
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Error loading apps: ${e.message}", e)
            } finally {
                _hasLoadedApps.value = true
                _isLoadingApps.value = false
            }
        }
    }

    private val _perAppPackages = MutableStateFlow(settingsManager.getPerAppPackages())
    val perAppPackages: StateFlow<Set<String>> = _perAppPackages.asStateFlow()

    private val serverSelectionController by lazy { ServerSelectionController(this) }
    internal var pingChecksJob: Job? = null
    internal var manualSelectionJob: Job? = null
    internal var quickPreferenceSelectionJob: Job? = null
    internal val _isPinging = MutableStateFlow(false)
    val isPinging: StateFlow<Boolean> = _isPinging.asStateFlow()
    internal val _pingProgress = MutableStateFlow<Float?>(null)
    val pingProgress: StateFlow<Float?> = _pingProgress.asStateFlow()
    internal val _activePingFolderId = MutableStateFlow<String?>(null)
    val activePingFolderId: StateFlow<String?> = _activePingFolderId.asStateFlow()

    fun getServersListPreferences() = settingsManager.getServersListPreferences()

    fun saveServersListPreferences(state: com.danieldk.splatevpn.data.ServersListPreferences) {
        settingsManager.setServersListPreferences(state)
    }

    private val _isSortByPing = MutableStateFlow(settingsManager.isSortServersByPing())
    val isSortByPing: StateFlow<Boolean> = _isSortByPing.asStateFlow()

    fun toggleSortByPing() {
        _isSortByPing.value = !_isSortByPing.value
        settingsManager.setSortServersByPing(_isSortByPing.value)
    }

    private val _dnsProvider = MutableStateFlow(settingsManager.getDnsProvider())
    val dnsProvider: StateFlow<String> = _dnsProvider.asStateFlow()

    private val _xhttpMode = MutableStateFlow(settingsManager.getXhttpMode())
    val xhttpMode: StateFlow<String> = _xhttpMode.asStateFlow()

    val autoUpdateInterval = settingsManager.autoUpdateInterval

    private val _isBlockIpv6 = MutableStateFlow(settingsManager.isBlockIpv6())
    val isBlockIpv6: StateFlow<Boolean> = _isBlockIpv6.asStateFlow()

    val isBlockQuic: StateFlow<Boolean> = settingsManager.isBlockQuicFlow
    val isAdBlocker: StateFlow<Boolean> = settingsManager.isAdBlockerFlow
    val adFilterState = adFilters.state
    val adBlockAllowlist = settingsManager.adBlockAllowlist
    init {
        viewModelScope.launch(Dispatchers.IO) { if (settingsManager.isAdBlocker()) adFilters.prepareMatcher() }
    }
    fun updateAdFilters() {
        if (adFilters.state.value.updating) return
        viewModelScope.launch {
            if (adFilters.refresh() && isConnected.value && isAdBlocker.value) _reconnectEvent.emit(Unit)
        }
    }
    fun setAdBlockAllowlist(domains: List<String>) {
        settingsManager.setAdBlockAllowlist(domains)
        viewModelScope.launch(Dispatchers.IO) {
            adFilters.prepareMatcher()
            if (isConnected.value && isAdBlocker.value) _reconnectEvent.emit(Unit)
        }
    }
    val isFakeDns: StateFlow<Boolean> = settingsManager.isFakeDnsFlow
    val isBypassAi: StateFlow<Boolean> = settingsManager.isBypassAiFlow
    val aiRoutingMode: StateFlow<String> = settingsManager.aiRoutingModeFlow
    val aiDnsProvider: StateFlow<String> = settingsManager.aiDnsProviderFlow
    val isAiTlsFragment: StateFlow<Boolean> = settingsManager.aiTlsFragmentFlow
    val isAiDnsAutoSwitch: StateFlow<Boolean> = settingsManager.aiDnsAutoSwitchFlow
    fun setAiDnsAutoSwitch(enabled: Boolean) { settingsManager.setAiDnsAutoSwitchEnabled(enabled) }
    val aiDnsSelection = aiDnsAutoSelector.state
    private var aiDnsSelectionJob: Job? = null
    private var aiSettingsRevision = 0

    fun startAiDnsSelection() {
        if (torSettings.value.enabled || !isBypassAi.value) return
        val mode = aiRoutingMode.value
        if (mode !in setOf("dns_ai", "dns_vpn") || aiDnsSelectionJob?.isActive == true) return
        val revision = aiSettingsRevision
        aiDnsSelectionJob = viewModelScope.launch {
            val viaVpn = mode == "dns_vpn"
            fun connectedRoute() = vpnStatusManager.connectedServerProfile
                ?.takeIf { isConnected.value && it.id == vpnStatusManager.connectedServerId }
                ?.let { node ->
                    com.danieldk.splatevpn.data.AiDnsVpnRoute.capture(
                        node, settingsManager, serverRepository.requiresTlsFragment(node.id)
                    )
                }
            val session = vpnStatusManager.sessionToken
            val route = if (viaVpn) connectedRoute() else null
            aiDnsAutoSelector.run(viaVpn = viaVpn, vpnRoute = route) { choice ->
                if (revision != aiSettingsRevision || !isBypassAi.value || aiRoutingMode.value != mode || torSettings.value.enabled ||
                    viaVpn && (session != vpnStatusManager.sessionToken || connectedRoute() != route)) false
                else {
                    settingsManager.setAiSmartDnsChoice(choice)
                    if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
                    true
                }
            }
        }
    }

    fun cancelAiDnsSelection() { aiDnsSelectionJob?.cancel() }
    fun applyAiDnsChoice(choice: com.danieldk.splatevpn.data.AiDnsChoice) {
        onManualAiSettingsChange()
        settingsManager.setAiSmartDnsChoice(choice)
        if (isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }
    private fun onManualAiSettingsChange() {
        aiSettingsRevision++
        cancelAiDnsSelection()
    }

    val pingMode: StateFlow<String> = settingsManager.pingModeFlow
    val pingConcurrency: StateFlow<Int> = settingsManager.pingConcurrencyFlow

    fun setPingMode(mode: String) {
        if (settingsManager.getPingMode() != mode) pingChecksJob?.cancel()
        settingsManager.setPingMode(mode)
    }

    fun setPingConcurrency(concurrency: Int) {
        settingsManager.setPingConcurrency(concurrency)
    }

    private val _isRouteOnlySniffing = MutableStateFlow(settingsManager.isRouteOnlySniffing())
    val isRouteOnlySniffing: StateFlow<Boolean> = _isRouteOnlySniffing.asStateFlow()

    internal var entryConnectionAttempted = false
    val autoConnectOnOpen = settingsManager.autoConnectOnOpenFlow
    fun setAutoConnectOnOpen(enabled: Boolean) = settingsManager.setAutoConnectOnOpen(enabled)
    val isAutoConnectOnBoot: StateFlow<Boolean> = settingsManager.isAutoConnectOnBootFlow

    fun setAutoConnectOnBoot(enabled: Boolean) {
        settingsManager.setAutoConnectOnBoot(enabled)
    }

    init {
        viewModelScope.launch {
            uiMode.collect { mode ->
                if (_selectedTab.value !in com.danieldk.splatevpn.ui.screens.visibleAppTabs(mode)) {
                    _selectedTab.value = com.danieldk.splatevpn.ui.screens.AppTab.HOME
                }
            }
        }
        viewModelScope.launch {
            deviceTransferManager.applied.collect {
                profileStore.reload()
                _perAppPackages.value = settingsManager.getPerAppPackages()
                _dnsProvider.value = settingsManager.getDnsProvider()
                _xhttpMode.value = settingsManager.getXhttpMode()
                _isBlockIpv6.value = settingsManager.isBlockIpv6()
                _isRouteOnlySniffing.value = settingsManager.isRouteOnlySniffing()
            }
        }
        viewModelScope.launch {
            settingsManager.networkPreferences.collect {
                _perAppPackages.value = settingsManager.getPerAppPackages()
                _dnsProvider.value = settingsManager.getDnsProvider()
                _xhttpMode.value = settingsManager.getXhttpMode()
                _isBlockIpv6.value = settingsManager.isBlockIpv6()
                _isRouteOnlySniffing.value = settingsManager.isRouteOnlySniffing()
            }
        }
        viewModelScope.launch {
            try {
                // Подготавливаем базу данных и встроенные подписки при первом запуске.
                // При повторных запусках этот метод завершается мгновенно (в кеше), не задерживая UI.
                serverRepository.initDefaultServers()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.e("MainViewModel", "Startup data preparation failed", error)
            } finally {
                _isStartupLoading.value = false
                viewModelScope.launch(Dispatchers.IO) {
                    com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.notifyIfNeeded(context, settingsManager)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsManager.appRouting.collect { selection ->
                val region = com.danieldk.splatevpn.data.RoutingRegion.fromId(settingsManager.getRoutingRegion())
                val missing = com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(
                    region = region,
                    installedPackages = com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.installedPackageNames(context),
                    selection = selection
                )
                if (missing.isEmpty()) {
                    com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.resetSessionThrottle()
                    com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.cancel(context)
                }
            }
        }
        checkForUpdates()
    }

    val appTheme: StateFlow<String> = settingsManager.appThemeFlow
    val appLanguage: StateFlow<String> = settingsManager.appLanguageFlow

    fun refreshIpLocation() {
        viewModelScope.launch {
            vpnStatusManager.fetchCurrentIpDetails()
            val profile = vpnStatusManager.connectedServerProfile
            val code = vpnStatusManager.exitCountryCode.value
            if (profile != null &&
                vpnStatusManager.connectedServerId == profile.id &&
                profile.id != "splate-tor" &&
                code != null
            ) {
                serverRepository.recordObservedExitCountry(profile, code)
            }
        }
    }

    private var selectServerJob: Job? = null

    val disabledServerIds = settingsManager.disabledServerIds
    val favoriteServerIds = settingsManager.favoriteServerIds
    fun toggleFavoriteServer(id: String) = settingsManager.toggleFavoriteServer(id)
    fun setPersonalFolderEnabled(enabled: Boolean) {
        settingsManager.setPersonalFolderEnabled(enabled)
        settingsManager.invalidateServerSelection()
        if (!enabled) stopVpnIfServerAffected(com.danieldk.splatevpn.data.QuickServerSelection::isPersonal)
    }

    internal fun setServerEnabled(id: String, enabled: Boolean) {
        settingsManager.setServersEnabled(setOf(id), enabled)
        settingsManager.invalidateServerSelection()
        if (!enabled) stopVpnIfServerAffected { it.id == id }
    }

    private fun stopVpnIfServerAffected(affected: (ServerNode) -> Boolean) {
        val connected = vpnStatusManager.connectedServerProfile
        val activeNode = connected ?: selectedServer.value
        if (!torSettings.value.enabled && activeNode?.let(affected) == true &&
            vpnStatusManager.state.value !in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)) {
            context.startService(android.content.Intent(context, com.danieldk.splatevpn.vpn.SplateVpnService::class.java).setAction("STOP"))
        }
    }
    fun isPersonalFolderEnabled(disabled: Set<String>) = settingsManager.isPersonalFolderEnabled(disabled)

    fun isNodeEnabled(node: ServerNode, disabled: Set<String> = disabledServerIds.value, now: Long = System.currentTimeMillis()) =
        settingsManager.isServerEnabled(node, disabled, now)

    fun selectServer(id: String) {
        quickPreferenceSelectionJob?.cancel()
        manualSelectionJob?.cancel()
        if (allServers.value.firstOrNull { it.id == id }?.let { settingsManager.isServerEnabled(it) } != true) return
        val currentId = selectedServer.value?.id
        android.util.Log.d("MainViewModel", "selectServer: requested id=$id, currentId=$currentId")
        if (currentId == id && !torSettings.value.enabled) {
            // If auto-select was active, explicit click on the current node locks it in and disables auto-balancer
            if (isAutoSelect.value) {
                setAutoSelect(false)
            }
            android.util.Log.d("MainViewModel", "selectServer: server $id is already selected, locked selection")
            return
        }

        // Disable auto-select when user explicitly chooses a server
        if (isAutoSelect.value) {
            setAutoSelect(false)
        }

        selectServerJob?.cancel()
        selectServerJob = viewModelScope.launch {
            selectVpnServer(id).onFailure { android.util.Log.w("MainViewModel", "Server selection failed: ${it.javaClass.simpleName}") }
        }
    }

    fun updateServer(server: ServerNode, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { serverRepository.updateServer(server) }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            onResult(result)
            if (result.isSuccess && selectedServer.value?.id == server.id && isConnected.value) {
                _reconnectEvent.emit(Unit)
            }
        }
    }

    fun setAppTheme(theme: String) {
        settingsManager.setAppTheme(theme)
    }

    fun setAppLanguage(lang: String) {
        settingsManager.setAppLanguage(lang)
        com.danieldk.splatevpn.data.AppDisguiseManager.syncStealthSurfaces(
            context = context,
            stealthNotification = notificationPreferences.value.stealthNotification
        )
    }

    fun deleteServer(id: String) {
        deleteServers(listOf(id))
    }

    fun restoreServer(server: ServerNode, select: Boolean = false) {
        viewModelScope.launch {
            serverRepository.restoreServer(server, select = select)
            settingsManager.invalidateServerSelection()
        }
    }

    fun deleteServers(ids: Collection<String>, onResult: (Int) -> Unit = {}) {
        val targets = ids.asSequence().filter { it.isNotBlank() }.distinct().toList()
        if (targets.isEmpty()) {
            onResult(0)
            return
        }
        viewModelScope.launch {
            val idsToDelete = targets.toHashSet()
            stopVpnIfServerAffected { it.id in idsToDelete }
            val deleted = serverRepository.deleteServers(targets)
            settingsManager.setServersEnabled(idsToDelete, enabled = true)
            settingsManager.invalidateServerSelection()
            onResult(deleted)
        }
    }

    fun addServerFromLink(link: String, onResult: (Boolean) -> Unit) {
        addServersFromLinks(link) { count -> onResult(count > 0) }
    }

    fun addServersFromLinks(links: String, onImportError: ((String) -> Unit)? = null, onResult: (Int) -> Unit) {
        viewModelScope.launch {
            try {
                val trimmed = links.trim()
                if (com.danieldk.splatevpn.data.LinkParser.normalizeSubscriptionUrl(trimmed) != null ||
                    com.danieldk.splatevpn.data.LinkParser.isEncryptedSubscriptionLink(trimmed)
                ) {
                    val res = subscriptionController.localizedSubscriptionResult(serverRepository.importSubscription(trimmed, null))
                    res.exceptionOrNull()?.let { failure ->
                        if (onImportError != null) onImportError(failure.localizedMessage.orEmpty())
                        else {
                            android.widget.Toast.makeText(context, failure.localizedMessage.orEmpty(), android.widget.Toast.LENGTH_LONG).show()
                            onResult(0)
                        }
                        return@launch
                    }
                    onResult(res.getOrDefault(0))
                } else {
                    val count = serverRepository.addServersFromLinks(
                        com.danieldk.splatevpn.data.LinkParser.unwrapImportLink(trimmed) ?: links
                    )
                    onResult(count)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = context.getString(when {
                    e is com.danieldk.splatevpn.data.AmneziaApiKeyUnsupportedException ->
                        com.danieldk.splatevpn.R.string.profile_import_amnezia_api_key_unsupported
                    e.message?.contains("REALITY") == true ->
                        com.danieldk.splatevpn.R.string.profile_import_invalid_reality_key
                    else -> com.danieldk.splatevpn.R.string.profile_import_invalid
                })
                if (onImportError != null) onImportError(message)
                else {
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                    onResult(0)
                }
            }
        }
    }

    fun canSendSubscriptionHwid(url: String): Boolean = subscriptionController.canSendSubscriptionHwid(url)
    fun isSubscriptionHwidEnabled(url: String): Boolean = subscriptionController.isSubscriptionHwidEnabled(url)
    fun setSubscriptionHwidEnabled(url: String, enabled: Boolean) = subscriptionController.setSubscriptionHwidEnabled(url, enabled)
    suspend fun loadSubscriptionDeviceDefaults(url: String): com.danieldk.splatevpn.data.SubscriptionDeviceDefaults? =
        subscriptionController.loadSubscriptionDeviceDefaults(url)
    fun getSubscriptionDeviceProfile(url: String): com.danieldk.splatevpn.data.SubscriptionDeviceProfile =
        subscriptionController.getSubscriptionDeviceProfile(url)
    fun setSubscriptionDeviceProfile(url: String, profile: com.danieldk.splatevpn.data.SubscriptionDeviceProfile) =
        subscriptionController.setSubscriptionDeviceProfile(url, profile)

    fun getSubscriptionUserAgent(url: String) = subscriptionController.getSubscriptionUserAgent(url)
    fun getLastResolvedSubscriptionUserAgent(url: String) = subscriptionController.getLastResolvedSubscriptionUserAgent(url)
    fun setSubscriptionUserAgent(url: String, agent: com.danieldk.splatevpn.data.SubscriptionUserAgent) =
        subscriptionController.setSubscriptionUserAgent(url, agent)

    fun importSubscription(
        url: String,
        title: String? = null,
        hwid: Boolean? = null,
        hwidProfile: com.danieldk.splatevpn.data.SubscriptionDeviceProfile? = null,
        userAgent: com.danieldk.splatevpn.data.SubscriptionUserAgent? = null,
        onResult: (Result<Int>) -> Unit
    ) = subscriptionController.importSubscription(url, title, hwid, hwidProfile, userAgent, onResult)

    val updatingSubscriptionIds get() = subscriptionController.updatingSubscriptionIds

    fun updateSubscription(subId: String, onResult: (Result<Int>) -> Unit) =
        subscriptionController.updateSubscription(subId, onResult)

    fun deleteSubscription(subId: String) = subscriptionController.deleteSubscription(subId)

    internal fun deleteServerFolders(subIds: Set<String>, personal: Boolean) =
        subscriptionController.deleteServerFolders(subIds, personal)

    fun toggleSubscriptionEnabled(subId: String, enabled: Boolean) =
        subscriptionController.toggleSubscriptionEnabled(subId, enabled)

    internal fun setServerFoldersEnabled(subIds: Set<String>, personal: Boolean, enabled: Boolean) =
        subscriptionController.setServerFoldersEnabled(subIds, personal, enabled)

    fun setRuListMode(mode: com.danieldk.splatevpn.data.RuSubscriptionListMode) =
        subscriptionController.setRuListMode(mode)

    fun toggleSubscriptionAutoUpdate(subId: String, autoUpdate: Boolean) =
        subscriptionController.toggleSubscriptionAutoUpdate(subId, autoUpdate)

    fun editSubscription(subId: String, name: String, url: String, backup: String? = null, onResult: (Result<Unit>) -> Unit) =
        subscriptionController.editSubscription(subId, name, url, backup, onResult)

    fun setSubscriptionRetention(id: String, enabled: Boolean, callback: (Result<Unit>) -> Unit) =
        subscriptionController.setSubscriptionRetention(id, enabled, callback)

    fun purgeRetainedNodes(id: String, callback: (Result<Int>) -> Unit) =
        subscriptionController.purgeRetainedNodes(id, callback)

    fun setSubscriptionRulesEnabled(id: String, enabled: Boolean, expectedRulesJson: String?, callback: (Result<Unit>) -> Unit) =
        subscriptionController.setSubscriptionRulesEnabled(id, enabled, expectedRulesJson, callback)

    fun updateAllSubscriptions(onResult: (com.danieldk.splatevpn.data.SubscriptionUpdateReport) -> Unit) =
        subscriptionController.updateAllSubscriptions(onResult)

    val restoringPresetSubscriptions get() = subscriptionController.restoringPresetSubscriptions

    fun restorePresetSubscriptions(onResult: (Result<Int>) -> Unit) =
        subscriptionController.restorePresetSubscriptions(onResult)

    fun autoSelectFastestServer(enableAutoBalancer: Boolean = false, onResult: (ServerNode?) -> Unit = {}) =
        serverSelectionController.autoSelectFastestServer(enableAutoBalancer, onResult)

    fun toggleAutoSelectServer(onResult: (ServerNode?) -> Unit = {}) =
        serverSelectionController.toggleAutoSelectServer(onResult)

    fun setAutoSelect(enabled: Boolean) =
        serverSelectionController.setAutoSelect(enabled)

    val dnsRecovery = settingsManager.dnsRecovery
    val temporaryDnsProvider = vpnStatusManager.temporaryDnsProvider.asStateFlow()
    fun setDnsRecovery(enabled: Boolean) {
        settingsManager.setDnsRecoveryEnabled(enabled)
        if (!enabled && temporaryDnsProvider.value != null && isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setDnsProvider(provider: String) {
        settingsManager.setDnsProvider(provider)
        _dnsProvider.value = provider
        if (isConnected.value) {
            viewModelScope.launch {
                _reconnectEvent.emit(Unit)
            }
        }
    }

    fun setXhttpMode(mode: String) {
        settingsManager.setXhttpMode(mode)
        _xhttpMode.value = mode
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setAutoUpdateInterval(interval: String) {
        settingsManager.setAutoUpdateInterval(interval)
    }

    fun setBlockIpv6(block: Boolean) {
        settingsManager.setBlockIpv6(block)
        _isBlockIpv6.value = block
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setAdBlocker(enabled: Boolean) {
        settingsManager.setAdBlocker(enabled)
        if (enabled) viewModelScope.launch(Dispatchers.IO) { adFilters.prepareMatcher() }
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setBlockQuic(block: Boolean) {
        settingsManager.setBlockQuic(block)
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setFakeDns(enabled: Boolean) {
        settingsManager.setFakeDns(enabled)
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setRouteOnlySniffing(routeOnly: Boolean) {
        settingsManager.setRouteOnlySniffing(routeOnly)
        _isRouteOnlySniffing.value = routeOnly
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun cancelPingChecks() = serverSelectionController.cancelPingChecks()

    fun testAllPings(onFinished: (ServerPingSummary) -> Unit = {}) =
        serverSelectionController.testAllPings(onFinished)

    fun testSubscriptionPings(subId: String, onFinished: (ServerPingSummary) -> Unit = {}) =
        serverSelectionController.testSubscriptionPings(subId, onFinished)

    fun testServersPing(servers: List<ServerNode>, onFinished: (ServerPingSummary) -> Unit = {}) =
        serverSelectionController.testServersPing(servers, onFinished)

    fun testFoldersPing(folders: List<Pair<String, List<ServerNode>>>, onFinished: (ServerPingSummary) -> Unit = {}) =
        serverSelectionController.testFoldersPing(folders, onFinished)

    fun testServerPing(server: ServerNode, onResult: (Long) -> Unit) =
        serverSelectionController.testServerPing(server, onResult)

    fun testServerRealDelay(server: ServerNode, onResult: (Long) -> Unit) =
        serverSelectionController.testServerRealDelay(server, onResult)

    fun testAllRealDelays(onComplete: () -> Unit = {}) {
        if (_isPinging.value) return
        pingChecksJob = viewModelScope.launch {
            if (_isPinging.value) return@launch
            _isPinging.value = true
            _pingProgress.value = 0f
            try {
                withIgareckPing(Unit) {
                    com.danieldk.splatevpn.vpn.SplateVpnService.clearDeadServers()
                    serverRepository.testAllRealDelays(serverSelectionController::updatePingProgress)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appLogManager.w("Ping", "Bulk real-delay error: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                _pingProgress.value = null
                _isPinging.value = false
            }
            onComplete()
        }
    }

    internal suspend fun <T> withIgareckPing(fallback: T, target: ServerNode? = null, probe: suspend () -> T): T =
        withChecksPolicy(fallback) {
            if (chainProxyConfig.value.mode == ChainProxyMode.IGARECK &&
                (target == null || ChainProxyConfig.supportsChainingAsTarget(target))
            ) {
                try {
                    val selected = target ?: serverRepository.getActiveServerSync()
                    igareck.prepare(selected, allowTuning = {
                        val state = vpnStatusManager.state.value
                        state == com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED || state == com.danieldk.splatevpn.vpn.VpnState.FAILED
                    }) { _igareckFeedback.value = it }
                    _igareckFeedback.value = null
                } catch (error: IgareckPreparationException) {
                    _igareckFeedback.value = error.message
                    val resources = com.danieldk.splatevpn.ui.theme.localizedResources(context,
                        com.danieldk.splatevpn.ui.theme.appLocale(settingsManager.appLanguageFlow.value, java.util.Locale.getDefault()))
                    android.widget.Toast.makeText(context,
                        com.danieldk.splatevpn.data.ConnectionStatusText.localize(error.message, resources),
                        android.widget.Toast.LENGTH_LONG).show()
                    return@withChecksPolicy fallback
                } catch (error: CancellationException) {
                    _igareckFeedback.value = null
                    throw error
                }
            }
            probe()
        }
    fun setRoutingMode(mode: String) {
        settingsManager.setRoutingMode(mode)
        if (isConnected.value) {
            viewModelScope.launch {
                _reconnectEvent.emit(Unit)
            }
        }
    }

    fun setBypassAi(enabled: Boolean) {
        onManualAiSettingsChange()
        settingsManager.setBypassAi(enabled)
        if (isConnected.value) {
            viewModelScope.launch {
                _reconnectEvent.emit(Unit)
            }
        }
    }

    fun setAiRoutingMode(mode: String) {
        onManualAiSettingsChange()
        settingsManager.setAiRoutingMode(mode)
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setAiDnsProvider(provider: String) {
        onManualAiSettingsChange()
        settingsManager.setAiDnsProvider(provider)
        if (isConnected.value && isBypassAi.value && aiRoutingMode.value != "vpn") {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setAiTlsFragment(enabled: Boolean) {
        onManualAiSettingsChange()
        settingsManager.setAiTlsFragmentEnabled(enabled)
        if (isConnected.value && isBypassAi.value && aiRoutingMode.value != "vpn") {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun setGlobalAppProxy(global: Boolean) {
        settingsManager.setGlobalAppProxy(global)
        if (isConnected.value) {
            viewModelScope.launch {
                _reconnectEvent.emit(Unit)
            }
        }
    }

    internal fun applyAppRouting(selection: com.danieldk.splatevpn.data.AppRoutingSelection) {
        val previous = appRouting.value
        val reconnect = previous.mode != selection.mode || previous.packages() != selection.packages()
        settingsManager.setAppRouting(selection)
        _perAppPackages.value = settingsManager.getPerAppPackages()
        if (reconnect && isConnected.value) viewModelScope.launch { _reconnectEvent.emit(Unit) }
    }

    fun toggleAppPackage(pkg: String) {
        val current = _perAppPackages.value.toMutableSet()
        if (current.contains(pkg)) {
            current.remove(pkg)
        } else {
            current.add(pkg)
        }
        _perAppPackages.value = current
        settingsManager.setPerAppPackages(current)
        if (isConnected.value && !isGlobalAppProxy.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun selectAllApps(packages: List<String>) {
        val current = _perAppPackages.value.toMutableSet()
        current.addAll(packages)
        _perAppPackages.value = current
        settingsManager.setPerAppPackages(current)
        if (isConnected.value && !isGlobalAppProxy.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun deselectAllApps() {
        val empty = emptySet<String>()
        _perAppPackages.value = empty
        settingsManager.setPerAppPackages(empty)
        if (isConnected.value && !isGlobalAppProxy.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun resetDefaultServers() {
        viewModelScope.launch {
            serverRepository.resetToDefault()
        }
    }

    fun clearLogs() {
        appLogManager.clear()
    }

    suspend fun getDiagnosticReport(): String {
        val connected = isConnected.value
        val isTor = if (connected) vpnStatusManager.connectedServerId == "splate-tor" else torSettings.value.enabled
        val servers = serverRepository.allServers.first()
        val server = if (connected) servers.find { it.id == vpnStatusManager.connectedServerId } else serverRepository.getActiveServerSync()
        return appLogManager.generateDiagnosticReport(
            activeServerProtocol = if (isTor) "Tor" else server?.let { "${it.protocol}/${it.network}" },
            routingMode = if (isTor) "global" else routingMode.value,
            dnsProvider = if (isTor) "Tor DNSPort" else dnsProvider.value,
            aiDns = when {
                isTor -> "Tor DNSPort"
                !settingsManager.isBypassAi() -> "off"
                settingsManager.getAiRoutingMode() == "vpn" -> "VPN"
                else -> "${settingsManager.getAiDnsProvider()} (${settingsManager.getAiRoutingMode()})"
            },
            vpnConnected = connected,
            privateValues = servers.flatMap { listOf(it.name, it.address, it.uuid, it.publicKey, it.shortId, it.rawLink) }
        )
    }

    fun syncDisconnectedState() {
        vpnStatusManager.setState(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED)
    }

    fun addCustomRoute(domain: String, outboundTag: String) {
        settingsManager.setCustomRoute(domain, outboundTag)
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun removeCustomRoute(domain: String) {
        settingsManager.removeCustomRoute(domain)
        if (isConnected.value) {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    fun requestOpenUpdateDialog() {
        _openUpdateDialogRequested.value = true
        if (_updateInfo.value == null) {
            checkForUpdates()
        }
    }

    fun consumeOpenUpdateDialogRequest() {
        _openUpdateDialogRequested.value = false
    }

    fun checkForUpdates() {
        viewModelScope.launch {
            if (_isCheckingUpdate.value) return@launch
            _isCheckingUpdate.value = true
            lastUpdateCheckAtMs = System.currentTimeMillis()
            try {
                val result = updateManager.checkUpdate()
                lastUpdateCheckAtMs = System.currentTimeMillis()
                _updateCheckResult.value = result
                when (result) {
                    is UpdateCheckResult.Available -> {
                        _updateInfo.value = result.info
                        val stealth = settingsManager.getNotificationPreferences().stealthNotification
                        com.danieldk.splatevpn.data.AppUpdateNotifier.notifyIfNew(
                            context = context,
                            info = result.info,
                            stealthNotification = stealth
                        )
                    }
                    UpdateCheckResult.UpToDate -> {
                        _updateInfo.value = null
                        _openUpdateDialogRequested.value = false
                    }
                    UpdateCheckResult.Failed, UpdateCheckResult.WifiRequired -> {
                        if (_updateInfo.value == null) {
                            _openUpdateDialogRequested.value = false
                        }
                    }
                }
            } finally {
                _isCheckingUpdate.value = false
            }
        }
    }

    /** Starts background download + auto-prompts install when done. */
    fun openUpdateRelease(info: UpdateInfo) = updateManager.openReleasePage(info)

    fun startUpdateDownload() {
        val info = _updateInfo.value ?: return
        updateManager.startDownload(info)
    }

    /** Opens the system PackageInstaller for an already-downloaded APK. */
    fun installDownloadedUpdate() {
        val state = updateManager.downloadState.value
        if (state is UpdateDownloadState.Completed) {
            startUpdateDownload()
        }
    }

    /** Cancels any active download. */
    fun cancelUpdateDownload() {
        updateManager.cancelDownload()
    }

    @Volatile internal var pendingAutoSelectWhenOnline = false
    private var onlineAutoSelectJob: Job? = null
    private val viewModelNetworkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
            if (!pendingAutoSelectWhenOnline) return
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            ) {
                if (onlineAutoSelectJob?.isActive == true) return
                onlineAutoSelectJob = viewModelScope.launch {
                    delay(700L)
                    if (!pendingAutoSelectWhenOnline || !com.danieldk.splatevpn.data.NetworkAccessPolicy.hasPhysicalInternet(context)) return@launch
                    pendingAutoSelectWhenOnline = false
                    val state = vpnStatusManager.state.value
                    if (!torSettings.value.enabled &&
                        state in setOf(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED, com.danieldk.splatevpn.vpn.VpnState.FAILED)
                    ) {
                        autoSelectFastestServer(enableAutoBalancer = isAutoSelect.value)
                    }
                }
            }
        }
    }

    init {
        runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            val req = android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm?.registerNetworkCallback(req, viewModelNetworkCallback)
        }
        viewModelScope.launch {
            var wasActive = false
            vpnState.collect { state ->
                val idle = isConnectionIdle(state)
                if (!idle) {
                    wasActive = true
                } else if (wasActive) {
                    wasActive = false
                    val requested = requestedServerBrowserMode.value
                    if (requested != null && requested != activeConnectionMode.value) {
                        syncConnectionModeToBrowserTab(requested)
                    }
                }
            }
        }
    }

    internal fun dispatchVpnReload() {
        if (SplateVpnService.isServiceActive) {
            runCatching {
                context.startService(Intent(context, SplateVpnService::class.java).setAction("RELOAD"))
            }.onFailure {
                viewModelScope.launch { _reconnectEvent.emit(Unit) }
            }
        } else {
            viewModelScope.launch { _reconnectEvent.emit(Unit) }
        }
    }

    internal fun showNoInternetForChecks(willAutoRetry: Boolean) {
        val text = if (willAutoRetry) {
            localizedMessage(
                ru = "Нет подключения к интернету. Поиск сервера запустится автоматически при появлении сети.",
                en = "No internet connection. Server search will start automatically when back online.",
                zh = "无网络连接。恢复联网后将自动开始搜索服务器。",
                fa = "اتصال اینترنت برقرار نیست. جستجوی سرور پس از اتصال به شبکه به‌طور خودکار آغاز می‌شود."
            )
        } else {
            localizedMessage(
                ru = "Нет подключения к интернету. Сохранённые пинги не изменены.",
                en = "No internet connection. Saved pings were kept.",
                zh = "无网络连接。已保留保存的延迟结果。",
                fa = "اتصال اینترنت برقرار نیست. پینگ‌های ذخیره‌شده حفظ شدند."
            )
        }
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Clears update info (e.g., after dismissing the banner). */
    fun dismissUpdate() {
        _updateInfo.value = null
        updateManager.resetDownloadState()
    }

    override fun onCleared() {
        runCatching {
            context.getSystemService(android.net.ConnectivityManager::class.java)
                ?.unregisterNetworkCallback(viewModelNetworkCallback)
        }
        super.onCleared()
    }
}
