package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danieldk.splatevpn.data.AppPerformance
import com.danieldk.splatevpn.data.Timing
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PerformanceCard() {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val stats = AppPerformance.stats
    var refresh by remember { mutableIntStateOf(0) }
    var sample by remember { mutableStateOf(stats.snapshot()) }
    var memory by remember { mutableStateOf<Long?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(refresh) {
        sample = stats.snapshot()
        memory = withContext(Dispatchers.IO) { android.os.Debug.getPss().takeIf { it > 0 } }
    }
    val ms = strings.localized("мс", "ms")
    fun timing(t: Timing?) = when {
        t == null -> "—"
        t.count == 1L -> "${t.lastMs} $ms"
        else -> "${t.lastMs} $ms · " + strings.localized("ср.", "avg.") + " ${t.averageMs} $ms ×${t.count}"
    }
    Column(
        Modifier.fillMaxWidth().testTag("performance_card").liquidGlass(cornerRadius = 18, innerSheen = true).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SplateCardHeader(Icons.Default.Speed, strings.localized("Производительность", "Performance"),
            strings.localized("Основной процесс · данные хранятся до перезапуска", "Main process · kept until restart"))
        val rows = listOf(
            strings.localized("Холодный запуск", "Cold start") to (sample.coldMs?.let { "$it $ms" } ?: "—"),
            strings.localized("Подключение", "Connection") to timing(sample.connect),
            strings.localized("Восстановление", "Recovery") to timing(sample.recovery),
            strings.localized("Память (PSS)", "Memory (PSS)") to (memory?.let { "%.1f MiB".format(it / 1024.0) } ?: "—"),
            strings.localized("CPU в фоне", "Background CPU") to (sample.cpuPercent?.let {
                "%.2f%% · %.1f ".format(it, sample.backgroundMs / 1000.0) + strings.localized("с", "s")
            } ?: "—"),
            strings.localized("Запросы в фоне", "Background calls") to sample.backgroundCalls.toString(),
            strings.localized("Кадры", "Frames") to sample.frames.toString(),
            strings.localized("Пропущено ≈", "Estimated misses") to sample.missed.toString()
        )
        rows.forEach { (label, value) ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.weight(1f), color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                Text(value, Modifier.weight(1f), color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        if (sample.missingReports > 0) Text(strings.localized("Потеряно отчётов о кадрах", "Missing frame reports") +
            " · ${sample.missingReports}", color = colors.textSecondary)
        Text(strings.localized(
            "Запуск до первого кадра. Подключение и восстановление до первого HTTP-ответа через VPN. CPU в долях одного ядра после 5 с в фоне. Запросы общего клиента OkHttp. Прочерк означает, что замера ещё нет.",
            "Startup to first frame. Connection and recovery to first HTTP success over VPN. CPU relative to one core after 5 s in background. Shared OkHttp calls only. A dash means no sample yet."
        ), style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SplateTextButton(onClick = { stats.reset(); refresh++ }) { Text(strings.localized("Сбросить", "Reset")) }
            SplateTextButton(onClick = { refresh++ }) { Text(strings.localized("Обновить", "Refresh")) }
        }
    }
}
