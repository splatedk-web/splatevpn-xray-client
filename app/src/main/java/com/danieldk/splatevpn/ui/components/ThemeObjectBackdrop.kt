package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.BackdropStyle
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

internal fun hasThemeObject(style: BackdropStyle) = style in setOf(
    BackdropStyle.SAKURA, BackdropStyle.GRID, BackdropStyle.OCEAN,
    BackdropStyle.SUNSET, BackdropStyle.AURORA, BackdropStyle.RINGS
)

/** Transparent object art leaves the interface's own background visible between silhouettes. */
@Composable
internal fun ThemeObjectBackdrop(
    c: AppThemeColors,
    modifier: Modifier,
    phase: () -> Float,
    glow: Color,
    preview: Boolean = false,
    connectedLevel: () -> Float = { 0f },
    connectingLevel: () -> Float = { 0f }
) {
    val motes = remember { val random = Random(1927); List(22) { Offset(random.nextFloat(), random.nextFloat()) } }
    val petal = remember { Path().apply {
        moveTo(0f, -1f); cubicTo(1.25f, -.8f, 1f, .7f, 0f, 1f)
        cubicTo(-.7f, .4f, -.8f, -.5f, 0f, -1f); close()
    } }
    Box(modifier.clipToBounds().background(Brush.verticalGradient(listOf(c.background, c.backgroundDeep)))) {
        if (c.backdrop == BackdropStyle.OCEAN) {
            OceanWaterLight(c, Modifier.fillMaxSize(), phase, connectedLevel, connectingLevel)
        } else {
            ThemeAtmosphere(c, Modifier.fillMaxSize(), phase, preview, connectedLevel, connectingLevel)
            ThemeSceneMotion(c, Modifier.fillMaxSize(), phase, connectedLevel, connectingLevel)
        }
        Box(Modifier.fillMaxSize().drawWithCache {
            val center = Offset(size.width * .93f, size.height * .68f)
            val radius = size.minDimension * .8f
            val baseAlpha = if (c.backdrop == BackdropStyle.RINGS) .035f else .09f
            val glowBrush = Brush.radialGradient(
                listOf(glow.copy(alpha = baseAlpha), Color.Transparent),
                center,
                radius
            )
            onDrawBehind {
                val connected = connectedLevel()
                val connecting = connectingLevel()
                val p = phase() * 2f * PI.toFloat()
                val boost = (0.82f + connected * 0.18f + connecting * 0.15f * sin(p * 6f)).coerceIn(0f, 1f)
                drawCircle(glowBrush, radius * (1f + connected * 0.18f), center, alpha = boost)
            }
        })
        ThemeLayeredObjects(c.backdrop, Modifier.fillMaxSize(), phase, preview, c.accentConnected, connectedLevel, connectingLevel)
        if (c.backdrop == BackdropStyle.OCEAN) OceanCaustics(c, Modifier.fillMaxSize(), phase, connectedLevel, connectingLevel)
        Box(Modifier.fillMaxSize().drawWithCache {
            val unit = size.minDimension
            val oceanStroke = Stroke(unit * .0012f)
            val count = if (preview) 6 else motes.size
            val fall = c.backdrop == BackdropStyle.SAKURA
            val isOcean = c.backdrop == BackdropStyle.OCEAN
            onDrawBehind {
                val p = phase()
                val connected = connectedLevel()
                val connecting = connectingLevel()
                val gain = 1f + connected * 0.45f + connecting * 0.25f
                for (i in 0 until count) {
                    val point = motes[i]
                    val y = if (fall) (point.y + p) % 1f else (point.y - p + 1f) % 1f
                    val x = (point.x + sin(p * 2f * PI.toFloat() + i) * .035f).coerceIn(0f, 1f)
                    val center = Offset(x * size.width, y * size.height)
                    val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                    if (fall) {
                        val radius = unit * (.004f + i % 3 * .002f)
                        rotate(p * 360f + i * 31f, center) {
                            // Reuse one small normalized path; drawing has no per-frame geometry allocation.
                            withTransform({ translate(center.x, center.y); scale(radius, radius, Offset.Zero) }) {
                                drawPath(petal, c.accentSecondary.copy(alpha = (fade * .45f * gain).coerceAtMost(0.85f)))
                            }
                        }
                    } else if (isOcean) {
                        drawCircle(c.accentCyan.copy(alpha = (fade * .22f * gain).coerceAtMost(0.55f)), unit * (.003f + i % 4 * .002f), center, style = oceanStroke)
                    } else {
                        drawCircle(c.accentSecondary.copy(alpha = (fade * .28f * gain).coerceAtMost(0.65f)), unit * (.0015f + i % 3 * .0007f), center)
                    }
                }
            }
        })
    }
}
