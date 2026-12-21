package com.danieldk.splatevpn.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.vpn.LocalProxyCredentials
import com.danieldk.splatevpn.vpn.TunnelProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Singleton
class ServerProbeRepository @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val serverDao: ServerDao,
    private val settingsManager: SettingsManager,
    private val vpnStatusManagerProvider: javax.inject.Provider<com.danieldk.splatevpn.vpn.VpnStatusManager>,
    private val xrayConfigGenerator: com.danieldk.splatevpn.vpn.XrayConfigGenerator,
    private val xrayCoreManagerProvider: javax.inject.Provider<com.danieldk.splatevpn.vpn.XrayCoreManager>,
    private val physicalEvidence: PhysicalFailureEvidence
) {
    private val TAG = "ServerProbeRepository"
    private val ICMP_HOST_REGEX = Regex("^[A-Za-z0-9._:-]{1,253}$")
    private val ICMP_TIME_REGEX = Regex("time=([0-9.]+)")
    private val pingConcurrencyLimit = Semaphore(24)
    private val realDelayGate = ServerProbeGate(MAX_PING_CONCURRENCY)
    private val connectedRealDelaySlots = Semaphore(CONNECTED_REAL_DELAY_MAX_PARALLELISM)
    // Dedicated high-priority gate for the auto-balancer; never starved by bulk UI pings.
    internal val balancerGate = BalancerProbeGate()
    private val realDelayBatch = ServerProbeBatch(
        maxParallelism = {
            val requested = settingsManager.getPingConcurrency()
            val state = vpnStatusManagerProvider.get().state.value
            val vpnActive = state != com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED &&
                state != com.danieldk.splatevpn.vpn.VpnState.FAILED
            val chainCapped = if (settingsManager.getChainProxyConfig().isLocalSocksActive) {
                minOf(requested, ANTI_DPI_PING_PARALLELISM)
            } else requested
            // Cap simultaneous Go Xray probe processes while VPN is active to prevent LMKD/OOM kills.
            if (vpnActive) minOf(chainCapped, CONNECTED_REAL_DELAY_MAX_PARALLELISM) else chainCapped
        },
        reserveForBalancer = {
            val state = vpnStatusManagerProvider.get().state.value
            state != com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED &&
                state != com.danieldk.splatevpn.vpn.VpnState.FAILED
        }
    )
    internal val pingActivity = PingActivity()
    val activePingIds = pingActivity.activeIds
    private val sessionPings = SessionPingResults()
    val sessionPingResults = sessionPings.results
    private val _verifiedDelays = kotlinx.coroutines.flow.MutableStateFlow<Map<String, VerifiedServerDelay>>(emptyMap())
    val verifiedDelays = _verifiedDelays.asStateFlow()
    private val evidenceLock = Any()
    private val profileRevisions = mutableMapOf<String, Long>()
    private var fragmentNetworkKey: Long? = null
    private val probeConfigSeq = java.util.concurrent.atomic.AtomicLong()
    private val networkQualityStore = NetworkQualityStore(context)
    internal fun hasPhysicalInternet(): Boolean = NetworkAccessPolicy.hasPhysicalInternet(context)

    internal fun currentNetworkKey() = synchronized(evidenceLock) {
        val physical = NetworkAccessPolicy.physicalNetwork(context)
        physical?.let { it.networkHandle.takeIf { handle -> handle != 0L } ?: 1L }.also { net ->
            val fp = context.currentNetworkFingerprint(physical)
            qualityTracker.onNetworkChanged(net, fp)
            if (net != fragmentNetworkKey) {
                nodesRequiringFragment.clear()
                nodeFragmentProfiles.clear()
                fragmentNetworkKey = net
                if (fp != "none") {
                    for ((id, rec) in networkQualityStore.snapshotForNetwork(fp)) {
                        fragmentProfileForId(rec.fragmentProfileId)?.let { prof ->
                            nodesRequiringFragment.add(id)
                            nodeFragmentProfiles[id] = prof
                        }
                    }
                }
            }
        }
    }
    companion object {
        const val STANDBY_PROOF_FRESH_MS = 120_000L // 2 minutes maximum validity for warm standby proof
        private const val CONNECTED_REAL_DELAY_MAX_PARALLELISM = 6
        internal const val XRAY_PROBE_MAX_CONCURRENT_PROCESSES = 6
        internal const val BATCH_XRAY_CHUNK_SIZE = 8
        internal const val ANTI_DPI_BATCH_CHUNK_SIZE = 4

        /**
         * Computes `(chunkSize, concurrentChunks)` for multi-outbound Xray batch probes so that
         * `chunkSize * concurrentChunks` never exceeds the user's configured ping concurrency
         * (or tighter runtime caps for Anti-DPI / active VPN / Android TV).
         */
        internal fun batchRealDelayLayout(
            requestedConcurrency: Int,
            isLocalSocks: Boolean,
            vpnActive: Boolean,
            isTv: Boolean = false
        ): Pair<Int, Int> {
            var effective = requestedConcurrency.coerceIn(MIN_PING_CONCURRENCY, MAX_PING_CONCURRENCY)
            if (isLocalSocks) effective = minOf(effective, ANTI_DPI_BATCH_CHUNK_SIZE)
            if (vpnActive) effective = minOf(effective, CONNECTED_REAL_DELAY_MAX_PARALLELISM)
            val maxPerProcess = if (isTv) 4 else BATCH_XRAY_CHUNK_SIZE
            if (isLocalSocks || effective <= maxPerProcess) {
                return minOf(effective, maxPerProcess) to 1
            }
            val concurrentChunks = 2
            val chunkSize = (effective / concurrentChunks).coerceIn(1, maxPerProcess)
            return chunkSize to concurrentChunks
        }
        internal val ADAPTIVE_FRAGMENT_SHORT = FragmentationProfile(
            enabled = true,
            length = "10-20",
            interval = "5-10",
            packets = "tlshello"
        )
        internal val ADAPTIVE_FRAGMENT_PROFILE = FragmentationProfile(
            enabled = true,
            length = "100-200",
            interval = "10-20",
            packets = "tlshello"
        )

        internal fun fragmentProfileId(profile: FragmentationProfile): String =
            if (profile.length == ADAPTIVE_FRAGMENT_SHORT.length) "short" else "standard"

        internal fun fragmentProfileForId(id: String?): FragmentationProfile? = when (id) {
            "short" -> ADAPTIVE_FRAGMENT_SHORT
            "standard" -> ADAPTIVE_FRAGMENT_PROFILE
            else -> null
        }
    }

    internal fun hasFreshTunnelProof(server: ServerNode, maxAgeMs: Long = STANDBY_PROOF_FRESH_MS): Boolean = synchronized(evidenceLock) {
        val network = currentNetworkKey()
        verifiedDelays.value[server.id]?.let {
            it.network == network && it.configuration == settingsManager.probeConfiguration() && it.profile == QuickServerSelection.profile(server) &&
                System.currentTimeMillis() - it.checkedAt in 0..maxAgeMs
        } == true
    }

    internal fun validateImportedProfile(server: ServerNode) {
        xrayConfigGenerator.generateTestConfig(server, socksPort = 10808)
    }

    internal val qualityTracker = ServerQualityTracker(
        clock = { android.os.SystemClock.elapsedRealtime() }
    ).apply { attachPersistentStore(networkQualityStore) }
    private val nodesRequiringFragment = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val nodeFragmentProfiles = java.util.concurrent.ConcurrentHashMap<String, FragmentationProfile>()
    fun requiresTlsFragment(serverId: String): Boolean = nodesRequiringFragment.contains(serverId)
    internal fun adaptiveFragmentProfile(serverId: String): FragmentationProfile? =
        nodeFragmentProfiles[serverId] ?: if (nodesRequiringFragment.contains(serverId)) ADAPTIVE_FRAGMENT_PROFILE else null
    internal fun markRequiresTlsFragment(serverId: String, profile: FragmentationProfile = ADAPTIVE_FRAGMENT_PROFILE) {
        nodesRequiringFragment.add(serverId)
        nodeFragmentProfiles[serverId] = profile
        val fp = runCatching { context.currentNetworkFingerprint() }.getOrDefault("none")
        if (fp != "none") {
            networkQualityStore.updateFragmentProfile(fp, serverId, fragmentProfileId(profile))
        }
    }
    private val nextEphemeralPort = java.util.concurrent.atomic.AtomicInteger(25000)

    private fun allocateFreePort(): Int {
        for (attempt in 0..50) {
            val candidate = nextEphemeralPort.getAndUpdate { if (it >= 60000) 25000 else it + 1 }
            if (com.danieldk.splatevpn.vpn.LocalProxyAccess.isOwnedPort(candidate)) continue
            try {
                java.net.ServerSocket(candidate).use {
                    return candidate
                }
            } catch (_: Exception) {
                // Port occupied, try next
            }
        }
        return try {
            java.net.ServerSocket(0).use { it.localPort }
        } catch (_: Exception) {
            -1
        }
    }

    /** Measures the selected TCP, ICMP or Xray tunnel latency mode. */
    suspend fun testPing(server: ServerNode): Long = NetworkAccessPolicy.withChecks(context) {
        pingActivity.track(server.id) { testPingInternal(server, requirePayload = true) }
    }

    private suspend fun testPingInternal(server: ServerNode, requirePayload: Boolean = true): Long = withContext(Dispatchers.IO) {
        if (!hasPhysicalInternet()) return@withContext server.ping
        // Keep the selected measurement mode consistent before and after connecting.
        // QUIC has no TCP listener to probe; when a frontal/chain proxy (e.g. AntiDPI SOCKS5)
        // is active, probe the real tunnel through the chain instead of direct TCP/ICMP.
        val chainActiveForServer = settingsManager.getChainProxyConfig().isLocalSocksActive &&
            ChainProxyConfig.supportsChainingAsTarget(server)
        if (server.usesUdpTransport || chainActiveForServer) {
            return@withContext testRealDelayGated(server, TunnelProbe.PRIMARY_URL, UI_REAL_DELAY_TIMEOUT_MS, useBalancerGate = false, requirePayload = requirePayload)
        }
        val mode = settingsManager.getPingMode().lowercase()
        if (mode in listOf("real_delay", "http", "real")) {
            return@withContext testRealDelayGated(server, TunnelProbe.PRIMARY_URL, UI_REAL_DELAY_TIMEOUT_MS, useBalancerGate = false, requirePayload = requirePayload)
        }
        val bestPing = when (mode) {
            "icmp" -> testPingIcmp(server)
            else -> testPingTcp(server)
        }
        if (bestPing > 0L || hasPhysicalInternet()) {
            savePingIfUnchanged(server, bestPing)
        }
        bestPing
    }
    suspend fun updateServerPing(serverId: String, ping: Long) = withContext(Dispatchers.IO) {
        savePing(serverId, ping)
    }

    internal suspend fun savePing(serverId: String, ping: Long) {
        serverDao.updatePing(serverId, ping)
        sessionPings.record(serverId, ping)
    }

    internal suspend fun savePingIfUnchanged(server: ServerNode, ping: Long) {
        settingsManager.requireChecksNetwork()
        if (serverDao.updatePingIfUnchanged(server, ping)) sessionPings.record(server.id, ping)
    }

    suspend fun testPingViaXray(
        testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL,
        timeoutMs: Int = 5000
    ): Long = withContext(Dispatchers.IO) {
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, com.danieldk.splatevpn.vpn.LocalProxyAccess.activeSocksPort))
        NetworkAccessPolicy.withChecks(context) {
            com.danieldk.splatevpn.vpn.TunnelProbe.measure(proxy, testUrl, timeoutMs, priority = true,
                credentials = com.danieldk.splatevpn.vpn.LocalProxyAccess.active)
        }
    }

    suspend fun verifyPayloadViaXray(timeoutMs: Int = 3500): Boolean = withContext(Dispatchers.IO) {
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, com.danieldk.splatevpn.vpn.LocalProxyAccess.activeSocksPort))
        NetworkAccessPolicy.withChecks(context) {
            com.danieldk.splatevpn.vpn.TunnelProbe.verifyPayload(
                proxy = proxy,
                timeoutMs = timeoutMs,
                priority = true,
                credentials = com.danieldk.splatevpn.vpn.LocalProxyAccess.active
            )
        }
    }
    /**
     * Полноценный Real Delay (HTTPS Test) для любого узла, независимо от того, подключен VPN или нет.
     * Аналог функции Real Delay / URL Test в Nekobox, v2rayN и Sing-box:
     * Запускает изолированный воркер Xray на свободном порту с реальным протоколом сервера.
     * После HTTPS 204 проверяет загрузку данных больше 16 КиБ через тот же воркер.
     * Возвращает время запроса 204, без времени загрузки проверочного файла.
     *
     * Положительный результат требует успешной загрузки, а не только короткого ответа 204.
     * Ошибка отдельной проверки не доказывает недоступность сервера.
     */
    suspend fun testRealDelay(
        server: ServerNode,
        testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL,
        timeoutMs: Int = UI_REAL_DELAY_TIMEOUT_MS
    ): Long = testRealDelayGated(server, testUrl, timeoutMs, useBalancerGate = false)

    /**
     * Вариант testRealDelay для авто-балансировщика: использует выделенный [BalancerProbeGate]
     * с увеличенным таймаутом, чтобы не конкурировать с UI-пингами за слоты [ServerProbeGate].
     */
    internal suspend fun testRealDelayForBalancer(
        server: ServerNode,
        testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL,
        timeoutMs: Int = BALANCER_URGENT_REAL_DELAY_TIMEOUT_MS
    ): Long = testRealDelayGated(server, testUrl, timeoutMs, useBalancerGate = true)

    private fun canUseAdaptiveTlsFragment(server: ServerNode): Boolean =
        !settingsManager.getChainProxyConfig().isLocalSocksActive &&
            !settingsManager.isTlsFragmentEnabled() &&
            !requiresTlsFragment(server.id) &&
            server.security.lowercase() in setOf("tls", "reality")

    /**
     * Single-process balancer probe: measures Real Delay and, on success, immediately invokes [onVerifiedTunnel]
     * on the same warm Xray process so Speed/Goal qualification never pays a second Xray startup.
     */
    internal suspend fun probeBalancerCandidate(
        server: ServerNode,
        timeoutMs: Int = BALANCER_URGENT_REAL_DELAY_TIMEOUT_MS,
        testUrl: String = com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL,
        requirePayload: Boolean = false,
        onVerifiedTunnel: (suspend (delayMs: Long, port: Int, credentials: com.danieldk.splatevpn.vpn.LocalProxyCredentials?, context: VerifiedTunnelContext) -> Boolean)? = null
    ): Long {
        if (onVerifiedTunnel == null && !requirePayload) return testRealDelayForBalancer(server, testUrl, timeoutMs)
        if (!hasPhysicalInternet()) return -1L
        var checkedNetwork: Long? = null
        var checkedConfiguration: List<Any>? = null
        val adaptive = canUseAdaptiveTlsFragment(server)
        val effectiveTimeoutMs = timeoutMs + antiDpiTimeoutBonusMs(server)
        val fallbackTimeoutMs = minOf(effectiveTimeoutMs, 3000)
        return NetworkAccessPolicy.withChecks(context) {
            balancerGate.withPermit {
                settingsManager.requireChecksNetwork()
                checkedNetwork = NetworkAccessPolicy.physicalNetworkKey(context) ?: return@withPermit -1L
                checkedConfiguration = settingsManager.probeConfiguration()
                pingActivity.track(server.id) {
                    var realDelayPassed = false
                    suspend fun runAttempt(attemptTimeoutMs: Int, fragment: FragmentationProfile?): VerifiedDelayOutcome {
                        var outcome = VerifiedDelayOutcome(-1L, smallResponsePassed = false)
                        var tunnelStarted = false
                        withProbeTunnel(server, fragment) { port, credentials ->
                            tunnelStarted = true
                            val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
                            val measured = measureVerifiedDelay(proxy, testUrl, attemptTimeoutMs, credentials, requirePayload)
                            if (measured.delayMs <= 0L) {
                                if (measured.smallResponsePassed) {
                                    Log.w(TAG, "Server '${server.name}' passed 204 but stalled on 24KB payload check")
                                }
                                outcome = measured
                                return@withProbeTunnel
                            }
                            realDelayPassed = true
                            val delay = measured.delayMs
                            if (fragment != null) {
                                Log.i(TAG, "Server '${server.name}' passed Real Delay with TLS fragment (${fragment.length}) DPI bypass (${delay}ms)")
                                markRequiresTlsFragment(server.id, fragment)
                            }
                            settingsManager.requireChecksNetwork()
                            if (checkedNetwork != currentNetworkKey() || checkedConfiguration != settingsManager.probeConfiguration()) {
                                outcome = VerifiedDelayOutcome(-1L, smallResponsePassed = true)
                                return@withProbeTunnel
                            }
                            savePingIfUnchanged(server, delay)
                            recordTunnelSuccess(server, delay, requireNotNull(checkedConfiguration), checkedNetwork, requirePayload)
                            outcome = if ((onVerifiedTunnel == null || onVerifiedTunnel(delay, port, credentials, VerifiedTunnelContext(requireNotNull(checkedNetwork), requireNotNull(checkedConfiguration)))) &&
                                checkedNetwork == currentNetworkKey() && checkedConfiguration == settingsManager.probeConfiguration()) {
                                measured
                            } else {
                                VerifiedDelayOutcome(-1L, smallResponsePassed = true)
                            }
                        }
                        if (!tunnelStarted) {
                            return VerifiedDelayOutcome(-1L, smallResponsePassed = false, workerStartFailed = true)
                        }
                        return outcome
                    }
                    val result = runAdaptiveProbe(
                        adaptive = adaptive,
                        primary = { runAttempt(effectiveTimeoutMs, null) },
                        retryAdaptive = {
                            val tcpReachable = server.usesUdpTransport ||
                                !server.fullConfigJson.isNullOrBlank() ||
                                TcpProbe.measure(server.address, server.port, 1000) > 0L
                            if (!tcpReachable) {
                                VerifiedDelayOutcome(-1L, smallResponsePassed = false)
                            } else {
                                // Two-stage adaptive DPI escalation: fast compact ClientHello split first, then broader split.
                                val shortRes = runAttempt(minOf(fallbackTimeoutMs, 2400), ADAPTIVE_FRAGMENT_SHORT)
                                if (shortRes.delayMs > 0L || shortRes.smallResponsePassed) shortRes
                                else runAttempt(fallbackTimeoutMs, ADAPTIVE_FRAGMENT_PROFILE)
                            }
                        }
                    )
                    if (result.delayMs > 0L) return@track result.delayMs
                    if (!realDelayPassed) {
                        settingsManager.requireChecksNetwork()
                        if (checkedNetwork == currentNetworkKey() && hasPhysicalInternet()) {
                            savePingIfUnchanged(server, -1L)
                            val reason = when {
                                result.smallResponsePassed -> FailureReason.DPI_PAYLOAD_CUTOFF
                                result.workerStartFailed -> FailureReason.TCP_UNREACHABLE
                                else -> FailureReason.TIMEOUT
                            }
                            recordServerFailure(server, checkedNetwork, reason = reason)
                        }
                    }
                    -1L
                }
            }
        }
    }

    /** Extra time for the SOCKS5 + desync handshake of an external AntiDPI hop. */
    private fun antiDpiTimeoutBonusMs(server: ServerNode): Int =
        if (settingsManager.getChainProxyConfig().isLocalSocksActive && ChainProxyConfig.supportsChainingAsTarget(server)) {
            ANTI_DPI_TIMEOUT_BONUS_MS
        } else 0

    private suspend fun testRealDelayGated(
        server: ServerNode,
        testUrl: String,
        baseTimeoutMs: Int,
        useBalancerGate: Boolean,
        requirePayload: Boolean = true
    ): Long {
        if (!hasPhysicalInternet()) return -1L
        // Only actual startup and network work consume the budget, not waiting for a free slot.
        var checkedNetwork: Long? = null
        var checkedConfiguration: List<Any>? = null
        val timeoutMs = baseTimeoutMs + antiDpiTimeoutBonusMs(server)
        val adaptive = canUseAdaptiveTlsFragment(server)
        val gateTimeoutMs = realDelayOperationBudget(timeoutMs, adaptive, requirePayload = requirePayload) +
            if (adaptive) 1000L else 0L
        val result = NetworkAccessPolicy.withChecks(context) {
            if (useBalancerGate) {
                balancerGate.measure(gateTimeoutMs) {
                    settingsManager.requireChecksNetwork()
                    checkedNetwork = NetworkAccessPolicy.physicalNetworkKey(context) ?: return@measure -1L
                    checkedConfiguration = settingsManager.probeConfiguration()
                    pingActivity.track(server.id) {
                        testRealDelayInternal(server, testUrl, timeoutMs, requirePayload = requirePayload)
                    }
                }
            } else {
                val state = vpnStatusManagerProvider.get().state.value
                val vpnActive = state != com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED &&
                    state != com.danieldk.splatevpn.vpn.VpnState.FAILED
                val runUiProbe: suspend () -> Long = {
                    realDelayGate.measure(gateTimeoutMs) {
                        settingsManager.requireChecksNetwork()
                        checkedNetwork = NetworkAccessPolicy.physicalNetworkKey(context) ?: return@measure -1L
                        checkedConfiguration = settingsManager.probeConfiguration()
                        pingActivity.track(server.id) {
                            testRealDelayInternal(server, testUrl, timeoutMs, requirePayload = requirePayload)
                        }
                    }
                }
                if (vpnActive) connectedRealDelaySlots.withPermit { runUiProbe() } else runUiProbe()
            }
        }
        settingsManager.requireChecksNetwork()
        if (checkedNetwork == null || checkedNetwork != currentNetworkKey() || checkedConfiguration != settingsManager.probeConfiguration()) return -1L
        if (result > 0L) {
            savePingIfUnchanged(server, result)
            recordTunnelSuccess(server, result, requireNotNull(checkedConfiguration), checkedNetwork, requirePayload)
        } else if (hasPhysicalInternet()) {
            savePingIfUnchanged(server, -1L)
            recordServerFailure(server, checkedNetwork)
        }
        return result
    }

    internal suspend fun diagnoseFragmentation(
        serverId: String, active: FragmentationProfile, current: () -> Boolean
    ): Boolean {
        if (!settingsManager.areChecksAllowed()) return false
        val server = serverDao.getSelectedServerSync()?.takeIf { it.id == serverId } ?: return false
        if (server.security.lowercase() !in setOf("tls", "reality")) return false
        return confirmFragmentationMismatch(active, current) { profile ->
            NetworkAccessPolicy.withChecks(context) {
                realDelayGate.measure(realDelayOperationBudget(5000, adaptive = false, requirePayload = true)) {
                    testRealDelayInternal(server, com.danieldk.splatevpn.vpn.TunnelProbe.PRIMARY_URL, 5000, profile, requirePayload = true)
                }
            }
        }
    }

    private suspend fun testRealDelayInternal(
        server: ServerNode,
        testUrl: String,
        timeoutMs: Int,
        fragment: FragmentationProfile? = null,
        requirePayload: Boolean = true
    ): Long {
        suspend fun attempt(attemptTimeoutMs: Int, activeFragment: FragmentationProfile?): VerifiedDelayOutcome =
            withProbeTunnel(server, activeFragment) { port, credentials ->
                val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
                measureVerifiedDelay(proxy, testUrl, attemptTimeoutMs, credentials, requirePayload = requirePayload)
            } ?: VerifiedDelayOutcome(-1L, smallResponsePassed = false, workerStartFailed = true)

        val adaptive = fragment == null && canUseAdaptiveTlsFragment(server)
        var winningAdaptiveProfile: FragmentationProfile? = null
        val outcome = runAdaptiveProbe(
            adaptive = adaptive,
            primary = {
                attempt(timeoutMs, fragment).also {
                    if (it.delayMs <= 0L && it.smallResponsePassed) {
                        Log.w(TAG, "Server '${server.name}' passed 204 but stalled on 24KB payload check")
                    }
                }
            },
            retryAdaptive = {
                val tcpReachable = server.usesUdpTransport ||
                    !server.fullConfigJson.isNullOrBlank() ||
                    TcpProbe.measure(server.address, server.port, 1200) > 0L
                if (!tcpReachable) {
                    VerifiedDelayOutcome(-1L, smallResponsePassed = false)
                } else {
                    val shortAttempt = attempt(minOf(timeoutMs, 2400), ADAPTIVE_FRAGMENT_SHORT)
                    if (shortAttempt.delayMs > 0L) {
                        winningAdaptiveProfile = ADAPTIVE_FRAGMENT_SHORT
                        shortAttempt
                    } else if (shortAttempt.smallResponsePassed) {
                        shortAttempt
                    } else {
                        val stdAttempt = attempt(minOf(timeoutMs, 3000), ADAPTIVE_FRAGMENT_PROFILE)
                        if (stdAttempt.delayMs > 0L) winningAdaptiveProfile = ADAPTIVE_FRAGMENT_PROFILE
                        stdAttempt
                    }
                }
            }
        )
        winningAdaptiveProfile?.let { profile ->
            Log.i(TAG, "Server '${server.name}' passed Real Delay with TLS fragment (${profile.length}) DPI bypass (${outcome.delayMs}ms)")
            markRequiresTlsFragment(server.id, profile)
        }
        return outcome.delayMs
    }

    /** Give the payload check its own bounded deadline once 204 succeeds; only the 204 RTT is displayed. */
    private suspend fun measureVerifiedDelay(
        proxy: Proxy,
        testUrl: String,
        timeoutMs: Int,
        credentials: LocalProxyCredentials?,
        requirePayload: Boolean = true
    ): VerifiedDelayOutcome = measureVerifiedTunnelDelay(
        timeoutMs = timeoutMs,
        requirePayload = requirePayload,
        measureSmall = { budget -> TunnelProbe.measure(proxy, testUrl, budget, credentials = credentials) },
        verifyPayload = { budget -> TunnelProbe.verifyPayload(proxy, budget, credentials = credentials) }
    )

    internal suspend fun <T> withServerTunnel(server: ServerNode, timeoutMs: Long, fragment: FragmentationProfile? = null,
        useBalancerGate: Boolean = false,
        chainConfig: ChainProxyConfig? = null,
        block: suspend (Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?) -> T): T? =
        NetworkAccessPolicy.withChecks(context) {
            val operation: suspend () -> T? = {
                settingsManager.requireChecksNetwork()
                pingActivity.track(server.id) { withProbeTunnel(server, fragment, chainConfig, block) }
            }
            if (useBalancerGate) balancerGate.withSlot(timeoutMs + 2500L, operation)
            else realDelayGate.withSlot(timeoutMs + 2500L, operation)
        }

    private val awgProbeSlots = kotlinx.coroutines.sync.Semaphore(2)
    private val xrayProbeSlots = kotlinx.coroutines.sync.Semaphore(XRAY_PROBE_MAX_CONCURRENT_PROCESSES)
    private suspend fun <T> withProbeTunnel(server: ServerNode, fragment: FragmentationProfile? = null,
        chainConfig: ChainProxyConfig? = null,
        block: suspend (Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?) -> T): T? =
        if (server.isAmneziaWg || server.protocol == "naive" || server.protocol in ExtendedProxy.schemes) {
            awgProbeSlots.withPermit { openProbeTunnel(server, fragment, chainConfig, block) }
        } else {
            xrayProbeSlots.withPermit { openProbeTunnel(server, fragment, chainConfig, block) }
        }

    /**
     * Opens ONE shared Xray process hosting all batch-eligible [servers] routed through [chainConfig]
     * (1:1 SOCKS5 inbound -> outbound per server) and executes [block] concurrently for each server,
     * preserving input order. Reduces Anti-DPI batch tuning from 40 simultaneous Xray processes to <=5.
     */
    internal suspend fun <T> withServerTunnelsBatch(
        servers: List<ServerNode>,
        timeoutMs: Long,
        chainConfig: ChainProxyConfig,
        block: suspend (ServerNode, Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?) -> T
    ): List<T?> {
        if (servers.isEmpty()) return emptyList()
        if (servers.size == 1) {
            val only = servers[0]
            return listOf(withServerTunnel(only, timeoutMs, chainConfig = chainConfig) { port, creds ->
                block(only, port, creds)
            })
        }
        val results = arrayOfNulls<Any>(servers.size)
        val batchableIndexed = ArrayList<Pair<Int, ServerNode>>(servers.size)
        val isolatedIndexed = ArrayList<Pair<Int, ServerNode>>()
        servers.forEachIndexed { idx, node ->
            if (MultiEgressConfig.isXrayCompatible(node) && node.fullConfigJson.isNullOrBlank()) {
                batchableIndexed.add(idx to node)
            } else {
                isolatedIndexed.add(idx to node)
            }
        }
        coroutineScope {
            val batchJob = if (batchableIndexed.size == 1) {
                val (idx, node) = batchableIndexed[0]
                async {
                    results[idx] = withServerTunnel(node, timeoutMs, chainConfig = chainConfig) { port, creds ->
                        block(node, port, creds)
                    }
                }
            } else if (batchableIndexed.isNotEmpty()) {
                async {
                    runSharedAntiDpiBatch(batchableIndexed, timeoutMs, chainConfig, block, results)
                }
            } else null

            val isolatedJobs = isolatedIndexed.map { (idx, node) ->
                async {
                    results[idx] = withServerTunnel(node, timeoutMs, chainConfig = chainConfig) { port, creds ->
                        block(node, port, creds)
                    }
                }
            }
            batchJob?.await()
            isolatedJobs.awaitAll()
        }
        @Suppress("UNCHECKED_CAST")
        return results.map { it as T? }
    }

    private suspend fun <T> runSharedAntiDpiBatch(
        indexedServers: List<Pair<Int, ServerNode>>,
        timeoutMs: Long,
        chainConfig: ChainProxyConfig,
        block: suspend (ServerNode, Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?) -> T,
        out: Array<Any?>
    ) = NetworkAccessPolicy.withChecks(context) {
        realDelayGate.withSlot(timeoutMs + 3_500L) {
            xrayProbeSlots.withPermit {
                withContext(Dispatchers.IO) {
                    settingsManager.requireChecksNetwork()
                    val xrayMgr = xrayCoreManagerProvider.get()
                    xrayMgr.ensureAssetsExtracted()
                    val xrayBin = xrayMgr.getXrayBinary()
                    if (xrayBin == null || !xrayBin.exists()) return@withContext

                    val usedPorts = HashSet<Int>(indexedServers.size * 2)
                    val entries = ArrayList<Pair<Int, com.danieldk.splatevpn.vpn.XrayConfigGenerator.BatchProbeEntry>>(indexedServers.size)
                    for ((idx, server) in indexedServers) {
                        var port = allocateFreePort()
                        var attempts = 0
                        while ((port <= 0 || !usedPorts.add(port)) && attempts++ < 8) {
                            port = allocateFreePort()
                        }
                        if (port <= 0) continue
                        entries.add(
                            idx to com.danieldk.splatevpn.vpn.XrayConfigGenerator.BatchProbeEntry(
                                node = server,
                                socksPort = port,
                                localProxyAccess = com.danieldk.splatevpn.vpn.LocalProxyCredentials.generate(),
                                enableTlsFragment = false,
                                chainFront = chainConfig.resolveFrontOutbound(server)
                            )
                        )
                    }
                    if (entries.isEmpty()) return@withContext

                    val batchConfigFile = java.io.File(
                        context.cacheDir,
                        "xray_adpi_batch_${probeConfigSeq.incrementAndGet()}_${entries.size}.json"
                    )
                    val batchErrFile = java.io.File(
                        context.cacheDir,
                        "${batchConfigFile.nameWithoutExtension}.err"
                    )
                    var process: Process? = null
                    try {
                        val configJson = xrayConfigGenerator.generateBatchTestConfig(
                            entries = entries.map { it.second },
                            xhttpModeOverride = settingsManager.getXhttpMode(),
                            enableMux = settingsManager.isMuxEnabled(),
                            muxConcurrency = settingsManager.getMuxConcurrency(),
                            routingRegion = settingsManager.getRoutingRegion(),
                            tlsMixedSni = settingsManager.isTlsMixedSniEnabled()
                        )
                        val preparedRoot = com.google.gson.JsonParser.parseString(configJson).asJsonObject
                        SmartDnsBootstrap.refresh(context, preparedRoot)
                        batchConfigFile.writeText(preparedRoot.toString())

                        val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", batchConfigFile.absolutePath)
                        pb.directory(context.filesDir)
                        pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
                        pb.environment()["GOMAXPROCS"] = "1"
                        pb.environment()["GOMEMLIMIT"] = "32MiB"
                        pb.environment()["GOGC"] = "50"
                        pb.redirectErrorStream(true)
                        pb.redirectOutput(batchErrFile)
                        process = pb.start()
                        val proc = process!!

                        val probePorts = listOf(entries.first().second.socksPort, entries.last().second.socksPort).distinct()
                        val checkStart = System.nanoTime() / 1_000_000
                        var ready = false
                        var poll = 0
                        while ((System.nanoTime() / 1_000_000) - checkStart < 2_500L && proc.isAlive) {
                            val allOpen = probePorts.all { p ->
                                try { Socket("127.0.0.1", p).use { true } } catch (_: Exception) { false }
                            }
                            if (allOpen) { ready = true; break }
                            kotlinx.coroutines.delay(if (poll++ < 15) 10L else 25L)
                        }

                        if (!ready || !proc.isAlive) {
                            val exitInfo = if (!proc.isAlive) "exit=${runCatching { proc.exitValue() }.getOrNull()}" else "timeout"
                            val rawErr = runCatching { batchErrFile.takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")
                            val errSummary = rawErr.lineSequence()
                                .filter { it.isNotBlank() && !it.contains("is deprecated", ignoreCase = true) }
                                .joinToString(" | ")
                                .take(1000)
                                .ifBlank { rawErr.take(500) }
                            Log.w(TAG, "Anti-DPI batch Xray not ready ($exitInfo, ${entries.size} nodes): $errSummary")
                        }

                        if (ready && proc.isAlive) {
                            coroutineScope {
                                entries.map { (idx, entry) ->
                                    async {
                                        out[idx] = pingActivity.track(entry.node.id) {
                                            block(entry.node, entry.socksPort, entry.localProxyAccess)
                                        }
                                    }
                                }.awaitAll()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: WifiRequiredException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Anti-DPI batch Xray probe failed (${entries.size} nodes): ${e.javaClass.simpleName}: ${e.message}")
                    } finally {
                        process?.let { proc ->
                            runCatching { proc.destroyForcibly() }
                            runCatching { proc.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                            runCatching { proc.outputStream.close() }
                            runCatching { proc.inputStream.close() }
                            runCatching { proc.errorStream.close() }
                        }
                        runCatching { batchConfigFile.delete() }
                        runCatching { batchErrFile.delete() }
                    }
                }
            }
        }
    }

    private suspend fun <T> openProbeTunnel(server: ServerNode, fragment: FragmentationProfile?,
        chainConfig: ChainProxyConfig?, block: suspend (Int, com.danieldk.splatevpn.vpn.LocalProxyCredentials?) -> T): T? = withContext(Dispatchers.IO) {
        val xrayMgr = xrayCoreManagerProvider.get()
        xrayMgr.ensureAssetsExtracted()
        val xrayBin = xrayMgr.getXrayBinary()
        if (xrayBin == null || !xrayBin.exists()) {
            Log.w(TAG, "RealDelay: Xray binary not available; tunnel verification cannot run")
            return@withContext null
        }

        val freePort = allocateFreePort()
        if (freePort <= 0) {
            return@withContext null
        }

        val safeHash = kotlin.math.abs(server.id.hashCode().toLong())
        val seq = probeConfigSeq.incrementAndGet()
        val testConfigFile = java.io.File(context.cacheDir, "xray_test_${freePort}_${seq}_$safeHash.json")
        val testErrFile = java.io.File(context.cacheDir, "xray_test_${freePort}_${seq}_$safeHash.err")
        val localAccess = com.danieldk.splatevpn.vpn.LocalProxyCredentials.generate()

        var process: Process? = null
        var prepared: com.danieldk.splatevpn.vpn.PreparedTransports? = null
        try {
            val userFragmentEnabled = settingsManager.isTlsFragmentEnabled()
            val storedAdaptive = if (fragment == null && !userFragmentEnabled) adaptiveFragmentProfile(server.id) else null
            val effectiveTlsFragment = fragment?.enabled ?: (userFragmentEnabled || storedAdaptive != null)
            val effectiveLength = fragment?.length ?: storedAdaptive?.length ?: settingsManager.getTlsFragmentLength()
            val effectiveInterval = fragment?.interval ?: storedAdaptive?.interval ?: settingsManager.getTlsFragmentInterval()
            val effectivePackets = fragment?.packets ?: storedAdaptive?.packets ?: settingsManager.getTlsFragmentPackets()

            val resolvedChainFront = (chainConfig ?: settingsManager.getChainProxyConfig()).resolveFrontOutbound(server)

            val configJson = xrayConfigGenerator.generateTestConfig(
                node = server,
                socksPort = freePort,
                routingRegion = settingsManager.getRoutingRegion(),
                xhttpModeOverride = settingsManager.getXhttpMode(),
                enableTlsFragment = effectiveTlsFragment,
                tlsFragmentLength = effectiveLength,
                tlsFragmentInterval = effectiveInterval,
                tlsFragmentPackets = effectivePackets,
                tlsMixedSni = settingsManager.isTlsMixedSniEnabled(),
                enableMux = settingsManager.isMuxEnabled(),
                muxConcurrency = settingsManager.getMuxConcurrency(),
                localProxyAccess = localAccess,
                chainFront = resolvedChainFront
            )
            val transports = com.danieldk.splatevpn.vpn.PreparedTransports.prepare(context, configJson)
            prepared = transports
            testConfigFile.writeText(transports.json)

            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", testConfigFile.absolutePath)
            pb.directory(context.filesDir)
            pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
            // Keep isolated probe workers lightweight so bulk pings while VPN is connected never exhaust RAM/threads.
            pb.environment()["GOMAXPROCS"] = "1"
            pb.environment()["GOMEMLIMIT"] = "24MiB"
            pb.environment()["GOGC"] = "50"
            val devNull = java.io.File("/dev/null")
            val redirectedToDevNull = devNull.exists()
            if (redirectedToDevNull) {
                pb.redirectOutput(devNull)
                pb.redirectError(testErrFile)
            } else {
                pb.redirectErrorStream(true)
            }
            process = pb.start()

            if (!redirectedToDevNull) {
                // Fallback stdout drain only on platforms without /dev/null
                val inputStream = process.inputStream
                Thread {
                    try {
                        BufferedReader(InputStreamReader(inputStream)).use { reader ->
                            while (process.isAlive && reader.readLine() != null) { /* drain stdout */ }
                        }
                    } catch (_: Exception) {}
                }.apply {
                    isDaemon = true
                    name = "xray-drain-$freePort"
                    start()
                }
            }

            // Ожидаем готовности SOCKS-порта до 2500мс (выходим сразу при готовности сокета)
            var portReady = false
            val checkStart = System.nanoTime() / 1_000_000
            var pollAttempt = 0
            while ((System.nanoTime() / 1_000_000) - checkStart < 2500L) {
                if (!process.isAlive) break
                try {
                    Socket("127.0.0.1", freePort).use { portReady = true }
                    break
                } catch (e: Exception) {
                    kotlinx.coroutines.delay(if (pollAttempt++ < 15) 8L else 20L)
                }
            }

            if (!portReady || !process.isAlive) {
                val exit = if (process.isAlive) null else runCatching { process.exitValue() }.getOrNull()
                val errSnippet = runCatching {
                    testErrFile.takeIf { it.exists() && it.length() > 0L }?.readLines()
                        ?.firstOrNull { it.isNotBlank() }?.take(180)
                }.getOrNull()
                Log.w(TAG, "Probe worker did not start (proto=${server.protocol}, net=${server.network}, alive=${process.isAlive}, exit=$exit${errSnippet?.let { ", err=$it" }.orEmpty()})")
                return@withContext null
            }

            block(freePort, localAccess)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is WifiRequiredException) throw e
            Log.w(TAG, "Probe failed: ${e.javaClass.simpleName}")
            null
        } finally {
            process?.let { proc ->
                runCatching { proc.destroyForcibly() }
                runCatching { proc.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                runCatching { proc.outputStream.close() }
                runCatching { proc.inputStream.close() }
                runCatching { proc.errorStream.close() }
            }
            runCatching { prepared?.close() }
            runCatching { testConfigFile.delete() }
            runCatching { testErrFile.delete() }
        }
    }

    /**
     * Probes up to [BATCH_XRAY_CHUNK_SIZE] Xray-native servers inside ONE shared Xray process
     * (1:1 SOCKS5 inbound -> outbound per server) to avoid spawning N separate Go runtimes.
     * Non-Xray protocols (AWG/Hysteria2) and raw JSON configs automatically fall back to isolated probes.
     */
    internal suspend fun probeBatchRealDelay(
        servers: List<ServerNode>,
        timeoutMs: Int = UI_REAL_DELAY_TIMEOUT_MS,
        requirePayload: Boolean = false,
        useBalancerGate: Boolean = false,
        onSingleComplete: (ServerNode, Long) -> Unit = { _, _ -> }
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        if (servers.isEmpty() || !hasPhysicalInternet()) return@withContext emptyMap()
        val results = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val (batchable, isolated) = servers.partition {
            MultiEgressConfig.isXrayCompatible(it) && it.fullConfigJson.isNullOrBlank()
        }

        // Probe Xray-native nodes in multi-outbound chunks using 1 Xray process per chunk.
        // Cap chunk size on Android TV boxes (1-2 GB RAM) and when routing through local Anti-DPI SOCKS5.
        val isTv = runCatching { context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) }.getOrDefault(false)
        val isLocalSocks = settingsManager.getChainProxyConfig().isLocalSocksActive
        val chunkSize = when {
            isLocalSocks -> ANTI_DPI_BATCH_CHUNK_SIZE
            isTv -> 4
            else -> BATCH_XRAY_CHUNK_SIZE
        }
        for (chunk in batchable.chunked(chunkSize)) {
            if (!hasPhysicalInternet()) break
            if (chunk.size == 1) {
                val single = chunk.first()
                val delay = testRealDelayGated(single, TunnelProbe.PRIMARY_URL, timeoutMs, useBalancerGate, requirePayload)
                results[single.id] = delay
                onSingleComplete(single, delay)
                continue
            }
            val chunkResults = runSingleXrayBatchChunk(chunk, timeoutMs, requirePayload, useBalancerGate, onSingleComplete)
            results.putAll(chunkResults)
        }

        // Fallback to standard isolated probes for AWG, Hysteria2, and raw JSON profiles.
        if (isolated.isNotEmpty()) {
            coroutineScope {
                isolated.map { server ->
                    async {
                        val delay = testRealDelayGated(server, TunnelProbe.PRIMARY_URL, timeoutMs, useBalancerGate, requirePayload)
                        results[server.id] = delay
                        onSingleComplete(server, delay)
                    }
                }.awaitAll()
            }
        }
        results
    }

    private suspend fun runSingleXrayBatchChunk(
        chunk: List<ServerNode>,
        baseTimeoutMs: Int,
        requirePayload: Boolean,
        useBalancerGate: Boolean,
        onSingleComplete: (ServerNode, Long) -> Unit
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        val xrayMgr = xrayCoreManagerProvider.get()
        xrayMgr.ensureAssetsExtracted()
        val xrayBin = xrayMgr.getXrayBinary()
        if (xrayBin == null || !xrayBin.exists()) return@withContext emptyMap()

        val allocatedEntries = ArrayList<com.danieldk.splatevpn.vpn.XrayConfigGenerator.BatchProbeEntry>(chunk.size)
        val usedPorts = HashSet<Int>()
        val chainConfig = settingsManager.getChainProxyConfig()
        val userFragmentEnabled = settingsManager.isTlsFragmentEnabled()

        for (server in chunk) {
            var port = allocateFreePort()
            var attempts = 0
            while ((port <= 0 || !usedPorts.add(port)) && attempts++ < 8) {
                port = allocateFreePort()
            }
            if (port <= 0) continue
            val storedAdaptive = if (!userFragmentEnabled) adaptiveFragmentProfile(server.id) else null
            val effectiveTlsFragment = userFragmentEnabled || storedAdaptive != null
            allocatedEntries.add(
                com.danieldk.splatevpn.vpn.XrayConfigGenerator.BatchProbeEntry(
                    node = server,
                    socksPort = port,
                    localProxyAccess = com.danieldk.splatevpn.vpn.LocalProxyCredentials.generate(),
                    enableTlsFragment = effectiveTlsFragment,
                    tlsFragmentLength = storedAdaptive?.length ?: settingsManager.getTlsFragmentLength(),
                    tlsFragmentInterval = storedAdaptive?.interval ?: settingsManager.getTlsFragmentInterval(),
                    tlsFragmentPackets = storedAdaptive?.packets ?: settingsManager.getTlsFragmentPackets(),
                    chainFront = chainConfig.resolveFrontOutbound(server)
                )
            )
        }
        if (allocatedEntries.isEmpty()) return@withContext emptyMap()

        val out = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val batchConfigFile = java.io.File(context.cacheDir, "xray_batch_${probeConfigSeq.incrementAndGet()}_${allocatedEntries.size}.json")
        var process: Process? = null
        val gateOp: suspend () -> Unit = {
            settingsManager.requireChecksNetwork()
            val checkedNetwork = NetworkAccessPolicy.physicalNetworkKey(context)
            val checkedConfiguration = settingsManager.probeConfiguration()
            if (checkedNetwork != null) {
                try {
                    val configJson = xrayConfigGenerator.generateBatchTestConfig(
                        entries = allocatedEntries,
                        xhttpModeOverride = settingsManager.getXhttpMode(),
                        enableMux = settingsManager.isMuxEnabled(),
                        muxConcurrency = settingsManager.getMuxConcurrency(),
                        routingRegion = settingsManager.getRoutingRegion(),
                        tlsMixedSni = settingsManager.isTlsMixedSniEnabled()
                    )
                    val preparedRoot = com.google.gson.JsonParser.parseString(configJson).asJsonObject
                    SmartDnsBootstrap.refresh(context, preparedRoot)
                    batchConfigFile.writeText(preparedRoot.toString())

                    val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", batchConfigFile.absolutePath)
                    pb.directory(context.filesDir)
                    pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
                    pb.environment()["GOMAXPROCS"] = "2"
                    pb.environment()["GOMEMLIMIT"] = "40MiB"
                    pb.environment()["GOGC"] = "50"
                    val devNull = java.io.File("/dev/null")
                    if (devNull.exists()) {
                        pb.redirectOutput(devNull)
                        pb.redirectError(devNull)
                    } else {
                        pb.redirectErrorStream(true)
                    }
                    process = pb.start()
                    val proc = process!!
                    if (!devNull.exists()) {
                        val stream = proc.inputStream
                        Thread {
                            runCatching {
                                BufferedReader(InputStreamReader(stream)).use { r ->
                                    while (proc.isAlive && r.readLine() != null) { /* drain */ }
                                }
                            }
                        }.apply { isDaemon = true; name = "xray-batch-drain"; start() }
                    }

                    // Wait until first and last batch SOCKS listeners are bound.
                    val checkStart = System.nanoTime() / 1_000_000
                    var ready = false
                    var poll = 0
                    val probePorts = listOf(allocatedEntries.first().socksPort, allocatedEntries.last().socksPort).distinct()
                    while ((System.nanoTime() / 1_000_000) - checkStart < 3000L && proc.isAlive) {
                        val allOpen = probePorts.all { p ->
                            try { Socket("127.0.0.1", p).use { true } } catch (_: Exception) { false }
                        }
                        if (allOpen) { ready = true; break }
                        kotlinx.coroutines.delay(if (poll++ < 15) 10L else 25L)
                    }

                    if (ready && proc.isAlive) {
                        coroutineScope {
                            allocatedEntries.map { entry ->
                                async {
                                    val server = entry.node
                                    val delay = pingActivity.track(server.id) {
                                        val effectiveTimeout = baseTimeoutMs + antiDpiTimeoutBonusMs(server)
                                        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", entry.socksPort))
                                        val measured = measureVerifiedDelay(
                                            proxy = proxy,
                                            testUrl = TunnelProbe.PRIMARY_URL,
                                            timeoutMs = effectiveTimeout,
                                            credentials = entry.localProxyAccess,
                                            requirePayload = requirePayload
                                        )
                                        if (checkedNetwork == currentNetworkKey() && checkedConfiguration == settingsManager.probeConfiguration()) {
                                            if (measured.delayMs > 0L) {
                                                savePingIfUnchanged(server, measured.delayMs)
                                                recordTunnelSuccess(server, measured.delayMs, checkedConfiguration, checkedNetwork, requirePayload)
                                            } else if (hasPhysicalInternet()) {
                                                savePingIfUnchanged(server, -1L)
                                                val reason = if (measured.smallResponsePassed) FailureReason.DPI_PAYLOAD_CUTOFF else FailureReason.TIMEOUT
                                                recordServerFailure(server, checkedNetwork, reason = reason)
                                            }
                                        }
                                        measured.delayMs
                                    }
                                    out[server.id] = delay
                                    onSingleComplete(server, delay)
                                }
                            }.awaitAll()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: WifiRequiredException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Batch Xray probe failed (${allocatedEntries.size} nodes): ${e.javaClass.simpleName}")
                } finally {
                    process?.let { proc ->
                        runCatching { proc.destroyForcibly() }
                        runCatching { proc.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                        runCatching { proc.outputStream.close() }
                        runCatching { proc.inputStream.close() }
                        runCatching { proc.errorStream.close() }
                    }
                    runCatching { batchConfigFile.delete() }
                }
            }
        }
        val antiDpiBonus = if (chainConfig.isLocalSocksActive) ANTI_DPI_TIMEOUT_BONUS_MS else 0
        val budgetMs = realDelayOperationBudget(baseTimeoutMs + antiDpiBonus, adaptive = false, requirePayload = requirePayload) + 3_000L
        NetworkAccessPolicy.withChecks(context) {
            if (useBalancerGate) balancerGate.withSlot(budgetMs) { gateOp() }
            else realDelayGate.withSlot(budgetMs) { gateOp() }
        }
        // Retry individually with adaptive DPI escalation for any batch node that failed cleanly.
        out
    }

    suspend fun testServersRealDelay(
        servers: List<ServerNode>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = withContext(Dispatchers.IO) {
        settingsManager.requireChecksNetwork()
        if (!hasPhysicalInternet()) return@withContext ServerPingSummary(0, 0)
        val (sponsor, others) = servers.partition { it.subId == SplateConstants.PRESET_SUB_SPONSOR_ID }
        val ordered = sponsor + others
        val available = java.util.concurrent.atomic.AtomicInteger()
        val completed = java.util.concurrent.atomic.AtomicInteger()
        val (batchable, isolated) = ordered.partition {
            MultiEgressConfig.isXrayCompatible(it) && it.fullConfigJson.isNullOrBlank()
        }
        val isLocalSocks = settingsManager.getChainProxyConfig().isLocalSocksActive
        val state = vpnStatusManagerProvider.get().state.value
        val vpnActive = state != com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED &&
            state != com.danieldk.splatevpn.vpn.VpnState.FAILED
        val isTv = runCatching { context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) }.getOrDefault(false)
        val (chunkSize, concurrentChunks) = batchRealDelayLayout(
            requestedConcurrency = settingsManager.getPingConcurrency(),
            isLocalSocks = isLocalSocks,
            vpnActive = vpnActive,
            isTv = isTv
        )
        val chunks = batchable.chunked(chunkSize)
        coroutineScope {
            val chunkSlots = Semaphore(concurrentChunks)
            chunks.map { chunk ->
                launch {
                    chunkSlots.withPermit {
                        probeBatchRealDelay(
                            servers = chunk,
                            timeoutMs = UI_REAL_DELAY_TIMEOUT_MS,
                            requirePayload = false,
                            useBalancerGate = false
                        ) { _, delay ->
                            if (delay > 0L) available.incrementAndGet()
                            onProgress(completed.incrementAndGet(), ordered.size)
                        }
                    }
                }
            }.forEach { it.join() }
            if (isolated.isNotEmpty()) {
                realDelayBatch.measure(isolated) { server ->
                    val delay = testRealDelayGated(server, TunnelProbe.PRIMARY_URL, UI_REAL_DELAY_TIMEOUT_MS, useBalancerGate = false, requirePayload = false)
                    if (delay > 0L) available.incrementAndGet()
                    onProgress(completed.incrementAndGet(), ordered.size)
                }
            }
        }
        ServerPingSummary(ordered.size, available.get())
    }

    /** Probes prefiltered quick-picker candidates and stops launching new probes once [targetWorkingCount] live nodes are found. */
    internal suspend fun testQuickServersRealDelay(
        servers: List<ServerNode>,
        targetWorkingCount: Int = 10
    ): List<ServerNode> = withContext(Dispatchers.IO) {
        settingsManager.requireChecksNetwork()
        if (!hasPhysicalInternet() || servers.isEmpty()) return@withContext emptyList()
        val working = java.util.concurrent.ConcurrentLinkedQueue<ServerNode>()
        val found = java.util.concurrent.atomic.AtomicInteger()
        realDelayBatch.measure(servers) { server ->
            if (found.get() >= targetWorkingCount) return@measure
            val delay = testRealDelayGated(
                server,
                TunnelProbe.PRIMARY_URL,
                UI_REAL_DELAY_TIMEOUT_MS,
                useBalancerGate = false,
                requirePayload = false
            )
            if (delay > 0L) {
                working.add(server.copy(ping = delay))
                found.incrementAndGet()
            }
        }
        working.sortedBy { it.ping }
    }

    suspend fun testAllRealDelays(
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = withContext(Dispatchers.IO) {
        val servers = serverDao.getServersForBulkCheck()
        testServersRealDelay(servers, onProgress)
    }

    private suspend fun testPingIcmp(server: ServerNode): Long = withContext(Dispatchers.IO) {
        val targetHost = server.address.trim().removeSurrounding("[", "]")
        if (targetHost.isEmpty() || targetHost.startsWith("-") || !targetHost.matches(ICMP_HOST_REGEX)) {
            Log.w(TAG, "ICMP Ping skipped for invalid host: ${server.name}")
            return@withContext -1L
        }
        val activeProcess = java.util.concurrent.atomic.AtomicReference<Process?>()
        val bestPing = BoundedNetworkTask.run(2500, onCancel = { activeProcess.get()?.destroyForcibly() }) {
            var ping = -1L
            try {
                val pingBin = if (':' in targetHost) "ping6" else "ping"
                val process = ProcessBuilder(pingBin, "-c", "1", "-W", "2", "--", targetHost).start()
                activeProcess.set(process)
                process.inputStream.bufferedReader().use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val match = ICMP_TIME_REGEX.find(line.orEmpty())
                        if (match != null) {
                            ping = kotlin.math.round(match.groupValues[1].toDouble()).toLong().coerceAtLeast(1L)
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "ICMP Ping failed: ${e.message}")
            } finally {
                activeProcess.getAndSet(null)?.destroyForcibly()
            }
            ping
        } ?: -1L
        if (bestPing == -1L) {
            Log.w(TAG, "ICMP Ping ${server.name}: timeout or unreachable")
        } else {
            Log.d(TAG, "ICMP Ping ${server.name}: ${bestPing}ms")
        }
        bestPing
    }

    private suspend fun testPingTcp(server: ServerNode, timeout: Int = 3000): Long =
        TcpProbe.measure(server.address, server.port, timeout)

    /** Rank verified latency, recent jitter and failures; names and country flags are not evidence. */
    fun calculateEffectivePing(server: ServerNode, rawPing: Long, isCurrentlyActive: Boolean = false): Long =
        qualityTracker.score(server.id, rawPing, isCurrentlyActive)

    fun invalidateServerQuality(serverId: String) = synchronized(evidenceLock) {
        profileRevisions[serverId] = profileRevisions.getOrDefault(serverId, 0L) + 1L
        _verifiedDelays.update { it - serverId }
        nodesRequiringFragment.remove(serverId)
        nodeFragmentProfiles.remove(serverId)
        qualityTracker.forget(serverId)
        sessionPings.record(serverId, 0)
    }

    fun invalidateAllServerQuality() = synchronized(evidenceLock) {
        profileRevisions.keys.toList().forEach { id ->
            profileRevisions[id] = profileRevisions.getOrDefault(id, 0L) + 1L
        }
        _verifiedDelays.value = emptyMap()
        nodesRequiringFragment.clear()
        nodeFragmentProfiles.clear()
        qualityTracker.clear()
    }

    @Volatile
    private var lastVerifiedPruneAt = 0L

    suspend fun recordTunnelSuccess(server: ServerNode, delayMs: Long, checkedConfiguration: List<Any>,
        checkedNetwork: Long?, payloadVerified: Boolean = false) {
        if (delayMs <= 0 || checkedConfiguration != settingsManager.probeConfiguration() || !settingsManager.areChecksAllowed()) return
        val revision = synchronized(evidenceLock) {
            if (checkedNetwork == null || checkedNetwork != currentNetworkKey()) return
            profileRevisions.getOrDefault(server.id, 0L)
        }
        if (serverDao.recordVerificationIfUnchanged(server, System.currentTimeMillis(), successful = true)) {
            synchronized(evidenceLock) {
                if (checkedNetwork != currentNetworkKey() || checkedConfiguration != settingsManager.probeConfiguration() || !settingsManager.areChecksAllowed() ||
                    revision != profileRevisions.getOrDefault(server.id, 0L)) return
                qualityTracker.recordSuccess(server.id, delayMs)
                val now = System.currentTimeMillis()
                val shouldPrune = now - lastVerifiedPruneAt >= 30_000L
                if (shouldPrune) lastVerifiedPruneAt = now
                val payloadAt = if (payloadVerified) now else _verifiedDelays.value[server.id]
                    ?.takeIf { it.readyForFailover(server, checkedNetwork, checkedConfiguration, now) }?.payloadCheckedAt
                val entry = VerifiedServerDelay(QuickServerSelection.profile(server), delayMs, now,
                    requireNotNull(checkedNetwork), checkedConfiguration, payloadAt)
                _verifiedDelays.update { current ->
                    val base = if (shouldPrune && current.size >= 128) {
                        current.filterValues { now - it.checkedAt in 0..QuickServerSelection.FRESH_FOR_MS }
                    } else current
                    base + (server.id to entry)
                }
            }
        }
    }

    suspend fun recordServerFailure(
        server: ServerNode,
        checkedNetwork: Long? = currentNetworkKey(),
        confirmedOtherTunnelWorks: Boolean = false,
        reason: FailureReason = FailureReason.UNKNOWN
    ): Boolean {
        if (!settingsManager.areChecksAllowed()) return false
        val revision = synchronized(evidenceLock) {
            if (checkedNetwork == null || checkedNetwork != currentNetworkKey()) return false
            // Revoke stale success even when the cause cannot be attributed to this server.
            _verifiedDelays.update { current ->
                val proof = current[server.id]
                if (proof?.network == checkedNetwork && proof.profile == QuickServerSelection.profile(server)) current - server.id else current
            }
            profileRevisions.getOrDefault(server.id, 0L)
        }
        val otherTunnelWorks = confirmedOtherTunnelWorks || verifiedDelays.value.any { (id, proof) -> id != server.id &&
            proof.network == checkedNetwork && proof.configuration == settingsManager.probeConfiguration() && System.currentTimeMillis() - proof.checkedAt in 0..5_000L }
        if (!otherTunnelWorks && physicalEvidence.assess(checkedNetwork) != PhysicalEvidence.REACHABLE) return false
        if (checkedNetwork != currentNetworkKey() || !settingsManager.areChecksAllowed()) return false
        if (serverDao.recordVerificationIfUnchanged(server, System.currentTimeMillis(), successful = false)) {
            synchronized(evidenceLock) {
                if (checkedNetwork != currentNetworkKey() || !settingsManager.areChecksAllowed() ||
                    revision != profileRevisions.getOrDefault(server.id, 0L)) return false
                _verifiedDelays.update { current ->
                    val proof = current[server.id]
                    if (proof == null || proof.network == checkedNetwork && proof.profile == QuickServerSelection.profile(server))
                        current - server.id else current
                }
                qualityTracker.recordFailure(server.id, reason)
                return true
            }
        }
        return false
    }

    suspend fun testServersPing(
        servers: List<ServerNode>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = withContext(Dispatchers.IO) {
        settingsManager.requireChecksNetwork()
        if (!hasPhysicalInternet()) return@withContext ServerPingSummary(0, 0)
        val requested = settingsManager.getPingConcurrency()
        val limit = if (settingsManager.getChainProxyConfig().isLocalSocksActive) {
            minOf(requested, ANTI_DPI_PING_PARALLELISM)
        } else {
            requested
        }
        val batchLimit = Semaphore(limit)
        val (sponsor, others) = servers.partition { it.subId == SplateConstants.PRESET_SUB_SPONSOR_ID }
        val ordered = sponsor + others
        val completed = java.util.concurrent.atomic.AtomicInteger()
        val available = java.util.concurrent.atomic.AtomicInteger()
        val next = java.util.concurrent.atomic.AtomicInteger()
        val workers = minOf(limit.coerceAtLeast(1), ordered.size)
        coroutineScope {
            repeat(workers) {
                launch {
                    while (true) {
                        val idx = next.getAndIncrement()
                        if (idx >= ordered.size) break
                        val server = ordered[idx]
                        try {
                            val ping = pingConcurrencyLimit.withPermit {
                                batchLimit.withPermit {
                                    NetworkAccessPolicy.withChecks(context) {
                                        pingActivity.track(server.id) { testPingInternal(server, requirePayload = false) }
                                    }
                                }
                            }
                            if (ping > 0L) available.incrementAndGet()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: WifiRequiredException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Bulk ping skipped server '${server.name}': ${e.javaClass.simpleName}: ${e.message}")
                        } finally {
                            onProgress(completed.incrementAndGet(), servers.size)
                        }
                    }
                }
            }
        }
        ServerPingSummary(servers.size, available.get())
    }

    suspend fun testAllPings(
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = withContext(Dispatchers.IO) {
        val servers = serverDao.getServersForBulkCheck()
        testServersPing(servers, onProgress)
    }

    suspend fun testSubscriptionPings(
        subId: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): ServerPingSummary = withContext(Dispatchers.IO) {
        settingsManager.requireChecksNetwork()
        val servers = serverDao.getServersBySubIdSync(subId)
        val currentMode = settingsManager.getPingMode().lowercase()
        if (currentMode in listOf("real_delay", "http", "real")) {
            testServersRealDelay(servers, onProgress)
        } else {
            testServersPing(servers, onProgress)
        }
    }

}

internal data class VerifiedDelayOutcome(
    val delayMs: Long,
    val smallResponsePassed: Boolean,
    val workerStartFailed: Boolean = false
)

/** Measure small HTTP latency first, then give payload verification its own bounded budget so slow nodes are not squeezed out. */
internal suspend fun measureVerifiedTunnelDelay(
    timeoutMs: Int,
    requirePayload: Boolean,
    measureSmall: suspend (Int) -> Long,
    verifyPayload: suspend (Int) -> Boolean
): VerifiedDelayOutcome {
    val delay = measureSmall(timeoutMs)
    if (delay <= 0L) return VerifiedDelayOutcome(-1L, smallResponsePassed = false)
    if (!requirePayload) return VerifiedDelayOutcome(delay, smallResponsePassed = true)
    val payloadTimeoutMs = minOf(timeoutMs, 3500)
    return if (verifyPayload(payloadTimeoutMs)) {
        VerifiedDelayOutcome(delay, smallResponsePassed = true)
    } else {
        VerifiedDelayOutcome(-1L, smallResponsePassed = true)
    }
}

/** Retry with TLS fragmentation only when the initial 204 handshake itself failed, never after a >16 KB payload cutoff. */
internal suspend fun runAdaptiveProbe(
    adaptive: Boolean,
    primary: suspend () -> VerifiedDelayOutcome,
    retryAdaptive: suspend () -> VerifiedDelayOutcome
): VerifiedDelayOutcome {
    val first = primary()
    if (first.delayMs > 0L || first.smallResponsePassed || first.workerStartFailed || !adaptive) return first
    return retryAdaptive()
}
