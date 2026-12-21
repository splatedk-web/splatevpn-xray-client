package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.*
import com.danieldk.splatevpn.ui.theme.*
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun Modifier.homeStatusGlass(active: Boolean, horizontalPadding: Dp): Modifier =
    liquidGlass(
        cornerRadius = 20,
        accentBorder = if (active) LocalAppThemeColors.current.accentConnected.copy(alpha = 0.6f) else null,
        innerSheen = true
    ).heightIn(min = 36.dp).padding(horizontal = horizontalPadding, vertical = 7.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeConnectionStatus(viewModel: MainViewModel, chain: ChainProxyConfig, vpnState: VpnState,
                                  onToggleConnect: () -> Unit, timer: @Composable () -> Unit) {
    if (!chain.mode.showHomeAntiDpi) {
        timer()
        return
    }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val needsSetup by viewModel.igareckNeedsSetup.collectAsState()
    val operation by viewModel.igareckOperationRunning.collectAsState()
    val tv = remember(context) { IgareckRuntime.isTelevision(context) }
    var status by remember { mutableStateOf<IgareckRuntime.Status?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    var inFlight by remember { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf(false) }
    var resumeRequest by rememberSaveable { mutableStateOf(false) }
    var waitingForAndroid by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val latestChain by rememberUpdatedState(chain)
    val latestState by rememberUpdatedState(vpnState)
    val retryVpn by rememberUpdatedState(onToggleConnect)
    val latestNeedsSetup by rememberUpdatedState(needsSetup)

    fun actionFor(current: IgareckRuntime.Status): AntiDpiAction {
        val engine = IgareckRuntime.resolveEffectiveEngine(latestChain.engine, current, tv)
        return antiDpiAction(latestChain.mode, engine, current, operation)
    }

    fun request(action: AntiDpiAction) {
        if (inFlight) return
        when (action) {
            AntiDpiAction.HIDDEN, AntiDpiAction.BUSY -> return
            AntiDpiAction.ROOT -> viewModel.activateRootAntiDpi()
            AntiDpiAction.NETWORK_ACCESS, AntiDpiAction.WIFI, AntiDpiAction.WIRELESS -> {
                resumeRequest = true
                runCatching {
                    when (action) {
                        AntiDpiAction.NETWORK_ACCESS -> openNetworkPermissionSettings(context)
                        AntiDpiAction.WIFI -> openWifiSettings(context)
                        else -> openWirelessDebugging(context)
                    }
                }.onFailure { resumeRequest = false; setup = true }
            }
            AntiDpiAction.RECONNECT, AntiDpiAction.PICK_DEVICE -> {
                inFlight = true
                val original = latestChain
                val retry = latestNeedsSetup && latestState == VpnState.FAILED
                scope.launch {
                    try {
                        val port = if (action == AntiDpiAction.PICK_DEVICE) {
                            withTimeoutOrNull(60000) { IgareckRuntime.pickAdbConnectionPort(context) }
                                ?.takeIf { it in 1024..65535 } ?: return@launch
                        } else 0
                        if (latestChain != original) return@launch
                        val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { IgareckRuntime.status(context) }
                        if (!fresh.activated && !fresh.activationBusy) {
                            if (!fresh.paired || !fresh.networkPermission || !fresh.wifiConnected) {
                                setup = true
                                return@launch
                            }
                            IgareckRuntime.activate(context, IgareckRuntime.ActivationAction.RECONNECT, port = port)
                        }
                        val activated = withTimeoutOrNull(55000) {
                            var sawBusy = false
                            var ticks = 0
                            while (true) {
                                delay(350)
                                val check = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { IgareckRuntime.status(context) }
                                status = check
                                if (check.activated) break
                                sawBusy = sawBusy || check.activationBusy
                                if (!check.activationBusy && (sawBusy || ++ticks > 4) && check.activationFailed) return@withTimeoutOrNull false
                                if (!check.paired || !check.wifiConnected || !check.networkPermission) return@withTimeoutOrNull false
                            }
                            true
                        } == true
                        if (latestChain != original) return@launch
                        if (!activated) setup = true
                        else if (retry && latestNeedsSetup && latestState == VpnState.FAILED &&
                            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) retryVpn()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        setup = true
                    } finally {
                        inFlight = false
                        refresh++
                    }
                }
            }
            AntiDpiAction.READY, AntiDpiAction.ACTIVE ->
                if (latestNeedsSetup && latestState == VpnState.FAILED) retryVpn() else setup = true
            AntiDpiAction.SETUP -> setup = true
        }
    }

    LaunchedEffect(owner, chain.mode, refresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Android 17 can restore wireless debugging a few seconds after the trusted Wi-Fi
            // comes back. Only continue a request made here, never enable a module on app open.
            if (resumeRequest) {
                waitingForAndroid = true
                try {
                    val ready = withTimeoutOrNull(8000) {
                        IgareckRuntime.observeStatus(context).first { current ->
                            status = current
                            actionFor(current) in setOf(AntiDpiAction.RECONNECT, AntiDpiAction.ACTIVE,
                                AntiDpiAction.READY, AntiDpiAction.SETUP, AntiDpiAction.PICK_DEVICE)
                        }
                    }
                    resumeRequest = false
                    if (ready != null && actionFor(ready) == AntiDpiAction.RECONNECT) request(AntiDpiAction.RECONNECT)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    resumeRequest = false
                    unavailable = true
                } finally {
                    waitingForAndroid = false
                }
            }
            IgareckRuntime.observeStatus(context, idleMs = 2500)
                .catch { unavailable = true }
                .collect { current ->
                    status = current
                    unavailable = false
                    if (resumeRequest) {
                        resumeRequest = false
                        if (actionFor(current) == AntiDpiAction.RECONNECT) request(AntiDpiAction.RECONNECT)
                    }
                }
        }
    }

    val action = when {
        inFlight || waitingForAndroid -> AntiDpiAction.BUSY
        unavailable -> AntiDpiAction.SETUP
        else -> status?.let(::actionFor) ?: AntiDpiAction.BUSY
    }
    if (action == AntiDpiAction.HIDDEN) {
        timer()
        return
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(Modifier.align(Alignment.CenterVertically)) { timer() }
        AntiDpiChip(action, status?.effectiveProfile.orEmpty(), { request(action) }, { setup = true })
    }
    if (setup) IgareckSetupDialog(enableOnConfirm = false, allowDisconnect = false,
        socketMode = status?.let { IgareckRuntime.resolveEffectiveEngine(chain.engine, it, tv) } == HybridBypassEngine.SOCKET_ZERO_ROOT,
        onDisable = viewModel::stopIgareckStrategy,
        onEnable = viewModel::enableIgareck, onDismiss = { setup = false; refresh++ })
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun AntiDpiChip(action: AntiDpiAction, profile: String,
                         onClick: () -> Unit, onManage: () -> Unit) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val busy = action == AntiDpiAction.BUSY
    val ready = action == AntiDpiAction.ACTIVE || action == AntiDpiAction.READY
    val tint = when (action) {
        AntiDpiAction.ACTIVE -> colors.accentConnected
        AntiDpiAction.READY -> colors.textSecondary
        AntiDpiAction.SETUP, AntiDpiAction.NETWORK_ACCESS, AntiDpiAction.WIRELESS -> colors.accentAmber
        else -> colors.accentCyan
    }
    val label = when (action) {
        AntiDpiAction.ACTIVE -> profile.ifBlank { strings.localized("Активен", "Active") }
        AntiDpiAction.READY -> strings.localized("Готов", "Ready")
        AntiDpiAction.BUSY -> strings.localized("Подключение…", "Connecting…")
        AntiDpiAction.WIFI -> strings.localized("Нужен Wi-Fi", "Wi-Fi needed")
        AntiDpiAction.WIRELESS -> strings.localized("Отладка", "Debugging")
        AntiDpiAction.NETWORK_ACCESS -> strings.localized("Доступ к сети", "Network access")
        AntiDpiAction.RECONNECT -> strings.localized("Подключить", "Connect")
        AntiDpiAction.PICK_DEVICE -> strings.localized("Выбрать", "Select device")
        AntiDpiAction.ROOT -> "Root"
        else -> strings.localized("Настроить", "Set up")
    }
    val manage = strings.localized("Управление Anti-DPI", "Manage Anti-DPI")
    Box(Modifier.heightIn(min = 48.dp).tvFocusOutline().combinedClickable(
        role = Role.Button, enabled = !busy, onClickLabel = if (ready) manage else label,
        onLongClickLabel = manage, onLongClick = onManage, onClick = onClick
    ).testTag("homeAntiDpiBadge"), contentAlignment = Alignment.Center) {
        Row(Modifier.homeStatusGlass(active = action == AntiDpiAction.ACTIVE, horizontalPadding = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(14.dp), color = tint, strokeWidth = 1.5.dp)
            else Icon(if (ready) Icons.Default.VerifiedUser else Icons.Default.Wifi, null, Modifier.size(15.dp), tint = tint)
            Text("Anti-DPI", color = colors.textSecondary, fontWeight = FontWeight.Bold, fontSize = 11.sp,
                fontFamily = FontFamily.Monospace, maxLines = 1)
            Text(label, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 148.dp))
        }
    }
}
