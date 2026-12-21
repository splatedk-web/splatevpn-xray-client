package com.danieldk.splatevpn.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import com.danieldk.splatevpn.vpn.MtProtoProxyEngine
import com.danieldk.splatevpn.vpn.TgWsProxyEngine
import com.danieldk.splatevpn.vpn.TgWsTransportMode

private data class TelegramClientApp(val packageName: String, val label: String)

private val KNOWN_TELEGRAM_CLIENTS = listOf(
    TelegramClientApp("org.telegram.messenger", "Telegram"),
    TelegramClientApp("org.telegram.messenger.web", "Telegram Web"),
    TelegramClientApp("org.thunderdog.challegram", "Telegram X"),
    TelegramClientApp("com.radolyn.ayugram", "AyuGram"),
    TelegramClientApp("tw.nekomimi.nekogram", "Nekogram"),
    TelegramClientApp("nekox.messenger", "NekoX")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TgWsSettingsCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isRussian = strings.localized("ru", "en") == "ru"
    val state by viewModel.tgWsState.collectAsState()
    val mtProtoState by viewModel.mtProtoState.collectAsState()
    var selectedMode by remember(state.transportMode) { mutableStateOf(state.transportMode) }
    var customUrl by remember(state.customWsUrl) { mutableStateOf(state.customWsUrl) }
    var showCustomRelays by remember(state.customWsUrl) { mutableStateOf(state.customWsUrl.isNotBlank()) }
    var showLogs by remember { mutableStateOf(false) }
    var allowMtProtoLan by remember(mtProtoState.allowLan) { mutableStateOf(mtProtoState.allowLan) }

    val installedClients = remember(context) {
        val pm = context.packageManager
        KNOWN_TELEGRAM_CLIENTS.filter { client ->
            runCatching { pm.getPackageInfo(client.packageName, 0) }.isSuccess
        }
    }

    val toast = LocalSplateToast.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp)
            .testTag("tgws_settings_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.AutoMirrored.Filled.Send,
            title = strings.localized("Telegram WS-прокси (tgws)", "Telegram WS Proxy (tgws)"),
            subtitle = strings.localized(
                "SOCKS5 → WebSocket к серверам Telegram напрямую или через VPN",
                "SOCKS5 → Telegram WebSocket servers directly or via VPN"
            ),
            trailing = {
                SplateSwitch(
                    checked = state.running,
                    onCheckedChange = { enabled ->
                        if (enabled) viewModel.startTgWs(mode = selectedMode, customWsUrl = customUrl)
                        else viewModel.stopTgWs()
                    },
                    modifier = Modifier.testTag("tgws_toggle_switch")
                )
            }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (mode in TgWsTransportMode.entries) {
                SplateChoiceChip(
                    label = mode.displayTitle(isRussian),
                    selected = selectedMode == mode,
                    onClick = {
                        selectedMode = mode
                        if (state.running) {
                            viewModel.startTgWs(mode = mode, customWsUrl = customUrl)
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("tgws_mode:${mode.id}")
                )
            }
        }

        // Collapsible custom WS relays (hidden by default when empty to keep the card clean)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceElevated.copy(alpha = 0.48f))
                .border(1.dp, colors.borderSubtle, RoundedCornerShape(12.dp))
                .clickable { showCustomRelays = !showCustomRelays }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.Link, null, tint = colors.accentCyan, modifier = Modifier.size(16.dp))
            Text(
                text = strings.localized("Свои WS-релеи (опционально)", "Custom WS relays (optional)"),
                color = colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (showCustomRelays) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (showCustomRelays) {
            OutlinedTextField(
                value = customUrl,
                onValueChange = { customUrl = it },
                maxLines = 3,
                shape = SplateDialogFieldShape,
                colors = splateOutlinedTextFieldColors(),
                label = {
                    Text(
                        strings.localized(
                            "URL через запятую/строку для failover",
                            "URLs separated by comma/newline for failover"
                        ),
                        fontSize = 11.5.sp
                    )
                },
                placeholder = { Text("wss://relay1.example/tgws/{dc}, wss://relay2.example/ws", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth().testTag("tgws_custom_ws_url")
            )
        }

        if (state.running) {
            val dcInfo = state.lastDc?.let { dc ->
                " · DC$dc" + if (state.lastMedia) " (Media)" else ""
            }.orEmpty()
            val latencyInfo = state.lastWsLatencyMs?.let { " · ${it}ms" }.orEmpty()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.telegramConnected || state.activeConnections > 0) {
                        strings.localized("● Telegram подключён", "● Telegram connected")
                    } else {
                        strings.localized("○ Ожидание Telegram...", "○ Waiting for Telegram...")
                    },
                    color = if (state.telegramConnected || state.activeConnections > 0) colors.accentEmerald else colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${strings.localized("потоки", "streams")}: ${state.activeConnections}$latencyInfo",
                    color = colors.accentCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Text(
                text = "127.0.0.1:${state.port} · ${state.transportMode.displayTitle(isRussian)}$dcInfo · ↓${formatCompactBytes(state.rxBytes)} ↑${formatCompactBytes(state.txBytes)}",
                color = colors.accentEmerald,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )

            // Detected Telegram clients 1-tap connect
            if (installedClients.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    installedClients.forEach { client ->
                        SplateOutlinedButton(
                            onClick = {
                                val uri = Uri.parse(TgWsProxyEngine.telegramSocksDeepLink(state.port))
                                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                    setPackage(client.packageName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching { context.startActivity(intent) }.onFailure {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(client.label, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                SplateOutlinedButton(
                    onClick = {
                        val uri = Uri.parse(TgWsProxyEngine.telegramSocksDeepLink(state.port))
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure {
                            Toast.makeText(
                                context,
                                strings.localized(
                                    "Telegram не найден — добавьте SOCKS5 127.0.0.1:${state.port} вручную",
                                    "Telegram not found — add SOCKS5 127.0.0.1:${state.port} manually"
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("tgws_open_telegram")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.localized("Подключить в Telegram в 1 тап", "Connect in Telegram (1 tap)"))
                }
            }

            // Live TGWS log toggle & copy
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SplateTextButton(onClick = { showLogs = !showLogs }) {
                    Text(
                        if (showLogs) strings.localized("Скрыть лог tgws", "Hide tgws log")
                        else strings.localized("Показать лог tgws (${state.recentLogs.size})", "Show tgws log (${state.recentLogs.size})"),
                        fontSize = 11.5.sp
                    )
                }
                if (state.recentLogs.isNotEmpty()) {
                    SplateTextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("tgws-log", viewModel.exportTgWsLogs()))
                        Toast.makeText(context, strings.localized("Лог tgws скопирован", "tgws log copied"), Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.localized("Копировать", "Copy"), fontSize = 11.5.sp)
                    }
                }
            }
            if (showLogs && state.recentLogs.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surfaceElevated.copy(alpha = 0.65f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    state.recentLogs.takeLast(10).forEach { line ->
                        Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = colors.textSecondary)
                    }
                }
            }
        }

        if (!state.lastError.isNullOrBlank()) {
            Text(
                text = state.lastError.orEmpty(),
                color = colors.accentCrimson,
                fontSize = 11.5.sp
            )
        }

        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.5f))

        // Local MTProto Proxy (dd-secret) with optional LAN sharing
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Локальный MTProto-прокси (dd-secret)", "Local MTProto Proxy (dd-secret)"),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.localized(
                        "Альтернатива SOCKS5 для Telegram и раздачи в локальной Wi-Fi сети",
                        "MTProto alternative for Telegram and LAN Wi-Fi sharing"
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            SplateSwitch(
                checked = mtProtoState.running,
                onCheckedChange = { enabled ->
                    if (enabled) viewModel.startMtProtoProxy(allowLan = allowMtProtoLan)
                    else viewModel.stopMtProtoProxy()
                }
            )
        }
        InteractiveOptionTile(
            icon = Icons.Default.Wifi,
            label = strings.localized("Разрешить доступ по локальной Wi-Fi (LAN)", "Allow local Wi-Fi (LAN) access"),
            selected = allowMtProtoLan,
            accentColor = colors.accentCyan,
            tag = "mtproto_allow_lan",
            modifier = Modifier.fillMaxWidth()
        ) {
            val nextLan = !allowMtProtoLan
            allowMtProtoLan = nextLan
            if (mtProtoState.running) viewModel.startMtProtoProxy(allowLan = nextLan)
        }
        if (mtProtoState.running) {
            val host = if (mtProtoState.allowLan) LanRemoteControlServer.detectLanIpv4() else "127.0.0.1"
            val deepLink = MtProtoProxyEngine.telegramProxyDeepLink(host, mtProtoState.port, mtProtoState.secret)
            Text(
                text = "$host:${mtProtoState.port} · ${strings.localized("соед.", "conn")}: ${mtProtoState.activeConnections} · ↓${formatCompactBytes(mtProtoState.rxBytes)} ↑${formatCompactBytes(mtProtoState.txBytes)}",
                color = colors.accentCyan,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplateOutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.onFailure {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("mtproto-link", deepLink))
                            Toast.makeText(context, strings.localized("Ссылка tg://proxy скопирована", "tg://proxy link copied"), Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(strings.localized("Подключить MTProto", "Connect MTProto"), fontSize = 12.sp)
                }
                SplateOutlinedButton(onClick = { viewModel.regenerateMtProtoSecret() }) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

private fun formatCompactBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1fMB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format("%.1fKB", bytes / 1024.0)
    else -> "${bytes}B"
}
