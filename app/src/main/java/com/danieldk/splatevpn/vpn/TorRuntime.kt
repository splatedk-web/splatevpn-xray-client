package com.danieldk.splatevpn.vpn

import android.content.Context
import com.danieldk.splatevpn.data.TorConfigParser
import com.danieldk.splatevpn.data.TorSettings
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.WifiRequiredException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.freehaven.tor.control.TorControlConnection
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class TorPhase { STOPPED, STARTING, RUNNING, FAILED }
data class TorRuntimeState(
    val phase: TorPhase = TorPhase.STOPPED,
    val progress: Int = 0,
    val error: String? = null,
    val bootstrap: TorBootstrapStatus = TorBootstrapStatus(),
    val elapsedSeconds: Long = 0,
    val stalledSeconds: Long = 0,
    val attemptNumber: Int = 0,
    val attemptCount: Int = 0,
    val bridgeTransport: String = "",
    val activeBridgeIndex: Int = -1,
    val activeBridge: String? = null,
    val autoSelecting: Boolean = false,
    val bridgeSearchPaused: Boolean = false
) {
    val isStalled: Boolean get() = phase == TorPhase.STARTING && stalledSeconds >= 30
}
private class TorShutdownException : IllegalStateException("Tor is still stopping. Close and reopen the app before retrying."), com.danieldk.splatevpn.data.ExpectedOperationalError
private class TorBridgeStalledException : IllegalStateException("The bridge stopped making bootstrap progress"), com.danieldk.splatevpn.data.ExpectedOperationalError
private class TorBridgeSearchTimeout : IllegalStateException("Tor bridge search timed out. Connect again to continue the search."), com.danieldk.splatevpn.data.ExpectedOperationalError

internal data class WarmTorSession(
    val process: Process,
    val processId: Int?,
    val outputReader: Job?,
    val control: TorControlConnection,
    val controlEventRelay: TorControlEventRelay,
    val controlSocket: Socket,
    val socksPort: Int,
    val dnsPort: Int,
    val socksRelay: TorSocksAuthRelay?,
    val transportLease: TorTransportPool.Lease?,
    val bridge: String?,
    val bridgeTransport: String,
    val tempDirectory: File? = null
)

/** Official Tor runs as an executable child process. Its JNI is never loaded into the app. */
@Singleton
class TorRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLogManager: AppLogManager? = null,
    private val torBridgeProbeRepository: com.danieldk.splatevpn.data.TorBridgeProbeRepository? = null,
    private val torBridgeBenchmark: TorBridgeBenchmark? = null
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(TorRuntimeState())
    val state = _state.asStateFlow()
    private val generationLock = Any()
    private var generation = 0L
    @Volatile private var startup: Job? = null
    @Volatile private var torProcess: Process? = null
    @Volatile private var processId: Int? = null
    @Volatile private var control: TorControlConnection? = null
    private var controlEventRelay: TorControlEventRelay? = null
    private var controlSocket: Socket? = null
    @Volatile private var activeSettings: TorSettings? = null
    private var activeUpstreamSocks: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks? = null
    @Volatile private var socksPort = 0
    @Volatile private var dnsPort = 0
    @Volatile private var socksRelay: TorSocksAuthRelay? = null
    val socksCredentials: LocalProxyCredentials? get() = socksRelay?.credentials
    val activeDnsPort: Int? get() = dnsPort.takeIf { it in 1..65535 }
    private var transportLease: TorTransportPool.Lease? = null
    private var adoptedTempDirectory: File? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controlRequests = TorControlRequests(scope)
    private val eventStream = TorControlEventStream(::monotonicMs)
    internal val censorshipClassifier = TorCensorshipClassifier()
    val bandwidthFlow = eventStream.bandwidth
    val activeCircuitsFlow = eventStream.activeCircuits
    val orConnEventsFlow = eventStream.orConnEvents
    private var monitor: Job? = null
    private var speedConfirmation: Job? = null
    private var outputReader: Job? = null

    fun generationToken(): Long = synchronized(generationLock) { generation }

    internal suspend fun measureExitRtt(timeoutMs: Int): Long? {
        val token = generationToken()
        if (_state.value.phase != TorPhase.RUNNING) return null
        val relay = socksRelay
        val port = relay?.port ?: socksPort
        if (port !in 1..65535) return null
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port))
        val ping = TunnelProbe.measure(proxy, TunnelProbe.PRIMARY_URL, timeoutMs, priority = true, credentials = relay?.credentials)
        return ping.takeIf { generationToken() == token && _state.value.phase == TorPhase.RUNNING }
    }
    internal fun processIdForTest(): Int? = processId
    internal fun hasRunningProcess(): Boolean = torProcess?.isAlive == true

    internal var bridgeTimings = TorBridgeTimings()
    private var lastSuccessfulBridge: String? = null
    private val bridgePreferences by lazy { context.getSharedPreferences("tor_bridge_preference", android.content.Context.MODE_PRIVATE) }
    private var bridgeRotation = 0
    private var bridgeFailureNetwork: String? = null
    private var lastBridgeFailureAt: Long? = null
    private val bridgeFailures = linkedSetOf<String>()

    private fun bridgeFailuresFor(network: String): MutableSet<String> {
        val expired = lastBridgeFailureAt?.let { monotonicMs() - it >= 600_000 } == true
        if (network != bridgeFailureNetwork || expired) {
            bridgeFailures.clear()
            bridgeFailureNetwork = network
            lastBridgeFailureAt = null
        }
        return bridgeFailures
    }

    private fun rememberBridgeFailure(bridge: String, network: String) {
        val failures = bridgeFailuresFor(network)
        failures.remove(bridge)
        failures.add(bridge)
        lastBridgeFailureAt = monotonicMs()
    }

    internal suspend fun reportTrafficFailure(
        upstreamStopped: Boolean = false,
        blameBridge: Boolean = !upstreamStopped
    ) = mutex.withLock {
        if (_state.value.phase != TorPhase.RUNNING) return@withLock
        if (blameBridge) {
            _state.value.activeBridge?.let { rememberBridgeFailure(it, currentNetworkKey()) }
        }
        val error = if (upstreamStopped) "Anti-DPI listener stopped" else "Tor tunnel stopped passing HTTPS traffic"
        _state.value = _state.value.copy(phase = TorPhase.FAILED, error = error)
    }

    /**
     * Hot-swaps the active bridge pool via ControlPort SETCONF without restarting libtor.so.
     * Returns true if Tor accepted the new bridge lines and rotated guards/circuits.
     */
    internal suspend fun rotateBridgesHot(newBridges: List<String>): Boolean = mutex.withLock {
        rotateBridgesHotLocked(newBridges)
    }

    private suspend fun rotateBridgesHotLocked(newBridges: List<String>): Boolean {
        val connection = control ?: return false
        val settings = activeSettings ?: return false
        if (_state.value.phase != TorPhase.RUNNING || !settings.useBridges || newBridges.isEmpty()) return false
        val currentTransport = _state.value.bridgeTransport
        val compatible = newBridges.filter {
            val t = com.danieldk.splatevpn.data.torBridgeTransport(it)
            t == currentTransport || t == "vanilla"
        }.take(4)
        if (compatible.isEmpty()) return false
        return try {
            val confLines = mutableListOf("UseBridges 1")
            compatible.forEach { bridge ->
                val withSni = TorConfigParser.applyCustomSniPublic(bridge, settings.customBridgeSni)
                confLines += "Bridge $withSni"
            }
            controlRequest { connection.setConf(confLines) }
            runCatching { controlRequest { connection.dropGuards() } }
            runCatching { controlRequest { connection.signal("NEWNYM") } }
            val lead = compatible.first()
            _state.value = _state.value.copy(activeBridge = lead)
            lastSuccessfulBridge = lead
            appLogManager?.i("Tor", "Hot-rotated Tor bridge pool (${compatible.size} bridge(s)) via SETCONF")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogManager?.w("Tor", "Hot bridge rotation via SETCONF failed: ${e.message}")
            false
        }
    }

    /** Picks the next unfailed same-transport bridge pool and rotates it via SETCONF. */
    internal suspend fun rotateNextBridgeHot(): Boolean = mutex.withLock {
        val settings = activeSettings ?: return@withLock false
        val current = _state.value.activeBridge
        val netKey = currentNetworkKey()
        if (current != null) rememberBridgeFailure(current, netKey)
        val failed = bridgeFailuresFor(netKey).toSet()
        val candidates = settings.bridges.filter { it != current && it !in failed }
        if (candidates.isEmpty()) return@withLock false
        rotateBridgesHotLocked(candidates)
    }

    private fun retryableBridgeFailure(error: Throwable): Boolean =
        error is Exception && error !is TorShutdownException && error !is TorTransportInitializationException &&
            error !is TorBridgeSearchTimeout &&
            (error !is CancellationException || error is TimeoutCancellationException)

    private fun currentNetworkKey(): String =
        com.danieldk.splatevpn.data.NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none"

    /** Pre-binds the authenticated loopback relay for `VPN -> Tor` so Xray can be configured once before Tor starts. */
    suspend fun prepareExitRelay(): Pair<Int, LocalProxyCredentials> = mutex.withLock {
        val existing = socksRelay
        if (existing != null) return@withLock existing.port to existing.credentials
        val socketFile = File(File(context.noBackupFilesDir, "tor"), "socks.sock")
        val relay = TorSocksAuthRelay.forUnixSocket(socketFile.absolutePath)
        socksRelay = relay
        socksPort = relay.port
        relay.port to relay.credentials
    }

    suspend fun start(
        settings: TorSettings,
        initialHandshakeProbe: Boolean = false,
        upstreamSocks: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks? = null,
        preserveExistingRelay: Boolean = false,
        forceRestart: Boolean = false
    ): Int = coroutineScope {
        mutex.withLock {
            val job = currentCoroutineContext()[Job]
            synchronized(generationLock) { generation++; startup = job }
            try {
                currentCoroutineContext().ensureActive()
                val safe = TorConfigParser.validate(settings)
                val existing = torProcess
                if (!forceRestart && activeSettings == safe && activeUpstreamSocks == upstreamSocks && existing?.isAlive == true && _state.value.phase == TorPhase.RUNNING) {
                    val currentBridge = lastSuccessfulBridge.takeIf { safe.useBridges }
                    if (_state.value.activeBridge != currentBridge) {
                        _state.value = _state.value.copy(activeBridge = currentBridge)
                    }
                    monitor(existing, generationToken(), currentBridge)
                    return@withLock socksPort
                }
                val netKey = currentNetworkKey()
                val savedNetwork = bridgePreferences.getString("successful_bridge_network", null)
                val savedAt = bridgePreferences.getLong("successful_bridge_at", 0L)
                val recentSuccess = savedNetwork == netKey && System.currentTimeMillis() - savedAt in 0..600_000L
                val savedHash = runCatching { bridgePreferences.getString("successful_bridge_hash", null) }.getOrNull()
                val previous = safe.bridges.firstOrNull { bridge ->
                    recentSuccess && (bridge == lastSuccessfulBridge || (savedHash != null && TorBridgeSelection.fingerprint(bridge) == savedHash))
                }
                if (lastSuccessfulBridge != null && previous == null) {
                    lastSuccessfulBridge = null
                    runCatching { bridgePreferences.edit().remove("successful_bridge_hash").apply() }
                }
                val recentlyFailed = bridgeFailuresFor(netKey).toSet()
                val preferred = previous?.takeUnless { it in recentlyFailed }
                val autoSelectMultiple = com.danieldk.splatevpn.data.NetworkAccessPolicy.checksAllowed(context) &&
                    safe.useBridges && safe.autoSelectFastestBridge && safe.selectedBridge.isBlank() && safe.bridges.size > 1
                val isSpeedMode = com.danieldk.splatevpn.data.TorBridgeMetric.fromId(safe.bridgeSelectionMetric) ==
                    com.danieldk.splatevpn.data.TorBridgeMetric.SPEED
                val cachedSpeeds = if (autoSelectMultiple && isSpeedMode && torBridgeBenchmark != null) {
                    torBridgeProbeRepository?.speedsFor(safe, netKey).orEmpty()
                } else {
                    emptyMap()
                }
                val needsSpeedMeasure = autoSelectMultiple && isSpeedMode && torBridgeBenchmark != null &&
                    (cachedSpeeds.isEmpty() || (cachedSpeeds.size < 2 && (cachedSpeeds.values.maxOrNull() ?: 0.0) < 2.0))
                val delays = if (autoSelectMultiple && torBridgeProbeRepository != null) {
                    if (torBridgeProbeRepository.hasFreshProbes(networkKey = netKey, bridges = safe.bridges, transport = safe.bridgeTransport)) {
                        torBridgeProbeRepository.bridgeLatencies.value
                    } else if (preferred != null && !needsSpeedMeasure) {
                        emptyMap()
                    } else {
                        _state.value = TorRuntimeState(phase = TorPhase.STARTING, autoSelecting = true)
                        appLogManager?.i("Tor", "Probing " + safe.bridges.size + " bridges for lowest latency and reachability...")
                        val preProbeBudget = if (isSpeedMode) 3500L else 3200L
                        torBridgeProbeRepository.probeBridges(
                            safe.bridges,
                            timeoutMs = 1500L,
                            maxConcurrency = 32,
                            networkKey = netKey,
                            transport = safe.bridgeTransport,
                            totalBudgetMs = preProbeBudget
                        ).also { probed ->
                            appLogManager?.i("Tor", "Bridge probe finished: ${probed.count { it.value > 0 }}/${probed.size} reachable")
                        }
                    }
                } else emptyMap()
                val speeds = if (autoSelectMultiple && isSpeedMode && torBridgeBenchmark != null) {
                    if (!needsSpeedMeasure) {
                        appLogManager?.i("Tor", "Using cached bridge speed measurements (${cachedSpeeds.size} bridge(s))")
                        cachedSpeeds
                    } else {
                        _state.value = TorRuntimeState(phase = TorPhase.STARTING, autoSelecting = true)
                        appLogManager?.i("Tor", "Benchmarking Tor bridges by circuit speed...")
                        val measured = try {
                            withTimeoutOrNull(28_000) {
                                torBridgeBenchmark.measure(
                                    safe,
                                    netKey,
                                    delays,
                                    refresh = cachedSpeeds.isNotEmpty(),
                                    upstreamSocks = upstreamSocks
                                )
                            }
                        } catch (_: WifiRequiredException) {
                            null
                        }
                        val resolved = measured ?: torBridgeProbeRepository?.speedsFor(safe, netKey).orEmpty()
                        appLogManager?.i("Tor", "Speed benchmark finished: ${resolved.size} bridge(s) measured")
                        resolved
                    }
                } else emptyMap()
                val scoringPriority = if (isSpeedMode) {
                    com.danieldk.splatevpn.data.ScoringPriority.SPEED
                } else {
                    com.danieldk.splatevpn.data.ScoringPriority.BALANCED
                }
                val advice = censorshipClassifier.advise()
                val adaptiveScores = if (torBridgeProbeRepository != null && safe.bridges.isNotEmpty()) {
                    safe.bridges.associateWith { bridge ->
                        val transport = com.danieldk.splatevpn.data.torBridgeTransport(bridge)
                        val boost = advice.transportBoosts[transport] ?: 1.0
                        torBridgeProbeRepository.scoringEngine.score(bridge, priority = scoringPriority, transportBoost = boost)
                    }
                } else emptyMap()
                val plan = TorBridgeSelection.plan(safe, preferred, bridgeRotation++, delays, recentlyFailed, speeds, adaptiveScores)
                // Warm Handoff (#2): if speed benchmark just bootstrapped the winning bridge, adopt it directly.
                val warmFromBenchmark = if (!preserveExistingRelay && !forceRestart && !initialHandshakeProbe &&
                    plan.automatic && upstreamSocks == null)
                    torBridgeBenchmark?.consumeWarmSession(safe, netKey) else null
                if (warmFromBenchmark != null) {
                    appLogManager?.i("Tor", "Warm handoff: adopting already-bootstrapped ${warmFromBenchmark.bridgeTransport} session")
                    val adoptedPort = adoptWarmSessionLocked(warmFromBenchmark, safe, upstreamSocks, preserveExistingRelay = false)
                    warmFromBenchmark.bridge?.let { bridge ->
                        bridgeFailuresFor(netKey).remove(bridge)
                        lastSuccessfulBridge = bridge
                        runCatching {
                            bridgePreferences.edit().putString("successful_bridge_hash", TorBridgeSelection.fingerprint(bridge))
                                .putString("successful_bridge_network", netKey).putLong("successful_bridge_at", System.currentTimeMillis()).apply()
                        }
                    }
                    return@withLock adoptedPort
                }
                // Happy Eyeballs (#1): on cold auto-select with diverse transports, race up to 2 transports in parallel.
                val raceBatch = if (plan.automatic && preferred == null && !preserveExistingRelay) {
                    TorHappyEyeballsStarter.selectRaceBatch(plan.candidates, maxParallel = 2)
                } else emptyList()
                if (raceBatch.size >= 2) {
                    _state.value = TorRuntimeState(
                        phase = TorPhase.STARTING,
                        attemptNumber = 1,
                        attemptCount = plan.candidates.size,
                        bridgeTransport = raceBatch.joinToString("+") { it.transport },
                        autoSelecting = true
                    )
                    val raceStartedAt = monotonicMs()
                    val raceBudgetMs = minOf(bridgeTimings.autoAttemptMillis, 12_000L)
                    appLogManager?.i("Tor", "Happy Eyeballs: racing ${raceBatch.map { it.transport }} in parallel (budget=${raceBudgetMs}ms)")
                    val raceWinner = try {
                        withTimeout(raceBudgetMs) {
                            TorHappyEyeballsStarter.race(
                                batch = raceBatch,
                                attempt = { candidate ->
                                    val pool = plan.candidates.mapNotNull { it.bridge }.filter {
                                        com.danieldk.splatevpn.data.torBridgeTransport(it) == candidate.transport
                                    }
                                    startIsolatedCandidateForRace(safe, candidate, pool, upstreamSocks)
                                },
                                cleanupLoser = { session -> disposeWarmSession(session) }
                            )
                        }
                    } catch (_: TimeoutCancellationException) {
                        val elapsed = monotonicMs() - raceStartedAt
                        appLogManager?.w("Tor", "Happy Eyeballs timed out after ${elapsed}ms; falling back to sequential bridge pool")
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val elapsed = monotonicMs() - raceStartedAt
                        appLogManager?.w("Tor", "Happy Eyeballs failed after ${elapsed}ms (${e.javaClass.simpleName}: ${e.message}); falling back to sequential bridge pool")
                        null
                    }
                    if (raceWinner != null) {
                        val adoptedPort = adoptWarmSessionLocked(raceWinner.value, safe, upstreamSocks, preserveExistingRelay = false)
                        raceWinner.candidate.bridge?.let { bridge ->
                            bridgeFailuresFor(netKey).remove(bridge)
                            lastSuccessfulBridge = bridge
                            runCatching {
                                bridgePreferences.edit().putString("successful_bridge_hash", TorBridgeSelection.fingerprint(bridge))
                                    .putString("successful_bridge_network", netKey).putLong("successful_bridge_at", System.currentTimeMillis()).apply()
                            }
                        }
                        confirmSpeed(safe, netKey, raceWinner.candidate.bridge, adoptedPort)
                        return@withLock adoptedPort
                    }
                }
                val searchStartedAt = monotonicMs()
                tryTorBridgeCandidates(plan, ::retryableBridgeFailure) { candidate, number, hasNext ->
                    if (number > 1 && monotonicMs() - searchStartedAt >= bridgeTimings.searchMillis) {
                        throw TorBridgeSearchTimeout()
                    }
                    val bridge = candidate.bridge
                    val wasSuccessful = bridge != null && bridge == preferred
                    _state.value = TorRuntimeState(phase = TorPhase.STARTING,
                        attemptNumber = number, attemptCount = plan.candidates.size,
                        bridgeTransport = candidate.transport, activeBridgeIndex = candidate.index,
                        activeBridge = bridge, autoSelecting = plan.automatic)
                    appLogManager?.i("Tor", "Bridge attempt $number/" + plan.candidates.size + "; transport=" + candidate.transport)
                    val budget = if (plan.automatic && !wasSuccessful) bridgeTimings.autoAttemptMillis else bridgeTimings.manualAttemptMillis
                    val sameTransportPool = plan.candidates.mapNotNull { it.bridge }.filter {
                        com.danieldk.splatevpn.data.torBridgeTransport(it) == candidate.transport
                    }
                    val attemptSettings = if (plan.automatic && sameTransportPool.size > 1) {
                        candidate.pooledSettings(safe, sameTransportPool, maxPoolSize = 4)
                    } else {
                        candidate.settings(safe)
                    }
                    val port = try {
                        startSingleAttempt(
                            settings = attemptSettings,
                            attemptBudgetMillis = budget,
                            retryAfterFailure = hasNext || initialHandshakeProbe,
                            candidateTransport = candidate.transport,
                            isPreviousSuccess = wasSuccessful,
                            upstreamSocks = upstreamSocks,
                            preserveExistingRelay = preserveExistingRelay
                        )
                    } catch (attemptError: Throwable) {
                        currentCoroutineContext().ensureActive()
                        if (bridge != null && retryableBridgeFailure(attemptError)) {
                            rememberBridgeFailure(bridge, netKey)
                            val st = _state.value
                            val fatalReason = st.bootstrap.reason in setOf(
                                TorBootstrapReason.REFUSED,
                                TorBootstrapReason.IDENTITY,
                                TorBootstrapReason.NO_ROUTE,
                                TorBootstrapReason.TRANSPORT_MISSING
                            )
                            torBridgeProbeRepository?.recordBootstrapOutcome(
                                bridge = bridge,
                                success = false,
                                progress = st.progress,
                                fatal = fatalReason
                            )
                            censorshipClassifier.recordOutcome(candidate.transport, success = false, reason = st.bootstrap.reason)
                        }
                        throw attemptError
                    }
                    activeSettings = safe
                    activeUpstreamSocks = upstreamSocks
                    censorshipClassifier.recordOutcome(candidate.transport, success = true)
                    if (bridge != null) {
                        bridgeFailuresFor(netKey).remove(bridge)
                        torBridgeProbeRepository?.recordBootstrapOutcome(
                            bridge = bridge,
                            success = true,
                            bootstrapMs = _state.value.elapsedSeconds * 1_000L
                        )
                        lastSuccessfulBridge = bridge
                        runCatching {
                            bridgePreferences.edit().putString("successful_bridge_hash", TorBridgeSelection.fingerprint(bridge))
                                .putString("successful_bridge_network", netKey).putLong("successful_bridge_at", System.currentTimeMillis()).apply()
                        }
                    }
                    confirmSpeed(safe, netKey, bridge, port)
                    port
                }
            } catch (error: CancellationException) {
                if (error !is TimeoutCancellationException) _state.value = TorRuntimeState()
                throw error
            } catch (error: LinkageError) {
                throw IllegalStateException("Tor bridge transport library could not load", error)
            } catch (error: TorBridgeSearchTimeout) {
                _state.value = _state.value.copy(phase = TorPhase.FAILED, error = error.message, bridgeSearchPaused = true)
                throw error
            } catch (error: Exception) {
                if (_state.value.phase != TorPhase.FAILED) _state.value = _state.value.copy(
                    phase = TorPhase.FAILED, error = "Tor could not start. Check the saved bridge and relay settings.")
                throw error
            } finally { synchronized(generationLock) { startup = null } }
        }
    }

    private suspend fun startSingleAttempt(
        settings: TorSettings,
        attemptBudgetMillis: Long,
        retryAfterFailure: Boolean,
        candidateTransport: String = "vanilla",
        isPreviousSuccess: Boolean = false,
        upstreamSocks: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks? = null,
        preserveExistingRelay: Boolean = false
    ): Int {
        var bootstrapTracker: TorBootstrapTracker? = null
        return try {
            val safe = TorConfigParser.validate(settings)
            if (!stopLocked(preserveRelay = preserveExistingRelay)) throw TorShutdownException()

            val tracker = TorBootstrapTracker(monotonicMs()).also { bootstrapTracker = it }
            publishBootstrap(tracker, monotonicMs(), forceLog = true)
            withTimeout(attemptBudgetMillis) {
                val ports = withContext(Dispatchers.IO) {
                    val names = if (safe.useBridges) safe.bridges.map { it.substringBefore(' ') }
                        .filter { it in TorConfigParser.supportedTransports }.toSet() else emptySet()
                    val proxyUrl = TorTransportPool.formatUpstreamProxyUrl(upstreamSocks)
                    val sfConfig = TorSnowflakeConfig(
                        brokerUrl = safe.snowflakeBrokerUrl,
                        frontDomains = safe.snowflakeFrontDomains,
                        ampCacheUrl = safe.snowflakeAmpCacheUrl,
                        iceServers = safe.snowflakeIceServers,
                        maxPeers = safe.snowflakeMaxPeers
                    )
                    TorTransportPool.acquire(context, names, upstreamProxyUrl = proxyUrl, snowflakeConfig = sfConfig)
                        .also { transportLease = it }.ports
                }
                val directory = File(context.noBackupFilesDir, "tor")
                val controlFile = File(directory, "control-port")
                val cookie = File(directory, "control-cookie")
                val pidFile = File(directory, "tor.pid")
                val socksSocketFile = File(directory, "socks.sock")
                val process = withContext(Dispatchers.IO) {
                    check(directory.isDirectory || directory.mkdirs()) { "Tor private directory could not be created" }
                    val data = File(directory, "data").apply { mkdirs() }
                    controlFile.delete(); cookie.delete(); pidFile.delete(); socksSocketFile.delete()
                    val geoipFile = com.danieldk.splatevpn.data.GeoIpDatLookup.ensureTorGeoIpFile(context, File(directory, "geoip"))
                        ?: File(directory, "geoip").takeIf { it.isFile && it.length() > 0 }
                    val geoip6File = File(directory, "geoip6").takeIf { it.isFile && it.length() > 0 }
                    val torrc = File(directory, "torrc").apply {
                        writeText(TorConfigParser.buildTorrc(
                            safe,
                            ports,
                            socksUnixPath = socksSocketFile.absolutePath,
                            upstreamSocks = upstreamSocks,
                            dnsPort = 0,
                            geoipPath = geoipFile?.absolutePath,
                            geoip6Path = geoip6File?.absolutePath
                        ))
                    }
                    val binary = File(context.applicationInfo.nativeLibraryDir, "libtor.so")
                    check(binary.isFile && binary.canExecute()) { "Tor executable is unavailable" }
                    ProcessBuilder(binary.absolutePath, "-f", torrc.absolutePath,
                        "--DataDirectory", data.absolutePath, "--RunAsDaemon", "0",
                        "--ControlPort", "127.0.0.1:auto", "--ControlPortWriteToFile", controlFile.absolutePath,
                        "--CookieAuthentication", "1", "--CookieAuthFile", cookie.absolutePath,
                        "--CookieAuthFileGroupReadable", "0", "--PidFile", pidFile.absolutePath,
                        "--__OwningControllerProcess", android.os.Process.myPid().toString(),
                        "--Log", "notice stdout")
                        .directory(directory).redirectErrorStream(true).start().also { torProcess = it }
                }
                // Drain logs so a full pipe cannot block Tor, but keep a ring buffer of startup messages for diagnostics.
                val startupOutput = java.util.concurrent.ConcurrentLinkedDeque<String>()
                outputReader = scope.launch {
                    runCatching {
                        process.inputStream.bufferedReader().use { reader ->
                            while (true) {
                                val line = reader.readLine() ?: break
                                startupOutput.addLast(line)
                                while (startupOutput.size > 25) startupOutput.pollFirst()
                            }
                        }
                    }
                }
                while (control == null) {
                    if (!process.isAlive) {
                        val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
                        val errSnippet = startupOutput.filter { it.isNotBlank() }.joinToString(" | ")
                        appLogManager?.e("Tor", "Tor process exited immediately (code $exitCode): $errSnippet")
                        error("Tor executable stopped during startup (code $exitCode): ${errSnippet.takeLast(250)}")
                    }
                    withContext(Dispatchers.IO) {
                        if (processId == null && pidFile.isFile) {
                            processId = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull()
                        }
                        if (controlFile.isFile && cookie.isFile && cookie.length() == 32L) {
                            val port = controlFile.readLines().firstNotNullOfOrNull { line ->
                                Regex("PORT=127\\.0\\.0\\.1:(\\d+)").matchEntire(line.trim())?.groupValues?.get(1)?.toIntOrNull()
                            }
                            if (port != null && port in 1..65535) {
                                val socket = Socket()
                                try {
                                    socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                                    controlSocket = socket
                                    val connection = TorControlConnection(socket)
                                    val secret = cookie.readBytes()
                                    try { controlRequest { connection.authenticate(secret) } } finally { secret.fill(0) }
                                    controlRequest { connection.takeOwnership() }
                                    eventStream.reset()
                                    val relay = TorControlEventRelay(eventStream)
                                    connection.addRawEventListener(relay)
                                    runCatching { controlRequest { connection.setEvents(TorControlEventStream.SUBSCRIBED_EVENTS) } }
                                    control = connection
                                    controlEventRelay = relay
                                    if (processId == null) {
                                        processId = controlRequest { connection.getInfo("process/pid") }.trim().toIntOrNull()
                                    }
                                } catch (error: Throwable) {
                                    runCatching { socket.close() }
                                    controlSocket = null
                                    throw error
                                }
                            }
                        }
                    }
                    if (control == null) {
                        publishBootstrap(tracker, monotonicMs())
                        delay(100)
                    }
                }
                val connection = requireNotNull(control)
                val controlReadyAt = monotonicMs()
                val bootstrapCollector = scope.launch {
                    eventStream.bootstrapEvents.collect { status ->
                        tracker.update(status, monotonicMs())
                        publishBootstrap(tracker, monotonicMs())
                    }
                }
                try {
                    var lastPollMs = 0L
                    while (true) {
                        check(process.isAlive) { "Tor executable stopped during bootstrap" }
                        val nowMs = monotonicMs()
                        // Event stream drives live updates; periodic getInfo acts only as a low-frequency fallback.
                        if (nowMs - lastPollMs >= 1_500L || eventStream.circuitEstablished.value) {
                            lastPollMs = nowMs
                            val phase = controlRequest { connection.getInfo("status/bootstrap-phase") }.orEmpty()
                            TorBootstrapStatus.parse(phase)?.let { tracker.update(it, monotonicMs()) }
                            publishBootstrap(tracker, monotonicMs())
                            val established = eventStream.circuitEstablished.value ||
                                controlRequest { connection.getInfo("status/circuit-established") } == "1"
                            if (established) {
                                val dnsListeners = runCatching {
                                    controlRequest { connection.getInfo("net/listeners/dns") }.orEmpty()
                                }.getOrDefault("")
                                dnsPort = Regex("127\\.0\\.0\\.1:(\\d+)").find(dnsListeners)?.groupValues?.get(1)?.toIntOrNull()
                                    ?.takeIf { it in 1..65535 } ?: 0
                                val listeners = controlRequest { connection.getInfo("net/listeners/socks") }.orEmpty()
                                if (listeners.contains("unix:") && socksSocketFile.exists()) {
                                    val existingRelay = socksRelay
                                    if (preserveExistingRelay && existingRelay != null) {
                                        socksPort = existingRelay.port
                                    } else {
                                        runCatching { existingRelay?.close() }
                                        val relay = TorSocksAuthRelay.forUnixSocket(socksSocketFile.absolutePath)
                                        socksRelay = relay
                                        socksPort = relay.port
                                    }
                                    break
                                }
                                val port = Regex("127\\.0\\.0\\.1:(\\d+)").find(listeners)?.groupValues?.get(1)?.toIntOrNull()
                                if (port != null && port in 1..65535) { socksPort = port; break }
                            }
                        } else {
                            publishBootstrap(tracker, nowMs)
                        }
                        if (retryAfterFailure && bridgeTimings.shouldLeaveEarly(
                                progress = tracker.status.progress,
                                stalledSeconds = minOf(tracker.stalledSeconds(monotonicMs()),
                                    (monotonicMs() - controlReadyAt) / 1000L),
                                warning = tracker.status.warning,
                                reason = tracker.status.reason,
                                transport = candidateTransport,
                                isPreviousSuccess = isPreviousSuccess
                            )) {
                            throw TorBridgeStalledException()
                        }
                        delay(250)
                    }
                } finally {
                    withContext(NonCancellable) { bootstrapCollector.cancelAndJoin() }
                }

                val ready = TorBootstrapStatus(100, TorBootstrapStage.READY)
                tracker.update(ready, monotonicMs())
                _state.value = _state.value.copy(phase = TorPhase.RUNNING, progress = 100, error = null,
                    bootstrap = ready, elapsedSeconds = tracker.elapsedSeconds(monotonicMs()), stalledSeconds = 0)
                logBootstrap(ready, tracker.elapsedSeconds(monotonicMs()))
                monitor(process, generationToken(), safe.selectedBridge.takeIf { safe.useBridges && it.isNotBlank() })
                socksPort
            }
        } catch (error: Throwable) {
            val callerContext = currentCoroutineContext()
            val failedAtMs = monotonicMs()
            val diagnosticState = _state.value
            val failure = try {
                callerContext.ensureActive()
                error
            } catch (cancelled: CancellationException) { cancelled }
            val cleaned = if (error !is TorShutdownException) withContext(NonCancellable) { stopLocked() } else false
            // A stop may arrive during cleanup too. Preserve the original caller's Job,
            // rather than consulting the temporary NonCancellable cleanup context.
            val finalFailure = try {
                callerContext.ensureActive()
                failure
            } catch (cancelled: CancellationException) { cancelled }
            val tracker = bootstrapTracker
            val failedState = diagnosticState.copy(
                phase = TorPhase.FAILED,
                bootstrap = tracker?.status ?: diagnosticState.bootstrap,
                elapsedSeconds = tracker?.elapsedSeconds(failedAtMs) ?: diagnosticState.elapsedSeconds,
                stalledSeconds = tracker?.stalledSeconds(failedAtMs) ?: diagnosticState.stalledSeconds)
            _state.value = if (!cleaned) failedState.copy(error = TorShutdownException().message) else if (retryAfterFailure && retryableBridgeFailure(finalFailure)) {
                appLogManager?.w("Tor", "Bridge attempt did not connect; trying the next saved bridge")
                failedState.copy(phase = TorPhase.STARTING, error = null)
            } else when (finalFailure) {
                is TimeoutCancellationException -> failedState.copy(error =
                    "Tor startup timed out at ${failedState.bootstrap.stage.en} (${failedState.progress}%). " +
                        "Elapsed ${failedState.elapsedSeconds}s; no progress ${failedState.stalledSeconds}s. " +
                        "Reason: ${failedState.bootstrap.reason?.code ?: "unknown"}. Try another bridge or WebTunnel.")
                is CancellationException -> TorRuntimeState()
                else -> failedState.copy(error = "Tor could not start. Check the bridge and relay settings.")
            }
            if (_state.value.phase == TorPhase.FAILED) appLogManager?.w("Tor",
                "Bootstrap failed: phase=${failedState.bootstrap.stage.tag}; progress=${failedState.progress}%; " +
                    "reason=${failedState.bootstrap.reason?.code ?: "none"}; elapsed=${failedState.elapsedSeconds}s")

            if (!cleaned) {
                callerContext.ensureActive()
                throw TorShutdownException()
            }
            throw finalFailure
        }
    }

    private suspend fun <T> controlRequest(request: () -> T): T =
        controlRequests.execute(controlSocket, request)

    suspend fun newIdentity(): Boolean = mutex.withLock {
        val connection = control ?: return false
        try {
            controlRequest { connection.signal("NEWNYM") }
            appLogManager?.i("Tor", "Tor SIGNAL NEWNYM sent: new clean identity and circuits requested")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogManager?.w("Tor", "Failed to send NEWNYM signal: ${e.message}")
            false
        }
    }

    /** Temporarily suspends or resumes Tor's network stack on physical link transitions without killing the process. */
    suspend fun setNetworkDisabled(disabled: Boolean): Boolean = mutex.withLock {
        val connection = control ?: return false
        if (_state.value.phase != TorPhase.RUNNING) return false
        try {
            controlRequest { connection.setConf("DisableNetwork", if (disabled) "1" else "0") }
            appLogManager?.i("Tor", "Tor DisableNetwork=${if (disabled) 1 else 0} applied via ControlPort")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogManager?.w("Tor", "Failed to set DisableNetwork=$disabled: ${e.message}")
            false
        }
    }

    /** Transitions Tor between DORMANT (low-power idle) and ACTIVE states. */
    suspend fun setDormant(dormant: Boolean): Boolean = mutex.withLock {
        val connection = control ?: return false
        if (_state.value.phase != TorPhase.RUNNING) return false
        val signalName = if (dormant) "DORMANT" else "ACTIVE"
        try {
            controlRequest { connection.signal(signalName) }
            appLogManager?.i("Tor", "Tor SIGNAL $signalName sent")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogManager?.w("Tor", "Failed to send $signalName signal: ${e.message}")
            false
        }
    }

    /**
     * Detaches the live Tor process and resources from a temporary probe/race runtime so they can be
     * promoted into the main TorRuntime (Warm Handoff / Happy Eyeballs) without re-bootstrapping.
     */
    internal suspend fun detachWarmSession(tempDirectory: File? = null): WarmTorSession? = mutex.withLock {
        val proc = torProcess?.takeIf { it.isAlive } ?: return@withLock null
        val ctrl = control ?: return@withLock null
        val relay = controlEventRelay ?: return@withLock null
        val sock = controlSocket ?: return@withLock null
        if (_state.value.phase != TorPhase.RUNNING || socksPort !in 1..65535) return@withLock null
        monitor?.cancel(); monitor = null
        speedConfirmation?.cancel(); speedConfirmation = null
        val reader = outputReader
        outputReader = null
        relay.rebind(null)
        val session = WarmTorSession(
            process = proc,
            processId = processId,
            outputReader = reader,
            control = ctrl,
            controlEventRelay = relay,
            controlSocket = sock,
            socksPort = socksPort,
            dnsPort = dnsPort,
            socksRelay = socksRelay,
            transportLease = transportLease,
            bridge = _state.value.activeBridge,
            bridgeTransport = _state.value.bridgeTransport,
            tempDirectory = tempDirectory
        )
        torProcess = null
        processId = null
        control = null
        controlEventRelay = null
        controlSocket = null
        socksPort = 0
        dnsPort = 0
        socksRelay = null
        transportLease = null
        activeSettings = null
        activeUpstreamSocks = null
        _state.value = TorRuntimeState()
        session
    }

    /** Adopts an already-bootstrapped WarmTorSession into this runtime without restarting Tor. */
    private suspend fun adoptWarmSessionLocked(
        session: WarmTorSession,
        settings: TorSettings,
        upstreamSocks: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks?,
        preserveExistingRelay: Boolean
    ): Int {
        if (!stopLocked(preserveRelay = preserveExistingRelay)) {
            disposeWarmSession(session)
            throw TorShutdownException()
        }
        torProcess = session.process
        processId = session.processId
        outputReader = session.outputReader
        control = session.control
        controlEventRelay = session.controlEventRelay
        controlSocket = session.controlSocket
        dnsPort = session.dnsPort
        transportLease = session.transportLease
        adoptedTempDirectory = session.tempDirectory
        eventStream.reset()
        session.controlEventRelay.rebind(eventStream)
        runCatching { controlRequest { session.control.setEvents(TorControlEventStream.SUBSCRIBED_EVENTS) } }
        if (preserveExistingRelay && socksRelay != null) {
            runCatching { session.socksRelay?.close() }
            socksPort = socksRelay!!.port
        } else {
            socksRelay = session.socksRelay
            socksPort = session.socksPort
        }
        activeSettings = settings
        activeUpstreamSocks = upstreamSocks
        val ready = TorBootstrapStatus(100, TorBootstrapStage.READY)
        _state.value = TorRuntimeState(
            phase = TorPhase.RUNNING,
            progress = 100,
            bootstrap = ready,
            bridgeTransport = session.bridgeTransport,
            activeBridge = session.bridge
        )
        monitor(session.process, generationToken(), session.bridge)
        return socksPort
    }

    private suspend fun startIsolatedCandidateForRace(
        base: TorSettings,
        candidate: TorBridgeCandidate,
        sameTransportPool: List<String>,
        upstreamSocks: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks?
    ): WarmTorSession {
        val name = "tor-race-${java.util.UUID.randomUUID().toString().take(12)}"
        val directory = File(context.cacheDir, name).apply { check(mkdirs()) }
        val isolated = object : android.content.ContextWrapper(context) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = context.getSharedPreferences("$name-$key", mode)
        }
        val probeRuntime = TorRuntime(isolated)
        probeRuntime.bridgeTimings = TorBridgeTimings(earlyStallMillis = 12_000)
        try {
            val original = File(context.noBackupFilesDir, "tor/data")
            val data = File(directory, "tor/data").apply { mkdirs() }
            for (file in listOf("cached-microdesc-consensus", "cached-microdescs", "cached-microdescs.new", "cached-certs")) {
                File(original, file).takeIf { it.isFile && it.length() <= 16 * 1024 * 1024 }?.copyTo(File(data, file))
            }
            val mainGeoIp = File(context.noBackupFilesDir, "tor/geoip")
            if (mainGeoIp.isFile && mainGeoIp.length() > 1024L) {
                runCatching { mainGeoIp.copyTo(File(directory, "tor/geoip"), overwrite = true) }
                File(context.noBackupFilesDir, "tor/geoip.fp").takeIf { it.isFile }?.let {
                    runCatching { it.copyTo(File(directory, "tor/geoip.fp"), overwrite = true) }
                }
            }
            val candidateSettings = if (sameTransportPool.size > 1) {
                candidate.pooledSettings(base, sameTransportPool, maxPoolSize = 4)
            } else {
                candidate.settings(base)
            }
            probeRuntime.start(
                candidateSettings.copy(autoSelectFastestBridge = false, bridgeSelectionMetric = "latency"),
                initialHandshakeProbe = true,
                upstreamSocks = upstreamSocks
            )
            return probeRuntime.detachWarmSession(tempDirectory = directory)
                ?: error("Race candidate did not produce a live Tor session")
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                runCatching { probeRuntime.stop() }
                runCatching { directory.deleteRecursively() }
            }
            throw error
        } finally {
            runCatching { probeRuntime.scope.cancel() }
            runCatching { context.deleteSharedPreferences("$name-tor_bridge_preference") }
        }
    }

    internal fun disposeWarmSession(session: WarmTorSession) {
        session.outputReader?.cancel()
        runCatching { session.controlSocket.close() }
        runCatching { session.process.destroyForcibly() }
        runCatching { session.socksRelay?.close() }
        runCatching { session.transportLease?.close() }
        runCatching { session.tempDirectory?.deleteRecursively() }
    }

    internal fun isOrConnHealthy(): Boolean {
        val connectedAt = eventStream.lastOrConnConnectedAtMs
        val failedAt = eventStream.lastOrConnFailureAtMs
        return eventStream.circuitEstablished.value || (connectedAt > 0L && connectedAt >= failedAt)
    }

    internal suspend fun closeActiveCircuits(): Int = mutex.withLock {
        val connection = control ?: return 0
        val circuits = eventStream.activeCircuits.value.filter { it.status == "BUILT" }
        var closed = 0
        for (circuit in circuits) {
            val ok = runCatching { controlRequest { connection.closeCircuit(circuit.id, false) } }.isSuccess
            if (ok) closed++
        }
        closed
    }

    suspend fun stop(expectedGeneration: Long? = null) {
        val request = synchronized(generationLock) {
            if (expectedGeneration != null && expectedGeneration != generation) return
            generation++
            Pair(generation, startup)
        }
        request.second?.cancel()
        withContext(NonCancellable) { mutex.withLock {
            if (generationToken() != request.first) return@withLock
            val failure = _state.value.takeIf { it.phase == TorPhase.FAILED }
            val stopped = stopLocked()
            _state.value = if (stopped) failure ?: TorRuntimeState()
                else _state.value.copy(phase = TorPhase.FAILED, error = TorShutdownException().message)
        } }
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    private fun publishBootstrap(tracker: TorBootstrapTracker, nowMs: Long, forceLog: Boolean = false) {
        val previous = _state.value
        val next = previous.copy(phase = TorPhase.STARTING, progress = tracker.status.progress, error = null,
            bootstrap = tracker.status, elapsedSeconds = tracker.elapsedSeconds(nowMs), stalledSeconds = tracker.stalledSeconds(nowMs))
        _state.value = next
        if (forceLog || previous.bootstrap != next.bootstrap) logBootstrap(next.bootstrap, next.elapsedSeconds)
        if (!previous.isStalled && next.isStalled) appLogManager?.w("Tor",
            "Bootstrap stalled: phase=${next.bootstrap.stage.tag}; progress=${next.progress}%; " +
                "reason=${next.bootstrap.reason?.code ?: "none"}; elapsed=${next.elapsedSeconds}s; no_progress=${next.stalledSeconds}s")
    }

    private fun logBootstrap(status: TorBootstrapStatus, elapsedSeconds: Long) {
        appLogManager?.i("Tor", "Bootstrap: phase=${status.stage.tag}; progress=${status.progress}%; " +
            "reason=${status.reason?.code ?: "none"}; elapsed=${elapsedSeconds}s")
    }

    private fun confirmSpeed(settings: TorSettings, network: String, bridge: String?, port: Int) {
        speedConfirmation?.cancel()
        if (bridge == null || settings.bridgeSelectionMetric != "speed" || !settings.autoSelectFastestBridge ||
            settings.selectedBridge.isNotBlank() || torBridgeBenchmark == null) return
        val token = generationToken()
        val creds = socksCredentials
        speedConfirmation = scope.launch {
            // Let the fresh Tor circuit and initial health check settle before running a speed sample.
            delay(15_000)
            fun current() = generationToken() == token && currentNetworkKey() == network &&
                _state.value.phase == TorPhase.RUNNING && activeSettings == settings
            try {
                torBridgeBenchmark.confirmConnection(settings, network, bridge, port, ::current, credentials = creds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("TorBenchmark", "Connected speed sample unavailable: ${error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun stopLocked(preserveRelay: Boolean = false): Boolean {
        speedConfirmation?.cancelAndJoin(); speedConfirmation = null
        monitor?.cancel(); monitor = null
        activeSettings = null
        activeUpstreamSocks = null
        val process = torProcess
        val connection = control
        control = null
        controlEventRelay?.rebind(null)
        controlEventRelay = null
        if (process?.isAlive == true && connection != null) runCatching { controlRequest { connection.shutdownTor("HALT") } }
        runCatching { controlSocket?.close() }
        controlSocket = null
        val stopped = withContext(Dispatchers.IO) {
            if (process != null && !process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroy()
                if (!process.waitFor(1, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                }
            }
            process?.isAlive != true
        }
        outputReader?.cancel(); outputReader = null
        if (stopped) {
            runCatching { process?.inputStream?.close() }
            runCatching { process?.outputStream?.close() }
            runCatching { process?.errorStream?.close() }
            torProcess = null; processId = null
            dnsPort = 0
            eventStream.reset()
            if (!preserveRelay) socksPort = 0
        }
        if (!preserveRelay) {
            runCatching { socksRelay?.close() }
            socksRelay = null
        }
        runCatching { File(File(context.noBackupFilesDir, "tor"), "socks.sock").delete() }
        withContext(Dispatchers.IO) {
            transportLease?.close()
            transportLease = null
            adoptedTempDirectory?.let { runCatching { it.deleteRecursively() } }
            adoptedTempDirectory = null
        }
        return stopped
    }

    private fun monitor(process: Process, token: Long, bridge: String?) {
        monitor?.cancel()
        monitor = scope.launch {
            var controlFailures = 0
            var circuitFailures = 0
            var lastHeartbeatMs = monotonicMs()
            while (isActive && generationToken() == token && torProcess === process) {
                delay(2_000)
                if (!process.isAlive) break
                val nowMs = monotonicMs()
                // Passive telemetry (#13): feed sustained live Tor BW into bridge speed history without active downloads.
                if (bridge != null) {
                    val sample = eventStream.bandwidth.value
                    val liveSettings = activeSettings
                    if (liveSettings != null && sample.bytesReadPerSec >= 64 * 1024L && nowMs - sample.timestampMs <= 3_000L) {
                        torBridgeProbeRepository?.recordPassiveBandwidth(liveSettings, currentNetworkKey(), bridge, sample.bytesReadPerSec)
                    }
                }
                val needsHeartbeat = nowMs - lastHeartbeatMs >= 10_000L || !eventStream.circuitEstablished.value
                if (!needsHeartbeat) {
                    controlFailures = 0
                    circuitFailures = 0
                    continue
                }
                lastHeartbeatMs = nowMs
                val established = try {
                    val connection = checkNotNull(control)
                    controlRequest { connection.getInfo("status/circuit-established") }
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (error is CancellationException && error !is TimeoutCancellationException) throw error
                    null
                }
                controlFailures = if (established in setOf("0", "1")) 0 else controlFailures + 1
                circuitFailures = when (established) {
                    "0" -> circuitFailures + 1
                    "1" -> 0
                    else -> circuitFailures
                }
                if (controlFailures >= 3 || circuitFailures >= 30) break
            }
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                if (generationToken() == token && torProcess === process) {
                    if (bridge != null) rememberBridgeFailure(bridge, currentNetworkKey())
                    _state.value = _state.value.copy(phase = TorPhase.FAILED, error = "Tor connection was lost")
                }
            }
        }
    }
}
