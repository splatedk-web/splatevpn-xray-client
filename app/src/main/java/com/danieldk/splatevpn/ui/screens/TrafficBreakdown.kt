package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.TrafficDetails
import com.danieldk.splatevpn.data.TrafficReport
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun TrafficBreakdown(details: TrafficDetails, first: LocalDate, last: LocalDate,
                              onChange: (Boolean) -> Unit, empty: Boolean) {
    val enabled by details.enabled.collectAsState()
    val text = toolsText()
    val colors = LocalAppThemeColors.current
    val zone = ZoneId.systemDefault()
    val report by produceState(TrafficReport(), first, last, enabled, empty) {
        value = TrafficReport()
        do {
            value = withContext(Dispatchers.IO) { details.report(first, last) }
            if (last < LocalDate.now()) break
            delay(15000)
        } while (true)
    }
    val hourly = first == last
    val format = DateTimeFormatter.ofPattern("dd MMM HH:mm", text.locale).withZone(zone)
    var latency by rememberSaveable { mutableStateOf(false) }
    val values = remember(report.points, latency, first, last) {
        val grouped = report.points.groupBy {
            val local = Instant.ofEpochMilli(it.time).atZone(zone)
            if (hourly) local.hour else (local.toLocalDate().toEpochDay() - first.toEpochDay()).toInt()
        }
        List(if (hourly) 24 else (last.toEpochDay() - first.toEpochDay()).toInt() + 1) { i ->
            val rows = grouped[i].orEmpty()
            val weight = rows.sumOf { if (latency) it.pings else it.ms }
            if (weight == 0L) null else if (latency) rows.sumOf { it.pingSum } / weight
                else (rows.sumOf { it.rx + it.tx }.toDouble() * 1000 / weight).toLong()
        }
    }
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 20).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PeriodChip(text("Скорость", "Speed"), !latency, Modifier.weight(1f)) { latency = false }
            PeriodChip(text("Задержка", "Latency"), latency, Modifier.weight(1f)) { latency = true }
        }
        val max = values.filterNotNull().maxOrNull()
        if (max != null) {
            val label = if (latency) "$max ms" else trafficBytes(max) + text("/с", "/s")
            Text((if (hourly) text("Макс. среднее за час", "Highest hourly average") else text("Макс. среднее за день", "Highest daily average")) +
                "  ·  " + label, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            val accent = if (latency) colors.accentSecondary else colors.accentCyan
            Canvas(Modifier.fillMaxWidth().height(84.dp)) {
                val step = size.width / values.size
                values.forEachIndexed { index, value ->
                    val height = if (value == null) 2.dp.toPx() else (size.height * value / max.coerceAtLeast(1)).coerceAtLeast(3.dp.toPx())
                    drawRoundRect(if (value == null) colors.textSecondary.copy(alpha = 0.22f) else accent,
                        Offset(step * (index + 0.14f), size.height - height), Size(step * 0.72f, height), CornerRadius(4.dp.toPx()))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val short = DateTimeFormatter.ofPattern("d MMM", text.locale)
                (if (hourly) listOf("00", "06", "12", "18", "23") else listOf(first.format(short), last.format(short))).forEach {
                    Text(it, color = colors.textSecondary, fontSize = 11.sp)
                }
            }
            Text(if (latency) text("Средний RTT туннеля", "Mean tunnel RTT") else text("Средняя скорость ↓ + ↑ за время подключения", "Mean ↓ + ↑ while connected"),
                color = colors.textSecondary, fontSize = 12.sp)
        } else Text(text("Нет измерений за этот период", "No samples for this period"), color = colors.textSecondary, fontSize = 12.sp)
    }
    var section by rememberSaveable { mutableIntStateOf(0) }
    var count by remember(section, first, last) { mutableIntStateOf(5) }
    val labels = listOf(text("Серверы", "Servers"), text("Сеансы", "Sessions"), text("Приложения", "Apps"),
        text("Домены и IP", "Domains & IPs"), text("Маршруты", "Routes"))
    LazyRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(labels.size) { i -> PeriodChip(labels[i], i == section, Modifier.widthIn(min = 86.dp)) { section = i } }
    }
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 20).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (section < 2) {
            Text(text("Весь трафик VPN при выбранном сервере, включая прямые маршруты.", "All VPN traffic while a server was selected, including direct routes."),
                color = colors.textSecondary, fontSize = 12.sp)
        }
        val rows = when (section) {
            0 -> report.servers
            1 -> report.sessions
            2 -> report.apps
            3 -> report.hosts
            else -> emptyList()
        }
        val total = if (section == 4) report.routes.size else rows.size
        if (section >= 2 && !enabled) {
            Text(text("Включите детализацию ниже, чтобы начать сбор.", "Enable details below to start collecting."), color = colors.textSecondary)
        } else if (total == 0) {
            Text(text("Нет записей за этот период", "No records for this period"), color = colors.textSecondary, fontSize = 13.sp)
        } else {
            rows.take(count).forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.label.ifBlank { text("Не определено", "Unknown") }, color = colors.textPrimary,
                        fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.time != 0L) Text(format.format(Instant.ofEpochMilli(item.time)) + " – " + format.format(Instant.ofEpochMilli(item.end)),
                        color = colors.textSecondary, fontSize = 11.sp)
                    Text("↓ " + trafficBytes(item.rx) + "    ↑ " + trafficBytes(item.tx), color = colors.accentCyan, fontSize = 13.sp)
                }
            }
            if (section == 4) report.routes.take(count).forEach { event ->
                Column {
                    Text(event.destination, color = colors.textPrimary, fontSize = 13.sp)
                    Text(format.format(Instant.ofEpochMilli(event.time)) + "  →  " + event.route, color = colors.accentCyan, fontSize = 12.sp)
                }
            }
            if (count < total) TextButton(onClick = { count += 10 }) { Text(text("Показать ещё", "Show more"), color = colors.accentCyan) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text("Детализация соединений", "Connection details"), Modifier.weight(1f),
                color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Switch(checked = enabled, onCheckedChange = onChange)
        }
        Text(text("Сохранять приложения, адреса и маршруты на устройстве до 35 дней. Отключение удалит эти данные. Домены определяются по DNS и могут совпадать у нескольких сайтов на одном IP. Приложения доступны с Android 10.",
            "Keep apps, destinations and routes on this device for up to 35 days. Switching off deletes these details. DNS attribution is approximate for shared IPs. App attribution requires Android 10 or later."),
            color = colors.textSecondary, fontSize = 11.sp, lineHeight = 16.sp)
    }
}
