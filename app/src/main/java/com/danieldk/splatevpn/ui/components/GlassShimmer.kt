package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings

/**
 * Liquid-glass shimmer skeleton bar (#9) used in place of spinners during
 * DPI inspection, speed tests, and async loading states.
 */
@Composable
fun GlassShimmerBar(
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
    cornerRadius: Dp = 8.dp
) {
    val colors = LocalAppThemeColors.current
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
    val base = colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.55f else 0.72f)
    val highlight = colors.accentCyan.copy(alpha = if (colors.isDark) 0.22f else 0.16f)

    val shiftState = if (animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "glass_shimmer")
        transition.animateFloat(
            initialValue = -300f,
            targetValue = 900f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "shimmer_shift"
        )
    } else {
        rememberUpdatedState(0f)
    }

    Box(
        modifier = modifier
            .height(height)
            .clip(RoundedCornerShape(cornerRadius))
            .drawWithCache {
                val staticBrush = Brush.horizontalGradient(listOf(base, highlight, base))
                val animatedBrush = Brush.linearGradient(
                    colors = listOf(base, highlight, base),
                    start = Offset.Zero,
                    end = Offset(260f, 80f)
                )
                onDrawBehind {
                    if (!animationsEnabled) {
                        drawRect(staticBrush)
                    } else {
                        drawRect(base)
                        val shift = shiftState.value
                        translate(left = shift) {
                            drawRect(
                                brush = animatedBrush,
                                topLeft = Offset(-shift, 0f),
                                size = size
                            )
                        }
                    }
                }
            }
    )
}

@Composable
fun GlassShimmerRows(
    rows: Int = 3,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppThemeColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceElevated.copy(alpha = 0.35f))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        repeat(rows) { index ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassShimmerBar(
                    modifier = Modifier.weight(if (index % 2 == 0) 0.62f else 0.48f),
                    height = 12.dp
                )
                GlassShimmerBar(
                    modifier = Modifier.weight(0.28f),
                    height = 12.dp
                )
            }
        }
    }
}
