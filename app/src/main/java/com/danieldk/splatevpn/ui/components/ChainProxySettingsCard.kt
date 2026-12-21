package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog
import com.danieldk.splatevpn.ui.components.SplateButton as Button
import com.danieldk.splatevpn.ui.components.SplateOutlinedButton as OutlinedButton
import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.screens.AppItem
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.launch

private val antiDpiKeywords = listOf(
    "igareck",
    "antidpi",
    "anti_dpi",
    "byedpi",
    "dpitunnel",
    "powertunnel",
    "orbot",
    "zapret"
)

private fun antiDpiMatchScore(app: AppItem): Int {
    val haystack = "${app.name} ${app.packageName}".lowercase()
    antiDpiKeywords.forEachIndexed { index, keyword ->
        if (keyword in haystack) return antiDpiKeywords.size - index
    }
    return 0
}

@Composable
internal fun ChainProxySettingsCard(viewModel: MainViewModel) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val context = LocalContext.current
    val saved by viewModel.chainProxyConfig.collectAsState()
    val igareckBusy by viewModel.igareckBusy.collectAsState()
    val igareckOperationRunning by viewModel.igareckOperationRunning.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val isLoadingApps by viewModel.isLoadingApps.collectAsState()

    var mode by remember(saved) { mutableStateOf(saved.mode) }
    var socksHost by remember(saved) { mutableStateOf(saved.socksHost) }
    var socksPortText by remember(saved) { mutableStateOf(saved.socksPort.toString()) }
    var socksUsername by remember(saved) { mutableStateOf(saved.socksUsername) }
    var socksPassword by remember(saved) { mutableStateOf(saved.socksPassword) }
    var showAdvancedSocks by remember { mutableStateOf(false) }
    var showPassword by remember { mutableStateOf(false) }
    var excludedPackage by remember(saved) { mutableStateOf(saved.excludedPackage) }

    var showAppPicker by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var checkingPort by remember { mutableStateOf(false) }
    var socksReachable by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val detectedAntiDpiApps = remember(installedApps) {
        installedApps
            .mapNotNull { app -> antiDpiMatchScore(app).takeIf { it > 0 }?.let { app to it } }
            .sortedByDescending { it.second }
            .map { it.first }
    }
    val excludedAppLabel = remember(installedApps, excludedPackage) {
        if (excludedPackage.isBlank()) null
        else installedApps.firstOrNull { it.packageName == excludedPackage }?.let { "${it.name} (${it.packageName})" }
            ?: excludedPackage
    }

    val parsedPort = socksPortText.trim().toIntOrNull()
    val draftConfig = ChainProxyConfig(
        mode = mode,
        socksHost = socksHost,
        socksPort = parsedPort ?: ChainProxyConfig.DEFAULT_SOCKS_PORT,
        socksUsername = socksUsername,
        socksPassword = socksPassword,
        excludedPackage = excludedPackage
    ).normalized()
    val hasUnsavedChanges = draftConfig != saved
    val canSave = when (mode) {
        ChainProxyMode.OFF, ChainProxyMode.VPN_OVER_TOR -> true
        ChainProxyMode.IGARECK -> false
        ChainProxyMode.LOCAL_SOCKS -> socksHost.trim().isNotEmpty() && parsedPort != null && parsedPort in 1..65535
    }

    fun persist(next: ChainProxyConfig, feedbackRu: String? = null, feedbackEn: String? = null) {
        scope.launch {
            busy = true
            try {
                val result = viewModel.saveChainProxyConfig(next)
                isError = result.isFailure
                message = result.exceptionOrNull()?.message ?: if (feedbackRu != null && feedbackEn != null) {
                    strings.localized(feedbackRu, feedbackEn)
                } else {
                    strings.localized(
                        "Применено. Активный VPN переподключится.",
                        "Applied. Active VPN will reconnect."
                    )
                }
            } finally {
                busy = false
            }
        }
    }

    fun switchToExternalSocks() {
        mode = ChainProxyMode.LOCAL_SOCKS
        message = null
        val autoPkg = excludedPackage.ifBlank { detectedAntiDpiApps.firstOrNull()?.packageName.orEmpty() }
        excludedPackage = autoPkg
        val next = draftConfig.copy(mode = ChainProxyMode.LOCAL_SOCKS, excludedPackage = autoPkg)
        if (next.socksHost.isNotBlank() && next.socksPort in 1..65535 && next != saved) {
            persist(
                next,
                feedbackRu = "Внешний SOCKS5 включён.",
                feedbackEn = "External SOCKS5 enabled."
            )
        }
    }

    fun probePort(host: String, port: Int) {
        scope.launch {
            checkingPort = true
            try {
                socksReachable = viewModel.checkLocalSocksReachable(host, port)
            } finally {
                checkingPort = false
            }
        }
    }

    LaunchedEffect(mode) {
        if (mode == ChainProxyMode.LOCAL_SOCKS) {
            if (installedApps.size <= 1) viewModel.loadInstalledApps(context, forceReload = true)
            val port = socksPortText.trim().toIntOrNull() ?: ChainProxyConfig.DEFAULT_SOCKS_PORT
            probePort(socksHost.trim().ifEmpty { ChainProxyConfig.DEFAULT_SOCKS_HOST }, port)
        } else {
            socksReachable = null
        }
    }

    LaunchedEffect(mode, detectedAntiDpiApps, excludedPackage) {
        if (mode == ChainProxyMode.LOCAL_SOCKS && excludedPackage.isBlank() && detectedAntiDpiApps.isNotEmpty()) {
            val autoApp = detectedAntiDpiApps.first()
            excludedPackage = autoApp.packageName
            if (saved.mode == ChainProxyMode.LOCAL_SOCKS && saved.excludedPackage.isBlank()) {
                persist(
                    draftConfig.copy(excludedPackage = autoApp.packageName),
                    feedbackRu = "Автоматически исключено из TUN: ${autoApp.name}",
                    feedbackEn = "Automatically excluded from TUN: ${autoApp.name}"
                )
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 20)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            strings.localized("Цепочный режим", "Chained mode"),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textPrimary
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChainModeButton(
                label = strings.localized("Выкл", "Off"),
                enabled = !igareckOperationRunning && !busy,
                selected = mode == ChainProxyMode.OFF,
                onClick = {
                    mode = ChainProxyMode.OFF
                    message = null
                    if (saved.mode != ChainProxyMode.OFF) {
                        persist(
                            draftConfig.copy(mode = ChainProxyMode.OFF),
                            feedbackRu = "Отключено.",
                            feedbackEn = "Disabled."
                        )
                    }
                },
                modifier = Modifier.weight(1f)
            )
            val antiDpiSelected = mode == ChainProxyMode.LOCAL_SOCKS || mode == ChainProxyMode.IGARECK
            ChainModeButton(
                label = "AntiDPI",
                enabled = antiDpiSelected || !igareckBusy,
                selected = antiDpiSelected,
                onClick = {
                    if (saved.mode == ChainProxyMode.LOCAL_SOCKS) {
                        mode = ChainProxyMode.LOCAL_SOCKS
                        message = null
                    } else if (IgareckRuntime.isSupported) {
                        mode = ChainProxyMode.IGARECK
                        message = null
                    } else {
                        switchToExternalSocks()
                    }
                },
                modifier = Modifier.weight(1f)
            )
            val vpnOverTorSelected = mode == ChainProxyMode.VPN_OVER_TOR
            ChainModeButton(
                label = "VPN + Tor",
                enabled = vpnOverTorSelected || !igareckBusy,
                selected = vpnOverTorSelected,
                onClick = {
                    mode = ChainProxyMode.VPN_OVER_TOR
                    message = null
                    if (saved.mode != ChainProxyMode.VPN_OVER_TOR) {
                        persist(
                            draftConfig.copy(mode = ChainProxyMode.VPN_OVER_TOR),
                            feedbackRu = "VPN + Tor включён.",
                            feedbackEn = "VPN + Tor enabled."
                        )
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        if (mode == ChainProxyMode.IGARECK) {
            IgareckSettingsPanel(viewModel) { switchToExternalSocks() }
        }

        if (mode == ChainProxyMode.LOCAL_SOCKS) {
            if (IgareckRuntime.isSupported) {
                TextButton(onClick = { mode = ChainProxyMode.IGARECK }) {
                    Text(strings.localized("Встроенный Anti-DPI", "Built-in Anti-DPI"))
                }
            }
            val activeHost = socksHost.trim().ifEmpty { ChainProxyConfig.DEFAULT_SOCKS_HOST }
            val activePort = parsedPort ?: ChainProxyConfig.DEFAULT_SOCKS_PORT
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val statusText = when {
                    checkingPort -> strings.localized("Проверка %s:%d…", "Checking %s:%d…").format(activeHost, activePort)
                    socksReachable == true -> strings.localized("SOCKS5 активен на %s:%d", "SOCKS5 active on %s:%d").format(activeHost, activePort)
                    socksReachable == false -> strings.localized("Порт %s:%d не отвечает — запустите AntiDPI", "Port %s:%d unreachable — start AntiDPI").format(activeHost, activePort)
                    else -> "$activeHost:$activePort"
                }
                val statusColor = when {
                    checkingPort -> colors.textSecondary
                    socksReachable == true -> colors.accentEmerald
                    socksReachable == false -> colors.accentAmber
                    else -> colors.textSecondary
                }
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = { probePort(activeHost, activePort) },
                    enabled = !checkingPort && !busy
                ) {
                    Text(strings.localized("Проверить", "Check"))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    strings.localized("Исключён из VPN", "Excluded from VPN"),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary
                )
                Text(
                    excludedAppLabel ?: strings.localized(
                        "Выберите Igareck AntiDPI / ByeDPI, чтобы трафик не зациклился.",
                        "Pick Igareck AntiDPI / ByeDPI to avoid a routing loop."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (excludedAppLabel != null) colors.accentEmerald else colors.accentAmber
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            viewModel.loadInstalledApps(context, forceReload = installedApps.size <= 1)
                            showAppPicker = true
                        },
                        enabled = !busy
                    ) {
                        Text(
                            if (excludedPackage.isBlank()) strings.localized("Выбрать приложение", "Pick app")
                            else strings.localized("Изменить приложение", "Change app")
                        )
                    }
                    if (excludedPackage.isNotBlank()) {
                        TextButton(
                            onClick = {
                                excludedPackage = ""
                                persist(draftConfig.copy(excludedPackage = ""))
                            },
                            enabled = !busy
                        ) {
                            Text(strings.localized("Сбросить", "Clear"))
                        }
                    }
                }
            }

            Text(
                strings.localized(
                    "Помогает пробить серверы и SmartDNS, когда обычной фрагментации не хватает (TLS-фрагментация на паузе). Не действует на Hysteria2 и AmneziaWG.",
                    "Helps reach servers and SmartDNS when built-in fragmentation isn't enough (TLS fragmentation is paused). Skipped for Hysteria2 and AmneziaWG."
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textTertiary
            )

            TextButton(
                onClick = { showAdvancedSocks = !showAdvancedSocks },
                enabled = !busy
            ) {
                Text(
                    if (showAdvancedSocks) strings.localized("Скрыть адрес, порт и авторизацию", "Hide host, port & auth")
                    else strings.localized("Адрес, порт и авторизация (%s:%d)", "Host, port & auth (%s:%d)").format(activeHost, activePort)
                )
            }

            if (showAdvancedSocks) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = socksHost,
                        onValueChange = { socksHost = it.take(128); message = null },
                        modifier = Modifier.weight(1.6f),
                        label = { Text(strings.localized("Адрес SOCKS5", "SOCKS5 host")) },
                        placeholder = { Text(ChainProxyConfig.DEFAULT_SOCKS_HOST) },
                        singleLine = true,
                        enabled = !busy
                    )
                    OutlinedTextField(
                        value = socksPortText,
                        onValueChange = { value ->
                            socksPortText = value.filter(Char::isDigit).take(5)
                            message = null
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(strings.localized("Порт", "Port")) },
                        placeholder = { Text(ChainProxyConfig.DEFAULT_SOCKS_PORT.toString()) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        enabled = !busy
                    )
                }
                OutlinedTextField(
                    value = socksUsername,
                    onValueChange = { socksUsername = it.take(255); message = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.localized("Логин (опционально)", "Username (optional)")) },
                    singleLine = true,
                    enabled = !busy
                )
                OutlinedTextField(
                    value = socksPassword,
                    onValueChange = { socksPassword = it.take(255); message = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.localized("Пароль (опционально)", "Password (optional)")) },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    enabled = !busy
                )
                TextButton(onClick = { showPassword = !showPassword }, enabled = !busy) {
                    Text(if (showPassword) strings.localized("Скрыть пароль", "Hide password") else strings.localized("Показать пароль", "Show password"))
                }
            }
        }

        if (mode == ChainProxyMode.VPN_OVER_TOR) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "VPN → Tor",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.accentEmerald
                )
                Text(
                    strings.localized(
                        "Трафик идёт через ваш VPN-сервер, а затем в Tor: оператор видит только VPN, сайты — выход Tor. Работает с балансировщиком; скорость ниже обычного VPN и нужен сервер, не блокирующий Tor (мосты не используются).",
                        "Traffic goes through your VPN server and then into Tor: your ISP sees only the VPN, sites see Tor. Works with auto-balancer; slower than regular VPN and requires a server that allows Tor (bridges are not used)."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }

        if (hasUnsavedChanges && mode != ChainProxyMode.IGARECK) {
            Button(
                onClick = {
                    persist(draftConfig)
                    if (mode == ChainProxyMode.LOCAL_SOCKS && parsedPort != null) {
                        probePort(draftConfig.socksHost, parsedPort)
                    }
                },
                enabled = !busy && canSave
            ) {
                Text(strings.localized("Сохранить", "Save"))
            }
        }

        message?.let {
            Text(
                it,
                color = if (isError) colors.accentCrimson else colors.accentEmerald,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    if (showAppPicker) {
        var query by remember { mutableStateOf("") }
        val filteredApps = remember(installedApps, query) {
            installedApps
                .filter {
                    query.isBlank() ||
                        it.name.contains(query, ignoreCase = true) ||
                        it.packageName.contains(query, ignoreCase = true)
                }
                .sortedWith(compareByDescending<AppItem> { antiDpiMatchScore(it) }.thenBy { it.name.lowercase() })
        }
        AlertDialog(
            onDismissRequest = { showAppPicker = false },
            title = {
                Text(
                    strings.localized("Выберите приложение-прокси", "Select proxy app"),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(strings.localized("Поиск (например, AntiDPI)", "Search (e.g. AntiDPI)")) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accentCyan,
                            unfocusedBorderColor = colors.borderSubtle,
                            focusedTextColor = colors.textPrimary,
                            unfocusedTextColor = colors.textPrimary
                        ),
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    )
                    if (isLoadingApps && filteredApps.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = colors.accentCyan)
                        }
                    } else {
                        LazyColumn(
                            Modifier.heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(filteredApps, key = { it.packageName }) { app ->
                                val highlighted = app.packageName == excludedPackage || antiDpiMatchScore(app) > 0
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .liquidGlass(
                                            cornerRadius = 12,
                                            innerSheen = false,
                                            accentBorder = if (app.packageName == excludedPackage) colors.accentCyan else null,
                                            borderAlpha = if (app.packageName == excludedPackage) 0.7f else 0.4f
                                        )
                                        .clickable {
                                            excludedPackage = app.packageName
                                            showAppPicker = false
                                            persist(
                                                draftConfig.copy(excludedPackage = app.packageName),
                                                feedbackRu = "Исключено из TUN: ${app.name}",
                                                feedbackEn = "Excluded from TUN: ${app.name}"
                                            )
                                        }
                                        .padding(vertical = 10.dp, horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            app.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.textPrimary,
                                            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            app.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { showAppPicker = false }) {
                    Text(strings.localized("Закрыть", "Close"))
                }
            }
        )
    }
}

@Composable
private fun ChainModeButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier, enabled = enabled) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
