package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.SpeedtestError
import com.danieldk.splatevpn.data.SpeedtestPhase
import com.danieldk.splatevpn.data.SpeedtestState
import com.danieldk.splatevpn.ui.theme.*
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun SpeedtestPanel(
    state: SpeedtestState,
    onStart: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val tools = strings.connectionTools
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled

    val running = state is SpeedtestState.Running
    val completed = state is SpeedtestState.Completed
    val targetSpeed = when (state) {
        is SpeedtestState.Running -> state.currentMbps
        is SpeedtestState.Completed -> state.downloadMbps
        else -> 0f
    }
    val peakMbps = when (state) {
        is SpeedtestState.Running -> state.peakMbps
        is SpeedtestState.Completed -> state.peakMbps
        else -> 0f
    }
    val pingMs = when (state) {
        is SpeedtestState.Running -> state.pingMs
        is SpeedtestState.Completed -> state.pingMs
        else -> -1L
    }
    val jitterMs = when (state) {
        is SpeedtestState.Running -> state.jitterMs
        is SpeedtestState.Completed -> state.jitterMs
        else -> -1L
    }
    val samples = when (state) {
        is SpeedtestState.Running -> state.samples
        is SpeedtestState.Completed -> state.samples
        else -> emptyList()
    }

    val animatedSpeed by animateFloatAsState(
        targetValue = targetSpeed.coerceAtLeast(0f),
        animationSpec = if (animationsEnabled) {
            spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow)
        } else {
            tween(0)
        },
        label = "speedtest_gauge_mbps"
    )
    val gaugeMax = rememberGaugeScale(maxOf(targetSpeed, peakMbps))
    val targetFraction = (animatedSpeed / gaugeMax).coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = when (state) {
            is SpeedtestState.Running -> state.progress
            is SpeedtestState.Completed -> 1f
            else -> 0f
        },
        animationSpec = if (animationsEnabled) tween(220, easing = FastOutSlowInEasing) else tween(0),
        label = "speedtest_progress"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = 20,
                accentBorder = when {
                    running -> colors.accentCyan.copy(alpha = 0.65f)
                    completed -> colors.accentEmerald.copy(alpha = 0.55f)
                    else -> null
                },
                innerSheen = true
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header row
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accentCyan.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Speed, null, Modifier.size(22.dp), tint = colors.accentCyan)
            }
            Column(Modifier.weight(1f)) {
                Text(strings.speedtestTitle, color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = when (state) {
                        is SpeedtestState.Running -> when (state.phase) {
                            SpeedtestPhase.PING -> strings.localized("Измерение пинга и джиттера…", "Measuring ping & jitter…")
                            SpeedtestPhase.DOWNLOAD -> strings.localized("4 потока · замер скорости…", "4 streams · measuring speed…")
                        }
                        is SpeedtestState.Completed -> state.endpoint
                        else -> tools.speedMethod
                    },
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            FilledTonalIconButton(
                onClick = if (running) onReset else onStart,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = when {
                        running -> Icons.Default.Close
                        completed -> Icons.Default.Refresh
                        else -> Icons.Default.PlayArrow
                    },
                    contentDescription = if (running) tools.speedStop else tools.speedStart,
                    tint = colors.accentCyan
                )
            }
        }

        // Animated Arc Speedometer Gauge (visible while running or completed)
        if (running || completed) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(166.dp),
                contentAlignment = Alignment.Center
            ) {
                val trackColor = colors.borderSubtle.copy(alpha = if (colors.isDark) 0.55f else 0.85f)
                val arcColors = listOf(colors.accentViolet, colors.accentCyan, colors.accentEmerald)
                Canvas(modifier = Modifier.size(166.dp)) {
                    val strokePx = 11.dp.toPx()
                    val inset = strokePx / 2f + 4.dp.toPx()
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    val topLeft = Offset(inset, inset)
                    val startAngle = 150f
                    val sweepTotal = 240f

                    // Track arc
                    drawArc(
                        color = trackColor,
                        startAngle = startAngle,
                        sweepAngle = sweepTotal,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )

                    // Active glowing sweep arc
                    val activeSweep = (sweepTotal * targetFraction).coerceAtLeast(if (running) 4f else 0f)
                    if (activeSweep > 0f) {
                        drawArc(
                            brush = Brush.sweepGradient(arcColors),
                            startAngle = startAngle,
                            sweepAngle = activeSweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        // Glowing needle tip dot
                        val tipAngleRad = ((startAngle + activeSweep) * PI / 180.0)
                        val radius = arcSize.width / 2f
                        val cx = size.width / 2f + (radius * cos(tipAngleRad)).toFloat()
                        val cy = size.height / 2f + (radius * sin(tipAngleRad)).toFloat()
                        drawCircle(colors.accentCyan.copy(alpha = 0.35f), radius = 9.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(cx, cy))
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(top = 12.dp)
                ) {
                    val isPingPhase = state is SpeedtestState.Running && state.phase == SpeedtestPhase.PING
                    Text(
                        text = if (isPingPhase) {
                            if (pingMs > 0) "$pingMs" else "…"
                        } else {
                            String.format(Locale.getDefault(), "%.1f", animatedSpeed)
                        },
                        color = colors.textPrimary,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = if (isPingPhase) {
                            strings.localized("мс · пинг", "ms · ping")
                        } else {
                            strings.speedtestSpeedUnit
                        },
                        color = colors.accentCyan,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                    if (!isPingPhase && animatedSpeed > 0.05f) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = String.format(Locale.getDefault(), "%.2f %s", animatedSpeed / 8f, tools.megabytesPerSecond),
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            // 3-tile metrics bar: Ping | Jitter | Peak
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SpeedtestMetricTile(
                    label = strings.localized("ПИНГ", "PING"),
                    value = if (pingMs >= 0) "$pingMs ms" else "—",
                    accent = colors.accentCyan,
                    modifier = Modifier.weight(1f)
                )
                SpeedtestMetricTile(
                    label = strings.localized("ДЖИТТЕР", "JITTER"),
                    value = if (jitterMs >= 0) "$jitterMs ms" else "—",
                    accent = colors.accentViolet,
                    modifier = Modifier.weight(1f)
                )
                SpeedtestMetricTile(
                    label = strings.localized("ПИК", "PEAK"),
                    value = if (peakMbps > 0.1f) String.format(Locale.getDefault(), "%.1f %s", peakMbps, strings.localized("Мбит/с", "Mbps")) else "—",
                    accent = colors.accentEmerald,
                    modifier = Modifier.weight(1f)
                )
            }

            // Smooth filled waveform chart
            if (samples.size >= 2) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                ) {
                    listOf(.33f, .66f).forEach { y ->
                        drawLine(
                            colors.borderSubtle.copy(alpha = 0.55f),
                            Offset(0f, size.height * y),
                            Offset(size.width, size.height * y)
                        )
                    }
                    val ceiling = (samples.maxOrNull() ?: 1f).coerceAtLeast(1f) * 1.12f
                    val points = samples.mapIndexed { i, value ->
                        val x = size.width * i / (samples.size - 1)
                        val y = size.height * (1f - (value / ceiling).coerceIn(0.03f, 1f))
                        Offset(x, y)
                    }
                    val strokePath = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        for (i in 0 until points.size - 1) {
                            val midX = (points[i].x + points[i + 1].x) / 2f
                            cubicTo(midX, points[i].y, midX, points[i + 1].y, points[i + 1].x, points[i + 1].y)
                        }
                    }
                    val fillPath = Path().apply {
                        addPath(strokePath)
                        lineTo(points.last().x, size.height)
                        lineTo(points.first().x, size.height)
                        close()
                    }
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            listOf(colors.accentCyan.copy(alpha = 0.25f), Color.Transparent)
                        )
                    )
                    drawPath(
                        path = strokePath,
                        brush = Brush.horizontalGradient(listOf(colors.accentViolet, colors.accentCyan, colors.accentEmerald)),
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }
        }

        when (state) {
            is SpeedtestState.Running -> {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = colors.accentCyan,
                    trackColor = colors.borderSubtle
                )
                Text(
                    text = "${strings.speedtestRunning.format((animatedProgress * 100).toInt())} · ${String.format(Locale.getDefault(), "%.1f %s", state.downloadedBytes / 1_000_000.0, tools.megabytes)}",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
            }
            is SpeedtestState.Completed -> {
                Text(
                    text = tools.sampleDetails.format(state.totalBytes / 1_000_000.0, state.durationSeconds),
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
            }
            is SpeedtestState.Error -> Text(
                text = when (state.reason) {
                    SpeedtestError.VPN_REQUIRED -> tools.vpnRequired
                    SpeedtestError.VPN_CHANGED -> tools.vpnChanged
                    SpeedtestError.TIMEOUT -> tools.timeout
                    SpeedtestError.DNS -> tools.dns
                    SpeedtestError.NETWORK -> tools.network
                    SpeedtestError.INVALID_SAMPLE -> tools.invalidSample
                },
                color = colors.accentCrimson,
                fontSize = 12.sp
            )
            else -> Unit
        }
    }
}

@Composable
private fun SpeedtestMetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppThemeColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = if (colors.isDark) 0.10f else 0.08f))
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun rememberGaugeScale(maxObservedMbps: Float): Float = when {
    maxObservedMbps <= 10f -> 15f
    maxObservedMbps <= 45f -> 50f
    maxObservedMbps <= 95f -> 100f
    maxObservedMbps <= 230f -> 250f
    maxObservedMbps <= 480f -> 500f
    else -> 1000f
}
