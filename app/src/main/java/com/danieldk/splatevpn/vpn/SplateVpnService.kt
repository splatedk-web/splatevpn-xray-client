package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.withSessionPing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import kotlinx.coroutines.flow.collectLatest
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.IGARECK_ACTIVATION_PENDING
import com.danieldk.splatevpn.data.IGARECK_WIFI_REQUIRED
import com.danieldk.splatevpn.data.IGARECK_DEBUGGING_OFF
import com.danieldk.splatevpn.data.IGARECK_START_FAILED
import com.danieldk.splatevpn.data.IGARECK_TUNING
import com.danieldk.splatevpn.data.IgareckController
import com.danieldk.splatevpn.data.IgareckPreparationException
import com.danieldk.splatevpn.data.IgareckRuntime
import androidx.core.app.NotificationCompat
import android.app.PendingIntent
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.ServerRepository
import com.danieldk.splatevpn.data.probeConfiguration
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.usesUdpTransport
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import com.danieldk.splatevpn.data.AiDnsAutoSelector
import com.danieldk.splatevpn.data.AiDnsChoice
import com.danieldk.splatevpn.data.AiDnsMonitorConfig
import com.danieldk.splatevpn.data.monitorAiDns
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.MultiEgressConfig
import com.danieldk.splatevpn.data.currentNetworkFingerprint
import com.danieldk.splatevpn.data.forConnection
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class SplateVpnService : VpnService() {

    @Inject lateinit var trafficDetails: com.danieldk.splatevpn.data.TrafficDetails
    @Inject lateinit var trafficHistory: com.danieldk.splatevpn.data.TrafficHistory

    companion object {
        internal const val ACTION_START_ON_BOOT = "com.danieldk.splatevpn.action.START_ON_BOOT"
        internal val vpnMutex = Mutex()
        @Volatile
        var isServiceActive: Boolean = false
            private set
        @Volatile
        var isServiceRunning: Boolean = false
            private set
        private val quarantine = ServerQuarantineTracker()

        internal var deadServerClock: () -> Long
            get() = quarantine.deadServerClock
            set(value) { quarantine.deadServerClock = value }

        val deadServerIds: Set<String>
            get() = quarantine.deadServerIds

        fun markDeadServer(serverId: String) = quarantine.markDeadServer(serverId)

        var lastAutoSwitchTimestamp: Long
            get() = quarantine.lastAutoSwitchTimestamp
            internal set(value) { quarantine.lastAutoSwitchTimestamp = value }

        val consecutiveAutoSwitchCount: Int
            get() = quarantine.consecutiveAutoSwitchCount

        fun canAutoSwitch(
            isDeadNode: Boolean,
            optimizeCooldownMs: Long = ServerQuarantineTracker.OPTIMIZE_COOLDOWN_MS
        ): Boolean = quarantine.canAutoSwitch(isDeadNode, optimizeCooldownMs)

        fun recordAutoSwitch() = quarantine.recordAutoSwitch()

        fun resetAutoSwitchLimits() = quarantine.resetAutoSwitchLimits()

        fun clearDeadServers() = quarantine.clearDeadServers()

        fun unmarkDeadServer(serverId: String) = quarantine.unmarkDeadServer(serverId)
    }

    @Inject
    lateinit var xrayCoreManager: XrayCoreManager

    @Inject
    lateinit var xrayConfigGenerator: XrayConfigGenerator

    @Inject
    lateinit var serverRepository: ServerRepository

    @Inject
    lateinit var settingsManager: SettingsManager
    @Inject lateinit var temporaryRouting: com.danieldk.splatevpn.data.TemporaryRouting
    @Inject lateinit var networkBindings: com.danieldk.splatevpn.data.NetworkProfileBindings
    @Inject lateinit var adFilters: com.danieldk.splatevpn.data.AdFilterRepository

    @Inject
    lateinit var vpnStatusManager: VpnStatusManager

    @Inject
    lateinit var appLogManager: AppLogManager
    @Inject lateinit var speedtestManager: com.danieldk.splatevpn.data.SpeedtestManager
    @Inject lateinit var aiDnsAutoSelector: AiDnsAutoSelector
    @Inject lateinit var lanShareManager: LanShareManager
    @Inject lateinit var dnsHealthAdvisor: com.danieldk.splatevpn.data.DnsHealthAdvisor
    @Inject lateinit var tunnelHealthAdvisor: com.danieldk.splatevpn.data.TunnelHealthAdvisor
    @Inject lateinit var torRepository: com.danieldk.splatevpn.data.TorRepository
    @Inject lateinit var torRuntime: TorRuntime
    @Inject lateinit var torBridgeProbeRepository: com.danieldk.splatevpn.data.TorBridgeProbeRepository
    @Inject lateinit var liveConnectionTracker: LiveConnectionTracker
    @Inject lateinit var subscriptionDao: com.danieldk.splatevpn.data.SubscriptionDao
    @Inject lateinit var igareck: IgareckController
    @Inject lateinit var candidatePerformance: com.danieldk.splatevpn.data.CandidatePerformanceRepository
    @Inject lateinit var tvPreferences: com.danieldk.splatevpn.data.TvPreferences
    private var awgSocketProtection: AwgSocketProtection? = null
    @Volatile internal var usingTor = false
    @Volatile private var usingStandaloneAntiDpi = false
    @Volatile private var usingVpnOverTor = false
    @Volatile private var preparedVpnOverTor: com.danieldk.splatevpn.data.VpnOverTorConfig? = null
    @Volatile private var torNode: ServerNode? = null
    @Volatile private var antiDpiNode: ServerNode? = null
    @Volatile private var preparedLanAccess: LanAccess? = null
    @Volatile private var preparedLocalProxyAccess: LocalProxyCredentials? = null
    @Volatile private var preparedSocksPort: Int = SplateConstants.XRAY_SOCKS_PORT
    @Volatile private var preparedDnsProbePort: Int? = null
    @Volatile private var preparedDnsCheckCredentials: LocalProxyCredentials? = null
    @Volatile private var preparedAppIdentityAccess: AppIdentityAccess? = null
    @Volatile private var preparedAppIdentityResolver: SplateTunBridge.FlowIdentityResolver? = null
    @Volatile private var localProxyRuntimeToken: Long? = null
    private var preparedSubscriptionRules: SubscriptionRulesSnapshot? = null
    @Volatile private var appliedSubscriptionRules: SubscriptionRulesSnapshot? = null
    private var preparedAdvancedRules: List<com.google.gson.JsonObject> = emptyList()
    @Volatile private var appliedAdvancedRules: List<com.google.gson.JsonObject>? = null

    @Volatile private var vpnInterface: ParcelFileDescriptor? = null
    @Volatile private var tProxyService: SplateTunBridge? = null
    private data class TunConfiguration(
        val mtu: Int,
        val usingTor: Boolean,
        val dnsProvider: String,
        val plan: PerAppRoutingPlan
    )
    @Volatile private var activeTunConfiguration: TunConfiguration? = null
    private val flowResolverStopping = java.util.concurrent.atomic.AtomicBoolean(false)
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        Log.e("SplateVpn", "Uncaught background coroutine exception", throwable)
        runCatching {
            appLogManager.e("SplateVpn", "Фоновая ошибка службы: ${throwable.javaClass.simpleName}: ${throwable.message}", throwable)
        }
    }
    internal val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob() + serviceExceptionHandler)
    @Volatile private var startupJob: Job? = null
    private val torRecoveryBudget = CoreRestartBudget(maxRetries = 3)
    private var statsJob: Job? = null
    private val physicalNetworkProbe by lazy {
        VpnPhysicalNetworkProbe(
            context = this,
            settingsManager = settingsManager,
            scope = serviceScope,
            connectivityManagerProvider = { connectivityManager },
            currentNetworkProvider = { currentNetwork }
        )
    }
    private val balancerController by lazy { VpnBalancerController(this) }
    internal var latencyMonitorJob: Job? = null
    private var postConnectCheckJob: Job? = null
    private var postConnectIpJob: Job? = null
    private var postConnectDiagnosticJob: Job? = null
    internal val autoSwitchMutex = Mutex()
    private var autoSelectObserverJob: Job? = null
    private var aiDnsMonitorJob: Job? = null
    private var lanMonitorJob: Job? = null
    @Volatile private var lastLanAutoReloadAtMs: Long = 0L
    private var torMonitorJob: Job? = null
    private var torHealthJob: Job? = null
    internal var recoveryJob: Job? = null
    private var networkLostDebounceJob: Job? = null
    private var wifiPromotionJob: Job? = null
    private var wifiPromotionTarget: Network? = null
    internal val isStopping = java.util.concurrent.atomic.AtomicBoolean(false)
    private val isRestarting = java.util.concurrent.atomic.AtomicBoolean(false)
    private val networkHandoverInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    internal data class PhysicalNetworkState(val network: Network?, val generation: Long)
    private val underlyingNetworkLock = Any()
    internal val physicalNetworkFlow = MutableStateFlow(PhysicalNetworkState(null, 0))
    @Volatile private var igareckPreparedNetwork: Network? = null
    @Volatile internal var currentNetwork: Network? = null
        set(value) {
            val changed = synchronized(underlyingNetworkLock) {
                if (field == value) return@synchronized false
                field = value
                com.danieldk.splatevpn.data.NetworkAccessPolicy.setVpnUnderlyingNetwork(value)
                physicalNetworkFlow.value = PhysicalNetworkState(value, physicalNetworkFlow.value.generation + 1)
                true
            }
            if (changed && value != null) {
                LocalProxyAccess.notifyPhysicalNetworkChanged()
                serviceScope.launch(Dispatchers.IO) {
                    AmneziaWgRuntime.rebindAll()
                    IgareckRuntime.rootRefreshUplink(this@SplateVpnService)
                }
            }
        }

    private var networkTransitionMonitor: NetworkTransitionMonitor? = null
    internal val stallDetector = TunnelStallDetector()
    internal val insights get() = vpnStatusManager.insights
    private var preparedLinkKey = ""
    private var preparedDnsName = ""
    private var preparedRoutes = emptyList<EgressRoute>()
    private var routeWatch: Job? = null
    private var mtuWatch: Job? = null
    private var mtuGeneration = -1L
    private var mtuBackoff = MtuBackoff()
    private val egressSignals = kotlinx.coroutines.channels.Channel<String>(16)

    private fun tunnelMtu(): Int {
        if (!settingsManager.autoMtuEnabled() || usingTor) {
            mtuBackoff = MtuBackoff()
            return settingsManager.getMtu()
        }
        val network = requireNotNull(preparedPhysicalNetwork)
        if (mtuGeneration != network.generation) {
            mtuBackoff = MtuBackoff()
            mtuGeneration = network.generation
        }
        val uplink = if (Build.VERSION.SDK_INT >= 29) network.network?.let {
            getSystemService(ConnectivityManager::class.java)?.getLinkProperties(it)?.mtu
        } else null
        return minOf(mtuBackoff.limit, insights.history(preparedLinkKey).automaticMtu(uplink ?: 0, System.currentTimeMillis()))
    }

    private fun handlePacketError() {
        if (!settingsManager.autoMtuEnabled() || usingTor || isStopping.get() ||
            vpnStatusManager.state.value != VpnState.CONNECTED || appliedPhysicalNetwork != physicalNetworkFlow.value) return
        val mtu = activeTunConfiguration?.mtu ?: return
        if (mtuBackoff.onError(android.os.SystemClock.elapsedRealtime(), mtu)) {
            mtuWatch?.cancel()
            insights.note("Ошибки размера пакетов · MTU ↓", "Packet size errors · MTU ↓")
            requestRecoveryReload()
        }
    }

    private fun watchRoutes(current: () -> Boolean) {
        mtuWatch?.cancel()
        routeWatch?.cancel()
        val upstream = appliedPhysicalNetwork
        fun valid() = current() && upstream == physicalNetworkFlow.value
        if (usingTor) return
        val mtu = activeTunConfiguration?.mtu
        if (mtu != null && settingsManager.autoMtuEnabled()) {
            mtuWatch = serviceScope.launch(Dispatchers.IO) {
                val rx = vpnStatusManager.sessionRxBytes.value
                val tx = vpnStatusManager.sessionTxBytes.value
                var saved = false
                val start = android.os.SystemClock.elapsedRealtime()
                while (valid() && settingsManager.autoMtuEnabled()) {
                    delay(3000)
                    if (valid() && insights.payloadDrops.value >= 3 && canProbePhysicalNetwork() && !usingVpnOverTor) {
                        withContext(Dispatchers.Main.immediate) {
                            if (valid() && insights.payloadDrops.value >= 3 && mtuBackoff.onStall(
                                    android.os.SystemClock.elapsedRealtime(), mtu)) {
                                insights.payloadDrops.value = 0
                                insights.note("Малые ответы проходят, загрузка зависла · пробуем меньший MTU",
                                    "Small responses pass but downloads stall · trying lower MTU")
                                requestRecoveryReload()
                            }
                        }
                    }
                    if (saved || android.os.SystemClock.elapsedRealtime() - start < 30_000) continue
                    if (valid() && settingsManager.autoMtuEnabled() &&
                        vpnStatusManager.sessionRxBytes.value - rx >= 65536 &&
                        vpnStatusManager.sessionTxBytes.value > tx && vpnStatusManager.tunnelRttMsValue > 0) {
                        insights.update(mtu = mtu)
                        saved = true
                    }
                }
            }
        }
        val routes = preparedRoutes
        if (routes.isEmpty() || usingVpnOverTor) return
        while (egressSignals.tryReceive().isSuccess) Unit
        routeWatch = serviceScope.launch(Dispatchers.IO) {
            var cursor = 0
            val misses = mutableSetOf<String>()
            val trial = mutableSetOf<String>()
            var first = true
            while (isActive && valid()) {
                val wait = if (first && routes.any { it.candidates.isNotEmpty() }) 8000L else if (settingsManager.getBalancerPreferences().metric == com.danieldk.splatevpn.data.BalancerMetric.ECONOMY) 240_000L else 60_000L
                first = false
                val signal = withTimeoutOrNull(wait) { egressSignals.receive() }
                if (!valid() || !canProbePhysicalNetwork()) continue
                val due = routes.firstNotNullOfOrNull { r -> r.retry(multiEgressFailover)?.let { r to it } }
                val route = if (signal != null) routes.find { it.tag == signal } ?: continue
                    else due?.first ?: routes[cursor++ % routes.size]
                val retry = due?.takeIf { signal == null }?.second
                // Cold Auto has no service proof. Alternate qualification with monitoring the fallback.
                val candidate = if (signal == null && retry == null && route.candidates.isNotEmpty() &&
                    (route.selected == null || trial.add(route.slot))) {
                    route.candidates.firstOrNull { !multiEgressFailover.isFailedOver(route.key(it)) &&
                        serverRepository.qualityTracker.canProbe(it.id) }
                } else {
                    trial.remove(route.slot)
                    null
                }
                val node = retry ?: candidate ?: route.selected ?: continue
                val recovering = retry != null || candidate != null
                val affected = routes.filter { it.tag == route.tag && it.selected == node }
                try {
                    if (!valid() || !settingsManager.isServerEnabled(node, settingsManager.disabledServerIds.value, System.currentTimeMillis()) ||
                        subscriptionDao.getAllSubscriptionsSync().any { it.id == node.subId && !it.enabled }) continue
                    if (!valid()) continue
                    val goal = route.goal.takeIf { node == route.preferred || candidate != null }
                    val ok = if (route.app && candidate != null) {
                        val disabled = subscriptionDao.getAllSubscriptionsSync().filterNot { it.enabled }.map { it.id }.toSet()
                        val pool = route.candidates.filter {
                            it.subId !in disabled && settingsManager.isServerEnabled(it) &&
                                serverRepository.qualityTracker.canProbe(it.id) &&
                                !multiEgressFailover.isFailedOver(route.key(it))
                        }.take(if (settingsManager.getBalancerPreferences().metric ==
                                com.danieldk.splatevpn.data.BalancerMetric.ECONOMY) 1 else 3)
                        val results = serverRepository.verifyGroup(pool)
                        if (!valid()) continue
                        val network = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(this@SplateVpnService)
                        val config = settingsManager.probeConfiguration()
                        val now = System.currentTimeMillis()
                        pool.any { n -> (results[n.id] ?: -1) > 0 &&
                            serverRepository.verifiedDelays.value[n.id]?.readyForFailover(n, network, config, now) == true }
                    } else serverRepository.verifyEgress(node, goal)
                    if (!valid() || !canProbePhysicalNetwork()) continue
                    if (!recovering && ok) {
                        val rtt = serverRepository.verifiedDelays.value[node.id]?.delayMs
                        if (rtt != null) insights.exits.value = insights.exits.value.map {
                            if (it.tag == route.tag) it.copy(delay = rtt) else it
                        }
                        misses.remove(route.tag)
                        continue
                    }
                    if (!ok) {
                        if (!recovering && signal == null && misses.add(route.tag)) continue
                        if (!isPhysicalInternetAlive()) continue
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (!valid()) return@withContext
                        if (ok) multiEgressFailover.clearTag(route.key(node))
                        else if (recovering) multiEgressFailover.markFailed(route.key(node))
                        else affected.forEach { multiEgressFailover.markFailed(it.key(node)) }
                        if (!recovering || ok) {
                            val label = if (route.app) "App" else route.slot
                            if (ok) insights.note("$label · передача восстановлена", "$label · transfer recovered")
                            else insights.note("$label · сбой передачи", "$label · transfer failed")
                            requestRecoveryReload()
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Policy changes and unavailable probes are not evidence of a dead route.
                }
                delay(2000)
            }
        }
    }

    private val multiEgressFailover = MultiEgressFailoverTracker()
    @Volatile private var preparedStatsApiPort: Int? = null
    @Volatile internal var preparedHasMultiEgress: Boolean = false
    @Volatile private var lastNetworkHandoverReloadAtMs: Long = 0L
    @Volatile internal var screenWakeRequested: Boolean = false
    private val statsScreenWakeup = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val latencyScreenWakeup = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    internal val balancerWakeup = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var screenOnReceiver: android.content.BroadcastReceiver? = null
    private var packageInstallReceiver: com.danieldk.splatevpn.data.PackageInstallReceiver? = null

    internal fun isScreenInteractive(): Boolean = runCatching {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        pm?.isInteractive != false
    }.getOrDefault(true)

    internal fun isPowerSaveMode(): Boolean = runCatching {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
        pm?.isPowerSaveMode == true
    }.getOrDefault(false)

    internal fun currentBatteryPercent(): Int = runCatching {
        val bm = getSystemService(android.content.Context.BATTERY_SERVICE) as? android.os.BatteryManager
        bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
    }.getOrDefault(100)

    // Automatic requests share a single pending reload. Explicit commands still supersede startup.
    private var pendingRecovery: Job? = null
    private fun requestRecoveryReload() {
        if (isStopping.get() || !isServiceActive) return
        if (vpnStatusManager.state.value == VpnState.RECONNECTING) {
            pendingRecovery?.cancel()
            reloadVpn()
            return
        }
        pendingRecovery?.cancel()
        val session = vpnStatusManager.sessionToken
        val upstream = physicalNetworkFlow.value
        pendingRecovery = serviceScope.launch(Dispatchers.Main) {
            delay(150)
            startupJob?.join()
            if (isStopping.get() || !isServiceActive || session != vpnStatusManager.sessionToken ||
                upstream != physicalNetworkFlow.value || startupJob?.isActive == true) return@launch
            reloadVpn()
        }
    }

    @Volatile private var dnsReserve: DnsReserve? = null
    private var dnsRestoreJob: Job? = null
    private var preparedDnsReserve: DnsReserve? = null
    internal var preparedHasOtherRoutes = false

    private fun monitorDnsReturn() {
        dnsRestoreJob?.cancel()
        val reserve = dnsReserve ?: return
        val endpoint = com.danieldk.splatevpn.data.DnsProviderCatalog.encrypted.first { it.key == reserve.primary }
        val session = vpnStatusManager.sessionToken
        fun current() = !isStopping.get() && !usingTor && isServiceActive &&
            vpnStatusManager.state.value == VpnState.CONNECTED && vpnStatusManager.sessionToken == session &&
            dnsReserve == reserve && vpnStatusManager.connectedServerId == reserve.server &&
            physicalNetworkFlow.value.generation == reserve.generation &&
            settingsManager.getDnsProvider() == reserve.primary && settingsManager.isDnsRecoveryEnabled()
        dnsRestoreJob = serviceScope.launch {
            var pauseMs = 120_000L
            while (current()) {
                delay(pauseMs)
                pauseMs = (pauseMs * 2).coerceAtMost(600_000L)
                if (!current() || !canProbePhysicalNetwork() || speedtestManager.isRunning) continue
                if (!primaryDnsRecovered(endpoint, { current() && canProbePhysicalNetwork() },
                        check = tunnelHealthAdvisor::permittedDnsCheck)) continue
                autoSwitchMutex.withLock {
                    withContext(Dispatchers.Main.immediate) {
                        if (current() && canProbePhysicalNetwork()) {
                            dnsReserve = null
                            appLogManager.i("DNS", "Основной DNS снова отвечает, возвращаем ${reserve.primary}")
                            requestRecoveryReload()
                        }
                    }
                }
                return@launch
            }
        }
    }

    private suspend fun applyConfirmedDnsReserve(session: Long, node: String, upstream: PhysicalNetworkState) {
        withContext(Dispatchers.Main.immediate) {
            if (usingTor || usingVpnOverTor || !isServiceActive || isStopping.get() ||
                vpnStatusManager.state.value != VpnState.CONNECTED || vpnStatusManager.sessionToken != session ||
                vpnStatusManager.connectedServerId != node || upstream != physicalNetworkFlow.value ||
                upstream != appliedPhysicalNetwork || !canProbePhysicalNetwork() ||
                !settingsManager.isDnsRecoveryEnabled()) return@withContext
            val selected = settingsManager.getDnsProvider()
            val existing = dnsReserve
            val backup = tunnelHealthAdvisor.confirmedDnsCandidate(session, existing?.backup ?: selected)
                ?: return@withContext
            val reserve = existing ?: DnsReserve(selected, backup.key, node, upstream.generation)
            if (!reserve.applies(true, selected, node, upstream.generation)) return@withContext
            // While using a reserve only a confirmed return to the original provider is allowed.
            if (existing != null && backup.key != selected) return@withContext
            insights.note("Сбой DNS · переключение на ${backup.key}", "DNS failure · switching to ${backup.key}")
            dnsReserve = if (existing == null) reserve else null
            appLogManager.w("DNS", "Подтверждён сбой ${existing?.backup ?: selected}, переход на ${backup.key}")
            requestRecoveryReload()
        }
    }

    /** Shared by startup, manual health checks and the balancer. Never penalize a node for a DNS-only outage. */
    internal suspend fun recoverConnection(node: ServerNode, session: Long, smallResponsePassed: Boolean,
                                          reason: String): Boolean {
        if (!autoSwitchMutex.tryLock()) return false
        try {
            val upstream = physicalNetworkFlow.value
            val revision = settingsManager.selectionRevision()
            val selected = settingsManager.getDnsProvider()
            val customUrl = settingsManager.getCustomDohUrl()
            fun current() = !isStopping.get() && !usingTor && isServiceActive &&
                vpnStatusManager.state.value == VpnState.CONNECTED && vpnStatusManager.sessionToken == session &&
                vpnStatusManager.connectedServerId == node.id && upstream == appliedPhysicalNetwork &&
                physicalNetworkFlow.value == upstream && settingsManager.selectionRevision() == revision &&
                settingsManager.getDnsProvider() == selected && settingsManager.getCustomDohUrl() == customUrl &&
                settingsManager.areChecksAllowed()
            if (!current() || !canProbePhysicalNetwork()) return false
            val ipAlive = !smallResponsePassed && com.danieldk.splatevpn.data.NetworkAccessPolicy.withChecks(this) {
                vpnStatusManager.probeDirectIpViaTunnel(timeoutMs = 2800)
            }
            when (recoveryStep(current(), canProbePhysicalNetwork(), smallResponsePassed, ipAlive)) {
                RecoveryStep.WAIT -> return false
                RecoveryStep.CHECK_DNS -> {
                    val confirmed = withTimeoutOrNull(22_000L) { tunnelHealthAdvisor.checkDnsFailure() }
                    if (!current() || !canProbePhysicalNetwork()) return false
                    if (confirmed == true) {
                        applyConfirmedDnsReserve(session, node.id, upstream)
                        return false
                    }
                }
                RecoveryStep.CHECK_SERVER -> Unit
            }
            return current() && handleNodeUnhealthyLocked(node, reason)
        } catch (_: com.danieldk.splatevpn.data.WifiRequiredException) {
            return false
        } finally {
            autoSwitchMutex.unlock()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        quarantine.attachQualityTracker(serverRepository.qualityTracker)
        awgSocketProtection = AwgSocketProtection(this) { fd -> currentNetwork?.bindSocket(fd) }
        com.danieldk.splatevpn.data.SocketDesyncRuntime.setSocketProtector { socket -> protect(socket) }
        com.danieldk.splatevpn.data.SocketDesyncRuntime.setDatagramSocketProtector { socket -> protect(socket) }
        val wakeReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_ON) {
                    appLogManager.i("SplateVpn", "Screen awake, VPN=${vpnStatusManager.state.value}, stopping=${isStopping.get()}")
                    screenWakeRequested = true
                    statsScreenWakeup.trySend(Unit)
                    latencyScreenWakeup.trySend(Unit)
                    balancerWakeup.trySend(Unit)
                    if (tvPreferences.state.value.reconnectOnWake &&
                        hasStartedVpn &&
                        !isStopping.get() &&
                        vpnStatusManager.state.value in setOf(VpnState.DISCONNECTED, VpnState.FAILED)
                    ) {
                        runCatching {
                            androidx.core.content.ContextCompat.startForegroundService(
                                this@SplateVpnService,
                                Intent(this@SplateVpnService, SplateVpnService::class.java).apply { action = "START" }
                            )
                        }
                    }
                }
            }
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                wakeReceiver,
                android.content.IntentFilter(Intent.ACTION_SCREEN_ON),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenOnReceiver = wakeReceiver
        }
        runCatching {
            val installReceiver = com.danieldk.splatevpn.data.PackageInstallReceiver(settingsManager)
            val filter = android.content.IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                addDataScheme("package")
            }
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                installReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            packageInstallReceiver = installReceiver
        }
        xrayCoreManager.onXrayLogLine = { rawLine ->
            val failedMultiTag = stallDetector.recordXrayLogLine(rawLine)
            if (failedMultiTag != null) egressSignals.trySend(failedMultiTag)
            if (rawLine.contains("packet too large", true) || rawLine.contains("message too long", true)) {
                val token = vpnStatusManager.sessionToken
                serviceScope.launch(Dispatchers.Main.immediate) {
                    if (token == vpnStatusManager.sessionToken) handlePacketError()
                }
            }
        }
        networkTransitionMonitor = NetworkTransitionMonitor(this, serviceScope) { event ->
            if (isServiceActive && !isStopping.get() && vpnStatusManager.state.value == VpnState.CONNECTED) {
                val recentlyReloaded = android.os.SystemClock.elapsedRealtime() - lastNetworkHandoverReloadAtMs < 5_000L
                appLogManager.i("SplateVpnService", "Physical transport switched ${event.from} -> ${event.to}")
                if (usingTor && torRuntime.state.value.phase == TorPhase.RUNNING) {
                    if (!recentlyReloaded) {
                        lastNetworkHandoverReloadAtMs = android.os.SystemClock.elapsedRealtime()
                        serviceScope.launch(Dispatchers.IO) {
                            torRuntime.setNetworkDisabled(true)
                            torRuntime.setNetworkDisabled(false)
                        }
                    }
                    return@NetworkTransitionMonitor
                }
                if (settingsManager.isAutoSelectServer() && settingsManager.getBalancerPreferences().maintainsStandby) {
                    serviceScope.launch(Dispatchers.IO) {
                        runCatching { serverRepository.refreshStandbyServers(deadServerIds.toSet(), sampleDownload = false) }
                    }
                }
                // physicalNetworkFlow owns the primary reload on Network handle changes.
                // Only trigger a fallback reload here if the transport changed on the same Network handle
                // and no handover reload is already running or just completed.
                serviceScope.launch(Dispatchers.Main.immediate) {
                    val alreadyHandled = networkHandoverInFlight.get() ||
                        startupJob?.isActive == true ||
                        android.os.SystemClock.elapsedRealtime() - lastNetworkHandoverReloadAtMs < 5_000L
                    if (!alreadyHandled && isServiceActive && !isStopping.get() && vpnStatusManager.state.value == VpnState.CONNECTED) {
                        lastNetworkHandoverReloadAtMs = android.os.SystemClock.elapsedRealtime()
                        requestRecoveryReload()
                    }
                }
            }
        }.also { it.start() }
        xrayCoreManager.onCoreRestartedByWatchdog = {
            serviceScope.launch(Dispatchers.IO) {
                if (isStopping.get() || !isServiceActive) return@launch
                vpnMutex.withLock {
                    if (isStopping.get() || !isServiceActive) return@withLock
                    val existingTun = vpnInterface ?: return@withLock
                    val config = activeTunConfiguration ?: return@withLock
                    val previous = tProxyService
                    tProxyService = null
                    stopTProxySafely(previous)
                    writeHevConfig(config.mtu)
                    startHevOnInterface(existingTun, config.plan)
                }
            }
        }
        xrayCoreManager.onCoreUnrecoverableFailure = { reason ->
            serviceScope.launch(Dispatchers.Main.immediate) {
                if (!isStopping.getAndSet(true)) {
                    appLogManager.e("SplateVpn", "Ядро Xray остановлено окончательно ($reason); закрытие TUN-интерфейса.")
                    val previousStartup = startupJob
                    previousStartup?.cancel()
                    startupJob = serviceScope.launch {
                        previousStartup?.join()
                        vpnMutex.withLock {
                            cleanupAndStopLocked(stopService = true, inactiveState = VpnState.FAILED)
                        }
                    }
                }
            }
        }
        // Diagnostics can also be triggered by resolver errors while the generic health URL still works.
        serviceScope.launch {
            tunnelHealthAdvisor.dnsIssue.collectLatest { issue ->
                if (issue == null || !settingsManager.isDnsRecoveryEnabled()) return@collectLatest
                val token = vpnStatusManager.sessionToken
                val server = vpnStatusManager.connectedServerId ?: return@collectLatest
                val upstream = physicalNetworkFlow.value
                autoSwitchMutex.withLock { applyConfirmedDnsReserve(token, server, upstream) }
            }
        }
        tunnelHealthAdvisor.onConfirmedTunnelFailure = { failedServerId, failedSession ->
            if (isServiceActive && !isStopping.get() &&
                settingsManager.isAutoSelectServer() &&
                settingsManager.getBalancerPreferences().monitorsConnection
            ) {
                serviceScope.launch(Dispatchers.IO) {
                    val node = vpnStatusManager.connectedServerProfile
                    if (node != null && node.id == failedServerId &&
                        vpnStatusManager.sessionToken == failedSession &&
                        vpnStatusManager.state.value == VpnState.CONNECTED
                    ) {
                        recoverConnection(node, failedSession, false, "Туннель не пропускает входящий трафик (Silent Blackhole)")
                    }
                }
            }
        }
        createNotificationChannel()
        serviceScope.launch {
            try {
                var lastStealthNotification = settingsManager.getNotificationPreferences().stealthNotification
                var lastDisguiseVersion = com.danieldk.splatevpn.data.AppDisguiseManager.disguiseVersion.value
                combine(
                    settingsManager.notificationPreferences,
                    com.danieldk.splatevpn.data.AppDisguiseManager.disguiseVersion,
                    vpnStatusManager.torRttMs,
                    vpnStatusManager.rttMs
                ) { prefs, disguiseVersion, _, _ -> prefs.stealthNotification to disguiseVersion }.collect { (stealthNow, disguiseVersion) ->
                    val stealthChanged = stealthNow != lastStealthNotification
                    val disguiseChanged = disguiseVersion != lastDisguiseVersion
                    val presentationChanged = stealthChanged || disguiseChanged
                    if (presentationChanged) {
                        lastStealthNotification = stealthNow
                        lastDisguiseVersion = disguiseVersion
                    }
                    val currentState = vpnStatusManager.state.value
                    val activeVpn = isServiceActive && currentState != VpnState.DISCONNECTED && currentState != VpnState.FAILED
                    if (!activeVpn) return@collect
                    if (currentState != VpnState.CONNECTED) {
                        if (!presentationChanged) return@collect
                        val statusBody = vpnStatusManager.statusMessage.value.orEmpty().ifBlank {
                            notificationText(com.danieldk.splatevpn.R.string.notification_starting)
                        }
                        runCatching {
                            val rebuilt = notifications.build("SplateVPN", statusBody, traffic = false)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                startForeground(VpnNotificationController.NOTIFICATION_ID, rebuilt, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                            } else {
                                startForeground(VpnNotificationController.NOTIFICATION_ID, rebuilt)
                            }
                            ForegroundNotificationCoordinator.markActive(
                                ForegroundNotificationCoordinator.OWNER_VPN,
                                VpnNotificationController.NOTIFICATION_ID
                            )
                        }.onFailure {
                            updateNotification("SplateVPN", statusBody, traffic = false)
                        }
                        return@collect
                    }
                    if (!presentationChanged && (stealthNow || !isScreenInteractive())) {
                        return@collect
                    }
                    val name = vpnStatusManager.connectedServerProfile?.name?.let { if (usingVpnOverTor) "$it → Tor" else it }.orEmpty()
                    val title = if (name.isNotBlank()) notificationText(com.danieldk.splatevpn.R.string.notification_connected, name) else "SplateVPN"
                    val downSpeedStr = vpnStatusManager.downloadSpeed.value
                    val body = "↓ $downSpeedStr  •  ↑ ${vpnStatusManager.uploadSpeed.value}"
                    if (presentationChanged) {
                        runCatching {
                            val rebuilt = notifications.build(title, body, traffic = true)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                startForeground(VpnNotificationController.NOTIFICATION_ID, rebuilt, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                            } else {
                                startForeground(VpnNotificationController.NOTIFICATION_ID, rebuilt)
                            }
                            ForegroundNotificationCoordinator.markActive(
                                ForegroundNotificationCoordinator.OWNER_VPN,
                                VpnNotificationController.NOTIFICATION_ID
                            )
                        }.onFailure {
                            updateNotification(title, body, traffic = true)
                        }
                    } else {
                        updateNotification(title, body, traffic = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SplateVpn", "Notification observer failed: ${e.message}")
            }
        }
        serviceScope.launch {
            try {
                temporaryRouting.entries.collectLatest { entries ->
                    if (entries.isEmpty()) return@collectLatest
                    val nextExpiry = entries.minOf { it.expiresAt }
                    while (currentCoroutineContext().isActive && temporaryRouting.entries.value == entries) {
                        val waitMs = (nextExpiry - System.currentTimeMillis()).coerceAtLeast(1L)
                        delay(waitMs)
                        temporaryRouting.prune()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SplateVpn", "Temporary routing observer failed: ${e.message}")
            }
        }
        serviceScope.launch {
            combine(temporaryRouting.entries, physicalNetworkFlow, vpnStatusManager.state) { entries, network, state ->
                Triple(entries, network, state)
            }.collectLatest { (entries, upstream, state) ->
                if (state == VpnState.CONNECTED && !isStopping.get()) {
                    try {
                        val actualNetwork = upstream.network
                        val networkChanged = actualNetwork != null && upstream != appliedPhysicalNetwork
                        val igareckNeedsPreparation = actualNetwork != null && actualNetwork != igareckPreparedNetwork &&
                            settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
                            (usingTor || ChainProxyConfig.supportsChainingAsTarget(vpnStatusManager.connectedServerProfile))
                        if (networkChanged || igareckNeedsPreparation) {
                            networkHandoverInFlight.set(true)
                            try {
                                awaitPhysicalNetworkSettled(maxWaitMs = 1_800L)
                                delay(250)
                            } finally {
                                networkHandoverInFlight.set(false)
                            }
                            if (physicalNetworkFlow.value != upstream || vpnStatusManager.state.value != VpnState.CONNECTED) return@collectLatest
                        }
                        val kind = physicalNetworkKind(actualNetwork)
                        val routesChanged = appliedTemporaryEntries != entries
                        val kindChanged = kind != null && kind != appliedNetworkKind
                        val profileChanged = kindChanged && networkBindings.apply(requireNotNull(kind))
                        appliedNetworkKind = kind
                        if (profileChanged) appLogManager.i("NetworkProfile", "Applied approved profile: $kind")
                        if (networkChanged) {
                            appLogManager.i("NetworkHandover", "Physical network changed; resetting dead server quarantine and reopening sessions")
                            if (usingTor && torRuntime.state.value.phase == TorPhase.RUNNING &&
                                !routesChanged && !profileChanged && !igareckNeedsPreparation
                            ) {
                                lastNetworkHandoverReloadAtMs = android.os.SystemClock.elapsedRealtime()
                                withContext(Dispatchers.IO) {
                                    torRuntime.setNetworkDisabled(true)
                                    torRuntime.setNetworkDisabled(false)
                                }
                                appliedPhysicalNetwork = upstream
                                return@collectLatest
                            }
                            if (!usingTor && kindChanged && settingsManager.isAutoSelectServer() &&
                                settingsManager.getBalancerPreferences().maintainsStandby
                            ) {
                                serviceScope.launch(Dispatchers.IO) {
                                    runCatching { serverRepository.refreshStandbyServers(deadServerIds.toSet(), sampleDownload = false) }
                                }
                            }
                        }
                        if (routesChanged || profileChanged || networkChanged || igareckNeedsPreparation) withContext(Dispatchers.Main.immediate) {
                            if (networkChanged || igareckNeedsPreparation) {
                                lastNetworkHandoverReloadAtMs = android.os.SystemClock.elapsedRealtime()
                            }
                            requestRecoveryReload()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        appLogManager.w("SplateVpn", "Network handover observer skipped error: ${e.message}")
                    }
                }
            }
        }
        serviceScope.launch {
            combine(subscriptionDao.getAllSubscriptions(), serverRepository.selectedServer, vpnStatusManager.state,
                settingsManager.advancedRouting) { subscriptions, node, state, advanced ->
                Triple(state, SubscriptionRulesSnapshot.desired(node, subscriptions),
                    runCatching { com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(advanced)) }.getOrNull())
            }.distinctUntilChanged().collectLatest { (state, desired, desiredAdvanced) ->
                if (state != VpnState.CONNECTED || usingTor || !isServiceActive || isStopping.get() ||
                    desired?.nodeId != vpnStatusManager.connectedServerId ||
                    appliedSubscriptionRules?.needsReload(desired, vpnStatusManager.connectedServerId) != true && appliedAdvancedRules == desiredAdvanced) return@collectLatest
                // Room can emit the subscription and selected-row changes separately. Manual
                // settings actions may already be reloading this same approved revision.
                delay(150)
                startupJob?.join()
                if (usingTor || !isServiceActive || isStopping.get() || vpnStatusManager.state.value != VpnState.CONNECTED) return@collectLatest
                try {
                    val current = SubscriptionRulesSnapshot.desired(serverRepository.selectedServer.first(), subscriptionDao.getAllSubscriptionsSync())
                    val currentAdvanced = runCatching { com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(
                        com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(settingsManager.advancedRoutingJson())) }.getOrNull()
                    withContext(Dispatchers.Main.immediate) {
                        if (!usingTor && isServiceActive && !isStopping.get() && vpnStatusManager.state.value == VpnState.CONNECTED &&
                            startupJob?.isActive != true && current?.nodeId == vpnStatusManager.connectedServerId &&
                            (appliedSubscriptionRules?.needsReload(current, vpnStatusManager.connectedServerId) == true || appliedAdvancedRules != currentAdvanced)) {
                            appLogManager.i("SubscriptionRules", "Active subscription routing changed; applying the approved rules")
                            requestRecoveryReload()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    appLogManager.w("SubscriptionRules", "Routing update check failed: ${e.message}")
                }
            }
        }
    }

    private var tvSession: String? = null
    private var hasStartedVpn = false

    internal inner class ProtectionBinder : android.os.Binder() {
        fun readStatus(): VpnProtectionStatus = readProtectionStatus()
    }

    private fun readProtectionStatus(): VpnProtectionStatus {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return VpnProtectionStatus()
        return try { VpnProtectionStatus.fromSystem(isAlwaysOn, isLockdownEnabled, vpnInterface != null) }
        catch (_: Exception) { VpnProtectionStatus() }
    }

    override fun onBind(intent: Intent?): android.os.IBinder? =
        if (intent?.action == "$packageName.READ_PROTECTION") ProtectionBinder() else super.onBind(intent)

    private fun ensureForegroundNotification() {
        val notification = buildNotification("SplateVPN", notificationText(com.danieldk.splatevpn.R.string.notification_starting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(VpnNotificationController.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(VpnNotificationController.NOTIFICATION_ID, notification)
        }
        ForegroundNotificationCoordinator.markActive(
            ForegroundNotificationCoordinator.OWNER_VPN,
            VpnNotificationController.NOTIFICATION_ID
        )
    }

    private val nonForegroundActions = setOf("STOP", "DISMISS_ALERT", "OPEN_CAPTIVE_PORTAL", "OPEN_DATE_SETTINGS")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action !in nonForegroundActions) {
            ensureForegroundNotification()
        }
        when (action) {
            TvAppMonitor.START -> {
                if (!hasStartedVpn && !isStopping.get() && tvPreferences.state.value.appMonitorEnabled) {
                    tvSession = intent.getStringExtra(TvAppMonitor.SESSION)
                    hasStartedVpn = true
                    startVpn(waitForIgareckWifi = false)
                } else if (!hasStartedVpn) stopSelf()
            }
            TvAppMonitor.STOP -> {
                if (tvSession != null && tvSession == intent.getStringExtra(TvAppMonitor.SESSION)) {
                    tvSession = null
                    stopVpn()
                } else if (!hasStartedVpn) stopSelf()
            }
            "START", ACTION_START_ON_BOOT, null, SERVICE_INTERFACE -> {
                tvSession = null
                hasStartedVpn = true
                startVpn(waitForIgareckWifi = action != "START")
            }
            "RELOAD" -> { hasStartedVpn = true; reloadVpn() }
            "RESTART_MODE" -> { hasStartedVpn = true; restartConnectionMode() }
            "STOP" -> { tvSession = null; hasStartedVpn = true; stopVpn() }
            "APPLY_DNS" -> {
                hasStartedVpn = true
                val providerKey = intent.getStringExtra("dns_provider")
                if (!providerKey.isNullOrBlank()) {
                    settingsManager.setDnsProvider(providerKey)
                    dnsHealthAdvisor.dismiss()
                    reloadVpn()
                }
            }
            "ENABLE_FAKEDNS" -> {
                hasStartedVpn = true
                settingsManager.setFakeDns(true)
                dnsHealthAdvisor.dismiss()
                reloadVpn()
            }
            "USE_STANDARD_FRAGMENTATION" -> {
                hasStartedVpn = true
                if (tunnelHealthAdvisor.applyStandardFragmentation()) reloadVpn()
            }
            "SWITCH_BETTER_SERVER" -> {
                hasStartedVpn = true
                dnsHealthAdvisor.dismiss()
                serviceScope.launch {
                    if (isStopping.get() || !isServiceActive) return@launch
                    val session = vpnStatusManager.sessionToken
                    val revision = settingsManager.selectionRevision()
                    val currentId = vpnStatusManager.connectedServerId
                    val nextServer = serverRepository.autoSelectFastestServer(
                        excludeIds = deadServerIds + setOfNotNull(currentId),
                        urgent = true,
                        commitSelection = false,
                        allowSpeedProbe = false
                    )
                    if (nextServer != null && !isStopping.get() && isServiceActive &&
                        session == vpnStatusManager.sessionToken &&
                        revision == settingsManager.selectionRevision() &&
                        currentId == vpnStatusManager.connectedServerId) {
                        serverRepository.setActiveServer(nextServer.id)
                        withContext(Dispatchers.Main.immediate) { reloadVpn() }
                    }
                }
            }
            "SET_MTU_1280" -> {
                hasStartedVpn = true
                settingsManager.setAutoMtu(false)
                settingsManager.setMtu(1280)
                dnsHealthAdvisor.dismiss()
                reloadVpn()
            }
            "ADD_DIRECT_EXCEPTION" -> {
                hasStartedVpn = true
                val domain = intent.getStringExtra("domain")
                if (!domain.isNullOrBlank()) {
                    temporaryRouting.add(domain, app = false, outbound = "direct", durationMinutes = 1440)
                    dnsHealthAdvisor.dismiss()
                    reloadVpn()
                }
            }
            "PAUSE_VPN_120S" -> {
                hasStartedVpn = true
                dnsHealthAdvisor.dismiss()
                pauseVpn()
            }
            "OPEN_CAPTIVE_PORTAL" -> {
                val portalUrl = intent.getStringExtra("portal_url") ?: "http://connectivitycheck.gstatic.com/generate_204"
                try {
                    val portalUri = android.net.Uri.parse(portalUrl)
                    if (portalUri.scheme in setOf("http", "https")) {
                        val browserIntent = Intent(Intent.ACTION_VIEW, portalUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(browserIntent)
                    } else {
                        Log.w("SplateVpn", "Rejected non-HTTP captive portal URL scheme: ${portalUri.scheme}")
                    }
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Failed to open captive portal: ${e.message}")
                }
                if (!isServiceActive && !hasStartedVpn) stopSelf(startId)
            }
            "OPEN_DATE_SETTINGS" -> {
                dnsHealthAdvisor.dismiss()
                try {
                    val dateIntent = Intent(android.provider.Settings.ACTION_DATE_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(dateIntent)
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Failed to open date settings: ${e.message}")
                }
                if (!isServiceActive && !hasStartedVpn) stopSelf(startId)
            }
            "DISMISS_ALERT" -> {
                dnsHealthAdvisor.dismiss()
                if (!isServiceActive && !hasStartedVpn) stopSelf(startId)
            }
        }
        val stickyActions = action == null || action !in nonForegroundActions && action != "STOP" && action != "PAUSE_VPN_120S"
        return if (hasStartedVpn && stickyActions && !isStopping.get()) START_STICKY else START_NOT_STICKY
    }

    private fun pauseVpn() {
        if (isStopping.getAndSet(true)) return
        val previousStartup = startupJob
        previousStartup?.cancel()
        startupJob = serviceScope.launch {
            previousStartup?.join()
            vpnMutex.withLock {
                cleanupAndStopLocked(stopService = false, inactiveState = VpnState.DISCONNECTED)
                currentCoroutineContext().ensureActive()
                updateNotification("SplateVPN", notificationText(com.danieldk.splatevpn.R.string.notification_paused))
            }
            delay(120_000L)
            vpnMutex.withLock {
                currentCoroutineContext().ensureActive()
                withContext(Dispatchers.Main.immediate) { isStopping.set(false) }
                torRecoveryBudget.reset()
                startVpnLocked()
            }
        }
    }

    private fun startVpn(waitForIgareckWifi: Boolean) {
        val wasStopping = isStopping.get()
        if (!wasStopping && (startupJob?.isActive == true || (isServiceActive && vpnStatusManager.state.value != VpnState.FAILED))) return
        val previousStop = startupJob.takeIf { wasStopping }
        previousStop?.cancel()
        isStopping.set(false)
        com.danieldk.splatevpn.data.AppPerformance.stats.start(android.os.SystemClock.elapsedRealtime())
        // onStartCommand already entered the foreground before dispatching START.
        startupJob = serviceScope.launch {
            previousStop?.join()
            currentCoroutineContext().ensureActive()
            startVpnInternal(waitForIgareckWifi)
        }
    }

    private suspend fun startVpnInternal(waitForIgareckWifi: Boolean) = vpnMutex.withLock {
        torRecoveryBudget.reset()
        startVpnLocked(waitForIgareckWifi)
    }

    private suspend fun startVpnLocked(waitForIgareckWifi: Boolean = false) {
        try {
            currentCoroutineContext().ensureActive()
            check(settingsManager.canUseNetworkSettings()) { "Open SplateVPN to recover settings before connecting." }
            val storedTorSettings = torRepository.load()
            var torSettings = storedTorSettings
            check(torRepository.storageError.value == null) { "Open Tor settings and recover the saved configuration before connecting." }
            usingTor = torSettings.enabled
            usingStandaloneAntiDpi = !usingTor && settingsManager.isStandaloneAntiDpiEnabled()
            vpnStatusManager.setState(if (!usingTor && !usingStandaloneAntiDpi && settingsManager.isAutoSelectServer()) VpnState.SELECTING_SERVER else VpnState.STARTING_CORE)
            // Ensure any previous tunnel/core/tun are cleaned up before starting
            try {
                val prevBridge = tProxyService
                tProxyService = null
                stopTProxySafely(prevBridge)
                if (!isServiceActive) {
                    vpnInterface?.close()
                    vpnInterface = null
                    activeTunConfiguration = null
                }
                xrayCoreManager.stopCore()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SplateVpn", "Pre-start cleanup: ${e.message}")
            }

            // Ensure default servers exist if none
            if (!usingTor && !usingStandaloneAntiDpi) serverRepository.initDefaultServers()

            // Track physical network availability early so offline startups wake immediately when internet returns.
            currentNetwork = getPhysicalNetwork()
            registerNetworkCallback()

            val selectingServer = !usingTor && !usingStandaloneAntiDpi && settingsManager.isAutoSelectServer()
            val startupState = if (selectingServer) VpnState.SELECTING_SERVER else VpnState.STARTING_CORE
            var igareckPreparedOnStartup = false
            if (settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK && canProbePhysicalNetwork()) {
                val target = if (usingTor) null else serverRepository.getActiveServerSync()
                if (usingTor || selectingServer || ChainProxyConfig.supportsChainingAsTarget(target)) {
                    prepareIgareckForStartup(target, startupState, waitForIgareckWifi)
                    igareckPreparedOnStartup = true
                }
            }

            // Auto-select fastest server if enabled
            if (!usingTor && !usingStandaloneAntiDpi && settingsManager.isAutoSelectServer() && settingsManager.areChecksAllowed()) {
                var verified: ServerNode? = null
                var wasWaitingForNetwork = !canProbePhysicalNetwork()
                if (!wasWaitingForNetwork) {
                    Log.d("SplateVpn", "Auto-select is enabled: testing pings and selecting fastest server")
                    appLogManager.i("SplateVpn", "Автовыбор: ожидаем проверку рабочего сервера")
                    val selectionStarted = android.os.SystemClock.elapsedRealtime()
                    val sourcesBefore = serverRepository.allSubscriptions.first().associate { it.id to it.lastUpdated }
                    var upstream = physicalNetworkFlow.value
                    verified = physicalNetworkFlow.whileCurrentNetwork(upstream) {
                        val result = serverRepository.autoSelectFastestServer(
                            excludeIds = deadServerIds, reuseRecentSelection = true
                        )
                        if (result == null && canProbePhysicalNetwork() &&
                            serverRepository.allSubscriptions.first().associate { it.id to it.lastUpdated } != sourcesBefore
                        ) {
                            appLogManager.i("SplateVpn", "Подписки изменились во время поиска. Проверяем обновлённые узлы")
                            serverRepository.autoSelectFastestServer(
                                excludeIds = deadServerIds, urgent = true, allowSpeedProbe = false
                            )
                        } else result
                    }
                    // If NetworkCallback settled a new physical network mid-startup (e.g. 3-7ms cancellation),
                    // retry once immediately instead of falling straight into the RECONNECTING loop.
                    if (verified == null && physicalNetworkFlow.value != upstream && canProbePhysicalNetwork() &&
                        !isStopping.get() && currentCoroutineContext().isActive &&
                        settingsManager.isAutoSelectServer() && settingsManager.areChecksAllowed()
                    ) {
                        delay(150L)
                        if (canProbePhysicalNetwork() && !isStopping.get() && currentCoroutineContext().isActive) {
                            upstream = physicalNetworkFlow.value
                            verified = physicalNetworkFlow.whileCurrentNetwork(upstream) {
                                serverRepository.autoSelectFastestServer(
                                    excludeIds = deadServerIds, reuseRecentSelection = true
                                )
                            }
                        }
                    }
                    wasWaitingForNetwork = physicalNetworkFlow.value != upstream
                    appLogManager.i("SplateVpn", "Автовыбор завершён за ${android.os.SystemClock.elapsedRealtime() - selectionStarted} мс; рабочий сервер найден: ${verified != null}")
                } else {
                    appLogManager.w("SplateVpn", "Физическая сеть недоступна при старте; ожидаем интернет перед поиском сервера.")
                }

                if (verified == null) {
                    val initialMsg = if (wasWaitingForNetwork) "Ожидание сети. Поиск серверов…" else "Сервера не найдены. Поиск…"
                    if (!wasWaitingForNetwork) {
                        appLogManager.w("SplateVpn", "Рабочие серверы не найдены при первичном поиске. Переходим в непрерывный поиск...")
                    }
                    vpnStatusManager.setState(VpnState.RECONNECTING, initialMsg)
                    updateNotification("Splate VPN", initialMsg)

                    var retryAttempt = 0
                    while (verified == null && !isStopping.get() && currentCoroutineContext().isActive) {
                        if (!settingsManager.isAutoSelectServer()) break
                        if (!canProbePhysicalNetwork()) {
                            wasWaitingForNetwork = true
                            vpnStatusManager.setState(VpnState.RECONNECTING, "Ожидание сети. Поиск серверов…")
                            updateNotification("Splate VPN", "Ожидание сети. Поиск серверов…")
                            withTimeoutOrNull(5_000L) {
                                physicalNetworkFlow.first { it.network != null && canProbePhysicalNetwork() }
                            }
                            continue
                        }

                        val upstream = physicalNetworkFlow.value
                        if (wasWaitingForNetwork) {
                            wasWaitingForNetwork = false
                            retryAttempt = 0
                            clearDeadServers()
                            awaitPhysicalNetworkSettled()
                            if (!canProbePhysicalNetwork()) continue
                            appLogManager.i("SplateVpn", "Интернет восстановлен; запускаем подбор рабочего сервера")
                        } else {
                            retryAttempt++
                            val waitDelay = when {
                                retryAttempt <= 2 -> 2500L
                                retryAttempt <= 5 -> 5000L
                                else -> 8000L
                            }
                            physicalNetworkFlow.whileCurrentNetwork(upstream) { delay(waitDelay) }
                            if (isStopping.get() || !currentCoroutineContext().isActive) return
                            if (!settingsManager.isAutoSelectServer()) break
                            if (!canProbePhysicalNetwork()) continue
                        }
                        if (physicalNetworkFlow.value != upstream) {
                            wasWaitingForNetwork = true
                            continue
                        }

                        if ((!igareckPreparedOnStartup || igareckPreparedNetwork != upstream.network) &&
                            settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK
                        ) {
                            val target = serverRepository.getActiveServerSync()
                            if (selectingServer || ChainProxyConfig.supportsChainingAsTarget(target)) {
                                prepareIgareckForStartup(target, VpnState.RECONNECTING, waitForIgareckWifi)
                                igareckPreparedOnStartup = true
                            }
                        }

                        vpnStatusManager.setState(VpnState.RECONNECTING, "Сервера не найдены. Поиск…")
                        updateNotification("Splate VPN", "Сервера не найдены. Поиск…")

                        if (!settingsManager.isAutoSelectServer()) break

                        val allNodes = serverRepository.allServers.first()
                        if (allNodes.isEmpty()) {
                            delay(2000L)
                            continue
                        }

                        verified = physicalNetworkFlow.whileCurrentNetwork(upstream) {
                            serverRepository.autoSelectFastestServer(
                                excludeIds = deadServerIds,
                                urgent = true,
                                allowSpeedProbe = false,
                                allowSlowFallback = retryAttempt > 0 && retryAttempt % 2 == 0
                            )
                        }
                        wasWaitingForNetwork = physicalNetworkFlow.value != upstream
                    }

                    if (isStopping.get() || !currentCoroutineContext().isActive) return
                    if (verified != null) {
                        appLogManager.i("SplateVpn", "Рабочий сервер найден: ${verified.name} (${verified.ping}ms)")
                    }
                }
            } else if (!igareckPreparedOnStartup && settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK) {
                val target = if (usingTor) null else serverRepository.getActiveServerSync()
                if (usingTor || selectingServer || ChainProxyConfig.supportsChainingAsTarget(target)) {
                    prepareIgareckForStartup(target, startupState, waitForIgareckWifi)
                }
            }

            val vpnOverTor = !usingTor && !usingStandaloneAntiDpi && settingsManager.getChainProxyConfig().isVpnOverTorActive
            usingVpnOverTor = vpnOverTor
            val activeNode = if (usingTor) {
                antiDpiNode = null
                if (!torSettings.directOnly && torSettings.bridges.isEmpty() && torSettings.bridgeSubscriptions.isNotEmpty()) {
                    vpnStatusManager.setState(VpnState.STARTING_CORE, "Tor: загрузка мостов…")
                    updateNotification("Tor", "Tor: загрузка мостов…")
                    torSettings = torRepository.ensureBridgesReady()
                    if (torSettings.bridges.isNotEmpty()) {
                        appLogManager.i("SplateVpn", "Tor: автоматически загружено мостов: ${torSettings.bridges.size}")
                    } else {
                        error("Tor: could not download bridges. Refresh the bridge subscription and try again.")
                    }
                }
                updateNotification("Tor", "Tor: подключение к сети…")
                val torUpstreamSocks = settingsManager.getChainProxyConfig().localSocksOrNull()
                if (torUpstreamSocks != null) {
                    appLogManager.i("Tor", "Tor использует локальный SOCKS5 (AntiDPI): ${torUpstreamSocks.host}:${torUpstreamSocks.port}")
                }
                val port = torRuntime.start(torSettings, upstreamSocks = torUpstreamSocks)
                val torCreds = torRuntime.socksCredentials
                ServerNode(id = "splate-tor", name = "Tor", protocol = "socks", address = "127.0.0.1", port = port,
                    uuid = torCreds?.password.orEmpty(), encryption = torCreds?.username.orEmpty(), security = "none").also { torNode = it }
            } else if (usingStandaloneAntiDpi) {
                torRuntime.stop()
                torNode = null
                vpnStatusManager.setState(VpnState.STARTING_CORE, "Anti-DPI: запуск…")
                updateNotification("Anti-DPI", "Anti-DPI: запуск…")
                igareckPreparedNetwork = igareck.prepare(
                    target = null,
                    allowTuning = { false },
                    waitForWifi = waitForIgareckWifi,
                    requireStandalone = true,
                    onProgress = { msg ->
                        vpnStatusManager.setState(VpnState.STARTING_CORE, msg)
                        updateNotification("Anti-DPI", msg)
                    }
                )
                val endpoint = IgareckRuntime.activeSocksEndpoint()
                    ?: error("Anti-DPI не запустился. Проверьте настройки во вкладке Anti-DPI.")
                appLogManager.i("SplateVpn", "Режим только Anti-DPI: локальный SOCKS5 ${endpoint.host}:${endpoint.port}")
                ServerNode(
                    id = "splate-antidpi",
                    name = "Anti-DPI",
                    protocol = "socks",
                    address = endpoint.host,
                    port = endpoint.port,
                    uuid = "",
                    encryption = "",
                    security = "none"
                ).also { antiDpiNode = it }
            } else {
                if (!vpnOverTor) {
                    torRuntime.stop()
                }
                torNode = null
                antiDpiNode = null
                serverRepository.getActiveServerSync()
            }
            if (activeNode == null) {
                appLogManager.e("SplateVpn", "Сервер не выбран! Добавьте или выберите узел перед подключением.")
                cleanupAndStopLocked()
                return
            }

            if (!usingTor && !usingStandaloneAntiDpi && selectingServer && ChainProxyConfig.supportsChainingAsTarget(activeNode)) {
                prepareIgareckForStartup(activeNode, VpnState.STARTING_CORE, waitForIgareckWifi)
            } else if (!usingTor && !usingStandaloneAntiDpi && !ChainProxyConfig.supportsChainingAsTarget(activeNode)) {
                igareckPreparedNetwork = null
                if (runCatching { igareck.stopIfIdle() }.getOrDefault(false)) {
                    appLogManager.i(
                        "SplateVpn",
                        "Anti-DPI остановлен для узла '${activeNode.name}' [${activeNode.protocol}] (протокол не использует цепочный прокси)"
                    )
                }
            }
            val configJson = generateXrayConfig(activeNode, isReload = false)

            // 1. Start Xray Core Process
            vpnStatusManager.setState(VpnState.STARTING_CORE)
            val started = xrayCoreManager.startCore(configJson) { busyPort ->
                generateXrayConfig(activeNode, isReload = false, busySocksPort = busyPort)
            }
            if (!started) {
                appLogManager.e("SplateVpn", "Не удалось запустить ядро Xray, отмена запуска VPN")
                vpnStatusManager.setState(VpnState.FAILED, vpnStatusManager.errorMessage.value ?: "Xray core failed to start")
                cleanupAndStopLocked()
                return
            }
            if (usingVpnOverTor) {
                startTorOverVpnLocked(activeNode, forceRestart = false)
            }
            vpnStatusManager.setState(VpnState.CONNECTING)
            localProxyRuntimeToken = LocalProxyAccess.publish(
                preparedLocalProxyAccess,
                socksPort = preparedSocksPort,
                dnsProbePort = preparedDnsProbePort,
                dnsCheckCredentials = preparedDnsCheckCredentials
            ) { xrayCoreManager.isRunning() }

            // 2. Create hev-socks5-tunnel configuration (configured MTU prevents packet black holes)
            val mtu = tunnelMtu()
            writeHevConfig(mtu)

            // 3. Setup Android TUN interface and start tProxyService
            setupVpnInterface(
                perAppList = settingsManager.getPerAppPackages(),
                isGlobal = settingsManager.isGlobalAppProxy(),
                dnsProvider = settingsManager.getDnsProvider(),
                mtu = mtu
            )

            val vpnFd = vpnInterface
            if (vpnFd == null) {
                appLogManager.e("SplateVpn", "Ошибка: TUN интерфейс не был создан!")
                vpnStatusManager.setState(VpnState.FAILED, "TUN interface creation failed")
                cleanupAndStopLocked()
                return
            }
            appLogManager.i("SplateVpn", "TUN интерфейс успешно создан (FD=${vpnFd.fd})")
            isServiceActive = true
            if (networkCallback == null) registerNetworkCallback()

            // 4. Start Traffic Stats Monitor with node info
            val displayName = if (usingVpnOverTor) "${activeNode.name} → Tor" else activeNode.name
            startStatsMonitor(displayName)

            // 5. Transition to CONNECTED immediately (< 200ms)
            confirmActiveRouting()
            vpnStatusManager.connectedServerProfile = activeNode
            vpnStatusManager.connectedServerId = activeNode.id
            liveConnectionTracker.setActiveServerName(activeNode.name)
            vpnStatusManager.setTorTrafficActive(usingTor || usingVpnOverTor)
            recoveryJob?.cancel()
            recoveryJob = null
            vpnStatusManager.setState(VpnState.CONNECTED)
            if (!usingTor && !usingVpnOverTor) {
                vpnStatusManager.seedInitialRtt(activeNode.ping)
            }
            if (usingTor) startTorMonitor()
            com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(this@SplateVpnService)
            com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(this@SplateVpnService)
            SplateTileService.requestUpdate(this@SplateVpnService)
            updateNotification(notificationText(com.danieldk.splatevpn.R.string.notification_connected, activeNode.name), notificationText(com.danieldk.splatevpn.R.string.notification_active))
            appLogManager.i("SplateVpn", "VPN-интерфейс создан; проверяем передачу трафика [${activeNode.name}]")
            if (!usingTor) {
                startAutoBalancerJob()
                startAutoSelectObserver()
                startAiDnsMonitor()
            }
            startLanMonitor()

            // 7. Perform Health Check & IP details detection in background
            launchPostConnectChecks(activeNode, isSwitch = false)
            serviceScope.launch(Dispatchers.IO) {
                com.danieldk.splatevpn.data.RegionalAppsBypassNotifier.notifyIfNeeded(
                    applicationContext,
                    settingsManager
                )
            }

        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            vpnStatusManager.setState(VpnState.FAILED, torRuntime.state.value.error ?: "Connection timed out")
            cleanupAndStopLocked()
        } catch (e: CancellationException) {
            if (!isServiceActive) {
                withContext(NonCancellable) {
                    try {
                        unregisterNetworkCallback()
                        currentNetwork = null
                        val prevBridge = tProxyService
                        tProxyService = null
                        stopTProxySafely(prevBridge)
                        vpnInterface?.close()
                        vpnInterface = null
                        activeTunConfiguration = null
                        LocalProxyAccess.revoke(localProxyRuntimeToken)
                        localProxyRuntimeToken = null
                        xrayCoreManager.stopCore()
                        if (usingTor || usingVpnOverTor) torRuntime.stop()
                    } catch (_: Exception) {}
                }
            }
            throw e
        } catch (e: IgareckPreparationException) {
            currentCoroutineContext().ensureActive()
            val message = e.message ?: IGARECK_START_FAILED
            if (!isStopping.get() && (message == IGARECK_ACTIVATION_PENDING ||
                    message == IGARECK_WIFI_REQUIRED || message == IGARECK_DEBUGGING_OFF)) {
                appLogManager.w("SplateVpn", "Ожидание активации сетевого модуля Anti-DPI: $message")
                isServiceActive = true
                igareckPreparedNetwork = null
                vpnStatusManager.setState(VpnState.RECONNECTING, message, preserveSession = true)
                updateNotification("Splate VPN", message)
                startIgareckRecoveryLocked()
                return
            }
            appLogManager.e("SplateVpn", "Ошибка Anti-DPI при старте VPN: $message", e)
            vpnStatusManager.setState(VpnState.FAILED, message)
            cleanupAndStopLocked()
        } catch (e: Exception) {
            // Some blocking libraries wrap an interrupted cancellation as IOException.
            // A superseded startup must not publish FAILED or stop the replacement service.
            currentCoroutineContext().ensureActive()
            appLogManager.e("SplateVpn", "Исключение при старте VPN: ${e.message}", e)
            vpnStatusManager.setState(VpnState.FAILED, e.message)
            cleanupAndStopLocked()
        }
    }

    private suspend fun prepareIgareckForStartup(target: ServerNode?, startupState: VpnState, waitForWifi: Boolean) {
        if (settingsManager.getChainProxyConfig().mode != ChainProxyMode.IGARECK) return
        igareckPreparedNetwork = igareck.prepare(target, allowTuning = { vpnInterface == null }, waitForWifi = waitForWifi) { progress ->
            vpnStatusManager.setState(startupState, progress)
            updateNotification("SplateVPN", notificationText(
                if (progress == IGARECK_TUNING)
                    R.string.connection_igareck_tuning else R.string.connection_igareck_starting
            ))
        }
        vpnStatusManager.setState(startupState)
    }

    private fun aiDnsMonitorConfig() = AiDnsMonitorConfig(
        connected = vpnStatusManager.state.value == VpnState.CONNECTED && !isStopping.get(),
        enabled = settingsManager.isAiDnsAutoSwitchEnabled(),
        directSmartDns = settingsManager.isBypassAi() && settingsManager.getAiRoutingMode() == "dns_ai",
        choice = AiDnsChoice(settingsManager.getAiDnsProvider(), settingsManager.isAiTlsFragmentEnabled()),
        network = currentNetwork?.toString(),
        serverId = vpnStatusManager.connectedServerId,
        viaVpn = settingsManager.isBypassAi() && settingsManager.getAiRoutingMode() == "dns_vpn",
        vpnRoute = vpnStatusManager.connectedServerProfile?.let { com.danieldk.splatevpn.data.AiDnsVpnRoute.capture(it, settingsManager, serverRepository.requiresTlsFragment(it.id)) }
    )

    private fun startTorTrafficChecks() {
        torHealthJob?.cancel()
        if (!usingTor && !usingVpnOverTor) return
        torHealthJob = serviceScope.launch(Dispatchers.IO) {
            val health = TorTrafficHealthCounter<Network>()
            var probeIntervalMs = 5_000L
            while (isActive && !isStopping.get()) {
                var remainingMs = probeIntervalMs
                while (remainingMs > 0L && isActive && !isStopping.get()) {
                    val stepMs = minOf(remainingMs, 2_000L)
                    delay(stepMs)
                    remainingMs -= stepMs
                    val watchNetwork = currentNetwork
                    val watchSession = vpnStatusManager.sessionToken
                    if (watchNetwork != null && usingTor && IgareckRuntime.isSupported &&
                        vpnStatusManager.state.value == VpnState.CONNECTED &&
                        settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
                        IgareckRuntime.status(this@SplateVpnService).let { !it.anyRunning && (it.startComplete || it.startRequest == 0L) } &&
                        currentNetwork == watchNetwork && vpnStatusManager.sessionToken == watchSession &&
                        vpnStatusManager.state.value == VpnState.CONNECTED
                    ) {
                        appLogManager.w("Tor", "Anti-DPI listener stopped; recovering the Tor connection")
                        torRuntime.reportTrafficFailure(upstreamStopped = true)
                        return@launch
                    }
                }
                val network = currentNetwork
                val session = vpnStatusManager.sessionToken
                val connected = vpnStatusManager.state.value == VpnState.CONNECTED
                val plainTor = usingTor
                if (network == null || !connected || !settingsManager.areChecksAllowed()) {
                    vpnStatusManager.updateTorRttIfCurrent(session, -1L)
                    health.reset()
                    probeIntervalMs = 15_000L
                    continue
                }
                val ping = try {
                    settingsManager.withCheckNetwork {
                        // The regular Xray route can bypass Tor for some destinations in VPN → Tor mode.
                        if (plainTor) vpnStatusManager.measureXrayRtt(15_000) else torRuntime.measureExitRtt(15_000)
                    }
                } catch (_: com.danieldk.splatevpn.data.WifiRequiredException) {
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("Tor", "Tor latency check failed", error)
                    -1L
                }
                val published = currentNetwork == network && vpnStatusManager.updateTorRttIfCurrent(session, ping ?: -1L)
                if (!published || ping == null) {
                    health.reset()
                    probeIntervalMs = 5_000L
                    continue
                }
                val healthy = ping > 0L || vpnStatusManager.downBytesPerSec.value >= 16_384L
                probeIntervalMs = if (healthy) 15_000L else 5_000L
                if (plainTor) {
                    val orHealthy = torRuntime.isOrConnHealthy()
                    when (health.evaluateEscalation(network, currentNetwork, healthy, orHealthy)) {
                        TorRecoveryAction.NONE -> Unit
                        TorRecoveryAction.ROTATE_CIRCUIT -> {
                            appLogManager.w("Tor", "HTTPS check failed while bridge ORCONN is healthy; rotating Exit circuit (NEWNYM)")
                            torRuntime.closeActiveCircuits()
                            torRuntime.newIdentity()
                        }
                        TorRecoveryAction.HOT_ROTATE_BRIDGE -> {
                            appLogManager.w("Tor", "Repeated HTTPS failure; attempting hot bridge rotation via SETCONF")
                            if (!torRuntime.rotateNextBridgeHot()) {
                                torRuntime.reportTrafficFailure(blameBridge = !orHealthy)
                                return@launch
                            }
                        }
                        TorRecoveryAction.RESTART_TUNNEL -> {
                            appLogManager.w("Tor", "HTTPS checks failed; rebuilding Tor connection (orHealthy=$orHealthy)")
                            torRuntime.reportTrafficFailure(blameBridge = !orHealthy)
                            return@launch
                        }
                    }
                }
            }
        }
    }

    private fun startTorMonitor() {
        torMonitorJob?.cancel()
        torRecoveryBudget.started()
        torMonitorJob = serviceScope.launch(Dispatchers.Main.immediate) {
            torRuntime.state.first { it.phase == TorPhase.FAILED || it.phase == TorPhase.STOPPED }
            if (!usingTor || isStopping.get() || !isServiceActive) return@launch
            val previousStartup = startupJob
            startupJob = serviceScope.launch {
                previousStartup?.join()
                vpnMutex.withLock {
                    if (!usingTor || isStopping.get() || !isServiceActive ||
                        torRuntime.state.value.phase == TorPhase.RUNNING
                    ) return@withLock
                    val settings = torRepository.load()
                    if (!settings.enabled || torRepository.storageError.value != null) {
                        vpnStatusManager.setState(VpnState.FAILED, "Tor configuration changed")
                        cleanupAndStopLocked()
                        return@withLock
                    }
                    reloadVpnLocked()
                }
            }
        }
    }

    private fun startLanMonitor() {
        lanMonitorJob?.cancel()
        lanMonitorJob = null
        if (!settingsManager.isShareLanEnabled()) return
        lanMonitorJob = serviceScope.launch {
            var missingTicks = 0
            while (isActive && isServiceActive && !isStopping.get()) {
                delay(3_500L)
                try {
                    if (!settingsManager.isShareLanEnabled()) return@launch
                    if (vpnStatusManager.state.value != VpnState.CONNECTED) continue
                    val currentBound = preparedLanAccess?.bindAddress
                    val selectedInterface = settingsManager.getLanInterface()
                    val desired = LanShareManager.selectEndpoint(lanShareManager.getActiveLanEndpoints(), selectedInterface)
                    if (desired?.ipAddress == currentBound) {
                        missingTicks = 0
                        continue
                    }
                    if (desired == null) {
                        missingTicks++
                        if (missingTicks < 2) continue
                    } else {
                        missingTicks = 0
                        delay(600L)
                        if (!isActive || isStopping.get() || !settingsManager.isShareLanEnabled()) return@launch
                        val stabilized = LanShareManager.selectEndpoint(lanShareManager.getActiveLanEndpoints(), settingsManager.getLanInterface())
                        if (stabilized?.ipAddress != desired.ipAddress || stabilized?.ipAddress == preparedLanAccess?.bindAddress) {
                            continue
                        }
                    }
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    if (nowMs - lastLanAutoReloadAtMs < 10_000L) continue
                    if (vpnStatusManager.state.value != VpnState.CONNECTED || isStopping.get()) continue
                    lastLanAutoReloadAtMs = nowMs
                    val detail = desired?.let { "${it.displayName}: ${it.ipAddress}" } ?: "интерфейс отключён"
                    appLogManager.i("LAN", "Обнаружено изменение LAN-сети ($currentBound -> $detail), обновляем прокси...")
                    withContext(Dispatchers.Main.immediate) { requestRecoveryReload() }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SplateVpn", "LAN monitor tick failed: ${e.message}")
                }
            }
        }
    }

    private fun startAiDnsMonitor() {
        aiDnsMonitorJob?.cancel()
        if (usingTor) return
        aiDnsMonitorJob = serviceScope.launch {
            val states = combine(vpnStatusManager.state, settingsManager.networkPreferences, physicalNetworkFlow) { _, _, _ ->
                aiDnsMonitorConfig()
            }.distinctUntilChanged()
            monitorAiDns(states, check = { expected ->
                try {
                    val node = serverRepository.getActiveServerSync()
                    if (node == null ||
                        expected.viaVpn && (expected.serverId != node.id || expected.vpnRoute == null ||
                            expected.vpnRoute.node != com.danieldk.splatevpn.data.QuickServerSelection.profile(node))) null
                    else {
                        appLogManager.d("AiDnsMonitor", "Проверка SmartDNS: ${expected.choice.providerKey}, VPN=${expected.viaVpn}")
                        aiDnsAutoSelector.findFailover(expected.choice, viaVpn = expected.viaVpn, vpnRoute = expected.vpnRoute)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    appLogManager.w("AiDnsMonitor", "Проверка SmartDNS прервана; настройки сохранены")
                    null
                }
            }, apply = { expected, replacement ->
                withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    if (aiDnsMonitorConfig() == expected && !aiDnsAutoSelector.state.value.running &&
                        settingsManager.canUseNetworkSettings()) {
                        settingsManager.setAiSmartDnsChoice(replacement.choice)
                        aiDnsAutoSelector.clearAutomaticSwitchResult()
                        appLogManager.i("AiDnsMonitor", "Автопереключение SmartDNS: ${expected.choice.providerKey} → ${replacement.choice.providerKey}, TLS=${replacement.choice.tlsFragment}")
                        requestRecoveryReload()
                    }
                }
            })
        }
    }

    private fun startAutoSelectObserver() {
        autoSelectObserverJob?.cancel()
        if (usingTor) return
        autoSelectObserverJob = serviceScope.launch {
            combine(settingsManager.isAutoSelectFlow, settingsManager.balancerPreferences) { enabled, prefs -> enabled to prefs }
                .distinctUntilChanged()
                .drop(1)
                .collect { (isEnabled, prefs) ->
                    when (vpnStatusManager.state.value) {
                        VpnState.CONNECTED -> startAutoBalancerJob()
                        VpnState.RECONNECTING -> {
                            if (isEnabled && prefs.monitorsConnection) {
                                startBackgroundServerRecovery()
                            } else {
                                recoveryJob?.cancel()
                                recoveryJob = null
                            }
                        }
                        else -> {}
                    }
                }
        }
    }

    private suspend fun handleNodeUnhealthyLocked(node: ServerNode, reason: String): Boolean {
        val session = vpnStatusManager.sessionToken
        val selectionRevision = settingsManager.selectionRevision()
        val upstream = physicalNetworkFlow.value
        fun stillCurrent() = canRecoverServers(VpnState.CONNECTED, session, selectionRevision) && physicalNetworkFlow.value == upstream

        if (!stillCurrent()) return false
        if (serverRepository.selectedServer.first()?.let { com.danieldk.splatevpn.data.QuickServerSelection.profile(it) } !=
            com.danieldk.splatevpn.data.QuickServerSelection.profile(node)) return false
        appLogManager.w("SplateVpn", "⚠️ Узел '${node.name}' не отвечает на проверку связи ($reason)!")

        // Проверяем: доступен ли физический интернет на устройстве
        if (!canProbePhysicalNetwork()) {
            appLogManager.w("SplateVpn", "🌐 Физический интернет недоступен на устройстве. Смена узла '${node.name}' отложена.")
            return false
        }

        if (settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
            IgareckRuntime.isSupported &&
            !usingTor &&
            ChainProxyConfig.supportsChainingAsTarget(node) &&
            !runCatching { IgareckRuntime.status(this@SplateVpnService).anyRunning }.getOrDefault(false)
        ) {
            appLogManager.w("SplateVpn", "Anti-DPI прокси не активен при проверке '${node.name}'; восстанавливаем Anti-DPI без блокировки серверов.")
            igareckPreparedNetwork = null
            withContext(Dispatchers.Main.immediate) { requestRecoveryReload() }
            return false
        }

        // Circuit Breaker: для аварийного переключения мертвого узла проверяем только минимальный интервал кулдауна
        if (!canAutoSwitch(isDeadNode = true)) {
            appLogManager.w("SplateVpn", "⚡ Автопереключение узла временно отложено (кулдаун активен). Повтор в следующем цикле...")
            return false
        }

        if (!stillCurrent()) return false
        // Recovery owns probe capacity; background optimization/reserve refresh must yield.
        balancerController.cancelStandbyAndOptimization()
        val nextBest = physicalNetworkFlow.whileCurrentNetwork(upstream) {
            serverRepository.autoSelectFastestServer(
                excludeIds = deadServerIds + node.id,
                urgent = true,
                commitSelection = false,
                allowSpeedProbe = false
            )
        }

        if (!stillCurrent()) return false
        // Try a verified standby before spending time diagnosing the failed node.
        // When no replacement works, preserve actionable DNS/fragmentation repairs.
        if (node.id !in deadServerIds) {
            val attributed = serverRepository.recordServerFailure(node, confirmedOtherTunnelWorks = nextBest != null)
            if (!stillCurrent()) return false
            if (attributed) markDeadServer(node.id)
            else {
                // Under whitelists direct non-VPN probes can be blocked even when this node is broken;
                // exclude it temporarily during recovery so we don't immediately re-pick the same node.
                markDeadServer(node.id)
                appLogManager.i("SplateVpn", "Доступность сети вне VPN не подтверждена; узел временно исключён из текущего поиска.")
            }
        }
        serverRepository.updateServerPingIfUnchanged(node, -1L)
        if (nextBest != null && serverRepository.activateAutoCandidate(nextBest, node, ::stillCurrent)) {
            return reloadAfterAutoSwitch(::stillCurrent,
                "Аварийное переключение с узла '${node.name}' на '${nextBest.name}'",
                "Сервер не отвечает · аварийное переключение" to "Server unavailable · emergency failover")
        }
        withContext(Dispatchers.Main.immediate) {
            if (stillCurrent()) {
                appLogManager.w("SplateVpn", "Альтернативных рабочих узлов не найдено на данный момент.")
                vpnStatusManager.setState(VpnState.RECONNECTING, "Сервера не найдены. Поиск…")
                updateNotification("Splate VPN", "Сервера не найдены. Поиск…")
                startBackgroundServerRecovery()
                postConnectDiagnosticJob?.cancel()
                postConnectDiagnosticJob = serviceScope.launch {
                    if (!tunnelHealthAdvisor.checkDnsFailure()) tunnelHealthAdvisor.checkFragmentationFailure()
                }
            }
        }
        return false
    }

    internal fun canRecoverServers(state: VpnState, session: Long, selectionRevision: Long): Boolean =
        !isStopping.get() && isServiceActive && vpnStatusManager.state.value == state &&
            (state != VpnState.CONNECTED || physicalNetworkFlow.value == appliedPhysicalNetwork) &&
            vpnStatusManager.sessionToken == session && settingsManager.selectionRevision() == selectionRevision &&
            settingsManager.isAutoSelectServer() && settingsManager.getBalancerPreferences().monitorsConnection &&
            settingsManager.areChecksAllowed()

    private fun startBackgroundServerRecovery() = balancerController.startBackgroundServerRecovery()

    internal suspend fun prepareIgareckDuringRecovery(
        activeNode: ServerNode?,
        requireTargetEligibility: Boolean,
        recovering: () -> Boolean
    ): Boolean {
        if (settingsManager.getChainProxyConfig().mode != ChainProxyMode.IGARECK || !IgareckRuntime.isSupported) {
            return true
        }
        if (requireTargetEligibility && activeNode != null && !ChainProxyConfig.supportsChainingAsTarget(activeNode)) {
            return true
        }
        return try {
            val prepared = igareck.prepare(activeNode, allowTuning = { false }, waitForWifi = true) { progress ->
                if (recovering()) {
                    vpnStatusManager.setState(VpnState.RECONNECTING, progress, preserveSession = true)
                }
            }
            if (recovering()) {
                igareckPreparedNetwork = prepared
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IgareckPreparationException) {
            val message = error.message ?: IGARECK_START_FAILED
            if (recovering()) {
                vpnStatusManager.setState(VpnState.RECONNECTING, message, preserveSession = true)
                updateNotification("Splate VPN", message)
            }
            false
        }
    }

    private fun startIgareckRecoveryLocked() {
        if (recoveryJob?.isActive == true || isStopping.get() || !isServiceActive) return
        fun recovering() = !isStopping.get() && isServiceActive && vpnStatusManager.state.value == VpnState.RECONNECTING

        recoveryJob = serviceScope.launch {
            appLogManager.i("SplateVpn", "Запущено фоновое восстановление Anti-DPI...")
            var attempt = 0
            while (isActive && recovering()) {
                attempt++
                delay(when {
                    attempt <= 2 -> 2_000L
                    attempt <= 5 -> 5_000L
                    else -> 10_000L
                })
                if (!recovering()) break
                if (settingsManager.getChainProxyConfig().mode != ChainProxyMode.IGARECK || !IgareckRuntime.isSupported) {
                    withContext(Dispatchers.Main.immediate) { requestRecoveryReload() }
                    break
                }
                if (!hasUsablePhysicalNetwork()) {
                    vpnStatusManager.setState(VpnState.RECONNECTING, "Ожидание сети…", preserveSession = true)
                    updateNotification("Splate VPN", "Ожидание сети…")
                    continue
                }
                val activeNode = if (usingTor) torNode else serverRepository.getActiveServerSync()
                try {
                    val ready = prepareIgareckDuringRecovery(
                        activeNode, requireTargetEligibility = false, recovering = ::recovering
                    )
                    if (ready && recovering()) {
                        appLogManager.i("SplateVpn", "Anti-DPI восстановлен в фоне; возобновляем VPN-туннель.")
                        withContext(Dispatchers.Main.immediate) { requestRecoveryReload() }
                        break
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w("SplateVpn", "Anti-DPI recovery attempt failed", error)
                }
            }
        }
    }

    internal suspend fun reloadAfterAutoSwitch(stillCurrent: () -> Boolean, message: String,
                                              reason: Pair<String, String>): Boolean =
        withContext(Dispatchers.Main.immediate) {
            if (!stillCurrent()) return@withContext false
            recordAutoSwitch()
            appLogManager.i("SplateVpn", message)
            insights.note(reason.first, reason.second)
            vpnStatusManager.publishFailoverNotice(message)
            requestRecoveryReload()
            true
        }

    private fun reloadVpn(tuneIgareck: Boolean = false) {
        if (isStopping.get() && !isRestarting.get()) return
        // A reload that replaces startup must join the same cancellable command chain.
        if (startupJob?.isActive == true || isRestarting.get()) {
            restartConnectionMode()
            return
        }
        startupJob = serviceScope.launch {
            reloadVpnInternal(tuneIgareck)
        }
    }

    private fun restartConnectionMode() {
        isRestarting.set(true)
        isStopping.set(true)
        val previousStartup = startupJob
        previousStartup?.cancel()
        startupJob = serviceScope.launch {
            try {
                previousStartup?.join()
                vpnMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    cleanupAndStopLocked(stopService = false)
                    currentCoroutineContext().ensureActive()
                    isStopping.set(false)
                    isRestarting.set(false)
                    torRecoveryBudget.reset()
                    startVpnLocked()
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                isRestarting.set(false)
            }
        }
    }

    private suspend fun reloadVpnInternal(tuneIgareck: Boolean) = vpnMutex.withLock {
        reloadVpnLocked(tuneIgareck)
    }

    private suspend fun reloadVpnLocked(tuneIgareck: Boolean = false) {
        if (isStopping.get()) return
        val wantVpnOverTor = !usingTor && settingsManager.getChainProxyConfig().isVpnOverTorActive
        val torSettings = torRepository.load()
        if (torSettings.enabled != usingTor || wantVpnOverTor != usingVpnOverTor) {
            cleanupAndStopLocked(stopService = false)
            currentCoroutineContext().ensureActive()
            isStopping.set(false)
            startVpnLocked()
            return
        }

        // If TUN interface is not established or tProxyService is dead, perform a fresh start
        if (vpnInterface == null || tProxyService == null) {
            appLogManager.i("SplateVpn", "Туннель не активен, выполняется полная инициализация...")
            startVpnLocked()
            return
        }

        val previousServerId = vpnStatusManager.connectedServerId
        try {
            val previousNode = if (usingTor) torNode else serverRepository.getActiveServerSync()
            if (previousNode == null) {
                appLogManager.e("SplateVpn", "Сервер не выбран! Остановка VPN.")
                cleanupAndStopLocked()
                return
            }
            val restartingTor = usingTor && torRuntime.state.value.phase != TorPhase.RUNNING
            val startupState = if (restartingTor) VpnState.RECONNECTING else VpnState.STARTING_CORE
            val preserveSession = previousServerId == null || previousNode.id == previousServerId
            vpnStatusManager.setState(startupState, preserveSession = preserveSession)
            if (settingsManager.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
                (usingTor || ChainProxyConfig.supportsChainingAsTarget(previousNode))
            ) {
                try {
                    igareckPreparedNetwork = igareck.prepare(previousNode, allowTuning = {
                        tuneIgareck && !isStopping.get()
                    }, waitForWifi = true) { progress ->
                        vpnStatusManager.setState(startupState, progress, preserveSession = preserveSession)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IgareckPreparationException) {
                    currentCoroutineContext().ensureActive()
                    val message = e.message ?: IGARECK_START_FAILED
                    appLogManager.w("SplateVpn", "Anti-DPI временно недоступен при переключении/смене сети ($message); ожидание восстановления без остановки VPN.")
                    igareckPreparedNetwork = null
                    vpnStatusManager.setState(VpnState.RECONNECTING, message, preserveSession = preserveSession)
                    updateNotification("Splate VPN", message)
                    startIgareckRecoveryLocked()
                    return
                }
            } else if (settingsManager.getChainProxyConfig().mode != ChainProxyMode.IGARECK ||
                (!usingTor && !ChainProxyConfig.supportsChainingAsTarget(previousNode))
            ) {
                igareckPreparedNetwork = null
                if (runCatching { igareck.stopIfIdle() }.getOrDefault(false)) {
                    appLogManager.i(
                        "SplateVpn",
                        "Anti-DPI остановлен при переключении на '${previousNode.name}' [${previousNode.protocol}]"
                    )
                }
            }

            // Tor must wait for its upstream proxy. Background Anti-DPI recovery also resumes here.
            val activeNode = if (restartingTor) {
                check(torRepository.storageError.value == null) { "Tor configuration changed" }
                check(torRecoveryBudget.crashed()) { "Tor reconnect limit reached" }
                updateNotification("Tor", notificationText(R.string.notification_starting))
                appLogManager.w("Tor", "Recovering Tor without releasing the VPN interface")
                delay(1_000L * torRecoveryBudget.failures)
                val port = try {
                    torRuntime.start(torSettings, upstreamSocks = settingsManager.getChainProxyConfig().localSocksOrNull())
                } catch (error: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    throw IllegalStateException(torRuntime.state.value.error ?: "Tor reconnect timed out", error)
                }
                val credentials = torRuntime.socksCredentials
                previousNode.copy(
                    port = port,
                    uuid = credentials?.password.orEmpty(),
                    encryption = credentials?.username.orEmpty()
                ).also { torNode = it }
            } else previousNode
            val canMakeBeforeBreak = !usingTor && !usingVpnOverTor &&
                !settingsManager.isShareLanEnabled() &&
                vpnInterface != null &&
                xrayCoreManager.isRunning()
            val configJson = generateXrayConfig(
                activeNode,
                isReload = true,
                busySocksPort = if (canMakeBeforeBreak) xrayCoreManager.currentSocksPort() else null
            )
            val mtu = tunnelMtu()
            val perAppList = settingsManager.getPerAppPackages()
            val isGlobal = settingsManager.isGlobalAppProxy()
            val dnsProvider = settingsManager.getDnsProvider()

            val started = if (canMakeBeforeBreak && preparedLanAccess == null) {
                // Keep routing through the old core until its replacement accepts connections.
                xrayCoreManager.swapCore(
                    configJson = configJson,
                    replaceBusySocksPort = { busyPort ->
                        generateXrayConfig(activeNode, isReload = true, busySocksPort = busyPort)
                    }
                ) {
                    writeHevConfig(mtu)
                    rebindOrSetupVpnInterface(
                        perAppList = perAppList,
                        isGlobal = isGlobal,
                        dnsProvider = dnsProvider,
                        mtu = mtu
                    )
                }
            } else {
                // Fallback stop-then-start path (LAN share fixed ports, Tor, VPN+Tor, or dead core).
                val previousBridge = tProxyService
                tProxyService = null
                stopTProxySafely(previousBridge)

                LocalProxyAccess.revoke(localProxyRuntimeToken)
                localProxyRuntimeToken = null
                xrayCoreManager.stopCore()

                val launched = xrayCoreManager.startCore(configJson) { busyPort ->
                    generateXrayConfig(activeNode, isReload = true, busySocksPort = busyPort)
                }
                if (launched) {
                    if (usingVpnOverTor) {
                        startTorOverVpnLocked(activeNode, forceRestart = true)
                    }
                    writeHevConfig(mtu)
                    rebindOrSetupVpnInterface(
                        perAppList = perAppList,
                        isGlobal = isGlobal,
                        dnsProvider = dnsProvider,
                        mtu = mtu
                    )
                }
                launched
            }
            if (!started) {
                appLogManager.e("SplateVpn", "Не удалось перезапустить ядро Xray при смене узла!")
                vpnStatusManager.setState(VpnState.FAILED, "Xray restart failed during reload")
                cleanupAndStopLocked(inactiveState = VpnState.FAILED)
                return
            }

            val vpnFd = vpnInterface
            if (vpnFd == null) {
                appLogManager.e("SplateVpn", "Ошибка: TUN интерфейс не был создан при переключении узла!")
                vpnStatusManager.setState(VpnState.FAILED, "TUN interface creation failed during reload")
                cleanupAndStopLocked(inactiveState = VpnState.FAILED)
                return
            }

            LocalProxyAccess.revoke(localProxyRuntimeToken)
            localProxyRuntimeToken = LocalProxyAccess.publish(
                preparedLocalProxyAccess,
                socksPort = preparedSocksPort,
                dnsProbePort = preparedDnsProbePort,
                dnsCheckCredentials = preparedDnsCheckCredentials
            ) { xrayCoreManager.isRunning() }
            confirmActiveRouting()
            vpnStatusManager.connectedServerProfile = activeNode
            vpnStatusManager.connectedServerId = activeNode.id
            liveConnectionTracker.setActiveServerName(activeNode.name)
            vpnStatusManager.setTorTrafficActive(usingTor || usingVpnOverTor)
            recoveryJob?.cancel()
            recoveryJob = null
            vpnStatusManager.setState(VpnState.CONNECTED)
            if (restartingTor) startTorMonitor()
            if (!usingTor && !usingVpnOverTor) {
                vpnStatusManager.seedInitialRtt(activeNode.ping)
            }
            com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(this)
            com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(this)
            SplateTileService.requestUpdate(this)
            if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)) {
                TvSystemHelpers.updateHomeScreenChannel(this, connected = true, serverLabel = activeNode.name, pingMs = activeNode.ping)
            }
            startAutoBalancerJob()
            startLanMonitor()

            // 4. Reset and refresh IP geolocation details and ping
            val displayName = if (usingVpnOverTor) "${activeNode.name} → Tor" else activeNode.name
            startStatsMonitor(displayName)
            updateNotification(notificationText(com.danieldk.splatevpn.R.string.notification_connected, displayName), notificationText(com.danieldk.splatevpn.R.string.notification_changed))
            vpnStatusManager.resetIpDetails()
            launchPostConnectChecks(activeNode, isSwitch = true)
            appLogManager.i("SplateVpn", "Узел успешно переключен: [${activeNode.name}]")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            appLogManager.e("SplateVpn", "Ошибка при переключении узла: ${e.message}", e)
            vpnStatusManager.setState(VpnState.FAILED, e.message)
            cleanupAndStopLocked()
        }
    }

    private var preparedTemporaryEntries: List<com.danieldk.splatevpn.data.TemporaryException> = emptyList()
    private var appliedTemporaryEntries: List<com.danieldk.splatevpn.data.TemporaryException> = emptyList()
    private var appliedNetworkKind: String? = null
    @Volatile internal var appliedPhysicalNetwork: PhysicalNetworkState? = null
    private var preparedPhysicalNetwork: PhysicalNetworkState? = null
    private var tunAddressSlot: Int = 0
    private var preparedDomainRules: String = "[]"
    private var preparedNetworkPreferences: Map<String, *>? = null
    @Volatile internal var preparedProofConfiguration: List<Any> = emptyList()
    private var preparedIncludedApps: Int? = null
    private var preparedExcludedApps = 0

    private fun confirmActiveRouting() {
        appliedSubscriptionRules = preparedSubscriptionRules
        appliedAdvancedRules = preparedAdvancedRules
        appliedTemporaryEntries = preparedTemporaryEntries
        val preparedNetwork = preparedPhysicalNetwork
        if (appliedPhysicalNetwork != null && preparedNetwork?.network != null && preparedNetwork != appliedPhysicalNetwork) {
            // A server recovery can finish the handover before the transport monitor reports it.
            lastNetworkHandoverReloadAtMs = android.os.SystemClock.elapsedRealtime()
        }
        appliedPhysicalNetwork = preparedNetwork
        multiEgressFailover.retain(preparedRoutes.flatMap { r -> (r.targets + r.candidates).map(r::key) }.toSet())
        stallDetector.dedicatedTags = preparedRoutes.filter { it.app && it.selected != null }.map { it.tag }.toSet()
        val failed = preparedRoutes.filter { it.fallback }.map { it.slot }.toSet()
        vpnStatusManager.updateFailedMultiEgressTags(failed)
        insights.exits.value = preparedRoutes.map { route ->
            val node = route.selected
            ExitStatus(route.slot, route.tag, node?.name, node?.ping, route.fallback)
        }
        insights.applied(preparedLinkKey, activeTunConfiguration?.mtu ?: 0, preparedDnsName, preparedRoutes.size, failed.size)
        dnsReserve = preparedDnsReserve
        vpnStatusManager.temporaryDnsProvider.value = preparedDnsReserve?.backup
        val prepared = preparedNetworkPreferences
        vpnStatusManager.confirmRouting(prepared?.takeIf {
            it == com.danieldk.splatevpn.data.NetworkPreferences.capture(settingsManager.preferenceSnapshot())
        }?.let { ActiveRouting(it, preparedIncludedApps, preparedExcludedApps, preparedLanAccess?.bindAddress, preparedDomainRules, xrayCoreManager.activeAssetDirectory?.absolutePath) })
    }

    private fun writeHevConfig(mtu: Int) {
        val credentials = (preparedAppIdentityAccess?.fallback ?: preparedLocalProxyAccess)?.hevYaml().orEmpty()
        File(filesDir, "hev-socks5-tunnel.yaml").writeText(buildString {
            appendLine("tunnel:")
            appendLine("  mtu: $mtu")
            appendLine("  ipv4: 172.19.0.1")
            appendLine("  ipv6: 'fd00::1'")
            appendLine("socks5:")
            appendLine("  port: ${preparedAppIdentityAccess?.port ?: preparedSocksPort}")
            appendLine("  address: ${SplateConstants.XRAY_SOCKS_ADDRESS}")
            appendLine("  udp: 'udp'")
            if (credentials.isNotEmpty()) appendLine(credentials)
            appendLine("misc:")
            appendLine("  connect-timeout: 5000")
            appendLine("  tcp-read-write-timeout: 300000")
            appendLine("  udp-read-write-timeout: 60000")
            appendLine("  limit-nofile: 65535")
            appendLine("  log-level: warn")
        })
    }

    private fun allocateEphemeralLoopbackPort(excluded: Set<Int>): Int {
        repeat(32) {
            val candidate = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
            if (candidate !in excluded) return candidate
        }
        error("Could not allocate a distinct Xray loopback port")
    }

    private fun generateDistinctCredentials(excludedUsernames: Set<String>): LocalProxyCredentials {
        repeat(8) {
            val candidate = LocalProxyCredentials.generate()
            if (candidate.username !in excludedUsernames) return candidate
        }
        return LocalProxyCredentials.generate()
    }

    private suspend fun startTorOverVpnLocked(activeNode: ServerNode, forceRestart: Boolean) {
        val bridge = requireNotNull(preparedVpnOverTor) { "VPN+Tor bridge is not prepared" }
        // Tor 0.4.9 forbids combining Socks5Proxy with external `ClientTransportPlugin ... socks5`.
        // Since Tor already connects through the encrypted VPN tunnel, direct Tor guards are used without PT bridges.
        val torSettings = torRepository.load().copy(useBridges = false)
        vpnStatusManager.setState(VpnState.STARTING_CORE, "${activeNode.name} → Tor: подключение…")
        updateNotification("${activeNode.name} → Tor", "Tor поверх VPN: подключение к сети…")
        appLogManager.i(
            "Tor",
            "Запуск Tor поверх VPN-сервера '${activeNode.name}' (127.0.0.1:${bridge.upstreamPort})"
        )
        try {
            torRuntime.start(
                settings = torSettings,
                upstreamSocks = com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks(
                    host = "127.0.0.1",
                    port = bridge.upstreamPort,
                    username = bridge.upstreamCredentials.username,
                    password = bridge.upstreamCredentials.password
                ),
                preserveExistingRelay = true,
                forceRestart = forceRestart
            )
        } catch (error: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            // A Tor attempt timeout is a connection failure, including on reload. User cancellation still propagates.
            throw IllegalStateException("Tor connection through the selected VPN server timed out", error)
        }
    }

    private suspend fun generateXrayConfig(activeNode: ServerNode, isReload: Boolean, busySocksPort: Int? = null): String {
        preparedPhysicalNetwork = physicalNetworkFlow.value
        val link = requireNotNull(preparedPhysicalNetwork)
        val fp = currentNetworkFingerprint(link.network)
        preparedLinkKey = if (!usingTor && (fp.startsWith("wifi_") && !fp.endsWith("_unknown") ||
                fp.matches(Regex("mobile_[0-9]{5,}")))) fp
            else "session_" + fp.substringBefore("_") + "_" + link.generation
        if (!isReload) {
            appliedNetworkKind = physicalNetworkKind(preparedPhysicalNetwork?.network)
            appliedNetworkKind?.let { networkBindings.apply(it) }
        }
        preparedTemporaryEntries = temporaryRouting.entries.value
        preparedProofConfiguration = settingsManager.probeConfiguration()
        preparedNetworkPreferences = com.danieldk.splatevpn.data.NetworkPreferences.capture(settingsManager.preferenceSnapshot())
        val routingMode = if (usingTor || usingStandaloneAntiDpi) "global" else settingsManager.getRoutingMode()
        val selectedDns = settingsManager.getDnsProvider()
        preparedDnsReserve = dnsReserve?.takeIf {
            !usingTor && !usingVpnOverTor && it.applies(settingsManager.isDnsRecoveryEnabled(), selectedDns, activeNode.id,
                requireNotNull(preparedPhysicalNetwork).generation)
        }
        val dnsProvider = if (usingTor || usingStandaloneAntiDpi) "cloudflare" else preparedDnsReserve?.backup ?: selectedDns
        preparedDnsName = dnsProvider
        val isFakeDns = usingTor || settingsManager.isFakeDns()
        val xhttpMode = settingsManager.getXhttpMode()
        val bypassAi = !usingTor && !usingStandaloneAntiDpi && settingsManager.isBypassAi()
        val customRoutes = if (usingTor) emptyList() else temporaryRouting.domainRoutes(settingsManager.getCustomRoutes())
        preparedLocalProxyAccess = settingsManager.localProxyAccess()
        val wellKnownPorts = setOf(SplateConstants.XRAY_SOCKS_PORT, SplateConstants.DNS_CHECK_SOCKS_PORT, SplateConstants.XRAY_LAN_HTTP_PORT)
        if (!isReload || preparedSocksPort in wellKnownPorts || busySocksPort != null) {
            preparedSocksPort = allocateEphemeralLoopbackPort(wellKnownPorts + listOfNotNull(busySocksPort))
        }
        preparedDnsProbePort = if (usingTor || preparedLocalProxyAccess != null) null else {
            allocateEphemeralLoopbackPort(wellKnownPorts + preparedSocksPort)
        }
        preparedDnsCheckCredentials = if (usingTor || preparedLocalProxyAccess == null) null else {
            generateDistinctCredentials(setOfNotNull(preparedLocalProxyAccess?.username))
        }
        val subscriptions = if (usingTor) emptyList() else subscriptionDao.getAllSubscriptionsSync()
        val subscriptionRules = if (usingTor) emptyList() else com.danieldk.splatevpn.data.SubscriptionRoutingRules.activeFor(
            activeNode, subscriptions)
        preparedSubscriptionRules = if (usingTor) null else SubscriptionRulesSnapshot.applied(activeNode.id, subscriptionRules)
        val advancedRules = if (usingTor) emptyList() else com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(settingsManager.advancedRoutingJson())
        preparedAdvancedRules = com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(advancedRules)
        val packages = com.danieldk.splatevpn.data.AdvancedRoutingRules.packageNames(advancedRules).toSet()
        AppFlowIdentityResolver.validatePackages(this, packages)
        preparedAppIdentityAccess = if (packages.isEmpty()) null else {
            check(SplateTunBridge.identityApiVersion() >= 1) {
                "TUN-модуль не поддерживает правила приложений; установите полную совместимую сборку Splate"
            }
            AppIdentityCoreCompatibility.ensureCompatible(this, requireNotNull(xrayCoreManager.getXrayBinary()) {
                "Не найдено ядро Xray для проверки правил приложений"
            })
            val appPort = if (preparedLocalProxyAccess != null) {
                preparedSocksPort
            } else {
                allocateEphemeralLoopbackPort(wellKnownPorts + setOfNotNull(preparedSocksPort, preparedDnsProbePort))
            }
            val reserved = setOfNotNull(preparedLocalProxyAccess?.username, preparedDnsCheckCredentials?.username)
            AppIdentityAccess(appPort, packages, generateDistinctCredentials(reserved))
        }
        preparedAppIdentityResolver = preparedAppIdentityAccess?.let { AppFlowIdentityResolver(this, it) {
            appLogManager.w("AppRouting", "Android не смог однозначно определить владельца соединения. " +
                "Такой поток отклонён, чтобы не обходить правила приложений.")
        } }
        preparedLanAccess = if (settingsManager.isShareLanEnabled()) {
            val interfaces = lanShareManager.getActiveLanEndpoints()
            val selectedInterface = settingsManager.getLanInterface()
            val endpoint = LanShareManager.selectEndpoint(interfaces, selectedInterface)
            if (endpoint == null) {
                appLogManager.w("LAN", "Выбранный LAN-интерфейс недоступен; прокси раздачи отключён до появления сети")
            } else {
                appLogManager.i("LAN", "Раздача LAN привязана к ${endpoint.displayName}: HTTP ${endpoint.httpProxyString}, SOCKS5 ${endpoint.socksProxyString}")
            }
            endpoint?.let { LanAccess(it.ipAddress, "splate", settingsManager.getLanPassword(), settingsManager.isLanAuthenticationEnabled()) }
        } else null

        val logPrefix = if (isReload) "Бесшовное переключение ядра на узел" else "Запуск VPN: Узел"
        appLogManager.i(
            "SplateVpn",
            "$logPrefix: '${activeNode.name}' [${activeNode.address}:${activeNode.port}], " +
                    "Протокол='${activeNode.protocol}/${activeNode.network}', Безопасность='${activeNode.security}', " +
                    "SNI='${activeNode.sni}', Host='${activeNode.host}', Path='${activeNode.path}', " +
                    "Режим='$routingMode', DNS='$dnsProvider', FakeDNS=$isFakeDns, BypassAI=$bypassAi, CustomRoutes=${customRoutes.size}"
        )

        val userFragmentEnabled = settingsManager.isTlsFragmentEnabled()
        val storedAdaptiveProfile = if (!usingTor && !userFragmentEnabled) serverRepository.adaptiveFragmentProfile(activeNode.id) else null
        val adaptiveFragment = storedAdaptiveProfile != null
        val effectiveTlsFragment = !usingTor && (userFragmentEnabled || adaptiveFragment)
        val fragmentLength = storedAdaptiveProfile?.length ?: settingsManager.getTlsFragmentLength()
        val fragmentInterval = storedAdaptiveProfile?.interval ?: settingsManager.getTlsFragmentInterval()
        val fragmentPackets = storedAdaptiveProfile?.packets ?: settingsManager.getTlsFragmentPackets()

        val availableServers = if (usingTor) emptyList() else serverRepository.allServers.first()
        val chainConfig = settingsManager.getChainProxyConfig()
        val resolvedChainFront = if (usingTor) null else chainConfig.resolveFrontOutbound(activeNode, availableServers)
        if (!usingTor && chainConfig.isLocalSocksActive && resolvedChainFront == null) {
            appLogManager.w(
                "SplateVpn",
                "Цепочный прокси (${chainConfig.mode.id}) пропущен для узла '${activeNode.name}' [${activeNode.protocol}]"
            )
        }

        preparedVpnOverTor = if (usingVpnOverTor) {
            val usedPorts = wellKnownPorts + setOfNotNull(
                preparedSocksPort,
                preparedDnsProbePort,
                preparedAppIdentityAccess?.port
            )
            val existingBridge = preparedVpnOverTor
            val upstreamPort = if (isReload && existingBridge != null && existingBridge.upstreamPort !in usedPorts) {
                existingBridge.upstreamPort
            } else {
                allocateEphemeralLoopbackPort(usedPorts)
            }
            val upstreamCreds = if (isReload && existingBridge != null) {
                existingBridge.upstreamCredentials
            } else {
                LocalProxyCredentials.generate()
            }
            val (exitPort, exitCreds) = torRuntime.prepareExitRelay()
            com.danieldk.splatevpn.data.VpnOverTorConfig(
                upstreamPort = upstreamPort,
                upstreamCredentials = upstreamCreds,
                exitPort = exitPort,
                exitCredentials = exitCreds
            )
        } else {
            null
        }

        val multiEgress = settingsManager.getMultiEgressConfig()
        val disabledSources = subscriptions.filterNot { it.enabled }.mapTo(hashSetOf()) { it.id }
        val disabledNodes = settingsManager.disabledServerIds.value
        val selectionTime = System.currentTimeMillis()
        val sessionPings = serverRepository.sessionPingResults.value
        val egressServers = if (!multiEgress.isEnabled && advancedRules.none { it.targetServerId != null }) {
            emptyList()
        } else availableServers.filter {
            it.subId !in disabledSources && settingsManager.isServerEnabled(it, disabledNodes, selectionTime)
        }.map { it.withSessionPing(sessionPings) }
        val measurementsSnapshot = if (multiEgress.isEnabled) {
            candidatePerformance.freshSnapshot(egressServers) - deadServerIds
        } else emptyMap()
        val routes = mutableListOf<EgressRoute>()
        val backups = settingsManager.readReserves()
        val autoPool by lazy {
            egressServers.asSequence().filter { it.id != activeNode.id && it.id !in deadServerIds &&
                MultiEgressConfig.isXrayCompatible(it) }.sortedBy { if (it.ping > 0) it.ping else Long.MAX_VALUE }
                .take(8).toList()
        }
        fun route(slot: String, preferred: ServerNode?, app: Boolean = false,
                  goal: com.danieldk.splatevpn.data.BalancerGoal? = null,
                  pool: List<ServerNode> = emptyList()): ServerNode {
            val backup = egressServers.firstOrNull {
                it.id == backups[slot] && it.id != activeNode.id && it.id != preferred?.id &&
                    MultiEgressConfig.isXrayCompatible(it)
            }
            val plan = EgressRoute(slot, requireNotNull(preparedPhysicalNetwork).generation,
                listOfNotNull(preferred, backup), null, app, preferred, goal,
                if (preferred != null) emptyList() else if (app) pool else if (goal != null) autoPool else emptyList()).choose(multiEgressFailover)
            routes += plan
            return plan.selected ?: activeNode
        }
        fun service(tag: String, id: String, goal: com.danieldk.splatevpn.data.BalancerGoal): ServerNode? {
            if (usingTor || id.isBlank()) return null
            if (id == activeNode.id) return activeNode
            val node = MultiEgressConfig.resolveNode(id, goal, activeNode, egressServers, measurementsSnapshot)
            return route(tag, node, goal = goal.takeIf { id == MultiEgressConfig.AUTO_SERVER_ID })
        }
        val aiEgressNode = service(MultiEgressConfig.AI_OUTBOUND_TAG, multiEgress.aiServerId, com.danieldk.splatevpn.data.BalancerGoal.AI)
        val videoEgressNode = service(MultiEgressConfig.VIDEO_OUTBOUND_TAG, multiEgress.videoServerId, com.danieldk.splatevpn.data.BalancerGoal.YOUTUBE)
        val discordEgressNode = service(MultiEgressConfig.DISCORD_OUTBOUND_TAG, multiEgress.discordServerId, com.danieldk.splatevpn.data.BalancerGoal.DISCORD)
        val telegramEgressNode = service(MultiEgressConfig.TELEGRAM_OUTBOUND_TAG, multiEgress.telegramServerId, com.danieldk.splatevpn.data.BalancerGoal.TELEGRAM)
        val streamingEgressNode = service(MultiEgressConfig.STREAMING_OUTBOUND_TAG, multiEgress.streamingServerId, com.danieldk.splatevpn.data.BalancerGoal.TWITCH)
        val proofNetwork = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(this)
        val proofs = serverRepository.verifiedDelays.value
        val groupConfig = settingsManager.probeConfiguration()
        val favorites = settingsManager.getFavoriteServerIds()
        val groups = mutableMapOf<String, List<ServerNode>>()
        val routedRules = advancedRules.map { rule ->
            if (!rule.enabled || !MultiEgressConfig.isAppRule(rule) || rule.targetServerId == activeNode.id) rule
            else {
                val id = requireNotNull(rule.targetServerId)
                val dynamic = id.startsWith("@")
                val pool = groups.getOrPut(id) {
                    egressServers.filter { n ->
                        n.id != activeNode.id && MultiEgressConfig.isXrayCompatible(n) &&
                            MultiEgressConfig.group(id, n, favorites, if (id.startsWith("@country:"))
                                measurementsSnapshot[n.id]?.country ?: serverRepository.rememberedCountry(n, selectionTime) else null)
                    }.sortedBy { n -> n.ping.takeIf { it > 0 } ?: Long.MAX_VALUE }
                }
                val target = if (!dynamic) pool.firstOrNull() else pool.filter { n ->
                    n.id !in deadServerIds && !serverRepository.qualityTracker.isQuarantined(n.id) &&
                        proofs[n.id]?.readyForFailover(n, proofNetwork, groupConfig, selectionTime) == true
                }.minByOrNull { proofs[it.id]?.delayMs ?: Long.MAX_VALUE }
                rule.copy(targetServerId = route(rule.id, target, app = true,
                    pool = if (dynamic) pool.take(8) else emptyList()).id)
            }
        }
        preparedRoutes = routes

        val warpOutId = settingsManager.getWarpOutServerId()
        val warpOutNode = if (!usingTor && warpOutId.isNotBlank()) {
            availableServers.firstOrNull { it.id == warpOutId && it.id != activeNode?.id }
        } else null

        preparedHasOtherRoutes = customRoutes.any { it.second == "direct" } ||
            advancedRules.any { it.enabled && it.outbound == "direct" } ||
            subscriptionRules.any { it["outboundTag"]?.asString == "direct" }
        preparedHasMultiEgress = advancedRules.any { it.enabled && it.targetServerId != null } ||
            aiEgressNode != null ||
            videoEgressNode != null ||
            discordEgressNode != null ||
            telegramEgressNode != null ||
            streamingEgressNode != null

        // Never expose an unauthenticated Xray gRPC StatsService listener on loopback TCP.
        preparedStatsApiPort = null

        val generated = xrayConfigGenerator.generate(
            com.danieldk.splatevpn.vpn.xray.XrayConfigRequest(
                node = activeNode,
                mode = routingMode,
                routingRegion = settingsManager.getRoutingRegion(),
                socksPort = preparedSocksPort,
                dnsProbePort = preparedDnsProbePort,
                dnsCheckCredentials = preparedDnsCheckCredentials,
                enableSniffing = settingsManager.isEnableSniffing(),
                routeOnlySniffing = settingsManager.isRouteOnlySniffing(),
                blockQuic = settingsManager.isBlockQuic(),
                blockIpv6 = settingsManager.isBlockIpv6(),
                adBlocker = settingsManager.isAdBlocker(),
                adTrackerCategories = settingsManager.getAdTrackerCategories(),
                adBlockMatcher = if (settingsManager.isAdBlocker()) adFilters.prepareMatcher() else null,
                adBlockAllowlist = settingsManager.getAdBlockAllowlist(),
                dnsProvider = dnsProvider,
                customDohUrl = settingsManager.getCustomDohUrl(),
                isFakeDns = isFakeDns,
                xhttpModeOverride = xhttpMode,
                bypassAi = bypassAi,
                aiRoutingMode = settingsManager.getAiRoutingMode(),
                aiDnsProvider = settingsManager.getAiDnsProvider(),
                aiTlsFragment = settingsManager.isAiTlsFragmentEnabled(),
                customRoutes = customRoutes,
                enableTlsFragment = effectiveTlsFragment,
                tlsFragmentLength = fragmentLength,
                tlsFragmentInterval = fragmentInterval,
                tlsFragmentPackets = fragmentPackets,
                tlsMixedSni = !usingTor && settingsManager.isTlsMixedSniEnabled(),
                enableMux = !usingTor && settingsManager.isMuxEnabled(),
                muxConcurrency = settingsManager.getMuxConcurrency(),
                shareLan = preparedLanAccess != null,
                lanAccess = preparedLanAccess,
                localProxyAccess = preparedLocalProxyAccess,
                subscriptionRules = subscriptionRules,
                advancedRules = routedRules,
                appIdentityAccess = preparedAppIdentityAccess,
                allAvailableServers = egressServers,
                chainFront = resolvedChainFront,
                vpnOverTor = preparedVpnOverTor,
                aiEgressNode = aiEgressNode,
                videoEgressNode = videoEgressNode,
                discordEgressNode = discordEgressNode,
                telegramEgressNode = telegramEgressNode,
                streamingEgressNode = streamingEgressNode,
                warpOutNode = warpOutNode,
                // Keep traffic pinned until the service confirms a failure or a sustained improvement.
                // Xray leastPing would otherwise silently change the exit on each new connection.
                egressDns = backups.filterKeys { it.startsWith("dns:") }.mapKeys { it.key.removePrefix("dns:") },
                statsApiPort = preparedStatsApiPort
            )
        )
        val effectiveJson = if (usingTor) {
            TorRoutingPolicy.apply(
                generated.json,
                torDnsPort = torRuntime.activeDnsPort,
                allowIpv6 = torRepository.current().allowIpv6
            )
        } else {
            generated.json
        }
        if (usingTor) {
            val torRoot = com.google.gson.JsonParser.parseString(effectiveJson).asJsonObject
            val torGenerated = generated.copy(json = effectiveJson, root = torRoot)
            appLogManager.i("SplateVpn", "Эффективный выход Xray: ${torGenerated.proxySummary(!activeNode.fullConfigJson.isNullOrBlank())}")
            preparedDomainRules = torGenerated.routingRulesJson()
        } else {
            appLogManager.i("SplateVpn", "Эффективный выход Xray: ${generated.proxySummary(!activeNode.fullConfigJson.isNullOrBlank())}")
            preparedDomainRules = generated.routingRulesJson()
        }
        return effectiveJson
    }

    private fun launchPostConnectChecks(activeNode: ServerNode, isSwitch: Boolean) {
        monitorDnsReturn()
        postConnectCheckJob?.cancel()
        postConnectIpJob?.cancel()
        postConnectDiagnosticJob?.cancel()
        postConnectDiagnosticJob = null
        startTorTrafficChecks()
        val expectedSession = vpnStatusManager.sessionToken
        fun current() = !isStopping.get() && isServiceActive && vpnStatusManager.state.value == VpnState.CONNECTED &&
            vpnStatusManager.connectedServerId == activeNode.id && vpnStatusManager.sessionToken == expectedSession

        watchRoutes(::current)
        // Always resolve egress country/IP immediately after connecting, independent of
        // Wi-Fi-only check policies or 204 health probe timeouts.
        postConnectIpJob = serviceScope.launch(Dispatchers.IO) {
            delay(300)
            if (!current()) return@launch
            vpnStatusManager.fetchCurrentIpDetails()
            if (current() && vpnStatusManager.countryName.value.isBlank()) {
                delay(2500)
                if (current() && vpnStatusManager.countryName.value.isBlank()) {
                    vpnStatusManager.fetchCurrentIpDetails()
                }
            }
            if (current() && !usingTor) {
                vpnStatusManager.exitCountryCode.value?.let { code ->
                    serverRepository.recordObservedExitCountry(activeNode, code)
                }
            }
        }

        if (!settingsManager.areChecksAllowed()) return
        if (usingTor) return
        postConnectCheckJob = serviceScope.launch(Dispatchers.IO) {
            val proofConfiguration = preparedProofConfiguration
            val proofNetwork = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(this@SplateVpnService)
            suspend fun diagnosticStage(label: String, check: suspend () -> Boolean): Boolean {
                val started = android.os.SystemClock.elapsedRealtime()
                appLogManager.i("ConnectionCheck", "$label: проверка начата")
                var outcome = "прервана"
                try {
                    return check().also { outcome = if (it) "причина подтверждена" else "причина не подтверждена" }
                } finally {
                    appLogManager.i("ConnectionCheck", "$label: $outcome, ${android.os.SystemClock.elapsedRealtime() - started} мс")
                }
            }
            try {
                delay(1000)
                val autoSelect = settingsManager.isAutoSelectServer()
                val confirmations = if (autoSelect) {
                    minOf(settingsManager.getBalancerPreferences().failureConfirmations, 2)
                } else {
                    settingsManager.getBalancerPreferences().failureConfirmations
                }
                var receivedSmallResponse = false
                repeat(confirmations) { attempt ->
                    settingsManager.requireChecksNetwork()
                    if (!current() || serverRepository.getActiveServerSync()?.let { com.danieldk.splatevpn.data.QuickServerSelection.profile(it) } !=
                        com.danieldk.splatevpn.data.QuickServerSelection.profile(activeNode)) return@launch
                    val started = android.os.SystemClock.elapsedRealtime()
                    val useTcpDisplay = shouldUseTcpDisplayPing(activeNode)
                    val outcome = com.danieldk.splatevpn.data.NetworkAccessPolicy.withChecks(this@SplateVpnService) {
                        vpnStatusManager.checkTunnel(
                            timeoutMs = 5500,
                            forcePayload = true,
                            publishDisplayRtt = !useTcpDisplay
                        )
                    }
                    receivedSmallResponse = receivedSmallResponse || outcome.smallResponsePassed
                    val healthy = outcome.delayMs > 0
                    val statusText = when {
                        healthy -> "успешна"
                        else -> "ответ или загрузка данных не подтверждены"
                    }
                    appLogManager.i("ConnectionCheck", "Проверка связи ${attempt + 1}/$confirmations: $statusText, ${android.os.SystemClock.elapsedRealtime() - started} мс")
                    if (!current()) return@launch
                    if (healthy) {
                        tunnelHealthAdvisor.clearTransientTunnelFailure(activeNode.id, expectedSession)
                        val realDelay = vpnStatusManager.tunnelRttMsValue
                        if (realDelay > 0) {
                            serverRepository.recordTunnelSuccess(activeNode, realDelay, proofConfiguration, proofNetwork)
                            serverRepository.updateServerPingIfUnchanged(activeNode, realDelay)
                        }
                        val displayPing = measureConnectedDisplayPing(activeNode, realDelay, currentNetwork)
                        if (displayPing > 0) {
                            vpnStatusManager.updateRttIfCurrent(expectedSession, displayPing)
                        }
                        unmarkDeadServer(activeNode.id)
                        if (current() && vpnStatusManager.countryName.value.isBlank() && !vpnStatusManager.isDetectingIp.value) {
                            vpnStatusManager.fetchCurrentIpDetails()
                            if (current() && !usingTor) {
                                vpnStatusManager.exitCountryCode.value?.let { code ->
                                    serverRepository.recordObservedExitCountry(activeNode, code)
                                }
                            }
                        }
                        return@launch
                    }
                    if (attempt + 1 < confirmations) delay(if (attempt == 0) 350 else 500L)
                }
                appLogManager.w("SplateVpn", "Проверки связи через VPN не прошли; причина пока не установлена.")
                tunnelHealthAdvisor.reportUnverifiedConnectivity(activeNode.id, expectedSession)
                if (recoverConnection(activeNode, expectedSession, receivedSmallResponse,
                        "Проверки связи после подключения не прошли") || !current()) return@launch
                // Неблокирующая диагностика: выполняется в фоне, чтобы не задерживать аварийную смену сервера
                if (isPhysicalInternetAlive()) {
                    postConnectDiagnosticJob?.cancel()
                    postConnectDiagnosticJob = serviceScope.launch(Dispatchers.IO) {
                        try {
                            if (!current()) return@launch
                            val isDnsDead = diagnosticStage("DNS", tunnelHealthAdvisor::checkDnsFailure)
                            if (!current()) return@launch
                            if (isDnsDead) return@launch
                            diagnosticStage("Фрагментация", tunnelHealthAdvisor::checkFragmentationFailure)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (e: Exception) {
                            appLogManager.w("ConnectionCheck", "Фоновая диагностика завершилась ошибкой: ${e.message}")
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                appLogManager.i("ConnectionCheck", "Проверка подключения отменена при смене или остановке соединения")
                throw cancelled
            } catch (_: com.danieldk.splatevpn.data.WifiRequiredException) {
                appLogManager.i("ConnectionCheck", "Проверки отложены до подключения Wi-Fi")
            } catch (error: Exception) {
                appLogManager.w("ConnectionCheck", "Проверка подключения прервана: ${error.javaClass.simpleName}")
                if (current()) tunnelHealthAdvisor.reportUnverifiedConnectivity(activeNode.id, expectedSession)
            }
        }
    }

    private val defaultNetworkRequest by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
    }

    private fun physicalNetworkKind(network: Network?): String? =
        physicalNetworkProbe.physicalNetworkKind(network)

    private fun networkCandidate(network: Network, caps: NetworkCapabilities, blocked: Boolean = false) =
        physicalNetworkProbe.networkCandidate(network, caps, blocked)

    private fun getPhysicalNetwork(): Network? =
        physicalNetworkProbe.getPhysicalNetwork()

    internal suspend fun awaitPhysicalNetworkSettled(maxWaitMs: Long = 1_200L) =
        physicalNetworkProbe.awaitPhysicalNetworkSettled(maxWaitMs)

    internal fun canProbePhysicalNetwork(): Boolean =
        physicalNetworkProbe.canProbePhysicalNetwork()

    private fun hasUsablePhysicalNetwork(): Boolean =
        physicalNetworkProbe.hasUsablePhysicalNetwork()

    private suspend fun isPhysicalInternetAlive(): Boolean =
        physicalNetworkProbe.isPhysicalInternetAlive()

    private fun resetPhysicalProbeCache() =
        physicalNetworkProbe.resetPhysicalProbeCache()

    private fun checkPhysicalInternetForStats(rxDelta: Long): Boolean =
        physicalNetworkProbe.checkPhysicalInternetForStats(rxDelta)

    private fun registerNetworkCallback() {
        try {
            if (connectivityManager == null) {
                connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            }
            val cm = connectivityManager ?: return

            unregisterNetworkCallback()

            val callback = object : ConnectivityManager.NetworkCallback() {
                private val candidates = linkedMapOf<Network, PhysicalNetworkCandidate<Network>>()

                private val properties = mutableMapOf<Network, UplinkProperties>()

                override fun onLinkPropertiesChanged(network: Network, link: android.net.LinkProperties) {
                    val next = UplinkProperties(
                        link.dnsServers.mapNotNull { it.hostAddress },
                        link.routes.filter { it.isDefaultRoute }.mapTo(hashSetOf()) { it.toString() },
                        if (Build.VERSION.SDK_INT >= 28 && link.isPrivateDnsActive)
                            link.privateDnsServerName ?: "automatic" else null,
                        if (Build.VERSION.SDK_INT >= 29) link.mtu else 0
                    )
                    synchronized(underlyingNetworkLock) {
                        if (networkCallback !== this || isStopping.get()) return
                        val previous = properties.put(network, next) ?: return
                        if (previous == next || network != currentNetwork || candidates[network]?.usable != true) return
                        // Android may keep the same Network handle after DHCP or Private DNS changes.
                        vpnStatusManager.invalidateNetworkChecks()
                        resetPhysicalProbeCache()
                        physicalNetworkFlow.value = PhysicalNetworkState(network, physicalNetworkFlow.value.generation + 1)
                    }
                    LocalProxyAccess.notifyPhysicalNetworkChanged()
                    tunnelHealthAdvisor.onNetworkChanged()
                    appLogManager.i("NetworkHandover", "Изменились DNS или маршруты активной сети")
                }

                private fun applyUnderlyingSelection(selected: Network?, lossAt: Long? = null) {
                    val changed = synchronized(underlyingNetworkLock) {
                        if (networkCallback !== this || isStopping.get()) return
                        if (selected == currentNetwork) return
                        val action = underlyingNetworkAction(
                            vpnConnected = vpnStatusManager.state.value == VpnState.CONNECTED,
                            usingTor = usingTor,
                            hasSelectedNetwork = selected != null
                        )
                        if (vpnInterface != null && action == UnderlyingNetworkAction.APPLY_IMMEDIATELY) {
                            // Pass null (system default) rather than emptyArray() when offline:
                            // transitioning emptyArray() -> [cellular] can stall ConnectivityService
                            // on Android 12+/OEM builds and leave Telegram stuck in "Waiting for network".
                            if (!setUnderlyingNetworks(selected?.let { arrayOf(it) })) {
                                appLogManager.w("NetworkHandover", "Android declined the upstream update for the current VPN interface")
                            }
                        }
                        vpnStatusManager.invalidateNetworkChecks()
                        resetPhysicalProbeCache()
                        clearDeadServers()
                        if (lossAt != null && isServiceActive) {
                            com.danieldk.splatevpn.data.AppPerformance.stats.lost(lossAt)
                        }
                        currentNetwork = selected
                        true
                    }
                    if (!changed) return
                    tunnelHealthAdvisor.onNetworkChanged()
                    torBridgeProbeRepository.clearCache()
                    if (selected == null) {
                        appLogManager.w("SplateVpn", "Нет доступных физических сетей, ожидание подключения...")
                    } else {
                        appLogManager.i("SplateVpn", "Физическая сеть подключена: $selected")
                    }
                }

                private fun updateUnderlyingNetwork() {
                    try {
                        val selected = synchronized(underlyingNetworkLock) {
                            if (networkCallback !== this || isStopping.get()) return
                            val best = selectPhysicalNetwork(candidates.values.toList(), currentNetwork)
                            val old = currentNetwork
                            if (old != null && best != null && shouldSettleWifi(candidates[old], candidates[best])) {
                                if (wifiPromotionTarget != best || wifiPromotionJob?.isActive != true) {
                                    wifiPromotionJob?.cancel()
                                    wifiPromotionTarget = best
                                    val owner = this
                                    wifiPromotionJob = serviceScope.launch {
                                        delay(1200)
                                        val mobileSamples = insights.link.value.history.samples.takeLast(8)
                                        val key = currentNetworkFingerprint(best)
                                        val wifiSamples = if (key.startsWith("wifi_") && key != "wifi_unknown")
                                            insights.history(key).samples.takeLast(8) else emptyList()
                                        if (wifiSamples.size >= 3 && mobileSamples.size >= 3 &&
                                            currentNetwork == old && !usingTor && !settingsManager.isChecksWifiOnly()) {
                                            val wifi = UplinkSample(wifiSamples)
                                            val mobile = UplinkSample(mobileSamples)
                                            insights.physical.value = mapOf("Wi-Fi" to wifi, "Mobile" to mobile)
                                            if (!preferWifi(wifi, mobile)) {
                                                insights.note("Wi-Fi нестабилен · переход отложен", "Unstable Wi-Fi · handover deferred")
                                                // Never pin cellular indefinitely based on old tunnel measurements.
                                                delay(60_000)
                                            }
                                        }
                                        synchronized(underlyingNetworkLock) {
                                            if (networkCallback === owner && currentNetwork == old &&
                                                selectPhysicalNetwork(candidates.values.toList(), old) == best &&
                                                shouldSettleWifi(candidates[old], candidates[best])) {
                                                applyUnderlyingSelection(best)
                                            }
                                        }
                                    }
                                }
                                old
                            } else {
                                wifiPromotionJob?.cancel()
                                wifiPromotionTarget = null
                                best
                            }
                        }
                        if (selected != null) {
                            networkLostDebounceJob?.cancel()
                            networkLostDebounceJob = null
                            applyUnderlyingSelection(selected)
                            return
                        }
                        if (currentNetwork == null) return
                        // Debounce Wi-Fi -> Cellular attach gaps (typically 1-4s when mobile data is
                        // torn down while on Wi-Fi) so Android and apps like Telegram never see a
                        // spurious offline transition during normal handovers.
                        if (networkLostDebounceJob?.isActive != true) {
                            val callbackSelf = this
                            val lossAt = android.os.SystemClock.elapsedRealtime()
                            networkLostDebounceJob = serviceScope.launch {
                                delay(NETWORK_LOST_DEBOUNCE_MS)
                                synchronized(underlyingNetworkLock) {
                                    if (networkCallback === callbackSelf && !isStopping.get() &&
                                        selectPhysicalNetwork(candidates.values.toList(), currentNetwork) == null
                                    ) applyUnderlyingSelection(null, lossAt)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        appLogManager.w("SplateVpn", "Не удалось обновить физическую сеть: ${e.message}")
                    }
                }

                // API 26+ delivers capabilities immediately after onAvailable. Use that
                // ordered snapshot instead of synchronous queries racing the callback.
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val reportPortal = synchronized(underlyingNetworkLock) {
                        if (networkCallback !== this || isStopping.get()) return
                        val candidate = networkCandidate(network, caps, candidates[network]?.blocked ?: false)
                        candidates[network] = candidate
                        shouldReportPortal(candidate, candidates.values)
                    }
                    if (reportPortal) tunnelHealthAdvisor.inspectNetworkCapabilities(caps)
                    updateUnderlyingNetwork()
                }

                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    synchronized(underlyingNetworkLock) {
                        candidates[network]?.let { candidates[network] = it.copy(blocked = blocked) }
                    }
                    updateUnderlyingNetwork()
                }

                override fun onLost(network: Network) {
                    synchronized(underlyingNetworkLock) {
                        properties.remove(network)
                        candidates.remove(network)
                    }
                    if (network == currentNetwork) appLogManager.w("SplateVpn", "Основная физическая сеть отключена: $network")
                    updateUnderlyingNetwork()
                }
            }
            networkCallback = callback
            cm.registerNetworkCallback(defaultNetworkRequest, callback)
            Log.d("SplateVpn", "Default network callback registered successfully")
        } catch (e: Exception) {
            networkCallback = null
            Log.e("SplateVpn", "Failed to register network callback", e)
        }
    }

    private fun unregisterNetworkCallback() {
        wifiPromotionJob?.cancel()
        wifiPromotionJob = null
        wifiPromotionTarget = null
        networkLostDebounceJob?.cancel()
        networkLostDebounceJob = null
        try {
            networkCallback?.let {
                connectivityManager?.unregisterNetworkCallback(it)
            }
        } catch (e: Exception) {
            Log.w("SplateVpn", "Failed to unregister network callback: ${e.message}")
        }
        networkCallback = null
    }

    private suspend fun stopTProxySafely(bridge: SplateTunBridge?) {
        if (bridge == null) return
        flowResolverStopping.set(true)
        val stopped = withTimeoutOrNull(3_000L) {
            withContext(Dispatchers.IO) {
                try {
                    bridge.stop()
                    true
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Error stopping tProxyService: ${e.message}")
                    false
                }
            }
        }
        if (stopped == null) {
            appLogManager.w("SplateVpn", "Таймаут остановки hev-socks5-tunnel (3с); продолжаем без блокировки службы")
        }
    }

    private fun resolvePerAppRoutingPlan(perAppList: Set<String>, isGlobal: Boolean): PerAppRoutingPlan {
        val chainConfig = settingsManager.getChainProxyConfig()
        val chainExcluded = setOfNotNull(
            chainConfig.takeIf { it.mode == com.danieldk.splatevpn.data.ChainProxyMode.LOCAL_SOCKS && it.excludedPackage.isNotBlank() }
                ?.excludedPackage
        )
        val bypass = temporaryRouting.bypassApps() + chainExcluded
        val include = !isGlobal && settingsManager.getPerAppMode() == "include"
        val effectivePackages = if (isGlobal) bypass else if (include) (perAppList - bypass).ifEmpty { perAppList } else perAppList + bypass
        val effectiveMode = if (include) "include" else "exclude"
        return PerAppRoutingPlan.resolve(isGlobal && bypass.isEmpty(), effectiveMode, effectivePackages, packageName) { appPackage ->
            try { packageManager.getApplicationInfo(appPackage, 0); true }
            catch (_: android.content.pm.PackageManager.NameNotFoundException) { false }
        }
    }

    private suspend fun rebindOrSetupVpnInterface(
        perAppList: Set<String>,
        isGlobal: Boolean,
        dnsProvider: String,
        mtu: Int
    ) {
        val existingTun = vpnInterface
        val plan = resolvePerAppRoutingPlan(perAppList, isGlobal)
        val desired = TunConfiguration(mtu = mtu, usingTor = usingTor, dnsProvider = dnsProvider, plan = plan)
        // Across uplinks, publish a replacement interface so Android clients observing
        // VPN link properties can reopen sessions associated with the previous link.
        if (existingTun != null && activeTunConfiguration == desired && appliedPhysicalNetwork == preparedPhysicalNetwork) {
            val previous = tProxyService
            tProxyService = null
            stopTProxySafely(previous)
            synchronized(underlyingNetworkLock) {
                val physicalNet = currentNetwork
                if (vpnInterface === existingTun) {
                    setUnderlyingNetworks(physicalNet?.let { arrayOf(it) })
                }
            }
            startHevOnInterface(existingTun, plan)
            return
        }
        if (appliedPhysicalNetwork != null && appliedPhysicalNetwork != preparedPhysicalNetwork) {
            tunAddressSlot = (tunAddressSlot + 1) and 1
        }
        setupVpnInterface(
            perAppList = perAppList,
            isGlobal = isGlobal,
            dnsProvider = dnsProvider,
            mtu = mtu
        )
    }

    private suspend fun setupVpnInterface(perAppList: Set<String>, isGlobal: Boolean, dnsProvider: String, mtu: Int) {
        val tunAddr = tunAddressPairForSlot(tunAddressSlot)
        val builder = Builder()
            .setSession("SplateVPN")
            .setMtu(mtu)
            .addAddress(tunAddr.ipv4, 30)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Advertise our virtual resolver, not a public DNS server. Android's automatic
        // Private DNS otherwise upgrades public servers to DoT and bypasses Xray's
        // port-53 interception, including FakeDNS and per-domain Smart DNS selection.
        // The selected upstream provider is configured in XrayConfigGenerator.
        builder.addDnsServer(SplateConstants.TUN_DNS_ADDRESS)

        // Route all IPv4 traffic via a single default route (0.0.0.0/0), avoiding the 33-CIDR
        // split-tunnel route table fingerprint while Xray handles LAN traffic via geoip:private -> direct
        // (and FakeDNS 198.18.0.0/15 is already covered by 0.0.0.0/0).
        try {
            builder.addRoute("0.0.0.0", 0)
        } catch (e: Exception) {
            Log.w("SplateVpn", "Could not add IPv4 default route: ${e.message}")
        }

        // CRITICAL SECURITY FIX: Capture all IPv6 traffic (::/0) into TUN interface.
        // If blockIpv6 is true, Xray core blackholes all IPv6 packets (::/0 -> block)
        // and queryStrategy=UseIPv4 prevents IPv6 DNS resolution.
        // If TUN omitted IPv6, Android OS would route IPv6 directly outside the VPN
        // through mobile operator (MTS/MegaFon/Beeline/Tele2), completely leaking real IP!
        try {
            builder.addAddress(tunAddr.ipv6, 126)
            builder.addRoute("::", 0)
        } catch (e: Exception) {
            Log.w("SplateVpn", "Could not add IPv6 blackhole route: ${e.message}")
        }

        val plan = resolvePerAppRoutingPlan(perAppList, isGlobal)
        if (plan.allowed.isNotEmpty()) {
            var installedCount = 0
            plan.allowed.forEach { appPackage ->
                try { builder.addAllowedApplication(appPackage); installedCount++ }
                catch (_: android.content.pm.PackageManager.NameNotFoundException) { /* Uninstalled after validation. */ }
            }
            check(installedCount > 0) { "Selected VPN applications were removed. Review Applications settings." }
            preparedIncludedApps = installedCount
            preparedExcludedApps = 0
        } else {
            preparedIncludedApps = null
            preparedExcludedApps = 0
            plan.excluded.forEach { appPackage ->
                try {
                    builder.addDisallowedApplication(appPackage)
                    if (appPackage != packageName) preparedExcludedApps++
                }
                catch (_: android.content.pm.PackageManager.NameNotFoundException) { /* No remaining traffic for this package. */ }
            }
        }

        val previousBridge = tProxyService
        tProxyService = null
        stopTProxySafely(previousBridge)

        // Keep the old TUN route installed while HEV is stopped: packets cannot fall
        // through to the physical network during reconfiguration. Android replaces
        // the interface when establish() succeeds; only then release the old descriptor.
        val previousInterface = vpnInterface
        builder.setUnderlyingNetworks(currentNetwork?.let { arrayOf(it) })
        val replacement = builder.establish()
            ?: throw IllegalStateException("VPN interface could not be established")
        synchronized(underlyingNetworkLock) {
            vpnInterface = replacement
            activeTunConfiguration = TunConfiguration(mtu = mtu, usingTor = usingTor, dnsProvider = dnsProvider, plan = plan)
            try {
                previousInterface?.close()
            } catch (e: Exception) {
                Log.w("SplateVpn", "Could not close replaced VPN descriptor: ${e.message}")
            }
        }

        vpnInterface?.let { newInterface ->
            startHevOnInterface(newInterface, plan)
        }

        synchronized(underlyingNetworkLock) {
            val physicalNet = currentNetwork
            if (vpnInterface === replacement) {
                if (!setUnderlyingNetworks(physicalNet?.let { arrayOf(it) })) {
                    appLogManager.w("NetworkHandover", "Android declined the upstream update after TUN setup")
                }
                if (physicalNet != null) appLogManager.i("SplateVpn", "Привязка VPN к физической сети: $physicalNet")
            }
        }
    }

    private fun startHevOnInterface(newInterface: ParcelFileDescriptor, plan: PerAppRoutingPlan) {
        try {
            flowResolverStopping.set(false)
            val hevConfigFile = File(filesDir, "hev-socks5-tunnel.yaml")
            val guardUser = preparedAppIdentityAccess?.fallback?.username ?: preparedLocalProxyAccess?.username
            val appIdentityResolver = preparedAppIdentityResolver as? AppFlowIdentityResolver
            val splitTunnelGuard = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                SplateTunBridge.identityApiVersion() >= 1 &&
                guardUser != null &&
                SplitTunnelFlowGuard.shouldActivate(plan, packageName)
            ) {
                SplitTunnelFlowGuard(
                    context = this,
                    plan = plan,
                    allowedUsername = guardUser,
                    delegate = preparedAppIdentityResolver,
                    onBlockedFlow = { source ->
                        appLogManager.w("SplitTunnel", "Заблокирована попытка обхода Split Tunneling ($source) через привязку к VPN Network.")
                    }
                )
            } else null
            val effectiveResolver = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                SplateTunBridge.identityApiVersion() >= 1 &&
                guardUser != null
            ) {
                val connectivity = getSystemService(ConnectivityManager::class.java)
                val appLabelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
                SplateTunBridge.FlowIdentityResolver { protocol, localAddress, localPort, remoteAddress, remotePort ->
                    if (flowResolverStopping.get()) return@FlowIdentityResolver null
                    val isTcpOrUdp = protocol == android.system.OsConstants.IPPROTO_TCP || protocol == android.system.OsConstants.IPPROTO_UDP
                    val validPorts = localPort in 1..65535 && remotePort in 1..65535
                    if (!isTcpOrUdp || !validPorts) {
                        return@FlowIdentityResolver if (splitTunnelGuard != null || preparedAppIdentityResolver != null) null else guardUser
                    }
                    // Fast path: skip 2x Binder IPC per flow when no per-app rule needs UID and Live Connections UI is closed.
                    if (splitTunnelGuard == null &&
                        preparedAppIdentityResolver == null &&
                        appIdentityResolver == null &&
                        !liveConnectionTracker.hasObservers && !trafficDetails.enabled.value
                    ) {
                        return@FlowIdentityResolver guardUser
                    }
                    // Single-pass UID + packages lookup per flow (replaces up to 3 redundant Binder IPC pairs).
                    var resolvedUid: Int? = null
                    var resolvedPackages: Set<String> = emptySet()
                    try {
                        if (connectivity != null) {
                            val localInet = SplitTunnelFlowGuard.numericAddress(localAddress)
                            val remoteInet = SplitTunnelFlowGuard.numericAddress(remoteAddress)
                            val uid = connectivity.getConnectionOwnerUid(
                                protocol,
                                java.net.InetSocketAddress(localInet, localPort),
                                java.net.InetSocketAddress(remoteInet, remotePort)
                            )
                            resolvedUid = uid
                            if (uid >= android.os.Process.FIRST_APPLICATION_UID || (uid >= 0 && appIdentityResolver != null)) {
                                resolvedPackages = packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
                            }
                        }
                    } catch (_: Exception) {
                        resolvedUid = null
                    }
                    val uid = resolvedUid
                    if (uid == null) {
                        // Fail closed when SplitTunnelFlowGuard or AppFlowIdentityResolver requires identity.
                        if (appIdentityResolver != null) {
                            appIdentityResolver.resolveWithIdentity(-1, emptySet())
                        }
                        return@FlowIdentityResolver if (splitTunnelGuard != null || preparedAppIdentityResolver != null) null else guardUser
                    }
                    val delegateResolve: (() -> String?)? = when {
                        appIdentityResolver != null -> ({ appIdentityResolver.resolveWithIdentity(uid, resolvedPackages) })
                        preparedAppIdentityResolver != null -> ({ preparedAppIdentityResolver?.resolve(protocol, localAddress, localPort, remoteAddress, remotePort) })
                        else -> null
                    }
                    val resolvedUser = if (splitTunnelGuard != null) {
                        splitTunnelGuard.resolveWithIdentity(uid, resolvedPackages, remotePort, delegateResolve)
                    } else if (delegateResolve != null) {
                        delegateResolve()
                    } else {
                        guardUser
                    }
                    if (resolvedUser != null && uid > 0) {
                        val pkg = resolvedPackages.firstOrNull()
                        if (!pkg.isNullOrBlank()) {
                            val label = appLabelCache.getOrPut(pkg) {
                                runCatching {
                                    val info = packageManager.getApplicationInfo(pkg, 0)
                                    packageManager.getApplicationLabel(info).toString()
                                }.getOrDefault(pkg)
                            }
                            trafficDetails.owner(protocol, localPort, remoteAddress, remotePort, pkg)
                            liveConnectionTracker.recordFlowApp(remoteAddress, remotePort, pkg, label)
                        }
                    }
                    resolvedUser
                }
            } else {
                splitTunnelGuard ?: preparedAppIdentityResolver
            }
            tProxyService = SplateTunBridge(newInterface)
            tProxyService?.start(hevConfigFile.absolutePath, effectiveResolver)
            appLogManager.i("SplateVpn", "TUN интерфейс установлен (FD=${newInterface.fd}), hev-socks5-tunnel запущен")
        } catch (e: Exception) {
            appLogManager.e("SplateVpn", "Ошибка при запуске tProxyService: ${e.message}", e)
            throw e
        }
    }

    private fun startStatsMonitor(serverName: String = "") {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            val session = System.currentTimeMillis()
            liveConnectionTracker.onRoute = trafficDetails::route
            val initialStats = tProxyService?.getStats()
            val trafficCounter = com.danieldk.splatevpn.data.NativeTrafficCounter(initialStats)
            var lastSampleTime = android.os.SystemClock.elapsedRealtime()

            val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            val appWidgetManager = runCatching { android.appwidget.AppWidgetManager.getInstance(this@SplateVpnService) }.getOrNull()
            val mainWidgetComponent = android.content.ComponentName(this@SplateVpnService, com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider::class.java)
            val quickWidgetComponent = android.content.ComponentName(this@SplateVpnService, com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider::class.java)
            var tick = 0
            var pausedWhileScreenOff = false
            var lastWidgetSpeedLine: String? = null
            var lastWidgetSpeedTick = 0

            try { while (isActive) {
                val interactiveBeforeSleep = powerManager?.isInteractive != false
                if (interactiveBeforeSleep) {
                    delay(1000)
                } else {
                    withTimeoutOrNull(5_000L) { statsScreenWakeup.receive() }
                }
                try {
                    val stats = tProxyService?.getStats()
                    // Use the same native byte deltas for speed, session totals and history.
                    // UID fallback includes unrelated app traffic and can replay bytes when JNI recovers.
                    val (rxDelta, txDelta) = trafficCounter.sample(stats)
                    val sampleTime = android.os.SystemClock.elapsedRealtime()
                    val elapsedMs = (sampleTime - lastSampleTime).coerceAtLeast(1)
                    val downBytesPerSec = (rxDelta * (1000.0 / elapsedMs)).toLong()
                    val upBytesPerSec = (txDelta * (1000.0 / elapsedMs)).toLong()

                    val downSpeedStr = formatSpeed(downBytesPerSec)
                    val upSpeedStr = formatSpeed(upBytesPerSec)

                    vpnStatusManager.updateSpeeds(
                        up = upSpeedStr,
                        down = downSpeedStr,
                        downBytesPerSec = downBytesPerSec
                    )

                    // Accumulate session bytes for the session traffic display
                    vpnStatusManager.updateSessionBytes(rxDelta = rxDelta, txDelta = txDelta)

                    if (vpnStatusManager.state.value == com.danieldk.splatevpn.vpn.VpnState.CONNECTED) {
                        val now = System.currentTimeMillis()
                        trafficHistory.record(now, elapsedMs, rxDelta, txDelta)
                        runCatching {
                            trafficDetails.record(now, elapsedMs, rxDelta, txDelta, vpnStatusManager.tunnelRttMsValue,
                                session, serverName, liveConnectionTracker::trafficHost)
                        }.onFailure { Log.w("SplateVpn", "Traffic detail sample failed", it) }
                        tunnelHealthAdvisor.inspectTraffic(rxDelta, txDelta, downBytesPerSec, upBytesPerSec, checkPhysicalInternetForStats(rxDelta))
                    }
                    lastSampleTime = sampleTime

                    tick++
                    val screenInteractive = powerManager?.isInteractive != false
                    if (!screenInteractive) {
                        pausedWhileScreenOff = true
                    } else if ((tick % 3 == 0 || pausedWhileScreenOff) && !isStopping.get() && vpnStatusManager.state.value == VpnState.CONNECTED) {
                        val justWoke = pausedWhileScreenOff
                        pausedWhileScreenOff = false
                        val speedLine = "↓ $downSpeedStr  •  ↑ $upSpeedStr"
                        val notifPrefs = settingsManager.getNotificationPreferences()
                        if (justWoke || (!notifPrefs.stealthNotification && notifPrefs.showSpeed)) {
                            val nodeTitle = if (serverName.isNotBlank()) notificationText(com.danieldk.splatevpn.R.string.notification_connected, serverName) else notificationText(com.danieldk.splatevpn.R.string.notification_active)
                            updateNotification(nodeTitle, speedLine, traffic = true)
                        }
                        if (justWoke) {
                            lastWidgetSpeedLine = speedLine
                            lastWidgetSpeedTick = tick
                            if (appWidgetManager?.getAppWidgetIds(mainWidgetComponent)?.isNotEmpty() == true) {
                                com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(this@SplateVpnService)
                            }
                            if (appWidgetManager?.getAppWidgetIds(quickWidgetComponent)?.isNotEmpty() == true) {
                                com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(this@SplateVpnService)
                            }
                        } else if (speedLine != lastWidgetSpeedLine && tick - lastWidgetSpeedTick >= 5) {
                            lastWidgetSpeedLine = speedLine
                            lastWidgetSpeedTick = tick
                            if (appWidgetManager?.getAppWidgetIds(mainWidgetComponent)?.isNotEmpty() == true) {
                                com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.updateSpeedOnly(
                                    this@SplateVpnService, downSpeedStr, upSpeedStr
                                )
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Stats monitor tick failed: ${e.message}")
                }
            } } finally { runCatching { trafficHistory.flush() }; runCatching { trafficDetails.flush() } }
        }
    }

    /**
     * Use end-to-end tunnel RTT by default (including cascades/relays and Real Delay mode).
     * Fall back to direct TCP SYN/ACK display ping only when the user explicitly chose TCP ping mode
     * and no chain proxy is active.
     */
    internal fun shouldUseTcpDisplayPing(node: ServerNode?): Boolean =
        node != null && !usingTor && !usingVpnOverTor && !node.usesUdpTransport &&
            node.fullConfigJson.isNullOrBlank() &&
            settingsManager.getPingMode().equals("tcp", ignoreCase = true) &&
            settingsManager.getChainProxyConfig().mode == ChainProxyMode.OFF &&
            node.address.isNotBlank() && node.port in 1..65535

    internal suspend fun measureConnectedDisplayPing(node: ServerNode, fallbackRtt: Long, physNet: Network?): Long {
        if (!shouldUseTcpDisplayPing(node)) return fallbackRtt
        val tcp = com.danieldk.splatevpn.data.TcpProbe.measure(
            node.address, node.port, timeoutMs = 2500, network = physNet
        )
        return if (tcp > 0L) tcp else fallbackRtt
    }

    internal fun startConnectedLatencyMonitor() {
        latencyMonitorJob?.cancel()
        if (usingTor) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        latencyMonitorJob = serviceScope.launch(Dispatchers.IO) {
            delay(6_000L)
            var wasScreenOff = false
            while (isActive && !isStopping.get() && !usingTor) {
                val state = vpnStatusManager.state.value
                if (state == VpnState.RECONNECTING) {
                    delay(500L)
                    continue
                }
                if (state != VpnState.CONNECTED) break
                val prefs = settingsManager.getBalancerPreferences()
                if (settingsManager.isAutoSelectServer() && prefs.monitorsConnection) break

                val screenInteractive = powerManager?.isInteractive != false
                if (!screenInteractive) {
                    wasScreenOff = true
                    withTimeoutOrNull(30_000L) { latencyScreenWakeup.receive() }
                    continue
                }
                if (wasScreenOff) wasScreenOff = false

                try {
                    val node = vpnStatusManager.connectedServerProfile
                    if (node != null && node.id == vpnStatusManager.connectedServerId &&
                        !speedtestManager.isRunning && settingsManager.areChecksAllowed() && canProbePhysicalNetwork()
                    ) {
                        val probeSession = vpnStatusManager.sessionToken
                        val probeNetwork = currentNetwork
                        val probeSelection = settingsManager.selectionRevision()
                        val proofConfiguration = preparedProofConfiguration
                        val proofNetwork = com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(this@SplateVpnService)
                        fun currentProbe() = !isStopping.get() && isServiceActive &&
                            vpnStatusManager.state.value == VpnState.CONNECTED &&
                            physicalNetworkFlow.value == appliedPhysicalNetwork &&
                            vpnStatusManager.sessionToken == probeSession &&
                            settingsManager.selectionRevision() == probeSelection &&
                            settingsManager.areChecksAllowed() &&
                            currentNetwork == probeNetwork &&
                            vpnStatusManager.connectedServerId == node.id

                        val useTcpDisplay = shouldUseTcpDisplayPing(node)
                        val outcome = vpnStatusManager.checkTunnel(
                            timeoutMs = 5000,
                            forcePayload = false,
                            publishDisplayRtt = !useTcpDisplay
                        )
                        if (outcome.delayMs <= 0 && currentProbe() && settingsManager.isDnsRecoveryEnabled() &&
                            !outcome.smallResponsePassed && !settingsManager.isAutoSelectServer()) {
                            recoverConnection(node, probeSession, false, "Проверка ручного подключения")
                        }
                        if (outcome.delayMs > 0 && currentProbe()) {
                            val currentSession = vpnStatusManager.sessionToken
                            val realDelay = vpnStatusManager.tunnelRttMsValue
                            if (realDelay > 0L) {
                                serverRepository.recordTunnelSuccess(node, realDelay, proofConfiguration, proofNetwork)
                                serverRepository.updateServerPingIfUnchanged(node, realDelay)
                            }
                            val displayPing = measureConnectedDisplayPing(node, realDelay, probeNetwork)
                            if (displayPing > 0L && currentProbe()) {
                                vpnStatusManager.updateRttIfCurrent(currentSession, displayPing)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Connected latency refresh failed: ${e.message}")
                }
                var remainingMs = 15_000L
                while (remainingMs > 0L && isActive && !isStopping.get()) {
                    val step = minOf(remainingMs, 3_000L)
                    delay(step)
                    remainingMs -= step
                    if (powerManager?.isInteractive == false) {
                        wasScreenOff = true
                        break
                    } else if (wasScreenOff) {
                        break
                    }
                }
            }
        }
    }

    /** Health detection is independent of throughput and background optimization work. */
    private fun startAutoBalancerJob() = balancerController.startAutoBalancerJob()

    private fun formatSpeed(bytesPerSec: Long): String {
        return when {
            bytesPerSec < 1024 -> "$bytesPerSec B/s"
            bytesPerSec < 1024 * 1024 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
            else -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        }
    }

    private fun stopVpn() {
        com.danieldk.splatevpn.data.AppPerformance.stats.stop()
        isRestarting.set(false)
        isStopping.set(true)
        flowResolverStopping.set(true)
        networkLostDebounceJob?.cancel()
        networkLostDebounceJob = null
        recoveryJob?.cancel()
        recoveryJob = null
        balancerController.cancelAll()
        postConnectCheckJob?.cancel()
        postConnectCheckJob = null
        postConnectDiagnosticJob?.cancel()
        postConnectDiagnosticJob = null
        aiDnsMonitorJob?.cancel()
        aiDnsMonitorJob = null
        if (vpnStatusManager.state.value != VpnState.FAILED) {
            vpnStatusManager.setState(VpnState.DISCONNECTED)
        }
        val previousStartup = startupJob
        previousStartup?.cancel()
        startupJob = serviceScope.launch {
            previousStartup?.join()
            currentCoroutineContext().ensureActive()
            stopVpnInternal()
        }
    }

    private suspend fun stopVpnInternal() = vpnMutex.withLock {
        cleanupAndStopLocked()
    }

    private suspend fun cleanupAndStopLocked(
        stopService: Boolean = true,
        inactiveState: VpnState = if (stopService) VpnState.DISCONNECTED else VpnState.RECONNECTING
    ) {
        val callerContext = currentCoroutineContext()
        withContext(NonCancellable) {
            try {
                torMonitorJob?.cancel()
                torMonitorJob = null
                torHealthJob?.cancel()
                torHealthJob = null
                aiDnsMonitorJob?.cancel()
                aiDnsMonitorJob = null
                lanMonitorJob?.cancel()
                lanMonitorJob = null
                appLogManager.i("SplateVpn", "Остановка службы VPN и освобождение ресурсов...")
                isServiceActive = false
                preparedSubscriptionRules = null
                appliedSubscriptionRules = null
                preparedAdvancedRules = emptyList()
                appliedAdvancedRules = null
                preparedAppIdentityAccess = null
                preparedAppIdentityResolver = null
                preparedDnsCheckCredentials = null
                preparedDnsProbePort = null
                preparedStatsApiPort = null
                stallDetector.reset()
                pendingRecovery?.cancel()
                dnsRestoreJob?.cancel()
                dnsReserve = null
                vpnStatusManager.temporaryDnsProvider.value = null
                routeWatch?.cancel()
                mtuWatch?.cancel()
                mtuGeneration = -1
                insights.disconnect()
                multiEgressFailover.clearAll()
                vpnStatusManager.updateFailedMultiEgressTags(emptySet())
                com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(this@SplateVpnService)
                com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(this@SplateVpnService)
                SplateTileService.requestUpdate(this@SplateVpnService)
                statsJob?.cancel()
                statsJob = null
                resetPhysicalProbeCache()
                balancerController.cancelAll()
                latencyMonitorJob?.cancel()
                latencyMonitorJob = null
                recoveryJob?.cancel()
                recoveryJob = null
                postConnectCheckJob?.cancel()
                postConnectCheckJob = null
                postConnectIpJob?.cancel()
                postConnectIpJob = null
                postConnectDiagnosticJob?.cancel()
                postConnectDiagnosticJob = null
                autoSelectObserverJob?.cancel()
                autoSelectObserverJob = null
                resetAutoSwitchLimits()
                if (vpnStatusManager.state.value != VpnState.FAILED) {
                    vpnStatusManager.setState(inactiveState)
                }

                unregisterNetworkCallback()
                currentNetwork = null
                igareckPreparedNetwork = null
                if (stopService) {
                    runCatching { withTimeoutOrNull(3_000L) { igareck.stopIfIdle() } }
                }

                val previousBridge = tProxyService
                tProxyService = null
                stopTProxySafely(previousBridge)

                try {
                    LocalProxyAccess.revoke(localProxyRuntimeToken)
                    localProxyRuntimeToken = null
                    xrayCoreManager.stopCore()
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Error stopping Xray core: ${e.message}")
                }

                try {
                    vpnInterface?.close()
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Error closing vpnInterface: ${e.message}")
                }
                vpnInterface = null
                activeTunConfiguration = null

                torRuntime.stop()
                torNode = null
                antiDpiNode = null
                usingTor = false
                usingStandaloneAntiDpi = false
                usingVpnOverTor = false
                preparedVpnOverTor = null

                dnsHealthAdvisor.dismiss()
                // Main also delivers new service commands. Check ownership and stop together so
                // a cancelled cleanup cannot stop a newer startup after releasing resources.
                withContext(Dispatchers.Main.immediate) {
                    if (stopService && callerContext.isActive) {
                        isServiceRunning = false
                        val stopFlag = ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_VPN)
                        stopForeground(stopFlag)
                        stopSelf()
                    }
                }
                Log.d("SplateVpn", "VPN stopped completely.")
            } catch (e: Exception) {
                Log.e("SplateVpn", "Error stopping VPN", e)
            }
        }
    }

    private val destroyTeardownScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onRevoke() {
        Log.w("SplateVpn", "VPN permission revoked by system (e.g. another VPN started)")
        appLogManager.w("SplateVpn", "VPN разрешение отозвано системой (активирован другой VPN). Служба останавливается.")
        isServiceActive = false
        vpnStatusManager.setState(VpnState.DISCONNECTED)
        isStopping.set(true)
        val previous = startupJob
        previous?.cancel()
        if (destroyTeardownScheduled.compareAndSet(false, true)) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch(NonCancellable) {
                previous?.join()
                vpnMutex.withLock {
                    cleanupAndStopLocked(stopService = true)
                }
            }
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        appLogManager.i("SplateVpn", "Service destroyed, VPN=${vpnStatusManager.state.value}, stopping=${isStopping.get()}")
        super.onDestroy()
        isServiceRunning = false
        ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_VPN)
        flowResolverStopping.set(true)
        networkLostDebounceJob?.cancel()
        networkLostDebounceJob = null
        com.danieldk.splatevpn.data.SocketDesyncRuntime.setSocketProtector(null)
        com.danieldk.splatevpn.data.SocketDesyncRuntime.setDatagramSocketProtector(null)
        networkTransitionMonitor?.stop()
        networkTransitionMonitor = null
        screenOnReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOnReceiver = null
        packageInstallReceiver?.let { runCatching { unregisterReceiver(it) } }
        packageInstallReceiver = null
        xrayCoreManager.onCoreUnrecoverableFailure = null
        xrayCoreManager.onCoreRestartedByWatchdog = null
        xrayCoreManager.onXrayLogLine = null
        tunnelHealthAdvisor.onConfirmedTunnelFailure = null
        val socketProtection = awgSocketProtection
        socketProtection?.close()
        awgSocketProtection = null
        // A status-only binding must never connect/disconnect a VPN or reset its UI state.
        if (!hasStartedVpn) {
            serviceScope.cancel()
            return
        }
        LocalProxyAccess.revoke(localProxyRuntimeToken)
        localProxyRuntimeToken = null
        isServiceActive = false
        dnsHealthAdvisor.dismiss()
        if (vpnStatusManager.state.value != VpnState.FAILED) vpnStatusManager.setState(VpnState.DISCONNECTED)
        statsJob?.cancel()
        statsJob = null
        unregisterNetworkCallback()
        currentNetwork = null
        serviceScope.cancel()
        if (!destroyTeardownScheduled.compareAndSet(false, true)) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch(NonCancellable) {
                runCatching { socketProtection?.awaitClosed() }
            }
            return
        }
        // Reserve teardown before another service instance can start the process-wide tunnel.
        CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.UNDISPATCHED) {
            vpnMutex.withLock {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { socketProtection?.awaitClosed() }
                        .onFailure { Log.w("SplateVpn", "Socket protection teardown failed", it) }
                    LocalProxyAccess.revoke(localProxyRuntimeToken)
                    localProxyRuntimeToken = null
                    val previousBridge = tProxyService
                    tProxyService = null
                    stopTProxySafely(previousBridge)
                    runCatching { vpnInterface?.close() }
                        .onFailure { Log.w("SplateVpn", "TUN descriptor close failed", it) }
                    vpnInterface = null
                    activeTunConfiguration = null
                    runCatching { xrayCoreManager.stopCore() }
                        .onFailure { Log.w("SplateVpn", "Xray teardown failed", it) }
                    runCatching { torRuntime.stop() }
                        .onFailure { Log.w("SplateVpn", "Tor teardown failed", it) }
                }
            }
        }
    }

    private val notifications: VpnNotificationController by lazy {
        VpnNotificationController(this, settingsManager, vpnStatusManager)
    }

    private fun notificationText(id: Int, vararg args: Any): String = notifications.text(id, *args)

    private fun createNotificationChannel() = notifications.createChannel()

    private fun buildNotification(title: String, text: String? = null, subText: String? = null, traffic: Boolean = false): Notification =
        notifications.build(title, text, subText, traffic)

    internal fun updateNotification(title: String, text: String? = null, subText: String? = null, traffic: Boolean = false) {
        if (isStopping.get()) return
        notifications.update(title, text, subText, traffic)
    }
}
