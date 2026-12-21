package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DiagnosticsEventLogCard(
    viewModel: MainViewModel,
    onOpenLogs: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val logs by viewModel.logsFlow.collectAsState()
    val persistedErrors by viewModel.persistedErrorsFlow.collectAsState()
    val scope = rememberCoroutineScope()

    val errorsCount = remember(logs) { logs.count { it.level.equals("ERROR", ignoreCase = true) } }
    val warningsCount = remember(logs) { logs.count { it.level.equals("WARN", ignoreCase = true) } }

    var reportPreview by remember { mutableStateOf<String?>(null) }
    var reportLoading by remember { mutableStateOf(false) }

    reportPreview?.let { report ->
        DiagnosticReportPreview(report) { reportPreview = null }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp)
            .testTag("diagnostics_event_log_card"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.Default.Terminal,
            title = strings.logsDialogTitle,
            subtitle = strings.diagnosticsDesc
        )

        val archivePart = if (persistedErrors.isNotEmpty()) {
            " · " + strings.localized("архив: ${persistedErrors.size}", "archive: ${persistedErrors.size}")
        } else ""
        Text(
            text = strings.localized(
                "Записей: ${logs.size} · предупр.: $warningsCount · ошибок: $errorsCount$archivePart",
                "Entries: ${logs.size} · warn: $warningsCount · err: $errorsCount$archivePart"
            ),
            color = if (errorsCount > 0) colors.accentCrimson else colors.textSecondary,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SplateButton(
                onClick = onOpenLogs,
                modifier = Modifier
                    .weight(1f)
                    .testTag("diagnostics_open_logs")
            ) {
                Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.openLogsButton, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            SplateOutlinedButton(
                enabled = !reportLoading,
                onClick = {
                    reportLoading = true
                    scope.launch {
                        try {
                            reportPreview = withContext(Dispatchers.Default) { viewModel.getDiagnosticReport() }
                        } finally {
                            reportLoading = false
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.localized("Отчёт в файл", "Save report"), fontSize = 12.sp)
            }
        }
    }
}
