package com.danieldk.splatevpn.vpn

import android.net.Network
import android.util.Log
import com.danieldk.splatevpn.data.NetworkAccessPolicy
import com.danieldk.splatevpn.data.ServerProbeRepository
import com.danieldk.splatevpn.data.WifiRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns background auto-balancer health monitoring, hot-standby pool refresh,
 * optimization evaluations, and disconnected-server recovery loops for [SplateVpnService].
 */
internal class VpnBalancerController(
    private val service: SplateVpnService
) {
    private var balancerJob: Job? = null
    private var standbyJob: Job? = null
    private var optimizationJob: Job? = null

    fun cancelStandbyAndOptimization() {
        standbyJob?.cancel()
        optimizationJob?.cancel()
    }

    fun cancelAll() {
        balancerJob?.cancel()
        balancerJob = null
        standbyJob?.cancel()
        standbyJob = null
        optimizationJob?.cancel()
        optimizationJob = null
    }

    fun startBackgroundServerRecovery() {
        if (service.recoveryJob?.isActive == true || service.isStopping.get() || !SplateVpnService.isServiceActive) return
        fun recovering() = !service.isStopping.get() && SplateVpnService.isServiceActive &&
            service.vpnStatusManager.state.value == VpnState.RECONNECTING &&
            service.settingsManager.isAutoSelectServer() &&
            service.settingsManager.getBalancerPreferences().monitorsConnection

        service.recoveryJob = service.serviceScope.launch {
            service.appLogManager.i("SplateVpn", "Запущен фоновый поиск серверов для восстановления связи...")
            var attempt = 0
            var previousUpstream = service.physicalNetworkFlow.value
            var wasWaitingForNetwork = !service.canProbePhysicalNetwork()
            while (isActive && recovering()) {
                val upstream = service.physicalNetworkFlow.value
                if (!service.canProbePhysicalNetwork()) {
                    wasWaitingForNetwork = true
                    val session = service.vpnStatusManager.sessionToken
                    SplateVpnService.vpnMutex.withLock {
                        if (recovering() && service.vpnStatusManager.sessionToken == session && service.physicalNetworkFlow.value == upstream) {
                            service.vpnStatusManager.setState(VpnState.RECONNECTING, "Ожидание сети. Поиск серверов…")
                            service.updateNotification("Splate VPN", "Ожидание сети. Поиск серверов…")
                        }
                    }
                    withTimeoutOrNull(5_000L) {
                        service.physicalNetworkFlow.first { it.network != null && service.canProbePhysicalNetwork() }
                    }
                    continue
                }

                val networkRestored = wasWaitingForNetwork || upstream != previousUpstream
                previousUpstream = upstream
                wasWaitingForNetwork = false
                attempt = if (networkRestored) 0 else attempt + 1

                val switched = service.physicalNetworkFlow.whileCurrentNetwork(upstream) {
                    if (networkRestored) {
                        SplateVpnService.clearDeadServers()
                        service.awaitPhysicalNetworkSettled()
                        service.appLogManager.i("SplateVpn", "Физическая сеть восстановлена; запускаем немедленный поиск сервера...")
                    } else {
                        delay(when {
                            attempt <= 2 -> 2_500L
                            attempt <= 5 -> 5_000L
                            else -> 8_000L
                        })
                    }
                    if (!recovering() || !service.canProbePhysicalNetwork()) return@whileCurrentNetwork false
                    val session = service.vpnStatusManager.sessionToken
                    val revision = service.settingsManager.selectionRevision()
                    fun stillCurrent() = service.canRecoverServers(VpnState.RECONNECTING, session, revision) &&
                        service.physicalNetworkFlow.value == upstream
                    SplateVpnService.vpnMutex.withLock {
                        if (stillCurrent()) {
                            service.vpnStatusManager.setState(VpnState.RECONNECTING, "Сервера не найдены. Поиск…", preserveSession = true)
                            service.updateNotification("Splate VPN", "Сервера не найдены. Поиск…")
                        }
                    }
                    if (!stillCurrent()) return@whileCurrentNetwork false
                    try {
                        if (!service.prepareIgareckDuringRecovery(
                                service.serverRepository.getActiveServerSync(),
                                requireTargetEligibility = true,
                                recovering = ::stillCurrent
                            )
                        ) {
                            return@whileCurrentNetwork false
                        }
                        if (attempt > 0 && attempt % 3 == 0 && SplateVpnService.deadServerIds.isNotEmpty()) {
                            SplateVpnService.clearDeadServers()
                        }
                        val current = service.serverRepository.selectedServer.first()
                        val found = service.serverRepository.autoSelectFastestServer(
                            excludeIds = SplateVpnService.deadServerIds,
                            urgent = true,
                            commitSelection = false,
                            allowSpeedProbe = false,
                            allowSlowFallback = attempt > 0 && attempt % 2 == 0
                        )
                        found != null && service.serverRepository.activateAutoCandidate(found, current, ::stillCurrent) &&
                            service.reloadAfterAutoSwitch(
                                ::stillCurrent,
                                "Найден рабочий сервер: '${found.name}' (${found.ping}ms)",
                                "Поиск нашёл рабочий сервер" to "Discovery found a working server"
                            )
                    } catch (_: WifiRequiredException) {
                        false
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (stillCurrent()) throw cancelled
                        false
                    } catch (error: Exception) {
                        service.appLogManager.w("SplateVpn", "Ошибка попытки восстановления: ${error.javaClass.simpleName}. Поиск будет повторён.")
                        Log.w("SplateVpn", "Recovery attempt failed", error)
                        false
                    }
                }
                if (switched == true) break
            }
        }
    }

    /** Health detection is independent of throughput and background optimization work. */
    fun startAutoBalancerJob() {
        balancerJob?.cancel()
        service.latencyMonitorJob?.cancel()
        standbyJob?.cancel()
        optimizationJob?.cancel()
        if (service.usingTor) return
        if (service.settingsManager.isAutoSelectServer() && service.settingsManager.getBalancerPreferences().maintainsStandby) {
            standbyJob = service.serviceScope.launch(Dispatchers.IO) {
                delay(2000)
                var nextSpeedSampleAt = 0L
                while (isActive && !service.isStopping.get() && service.settingsManager.isAutoSelectServer() &&
                    service.settingsManager.getBalancerPreferences().maintainsStandby
                ) {
                    try {
                        val powerAllowed = BalancerPowerPolicy.shouldRunStandbyRefresh(
                            isScreenInteractive = service.isScreenInteractive(),
                            isPowerSaveMode = service.isPowerSaveMode(),
                            batteryPercent = service.currentBatteryPercent()
                        )
                        if (powerAllowed && !service.speedtestManager.isRunning &&
                            service.serverRepository.activePingIds.value.isEmpty() &&
                            service.vpnStatusManager.state.value == VpnState.CONNECTED &&
                            service.canProbePhysicalNetwork()
                        ) {
                            val prefs = service.settingsManager.getBalancerPreferences()
                            val now = System.nanoTime() / 1_000_000
                            val sampleDownload = prefs.metric.measuresSpeed &&
                                now >= nextSpeedSampleAt && optimizationJob?.isActive != true &&
                                service.vpnStatusManager.downBytesPerSec.value < 100_000L
                            if (sampleDownload) nextSpeedSampleAt = now + prefs.optimizationMinutes * 60_000L
                            service.serverRepository.refreshStandbyServers(SplateVpnService.deadServerIds.toSet(), sampleDownload)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SplateVpn", "Standby check: ${e.message}")
                    }
                    delay(ServerProbeRepository.STANDBY_PROOF_FRESH_MS / 2)
                }
            }
        }
        if (!service.settingsManager.isAutoSelectServer() || !service.settingsManager.getBalancerPreferences().monitorsConnection) {
            service.startConnectedLatencyMonitor()
            return
        }

        balancerJob = service.serviceScope.launch(Dispatchers.IO) {
            delay(1000)
            var baselinePing = service.vpnStatusManager.tunnelRttMsValue.takeIf { it > 0 }
                ?: service.vpnStatusManager.connectedServerProfile?.ping?.takeIf { it > 0 }
                ?: -1L
            var degradedSamples = 0
            val stableLatency = StableLatencyWindow()
            var failedSamples = 0
            var nextGoalAttemptAt = 0L
            var goalVerifiedNodeId: String? = null
            var nextOptimizationAt = System.nanoTime() / 1_000_000 + service.settingsManager.getBalancerPreferences().optimizationMinutes * 60_000L
            var lastActiveProbeAtMs = 0L
            var lastSampleRxBytes = service.vpnStatusManager.sessionRxBytes.value
            var lastSampleTxBytes = service.vpnStatusManager.sessionTxBytes.value
            var lastCheckedNetwork: Network? = service.currentNetwork
            var lastStabilityRewardAtMs = System.nanoTime() / 1_000_000

            while (isActive && !service.isStopping.get()) {
                if (service.vpnStatusManager.state.value == VpnState.RECONNECTING) {
                    delay(500)
                    continue
                }
                if (service.vpnStatusManager.state.value != VpnState.CONNECTED) break
                if (!service.settingsManager.isAutoSelectServer()) break
                val prefs = service.settingsManager.getBalancerPreferences()
                if (!prefs.monitorsConnection) break
                if (!service.settingsManager.areChecksAllowed()) {
                    failedSamples = 0
                    degradedSamples = 0
                    stableLatency.reset()
                    delay(prefs.healthIntervalSeconds * 1000L)
                    continue
                }
                try {
                    val node = service.vpnStatusManager.connectedServerProfile
                    if (node != null && node.id == service.vpnStatusManager.connectedServerId) {
                        val nowMonoMs = System.nanoTime() / 1_000_000
                        val activeNet = service.currentNetwork
                        val networkSwitched = activeNet != lastCheckedNetwork
                        if (networkSwitched) {
                            lastCheckedNetwork = activeNet
                            lastActiveProbeAtMs = 0L
                            stableLatency.reset()
                            baselinePing = -1L
                            degradedSamples = 0
                            failedSamples = 0
                        }
                        val curRx = service.vpnStatusManager.sessionRxBytes.value
                        val curTx = service.vpnStatusManager.sessionTxBytes.value
                        val deltaRx = (curRx - lastSampleRxBytes).coerceAtLeast(0L)
                        val deltaTx = (curTx - lastSampleTxBytes).coerceAtLeast(0L)
                        lastSampleRxBytes = curRx
                        lastSampleTxBytes = curTx

                        val stallDetected = service.stallDetector.recordTrafficSample(curRx, curTx, nowMonoMs) ||
                            service.stallDetector.consumePrimaryStallTrigger()
                        val wakeForced = service.screenWakeRequested
                        if (wakeForced) service.screenWakeRequested = false

                        // Aggregate TUN stats include direct RU, SmartDNS, multi-egress and standby traffic.
                        // Without an exposed Xray gRPC StatsService port, only skip active probes in pure
                        // single-proxy global mode where TUN bytes strictly reflect the primary outbound.
                        val pureSingleProxyGlobal = service.settingsManager.getRoutingMode() == "global" &&
                            !service.preparedHasMultiEgress && !service.preparedHasOtherRoutes &&
                            !(service.settingsManager.isBypassAi() && service.settingsManager.getAiRoutingMode() == "dns_ai")

                        val skipActiveProbe = !stallDetected && !wakeForced && !networkSwitched &&
                            BalancerPowerPolicy.shouldSkipActiveHealthProbe(
                                deltaRxBytes = if (pureSingleProxyGlobal) deltaRx else 0L,
                                deltaTxBytes = if (pureSingleProxyGlobal) deltaTx else 0L,
                                recentXrayErrors = service.stallDetector.recentPrimaryErrorCount(nowMonoMs),
                                msSinceLastActiveProbe = if (lastActiveProbeAtMs == 0L) Long.MAX_VALUE else nowMonoMs - lastActiveProbeAtMs,
                                failedSamples = failedSamples,
                                trustAggregateTraffic = pureSingleProxyGlobal
                            )

                        val recent = service.serverRepository.qualityTracker.recentLatencies(node.id)
                        val budget = tunnelProbeBudgetMs(
                            baselinePing,
                            recent = if (recent.size >= 4) recent else service.insights.link.value.history.good
                        )
                        val probeSession = service.vpnStatusManager.sessionToken
                        val probeNetwork = service.currentNetwork
                        val probeSelection = service.settingsManager.selectionRevision()
                        val proofConfiguration = service.preparedProofConfiguration
                        val proofNetwork = NetworkAccessPolicy.physicalNetworkKey(service)
                        fun currentProbe() = service.canRecoverServers(VpnState.CONNECTED, probeSession, probeSelection) &&
                            service.currentNetwork == probeNetwork && service.vpnStatusManager.connectedServerId == node.id
                        val useTcpDisplay = service.shouldUseTcpDisplayPing(node)
                        val measuredPing = if (skipActiveProbe) null else {
                            lastActiveProbeAtMs = nowMonoMs
                            service.vpnStatusManager.checkTunnel(
                                timeoutMs = budget,
                                forcePayload = failedSamples > 0 || stallDetected,
                                publishDisplayRtt = !useTcpDisplay,
                                payloadMaxAgeMs = if (prefs.maintainsStandby) {
                                    (prefs.healthIntervalSeconds * 2_000L).coerceIn(10_000L, 30_000L)
                                } else 30_000L
                            ).delayMs
                        }
                        if (!currentProbe()) {
                            failedSamples = 0
                            degradedSamples = 0
                            stableLatency.reset()
                            continue
                        }
                        val confirmedLatency = measuredPing?.let(stableLatency::record)
                        val ping = measuredPing ?: service.vpnStatusManager.tunnelRttMsValue.takeIf { it > 0L }
                            ?: baselinePing.takeIf { it > 0L } ?: 100L
                        if (ping > 0) {
                            failedSamples = 0
                            val currentSession = service.vpnStatusManager.sessionToken
                            service.tunnelHealthAdvisor.clearTransientTunnelFailure(node.id, currentSession)
                            if (!skipActiveProbe) {
                                service.serverRepository.recordTunnelSuccess(node, ping, proofConfiguration, proofNetwork)
                                service.serverRepository.updateServerPingIfUnchanged(node, ping)
                                val displayPing = service.measureConnectedDisplayPing(node, ping, probeNetwork)
                                if (displayPing > 0 && currentProbe()) {
                                    service.vpnStatusManager.updateRttIfCurrent(currentSession, displayPing)
                                }
                            }
                            if (nowMonoMs - lastStabilityRewardAtMs >= 60_000L) {
                                lastStabilityRewardAtMs = nowMonoMs
                                service.serverRepository.recordSessionStability(node.id, 1)
                            }
                            val severelyDegraded = !skipActiveProbe && baselinePing > 0 && ping > 350L && ping > baselinePing * 2.2
                            if (!skipActiveProbe) {
                                degradedSamples = if (severelyDegraded) degradedSamples + 1 else 0
                                val reference = confirmedLatency ?: ping
                                if (!severelyDegraded) baselinePing = if (baselinePing <= 0) reference
                                    else (baselinePing * 0.85 + reference * 0.15).toLong()
                            }
                            val now = System.nanoTime() / 1_000_000
                            val canCompare = prefs.metric.measuresSpeed ||
                                confirmedLatency != null
                            val periodic = canCompare && now >= nextOptimizationAt
                            if (periodic) nextOptimizationAt = now + prefs.optimizationMinutes * 60_000L
                            val goalQualifiedNow = !prefs.needsServiceQualification ||
                                service.serverRepository.qualifiesForGoal(node)
                            if (goalQualifiedNow) {
                                goalVerifiedNodeId = node.id
                            }
                            val goalRecheckIntervalMs = if (goalVerifiedNodeId == node.id) {
                                maxOf(prefs.optimizationMinutes * 60_000L, 5 * 60_000L)
                            } else {
                                30_000L
                            }
                            val goalPending = !goalQualifiedNow && now >= nextGoalAttemptAt
                            val optimizationAllowed = prefs.optimizesConnection && canCompare &&
                                !service.speedtestManager.isRunning &&
                                (degradedSamples >= 3 || periodic) &&
                                service.vpnStatusManager.downBytesPerSec.value < 100_000L &&
                                SplateVpnService.canAutoSwitch(isDeadNode = false, optimizeCooldownMs = prefs.cooldownSeconds * 1000L)
                            if ((goalPending || optimizationAllowed) && optimizationJob?.isActive != true && service.canProbePhysicalNetwork()) {
                                if (goalPending) nextGoalAttemptAt = now + goalRecheckIntervalMs
                                val verifyGoalOnly = goalPending && !optimizationAllowed
                                optimizationJob = service.serviceScope.launch(Dispatchers.IO) {
                                    val session = service.vpnStatusManager.sessionToken
                                    val selectionRevision = service.settingsManager.selectionRevision()
                                    val network = service.currentNetwork
                                    fun stillCurrent(allowDuringSpeedtest: Boolean = false) =
                                        service.canRecoverServers(VpnState.CONNECTED, session, selectionRevision) &&
                                            service.currentNetwork == network && (allowDuringSpeedtest || !service.speedtestManager.isRunning)
                                    try {
                                        val decision = service.serverRepository.evaluateBetterServer(
                                            node, confirmedLatency ?: ping, SplateVpnService.deadServerIds.toSet(),
                                            minImprovementRatio = prefs.improvementPercent / 100f,
                                            verifyGoalOnly = verifyGoalOnly
                                        )
                                        service.autoSwitchMutex.withLock {
                                            val latest = service.settingsManager.getBalancerPreferences()
                                            if (decision.goalLost) {
                                                val stillValid = stillCurrent(allowDuringSpeedtest = true)
                                                val candidate = decision.candidate
                                                if (candidate != null && stillValid && latest == prefs &&
                                                    SplateVpnService.canAutoSwitch(isDeadNode = true) &&
                                                    service.serverRepository.activateAutoCandidate(candidate, node) { stillCurrent(allowDuringSpeedtest = true) }
                                                ) {
                                                    service.reloadAfterAutoSwitch(
                                                        { stillCurrent(allowDuringSpeedtest = true) },
                                                        "Балансировщик: целевой сервис недоступен, переход на '${candidate.name}' (${candidate.ping}ms)",
                                                        "Целевой сервис недоступен · смена сервера" to "Target unavailable · switching server"
                                                    )
                                                } else if (candidate == null && stillValid && latest == prefs) {
                                                    withContext(Dispatchers.Main.immediate) {
                                                        if (stillCurrent(allowDuringSpeedtest = true)) {
                                                            service.appLogManager.w("SplateVpn", "Узел '${node.name}' потерял доступ к целевому сервису; альтернатив пока не найдено.")
                                                            service.vpnStatusManager.setState(VpnState.RECONNECTING, "Сервера не найдены. Поиск…")
                                                            service.updateNotification("Splate VPN", "Сервера не найдены. Поиск…")
                                                            startBackgroundServerRecovery()
                                                        }
                                                    }
                                                }
                                            } else {
                                                val better = decision.candidate
                                                if (better != null && stillCurrent() && latest == prefs &&
                                                    latest.optimizesConnection &&
                                                    SplateVpnService.canAutoSwitch(isDeadNode = false, optimizeCooldownMs = latest.cooldownSeconds * 1000L) &&
                                                    service.serverRepository.activateAutoCandidate(better, node) { stillCurrent() }
                                                ) {
                                                    service.reloadAfterAutoSwitch(
                                                        { stillCurrent() },
                                                        "Балансировщик: переход на проверенный стабильный узел '${better.name}' (${better.ping}ms)",
                                                        "Подтверждено улучшение · смена сервера" to "Better performance confirmed · switching server"
                                                    )
                                                }
                                            }
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Log.w("SplateVpn", "Optimization: ${e.message}")
                                    }
                                }
                                if (optimizationAllowed) degradedSamples = 0
                            }
                        } else if (service.canProbePhysicalNetwork()) {
                            failedSamples++
                            if (!stallDetected && failedSamples < prefs.failureConfirmations - 1) {
                                delay(minOf(500L, prefs.healthIntervalSeconds * 1000L))
                                continue
                            }
                            // Independent endpoints plus a second check avoid switching on one timeout.
                            // When failureConfirmations <= 2, wait briefly so a mobile micro-drop does not cause a false failover.
                            val confirmDelayMs = if (prefs.failureConfirmations <= 2 && !stallDetected) {
                                minOf(800L, prefs.healthIntervalSeconds * 1000L)
                            } else {
                                200L
                            }
                            delay(confirmDelayMs)
                            if (!isActive || service.isStopping.get() || !service.settingsManager.isAutoSelectServer()) break
                            val confirmedTimeout = tunnelProbeBudgetMs(baselinePing, confirmation = true, recent = recent)
                            if (!currentProbe()) { failedSamples = 0; continue }
                            val useTcpDisplayConfirmed = service.shouldUseTcpDisplayPing(node)
                            val confirmation = service.vpnStatusManager.checkTunnel(
                                timeoutMs = confirmedTimeout,
                                forcePayload = true,
                                publishDisplayRtt = !useTcpDisplayConfirmed
                            )
                            if (!currentProbe()) { failedSamples = 0; continue }
                            val confirmed = confirmation.delayMs
                            if (confirmed > 0) {
                                failedSamples = 0
                                val currentSession = service.vpnStatusManager.sessionToken
                                service.tunnelHealthAdvisor.clearTransientTunnelFailure(node.id, currentSession)
                                service.serverRepository.recordTunnelSuccess(node, confirmed, proofConfiguration, proofNetwork)
                                service.serverRepository.updateServerPingIfUnchanged(node, confirmed)
                                val displayPing = service.measureConnectedDisplayPing(node, confirmed, probeNetwork)
                                if (displayPing > 0 && currentProbe()) {
                                    service.vpnStatusManager.updateRttIfCurrent(currentSession, displayPing)
                                }
                            } else {
                                failedSamples = 0
                                if (service.recoverConnection(
                                        node, probeSession, confirmation.smallResponsePassed,
                                        if (stallDetected) "Обнаружен тихий затык / потеря входящего трафика (Blackhole)"
                                        else "${prefs.failureConfirmations} проверок реального трафика через туннель не прошли"
                                    )
                                ) {
                                    break
                                } else if (service.vpnStatusManager.state.value == VpnState.CONNECTED) {
                                    delay(1_000L)
                                    continue
                                }
                            }
                        } else {
                            failedSamples = 0
                            degradedSamples = 0
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SplateVpn", "Balancer check: ${e.message}")
                }
                val interactiveNow = service.isScreenInteractive()
                val sleepTotalMs = BalancerPowerPolicy.effectiveHealthIntervalMs(
                    baseIntervalSeconds = service.settingsManager.getBalancerPreferences().checkSeconds,
                    isScreenInteractive = interactiveNow,
                    isPowerSaveMode = service.isPowerSaveMode(),
                    batteryPercent = service.currentBatteryPercent()
                )
                if (!interactiveNow) {
                    // Screen off: sleep without 1 Hz polling wakeups; wake immediately on screen-on signal.
                    if (!service.screenWakeRequested && !service.stallDetector.consumePrimaryStallTrigger()) {
                        withTimeoutOrNull(sleepTotalMs) { service.balancerWakeup.receive() }
                    }
                } else {
                    var slept = 0L
                    while (slept < sleepTotalMs && isActive && !service.isStopping.get()) {
                        if (service.screenWakeRequested || service.stallDetector.consumePrimaryStallTrigger()) break
                        val rx = service.vpnStatusManager.sessionRxBytes.value
                        val tx = service.vpnStatusManager.sessionTxBytes.value
                        if (service.stallDetector.recordTrafficSample(rx, tx)) break
                        val step = minOf(2_000L, sleepTotalMs - slept)
                        if (withTimeoutOrNull(step) { service.balancerWakeup.receive() } != null) break
                        slept += step
                    }
                }
            }
        }
    }
}
