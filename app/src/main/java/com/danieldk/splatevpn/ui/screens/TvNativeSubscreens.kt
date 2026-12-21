package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.danieldk.splatevpn.data.TvPreferences
import com.danieldk.splatevpn.data.isProtectedWtpn
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.LocalSplateToast
import com.danieldk.splatevpn.ui.components.SplateToastType
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.launch

/**
 * Native Android TV Split-Tunneling Apps screen with 1-tap streaming presets
 * (YouTube / SmartTube, Cinema, All Apps) and clean D-Pad app rows.
 */
@Composable
internal fun TvNativeAppsScreen(
    viewModel: MainViewModel,
    onOpenFullPerApp: () -> Unit
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val toast = LocalSplateToast.current
    val perAppMode by viewModel.perAppMode.collectAsState()
    val selectedPackages by viewModel.perAppPackages.collectAsState()
    val context = LocalContext.current

    var userApps by remember(context) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    LaunchedEffect(context) {
        userApps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val pm = context.packageManager
                pm.getInstalledApplications(0)
                    .filter { app ->
                        app.packageName != context.packageName &&
                            (pm.getLeanbackLaunchIntentForPackage(app.packageName) != null ||
                                pm.getLaunchIntentForPackage(app.packageName) != null)
                    }
                    .map { app -> app.packageName to pm.getApplicationLabel(app).toString() }
                    .sortedBy { it.second.lowercase() }
            }.getOrDefault(emptyList())
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item(key = "tv_apps_header") {
            Text(
                strings.localized("Приложения на ТВ (Split Tunneling)", "TV Apps (Split Tunneling)"),
                color = colors.textPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                strings.localized(
                    "Выберите быстрый пресет или отметьте нужные приложения пультом",
                    "Pick a 1-tap streaming preset or toggle individual TV apps"
                ),
                color = colors.textSecondary,
                fontSize = 15.sp
            )
        }

        item(key = "tv_apps_presets") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    label = strings.localized("Все приложения", "All apps"),
                    selected = perAppMode == "all",
                    onClick = {
                        viewModel.applyTvAppSplitPreset(emptySet(), includeOnly = false)
                        toast.show(strings.localized("VPN включён для всех приложений", "VPN enabled for all apps"), SplateToastType.SUCCESS)
                    },
                    modifier = Modifier.weight(1f),
                    tag = "tvAppsPresetAll",
                    icon = Icons.Default.Public
                )
                TvActionButton(
                    label = strings.localized("Только YouTube / SmartTube", "YouTube / SmartTube only"),
                    selected = perAppMode == "include" && selectedPackages.any { it in TvPreferences.STREAMING_YOUTUBE_PACKAGES },
                    onClick = {
                        viewModel.applyTvAppSplitPreset(TvPreferences.STREAMING_YOUTUBE_PACKAGES, includeOnly = true)
                        toast.show(strings.localized("Пресет «Только YouTube / SmartTube» применён", "YouTube / SmartTube preset applied"), SplateToastType.SUCCESS)
                    },
                    modifier = Modifier.weight(1f),
                    tag = "tvAppsPresetYt",
                    icon = Icons.Default.PlayCircle
                )
                TvActionButton(
                    label = strings.localized("Кинотеатры и стриминг", "Cinema & streaming"),
                    selected = perAppMode == "include" && selectedPackages.any { it in TvPreferences.STREAMING_CINEMA_PACKAGES },
                    onClick = {
                        viewModel.applyTvAppSplitPreset(
                            TvPreferences.STREAMING_YOUTUBE_PACKAGES + TvPreferences.STREAMING_CINEMA_PACKAGES,
                            includeOnly = true
                        )
                        toast.show(strings.localized("Пресет «Кинотеатры и стриминг» применён", "Cinema & streaming preset applied"), SplateToastType.SUCCESS)
                    },
                    modifier = Modifier.weight(1f),
                    tag = "tvAppsPresetCinema",
                    icon = Icons.Default.Movie
                )
            }
        }

        item(key = "tv_apps_advanced_btn") {
            TvActionButton(
                label = strings.localized("Полный список и исключения", "Full app list & exclusions"),
                onClick = onOpenFullPerApp,
                tag = "tvAppsOpenFull",
                icon = Icons.Default.Apps
            )
        }

        items(userApps, key = { it.first }) { (pkg, label) ->
            val checked = pkg in selectedPackages
            TvActionButton(
                label = label,
                subtitle = pkg,
                selected = checked,
                trailingText = if (checked) strings.localized("Выбрано", "Selected") else null,
                trailingColor = colors.accentCyan,
                onClick = {
                    if (perAppMode == "all") viewModel.setPerAppMode("include")
                    viewModel.toggleAppPackage(pkg)
                },
                tag = "tvApp:$pkg",
                icon = if (checked) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked
            )
        }
    }
}

/**
 * Compact 4-tile Android TV Diagnostics & Logs Dialog readable from 3 meters away.
 */
@Composable
internal fun TvCompactDiagnosticsDialog(
    viewModel: MainViewModel,
    onOpenFullLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val vpnState by viewModel.vpnState.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val currentIp by viewModel.currentIp.collectAsState()
    val countryName by viewModel.countryName.collectAsState()
    val dnsProvider by viewModel.dnsProvider.collectAsState()
    val logs by viewModel.logsFlow.collectAsState()
    var adbDiagnostics by remember { mutableStateOf(false) }
    if (adbDiagnostics) {
        TvAntiDpiDetails(viewModel, diagnostics = true) { adbDiagnostics = false }
        return
    }
    val closeFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { closeFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .fillMaxHeight(0.84f)
                .liquidGlass(cornerRadius = 22)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                strings.localized("Диагностика Android TV", "Android TV Diagnostics"),
                color = colors.textPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvDiagTile(
                    title = strings.localized("Туннель Xray", "Xray Tunnel"),
                    value = if (vpnState == VpnState.CONNECTED) strings.localized("Подключён", "Connected") else vpnState.name,
                    accent = if (vpnState == VpnState.CONNECTED) colors.accentEmerald else colors.accentAmber,
                    modifier = Modifier.weight(1f)
                )
                TvDiagTile(
                    title = strings.localized("Задержка (RTT)", "Tunnel RTT"),
                    value = if (rttMs > 0L) "$rttMs ms" else "—",
                    accent = if (rttMs in 1..200L) colors.accentEmerald else colors.accentCyan,
                    modifier = Modifier.weight(1f)
                )
                TvDiagTile(
                    title = "DNS",
                    value = dnsProvider.uppercase(),
                    accent = colors.accentCyan,
                    modifier = Modifier.weight(1f)
                )
                TvDiagTile(
                    title = strings.localized("Выходной IP", "Exit IP"),
                    value = currentIp.ifBlank { countryName.ifBlank { "—" } },
                    accent = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
            Text(
                strings.localized("Последние события ядра", "Recent core events"),
                color = colors.textSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            val recentLogs = remember(logs) { logs.takeLast(25).reversed() }
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.background.copy(alpha = 0.65f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(recentLogs.indices.toList(), key = { idx -> val e = recentLogs[idx]; "$idx:${e.timestamp}:${e.tag}" }) { idx ->
                    val entry = recentLogs[idx]
                    Text(
                        text = "[${entry.tag}] ${entry.message}",
                        color = when (entry.level) {
                            "ERROR" -> colors.accentCrimson
                            "WARN" -> colors.accentAmber
                            else -> colors.textSecondary
                        },
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    label = strings.localized("Полный журнал", "Full logs"),
                    onClick = onOpenFullLogs,
                    modifier = Modifier.weight(1f),
                    tag = "tvDiagFullLogs",
                    icon = Icons.Default.Terminal
                )
                TvActionButton(
                    label = strings.localized("Диагностика ADB", "ADB diagnostics"),
                    onClick = { adbDiagnostics = true },
                    modifier = Modifier.weight(1f),
                    tag = "tvDiagAdb",
                    icon = Icons.Default.Analytics
                )
                TvActionButton(
                    label = strings.localized("Закрыть", "Close"),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).focusRequester(closeFocus),
                    tag = "tvDiagClose",
                    icon = Icons.Default.Close
                )
            }
        }
    }
}

@Composable
private fun TvDiagTile(title: String, value: String, accent: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    val colors = LocalAppThemeColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surface.copy(alpha = 0.85f))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(title, color = colors.textSecondary, fontSize = 13.sp, maxLines = 1)
        Text(value, color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * 4-arrow D-Pad Guest PIN dialog (supports both hardware remote arrows and on-screen arrow buttons).
 */
@Composable
internal fun TvGuestPinDialog(
    title: String,
    subtitle: String,
    errorText: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    var sequence by remember { mutableStateOf("") }
    val upFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { upFocus.requestFocus() } }

    fun pushDir(ch: Char) {
        if (sequence.length < 4) {
            val next = sequence + ch
            sequence = next
            if (next.length == 4) onConfirm(next)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 22)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown) {
                        when (ev.key) {
                            Key.DirectionUp -> { pushDir('U'); true }
                            Key.DirectionDown -> { pushDir('D'); true }
                            Key.DirectionLeft -> { pushDir('L'); true }
                            Key.DirectionRight -> { pushDir('R'); true }
                            else -> false
                        }
                    } else false
                }
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(title, color = colors.textPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = colors.textSecondary, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { idx ->
                    val symbol = when (sequence.getOrNull(idx)) {
                        'U' -> "↑"
                        'D' -> "↓"
                        'L' -> "←"
                        'R' -> "→"
                        else -> "•"
                    }
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(symbol, color = colors.accentCyan, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (!errorText.isNullOrBlank()) {
                Text(errorText, color = colors.accentCrimson, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton("↑", { pushDir('U') }, Modifier.weight(1f).focusRequester(upFocus), tag = "pinU")
                TvActionButton("↓", { pushDir('D') }, Modifier.weight(1f), tag = "pinD")
                TvActionButton("←", { pushDir('L') }, Modifier.weight(1f), tag = "pinL")
                TvActionButton("→", { pushDir('R') }, Modifier.weight(1f), tag = "pinR")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(strings.localized("Сброс", "Clear"), { sequence = "" }, Modifier.weight(1f), tag = "pinClear")
                TvActionButton(strings.localized("Отмена", "Cancel"), onDismiss, Modifier.weight(1f), tag = "pinCancel")
            }
        }
    }
}
