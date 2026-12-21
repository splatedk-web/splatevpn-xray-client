package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton

import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material3.*
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.*
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.theme.*

@Composable
internal fun DiagnosticReportPreview(report: String, onDismiss: () -> Unit) {
    val tv = LocalTvControls.current
    val initial = rememberTvInitialFocus(tv)
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        .bufferedWriter(Charsets.UTF_8).use { it.write(report) }
                }.isSuccess
            }
            Toast.makeText(context, if (saved) strings.localized("Отчёт сохранён", "Report saved")
                else strings.localized("Не удалось сохранить файл", "Could not save file"), Toast.LENGTH_SHORT).show()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            SplateDialogHeader(
                title = strings.localized("Проверка отчёта", "Review diagnostic report"),
                subtitle = strings.localized("Ссылки, ключи, IP и имена серверов скрыты", "Links, keys, IPs and server names hidden"),
                icon = Icons.Default.Summarize,
                accent = colors.accentCyan
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = strings.localized("Проверьте текст перед отправкой.", "Review the text before sharing."),
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                TextButton(modifier = initial.testTag("reportSave"), onClick = {
                    runCatching { save.launch("SplateVPN-diagnostics.txt") }.onFailure {
                        Toast.makeText(context, strings.localized("Нет приложения для сохранения. Скопируйте отчёт.",
                            "No file picker. Copy the report instead."), Toast.LENGTH_LONG).show()
                    }
                }) {
                    Text(strings.localized("Сохранить в файл", "Save to file"))
                }
                SplateDialogInsetCard(
                    modifier = Modifier.weight(1f, fill = false),
                    accentBorder = colors.borderMedium,
                    borderAlpha = 0.55f
                ) {
                    SelectionContainer(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .testTag("reportBody")
                            .reportScroll()
                    ) {
                        Text(
                            text = report,
                            fontSize = 10.5.sp,
                            lineHeight = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.textPrimary,
                            softWrap = tv
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("SplateVPN diagnostic", report))
                onDismiss()
            }) { Text(strings.localized("Копировать", "Copy")) }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onDismiss) { Text(strings.localized("Закрыть", "Close")) }
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    context.startActivity(Intent.createChooser(intent, "SplateVPN diagnostic"))
                }) { Text(strings.localized("Поделиться", "Share")) }
            }
        },
        containerColor = colors.surface
    )
}

@Composable
internal fun Modifier.reportScroll(): Modifier {
    val vertical = rememberScrollState()
    if (!LocalTvControls.current) return verticalScroll(vertical).horizontalScroll(rememberScrollState())
    val scope = rememberCoroutineScope()
    return tvFocusOutline().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val direction = when (event.key) {
            Key.DirectionDown -> if (vertical.canScrollForward) 1 else 0
            Key.DirectionUp -> if (vertical.canScrollBackward) -1 else 0
            else -> 0
        }
        if (direction == 0) return@onPreviewKeyEvent false
        scope.launch { vertical.scrollBy(direction * (vertical.viewportSize * 0.6f).coerceAtLeast(1f)) }
        true
    }.focusable().verticalScroll(vertical)
}
