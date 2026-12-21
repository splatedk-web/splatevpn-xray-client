package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.danieldk.splatevpn.data.DiagnosticRedactor
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckTransport
import com.danieldk.splatevpn.data.TvAdbDiagnostics
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.DiagnosticReportPreview
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.components.rememberTvInitialFocus
import com.danieldk.splatevpn.ui.components.reportScroll
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun HybridBypassEngine.tvName(s: AppStrings) = when (this) {
    HybridBypassEngine.AUTO -> s.localized("Авто", "Auto")
    HybridBypassEngine.SOCKET_ZERO_ROOT -> s.localized("Без Root", "Zero-Root")
    HybridBypassEngine.ADB_NFQWS2 -> "ADB"
    HybridBypassEngine.ROOT_NFQWS2 -> "Root"
}

internal fun HybridBypassEngine.tvExplanation(s: AppStrings) = when (this) {
    HybridBypassEngine.AUTO -> s.localized(
        "Использует уже активированный Root, затем совместимый активированный ADB. Иначе работает без Root.",
        "Uses an activated Root module first, then an activated compatible ADB module. Otherwise uses Zero-Root.")
    HybridBypassEngine.SOCKET_ZERO_ROOT -> s.localized(
        "Начните с него. Не требует разрешений отладки. Обрабатывает соединения, которые Splate направляет через локальный прокси.",
        "Start here. No debugging permission required. Handles connections Splate routes through its local proxy.")
    HybridBypassEngine.ADB_NFQWS2 -> s.localized(
        "Для совместимых ТВ с Android 11+. Подтвердите запрос SplateVPN на телевизоре. Разрешение другого приложения не подходит.",
        "For compatible TVs on Android 11+. Approve SplateVPN on the TV. Authorization for another app is separate.")
    HybridBypassEngine.ROOT_NFQWS2 -> s.localized(
        "Требует доступа su. Подходит для ТВ с Root, в том числе при несовместимости ADB с Ethernet.",
        "Requires su access. Works on rooted TVs, including when Ethernet rules out ADB mode.")
}

// Select from known states. Never interpolate exception messages, activation details, addresses or commands.
internal fun TvAdbDiagnostics.report(s: AppStrings): String = with(s) {
    val none = localized("Нет данных", "Unknown")
    fun flag(value: Boolean) = if (value) localized("Да", "Yes") else localized("Нет", "No")
    val network = when (transport) {
        IgareckTransport.WIFI -> "Wi-Fi"
        IgareckTransport.ETHERNET -> "Ethernet"
        IgareckTransport.CELLULAR -> localized("Мобильная сеть", "Mobile")
        null -> localized("Сеть не определена", "Network unknown")
    }
    val compatible = when {
        !supported -> localized("Нет поддержки ОС или процессора", "Unsupported OS or CPU")
        status.hasPhysicalEth -> localized("Мешает интерфейс Ethernet", "Ethernet interface conflict")
        else -> flag(status.adbTapCompatible)
    }
    val result = when (lastResult) {
        "ready" -> localized("Модуль запущен", "Module started")
        "cancelled" -> localized("Отменено", "Cancelled")
        "connecting" -> localized("Ошибка подключения", "Connection failed")
        "handshake" -> localized("Нет ответа ADB", "ADB handshake failed")
        "authorization" -> localized("Разрешение не получено", "Permission not granted")
        "starting" -> localized("Ошибка запуска модуля", "Module startup failed")
        else -> none
    }
    val authorization = when {
        status.plainAdbStage == "authorization" -> localized("Ждём подтверждения на ТВ", "Waiting for approval on TV")
        status.activated || status.plainAdbStage == "starting" -> localized("Подтверждено", "Authorized")
        lastResult == "authorization" -> localized("Не подтверждено", "Not approved")
        else -> none
    }
    val success = if (lastSuccessMs > 0) SimpleDateFormat("yyyy-MM-dd HH:mm Z", Locale.US)
        .format(Date(lastSuccessMs)) else none
    val failure = when {
        status.adbLocalNetworkDenied -> localized("Нет доступа к локальной сети", "Local network access denied")
        status.startFailure.isNotBlank() -> localized("Не запущена стратегия", "Strategy failed to start")
        status.failure.isNotBlank() -> localized("Сбой процесса ADB", "ADB process failure")
        status.activationFailed -> localized("Ошибка активации", "Activation failed")
        else -> "—"
    }
    DiagnosticRedactor.redact(buildString {
        appendLine("SplateVPN · Android TV · ADB")
        appendLine(model.take(80).replace('\n', ' ') + " · Android $android · $abi")
        fun row(ru: String, en: String, value: String) = appendLine(localized(ru, en) + " — " + value)
        row("Сеть", "Network", network)
        row("Выбрано", "Selected", preferred.tvName(s) + " · Anti-DPI " + flag(enabled))
        row("Работает", "Running", status.activeEngine?.tvName(s) ?: "—")
        row("Совместимость ADB", "ADB compatible", compatible)
        row("Локальный TCP 5555 открыт", "Loopback TCP 5555 open", loopbackOpen?.let(::flag) ?: none)
        row("Авторизация SplateVPN", "SplateVPN authorization", authorization)
        row("Модуль ADB активирован", "ADB module activated", flag(status.activated))
        row("Процесс ADB работает", "ADB process running", flag(status.running))
        row("Последняя попытка локального ADB", "Last local ADB attempt", result)
        row("Последний успешный запуск через ADB TCP", "Last local ADB startup", success)
        row("Ошибка ADB", "ADB error", failure)
    })
}

@Composable
internal fun TvAntiDpiDetails(viewModel: MainViewModel, diagnostics: Boolean, onDismiss: () -> Unit) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    var snapshot by remember { mutableStateOf<TvAdbDiagnostics?>(null) }
    var loading by remember { mutableStateOf(diagnostics) }
    var request by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf(false) }
    LaunchedEffect(diagnostics, request) {
        if (diagnostics) {
            loading = true
            snapshot = try { viewModel.readTvAdbDiagnostics() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
            loading = false
        }
    }
    val report = remember(snapshot, strings) { snapshot?.report(strings) }
    if (preview && report != null) {
        DiagnosticReportPreview(report) { preview = false }
        return
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(0.85f).fillMaxHeight(0.91f).liquidGlass(cornerRadius = 20)
            .padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (diagnostics) strings.localized("Диагностика ADB", "ADB diagnostics")
                else strings.localized("Какой режим выбрать?", "Which mode should I use?"),
                color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            Column(Modifier.weight(1f).fillMaxWidth().testTag("tvAntiDpiDetails").reportScroll(),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (diagnostics) {
                    Text(when {
                        loading -> strings.localized("Проверка…", "Checking…")
                        report != null -> report
                        else -> strings.localized("Не удалось прочитать статус. Повторите проверку.", "Status unavailable. Try again.")
                    }, color = colors.textPrimary, fontSize = 15.sp, lineHeight = 21.sp)
                    Text(strings.localized("Проверяется только локальный порт. Открытый порт сам по себе не подтверждает авторизацию.",
                        "Only the loopback port is checked. An open port alone does not confirm authorization."),
                        color = colors.textSecondary, fontSize = 14.sp)
                } else {
                    listOf(HybridBypassEngine.SOCKET_ZERO_ROOT, HybridBypassEngine.AUTO,
                        HybridBypassEngine.ADB_NFQWS2, HybridBypassEngine.ROOT_NFQWS2).forEach { engine ->
                        Text(engine.tvName(strings), color = colors.accentCyan, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(engine.tvExplanation(strings), color = colors.textPrimary, fontSize = 15.sp)
                    }
                    Text(strings.localized("При ручном выборе режим сохраняется. После перезагрузки ADB может потребовать повторного подтверждения.",
                        "Manual choices are preserved. After reboot, ADB may need approval again."),
                        color = colors.textSecondary, fontSize = 14.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (diagnostics) {
                    TvActionButton(strings.localized("Проверить снова", "Refresh"), { request++ },
                        Modifier.weight(1f), enabled = !loading, tag = "tvAdbRefresh")
                    TvActionButton(strings.localized("Экспорт отчёта", "Export report"), { preview = true },
                        Modifier.weight(1f), enabled = !loading && report != null, tag = "tvAdbExport")
                }
                TvActionButton(strings.localized("Закрыть", "Close"), onDismiss,
                    Modifier.weight(1f).then(rememberTvInitialFocus()), tag = "tvAntiDpiDetailsClose")
            }
        }
    }
}
