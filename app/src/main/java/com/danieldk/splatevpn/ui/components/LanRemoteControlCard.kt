package com.danieldk.splatevpn.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.LanRemoteClient
import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import com.danieldk.splatevpn.vpn.RemoteDeviceStatus
import com.danieldk.splatevpn.vpn.RemoteServerItem
import kotlinx.coroutines.launch

@Composable
internal fun LanRemoteControlCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val hostState by viewModel.lanRemoteHostState.collectAsState()

    var controllerTab by remember { mutableStateOf(true) }
    var targetIp by remember { mutableStateOf("") }
    var targetPin by remember { mutableStateOf("") }
    var remoteStatus by remember { mutableStateOf<RemoteDeviceStatus?>(null) }
    var remoteServers by remember { mutableStateOf<List<RemoteServerItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }

    val toast = LocalSplateToast.current
    fun refreshRemote() {
        if (targetIp.isBlank() || targetPin.isBlank()) return
        busy = true
        scope.launch {
            val st = LanRemoteClient.fetchStatus(targetIp, LanRemoteControlServer.DEFAULT_PORT, targetPin)
            val srvs = LanRemoteClient.fetchServers(targetIp, LanRemoteControlServer.DEFAULT_PORT, targetPin)
            st.onSuccess { remoteStatus = it }
                .onFailure { toast.show(it.localizedMessage ?: "Error", SplateToastType.ERROR) }
            srvs.onSuccess { remoteServers = it }
            busy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp)
            .testTag("lan_remote_control_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.Default.Tv,
            title = strings.localized("LAN-пульт для Android TV / ПК", "LAN Remote for Android TV / PC"),
            subtitle = strings.localized("Управление по Wi-Fi с защитой PIN-кодом", "PIN-protected Wi-Fi remote control")
        )

        // Mode switcher: Controller vs Host
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                true to strings.localized("Пульт (управлять)", "Controller"),
                false to strings.localized("Приёмник (ТВ/ПК)", "Host (this device)")
            ).forEach { (isController, label) ->
                SplateChoiceChip(
                    label = label,
                    selected = controllerTab == isController,
                    onClick = { controllerTab = isController },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (!controllerTab) {
            // Host Mode (run on Android TV / spare device)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = strings.localized("Разрешить управление по Wi-Fi", "Allow Wi-Fi remote control"),
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = strings.localized("Защищено 6-значным PIN-кодом сессии", "Protected by a 6-digit session PIN"),
                        color = colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                SplateSwitch(
                    checked = hostState.running,
                    onCheckedChange = { enabled ->
                        if (enabled) viewModel.startLanRemoteHost() else viewModel.stopLanRemoteHost()
                    },
                    modifier = Modifier.testTag("lan_remote_host_switch")
                )
            }

            if (hostState.running) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(cornerRadius = 12, innerSheen = false)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "IP: ${hostState.lanIp.ifBlank { "127.0.0.1" }}:${hostState.port}",
                        color = colors.accentCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "PIN: ${hostState.pin}",
                        color = colors.accentEmerald,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 3.sp
                    )
                }
            }
        } else {
            // Controller Mode (run on smartphone)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = targetIp,
                    onValueChange = { targetIp = it.trim() },
                    singleLine = true,
                    shape = SplateDialogFieldShape,
                    colors = splateOutlinedTextFieldColors(),
                    label = { Text(strings.localized("IP адрес ТВ/ПК", "TV/PC IP"), fontSize = 12.sp) },
                    placeholder = { Text("192.168.1.50", fontSize = 11.sp) },
                    modifier = Modifier.weight(1.4f).testTag("lan_remote_ip")
                )
                OutlinedTextField(
                    value = targetPin,
                    onValueChange = { targetPin = it.filter { ch -> ch.isDigit() }.take(6) },
                    singleLine = true,
                    shape = SplateDialogFieldShape,
                    colors = splateOutlinedTextFieldColors(),
                    label = { Text("PIN", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f).testTag("lan_remote_pin")
                )
            }
            SplateOutlinedButton(
                onClick = { refreshRemote() },
                enabled = !busy && targetIp.isNotBlank() && targetPin.length == 6,
                modifier = Modifier.fillMaxWidth().testTag("lan_remote_connect")
            ) {
                Text(
                    if (busy) strings.localized("Подключение...", "Connecting...")
                    else strings.localized("Обновить статус ТВ/ПК", "Connect & refresh")
                )
            }

            remoteStatus?.let { st ->
                HorizontalDivider(color = colors.borderSubtle)
                Text(
                    text = "${st.state} · ${st.serverName.ifBlank { "—" }} · ↓${st.downloadSpeed} ↑${st.uploadSpeed}",
                    color = colors.accentCyan,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SplateOutlinedButton(
                        onClick = {
                            scope.launch {
                                LanRemoteClient.sendCommand(targetIp, LanRemoteControlServer.DEFAULT_PORT, targetPin, "connect")
                                refreshRemote()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(strings.localized("Включить", "Connect")) }
                    SplateOutlinedButton(
                        onClick = {
                            scope.launch {
                                LanRemoteClient.sendCommand(targetIp, LanRemoteControlServer.DEFAULT_PORT, targetPin, "disconnect")
                                refreshRemote()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(strings.localized("Отключить", "Disconnect")) }
                }

                if (remoteServers.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (srv in remoteServers.take(12)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (srv.selected) colors.accentCyan.copy(alpha = 0.16f) else colors.surfaceElevated.copy(alpha = 0.45f))
                                    .clickable {
                                        scope.launch {
                                            LanRemoteClient.sendCommand(targetIp, LanRemoteControlServer.DEFAULT_PORT, targetPin, "select", srv.id)
                                            refreshRemote()
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = srv.name,
                                    color = if (srv.selected) colors.accentCyan else colors.textPrimary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (srv.ping > 0L) {
                                    Text("${srv.ping}ms", color = colors.textSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
