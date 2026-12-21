package com.danieldk.splatevpn.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.AnonymousReportStore
import com.danieldk.splatevpn.data.LocalErrorReport
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

@Composable
fun AnonymousReportsCard(store: AnonymousReportStore, onOpenLog: () -> Unit) {
    val enabled by store.enabled.collectAsState()
    val reports by store.reports.collectAsState()
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDisable by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun changeCollection(value: Boolean) {
        busy = true
        scope.launch {
            try { store.setEnabled(value) }
            catch (_: IllegalStateException) {
                Toast.makeText(context, strings.localized("Не удалось сохранить настройку", "Could not save setting"), Toast.LENGTH_SHORT).show()
            } finally { busy = false }
        }
    }
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 20).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(strings.localized("Отчёты об ошибках", "Error reports"), color = colors.textPrimary,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().tvFocusOutline(!busy).toggleable(enabled, enabled = !busy, role = Role.Switch) { value ->
            if (!value && reports.isNotEmpty()) confirmDisable = true else changeCollection(value)
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(strings.localized("Записывать ошибки", "Record errors"), color = colors.textPrimary)
                Text(strings.localized("Последние пять отчётов хранятся на устройстве.",
                    "The five most recent reports stay on this device."),
                    color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
            SplateSwitch(checked = enabled, enabled = !busy, onCheckedChange = null)
        }
        if (enabled && reports.isEmpty()) {
            HorizontalDivider(color = colors.borderSubtle)
            Text(strings.localized("Ошибок пока нет", "No errors recorded yet"), color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium)
        }
        reports.forEach { report ->
            HorizontalDivider(color = colors.borderSubtle)
            val category = reportCategory(report.details.category)
            val type = report.details.exceptions.firstOrNull()?.type?.substringAfterLast('.')
                ?: strings.localized("Ручная отметка", "Manual entry")
            Row(Modifier.fillMaxWidth().tvFocusOutline().clickable { selected = report.id }.heightIn(min = 54.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(type, color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium)
                    Text("$category · ${reportDate(report.savedAt)}", color = colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.textSecondary)
            }
        }
        HorizontalDivider(color = colors.borderSubtle)
        SplateTextButton(onClick = onOpenLog, contentPadding = PaddingValues(horizontal = 0.dp)) {
            Text(strings.localized("Открыть журнал событий", "Open event log"))
        }
    }
    if (confirmDisable) {
        AlertDialog(onDismissRequest = { confirmDisable = false },
            title = { Text(strings.localized("Удалить сохранённые отчёты?", "Delete saved reports?")) },
            text = { Text(strings.localized("Запись новых ошибок тоже отключится.", "Recording new errors will also stop.")) },
            dismissButton = { SplateTextButton(onClick = { confirmDisable = false }) { Text(strings.localized("Отмена", "Cancel")) } },
            confirmButton = { SplateTextButton(onClick = { confirmDisable = false; changeCollection(false) }) {
                Text(strings.localized("Удалить и отключить", "Delete and turn off"))
            } })
    }
    reports.find { it.id == selected }?.let { report ->
        ErrorReportDetails(report, onDismiss = { selected = null }, onDelete = {
            scope.launch { store.delete(report.id); selected = null }
        })
    }
}

private fun reportDate(time: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
private fun reportCategory(category: String): String {
    val strings = LocalAppStrings.current
    return when (category) {
        "QR" -> strings.localized("QR-код", "QR code")
        "TOR" -> "Tor"
        "SETTINGS" -> strings.localized("Настройки", "Settings")
        "TRANSFER" -> strings.localized("Передача данных", "Data transfer")
        "CONNECTION" -> strings.localized("Соединение", "Connection")
        else -> strings.localized("Приложение", "Application")
    }
}

@Composable
internal fun ErrorReportDetails(report: LocalErrorReport, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val context = LocalContext.current
    val data = report.details
    val category = reportCategory(data.category)
    val manual = strings.localized("Ручная отметка без трассировки.", "Manual entry without a stack trace.")
    val noFrames = strings.localized("Строки кода приложения не записаны.", "No application frames were recorded.")
    val trace = remember(data, manual, noFrames) {
        if (data.exceptions.isEmpty()) manual else data.exceptions.joinToString("\n\n") { exception ->
            buildString {
                append(exception.type)
                if (exception.frames.isEmpty()) append("\n").append(noFrames)
                for (frame in exception.frames) {
                    append("\n    ").append(frame.className).append('.').append(frame.method)
                    if (frame.line > 0) append(':').append(frame.line)
                }
            }
        }
    }
    val export = "SplateVPN ${data.appVersion}\n$category\n\n$trace"
    var expanded by rememberSaveable(report.id) { mutableStateOf(false) }
    ToolDialog(onDismiss, maxWidth = 540.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(data.exceptions.firstOrNull()?.type?.substringAfterLast('.') ?: category,
                    style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
                Text("$category · ${reportDate(report.savedAt)}", style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary)
                Text("SplateVPN ${data.appVersion}", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
            SplateIconButton(onClick = onDismiss) { Icon(Icons.Default.Close, strings.close) }
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = colors.borderSubtle)
        val firstFrame = data.exceptions.firstOrNull()?.frames?.firstOrNull()
        Text(if (firstFrame == null) {
            if (data.exceptions.isEmpty()) manual else noFrames
        } else buildString {
            append(firstFrame.className.substringAfterLast('.')).append('.').append(firstFrame.method)
            if (firstFrame.line > 0) append(':').append(firstFrame.line)
        }, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
        if (data.exceptions.isNotEmpty()) {
            SplateTextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) strings.localized("Скрыть трассировку", "Hide stack trace")
                    else strings.localized("Показать трассировку", "Show stack trace"))
            }
            if (expanded) {
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 220.dp)
                    .reportScroll().padding(bottom = 12.dp)) {
                    SelectionContainer {
                        Text(trace, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SplateButton(onClick = {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, export)
            context.startActivity(Intent.createChooser(intent, null))
        }, modifier = Modifier.fillMaxWidth()) { Text(strings.localized("Поделиться отчётом", "Share report")) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SplateTextButton(onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("SplateVPN", export))
            }) { Text(strings.localized("Копировать", "Copy")) }
            SplateTextButton(onClick = onDelete) { Text(strings.localized("Удалить", "Delete"), color = colors.accentCrimson) }
        }
    }
}
