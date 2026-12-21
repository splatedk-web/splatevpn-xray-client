package com.danieldk.splatevpn.ui.components

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.InetAddresses
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.IgareckRuntime.ActivationAction
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private enum class SetupStep { WIFI, PORT, CODE, USB }

@Composable
internal fun IgareckSetupDialog(
    enableOnConfirm: Boolean,
    allowDisconnect: Boolean,
    socketMode: Boolean = false,
    onDisable: (() -> Unit)? = null,
    onEnable: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<IgareckRuntime.Status?>(null) }
    var step by rememberSaveable { mutableStateOf(SetupStep.WIFI) }
    var code by remember { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    var copied by rememberSaveable { mutableStateOf(false) }
    var actionFailed by remember { mutableStateOf(false) }
    var wifiHelp by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var pickingAdbDevice by remember { mutableStateOf(false) }
    var pickerFailed by remember { mutableStateOf(false) }
    var autoSearchStartedForStep by remember { mutableStateOf<SetupStep?>(null) }

    LaunchedEffect(context) {
        runCatching { IgareckRuntime.reattach(context) }.onFailure { actionFailed = true }
        IgareckRuntime.observeStatus(context).catch { actionFailed = true }.collect { status = it }
    }

    fun request(action: ActivationAction, code: String = "", port: Int = 0): Boolean {
        actionFailed = runCatching { IgareckRuntime.activate(context, action, code, port) }.isFailure
        return !actionFailed
    }
    fun pickAdbDevice() {
        pickingAdbDevice = true
        pickerFailed = false
        scope.launch {
            try {
                val port = IgareckRuntime.pickAdbConnectionPort(context)
                if (port in 1024..65535) request(ActivationAction.RECONNECT, port = port)
                else pickerFailed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pickerFailed = true
            } finally {
                pickingAdbDevice = false
            }
        }
    }
    fun openPairing(useNotification: Boolean) {
        if (request(ActivationAction.SEARCH)) {
            actionFailed = runCatching { openWirelessDebugging(context) }.isFailure
            if (!actionFailed && !useNotification) step = SetupStep.CODE
        }
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        openPairing(granted && pairingNotificationsAvailable(context))
    }
    fun startPairing() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openPairing(pairingNotificationsAvailable(context))
        }
    }

    val busy = status?.activationBusy == true || status?.rootActivating == true
    val ready = socketMode || status?.activated == true || status?.rootActivated == true
    var sawNotReady by remember { mutableStateOf(false) }
    var autoConfirmed by remember { mutableStateOf(false) }
    LaunchedEffect(status, ready, enableOnConfirm) {
        if (status == null) return@LaunchedEffect
        if (!ready) {
            sawNotReady = true
        } else if (enableOnConfirm && sawNotReady && !autoConfirmed) {
            autoConfirmed = true
            onEnable()
            onDismiss()
        }
    }
    var customActionError by remember { mutableStateOf<String?>(null) }
    var customBusy by remember { mutableStateOf(false) }
    LaunchedEffect(step, status?.wifiConnected, status?.paired, status?.wirelessEnabled, ready) {
        if (!IgareckRuntime.isAdbNfqwsSupported) return@LaunchedEffect
        val current = status ?: return@LaunchedEffect
        if (ready || current.activationBusy || current.searching || current.activationFailed || !current.wifiConnected) return@LaunchedEffect
        val needsPairingSearch = step == SetupStep.CODE && current.pairingPort == 0
        val needsConnectSearch = (step == SetupStep.WIFI || step == SetupStep.PORT) &&
            current.paired && current.connectPort == 0 && current.wirelessEnabled != 0
        if ((needsPairingSearch || needsConnectSearch) && autoSearchStartedForStep != step) {
            autoSearchStartedForStep = step
            request(ActivationAction.SEARCH)
        }
    }
    fun moveTo(next: SetupStep) {
        step = next
        code = ""
        port = ""
        copied = false
        actionFailed = false
        autoSearchStartedForStep = null
    }

    ToolDialog(onDismiss, maxWidth = 420.dp, dismissOnClickOutside = false) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).testTag("igareckSetupDialog"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val headerAccent = if (ready) colors.accentEmerald else colors.accentCyan
                val headerIcon = when {
                    ready -> Icons.Default.CheckCircle
                    step == SetupStep.USB -> Icons.Default.Usb
                    step == SetupStep.CODE || step == SetupStep.PORT -> Icons.Default.Security
                    else -> Icons.Default.Wifi
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .liquidGlass(cornerRadius = 11, accentBorder = headerAccent.copy(alpha = 0.55f), innerSheen = true),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(headerIcon, contentDescription = null, tint = headerAccent, modifier = Modifier.size(19.dp))
                }
                Text(
                    text = if (enableOnConfirm) strings.localized("Включить Anti-DPI", "Turn on Anti-DPI") else "Anti-DPI",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                SplateIconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, contentDescription = strings.localized("Закрыть", "Close"), tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                }
            }
            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.45f))
            val pairedStatus = status
            if (!socketMode && pairedStatus?.paired == true && pairedStatus.adbTapCompatible &&
                !pairedStatus.rootActivated && IgareckRuntime.isAdbNfqwsSupported) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(strings.localized("Автозапуск в доверенной сети", "Auto-start on trusted Wi-Fi"),
                            color = colors.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(strings.localized(
                            "После перезагрузки Anti-DPI подхватится, когда Android разрешит отладку по Wi-Fi. VPN запускается отдельно.",
                            "After a reboot, Anti-DPI reconnects when Android allows wireless debugging. VPN startup is separate."),
                            color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    SplateSwitch(checked = pairedStatus.restoreOnWifi, onCheckedChange = { enabled ->
                        runCatching { IgareckRuntime.setRestoreOnWifi(context, enabled) }
                            .onFailure { actionFailed = true }
                    }, modifier = Modifier.testTag("antiDpiWifiRestore"))
                }
                val needsApproval = pairedStatus.wifiConnected && pairedStatus.wirelessEnabled == 0 &&
                    !pairedStatus.activated && !pairedStatus.running
                val expanded = wifiHelp ?: needsApproval
                SplateTextButton(
                    onClick = { wifiHelp = !expanded },
                    modifier = Modifier.testTag("antiDpiWifiHelp")
                ) {
                    Text(if (expanded) strings.localized("Скрыть подсказку", "Hide help")
                        else strings.localized("Новая сеть или закрыли запрос Android?", "New Wi-Fi or dismissed the prompt?"))
                }
                if (expanded) {
                    Text(strings.localized(
                        "При смене сети Android может отключить отладку без уведомления. Сопряжение с телефоном при этом сохраняется.",
                        "Android may turn off wireless debugging without a notification when Wi-Fi changes. Your pairing normally stays saved."
                    ), color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    Text(strings.localized(
                        "1. Подключитесь к домашней или другой доверенной сети. В публичной сети не разрешайте отладку.\n" +
                            "2. Откройте «Для разработчиков» → «Отладка по Wi-Fi» и включите её. Если закрыли запрос, выключите и снова включите этот переключатель.\n" +
                            "3. Проверьте название сети. Выберите «Разрешить». Отмечайте «Всегда разрешать» только для своей сети. Повторно вводить код обычно не нужно.",
                        "1. Join your home Wi-Fi or another trusted network. Do not authorize debugging on public Wi-Fi.\n" +
                            "2. Open Developer options → Wireless debugging and turn it on. If you dismissed the prompt, turn it off and back on.\n" +
                            "3. Check the network name and tap Allow. Only choose Always allow for your own network. A new pairing code is usually unnecessary."
                    ), color = colors.textPrimary, style = MaterialTheme.typography.bodySmall)
                    SplateOutlinedButton(
                        onClick = { actionFailed = runCatching { openWirelessDebugging(context) }.isFailure },
                        modifier = Modifier.fillMaxWidth().testTag("antiDpiWifiHelpSettings")
                    ) { Text(strings.localized("Настройки отладки Android", "Android debugging settings")) }
                }
            }
            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accentCyan,
                unfocusedBorderColor = colors.borderSubtle,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary
            )
            when {
                ready -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 14, accentBorder = colors.accentEmerald.copy(alpha = 0.5f), borderAlpha = 0.5f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = when {
                                socketMode && status?.socketRunning != true -> strings.localized(
                                    "Модуль готов. Он запустится вместе с VPN без отладки по Wi-Fi.",
                                    "Ready. The module will start with the VPN without wireless debugging.")
                                else -> strings.localized("Модуль подключён", "Module connected")
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accentEmerald
                        )
                    }
                    SplateButton(onClick = {
                        if (enableOnConfirm) onEnable()
                        onDismiss()
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (enableOnConfirm) strings.localized("Включить", "Turn on") else strings.localized("Готово", "Done"))
                    }
                    if (onDisable != null) {
                        SplateOutlinedButton(onClick = { onDisable(); onDismiss() }, modifier = Modifier.fillMaxWidth()) {
                            Text(strings.localized("Выключить Anti-DPI", "Turn off Anti-DPI"))
                        }
                    }
                    if (allowDisconnect && status?.anyRunning == false) {
                        if (status?.rootActivated == true) {
                            SplateOutlinedButton(
                                onClick = {
                                    scope.launch {
                                        customBusy = true
                                        runCatching { IgareckRuntime.rootShutdown(context) }
                                        customBusy = false
                                    }
                                },
                                enabled = !busy && !customBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(strings.localized("Отключить Root-модуль", "Disconnect Root module"))
                            }
                        }
                        if (status?.activated == true) {
                            SplateOutlinedButton(
                                onClick = { request(ActivationAction.RELEASE) },
                                enabled = !busy && !customBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(strings.localized("Отключить ADB-модуль", "Disconnect ADB module"))
                            }
                        }
                    }
                }
                !IgareckRuntime.isAdbNfqwsSupported -> {
                    // Android 8-10 (API 26-29): Wireless ADB pairing is unavailable; offer Root (su + nfqws2) and Zero-Root Socket mode.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 14, innerSheen = false, borderAlpha = 0.45f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            strings.localized(
                                "Android 8–10: Root (nfqws2) или Сокетный режим",
                                "Android 8–10: Root (nfqws2) or Zero-Root Socket"
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Text(
                            strings.localized(
                                "Беспроводная отладка ADB появилась только в Android 11. На Android 8–10 доступен полный nfqws2 при наличии Root (su) либо встроенный сокетный Anti-DPI без Root и ADB.",
                                "Wireless ADB pairing requires Android 11+. On Android 8–10 you can use full nfqws2 via Root (su) or the built-in Zero-Root socket Anti-DPI."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    if (IgareckRuntime.isRootNfqwsSupported) {
                        SplateButton(
                            onClick = {
                                scope.launch {
                                    customBusy = true
                                    customActionError = null
                                    runCatching { IgareckRuntime.rootActivate(context) }
                                        .onSuccess {
                                            if (enableOnConfirm) onEnable()
                                            onDismiss()
                                        }
                                        .onFailure { customActionError = it.message ?: it.javaClass.simpleName }
                                    customBusy = false
                                }
                            },
                            enabled = !busy && !customBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (customBusy) strings.localized("Подключение Root…", "Connecting Root…")
                                else strings.localized("Подключить через Root (su)", "Connect via Root (su)")
                            )
                        }
                    }
                    SplateOutlinedButton(
                        onClick = {
                            if (enableOnConfirm) onEnable()
                            onDismiss()
                        },
                        enabled = !customBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(strings.localized("Использовать сокетный режим (без Root)", "Use Zero-Root socket mode"))
                    }
                    customActionError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = colors.accentCrimson)
                    }
                }
                step == SetupStep.USB -> {
                    val awaitingUsb = status?.awaitingUsb == true
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 14, innerSheen = false, borderAlpha = 0.45f)
                            .padding(14.dp)
                    ) {
                        Text(
                            if (awaitingUsb) strings.localized("Выполните команду ADB на компьютере.", "Run the ADB command on your computer.")
                            else strings.localized("Подключите телефон кабелем и включите отладку по USB.", "Connect your phone and enable USB debugging."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                    }
                    SplateButton(
                        onClick = {
                            if (awaitingUsb) {
                                val command = "adb shell \"content read --uri content://${context.packageName}.usb/start | sh\""
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(ClipData.newPlainText("ADB", command))
                                copied = clipboard != null
                            } else {
                                request(ActivationAction.USB)
                            }
                        },
                        enabled = status != null && (!busy || awaitingUsb),
                        modifier = Modifier.fillMaxWidth().testTag("igareckUsbAction")
                    ) {
                        Text(when {
                            awaitingUsb && copied -> strings.localized("Команда скопирована", "Command copied")
                            awaitingUsb -> strings.localized("Скопировать команду", "Copy command")
                            busy -> strings.localized("Подключаем…", "Connecting…")
                            else -> strings.localized("Начать USB-запуск", "Start USB setup")
                        })
                    }
                }
                step == SetupStep.PORT -> {
                    val discoveredPort = status?.connectPort?.takeIf { it in 1024..65535 }
                    LaunchedEffect(step, discoveredPort) {
                        if (discoveredPort != null &&
                            (port.isBlank() || port == status?.configuredConnectPort?.toString())
                        ) {
                            port = discoveredPort.toString()
                        }
                    }
                    val parsedPort = wirelessDebuggingConnectionPort(port)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                cornerRadius = 14,
                                innerSheen = false,
                                accentBorder = colors.accentAmber.copy(alpha = 0.55f),
                                borderAlpha = 0.5f
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            strings.localized(
                                "Важно: не открывайте «Подключение с помощью кода»",
                                "Important: do not open 'Pair device with pairing code'"
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accentAmber
                        )
                        Text(
                            strings.localized(
                                "Закройте окно с 6-значным кодом. На главном экране «Отладка по Wi-Fi» найдите строку «IP-адрес и порт». Введите порт или вставьте адрес целиком.",
                                "Close the 6-digit code dialog. On the main Wireless debugging screen, find 'IP address & Port'. Enter the port or paste the full address."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary
                        )
                    }
                    if (discoveredPort != null) {
                        Text(
                            strings.localized(
                                "Порт подключения найден автоматически: %d",
                                "Connection port discovered automatically: %d"
                            ).format(discoveredPort),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.accentEmerald
                        )
                    }
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.take(80) },
                        label = { Text(strings.localized("Порт подключения (1024–65535)", "Connection port (1024–65535)")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors,
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("igareckConnectPortInput")
                    )
                    SplateButton(
                        onClick = {
                            if (request(ActivationAction.RECONNECT, port = parsedPort)) {
                                focusManager.clearFocus()
                            }
                        },
                        enabled = !busy && status?.wifiConnected == true && parsedPort != 0,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (busy) strings.localized("Подключаем…", "Connecting…") else strings.localized("Подключить по порту", "Connect with port"))
                    }
                    SplateOutlinedButton(
                        onClick = { actionFailed = runCatching { openWirelessDebugging(context) }.isFailure },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(strings.localized("Открыть «Отладка по Wi-Fi»", "Open Wireless debugging"))
                    }
                    if (status?.paired == true) {
                        SplateOutlinedButton(
                            onClick = {
                                if (request(ActivationAction.RESET_PAIRING)) {
                                    moveTo(SetupStep.WIFI)
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("igareckResetPairing")
                        ) {
                            Text(strings.localized("Сбросить сопряжение", "Reset pairing"), color = colors.accentCrimson)
                        }
                    }
                }
                step == SetupStep.CODE -> {
                    val discoveredPort = status?.pairingPort?.takeIf { it in 1024..65535 }
                    val parsedPort = discoveredPort ?: port.toIntOrNull() ?: 0
                    Text(
                        strings.localized("Введите данные из окна «Сопряжение с помощью кода» Android. Не закрывайте его до завершения.", "Enter the details from Android's 'Pair device with pairing code' dialog. Keep it open until pairing completes."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                    if (discoveredPort != null) {
                        Text(
                            strings.localized("Порт сопряжения найден автоматически: %d", "Pairing port discovered automatically: %d").format(discoveredPort),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.accentEmerald
                        )
                    }
                    OutlinedTextField(code, { code = it.filter { digit -> digit in '0'..'9' }.take(6) },
                        label = { Text(strings.localized("Код из 6 цифр", "6-digit code")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(14.dp), colors = fieldColors,
                        singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    if (discoveredPort == null) {
                        OutlinedTextField(port, { port = it.filter { digit -> digit in '0'..'9' }.take(5) },
                            label = { Text(strings.localized("Порт сопряжения", "Pairing port")) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(14.dp), colors = fieldColors,
                            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    }
                    SplateButton(
                        onClick = {
                            if (request(ActivationAction.PAIR, code, parsedPort)) {
                                focusManager.clearFocus()
                            }
                        },
                        enabled = !busy && code.length == 6 && parsedPort in 1024..65535,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (busy) strings.localized("Подключаем…", "Connecting…") else strings.localized("Подключить", "Connect"))
                    }
                }
                else -> {
                    val paired = status?.paired == true
                    val pairingRequired = status?.pairingRequired == true
                    val wifiConnected = status?.wifiConnected == true
                    val wirelessEnabled = status?.wirelessEnabled ?: -1
                    val discoveredConnectPort = status?.connectPort?.takeIf { it in 1024..65535 }
                    val networkDenied = status?.networkPermission == false
                    val noWifi = status != null && !wifiConnected
                    val discoveryDenied = paired && wifiConnected && wirelessEnabled != 0 &&
                        status?.adbLocalNetworkDenied == true && discoveredConnectPort == null
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                cornerRadius = 14,
                                innerSheen = false,
                                accentBorder = if (noWifi) colors.accentAmber.copy(alpha = 0.5f) else null,
                                borderAlpha = 0.45f
                            )
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = when {
                                networkDenied -> strings.localized(
                                    "Нет доступа к сети. На GrapheneOS откройте разрешения SplateVPN и включите «Сеть». Это разрешение нужно и для связи с модулем на телефоне.",
                                    "Network access is denied. On GrapheneOS, allow Network in SplateVPN permissions. The local module needs it too."
                                )
                                noWifi -> strings.localized(
                                    "Подключитесь к Wi-Fi. Без активной Wi-Fi-сети отладка Android не выдаёт адрес («IP-адрес и порт: Недоступно»). Без Wi-Fi используйте запуск через USB.",
                                    "Connect to Wi-Fi. Without an active Wi-Fi network, Android wireless debugging shows 'IP address & Port: Unavailable'. Without Wi-Fi, use USB."
                                )
                                pairingRequired -> strings.localized(
                                    "Android отклонил сопряжение. Фоновые попытки приостановлены. Введите новый код или подтвердите подключение вручную по текущему порту отладки.",
                                    "Android rejected the pairing. Background retries are paused. Pair with a new code or confirm the current debugging port manually."
                                )
                                paired && wirelessEnabled == 0 && status?.wirelessCanEnable == true -> strings.localized(
                                    "Сопряжение сохранено. При подключении Android может запросить подтверждение для этой сети.",
                                    "Pairing is saved. Android may ask you to approve this network when connecting."
                                )
                                paired && wirelessEnabled == 1 -> strings.localized(
                                    "Сопряжение сохранено, беспроводная отладка включена. Нажмите «Подключить по Wi-Fi».",
                                    "Pairing is saved and wireless debugging is on. Tap 'Connect over Wi-Fi'."
                                )
                                paired && wirelessEnabled == 0 -> strings.localized(
                                    "Сопряжение сохранено, но беспроводная отладка сейчас выключена. Включите её в настройках Android.",
                                    "Pairing is saved, but wireless debugging is currently off. Turn it on in Android settings."
                                )
                                paired -> strings.localized(
                                    "Убедитесь, что беспроводная отладка включена и строка «IP-адрес и порт» активна, затем нажмите «Подключить по Wi-Fi».",
                                    "Make sure wireless debugging is on and 'IP address & Port' is active, then tap 'Connect over Wi-Fi'."
                                )
                                else -> strings.localized(
                                    "В настройках Android включите беспроводную отладку и откройте сопряжение по коду.",
                                    "Turn on wireless debugging in Android, then choose pairing by code."
                                )
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                        if (discoveryDenied) {
                            Text(
                                strings.localized(
                                    "Android ограничил поиск порта в локальной сети. Проверьте разрешение «Локальная сеть» в настройках приложения.",
                                    "Android denied local network discovery. Check the Local network permission in the app settings."
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.accentAmber
                            )
                        } else if (!noWifi && paired && wirelessEnabled != 0 && (wirelessEnabled == 1 || discoveredConnectPort != null)) {
                            Text(
                                text = if (discoveredConnectPort != null) {
                                    strings.localized("Обнаружен порт ADB: %d", "ADB port discovered: %d").format(discoveredConnectPort)
                                } else {
                                    strings.localized(
                                        "Если в настройках Android указано «IP-адрес и порт: Недоступно», выключите и снова включите «Отладку по Wi-Fi».",
                                        "If Android settings show 'IP address & Port: Unavailable', toggle Wireless debugging off and on."
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (discoveredConnectPort != null) colors.accentEmerald else colors.textSecondary
                            )
                        } else if (!noWifi && !paired && pairingNotificationsAvailable(context)) {
                            Text(
                                strings.localized("Код можно ввести прямо из уведомления.", "You can enter the code right from the notification."),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    if (networkDenied) {
                        SplateButton(onClick = {
                            actionFailed = runCatching { openNetworkPermissionSettings(context) }.isFailure
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(strings.localized("Разрешения SplateVPN", "SplateVPN permissions"))
                        }
                    } else if (noWifi) {
                        SplateButton(
                            onClick = { actionFailed = runCatching { openWifiSettings(context) }.isFailure },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(strings.localized("Открыть настройки Wi-Fi", "Open Wi-Fi settings"))
                        }
                    } else {
                        SplateButton(
                            onClick = {
                                if (paired) request(ActivationAction.RECONNECT) else startPairing()
                            },
                            enabled = status != null && !busy && !pickingAdbDevice && (!paired || wirelessEnabled != 0 || status?.wirelessCanEnable == true),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                when {
                                    busy -> strings.localized("Подключаем…", "Connecting…")
                                    paired -> strings.localized("Подключить по Wi-Fi", "Connect over Wi-Fi")
                                    pairingRequired -> strings.localized("Восстановить сопряжение", "Pair again")
                                    else -> strings.localized("Открыть настройки Android", "Open Android settings")
                                }
                            )
                        }
                    }
                    if (discoveryDenied) {
                        if (status?.adbPickerAvailable == true) {
                            SplateOutlinedButton(
                                onClick = ::pickAdbDevice,
                                enabled = !busy && !pickingAdbDevice,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(strings.localized("Выбрать этот телефон в Android", "Choose this phone in Android"))
                            }
                        }
                        SplateOutlinedButton(
                            onClick = {
                                actionFailed = runCatching {
                                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)))
                                }.isFailure
                            },
                            enabled = !pickingAdbDevice,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(strings.localized("Разрешения SplateVPN", "SplateVPN permissions"))
                        }
                        if (pickerFailed) {
                            Text(
                                strings.localized("Порт не получен. Его можно указать вручную.", "No port was selected. You can enter it manually."),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    if (paired || pairingRequired || noWifi) {
                        SplateOutlinedButton(
                            onClick = { actionFailed = runCatching { openWirelessDebugging(context) }.isFailure },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(strings.localized("Настройки беспроводной отладки", "Wireless debugging settings"))
                        }
                    }
                    if ((paired || pairingRequired) && !noWifi) {
                        SplateOutlinedButton(
                            onClick = {
                                val prefill = (status?.connectPort?.takeIf { it in 1024..65535 }
                                    ?: status?.configuredConnectPort?.takeIf { it in 1024..65535 })?.toString().orEmpty()
                                moveTo(SetupStep.PORT)
                                port = prefill
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("igareckPortSetup")
                        ) {
                            Text(strings.localized("Указать порт подключения вручную", "Enter connection port manually"))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SplateOutlinedButton(
                            onClick = { moveTo(SetupStep.CODE) },
                            enabled = !busy && !noWifi,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (paired) strings.localized("Новый код", "New code") else strings.localized("Ввести код", "Enter code"))
                        }
                        SplateOutlinedButton(
                            onClick = { moveTo(SetupStep.USB) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("igareckUsbSetup")
                        ) {
                            Text(strings.localized("Через USB", "Use USB"))
                        }
                    }
                    if (IgareckRuntime.isRootNfqwsSupported && status?.rootSuPresent == true) {
                        SplateButton(
                            onClick = {
                                scope.launch {
                                    customBusy = true
                                    customActionError = null
                                    runCatching { IgareckRuntime.rootActivate(context) }
                                        .onSuccess {
                                            if (enableOnConfirm) onEnable()
                                            onDismiss()
                                        }
                                        .onFailure { customActionError = it.message ?: it.javaClass.simpleName }
                                    customBusy = false
                                }
                            },
                            enabled = !busy && !customBusy,
                            modifier = Modifier.fillMaxWidth().testTag("igareckRootActivate")
                        ) {
                            Text(
                                if (customBusy) strings.localized("Запуск Root (su)…", "Starting Root (su)…")
                                else strings.localized("Подключить через Root (su) — без ADB", "Connect via Root (su) — no ADB")
                            )
                        }
                    }
                    if (IgareckRuntime.isTelevision(context) &&
                        IgareckRuntime.isAdbNfqwsSupported &&
                        status?.hasPhysicalEth != true
                    ) {
                        SplateOutlinedButton(
                            onClick = {
                                scope.launch {
                                    customBusy = true
                                    customActionError = null
                                    runCatching { IgareckRuntime.activatePlainAdb(context, 5555) }
                                        .onSuccess {
                                            if (enableOnConfirm) onEnable()
                                            onDismiss()
                                        }
                                        .onFailure { customActionError = it.message ?: it.javaClass.simpleName }
                                    customBusy = false
                                }
                            },
                            enabled = !busy && !customBusy,
                            modifier = Modifier.fillMaxWidth().testTag("igareckPlainAdb5555")
                        ) {
                            Text(strings.localized("Подключить локальный ADB:5555 (Android TV)", "Connect local ADB:5555 (Android TV)"))
                        }
                    }
                    customActionError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = colors.accentCrimson)
                    }
                    if (paired || pairingRequired) {
                        SplateOutlinedButton(
                            onClick = { request(ActivationAction.RESET_PAIRING) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("igareckResetPairingWifi")
                        ) {
                            Text(strings.localized("Сбросить сопряжение", "Reset pairing"), color = colors.accentCrimson)
                        }
                    }
                }
            }
            if (!busy && (actionFailed || (status?.activationFailed == true &&
                    (step != SetupStep.WIFI || status?.pairingRequired != true)))) {
                Text(
                    text = localizeActivationFailure(status, strings is com.danieldk.splatevpn.ui.theme.RussianAppStrings),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.accentCrimson
                )
            }
            if (!ready) {
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.35f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (busy) {
                        SplateOutlinedButton(onClick = {
                            if (request(ActivationAction.CANCEL)) onDismiss()
                        }) { Text(strings.cancel) }
                    } else if (step != SetupStep.WIFI) {
                        SplateOutlinedButton(onClick = {
                            if (status?.searching == true) request(ActivationAction.CANCEL)
                            moveTo(SetupStep.WIFI)
                        }) { Text(strings.localized("Назад", "Back")) }
                    } else if (status?.searching == true) {
                        SplateOutlinedButton(onClick = {
                            if (request(ActivationAction.CANCEL)) onDismiss()
                        }) { Text(strings.cancel) }
                    } else {
                        SplateOutlinedButton(onClick = onDismiss) { Text(strings.localized("Закрыть", "Close")) }
                    }
                }
            }
        }
    }
}

private fun pairingNotificationsAvailable(context: Context): Boolean {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
    val channel = context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel("adb_activation_pairing_v2")
    return channel?.importance != NotificationManager.IMPORTANCE_NONE
}

private fun localizeActivationFailure(status: IgareckRuntime.Status?, isRu: Boolean): String {
    val detail = status?.activationDetail.orEmpty()
    return when {
        status != null && !status.wifiConnected -> if (isRu) {
            "Нет активного подключения к Wi-Fi. Подключитесь к Wi-Fi или используйте USB."
        } else {
            "No active Wi-Fi connection. Connect to Wi-Fi or use USB."
        }
        status?.wirelessEnabled == 0 -> if (isRu) {
            "Отладка по Wi-Fi в Android выключена. Включите её и повторите попытку."
        } else {
            "Wireless debugging is turned off in Android. Enable it and try again."
        }
        detail.contains("Не удалось подключиться к порту", ignoreCase = true) -> if (isRu) {
            detail
        } else {
            "Could not connect to the entered port. Enter the current connection port from Wireless debugging or pair with a new code."
        }
        detail.contains("TLS-порт ADB", ignoreCase = true) || detail.contains("IP-адрес и порт", ignoreCase = true) -> if (isRu) {
            "Порт отладки не найден. Укажите его вручную из строки «IP-адрес и порт». Если Android показывает «Недоступно», выключите и снова включите отладку по Wi-Fi."
        } else {
            "Could not discover the port. Enter it manually from 'IP address & Port'. If Android shows 'Unavailable', turn Wireless debugging off and on."
        }
        detail.contains("код", ignoreCase = true) -> if (isRu) {
            "Не удалось выполнить сопряжение. Откройте «Сопряжение с помощью кода» в Android и введите свежий 6-значный код."
        } else {
            "Pairing failed. Open 'Pair device with pairing code' in Android and enter a fresh 6-digit code."
        }
        detail.isNotBlank() && isRu -> detail
        isRu -> "Подключение не удалось. Повторите попытку."
        else -> "Connection failed. Try again."
    }
}

internal fun wirelessDebuggingConnectionPort(input: String): Int {
    val value = input.trim()
    val separator = value.lastIndexOf(':')
    if (separator != -1) {
        val address = value.substring(0, separator)
        val host = address.removeSurrounding("[", "]")
        val numeric = if (Build.VERSION.SDK_INT >= 29) {
            InetAddresses.isNumericAddress(host)
        } else {
            host.matches(Regex("^(?:[0-9]{1,3}\\.){3}[0-9]{1,3}$")) || host.contains(':')
        }
        if (!numeric) return 0
        if (host.contains(':') && address == host) return 0
    }
    val port = value.substring(separator + 1)
    if (port.isEmpty() || port.length > 5 || port.any { it !in '0'..'9' }) return 0
    return port.toInt().takeIf { it in 1024..65535 } ?: 0
}

internal fun openNetworkPermissionSettings(context: Context) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)))
}

internal fun openWifiSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

internal fun openWirelessDebugging(context: Context) {
    try {
        context.startActivity(Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS"))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    }
}
