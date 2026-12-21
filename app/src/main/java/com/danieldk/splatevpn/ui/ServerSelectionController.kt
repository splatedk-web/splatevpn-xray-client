package com.danieldk.splatevpn.ui

import android.util.Log
import android.widget.Toast
import androidx.lifecycle.viewModelScope
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.ExitCountry
import com.danieldk.splatevpn.data.NetworkAccessPolicy
import com.danieldk.splatevpn.data.ServerCountryHint
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.ServerPingSummary
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import com.danieldk.splatevpn.vpn.SplateVpnService
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Coordinates automatic server selection, ping/real-delay batch scans,
 * and cancellation state for [MainViewModel].
 */
internal class ServerSelectionController(
    private val vm: MainViewModel
) {
    fun autoSelectFastestServer(enableAutoBalancer: Boolean = false, onResult: (ServerNode?) -> Unit = {}) {
        if (vm._isPinging.value) {
            onResult(null)
            return
        }
        if (!NetworkAccessPolicy.hasPhysicalInternet(vm.context)) {
            if (enableAutoBalancer) setAutoSelect(true)
            vm.pendingAutoSelectWhenOnline = true
            vm.showNoInternetForChecks(willAutoRetry = true)
            onResult(null)
            return
        }
        vm.pendingAutoSelectWhenOnline = false
        vm.manualSelectionJob?.cancel()
        vm.manualSelectionJob = vm.viewModelScope.launch {
            if (vm._isPinging.value) { onResult(null); return@launch }
            vm._isPinging.value = true
            val best = try {
                vm.withChecksPolicy<ServerNode?>(null) {
                    if (enableAutoBalancer) setAutoSelect(true)
                    vm.serverRepository.autoSelectFastestServer(excludeIds = SplateVpnService.deadServerIds)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("MainViewModel", "Server selection failed: ${error.javaClass.simpleName}")
                val resources = localizedResources(
                    vm.context,
                    appLocale(vm.settingsManager.getAppLanguage(), Locale.getDefault())
                )
                Toast.makeText(vm.context, resources.getString(R.string.server_search_failed), Toast.LENGTH_LONG).show()
                null
            } finally {
                vm._isPinging.value = false
            }
            if (best == null && !NetworkAccessPolicy.hasPhysicalInternet(vm.context)) {
                vm.pendingAutoSelectWhenOnline = true
                vm.showNoInternetForChecks(willAutoRetry = true)
            } else if (best != null) {
                val preferred = vm.settingsManager.getBalancerPreferences().preferredCountry
                if (preferred.isNotEmpty()) {
                    val match = ExitCountry.match(
                        preferred,
                        vm.serverRepository.candidateMeasurementSnapshot(listOf(best))[best.id]?.country,
                        vm.serverRepository.rememberedCountry(best),
                        vm.serverRepository.matchesGeoIpCountry(best, preferred),
                        ServerCountryHint.extractCountry(best)
                    )
                    if (match >= ExitCountry.Match.UNKNOWN) {
                        val locale = appLocale(
                            vm.settingsManager.getAppLanguage(),
                            Locale.getDefault()
                        )
                        val countryName = Locale("", preferred).getDisplayCountry(locale)
                        Toast.makeText(
                            vm.context,
                            vm.localizedMessage(
                                ru = "Не удалось подобрать сервер для страны «$countryName». Выбран другой доступный узел.",
                                en = "Couldn't find a server for $countryName. Selected another available node.",
                                zh = "未能为 $countryName 选到服务器。已选择其他可用节点。",
                                fa = "سروری برای $countryName پیدا نشد. گره دیگری انتخاب شد."
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            val state = vm.vpnStatusManager.state.value
            if (best != null && (state == VpnState.RECONNECTING ||
                    (state == VpnState.CONNECTED && vm.vpnStatusManager.connectedServerId != best.id))
            ) {
                vm.dispatchVpnReload()
            }
            onResult(best)
        }
    }

    fun toggleAutoSelectServer(onResult: (ServerNode?) -> Unit = {}) {
        val newState = !vm.isAutoSelect.value
        setAutoSelect(newState)
        if (newState) {
            autoSelectFastestServer(enableAutoBalancer = true, onResult = onResult)
        } else {
            onResult(null)
        }
    }

    fun setAutoSelect(enabled: Boolean) {
        if (!enabled) {
            vm.pendingAutoSelectWhenOnline = false
            vm.quickPreferenceSelectionJob?.cancel()
            vm.manualSelectionJob?.cancel()
        }
        vm.settingsManager.setAutoSelectServer(enabled)
    }

    fun cancelPingChecks() {
        vm.pendingAutoSelectWhenOnline = false
        vm.quickPreferenceSelectionJob?.cancel()
        vm.pingChecksJob?.cancel()
        vm.manualSelectionJob?.cancel()
        vm._pingProgress.value = null
    }

    internal fun updatePingProgress(done: Int, total: Int) {
        vm._pingProgress.value = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    fun testAllPings(onFinished: (ServerPingSummary) -> Unit = {}) = runPingBatch(onFinished) {
        SplateVpnService.clearDeadServers()
        if (usesRealDelayForPing()) {
            vm.serverRepository.testAllRealDelays(::updatePingProgress)
        } else {
            vm.serverRepository.testAllPings(::updatePingProgress)
        }
    }

    fun testSubscriptionPings(subId: String, onFinished: (ServerPingSummary) -> Unit = {}) =
        runPingBatch(onFinished) { vm.serverRepository.testSubscriptionPings(subId, ::updatePingProgress) }

    fun testServersPing(servers: List<ServerNode>, onFinished: (ServerPingSummary) -> Unit = {}) {
        if (servers.isEmpty()) return
        runPingBatch(onFinished) {
            probeServers(servers, usesRealDelayForPing(), ::updatePingProgress)
        }
    }

    fun testFoldersPing(folders: List<Pair<String, List<ServerNode>>>, onFinished: (ServerPingSummary) -> Unit = {}) {
        val targets = folders.filter { (_, servers) -> servers.isNotEmpty() }
        if (targets.isEmpty()) return
        runPingBatch(onFinished) {
            val realDelay = usesRealDelayForPing()
            val total = targets.sumOf { (_, servers) -> servers.size }
            var checked = 0
            var available = 0
            for ((folderId, servers) in targets) {
                vm._activePingFolderId.value = folderId
                val previouslyChecked = checked
                val summary = probeServers(servers, realDelay) { done, _ ->
                    updatePingProgress(previouslyChecked + done, total)
                }
                checked += summary.checked
                available += summary.available
            }
            ServerPingSummary(checked, available)
        }
    }

    private fun usesRealDelayForPing(): Boolean =
        vm.settingsManager.getPingMode().lowercase() in listOf("real_delay", "http", "real")

    private suspend fun probeServers(
        servers: List<ServerNode>,
        realDelay: Boolean,
        onProgress: (Int, Int) -> Unit
    ): ServerPingSummary = if (realDelay) {
        vm.serverRepository.testServersRealDelay(servers, onProgress)
    } else {
        vm.serverRepository.testServersPing(servers, onProgress)
    }

    private fun runPingBatch(onFinished: (ServerPingSummary) -> Unit, probe: suspend () -> ServerPingSummary) {
        if (vm._isPinging.value) return
        if (!NetworkAccessPolicy.hasPhysicalInternet(vm.context)) {
            vm.showNoInternetForChecks(willAutoRetry = false)
            return
        }
        vm.pingChecksJob = vm.viewModelScope.launch {
            if (vm._isPinging.value) return@launch
            vm._isPinging.value = true
            vm._pingProgress.value = 0f
            val result = try {
                vm.withIgareckPing<ServerPingSummary?>(null) { probe() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.appLogManager.w("Ping", "Bulk ping interrupted by error: ${e.javaClass.simpleName}: ${e.message}")
                null
            } finally {
                vm._activePingFolderId.value = null
                vm._pingProgress.value = null
                vm._isPinging.value = false
            }
            result?.let(onFinished)
        }
    }

    fun testServerPing(server: ServerNode, onResult: (Long) -> Unit) {
        vm.viewModelScope.launch {
            val result = try {
                vm.withIgareckPing(server.ping, server) { vm.serverRepository.testPing(server) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.appLogManager.w("Ping", "Server ping error: ${e.javaClass.simpleName}")
                -1L
            }
            onResult(result)
        }
    }

    fun testServerRealDelay(server: ServerNode, onResult: (Long) -> Unit) {
        vm.viewModelScope.launch {
            val result = try {
                vm.withIgareckPing(server.ping, server) { vm.serverRepository.testRealDelay(server) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.appLogManager.w("Ping", "Server real-delay error: ${e.javaClass.simpleName}")
                -1L
            }
            onResult(result)
        }
    }
}
