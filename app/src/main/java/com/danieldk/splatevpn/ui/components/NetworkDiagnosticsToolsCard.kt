package com.danieldk.splatevpn.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.DpiCheckStatus
import com.danieldk.splatevpn.data.DpiInspectionReport
import com.danieldk.splatevpn.data.DpiInspector
import com.danieldk.splatevpn.data.ServiceSpeedProbe
import com.danieldk.splatevpn.data.ServiceSpeedResult
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NetworkDiagnosticsToolsCard(viewModel: MainViewModel) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isRussian = strings.localized("ru", "en") == "ru"
    val vpnState by viewModel.vpnState.collectAsState()
    val scope = rememberCoroutineScope()

    var dpiRunning by remember { mutableStateOf(false) }
    var dpiReport by remember { mutableStateOf<DpiInspectionReport?>(null) }

    var speedRunning by remember { mutableStateOf(false) }
    var speedResults by remember { mutableStateOf<List<ServiceSpeedResult>>(emptyList()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Direct ISP DPI inspection (bypasses VPN tunnel by design)
        SplateCardHeader(
            icon = Icons.Default.NetworkCheck,
            title = strings.localized("Проверка сети провайдера (DPI)", "ISP network check (DPI)"),
            subtitle = strings.localized(
                "Идёт напрямую мимо VPN: HTTP, TLS/SNI, UDP 443, Telegram и IPv6",
                "Runs directly outside VPN: HTTP, TLS/SNI, UDP 443, Telegram and IPv6"
            ),
            trailing = {
                SplateOutlinedButton(
                    enabled = !dpiRunning,
                    onClick = {
                        dpiRunning = true
                        scope.launch {
                            try {
                                dpiReport = DpiInspector.runInspection().also(viewModel::logNetworkInspection)
                            } finally { dpiRunning = false }
                        }
                    }
                ) {
                    Text(
                        if (dpiRunning) strings.localized("Тест...", "Testing...")
                        else strings.localized("Проверить", "Run"),
                        fontSize = 12.sp
                    )
                }
            }
        )

        if (dpiRunning) {
            GlassShimmerRows(rows = 4)
        } else dpiReport?.let { report ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceElevated.copy(alpha = 0.55f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                report.items.forEach { item ->
                    val badgeColor = when (item.status) {
                        DpiCheckStatus.PASS -> colors.accentEmerald
                        DpiCheckStatus.TIMEOUT -> colors.accentAmber
                        DpiCheckStatus.BLOCKED -> colors.accentCrimson
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isRussian) item.titleRu else item.titleEn,
                            fontSize = 11.5.sp,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = item.latencyMs?.let { "${it} ms · ${item.detail}" } ?: item.detail.ifBlank { item.status.name },
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = badgeColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp), color = colors.borderSubtle.copy(alpha = 0.4f))
                Text(
                    text = if (isRussian) report.verdictRu else report.verdictEn,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = colors.textSecondary
                )
            }
        }

        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.5f))

        // Service TTFB & 1 MB download throughput
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Default.Speed, null, tint = colors.accentEmerald, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Задержка (TTFB) и скорость CDN", "TTFB & CDN throughput"),
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (vpnState == VpnState.CONNECTED) {
                        strings.localized("Через активный VPN: YouTube, Telegram, OpenAI и 1 МБ CDN", "Via active VPN: YouTube, Telegram, OpenAI & 1 MB CDN")
                    } else {
                        strings.localized("Напрямую (VPN выключен): YouTube, Telegram, OpenAI и 1 МБ CDN", "Direct (VPN off): YouTube, Telegram, OpenAI & 1 MB CDN")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            SplateOutlinedButton(
                enabled = !speedRunning,
                onClick = {
                    speedRunning = true
                    scope.launch {
                        try {
                            speedResults = ServiceSpeedProbe.measureAll(useVpnIfActive = true).also(viewModel::logServiceMeasurements)
                        } finally { speedRunning = false }
                    }
                }
            ) {
                Text(
                    if (speedRunning) strings.localized("Замер...", "Testing...")
                    else strings.localized("Замерить", "Measure"),
                    fontSize = 12.sp
                )
            }
        }
        if (speedRunning) {
            GlassShimmerRows(rows = 3)
        } else if (speedResults.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceElevated.copy(alpha = 0.55f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                val viaVpn = speedResults.first().viaVpn
                Text(
                    text = if (viaVpn) strings.localized("Маршрут: через VPN", "Route: via VPN")
                    else strings.localized("Маршрут: напрямую (VPN выключен)", "Route: direct (VPN off)"),
                    fontSize = 10.5.sp,
                    color = colors.textSecondary,
                    fontFamily = FontFamily.Monospace
                )
                speedResults.forEach { res ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = res.title,
                            fontSize = 11.5.sp,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val speedLabel = res.speedMbps?.let { mbps ->
                            val unit = strings.localized("Мбит/с", "Mbps")
                            String.format(Locale.getDefault(), "%.1f %s", mbps, unit)
                        }
                        val summary = when {
                            !res.reachable -> res.detail
                            speedLabel != null -> "${res.ttfbMs} ms · $speedLabel"
                            else -> "${res.ttfbMs} ms (${res.detail})"
                        }
                        Text(
                            text = summary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (res.reachable) colors.accentEmerald else colors.accentCrimson,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WarpOutCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val servers by viewModel.allServers.collectAsState()
    val warpOutId by viewModel.warpOutServerId.collectAsState()
    val warpCandidates = remember(servers) {
        servers.filter { it.protocol.equals("warp", true) || it.protocol.equals("wireguard", true) }
    }
    var generatingWarp by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = strings.localized("Каскад «VPN → WARP» (WARP-out)", "VPN → WARP Cascade (WARP-out)"),
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = strings.localized(
                "После VPN-сервера трафик проходит через Cloudflare WARP.",
                "Sends traffic through Cloudflare WARP after the VPN server."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
        SplateOutlinedButton(
            enabled = !generatingWarp,
            onClick = {
                generatingWarp = true
                viewModel.generateFreeWarpNode(autoEnableWarpOut = true) { result ->
                    generatingWarp = false
                    result.onSuccess { node ->
                        Toast.makeText(
                            context,
                            strings.localized("WARP создан: ${node.address}:${node.port}", "WARP created: ${node.address}:${node.port}"),
                            Toast.LENGTH_SHORT
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            strings.localized("Ошибка генерации WARP: ${err.localizedMessage ?: "нет сети"}", "WARP generation failed: ${err.localizedMessage ?: "network error"}"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (generatingWarp) strings.localized("Регистрация WARP и поиск IP...", "Registering WARP & scanning endpoint...")
                else strings.localized("Создать профиль WARP", "Create WARP profile"),
                fontSize = 12.sp
            )
        }
        if (generatingWarp) {
            GlassShimmerBar(modifier = Modifier.fillMaxWidth(), height = 10.dp)
        }
        if (warpCandidates.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SplateChoiceChip(
                    label = strings.localized("Выкл", "Off"),
                    selected = warpOutId.isBlank(),
                    onClick = { viewModel.setWarpOutServerId("") }
                )
                warpCandidates.take(4).forEach { candidate ->
                    SplateChoiceChip(
                        label = candidate.name.take(20),
                        selected = warpOutId == candidate.id,
                        onClick = { viewModel.setWarpOutServerId(candidate.id) }
                    )
                }
            }
        }
    }
}
