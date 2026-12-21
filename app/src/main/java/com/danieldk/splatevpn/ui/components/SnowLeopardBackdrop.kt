package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Multi-layer Snow Leopard theme backdrop:
 * 1) Twilight winter courtyard background with gentle parallax
 * 2) Far/mid snowfall behind the character
 * 3) Snow leopard body with subtle breathing motion, scaled proportionally for phones & tablets
 * 4) Articulated front paw waving independently with depth shadow
 * 5) Foreground snowfall and soft bokeh orbs
 */
@Composable
internal fun SnowLeopardBackdrop(
    colors: AppThemeColors,
    modifier: Modifier,
    phase: () -> Float,
    preview: Boolean = false,
    connectedLevel: () -> Float = { 0f },
    connectingLevel: () -> Float = { 0f }
) {
    Box(
        modifier
            .clipToBounds()
            .background(Brush.verticalGradient(listOf(colors.background, colors.backgroundDeep)))
    ) {
        val bgBitmap by rememberThemeBitmap(R.drawable.theme_snow_leopard_bg, preview)
        val bodyBitmap by rememberThemeBitmap(R.drawable.theme_snow_leopard_body, preview)
        val pawBitmap by rememberThemeBitmap(R.drawable.theme_snow_leopard_paw, preview)

        val bg = bgBitmap
        val body = bodyBitmap
        val paw = pawBitmap

        Box(
            Modifier
                .fillMaxSize()
                .testTag("snowLeopardLayerScene")
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val unit = size.minDimension
                    val isWide = w > h * 0.85f
                    val breatheOffsetPx = 2.dp.toPx()

                    val bgSize = bg?.let {
                        val fit = max(w / it.width, h / it.height) * 1.05f
                        IntSize((it.width * fit).roundToInt().coerceAtLeast(1), (it.height * fit).roundToInt().coerceAtLeast(1))
                    }
                    val bgOrigin = bgSize?.let {
                        Offset((w - it.width) * 0.5f, (h - it.height) * (if (isWide) 0.42f else 0.50f))
                    }

                    val bodyDst = body?.let {
                        val targetHeight = when {
                            preview -> h * 0.96f
                            isWide -> min(h * 0.72f, w * 0.48f)
                            else -> min(h * 0.62f, w * 0.96f)
                        }
                        val targetWidth = targetHeight * (it.width.toFloat() / it.height.coerceAtLeast(1))
                        IntSize(targetWidth.roundToInt().coerceAtLeast(1), targetHeight.roundToInt().coerceAtLeast(1))
                    }
                    val bodyOrigin = bodyDst?.let {
                        val centerX = if (preview) w * 0.74f else w * 0.50f
                        Offset(centerX - it.width * 0.5f, h - it.height)
                    }

                    val pawDst = if (paw != null && bodyDst != null) {
                        val targetWidth = bodyDst.width * 0.50f
                        val targetHeight = targetWidth * (paw.height.toFloat() / paw.width.coerceAtLeast(1))
                        IntSize(targetWidth.roundToInt().coerceAtLeast(1), targetHeight.roundToInt().coerceAtLeast(1))
                    } else null
                    val pawOrigin = if (pawDst != null && bodyDst != null && bodyOrigin != null) {
                        Offset(
                            bodyOrigin.x + bodyDst.width * 0.50f - pawDst.width * 0.5f,
                            h - pawDst.height * 0.94f
                        )
                    } else null
                    val pawPivot = pawDst?.let { Offset(it.width * 0.50f, it.height * 1.04f) }

                    val random = Random(202611)
                    val farSnow = List(if (preview) 10 else 38) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }
                    val nearSnow = List(if (preview) 6 else 24) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }
                    val bokehOrbs = List(if (preview) 2 else 8) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }

                    val topReadability = Brush.verticalGradient(
                        0.0f to colors.background.copy(alpha = if (preview) 0.35f else 0.72f),
                        0.28f to colors.background.copy(alpha = if (preview) 0.12f else 0.30f),
                        0.55f to Color.Transparent
                    )
                    val bottomVignette = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1.0f to colors.backgroundDeep.copy(alpha = if (preview) 0.25f else 0.45f)
                    )
                    val snowColor = Color(0xFFEAF4FF)
                    val bokehColor = Color(0xFFD6EAFF)
                    val polarAuraCenter = Offset(w * 0.50f, h * 0.62f)
                    val polarAuraRadius = unit * 0.72f
                    val polarAuraBrush = Brush.radialGradient(
                        colors = listOf(
                            colors.accentConnected.copy(alpha = 0.24f),
                            colors.accentSecondary.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = polarAuraCenter,
                        radius = polarAuraRadius
                    )
                    val pawShadowBrush = if (pawDst != null) {
                        Brush.radialGradient(
                            colors = listOf(Color(0x48060D16), Color.Transparent),
                            center = Offset(pawDst.width * 0.5f, pawDst.height * 0.34f),
                            radius = pawDst.width * 0.48f
                        )
                    } else null

                    onDrawBehind {
                        if (w <= 0f || h <= 0f) return@onDrawBehind
                        val p = phase()
                        val a = p * 2f * PI.toFloat()
                        val connected = connectedLevel()
                        val connecting = connectingLevel()
                        val auraAlpha = (connected * 0.90f + connecting * (0.28f + 0.22f * sin(a * 6f))).coerceIn(0f, 1f)

                        // 1. Courtyard background with subtle twilight parallax
                        if (bg != null && bgSize != null && bgOrigin != null) {
                            val dx = if (preview) 0f else sin(a) * w * 0.009f
                            val dy = if (preview) 0f else sin(a + 0.9f) * h * 0.004f
                            withTransform({ translate(bgOrigin.x + dx, bgOrigin.y + dy) }) {
                                drawImage(
                                    image = bg,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(bg.width, bg.height),
                                    dstOffset = IntOffset.Zero,
                                    dstSize = bgSize,
                                    alpha = if (preview) 0.96f else 0.88f,
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                        }

                        // 2. Far snowfall & polar VPN aura behind the leopard
                        if (auraAlpha > 0.01f) {
                            drawCircle(
                                brush = polarAuraBrush,
                                radius = polarAuraRadius * (1f + connected * 0.12f),
                                center = polarAuraCenter,
                                alpha = auraAlpha
                            )
                        }
                        farSnow.forEachIndexed { i, seed ->
                            val speed = 1 + (i % 2)
                            val y = (seed.y + p * speed) % 1f
                            val drift = sin(a * speed + i * 0.7f) * 0.022f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            drawCircle(
                                color = snowColor.copy(alpha = fade * (0.20f + (i % 3) * 0.08f)),
                                radius = unit * (0.0014f + (i % 3) * 0.0007f),
                                center = Offset(x, y * h)
                            )
                        }

                        // 3. Snow leopard body with gentle breathing motion
                        if (body != null && bodyDst != null && bodyOrigin != null) {
                            val breatheWave = if (preview) 0f else sin(a * 2f)
                            val bodyPivot = Offset(bodyDst.width * 0.5f, bodyDst.height.toFloat())
                            withTransform({
                                translate(bodyOrigin.x, bodyOrigin.y + breatheWave * breatheOffsetPx)
                                scale(
                                    scaleX = 1f - breatheWave * 0.005f,
                                    scaleY = 1f + breatheWave * 0.011f,
                                    pivot = bodyPivot
                                )
                            }) {
                                drawImage(
                                    image = body,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(body.width, body.height),
                                    dstOffset = IntOffset.Zero,
                                    dstSize = bodyDst,
                                    alpha = if (preview) 0.98f else 0.92f,
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                        }

                        // 4. Articulated paw with calm, subtle organic sway and soft depth shadow
                        if (paw != null && pawDst != null && pawOrigin != null && pawPivot != null) {
                            val swayEnvelope = 0.55f + 0.45f * sin(a)
                            val waveAngle = if (preview) -2.5f else sin(a * 2f) * 4.5f * swayEnvelope
                            val waveLift = if (preview) 0f else cos(a * 2f) * pawDst.height * 0.016f
                            val reachScale = if (preview) 1f else 1f + sin(a * 2f + 0.5f) * 0.020f

                            withTransform({
                                translate(pawOrigin.x, pawOrigin.y + waveLift)
                                rotate(waveAngle, pawPivot)
                                scale(reachScale, reachScale, pawPivot)
                            }) {
                                if (pawShadowBrush != null) {
                                    drawOval(
                                        brush = pawShadowBrush,
                                        topLeft = Offset(pawDst.width * 0.05f, pawDst.height * 0.14f),
                                        size = Size(pawDst.width * 0.90f, pawDst.height * 0.78f)
                                    )
                                }
                                drawImage(
                                    image = paw,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(paw.width, paw.height),
                                    dstOffset = IntOffset.Zero,
                                    dstSize = pawDst,
                                    alpha = if (preview) 1f else 0.95f,
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                        }

                        // 5. Foreground snow & soft winter bokeh orbs passing in front of character
                        nearSnow.forEachIndexed { i, seed ->
                            val speed = 2 + (i % 2)
                            val y = (seed.y + p * speed) % 1f
                            val drift = sin(a * 1.5f + i * 1.1f) * 0.036f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            drawCircle(
                                color = snowColor.copy(alpha = fade * (0.34f + (i % 3) * 0.12f)),
                                radius = unit * (0.0024f + (i % 3) * 0.0012f),
                                center = Offset(x, y * h)
                            )
                        }
                        bokehOrbs.forEachIndexed { i, seed ->
                            val y = (seed.y + p * (1 + i % 2)) % 1f
                            val drift = sin(a + i * 1.9f) * 0.045f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            val r = unit * (0.009f + (i % 3) * 0.005f)
                            val orbTone = if (connected > 0.1f && i % 2 == 0) colors.accentConnected else bokehColor
                            drawCircle(
                                color = orbTone.copy(alpha = fade * (0.14f + connected * 0.12f)),
                                radius = r,
                                center = Offset(x, y * h)
                            )
                        }

                        // 6. Readability scrims for crisp UI contrast
                        drawRect(topReadability)
                        drawRect(bottomVignette)
                    }
                }
        )
    }
}
