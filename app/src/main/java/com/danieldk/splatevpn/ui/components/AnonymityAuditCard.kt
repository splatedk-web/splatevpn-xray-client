package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.ExitCountry
import com.danieldk.splatevpn.di.SharedNetworkPools
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.LocalProxyAccess
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.TimeUnit

internal data class AnonymityAuditResult(
    val exitIp: String?,
    val exitCountry: String?,
    val ipv6Address: String?,
    val latencyMs: Long?,
    val viaVpn: Boolean
) {
    val hasIpv6Exposed: Boolean get() = viaVpn && !ipv6Address.isNullOrBlank()
}

@Composable
internal fun AnonymityAuditCard(viewModel: MainViewModel) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val vpnState by viewModel.vpnState.collectAsState()
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AnonymityAuditResult?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp)
            .testTag("anonymity_audit_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.Default.Public,
            title = strings.localized("Проверка выхода IP", "Exit IP check"),
            subtitle = strings.localized(
                if (vpnState == VpnState.CONNECTED) "Идёт через активный VPN: IPv4, страна, IPv6 и задержка"
                else "VPN отключён — проверка покажет прямой IP провайдера",
                if (vpnState == VpnState.CONNECTED) "Runs through active VPN: IPv4, country, IPv6 and RTT"
                else "VPN is off — check will show your direct ISP IP"
            ),
            trailing = {
                SplateOutlinedButton(
                    onClick = {
                        if (!running) {
                            running = true
                            scope.launch {
                                try {
                                    val measured = runExitAudit(useVpn = vpnState == VpnState.CONNECTED)
                                    result = measured
                                    viewModel.logExitAudit(
                                        viaVpn = measured.viaVpn,
                                        ip = measured.exitIp,
                                        country = measured.exitCountry,
                                        ipv6 = measured.ipv6Address,
                                        latencyMs = measured.latencyMs
                                    )
                                } finally {
                                    running = false
                                }
                            }
                        }
                    },
                    enabled = !running,
                    modifier = Modifier.testTag("anonymity_audit_run")
                ) {
                    Text(
                        if (running) strings.localized("Проверка...", "Checking...")
                        else strings.localized("Проверить", "Run"),
                        fontSize = 12.sp
                    )
                }
            }
        )
        if (running) {
            GlassShimmerRows(rows = 3)
        }

        result?.let { r ->
            HorizontalDivider(color = colors.borderSubtle)
            val flag = r.exitCountry?.let { "${ExitCountry.flag(it)} $it" } ?: "—"
            AuditStatusRow(
                label = strings.localized("Маршрут", "Route"),
                value = if (r.viaVpn) strings.localized("Через VPN", "Via VPN")
                else strings.localized("Напрямую (без VPN)", "Direct (no VPN)"),
                ok = r.viaVpn,
                warn = !r.viaVpn
            )
            AuditStatusRow(
                label = strings.localized("Выходной IPv4", "Exit IPv4"),
                value = if (r.exitIp != null) "${r.exitIp} · $flag" else strings.localized("Не определён", "Unavailable"),
                ok = r.exitIp != null,
                warn = r.exitIp == null
            )
            AuditStatusRow(
                label = strings.localized("IPv6 в маршруте", "Route IPv6"),
                value = when {
                    r.ipv6Address.isNullOrBlank() -> strings.localized("Не обнаружен", "None")
                    else -> r.ipv6Address
                },
                ok = !r.hasIpv6Exposed,
                warn = r.hasIpv6Exposed
            )
            r.latencyMs?.let { ms ->
                AuditStatusRow(
                    label = strings.localized("Задержка до выхода", "Exit RTT"),
                    value = "$ms ms",
                    ok = ms < 1500,
                    warn = ms >= 1500
                )
            }
        }
    }
}

@Composable
private fun AuditStatusRow(
    label: String,
    value: String,
    ok: Boolean,
    warn: Boolean
) {
    val colors = LocalAppThemeColors.current
    val tint: Color = when {
        warn -> colors.accentAmber
        ok -> colors.accentEmerald
        else -> colors.accentCrimson
    }
    val icon = when {
        warn -> Icons.Default.Warning
        ok -> Icons.Default.CheckCircle
        else -> Icons.Default.ErrorOutline
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Text(
            label,
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            value,
            color = colors.textPrimary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private val auditBaseClient: OkHttpClient by lazy {
    SharedNetworkPools.baseOkHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .build()
}

private suspend fun runExitAudit(useVpn: Boolean): AnonymityAuditResult = withContext(Dispatchers.IO) {
    val tunnelClient = if (useVpn && LocalProxyAccess.isAvailable) {
        runCatching { LocalProxyAccess.socksClient(auditBaseClient) }.getOrNull()
    } else null
    val viaVpn = tunnelClient != null
    val client = tunnelClient ?: auditBaseClient

    coroutineScope {
        val traceDeferred = async {
            val start = android.os.SystemClock.elapsedRealtime()
            val text = fetchShortText(client, "https://www.cloudflare.com/cdn-cgi/trace")
                ?: fetchShortText(client, "https://1.1.1.1/cdn-cgi/trace")
            val rtt = (android.os.SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            text to if (text != null) rtt else null
        }
        val ipv6Deferred = async {
            fetchShortText(client, "https://api6.ipify.org")
                ?.trim()
                ?.takeIf { ":" in it && it.length <= 45 }
        }

        val (trace, rtt) = traceDeferred.await()
        val ip = trace?.lineSequence()
            ?.firstOrNull { it.startsWith("ip=") }
            ?.substringAfter("ip=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: fetchShortText(client, "https://api4.ipify.org")
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 45 }
        val country = trace?.let(ExitCountry::fromTrace)
        val ipv6 = ipv6Deferred.await()

        AnonymityAuditResult(
            exitIp = ip,
            exitCountry = country,
            ipv6Address = ipv6,
            latencyMs = rtt,
            viaVpn = viaVpn
        )
    }
}

private fun fetchShortText(client: OkHttpClient, url: String): String? = runCatching {
    val req = Request.Builder()
        .url(url)
        .header("User-Agent", "SplateVPN-Client")
        .build()
    client.newCall(req).execute().use { resp ->
        if (resp.isSuccessful) resp.body?.string()?.take(2048) else null
    }
}.getOrNull()
