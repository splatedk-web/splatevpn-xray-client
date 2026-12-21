package com.danieldk.splatevpn.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.BackdropStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Scene geometry is built once per size/palette. Animation only transforms cached shapes. */
internal fun createBackdropDetails(
    c: AppThemeColors,
    w: Float,
    h: Float,
    connectedLevel: () -> Float = { 0f },
    connectingLevel: () -> Float = { 0f }
): DrawScope.(Float) -> Unit {
    val unit = minOf(w, h)
    val random = Random(4217)
    val motes = List(32) { Offset(random.nextFloat(), random.nextFloat()) }
    val ribbons = if (c.backdrop == BackdropStyle.PASTEL) List(5) { i ->
        val y = h * (0.38f + i * 0.12f)
        Path().apply {
            moveTo(-w * 0.15f, y)
            cubicTo(w * 0.22f, y - h * 0.15f, w * 0.60f, y + h * 0.12f, w * 1.15f, y - h * 0.07f)
            lineTo(w * 1.15f, h * 1.15f); lineTo(-w * 0.15f, h * 1.15f); close()
        }
    } else emptyList()
    val ribbonBrushes = ribbons.mapIndexed { i, _ ->
        Brush.verticalGradient(listOf(
            (if (i % 2 == 0) c.accentCyan else c.ambientB).copy(alpha = if (c.isDark) 0.11f else 0.06f),
            c.backgroundDeep.copy(alpha = 0.03f)), h * (0.30f + i * 0.12f), h)
    }
    val softArcStroke = Stroke(unit * .0015f)

    return { progress ->
        val angle = progress * 2f * PI.toFloat()
        val connected = connectedLevel()
        val connecting = connectingLevel()
        val pulse = 1f + connected * 0.55f + connecting * (0.22f + 0.18f * sin(angle * 6f))
        when (c.backdrop) {
            BackdropStyle.STARS -> {
                for (i in 0..6) {
                    val a = motes[i * 2]; val b = motes[i * 2 + 1]
                    // Keep constellations local instead of drawing lines across the entire screen.
                    val start = Offset(a.x * w, a.y * h)
                    val end = Offset(start.x + (b.x - .5f) * unit * .2f, start.y + (b.y - .5f) * unit * .2f)
                    val lineTone = if (connected > 0.05f) c.accentConnected else c.accentSecondary
                    drawLine(lineTone.copy(alpha = (.10f * pulse).coerceAtMost(0.40f)), start, end, unit * .001f)
                    drawCircle(c.textSecondary.copy(alpha = (.3f * (1f + connected * 0.35f)).coerceAtMost(0.75f)), unit * .0017f, end)
                }
            }
            BackdropStyle.SOFT -> {
                for (i in 0..3) {
                    val radius = unit * (.50f + i * .15f)
                    val center = Offset(w * 1.02f, h * .30f)
                    val arcColor = if (i % 2 == 0) c.ambientB else if (connected > 0.05f) c.accentConnected else c.accentCyan
                    drawArc(arcColor.copy(alpha = (.09f * pulse).coerceAtMost(0.32f)),
                        95f + sin(angle) * 8f, 155f, false, Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2),
                        style = softArcStroke)
                }
            }
            BackdropStyle.PASTEL -> ribbons.forEachIndexed { i, path ->
                translate(top = sin(angle + i) * unit * .03f) {
                    drawPath(path, ribbonBrushes[i], alpha = (1f + connected * 0.40f).coerceAtMost(1.5f))
                }
            }
            BackdropStyle.PONY, BackdropStyle.BLOOM -> {
                motes.forEachIndexed { i, point ->
                    val center = Offset(point.x * w, ((point.y + progress * .08f) % 1f) * h)
                    val color = (if (i % 2 == 0) c.accentCyan else c.accentSecondary).copy(alpha = (.12f * pulse).coerceAtMost(0.40f))
                    val radius = unit * (.002f + i % 3 * .001f)
                    drawLine(color, center - Offset(radius, 0f), center + Offset(radius, 0f), unit * .0013f)
                    drawLine(color, center - Offset(0f, radius), center + Offset(0f, radius), unit * .0013f)
                }
            }
            else -> Unit
        }
    }
}
