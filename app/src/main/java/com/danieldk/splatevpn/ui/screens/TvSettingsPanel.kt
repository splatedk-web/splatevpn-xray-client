package com.danieldk.splatevpn.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.danieldk.splatevpn.ui.components.rememberTvInitialFocus
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.TvPreferences
import com.danieldk.splatevpn.data.TvUiModeOverride
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.LocalSplateToast
import com.danieldk.splatevpn.ui.components.SplateToastType
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.TvSystemHelpers
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.launch

/**
 * Dedicated Android TV settings hub:
 * - UI Scale (75%–140%) & Overscan safe-area margins (0%–8%)
 * - TV Lite performance mode for 1–2 GB RAM boxes
 * - Battery/Doze exemption, Auto-connect on Wake, Keep Screen On, OLED Idle Dim
 * - AntiDPI for TV: Zero-ADB built-in Xray bypass + Local ADB TCP 5555 Igareck connect
 * - Android TV Home Screen Channel, UsageStats app auto-connect, USB backup/restore, 4-arrow Guest PIN
 */
@Composable
internal fun TvDedicatedSettingsPanel(
    viewModel: MainViewModel,
    onOpenAdvancedSettings: () -> Unit,
    openAntiDpi: Boolean = false,
    onOpenWebRemote: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val toast = LocalSplateToast.current
    val scope = rememberCoroutineScope()

    val tvSettings by viewModel.tvSettings.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val selectedNode by viewModel.selectedServer.collectAsState()
    val rttMs by viewModel.rttMs.collectAsState()
    val updateInfo by viewModel.updateInfo.collectAsState()
    val chainConfig by viewModel.chainProxyConfig.collectAsState()
    val igareckBusy by viewModel.igareckBusy.collectAsState()
    val igareckFeedback by viewModel.igareckFeedback.collectAsState()
    val (antiDpiStatus, antiDpi) = rememberTvAntiDpiStatus(viewModel, checkCompatibility = true)
    val plainAdbFailed by viewModel.plainAdbFailed.collectAsState()
    val operating by viewModel.igareckOperationRunning.collectAsState()
    var details by remember { mutableStateOf<Boolean?>(null) }
    details?.let { diagnostics ->
        TvAntiDpiDetails(viewModel, diagnostics) { details = null }
    }

    var batteryExempt by remember { mutableStateOf(TvSystemHelpers.isIgnoringBatteryOptimizations(context)) }
    var canInstallUnknown by remember { mutableStateOf(TvSystemHelpers.canInstallUnknownApks(context)) }
    var hasUsageAccess by remember { mutableStateOf(TvSystemHelpers.hasUsageStatsPermission(context)) }
    var showApps by remember { mutableStateOf(false) }
    var restricted by remember { mutableStateOf(false) }
    TvOnResume {
        batteryExempt = TvSystemHelpers.isIgnoringBatteryOptimizations(context)
        canInstallUnknown = TvSystemHelpers.canInstallUnknownApks(context)
        hasUsageAccess = TvSystemHelpers.hasUsageStatsPermission(context)
        restricted = android.os.Build.VERSION.SDK_INT >= 28 &&
            context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
    }
    if (showApps) TvAppPicker(viewModel, hasUsageAccess) { showApps = false }
    var showSetGuestPin by remember { mutableStateOf(false) }
    var showExportPasswordDialog by remember { mutableStateOf(false) }
    var pendingExportPassword by remember { mutableStateOf<String?>(null) }
    var pendingEncryptedImportUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var importPasswordError by remember { mutableStateOf<String?>(null) }
    var pendingLegacyImportUri by remember { mutableStateOf<android.net.Uri?>(null) }

    val usbImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val encryptedRes = viewModel.isBackupEncrypted(uri)
                encryptedRes.onSuccess { encrypted ->
                    if (encrypted) {
                        importPasswordError = null
                        pendingEncryptedImportUri = uri
                    } else {
                        pendingLegacyImportUri = uri
                    }
                }.onFailure {
                    toast.show(
                        strings.localized("Не удалось прочитать файл резервной копии", "Failed to read backup file"),
                        SplateToastType.ERROR
                    )
                }
            }
        }
    }
    val usbExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val rawPassword = pendingExportPassword
        pendingExportPassword = null
        if (uri != null && !rawPassword.isNullOrEmpty()) {
            scope.launch {
                val secret = rawPassword.toCharArray()
                val res = try {
                    viewModel.exportBackup(uri, secret)
                } finally {
                    secret.fill('\u0000')
                }
                if (res.isSuccess) {
                    toast.show(
                        strings.localized("Зашифрованная копия сохранена (${res.getOrDefault(0)} узлов)", "Encrypted backup saved (${res.getOrDefault(0)} nodes)"),
                        SplateToastType.SUCCESS
                    )
                } else {
                    toast.show(
                        strings.localized("Ошибка сохранения резервной копии", "Failed to save backup"),
                        SplateToastType.ERROR
                    )
                }
            }
        }
    }

    val antiFocus = rememberTvInitialFocus(openAntiDpi)
    val list = rememberLazyListState()
    LaunchedEffect(openAntiDpi) {
        if (openAntiDpi) {
            // Header, app picker, display and power precede the Anti-DPI card.
            list.scrollToItem(4)
        }
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item(key = "tv_settings_header") {
            Text(
                strings.localized("Настройки телевизора", "Android TV Settings"),
                color = colors.textPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                strings.localized(
                    "Масштаб, производительность, питание и защита пультом",
                    "Scale, performance, power management, and remote PIN lock"
                ),
                color = colors.textSecondary,
                fontSize = 15.sp
            )
        }

        item(key = "tv_auto_apps") {
            TvActionButton(
                label = strings.localized("VPN при открытии приложений", "App auto-connect"),
                subtitle = when {
                    !hasUsageAccess -> strings.localized("Нужен доступ к статистике использования", "Usage access required")
                    tvSettings.appMonitorEnabled -> strings.localized("Включено", "Enabled")
                    else -> strings.localized("Выбрать приложения", "Choose apps")
                },
                selected = tvSettings.appMonitorEnabled && hasUsageAccess,
                onClick = { showApps = true }, tag = "tvAutoConnectApps", icon = Icons.Default.PlayCircle
            )
        }

        // Scale & Overscan
        item(key = "tv_scale_overscan") {
            Column(
                Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    strings.localized("Экран, масштаб и отступы (Overscan)", "Display scale & Overscan"),
                    color = colors.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvActionButton(
                        label = "−",
                        onClick = {
                            val idx = TvPreferences.SCALE_STEPS.indexOfFirst { it >= tvSettings.uiScalePercent }.let { if (it < 0) 3 else it }
                            val prev = TvPreferences.SCALE_STEPS[(idx - 1).coerceAtLeast(0)]
                            viewModel.updateTvSettings { it.copy(uiScalePercent = prev) }
                        },
                        modifier = Modifier.width(88.dp),
                        tag = "tvScaleMinus"
                    )
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(strings.localized("Масштаб интерфейса", "UI Scale"), color = colors.textSecondary, fontSize = 13.sp)
                        Text("${tvSettings.uiScalePercent}%", color = colors.accentCyan, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    TvActionButton(
                        label = "+",
                        onClick = {
                            val idx = TvPreferences.SCALE_STEPS.indexOfLast { it <= tvSettings.uiScalePercent }.let { if (it < 0) 3 else it }
                            val next = TvPreferences.SCALE_STEPS[(idx + 1).coerceAtMost(TvPreferences.SCALE_STEPS.lastIndex)]
                            viewModel.updateTvSettings { it.copy(uiScalePercent = next) }
                        },
                        modifier = Modifier.width(88.dp),
                        tag = "tvScalePlus"
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvActionButton(
                        label = "−",
                        onClick = {
                            val idx = TvPreferences.OVERSCAN_STEPS.indexOfFirst { it >= tvSettings.overscanPercent }.let { if (it < 0) 1 else it }
                            val prev = TvPreferences.OVERSCAN_STEPS[(idx - 1).coerceAtLeast(0)]
                            viewModel.updateTvSettings { it.copy(overscanPercent = prev) }
                        },
                        modifier = Modifier.width(88.dp),
                        tag = "tvOverscanMinus"
                    )
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(strings.localized("Безопасные отступы (Overscan)", "Safe margins (Overscan)"), color = colors.textSecondary, fontSize = 13.sp)
                        Text("${tvSettings.overscanPercent}%", color = colors.accentCyan, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    TvActionButton(
                        label = "+",
                        onClick = {
                            val idx = TvPreferences.OVERSCAN_STEPS.indexOfLast { it <= tvSettings.overscanPercent }.let { if (it < 0) 1 else it }
                            val next = TvPreferences.OVERSCAN_STEPS[(idx + 1).coerceAtMost(TvPreferences.OVERSCAN_STEPS.lastIndex)]
                            viewModel.updateTvSettings { it.copy(overscanPercent = next) }
                        },
                        modifier = Modifier.width(88.dp),
                        tag = "tvOverscanPlus"
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized(
                            if (tvSettings.litePerformanceMode) "Лёгкий режим ТВ: ВКЛ" else "Лёгкий режим ТВ: ВЫКЛ",
                            if (tvSettings.litePerformanceMode) "TV Lite Mode: ON" else "TV Lite Mode: OFF"
                        ),
                        subtitle = strings.localized("Отключает блюр и экономит RAM на приставках", "Disables blur & saves RAM on TV boxes"),
                        selected = tvSettings.litePerformanceMode,
                        onClick = { viewModel.updateTvSettings { it.copy(litePerformanceMode = !it.litePerformanceMode) } },
                        modifier = Modifier.weight(1f),
                        tag = "tvLiteMode",
                        icon = Icons.Default.Speed
                    )
                    TvActionButton(
                        label = strings.localized(
                            if (tvSettings.oledIdleDimEnabled) "Защита OLED: ВКЛ" else "Защита OLED: ВЫКЛ",
                            if (tvSettings.oledIdleDimEnabled) "OLED Dim: ON" else "OLED Dim: OFF"
                        ),
                        subtitle = strings.localized("Затемняет статику при простое 3 мин", "Dims static UI after 3 min idle"),
                        selected = tvSettings.oledIdleDimEnabled,
                        onClick = { viewModel.updateTvSettings { it.copy(oledIdleDimEnabled = !it.oledIdleDimEnabled) } },
                        modifier = Modifier.weight(1f),
                        tag = "tvOledDim",
                        icon = Icons.Default.BrightnessLow
                    )
                }
            }
        }

        // 2. System TV Power, Wake, Updates & Launcher Channel
        item(key = "tv_system_power") {
            Column(
                Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    strings.localized("Система ТВ, питание и обновления", "TV system, power & updates"),
                    color = colors.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized("Оптимизация батареи / сна", "Battery & Doze"),
                        subtitle = if (batteryExempt) strings.localized("Исключено из оптимизации", "Exempt from Doze")
                        else strings.localized("Ограничено — нажмите чтобы отключить", "Restricted — tap to disable"),
                        selected = batteryExempt,
                        onClick = {
                            if (!TvSystemHelpers.openBatteryOptimizationSettings(context))
                                toast.show(strings.localized("Прошивка скрывает настройки питания", "Power settings unavailable"), SplateToastType.ERROR)
                        },
                        modifier = Modifier.weight(1f),
                        tag = "tvBatteryOpt",
                        icon = Icons.Default.BatteryChargingFull
                    )
                    TvActionButton(
                        label = strings.localized("Установка обновлений APK", "APK update permission"),
                        subtitle = if (canInstallUnknown) strings.localized("Разрешено", "Allowed")
                        else strings.localized("Требуется разрешение на ТВ", "Permission needed on TV"),
                        selected = canInstallUnknown,
                        onClick = {
                            TvSystemHelpers.openUnknownAppSourcesSettings(context)
                            canInstallUnknown = TvSystemHelpers.canInstallUnknownApks(context)
                        },
                        modifier = Modifier.weight(1f),
                        tag = "tvUnknownSources",
                        icon = Icons.Default.SystemUpdate
                    )
                }
                if (restricted || (!batteryExempt && TvSystemHelpers.isXiaomi)) {
                    Text(strings.localized("Проверьте фоновую работу SplateVPN в настройках приложений. На Xiaomi раздел питания может быть скрыт.",
                        "Check background activity in app settings. Xiaomi may hide power controls."), color = colors.textSecondary)
                    TvActionButton(strings.localized("Открыть сведения о приложении", "Open app details"), {
                        if (!TvSystemHelpers.openAppDetails(context)) toast.show(strings.localized("Раздел недоступен", "Settings unavailable"), SplateToastType.ERROR)
                    }, tag = "tvAppDetails")
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized(
                            if (tvSettings.reconnectOnWake) "Автоподключение после сна: ВКЛ" else "Автоподключение после сна: ВЫКЛ",
                            if (tvSettings.reconnectOnWake) "Wake reconnect: ON" else "Wake reconnect: OFF"
                        ),
                        selected = tvSettings.reconnectOnWake,
                        onClick = { viewModel.updateTvSettings { it.copy(reconnectOnWake = !it.reconnectOnWake) } },
                        modifier = Modifier.weight(1f),
                        tag = "tvWakeReconnect",
                        icon = Icons.Default.PowerSettingsNew
                    )
                    TvActionButton(
                        label = strings.localized(
                            if (tvSettings.keepScreenOn) "Не гасить экран: ВКЛ" else "Не гасить экран: ВЫКЛ",
                            if (tvSettings.keepScreenOn) "Keep screen on: ON" else "Keep screen on: OFF"
                        ),
                        selected = tvSettings.keepScreenOn,
                        onClick = { viewModel.updateTvSettings { it.copy(keepScreenOn = !it.keepScreenOn) } },
                        modifier = Modifier.weight(1f),
                        tag = "tvKeepScreenOn",
                        icon = Icons.Default.Visibility
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized("Канал на главном экране ТВ", "TV Home Screen Channel"),
                        subtitle = strings.localized("Плитка статуса SplateVPN в лаунчере", "SplateVPN status card on TV launcher"),
                        onClick = {
                            val ok = TvSystemHelpers.updateHomeScreenChannel(
                                context,
                                connected = vpnState == VpnState.CONNECTED,
                                serverLabel = selectedNode?.name,
                                pingMs = rttMs
                            )
                            toast.show(
                                if (ok) strings.localized("Канал SplateVPN обновлён на главном экране ТВ", "SplateVPN TV Home channel updated")
                                else strings.localized("Лаунчер этого ТВ не поддерживает каналы", "This TV launcher does not support channels"),
                                if (ok) SplateToastType.SUCCESS else SplateToastType.INFO
                            )
                        },
                        modifier = Modifier.weight(1f),
                        tag = "tvHomeChannel",
                        icon = Icons.Default.Tv
                    )
                    TvActionButton(
                        label = strings.localized("Проверить обновления", "Check for updates"),
                        subtitle = updateInfo?.let { strings.localized("Доступна v${it.version}!", "v${it.version} available!") }
                            ?: strings.localized("Проверить новую версию", "Check latest release"),
                        onClick = {
                            viewModel.checkForUpdates()
                            toast.show(strings.localized("Проверяю обновления…", "Checking for updates…"), SplateToastType.INFO)
                        },
                        modifier = Modifier.weight(1f),
                        tag = "tvCheckUpdates",
                        icon = Icons.Default.SystemUpdateAlt
                    )
                }
            }
        }

        // 3. Anti-DPI for Android TV (adapted to Android version and Wi-Fi vs wired eth0)
        item(key = "tv_antidpi_hybrid") {
            val antiDpiEnabled = chainConfig.mode == ChainProxyMode.IGARECK
            val preferredEngine = chainConfig.engine
            val effectiveEngine = remember(preferredEngine, antiDpiStatus) {
                antiDpiStatus?.let { IgareckRuntime.resolveEffectiveEngine(preferredEngine, it, isTv = true) }
                    ?: preferredEngine
            }
            val tvAdbUsable = IgareckRuntime.isAdbNfqwsSupported && antiDpiStatus?.adbTapCompatible == true
            val compatible = when (preferredEngine) {
                HybridBypassEngine.ADB_NFQWS2 -> tvAdbUsable
                HybridBypassEngine.ROOT_NFQWS2 -> IgareckRuntime.isRootNfqwsSupported
                else -> true
            }
            val needsRestart = antiDpiEnabled && !operating && antiDpiStatus != null &&
                !antiDpiStatus.activationBusy && !antiDpiStatus.rootActivating &&
                (antiDpi == TvAntiDpiState.ERROR || antiDpi == TvAntiDpiState.STOPPED ||
                    (antiDpi == TvAntiDpiState.RESTORING && preferredEngine == HybridBypassEngine.ADB_NFQWS2 &&
                        !antiDpiStatus.activated))
            val activeEngine = when {
                !antiDpiStatus?.plainAdbStage.isNullOrBlank() -> HybridBypassEngine.ADB_NFQWS2
                antiDpi.running -> antiDpiStatus?.activeEngine ?: effectiveEngine
                else -> effectiveEngine
            }
            val activeEngineLabel = when (activeEngine) {
                HybridBypassEngine.ROOT_NFQWS2 -> "Root · nfqws2"
                HybridBypassEngine.ADB_NFQWS2 -> "ADB · nfqws2"
                HybridBypassEngine.SOCKET_ZERO_ROOT, HybridBypassEngine.AUTO ->
                    strings.localized("Без Root · Сокетный", "Zero-Root · Socket")
            }
            val activeProfile = antiDpiStatus?.effectiveProfile?.takeIf { it.isNotBlank() }
                ?: remember(igareckFeedback, effectiveEngine) { viewModel.currentIgareckProfile() }

            Column(
                Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    strings.localized("Anti-DPI для Android TV (Android 8+)", "Anti-DPI for Android TV (Android 8+)"),
                    color = colors.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = buildString {
                        append(
                            if (antiDpi.running) {
                                strings.localized("Включён · %s · %s", "On · %s · %s").format(activeEngineLabel, activeProfile)
                            } else if (antiDpi != TvAntiDpiState.OFF) {
                                "${antiDpi.label(strings)} · $activeEngineLabel"
                            } else {
                                strings.localized("Выключен · Движок: %s · %s", "Off · Engine: %s · %s").format(activeEngineLabel, activeProfile)
                            }
                        )
                        if (!compatible && antiDpiStatus != null) {
                            append("\n" + strings.localized("Выбранный режим недоступен. Выберите «Авто» или «Без Root».",
                                "Selected mode is unavailable. Choose Auto or Zero-Root."))
                        }
                        if (antiDpiStatus?.hasPhysicalEth == true && IgareckRuntime.isAdbNfqwsSupported) {
                            append("\n")
                            append(
                                strings.localized(
                                    "Обнаружен интерфейс %s. Режим ADB несовместим с ним. Выберите «Без Root» или Root.",
                                    "Interface %s detected. ADB mode is incompatible. Choose Zero-Root or Root."
                                ).format(antiDpiStatus?.physicalEthName.orEmpty().ifBlank { "eth0" })
                            )
                        }
                        val status = antiDpiStatus
                        append("\nAndroid ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.SUPPORTED_ABIS.firstOrNull()} · ")
                        append(when {
                            android.os.Build.VERSION.SDK_INT < 30 -> strings.localized("Для ADB нужен Android 11+. Выберите «Без Root».", "ADB needs Android 11+. Choose Zero-Root.")
                            !IgareckRuntime.isNfqwsBinaryAvailable -> strings.localized("Нет модуля для этого процессора. Выберите «Без Root».", "No compatible module. Choose Zero-Root.")
                            status == null -> strings.localized("Проверка…", "Checking…")
                            status.hasPhysicalEth -> strings.localized("ADB недоступен", "ADB unavailable")
                            status.plainAdbStage == "authorization" -> strings.localized(
                                "Подтвердите запрос отладки SplateVPN на ТВ в течение 60 секунд.",
                                "Allow the SplateVPN debugging request on your TV within 60 seconds.")
                            status.plainAdbStage == "starting" -> strings.localized("ADB подключён · запуск модуля…", "ADB connected · starting module…")
                            status.plainAdbStage.isNotBlank() -> strings.localized("Подключаемся к ADB…", "Connecting to ADB…")
                            status.running -> strings.localized("ADB · процесс работает", "ADB · running")
                            status.adbLocalNetworkDenied -> strings.localized("Нет доступа к локальной сети", "Local network permission denied")
                            status.activationBusy -> strings.localized("Активация ADB…", "Activating ADB…")
                            status.activated -> strings.localized("ADB подключён · процесс остановлен", "ADB connected · process stopped")
                            else -> strings.localized("ADB не подключён", "ADB disconnected")
                        })
                        if (status != null && !status.running && !plainAdbFailed && !status.activationBusy &&
                            (preferredEngine == HybridBypassEngine.ADB_NFQWS2 || status.activationFailed)) {
                            listOf(status.startFailure, status.failure, status.activationDetail)
                                .firstOrNull { it.isNotBlank() }?.let { append("\n" + it.take(240)) }
                        }
                        igareckFeedback?.takeIf { it.isNotBlank() && status?.plainAdbStage.isNullOrBlank() }?.let { msg ->
                            append("\n")
                            append(msg)
                        }
                    },
                    color = antiDpi.color(colors),
                    fontSize = 14.sp
                )
                if (needsRestart && compatible) {
                    TvActionButton(
                        label = strings.localized("Восстановить Anti-DPI", "Restore Anti-DPI"),
                        subtitle = preferredEngine.tvName(strings),
                        onClick = {
                            if (preferredEngine == HybridBypassEngine.ADB_NFQWS2 && antiDpiStatus?.activated == false)
                                viewModel.activatePlainAdbAntiDpi()
                            else viewModel.retryTvAntiDpi()
                        }, tag = "tvAntiDpiRestore", icon = Icons.Default.Refresh
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = if (antiDpiEnabled) {
                            strings.localized("Отключить Anti-DPI", "Disable Anti-DPI")
                        } else {
                            strings.localized("Включить Anti-DPI", "Enable Anti-DPI")
                        },
                        subtitle = antiDpi.label(strings),
                        subtitleColor = antiDpi.color(colors),
                        selected = antiDpi.running,
                        onClick = {
                            if (operating || (!antiDpiEnabled && (igareckBusy || antiDpiStatus == null || !compatible))) return@TvActionButton
                            if (antiDpiEnabled) {
                                viewModel.stopIgareckStrategy()
                            } else if (effectiveEngine == HybridBypassEngine.ROOT_NFQWS2 && antiDpiStatus?.rootActivated != true) {
                                viewModel.activateRootAntiDpi(enableAfter = true)
                            } else if (preferredEngine == HybridBypassEngine.ADB_NFQWS2) {
                                viewModel.activatePlainAdbAntiDpi(5555, enableAfter = true)
                            } else {
                                if (vpnState == VpnState.DISCONNECTED || vpnState == VpnState.FAILED) {
                                    viewModel.applyIgareckStrategy(viewModel.currentIgareckProfile(effectiveEngine))
                                } else viewModel.enableIgareck()
                            }
                        },
                        modifier = Modifier.weight(1f).then(antiFocus),
                        tag = "tvAntiDpiToggle",
                        icon = Icons.Default.Shield
                    )
                    TvActionButton(
                        label = strings.localized("Автоподбор стратегии", "Auto-tune strategy"),
                        subtitle = strings.localized("Текущая: %s", "Current: %s").format(activeProfile),
                        onClick = { if (!igareckBusy) viewModel.chooseIgareckStrategy() },
                        modifier = Modifier.weight(1f),
                        tag = "tvAntiDpiTune",
                        icon = Icons.Default.AutoFixHigh
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(
                        HybridBypassEngine.AUTO to strings.localized("Авто", "Auto"),
                        HybridBypassEngine.SOCKET_ZERO_ROOT to strings.localized("Без Root", "Zero-Root"),
                        HybridBypassEngine.ROOT_NFQWS2 to if (antiDpiStatus?.rootActivated == true) "Root ✓" else "Root (su)",
                        HybridBypassEngine.ADB_NFQWS2 to if (antiDpiStatus?.activated == true) "ADB ✓" else "ADB 5555"
                    ).filter { (eng, _) ->
                        when (eng) {
                            HybridBypassEngine.ROOT_NFQWS2 -> IgareckRuntime.isRootNfqwsSupported
                            HybridBypassEngine.ADB_NFQWS2 -> tvAdbUsable
                            else -> true
                        }
                    }.forEach { (eng, label) ->
                        TvActionButton(
                            label = label,
                            selected = preferredEngine == eng,
                            onClick = { if (!operating && (!igareckBusy || vpnState == VpnState.RECONNECTING)) viewModel.setIgareckEngine(eng) },
                            modifier = Modifier.weight(1f),
                            tag = "tvAntiDpiEngine:${eng.id}"
                        )
                    }
                }
                Text(preferredEngine.tvName(strings) + " · " + preferredEngine.tvExplanation(strings),
                    color = colors.textSecondary, fontSize = 14.sp, lineHeight = 19.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (IgareckRuntime.isRootNfqwsSupported) {
                        TvActionButton(
                            label = if (antiDpiStatus?.rootActivated == true) {
                                strings.localized("Отключить Root-модуль", "Disconnect Root module")
                            } else {
                                strings.localized("Подключить Root (su + nfqws2)", "Connect Root (su + nfqws2)")
                            },
                            subtitle = if (antiDpiStatus?.rootSuPresent == true) {
                                strings.localized("su найден · работает на Android 8+ и eth0", "su found · works on Android 8+ & eth0")
                            } else {
                                strings.localized("Для рутованных ТВ-приставок (Magisk/su)", "For rooted TV boxes (Magisk/su)")
                            },
                            selected = antiDpiStatus?.rootActivated == true,
                            onClick = {
                                if (igareckBusy) return@TvActionButton
                                if (antiDpiStatus?.rootActivated == true) viewModel.shutdownRootAntiDpi()
                                else viewModel.activateRootAntiDpi(enableAfter = true)
                            },
                            modifier = Modifier.weight(1f),
                            tag = "tvAntiDpiRoot",
                            icon = Icons.Default.Security
                        )
                    }
                    if (tvAdbUsable) {
                        val canCancel = antiDpiStatus?.plainAdbStage in listOf("connecting", "handshake", "authorization")
                        TvActionButton(
                            label = if (canCancel) strings.localized("Отменить подключение", "Cancel connection")
                                else strings.localized("Подключить ADB:5555", "Connect ADB:5555"),
                            subtitle = if (canCancel) antiDpi.label(strings)
                                else strings.localized("Отладка по сети ТВ (Android 11+, Wi-Fi)", "TV Network debugging (Android 11+, Wi-Fi)"),
                            selected = antiDpiStatus?.activated == true,
                            onClick = {
                                if (canCancel) viewModel.cancelIgareckOperation(plainAdb = true)
                                else if (!igareckBusy) viewModel.activatePlainAdbAntiDpi(5555, enableAfter = true)
                            },
                            modifier = Modifier.weight(1f),
                            tag = "tvAntiDpiAdb5555",
                            icon = Icons.Default.DeveloperMode
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(strings.localized("Какой режим выбрать?", "Which mode should I use?"),
                        { details = false }, Modifier.weight(1f), tag = "tvAntiDpiHelp", icon = Icons.Default.Info)
                    TvActionButton(strings.localized("Диагностика ADB", "ADB diagnostics"),
                        { details = true }, Modifier.weight(1f), tag = "tvAdbDiagnostics", icon = Icons.Default.Analytics)
                }
            }
        }

        // 4. Web Remote, USB Backup & Guest PIN
        item(key = "tv_tools_security") {
            Column(
                Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    strings.localized("Управление, USB и гостевой замок", "Web remote, USB & Guest lock"),
                    color = colors.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized("Веб-пульт с телефона", "Phone Web Remote"),
                        subtitle = strings.localized("Вставка ссылок, подписок и управление ТВ из браузера", "Paste links & control TV from phone browser"),
                        onClick = onOpenWebRemote,
                        modifier = Modifier.weight(1f),
                        tag = "tvWebRemote",
                        icon = Icons.Default.QrCode2
                    )
                    TvActionButton(
                        label = if (tvSettings.isGuestLockEnabled) {
                            strings.localized("Гостевой замок (4 стрелки): ВКЛ", "Guest 4-arrow lock: ON")
                        } else {
                            strings.localized("Гостевой замок (4 стрелки): ВЫКЛ", "Guest 4-arrow lock: OFF")
                        },
                        subtitle = strings.localized("Защита настроек комбинацией стрелок пульта", "Protect settings with a 4-arrow remote code"),
                        selected = tvSettings.isGuestLockEnabled,
                        onClick = {
                            if (tvSettings.isGuestLockEnabled) {
                                viewModel.updateTvSettings { it.copy(guestPinSequence = "") }
                                toast.show(strings.localized("Гостевой замок отключён", "Guest lock disabled"), SplateToastType.INFO)
                            } else {
                                showSetGuestPin = true
                            }
                        },
                        modifier = Modifier.weight(1f),
                        tag = "tvGuestLock",
                        icon = Icons.Default.Lock
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized("Импорт .splate с USB", "Import .splate from USB"),
                        onClick = { runCatching { usbImportLauncher.launch(arrayOf("*/*")) } },
                        modifier = Modifier.weight(1f),
                        tag = "tvUsbImport",
                        icon = Icons.Default.Usb
                    )
                    TvActionButton(
                        label = strings.localized("Экспорт .splate на USB", "Export .splate to USB"),
                        onClick = { showExportPasswordDialog = true },
                        modifier = Modifier.weight(1f),
                        tag = "tvUsbExport",
                        icon = Icons.Default.Save
                    )
                }

            }
        }

        // 5. Interface Mode Override & Full Settings
        item(key = "tv_mode_and_advanced") {
            Column(
                Modifier.fillMaxWidth().liquidGlass(cornerRadius = 18).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    strings.localized("Режим интерфейса и расширенные настройки", "Interface layout & advanced settings"),
                    color = colors.textPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(
                        TvUiModeOverride.AUTO to strings.localized("Авто", "Auto"),
                        TvUiModeOverride.FORCE_TV to "Android TV",
                        TvUiModeOverride.FORCE_STANDARD to strings.localized("Обычный", "Phone")
                    ).forEach { (mode, label) ->
                        TvActionButton(
                            label = label,
                            selected = tvSettings.uiModeOverride == mode,
                            onClick = { viewModel.updateTvSettings { it.copy(uiModeOverride = mode) } },
                            modifier = Modifier.weight(1f),
                            tag = "tvUiMode:${mode.id}"
                        )
                    }
                }
                HorizontalDivider(color = colors.borderSubtle)
                TvActionButton(
                    label = strings.localized("Открыть расширенные настройки (DNS, маршруты, подписки)", "Open advanced settings (DNS, routes, subscriptions)"),
                    onClick = onOpenAdvancedSettings,
                    tag = "tvOpenAdvancedSettings",
                    icon = Icons.Default.Tune
                )
            }
        }
    }

    if (showSetGuestPin) {
        TvGuestPinDialog(
            title = strings.localized("Задайте код из 4 стрелок", "Set 4-arrow guest code"),
            subtitle = strings.localized("Нажмите 4 направления на пульте (например ↑ ↑ ↓ →)", "Press 4 arrow directions on your remote"),
            onConfirm = { seq ->
                viewModel.updateTvSettings { it.copy(guestPinSequence = seq) }
                showSetGuestPin = false
                toast.show(strings.localized("Гостевой замок включён", "Guest lock enabled"), SplateToastType.SUCCESS)
            },
            onDismiss = { showSetGuestPin = false }
        )
    }

    if (showExportPasswordDialog) {
        TvBackupPasswordDialog(
            isExport = true,
            title = strings.localized("Пароль для шифрования копии", "Backup encryption password"),
            subtitle = strings.localized(
                "Новый файл .splate на USB будет зашифрован AES-256-GCM (минимум 8 символов)",
                "The new .splate USB backup will be encrypted with AES-256-GCM (at least 8 characters)"
            ),
            confirmLabel = strings.localized("Выбрать файл и сохранить", "Choose file & save"),
            onConfirm = { password ->
                pendingExportPassword = password
                showExportPasswordDialog = false
                runCatching { usbExportLauncher.launch("splate_tv_backup.splate") }
            },
            onDismiss = {
                showExportPasswordDialog = false
                pendingExportPassword = null
            }
        )
    }

    pendingEncryptedImportUri?.let { uri ->
        TvBackupPasswordDialog(
            isExport = false,
            title = strings.localized("Введите пароль копии", "Enter backup password"),
            subtitle = strings.localized(
                "Выбранный файл .splate зашифрован",
                "The selected .splate backup is encrypted"
            ),
            confirmLabel = strings.localized("Расшифровать и импортировать", "Decrypt & import"),
            externalError = importPasswordError,
            onConfirm = { password ->
                scope.launch {
                    val secret = password.toCharArray()
                    val res = try {
                        viewModel.importBackup(uri, password = secret)
                    } finally {
                        secret.fill('\u0000')
                    }
                    if (res.isSuccess) {
                        pendingEncryptedImportUri = null
                        importPasswordError = null
                        toast.show(
                            strings.localized("Импортировано серверов с USB: ${res.getOrDefault(0)}", "Imported ${res.getOrDefault(0)} servers from USB"),
                            SplateToastType.SUCCESS
                        )
                    } else {
                        importPasswordError = strings.localized(
                            "Неверный пароль или повреждённый файл",
                            "Incorrect password or damaged backup"
                        )
                    }
                }
            },
            onDismiss = {
                pendingEncryptedImportUri = null
                importPasswordError = null
            }
        )
    }

    pendingLegacyImportUri?.let { uri ->
        Dialog(onDismissRequest = { pendingLegacyImportUri = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 22)
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    strings.localized("Старая копия без шифрования", "Unencrypted legacy backup"),
                    color = colors.textPrimary,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    strings.localized(
                        "Этот файл .splate сохранён без пароля в устаревшем открытом формате. Импортировать его?",
                        "This .splate file was saved without a password in a legacy unencrypted format. Import it anyway?"
                    ),
                    color = colors.textSecondary,
                    fontSize = 15.sp
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = strings.localized("Отмена", "Cancel"),
                        onClick = { pendingLegacyImportUri = null },
                        modifier = Modifier.weight(1f),
                        tag = "tvLegacyImportCancel"
                    )
                    TvActionButton(
                        label = strings.localized("Импортировать", "Import"),
                        onClick = {
                            pendingLegacyImportUri = null
                            scope.launch {
                                val res = viewModel.importBackup(uri, password = null)
                                if (res.isSuccess) {
                                    toast.show(
                                        strings.localized("Импортировано серверов с USB: ${res.getOrDefault(0)}", "Imported ${res.getOrDefault(0)} servers from USB"),
                                        SplateToastType.SUCCESS
                                    )
                                } else {
                                    toast.show(
                                        strings.localized("Не удалось прочитать файл резервной копии", "Failed to read backup file"),
                                        SplateToastType.ERROR
                                    )
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        prominent = true,
                        tag = "tvLegacyImportConfirm"
                    )
                }
            }
        }
    }
}

@Composable
private fun TvBackupPasswordDialog(
    isExport: Boolean,
    title: String,
    subtitle: String,
    confirmLabel: String,
    externalError: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 22)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(title, color = colors.textPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = colors.textSecondary, fontSize = 14.sp)
            OutlinedTextField(
                value = password,
                onValueChange = {
                    password = it.take(1024)
                    validationError = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(strings.localized("Пароль", "Password")) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true
            )
            if (isExport) {
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it.take(1024)
                        validationError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.localized("Повторите пароль", "Confirm password")) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true
                )
            }
            val shownError = validationError ?: externalError
            if (!shownError.isNullOrBlank()) {
                Text(shownError, color = colors.accentCrimson, fontSize = 14.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    label = strings.localized("Отмена", "Cancel"),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    tag = "tvBackupPasswordCancel"
                )
                TvActionButton(
                    label = confirmLabel,
                    onClick = {
                        if (isExport) {
                            when {
                                password.length < 8 -> validationError = strings.localized(
                                    "Пароль должен быть не короче 8 символов",
                                    "Password must be at least 8 characters"
                                )
                                password != confirmPassword -> validationError = strings.localized(
                                    "Пароли не совпадают",
                                    "Passwords do not match"
                                )
                                else -> onConfirm(password)
                            }
                        } else {
                            if (password.isEmpty()) {
                                validationError = strings.localized("Введите пароль", "Enter the password")
                            } else {
                                onConfirm(password)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    prominent = true,
                    tag = "tvBackupPasswordConfirm"
                )
            }
        }
    }
}
