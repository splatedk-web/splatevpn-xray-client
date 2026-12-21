package com.danieldk.splatevpn.ui.screens

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen

internal enum class TvAntiDpiState {
    OFF, CHECKING, STARTING, AUTHORIZE, RESTORING, STOPPED, ERROR, ADB, ROOT, SOCKET;

    val running get() = this == ADB || this == ROOT || this == SOCKET

    fun label(strings: AppStrings) = when (this) {
        OFF -> strings.localized("Выкл", "Off")
        CHECKING -> strings.localized("Проверка…", "Checking…")
        STARTING -> strings.localized("Запуск…", "Starting…")
        AUTHORIZE -> strings.localized("Разрешите ADB", "Allow ADB")
        RESTORING -> strings.localized("Восстановление…", "Reconnecting…")
        STOPPED -> strings.localized("Не запущен", "Not running")
        ERROR -> strings.localized("Ошибка", "Error")
        ADB -> strings.localized("Работает · ADB", "Active · ADB")
        ROOT -> strings.localized("Работает · Root", "Active · Root")
        SOCKET -> strings.localized("Сокетный · Вкл", "Socket · On")
    }

    fun color(colors: AppThemeColors) = when {
        running -> colors.accentEmerald
        this == ERROR -> colors.accentCrimson
        this == OFF -> colors.textSecondary
        else -> colors.accentAmber
    }
}

internal fun tvAntiDpiState(
    enabled: Boolean, status: IgareckRuntime.Status?, operation: Boolean,
    adbFailed: Boolean, vpn: VpnState, preferred: HybridBypassEngine = HybridBypassEngine.AUTO
): TvAntiDpiState {
    if (status?.plainAdbStage == "authorization") return TvAntiDpiState.AUTHORIZE
    if (!status?.plainAdbStage.isNullOrBlank() || status?.rootActivating == true) return TvAntiDpiState.STARTING
    if (enabled && (preferred == HybridBypassEngine.AUTO || status?.activeEngine == preferred)) {
        when (status?.activeEngine) {
            HybridBypassEngine.ADB_NFQWS2 -> return TvAntiDpiState.ADB
            HybridBypassEngine.ROOT_NFQWS2 -> return TvAntiDpiState.ROOT
            HybridBypassEngine.SOCKET_ZERO_ROOT -> return TvAntiDpiState.SOCKET
            else -> Unit
        }
    }
    if (operation) return TvAntiDpiState.STARTING
    if (adbFailed) return TvAntiDpiState.ERROR
    if (!enabled) return TvAntiDpiState.OFF
    if (status == null) return TvAntiDpiState.CHECKING
    if (vpn == VpnState.RECONNECTING) return TvAntiDpiState.RESTORING
    if (status.activationBusy || (status.startRequest > 0 && !status.startComplete) ||
        vpn == VpnState.CONNECTING || vpn == VpnState.STARTING_CORE) return TvAntiDpiState.STARTING
    if (status.activationFailed || status.startFailure.isNotBlank() || status.effectiveFailure.isNotBlank())
        return TvAntiDpiState.ERROR
    return TvAntiDpiState.STOPPED
}

@Composable
internal fun rememberTvAntiDpiStatus(
    viewModel: MainViewModel, checkCompatibility: Boolean = false
): Pair<IgareckRuntime.Status?, TvAntiDpiState> {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val config by viewModel.chainProxyConfig.collectAsState()
    val operation by viewModel.igareckOperationRunning.collectAsState()
    val failed by viewModel.plainAdbFailed.collectAsState()
    val vpn by viewModel.vpnState.collectAsState()
    val enabled = config.mode == ChainProxyMode.IGARECK
    val observe = enabled || operation || checkCompatibility
    var status by remember(observe) { mutableStateOf<IgareckRuntime.Status?>(null) }
    LaunchedEffect(owner, context, observe) {
        if (!observe) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                IgareckRuntime.observeStatus(context).retryWhen { error, _ ->
                    if (error !is Exception || error is kotlinx.coroutines.CancellationException) return@retryWhen false
                    status = null
                    delay(2000)
                    true
                }.collect { status = it }
            } finally {
                status = null
            }
        }
    }
    return status to tvAntiDpiState(enabled, status, operation, failed, vpn, config.engine)
}
