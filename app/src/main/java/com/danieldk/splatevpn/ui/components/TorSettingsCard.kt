package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.tvFocusOutline

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateSwitch as Switch
import com.danieldk.splatevpn.ui.components.SplateRadioButton as RadioButton

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.*
import com.danieldk.splatevpn.vpn.TorPhase
import com.danieldk.splatevpn.vpn.TorBootstrapStage
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog
import com.danieldk.splatevpn.ui.components.SplateButton as Button
import com.danieldk.splatevpn.ui.components.SplateOutlinedButton as OutlinedButton

@Composable
fun ServerConnectionModeSelector(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val browsingMode by viewModel.serverBrowserMode.collectAsState()
    val savedMode by viewModel.activeConnectionMode.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val active = vpnState !in setOf(VpnState.DISCONNECTED, VpnState.FAILED)
    val strings = LocalAppStrings.current
    fun modeLabel(mode: MainViewModel.ServerConnectionMode): String = when (mode) {
        MainViewModel.ServerConnectionMode.VPN -> "VPN"
        MainViewModel.ServerConnectionMode.ANTI_DPI -> "Anti-DPI"
        MainViewModel.ServerConnectionMode.TOR -> "Tor"
    }
    val currentModeLabel = modeLabel(savedMode)
    val pendingSwitch = active && browsingMode != savedMode
    val statusLine = if (pendingSwitch) {
        strings.localized(
            "Режим подключения: %s · переключится на %s после отключения",
            "Connection mode: %s · switches to %s after disconnect"
        ).format(currentModeLabel, modeLabel(browsingMode))
    } else {
        strings.localized("Режим подключения: %s", "Connection mode: %s").format(currentModeLabel)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ServerConnectionModeTabs(browsingMode, false, viewModel::browseServerConnectionMode)
        Text(
            statusLine,
            color = LocalAppThemeColors.current.textSecondary,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/** Three-way slider: VPN | Anti-DPI | Tor. */
@Composable
internal fun ServerConnectionModeTabs(
    selectedMode: MainViewModel.ServerConnectionMode,
    busy: Boolean,
    onSelect: (MainViewModel.ServerConnectionMode) -> Unit
) {
    val colors = LocalAppThemeColors.current
    val modes = MainViewModel.ServerConnectionMode.entries
    val selectedIndex = modes.indexOf(selectedMode).coerceAtLeast(0)
    val accents = listOf(colors.accentCyan, colors.accentAmber, colors.accentEmerald)
    SlidingTabStrip(
        selectedIndex = selectedIndex,
        accents = accents,
        onSelect = { if (!busy) onSelect(modes[it]) },
        modifier = Modifier.selectableGroup()
    ) { selected ->
        modes.forEachIndexed { index, mode ->
            val (icon, label, tag) = when (mode) {
                MainViewModel.ServerConnectionMode.VPN -> Triple(Icons.Default.Shield, "VPN", "connectionMode:VPN")
                MainViewModel.ServerConnectionMode.ANTI_DPI -> Triple(Icons.Default.Bolt, "Anti-DPI", "connectionMode:ANTI_DPI")
                MainViewModel.ServerConnectionMode.TOR -> Triple(Icons.Default.Public, "Tor", "connectionMode:TOR")
            }
            Row(
                Modifier.weight(1f).fillMaxHeight().testTag(tag)
                    .tvFocusOutline().selectable(selected = selectedIndex == index, enabled = !busy, role = Role.Tab) { onSelect(mode) }
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, Modifier.size(17.dp),
                    tint = if (selected == index) colors.textPrimary else colors.textSecondary)
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    color = if (selected == index) colors.textPrimary else colors.textSecondary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** The same semantic tab actions work with touch, keyboard and a TV remote. */
@Composable
internal fun TorModeSelector(useTor: Boolean, busy: Boolean, onSelect: (Boolean) -> Unit) {
    val colors = LocalAppThemeColors.current
    SlidingTabStrip(if (useTor) 1 else 0, listOf(colors.accentCyan, colors.accentEmerald),
        onSelect = { if (!busy) onSelect(it == 1) }, modifier = Modifier.selectableGroup()) { selected ->
        listOf(false, true).forEachIndexed { index, tor ->
            Row(Modifier.weight(1f).fillMaxHeight().testTag(if (tor) "connectionMode:TOR" else "connectionMode:VPN")
                .tvFocusOutline().selectable(selected = (if (useTor) 1 else 0) == index, enabled = !busy, role = Role.Tab) { onSelect(tor) }
                .padding(horizontal = 12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(if (tor) Icons.Default.Public else Icons.Default.Shield, null, Modifier.size(18.dp),
                    tint = if (selected == index) colors.textPrimary else colors.textSecondary)
                Spacer(Modifier.width(8.dp))
                Text(if (tor) "Tor" else "VPN", color = if (selected == index) colors.textPrimary else colors.textSecondary,
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

@Composable
internal fun SimpleTorBridgesDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val strings = LocalAppStrings.current
    ToolDialog(onDismissRequest = onDismiss, maxWidth = 520.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = strings.localized("Мосты Tor", "Tor bridges"),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, strings.cancel) }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            TorSettingsCard(viewModel, simple = true)
        }
    }
}

@Composable
fun TorSettingsCard(viewModel: MainViewModel, simple: Boolean = false) {
    val saved by viewModel.torSettings.collectAsState()
    val runtime by viewModel.torState.collectAsState()
    val storageError by viewModel.torStorageError.collectAsState()
    val bridgeLatencies by viewModel.torBridgeLatencies.collectAsState()
    val isProbingBridges by viewModel.isProbingTorBridges.collectAsState()
    val bridgeSpeeds by viewModel.torBridgeSpeeds.collectAsState()
    val benchmark by viewModel.torBridgeBenchmarkState.collectAsState()
    val resources = LocalAppResources.current
    val metric = TorBridgeMetric.fromId(saved.bridgeSelectionMetric)
    val probing = isProbingBridges || benchmark.running
    val vpnState by viewModel.vpnState.collectAsState()
    val disconnected = vpnState in setOf(VpnState.DISCONNECTED, VpnState.FAILED)
    val editable = disconnected || !saved.enabled
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var busy by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var bridgeDetails by rememberSaveable { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var confirmingClearManual by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val manual = remember(saved.bridges, saved.bridgeSubscriptions, saved.manualBridgeEntries) { saved.manualBridges() }
    var bridgesText by remember(manual) { mutableStateOf(manual.joinToString("\n")) }
    var entry by rememberSaveable(saved.entryNodes) { mutableStateOf(saved.entryNodes) }
    var exit by rememberSaveable(saved.exitNodes) { mutableStateOf(saved.exitNodes) }
    var excluded by rememberSaveable(saved.excludeNodes) { mutableStateOf(saved.excludeNodes) }
    var strict by rememberSaveable(saved.strictNodes) { mutableStateOf(saved.strictNodes) }
    var importedUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var optimisticData by rememberSaveable(saved.optimisticData) { mutableStateOf(saved.optimisticData) }
    var autoSelectFastest by rememberSaveable(saved.autoSelectFastestBridge) { mutableStateOf(saved.autoSelectFastestBridge) }
    var customSni by rememberSaveable(saved.customBridgeSni) { mutableStateOf(saved.customBridgeSni) }
    val bridgeCounts = remember(saved.bridges) { saved.bridges.groupingBy(::torBridgeTransport).eachCount() }
    val selectedBridge = saved.selectedBridge.takeIf { saved.useBridges && it.isNotBlank() }
    val hasEligibleBridges = remember(saved.bridges, saved.bridgeTransport) {
        saved.bridges.any { saved.bridgeTransport == "auto" || torBridgeTransport(it) == saved.bridgeTransport }
    }

    fun draft() = saved.copy(entryNodes = entry, exitNodes = exit, excludeNodes = excluded, strictNodes = strict,
        optimisticData = optimisticData, autoSelectFastestBridge = autoSelectFastest, customBridgeSni = customSni)
        .withBridgeSources(manual = bridgesText.lineSequence().map(String::trim).filter(String::isNotBlank).toList())
    fun operation(success: String, block: suspend () -> Result<Unit>) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val result = block()
                failed = result.isFailure
                message = result.fold({ success }, { it.message ?: strings.localized("Не удалось выполнить действие", "Action failed") })
            } catch (error: CancellationException) { throw error
            } catch (error: Exception) { failed = true; message = error.message
            } finally { busy = false }
        }
    }
    fun importText(text: String) {
        if (text.trim().startsWith("https://", true)) {
            runCatching { TorConfigParser.normalizeSubscriptionUrl(text.trim()) }.onSuccess {
                importedUrl = it
            }.onFailure { failed = true; message = it.message }
        } else operation(strings.localized("Мосты добавлены", "Bridges added")) {
            try {
                val imported = withContext(Dispatchers.Default) { TorConfigParser.parsePasted(text) }
                viewModel.applyTorConnectionSettings(saved.withBridgeSources(manual = saved.manualBridges() + imported.bridges).copy(
                    useBridges = imported.useBridges ?: (imported.bridges.isNotEmpty() || saved.useBridges),
                    directOnly = imported.useBridges?.let { !it } ?: saved.directOnly,
                    selectedBridge = "", bridgeTransport = "auto", lastImportSkipped = imported.skippedBridges,
                    entryNodes = imported.entryNodes ?: saved.entryNodes, exitNodes = imported.exitNodes ?: saved.exitNodes,
                    excludeNodes = imported.excludeNodes ?: saved.excludeNodes, strictNodes = imported.strictNodes ?: saved.strictNodes))
            } catch (error: CancellationException) { throw error
            } catch (error: Exception) { Result.failure(error) }
        }
    }
    val scan = rememberQrImporter(::importText)
    val stateLabel = when (runtime.phase) {
        TorPhase.STOPPED -> strings.localized("Готов к подключению", "Ready to connect")
        TorPhase.STARTING -> when {
            runtime.autoSelecting && runtime.attemptNumber == 0 && benchmark.running ->
                strings.localized("Измеряем скорость мостов", "Measuring bridge speed")
            runtime.autoSelecting && runtime.attemptNumber == 0 ->
                strings.localized("Проверяем задержку мостов", "Measuring bridge latency")
            else -> strings.localized("Подключение", "Connecting") + " · ${runtime.progress}%"
        }
        TorPhase.RUNNING -> strings.localized("Подключён", "Connected")
        TorPhase.FAILED -> when {
            runtime.bridgeSearchPaused -> strings.localized("Поиск моста приостановлен", "Bridge search paused")
            runtime.autoSelecting -> strings.localized("Не удалось подключиться через выбранные мосты.",
                "Could not connect through the selected bridges.")
            else -> strings.localized("Не удалось подключиться. Попробуйте другой мост.", "Could not connect. Try another bridge.")
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (simple) {
            if (saved.bridges.isEmpty()) {
                Text(strings.localized("Загрузите мосты из подписки ниже, чтобы использовать их с Tor.",
                    "Download bridges from a subscription below to use them with Tor."), color = colors.textSecondary)
            } else {
                TorToggle(strings.localized("Использовать мосты", "Use bridges"), saved.useBridges, !busy) { enabled ->
                    operation(strings.localized("Мосты настроены", "Bridge setting saved")) {
                        if (enabled) viewModel.selectTorBridge("", "auto")
                        else viewModel.applyTorConnectionSettings(saved.copy(useBridges = false, directOnly = true))
                    }
                }
            }
            TorSubscriptionCards(viewModel, showAutoUpdate = false)
            OutlinedButton(onClick = { bridgeDetails = !bridgeDetails }, modifier = Modifier.fillMaxWidth()) {
                Text(if (bridgeDetails) strings.localized("Скрыть подробности", "Hide details")
                    else strings.localized("Транспорт и ручной выбор моста", "Transport & manual bridge options"))
            }
        }
        if (!simple) TorGlassSection {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).background(colors.accentEmerald.copy(alpha = .12f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center) { Icon(Icons.Default.Public, null, tint = colors.accentEmerald) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Tor", color = colors.textPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                    Text(stateLabel, color = if (runtime.phase == TorPhase.FAILED) colors.accentCrimson else colors.textSecondary, fontSize = 12.sp)
                }
            }
            if (runtime.phase == TorPhase.STARTING) LinearProgressIndicator(progress = { runtime.progress / 100f }, modifier = Modifier.fillMaxWidth(),
                color = colors.accentEmerald, trackColor = colors.borderSubtle)
            if (runtime.autoSelecting && runtime.attemptNumber > 0) {
                val activeAttemptLabel = runtime.activeBridge?.let { " · " + formatTorBridgeLabel(it) }
                    ?: (" · " + runtime.bridgeTransport.replaceFirstChar { it.uppercase() })
                Text(String.format(strings.localized("Автоподбор моста: %d/%d", "Automatic bridge: %d/%d"), runtime.attemptNumber, runtime.attemptCount) +
                    activeAttemptLabel,
                    modifier = Modifier.testTag("torBridgeAttempt"), color = colors.accentCyan, fontSize = 13.sp)
            }
            if (runtime.phase == TorPhase.STARTING || runtime.phase == TorPhase.FAILED && runtime.bootstrap.stage != TorBootstrapStage.READY) {
                Text(strings.localized(runtime.bootstrap.stage.ru, runtime.bootstrap.stage.en),
                    modifier = Modifier.testTag("torBootstrapStage"), color = colors.textPrimary, fontSize = 13.sp)
                Text(String.format(strings.localized("Прошло: %d с · без прогресса: %d с", "Elapsed: %d s · no progress: %d s"), runtime.elapsedSeconds, runtime.stalledSeconds),
                    modifier = Modifier.testTag("torBootstrapElapsed"), color = colors.textSecondary, fontSize = 12.sp)
                runtime.bootstrap.reason?.let { reason ->
                    Text(strings.localized(reason.ru, reason.en), color = colors.accentAmber, fontSize = 12.sp)
                }
                if (runtime.bootstrap.warning && runtime.bootstrap.reason == null) {
                    Text(strings.localized("Tor сообщает о проблеме на этой стадии подключения.",
                        "Tor reports a problem at this connection stage."), color = colors.accentAmber, fontSize = 12.sp)
                }
            }
            if (runtime.isStalled) {
                Text(if (runtime.autoSelecting && runtime.attemptNumber < runtime.attemptCount) {
                    strings.localized("Этот мост пока не отвечает. Если прогресс не появится, приложение само попробует следующий.",
                        "This bridge is not responding yet. The app will try the next one if progress does not resume.")
                } else if (runtime.bootstrap.stage == TorBootstrapStage.TLS_HANDSHAKE || runtime.bootstrap.stage == TorBootstrapStage.CIRCUIT_TLS_HANDSHAKE) {
                    strings.localized("TLS-рукопожатие ещё не завершено. Этот мост может быть недоступен в вашей сети. Можно подождать или попробовать другой мост либо WebTunnel.",
                        "The TLS handshake has not completed. This bridge may be unavailable on your network. Wait, or try another bridge or WebTunnel.")
                } else strings.localized("На этой стадии давно нет прогресса. Можно подождать или попробовать другой мост.",
                    "This stage has not advanced for a while. Wait or try another bridge."),
                    modifier = Modifier.testTag("torBootstrapStalled"), color = colors.accentAmber, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { choosing = true }, enabled = !busy && saved.bridges.isNotEmpty(),
                        modifier = Modifier.weight(1f).testTag("torStalledChooseBridge")) {
                        Text(strings.localized("Другой мост", "Another bridge"))
                    }
                    val webtunnel = saved.bridges.firstOrNull { torBridgeTransport(it) == "webtunnel" && it != selectedBridge }
                    if (webtunnel != null) OutlinedButton(onClick = {
                        operation(strings.localized("WebTunnel выбран", "WebTunnel selected")) {
                            viewModel.selectTorBridge(webtunnel, "webtunnel")
                        }
                    }, enabled = !busy, modifier = Modifier.weight(1f).testTag("torStalledWebTunnel")) {
                        Text("WebTunnel")
                    }
                }
            }
            Text(if (saved.useBridges && saved.selectedBridge.isBlank()) strings.localized(
                "Нажмите «Подключить Tor» — приложение само подберёт мост из списка. Первый запуск может занять несколько минут.",
                "Tap Connect Tor and the app will select a bridge from the list. The first connection may take a few minutes.")
                else strings.localized("Подключайтесь прямо здесь. Первый запуск может занять больше минуты.",
                    "Connect here. The first connection may take more than a minute."), color = colors.textSecondary, fontSize = 12.sp)
            if (runtime.bridgeSearchPaused) {
                Text(strings.localized("Поиск занял слишком много времени. Нажмите «Подключить Tor», чтобы продолжить с других мостов.",
                    "Bridge search took too long. Tap Connect Tor to continue with other bridges."),
                    color = colors.accentAmber, fontSize = 12.sp)
            }
            if (saved.useBridges && !hasEligibleBridges) {
                Text(strings.localized(
                    "Список мостов пуст. Загрузите мосты из подписки или отключите использование мостов.",
                    "The bridge list is empty. Download bridges from a subscription or turn bridges off."
                ), color = colors.accentAmber, fontSize = 12.sp)
            }
            Button(onClick = {
                if (!disconnected && saved.enabled) viewModel.toggleConnectionFromServers()
                else operation(strings.localized("Tor выбран", "Tor selected")) {
                    viewModel.selectConnectionMode(true).onSuccess {
                        if (disconnected) viewModel.toggleConnectionFromServers()
                    }
                }
            }, enabled = !busy && (saved.enabled && !disconnected || !saved.useBridges || hasEligibleBridges), modifier = Modifier.fillMaxWidth().testTag("torConnect")) {
                Icon(if (disconnected || !saved.enabled) Icons.Default.PowerSettingsNew else Icons.Default.Stop, null, Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (disconnected || !saved.enabled) strings.localized("Подключить Tor", "Connect Tor")
                    else if (runtime.phase == TorPhase.STARTING) strings.localized("Отменить подключение", "Cancel connection")
                    else strings.localized("Отключить", "Disconnect"))
            }
        }
        if (storageError != null) Text(strings.localized("Сохранённые настройки Tor повреждены. Импортируйте мосты или сохраните настройки заново.",
            "Saved Tor settings could not be read. Import bridges or save the settings again."), color = colors.accentCrimson, fontSize = 12.sp)
        if (!simple) TorSubscriptionCards(viewModel, showAutoUpdate = true)
        if (!simple || bridgeDetails) TorGlassSection {
            val activeRuntimeBridge = runtime.activeBridge?.takeIf {
                saved.enabled && saved.useBridges && runtime.phase in setOf(TorPhase.STARTING, TorPhase.RUNNING)
            }
            val displayedBridge = activeRuntimeBridge ?: selectedBridge
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AccountTree, null, tint = colors.accentCyan, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(9.dp))
                Text(strings.localized("Мост подключения", "Connection bridge"), color = colors.textPrimary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (displayedBridge != null && saved.useBridges) {
                    val isFav = displayedBridge in saved.favoriteBridges
                    IconButton(
                        onClick = { viewModel.toggleFavoriteTorBridge(displayedBridge) },
                        modifier = Modifier.size(34.dp).tvFocusOutline()
                    ) {
                        Icon(
                            imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = strings.localized("В избранное", "Toggle favorite"),
                            tint = if (isFav) colors.accentAmber else colors.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
            if (!saved.useBridges) {
                Text(
                    strings.localized("Без моста · прямое подключение Tor", "No bridge · direct Tor connection"),
                    color = colors.accentCyan,
                    fontSize = 13.sp
                )
            } else if (displayedBridge != null) {
                val statusPrefix = when {
                    runtime.phase == TorPhase.RUNNING && activeRuntimeBridge != null ->
                        strings.localized("Активен сейчас: ", "Active now: ")
                    runtime.phase == TorPhase.STARTING && activeRuntimeBridge != null ->
                        strings.localized("Пробуется сейчас: ", "Trying now: ")
                    else -> strings.localized("Выбран вручную: ", "Pinned manually: ")
                }
                val statusColor = when {
                    runtime.phase == TorPhase.RUNNING && activeRuntimeBridge != null -> colors.accentEmerald
                    runtime.phase == TorPhase.STARTING && activeRuntimeBridge != null -> colors.accentAmber
                    else -> colors.accentCyan
                }
                Text(
                    text = statusPrefix + formatTorBridgeLabel(displayedBridge),
                    color = statusColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val bridgeSni = TorConfigParser.extractBridgeSni(displayedBridge)
                val bridgeSource = saved.sourceLabelForBridge(displayedBridge, strings is RussianAppStrings)
                val bridgeFp = extractTorBridgeFingerprint(displayedBridge)
                val detailsLine = buildList {
                    if (!bridgeSource.isNullOrBlank()) add(bridgeSource)
                    if (!bridgeSni.isNullOrBlank()) add("SNI: $bridgeSni")
                    if (bridgeFp.isNotBlank()) add(bridgeFp.take(12) + "…")
                }.joinToString(" · ")
                if (detailsLine.isNotEmpty()) {
                    Text(
                        text = detailsLine,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    if (hasEligibleBridges) strings.localized("Автоподбор при подключении к Tor", "Automatic bridge selection on connect")
                    else strings.localized("Мостов этого типа нет. Выберите другой тип.", "No bridges of this type. Choose another type."),
                    color = if (hasEligibleBridges) colors.textSecondary else colors.accentAmber,
                    fontSize = 13.sp
                )
            }
            Text(if (saved.selectedBridge.isBlank()) strings.localized(
                "Tor проверяет подключение через каждый мост. Задержка порта помогает выбрать порядок. В «Авто» типы мостов чередуются.",
                "Tor tries to connect through each bridge. TCP latency helps set the order. Auto alternates bridge types.")
                else strings.localized("Мост выбран вручную. Для автоматического перебора нажмите «Авто».",
                    "This bridge is pinned manually. Select Auto to try other saved bridges automatically."),
                color = colors.textSecondary, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("auto" to strings.localized("Авто", "Auto"), "webtunnel" to "WebTunnel", "obfs4" to "obfs4", "snowflake" to "Snowflake", "vanilla" to "Vanilla").forEach { (type, label) ->
                    val count = saved.bridges.count { type == "auto" || torBridgeTransport(it) == type }
                    FilterChip(selected = saved.useBridges && saved.bridgeTransport == type &&
                        (type != "auto" || saved.selectedBridge.isBlank()),
                        onClick = { operation(strings.localized("Мост выбран", "Bridge selected")) { viewModel.selectTorBridge("", type) } },
                        enabled = !busy && count > 0, label = { Text("$label · $count") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = colors.accentCyan.copy(alpha = .15f), selectedLabelColor = colors.accentCyan))
                }
            }
            if (saved.bridgeTransport == "vanilla") {
                Text(strings.localized(
                    "Порт задаёт владелец моста. Если Vanilla не подключается, попробуйте другой мост, WebTunnel или obfs4.",
                    "The bridge operator sets its port. If Vanilla cannot connect, try another bridge, WebTunnel, or obfs4."
                ), color = colors.textSecondary, fontSize = 12.sp)
            }
            if (!simple) TorBridgeMetricSelector(metric, editable && !busy && !probing) { selected ->
                operation(resources.getString(com.danieldk.splatevpn.R.string.tor_metric_saved)) {
                    viewModel.applyTorConnectionSettings(saved.copy(bridgeSelectionMetric = selected.id, useBridges = saved.useBridges || hasEligibleBridges,
                        selectedBridge = "", autoSelectFastestBridge = true, directOnly = saved.directOnly && !hasEligibleBridges))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { choosing = true }, enabled = !busy && saved.bridges.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(strings.localized("Выбрать мост", "Choose bridge"))
                }
                OutlinedButton(onClick = { viewModel.probeTorBridges() }, enabled = !busy && saved.bridges.isNotEmpty() && !probing && runtime.phase != TorPhase.STARTING, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Speed, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (metric == TorBridgeMetric.SPEED) resources.getString(com.danieldk.splatevpn.R.string.tor_metric_probe) else strings.localized("Тест задержки", "Probe delay"))
                }
                TextButton(onClick = { operation(strings.localized("Мосты отключены", "Bridges disabled")) {
                    viewModel.applyTorConnectionSettings(saved.copy(useBridges = false, directOnly = true))
                } }, enabled = !busy && saved.useBridges) { Text(strings.localized("Без мостов", "No bridges")) }
            }
            if (benchmark.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accentCyan, trackColor = colors.borderSubtle)
                Text(resources.getString(com.danieldk.splatevpn.R.string.tor_speed_progress, benchmark.completed, benchmark.total),
                    color = colors.accentCyan, fontSize = 11.sp)
            }
            if (metric == TorBridgeMetric.SPEED && benchmark.failed && !benchmark.running) {
                Text(resources.getString(com.danieldk.splatevpn.R.string.tor_speed_unavailable),
                    color = colors.accentAmber, fontSize = 11.sp)
            }
            if (probing && runtime.phase != TorPhase.STARTING) {
                TextButton(onClick = viewModel::cancelTorBridgeProbes) { Text(strings.cancel) }
            }
            if (isProbingBridges) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accentCyan, trackColor = colors.borderSubtle)
                Text(strings.localized("Проверка доступности и задержки мостов…", "Probing bridge reachability and latency…"),
                    color = colors.accentCyan, fontSize = 11.sp)
            }
            if (runtime.phase == TorPhase.RUNNING) {
                OutlinedButton(onClick = { viewModel.refreshTorCircuit() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.localized("Сменить цепочку (New Identity)", "New Tor circuit (New Identity)"))
                }
            }
        }
        if (!simple || bridgeDetails) TorGlassSection {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.CloudDownload, null, tint = colors.accentAmber, modifier = Modifier.size(21.dp))
                Spacer(Modifier.width(9.dp))
                Text(strings.localized("Импорт мостов", "Import bridges"), color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.getText()?.text?.let(::importText) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Text(strings.localized("Из буфера", "Paste"))
                }
                OutlinedButton(onClick = scan, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.QrCodeScanner, null, Modifier.size(17.dp)); Spacer(Modifier.width(6.dp)); Text("QR")
                }
            }
            if (manual.isNotEmpty()) {
                val subscribedBridgeCount = remember(saved.bridgeSubscriptions) {
                    saved.bridgeSubscriptions.flatMap { it.bridges }.distinct().size
                }
                val canClearManual = !busy && !(saved.enabled && !disconnected && saved.useBridges && subscribedBridgeCount == 0)
                OutlinedButton(
                    onClick = { confirmingClearManual = true },
                    enabled = canClearManual,
                    modifier = Modifier.fillMaxWidth().testTag("torClearManualBridges")
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = null,
                        tint = if (canClearManual) colors.accentCrimson else colors.textTertiary,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        strings.localized("Удалить ручные мосты (%d)", "Delete manual bridges (%d)").format(manual.size),
                        color = if (canClearManual) colors.accentCrimson else colors.textTertiary
                    )
                }
            }
            if (bridgeCounts.isNotEmpty()) {
                val counts = bridgeCounts.entries.joinToString(" · ") { (transport, count) ->
                    val label = if (transport == "vanilla") strings.localized("Обычные", "Vanilla") else transport
                    "$label $count"
                }
                Text(counts, color = colors.textSecondary, fontSize = 12.sp)
            }
            if (saved.lastUpdatedAt > 0) Text(strings.localized("Загружено: ", "Downloaded: ") + java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(saved.lastUpdatedAt)), color = colors.textTertiary, fontSize = 11.sp)
            if (saved.lastImportSkipped > 0) Text(strings.localized("Некорректных мостов пропущено: ", "Malformed bridges skipped: ") + saved.lastImportSkipped,
                color = colors.accentAmber, fontSize = 12.sp)
        }
        if (!simple) TorCountryAndQuickControlsCard(
            exitNodes = exit,
            excludeNodes = excluded,
            strictNodes = strict,
            optimisticData = optimisticData,
            autoSelectFastest = autoSelectFastest,
            editable = editable && !busy,
            onApplyQuick = { newExit, newExcluded, newStrict, newOptimistic, newAutoFastest ->
                exit = newExit
                excluded = newExcluded
                strict = newStrict
                optimisticData = newOptimistic
                autoSelectFastest = newAutoFastest
                operation(strings.localized("Настройки Tor применены", "Tor settings applied")) {
                    viewModel.saveTorSettings(
                        saved.copy(
                            entryNodes = entry,
                            exitNodes = newExit,
                            excludeNodes = newExcluded,
                            strictNodes = newStrict,
                            optimisticData = newOptimistic,
                            autoSelectFastestBridge = newAutoFastest,
                            customBridgeSni = customSni
                        ).withBridgeSources(manual = bridgesText.lineSequence().map(String::trim).filter(String::isNotBlank).toList())
                    )
                }
            }
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = colors.accentCyan, trackColor = colors.borderSubtle)
        message?.let { Text(it, color = if (failed) colors.accentCrimson else colors.accentEmerald, fontSize = 12.sp) }
        if (!simple) OutlinedButton(onClick = { advanced = !advanced }, modifier = Modifier.fillMaxWidth().testTag("torAdvanced")) {
            Icon(if (advanced) Icons.Default.ExpandLess else Icons.Default.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text(strings.localized(if (advanced) "Скрыть ручные настройки" else "Для опытных (ручные мосты и реле)", if (advanced) "Hide manual settings" else "Advanced (manual bridges & relays)"))
        }
        if (!simple && advanced) TorGlassSection {
            Text(strings.localized("Ручные мосты и реле", "Manual bridges and relays"), color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            if (!editable) Text(strings.localized("Отключитесь для изменения дополнительных настроек.", "Disconnect to edit advanced settings."), color = colors.accentAmber, fontSize = 12.sp)
            OutlinedTextField(bridgesText, { bridgesText = it }, Modifier.fillMaxWidth(), enabled = editable && !busy,
                label = { Text(strings.localized("Мосты: по одному на строку", "Bridges: one per line")) }, minLines = 3, maxLines = 6)
            Text(strings.localized("Можно вводить коды стран ({de},{nl}) или 40-значные отпечатки реле через запятую.",
                "Enter country codes ({de},{nl}) or comma-separated 40-character relay fingerprints."), color = colors.textSecondary, fontSize = 12.sp)
            OutlinedTextField(entry, { entry = it }, Modifier.fillMaxWidth(), enabled = editable && !busy, label = { Text("EntryNodes") })
            OutlinedTextField(exit, { exit = it }, Modifier.fillMaxWidth(), enabled = editable && !busy, label = { Text("ExitNodes") })
            OutlinedTextField(excluded, { excluded = it }, Modifier.fillMaxWidth(), enabled = editable && !busy, label = { Text("ExcludeNodes") })
            OutlinedTextField(customSni, { customSni = it }, Modifier.fillMaxWidth(), enabled = editable && !busy,
                label = { Text(strings.localized("Пользовательский SNI / Fronting (опционально)", "Custom SNI / Fronting (optional)")) })
            Text(strings.localized("Tor передаёт TCP и DNS выбранных приложений. UDP, прямые правила и SmartDNS в этом режиме не используются.",
                "Tor carries TCP and DNS for selected apps. UDP, direct routes and SmartDNS are unavailable in this mode."), color = colors.textTertiary, fontSize = 12.sp)
            Button(onClick = { operation(strings.localized("Настройки Tor сохранены", "Tor settings saved")) { viewModel.saveTorSettings(draft()) } },
                enabled = editable && !busy, modifier = Modifier.fillMaxWidth().testTag("torSave")) { Text(strings.localized("Сохранить", "Save")) }
        }
    }
    importedUrl?.let { url ->
        AddTorSubscriptionDialog(viewModel, enabled = !busy, onDismiss = { importedUrl = null }, initialUrl = url)
    }
    if (confirmingClearManual) {
        val subscribedBridgeCount = remember(saved.bridgeSubscriptions) {
            saved.bridgeSubscriptions.flatMap { it.bridges }.distinct().size
        }
        val canClearManual = !busy && !(saved.enabled && !disconnected && saved.useBridges && subscribedBridgeCount == 0)
        AlertDialog(
            onDismissRequest = { confirmingClearManual = false },
            title = { Text(strings.localized("Удалить ручные мосты?", "Delete manual bridges?")) },
            text = {
                Text(
                    strings.localized(
                        "Все мосты, добавленные вручную (%d), будут удалены.",
                        "All manually added bridges (%d) will be removed."
                    ).format(manual.size)
                )
            },
            confirmButton = {
                TextButton(
                    enabled = canClearManual,
                    onClick = {
                        confirmingClearManual = false
                        operation(strings.localized("Ручные мосты удалены", "Manual bridges deleted")) {
                            viewModel.clearManualTorBridges()
                        }
                    }
                ) { Text(strings.delete) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClearManual = false }) { Text(strings.cancel) }
            }
        )
    }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false }, title = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(strings.localized("Выберите один мост", "Choose one bridge"), modifier = Modifier.weight(1f))
            TextButton(onClick = { viewModel.probeTorBridges() }, enabled = !probing && runtime.phase != TorPhase.STARTING) {
                Text(strings.localized("Тест", "Test"), fontSize = 12.sp)
            }
        }
    },
        text = {
            val favSet = remember(saved.favoriteBridges) { saved.favoriteBridges.toHashSet() }
            val activeNow = runtime.activeBridge?.takeIf { saved.enabled && saved.useBridges && runtime.phase == TorPhase.RUNNING }
            val candidates = saved.bridges.filter { saved.bridgeTransport == "auto" || torBridgeTransport(it) == saved.bridgeTransport }
                .sortedWith(
                    compareBy<String> { bridge ->
                        when {
                            bridge == activeNow -> 0
                            bridge in favSet -> 1
                            else -> 2
                        }
                    }.thenByDescending {
                        if (metric == TorBridgeMetric.SPEED) bridgeSpeeds[it] ?: 0.0 else 0.0
                    }.thenBy { bridgeLatencies[it]?.takeIf { value -> value > 0 } ?: Long.MAX_VALUE }
                )
            LazyColumn(Modifier.heightIn(max = 380.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(candidates, key = { it }) { bridge ->
                    val latency = bridgeLatencies[bridge]
                    val latencyText = if (metric == TorBridgeMetric.SPEED && bridgeSpeeds[bridge] != null)
                        resources.getString(com.danieldk.splatevpn.R.string.tor_metric_speed_value, bridgeSpeeds.getValue(bridge)) else when {
                        latency == null -> ""
                        latency > 0 -> "$latency ms"
                        else -> strings.localized("недоступен", "unreachable")
                    }
                    val latencyColor = when {
                        metric == TorBridgeMetric.SPEED && bridgeSpeeds[bridge] != null -> colors.accentEmerald
                        latency == null -> colors.textTertiary
                        latency in 1..499 -> colors.accentEmerald
                        latency in 500..1499 -> colors.accentAmber
                        else -> colors.accentCrimson
                    }
                    val sni = TorConfigParser.extractBridgeSni(bridge)
                    val sourceName = saved.sourceLabelForBridge(bridge, strings is RussianAppStrings)
                    val isFav = bridge in favSet
                    val isCurrentSelection = (activeNow ?: selectedBridge) == bridge
                    Row(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 14).tvFocusOutline().selectable(isCurrentSelection, role = Role.RadioButton) {
                        choosing = false
                        operation(strings.localized("Мост выбран", "Bridge selected")) { viewModel.selectTorBridge(bridge, saved.bridgeTransport) }
                    }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(isCurrentSelection, onClick = null)
                        Spacer(Modifier.width(7.dp))
                        Column(Modifier.weight(1f)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(formatTorBridgeLabel(bridge), color = colors.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                if (latencyText.isNotEmpty()) {
                                    Text(latencyText, color = latencyColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (!sni.isNullOrBlank()) {
                                Text("SNI: $sni", color = colors.accentCyan, fontSize = 10.sp)
                            }
                            val subLine = buildList {
                                add(extractTorBridgeFingerprint(bridge).take(12) + "…")
                                if (!sourceName.isNullOrBlank()) add(sourceName)
                            }.joinToString(" · ")
                            Text(subLine, color = colors.textTertiary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        IconButton(
                            onClick = { viewModel.toggleFavoriteTorBridge(bridge) },
                            modifier = Modifier.size(34.dp).tvFocusOutline()
                        ) {
                            Icon(
                                imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = strings.localized("В избранное", "Toggle favorite"),
                                tint = if (isFav) colors.accentAmber else colors.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { choosing = false }) { Text(strings.localized("Закрыть", "Close")) } })
}

@Composable
private fun TorGlassSection(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 20, innerSheen = true).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun TorToggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalAppThemeColors.current.textPrimary, fontSize = 13.sp)
        Switch(checked, onCheckedChange = onChange, enabled = enabled)
    }
}

private data class TorCountryChoice(val code: String, val flag: String, val ru: String, val en: String)

private val TOR_EXIT_COUNTRIES = listOf(
    TorCountryChoice("de", "🇩🇪", "Германия", "Germany"),
    TorCountryChoice("nl", "🇳🇱", "Нидерланды", "Netherlands"),
    TorCountryChoice("ch", "🇨🇭", "Швейцария", "Switzerland"),
    TorCountryChoice("se", "🇸🇪", "Швеция", "Sweden"),
    TorCountryChoice("fi", "🇫🇮", "Финляндия", "Finland"),
    TorCountryChoice("us", "🇺🇸", "США", "USA"),
    TorCountryChoice("gb", "🇬🇧", "Британия", "UK"),
    TorCountryChoice("fr", "🇫🇷", "Франция", "France"),
    TorCountryChoice("jp", "🇯🇵", "Япония", "Japan"),
    TorCountryChoice("sg", "🇸🇬", "Сингапур", "Singapore")
)

private val TOR_EXCLUDE_COUNTRIES = listOf(
    TorCountryChoice("ru", "🇷🇺", "Россия", "Russia"),
    TorCountryChoice("by", "🇧🇾", "Беларусь", "Belarus"),
    TorCountryChoice("kz", "🇰🇿", "Казахстан", "Kazakhstan"),
    TorCountryChoice("cn", "🇨🇳", "Китай", "China"),
    TorCountryChoice("ir", "🇮🇷", "Иран", "Iran"),
    TorCountryChoice("us", "🇺🇸", "США", "USA")
)

private fun parseTorCountryTokens(raw: String): Set<String> =
    raw.split(',')
        .map { it.trim().lowercase() }
        .filter { it.length == 4 && it.startsWith("{") && it.endsWith("}") }
        .map { it.substring(1, 3) }
        .toSet()

private fun toggleTorCountryToken(raw: String, code: String): String {
    val token = "{${code.lowercase()}}"
    val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
    val existingIdx = parts.indexOfFirst { it.equals(token, ignoreCase = true) }
    if (existingIdx >= 0) parts.removeAt(existingIdx) else parts.add(token)
    return parts.distinctBy { it.lowercase() }.joinToString(",")
}

@Composable
private fun TorCountryAndQuickControlsCard(
    exitNodes: String,
    excludeNodes: String,
    strictNodes: Boolean,
    optimisticData: Boolean,
    autoSelectFastest: Boolean,
    editable: Boolean,
    onApplyQuick: (exit: String, excluded: String, strict: Boolean, optimistic: Boolean, autoFastest: Boolean) -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isRu = strings.localized("ru", "en") == "ru"
    val selectedExits = remember(exitNodes) { parseTorCountryTokens(exitNodes) }
    val selectedExcludes = remember(excludeNodes) { parseTorCountryTokens(excludeNodes) }

    TorGlassSection {
        SplateCardHeader(
            icon = Icons.Default.Public,
            title = strings.localized("Страны и ускорение Tor", "Tor countries & speed"),
            subtitle = strings.localized(
                "Нажмите на нужные страны — коды подставятся и сохранятся сами",
                "Tap countries below — Tor selectors are filled and saved automatically"
            )
        )
        if (!editable) {
            Text(
                text = strings.localized(
                    "Отключите Tor, чтобы изменить страны и параметры цепочки.",
                    "Disconnect Tor to change exit countries and circuit options."
                ),
                color = colors.accentAmber,
                fontSize = 11.5.sp
            )
        }

        // 1-tap quick presets
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val isAutoPreset = exitNodes.isBlank() && excludeNodes.isBlank()
            val isEuPreset = selectedExits == setOf("de", "nl", "ch")
            val isNoCisPreset = setOf("ru", "by", "kz").all { it in selectedExcludes }
            TorQuickPill(
                label = strings.localized("🌐 Авто", "🌐 Auto"),
                selected = isAutoPreset,
                enabled = editable,
                accent = colors.accentCyan
            ) { onApplyQuick("", "", false, optimisticData, autoSelectFastest) }
            TorQuickPill(
                label = strings.localized("⚡ Быстрая Европа", "⚡ Fast Europe"),
                selected = isEuPreset,
                enabled = editable,
                accent = colors.accentEmerald
            ) { onApplyQuick("{de},{nl},{ch}", excludeNodes, strictNodes, true, true) }
            TorQuickPill(
                label = strings.localized("🛡️ Без РФ и СНГ", "🛡️ Exclude RU/CIS"),
                selected = isNoCisPreset,
                enabled = editable,
                accent = colors.accentAmber
            ) { onApplyQuick(exitNodes, "{ru},{by},{kz}", true, optimisticData, autoSelectFastest) }
        }

        // Exit country chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = strings.localized("Страна выхода (куда «смотрит» интернет)", "Exit country"),
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TorQuickPill(
                    label = strings.localized("🌐 Любая", "🌐 Any"),
                    selected = selectedExits.isEmpty(),
                    enabled = editable,
                    accent = colors.accentCyan
                ) { onApplyQuick("", excludeNodes, strictNodes, optimisticData, autoSelectFastest) }
                TOR_EXIT_COUNTRIES.forEach { c ->
                    val active = c.code in selectedExits
                    TorQuickPill(
                        label = "${c.flag} ${if (isRu) c.ru else c.en}",
                        selected = active,
                        enabled = editable,
                        accent = colors.accentEmerald
                    ) {
                        val nextExit = toggleTorCountryToken(exitNodes, c.code)
                        onApplyQuick(nextExit, excludeNodes, strictNodes, optimisticData, autoSelectFastest)
                    }
                }
            }
        }

        // Exclude country chips
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = strings.localized("Исключить страны из цепочки", "Exclude countries from circuit"),
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TOR_EXCLUDE_COUNTRIES.forEach { c ->
                    val active = c.code in selectedExcludes
                    TorQuickPill(
                        label = "${c.flag} ${if (isRu) c.ru else c.en}",
                        selected = active,
                        enabled = editable,
                        accent = colors.accentAmber
                    ) {
                        val nextExcluded = toggleTorCountryToken(excludeNodes, c.code)
                        val nextStrict = if (nextExcluded.isNotBlank()) true else strictNodes
                        onApplyQuick(exitNodes, nextExcluded, nextStrict, optimisticData, autoSelectFastest)
                    }
                }
            }
        }

        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.6f))

        // Visual interactive toggles
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            InteractiveOptionTile(
                icon = Icons.Default.Bolt,
                label = strings.localized("Быстрый старт", "Fast start"),
                selected = optimisticData,
                enabled = editable,
                accentColor = colors.accentEmerald,
                tag = "tor_optimistic",
                modifier = Modifier.weight(1f).fillMaxHeight()
            ) { onApplyQuick(exitNodes, excludeNodes, strictNodes, !optimisticData, autoSelectFastest) }
            InteractiveOptionTile(
                icon = Icons.Default.GppGood,
                label = strings.localized("Строгий фильтр стран", "Strict countries"),
                selected = strictNodes,
                enabled = editable,
                accentColor = colors.accentAmber,
                tag = "tor_strict_nodes",
                modifier = Modifier.weight(1f).fillMaxHeight()
            ) { onApplyQuick(exitNodes, excludeNodes, !strictNodes, optimisticData, autoSelectFastest) }
        }
    }
}

@Composable
private fun TorQuickPill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) accent.copy(alpha = 0.18f) else colors.surfaceElevated.copy(alpha = 0.55f))
            .border(1.dp, if (selected) accent.copy(alpha = 0.85f) else colors.borderSubtle, RoundedCornerShape(11.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) colors.textPrimary else colors.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}
