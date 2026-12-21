package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.VpnState

@Composable
internal fun ConnectionInsightsCard(viewModel: MainViewModel) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val link by viewModel.insights.link.collectAsState()
    val vpn by viewModel.vpnState.collectAsState()
    val dns by viewModel.insights.dnsMs.collectAsState()
    val checks by viewModel.dnsProviderChecks.collectAsState()
    val exits by viewModel.insights.exits.collectAsState()
    val resolvers by viewModel.insights.resolvers.collectAsState()
    val samples by viewModel.insights.physical.collectAsState()
    val traffic by viewModel.trafficDetails.directions.collectAsState()
    val enabled by viewModel.trafficDetails.enabled.collectAsState()
    val rulesJson by viewModel.advancedRouting.collectAsState()
    val names = remember(rulesJson) {
        com.danieldk.splatevpn.data.AdvancedRoutingRules.decode(rulesJson).associate { it.id to it.name.removePrefix("Egress: ") }
    }
    var ready by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(link.key, vpn) {
        ready = null
        if (vpn == VpnState.CONNECTED) {
            while (true) {
                ready = viewModel.standbyCount()
                kotlinx.coroutines.delay(30_000)
            }
        }
    }
    val events by viewModel.insights.events.collectAsState()
    val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT) }
    var expanded by remember { mutableStateOf(false) }

    val vpnLabel = when (vpn) {
        VpnState.CONNECTED -> strings.localized("Подключён", "Connected")
        VpnState.CONNECTING -> strings.localized("Подключение…", "Connecting…")
        VpnState.SELECTING_SERVER -> strings.localized("Выбор сервера…", "Selecting server…")
        VpnState.STARTING_CORE -> strings.localized("Запуск ядра…", "Starting core…")
        VpnState.HEALTH_CHECKING -> strings.localized("Проверка туннеля…", "Checking tunnel…")
        VpnState.RECONNECTING -> strings.localized("Переподключение…", "Reconnecting…")
        VpnState.FAILED -> strings.localized("Ошибка", "Failed")
        VpnState.DISCONNECTED -> strings.localized("Отключён", "Disconnected")
    }
    val connectedSuffix = viewModel.connectedLabel?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()

    Column(
        Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SplateCardHeader(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = strings.localized("Состояние подключения", "Connection telemetry"),
            subtitle = strings.localized("Текущая сеть, MTU, задержки и история решений", "Active network, MTU, latency and routing decisions")
        )
        InsightRow(strings.localized("Статус VPN", "VPN status"), "$vpnLabel$connectedSuffix")

        if (link.mtu > 0) {
            val h = link.history
            val rawKind = link.key.removePrefix("session_").substringBefore("_").lowercase()
            val kindLabel = when (rawKind) {
                "wifi" -> "Wi-Fi"
                "mobile" -> strings.localized("Мобильная сеть", "Mobile")
                "ethernet" -> "Ethernet"
                else -> strings.localized("Текущая сеть", "Current network")
            }
            val dnsLatency = if (checks.viaVpn) checks.results[link.dns]?.latencyMs ?: dns else dns
            val rttValue = viewModel.tunnelLatency.takeIf { it > 0 }?.let { "$it ms" } ?: "—"
            val dnsLabel = link.dns.ifBlank { "—" }

            InsightRow(strings.localized("Сеть и MTU", "Network & MTU"), "$kindLabel · MTU ${link.mtu}")
            InsightRow("DNS", "$dnsLabel · ${dnsLatency?.let { "$it ms" } ?: "—"}")
            InsightRow(
                strings.localized("Задержка / Джиттер", "RTT / Jitter"),
                "$rttValue · p50 ${h.median?.let { "$it ms" } ?: "—"} · ±${h.jitter?.let { "$it ms" } ?: "—"}"
            )
            InsightRow(
                strings.localized("Проверки туннеля", "Tunnel checks"),
                "${h.good.size}/${h.samples.size} · " + strings.localized("резерв", "standby") + " ${ready ?: "—"}"
            )
            if (link.failed > 0) {
                InsightRow(
                    strings.localized("На резервном маршруте", "On fallback route"),
                    "${link.failed}/${link.routes}"
                )
            }
            samples.forEach { (name, sample) ->
                InsightRow(
                    "$name (" + strings.localized("физ. сеть", "physical") + ")",
                    strings.localized("потери", "loss") + " ${sample.loss}%"
                )
            }
            if (exits.isNotEmpty()) {
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.5f))
                Text(
                    "Multi-Egress",
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                exits.forEach { exit ->
                    val label = names[exit.slot] ?: exit.slot.removeSuffix("-egress")
                    val name = exit.name ?: strings.localized("Основной VPN", "Main VPN")
                    val latency = exit.delay?.takeIf { it > 0 }?.let { " · $it ms" }.orEmpty()
                    val bytes = traffic[exit.tag]?.let { " · " + android.text.format.Formatter.formatShortFileSize(
                        androidx.compose.ui.platform.LocalContext.current, it) }.orEmpty()
                    val fallback = if (exit.fallback) strings.localized(" (резерв)", " (fallback)") else ""
                    InsightRow(label, "$name$fallback$latency$bytes")
                }
                if (!enabled) {
                    Text(
                        strings.localized("Для оценки трафика по выходам включите детализацию в статистике.",
                            "Enable traffic details in statistics to see per-exit estimates."),
                        color = colors.textSecondary,
                        fontSize = 11.sp
                    )
                }
            }
            if (resolvers.isNotEmpty()) {
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.5f))
                Text(
                    strings.localized("DNS за 7 дней", "DNS over 7 days"),
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                resolvers.entries.sortedBy { it.value.cost }.forEach { (name, history) ->
                    val time = history.samples.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.toLong()
                    val checksSuffix = strings.localized("${history.samples.size} пров.", "${history.samples.size} checks")
                    InsightRow(name, "${history.success}% · ${time ?: "—"} ms · $checksSuffix")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SplateTextButton(
                    enabled = !checks.running,
                    onClick = viewModel::checkDnsProviders,
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Text(strings.localized("Проверить DNS", "Check DNS"), fontSize = 12.sp)
                }
                if (events.isNotEmpty()) {
                    SplateTextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text(
                            strings.localized("Решения", "Decisions") + " (${events.size})",
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                SplateTextButton(
                    onClick = { viewModel.insights.clear() },
                    contentPadding = PaddingValues(horizontal = 4.dp)
                ) {
                    Text(strings.localized("Сбросить", "Reset"), fontSize = 12.sp, color = colors.textSecondary)
                }
            }
            if (expanded && events.isNotEmpty()) {
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.4f))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    events.takeLast(15).forEach {
                        Text(
                            text = "${fmt.format(java.util.Date(it.time))}  ${strings.localized(it.ru, it.en)}",
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        } else if (events.isNotEmpty()) {
            SplateTextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 0.dp)
            ) {
                Text(strings.localized("История решений", "Decision history") + " (${events.size})", fontSize = 12.sp)
            }
            if (expanded) {
                events.takeLast(15).forEach {
                    Text(
                        text = "${fmt.format(java.util.Date(it.time))}  ${strings.localized(it.ru, it.en)}",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun InsightRow(label: String, value: String) {
    val colors = LocalAppThemeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
