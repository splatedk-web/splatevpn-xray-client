package com.danieldk.splatevpn.ui

import android.content.Context
import com.danieldk.splatevpn.data.QuickServerSelection
import com.danieldk.splatevpn.data.RU_BLACKLIST_PRESET_IDS
import com.danieldk.splatevpn.data.RuSubscriptionListMode
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.ServerRepository
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.data.SubscriptionDeviceDefaults
import com.danieldk.splatevpn.data.SubscriptionDeviceProfile
import com.danieldk.splatevpn.data.SubscriptionHwidException
import com.danieldk.splatevpn.data.SubscriptionHwidPolicy
import com.danieldk.splatevpn.data.SubscriptionUpdateReport
import com.danieldk.splatevpn.data.SubscriptionUserAgent
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import com.danieldk.splatevpn.vpn.VpnState
import com.danieldk.splatevpn.vpn.VpnStatusManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Manages subscription CRUD, HWID/User-Agent overrides, preset restoration,
 * and RU list-mode switching for [MainViewModel].
 */
internal class SubscriptionController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val serverRepository: ServerRepository,
    private val settingsManager: SettingsManager,
    private val vpnStatusManager: VpnStatusManager,
    private val selectedServer: () -> ServerNode?,
    private val isAutoSelect: () -> Boolean,
    private val isConnected: () -> Boolean,
    private val stopVpnIfServerAffected: ((ServerNode) -> Boolean) -> Unit,
    private val emitReconnect: suspend () -> Unit,
    private val autoSelectFastestServer: (Boolean) -> Unit
) {
    val updatingSubscriptionIds = serverRepository.updatingSubscriptionIds

    private val _restoringPresetSubscriptions = MutableStateFlow(false)
    val restoringPresetSubscriptions = _restoringPresetSubscriptions.asStateFlow()

    fun canSendSubscriptionHwid(url: String): Boolean = SubscriptionHwidPolicy.canSend(url)

    fun isSubscriptionHwidEnabled(url: String): Boolean = settingsManager.isSubscriptionHwidEnabled(url)

    fun setSubscriptionHwidEnabled(url: String, enabled: Boolean) {
        if (canSendSubscriptionHwid(url)) settingsManager.setSubscriptionHwidEnabled(url, enabled)
    }

    suspend fun loadSubscriptionDeviceDefaults(url: String): SubscriptionDeviceDefaults? =
        withContext(Dispatchers.IO) { settingsManager.getSubscriptionDeviceDefaults(url) }

    fun getSubscriptionDeviceProfile(url: String): SubscriptionDeviceProfile =
        settingsManager.getSubscriptionDeviceProfile(url)

    fun setSubscriptionDeviceProfile(url: String, profile: SubscriptionDeviceProfile) {
        if (canSendSubscriptionHwid(url)) settingsManager.setSubscriptionDeviceProfile(url, profile)
    }

    fun getSubscriptionUserAgent(url: String) = settingsManager.getSubscriptionUserAgent(url)

    fun getLastResolvedSubscriptionUserAgent(url: String) = settingsManager.getLastResolvedSubscriptionUserAgent(url)

    fun setSubscriptionUserAgent(url: String, agent: SubscriptionUserAgent) =
        settingsManager.setSubscriptionUserAgent(url, agent)

    internal fun localizedSubscriptionResult(result: Result<Int>): Result<Int> {
        val error = result.exceptionOrNull() ?: return result
        val hwidError = generateSequence(error) { it.cause }.take(12)
            .filterIsInstance<SubscriptionHwidException>().firstOrNull() ?: return result
        val resources = localizedResources(
            context,
            appLocale(settingsManager.getAppLanguage(), Locale.getDefault())
        )
        return Result.failure(IllegalStateException(subscriptionErrorText(resources, hwidError), hwidError))
    }

    fun importSubscription(
        url: String,
        title: String? = null,
        hwid: Boolean? = null,
        hwidProfile: SubscriptionDeviceProfile? = null,
        userAgent: SubscriptionUserAgent? = null,
        onResult: (Result<Int>) -> Unit
    ) {
        scope.launch {
            if (hwid != null) setSubscriptionHwidEnabled(url, hwid)
            if (hwid == true && hwidProfile != null) setSubscriptionDeviceProfile(url, hwidProfile)
            if (userAgent != null) setSubscriptionUserAgent(url, userAgent)
            onResult(localizedSubscriptionResult(serverRepository.importSubscription(url, title)))
        }
    }

    fun updateSubscription(subId: String, onResult: (Result<Int>) -> Unit) {
        scope.launch {
            val res = serverRepository.updateSubscription(subId)
            onResult(localizedSubscriptionResult(res))
        }
    }

    fun deleteSubscription(subId: String) {
        deleteServerFolders(setOf(subId), personal = false)
    }

    fun deleteServerFolders(subIds: Set<String>, personal: Boolean) {
        scope.launch {
            stopVpnIfServerAffected { it.subId in subIds || personal && QuickServerSelection.isPersonal(it) }
            serverRepository.deleteFolders(subIds, deletePersonal = personal)
            settingsManager.invalidateServerSelection()
        }
    }

    fun toggleSubscriptionEnabled(subId: String, enabled: Boolean) {
        setServerFoldersEnabled(setOf(subId), personal = false, enabled = enabled)
    }

    fun setServerFoldersEnabled(subIds: Set<String>, personal: Boolean, enabled: Boolean) {
        scope.launch {
            if (subIds.isNotEmpty()) serverRepository.setSubscriptionsEnabled(subIds, enabled)
            if (personal) settingsManager.setPersonalFolderEnabled(enabled)
            settingsManager.invalidateServerSelection()
            if (!enabled) {
                stopVpnIfServerAffected {
                    it.subId in subIds || personal && QuickServerSelection.isPersonal(it)
                }
            }
        }
    }

    fun setRuListMode(mode: RuSubscriptionListMode) {
        scope.launch {
            val changed = serverRepository.applyRuListMode(mode)
            if (!changed) return@launch
            settingsManager.invalidateServerSelection()
            val disabledSubIds = if (mode == RuSubscriptionListMode.WHITELIST) {
                RU_BLACKLIST_PRESET_IDS
            } else {
                emptySet()
            }
            val current = selectedServer()
            val vpnActive = vpnStatusManager.state.value in setOf(
                VpnState.CONNECTED,
                VpnState.RECONNECTING
            )
            if (current != null && current.subId in disabledSubIds && isAutoSelect() && vpnActive) {
                autoSelectFastestServer(true)
            }
        }
    }

    fun toggleSubscriptionAutoUpdate(subId: String, autoUpdate: Boolean) {
        scope.launch {
            serverRepository.setSubscriptionAutoUpdate(subId, autoUpdate)
        }
    }

    fun editSubscription(subId: String, name: String, url: String, backup: String? = null, onResult: (Result<Unit>) -> Unit) {
        scope.launch { onResult(serverRepository.editSubscription(subId, name, url, backup)) }
    }

    fun setSubscriptionRetention(id: String, enabled: Boolean, callback: (Result<Unit>) -> Unit) {
        scope.launch {
            callback(
                runCatching { serverRepository.setSubscriptionRetention(id, enabled) }
                    .onFailure { if (it is CancellationException) throw it }
            )
        }
    }

    fun purgeRetainedNodes(id: String, callback: (Result<Int>) -> Unit) {
        scope.launch {
            val result = runCatching { serverRepository.purgeRetainedNodes(id) }
                .onFailure { if (it is CancellationException) throw it }
            if (result.isSuccess && isConnected()) emitReconnect()
            callback(result)
        }
    }

    fun setSubscriptionRulesEnabled(id: String, enabled: Boolean, expectedRulesJson: String?, callback: (Result<Unit>) -> Unit) {
        scope.launch {
            val result = serverRepository.setSubscriptionRulesEnabled(id, enabled, expectedRulesJson)
            if (result.isSuccess && isConnected()) emitReconnect()
            callback(result)
        }
    }

    fun updateAllSubscriptions(onResult: (SubscriptionUpdateReport) -> Unit) {
        scope.launch {
            val report = try {
                serverRepository.refreshSubscriptions(manual = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SubscriptionUpdateReport(0, listOf("" to (e.localizedMessage ?: "Update failed")))
            }
            onResult(report)
        }
    }

    fun restorePresetSubscriptions(onResult: (Result<Int>) -> Unit) {
        if (!_restoringPresetSubscriptions.compareAndSet(expect = false, update = true)) return
        scope.launch {
            try {
                onResult(serverRepository.restorePresetSubscriptions())
            } finally {
                _restoringPresetSubscriptions.value = false
            }
        }
    }
}
