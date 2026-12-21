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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
 * Multi-layer Russian New Year theme backdrop:
 * 1) Painted snowy winter embankment & festive spires under a midnight sky with subtle parallax
 * 2) Twinkling winter sky stars & warm lantern glow pulses
 * 3) Far snowfall drifting behind the foreground tree
 * 4) Isolated snow-dusted Russian New Year spruce tree with gentle breeze sway, star halo & live fairy-light glints
 * 5) Graceful top fairy-light garland with staggered warm bulb twinkling
 * 6) Foreground snowfall, rotating crystalline snowflakes, and warm festive bokeh orbs
 * 7) Top and bottom readability scrims preserving UI contrast
 */
@Composable
internal fun NewYearBackdrop(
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
        val bgBitmap by rememberThemeBitmap(R.drawable.theme_new_year_bg, preview)
        val treeBitmap by rememberThemeBitmap(R.drawable.theme_new_year_tree, preview)

        val bg = bgBitmap
        val tree = treeBitmap

        Box(
            Modifier
                .fillMaxSize()
                .testTag("newYearLayerScene")
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val unit = size.minDimension
                    val isWide = !preview && w > h * 0.85f

                    // 1. Background cover placement
                    val bgSize = bg?.let {
                        val fit = max(w / it.width, h / it.height) * 1.05f
                        IntSize(
                            (it.width * fit).roundToInt().coerceAtLeast(1),
                            (it.height * fit).roundToInt().coerceAtLeast(1)
                        )
                    }
                    val bgOrigin = bgSize?.let {
                        val verticalAlign = when {
                            preview -> 0.66f
                            isWide -> 0.56f
                            else -> 0.52f
                        }
                        Offset((w - it.width) * 0.5f, (h - it.height) * verticalAlign)
                    }

                    // 2. Foreground New Year spruce tree placement (tucked cleanly on lower-right)
                    val treeDst = tree?.let {
                        val targetHeight = when {
                            preview -> h * 0.90f
                            isWide -> min(h * 0.56f, w * 0.34f)
                            else -> min(h * 0.45f, w * 0.62f)
                        }
                        val targetWidth = targetHeight * (it.width.toFloat() / it.height.coerceAtLeast(1))
                        IntSize(
                            targetWidth.roundToInt().coerceAtLeast(1),
                            targetHeight.roundToInt().coerceAtLeast(1)
                        )
                    }
                    val treeOrigin = treeDst?.let {
                        val x = when {
                            preview -> w * 0.98f - it.width
                            isWide -> w * 0.99f - it.width
                            else -> w * 1.06f - it.width
                        }
                        val y = when {
                            preview -> h * 1.02f - it.height
                            isWide -> h * 0.96f - it.height
                            else -> h * 0.96f - it.height
                        }
                        Offset(x, y)
                    }
                    val treePivot = treeDst?.let { Offset(it.width * 0.52f, it.height * 0.96f) }
                    val treeShadowBrush = treeDst?.let {
                        Brush.radialGradient(
                            colors = listOf(Color(0x5A040C12), Color.Transparent),
                            center = Offset(it.width * 0.50f, it.height * 0.95f),
                            radius = it.width * 0.48f
                        )
                    }

                    // 3. Star topper & fairy-light points normalized inside tree bounds
                    val starCenterLocal = treeDst?.let { Offset(it.width * 0.502f, it.height * 0.080f) }
                    val starHaloRadius = (treeDst?.width ?: 100) * 0.24f
                    val starHaloBrush = starCenterLocal?.let { center ->
                        Brush.radialGradient(
                            colors = listOf(
                                Color(0xFFFFE599).copy(alpha = 0.52f),
                                Color(0xFFFFB84D).copy(alpha = 0.20f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = starHaloRadius
                        )
                    }
                    val treeLights = listOf(
                        Offset(0.47f, 0.23f), Offset(0.56f, 0.28f), Offset(0.41f, 0.35f),
                        Offset(0.60f, 0.39f), Offset(0.48f, 0.45f), Offset(0.35f, 0.52f),
                        Offset(0.65f, 0.54f), Offset(0.52f, 0.60f), Offset(0.32f, 0.67f),
                        Offset(0.71f, 0.69f), Offset(0.44f, 0.75f), Offset(0.61f, 0.79f),
                        Offset(0.28f, 0.83f), Offset(0.75f, 0.84f)
                    )
                    val treeLightGlowRadius = (treeDst?.width ?: 100) * 0.055f
                    val goldLightGlow = Brush.radialGradient(
                        listOf(Color(0xFFFFE394).copy(alpha = 0.62f), Color.Transparent),
                        Offset.Zero,
                        treeLightGlowRadius
                    )
                    val rubyLightGlow = Brush.radialGradient(
                        listOf(Color(0xFFFF6E84).copy(alpha = 0.52f), Color.Transparent),
                        Offset.Zero,
                        treeLightGlowRadius
                    )

                    // 4. Graceful top festive fairy-light garland (two gentle catenary drapes)
                    val garlandTopY = if (preview) h * 0.02f else h * 0.015f
                    val garlandSag = if (preview) h * 0.14f else min(h * 0.068f, unit * 0.13f)
                    val garlandPath = Path().apply {
                        moveTo(-w * 0.03f, garlandTopY)
                        quadraticTo(w * 0.24f, garlandTopY + garlandSag * 1.45f, w * 0.50f, garlandTopY + garlandSag * 0.28f)
                        quadraticTo(w * 0.76f, garlandTopY + garlandSag * 1.50f, w * 1.03f, garlandTopY)
                    }
                    val garlandWireStroke = Stroke(width = max(1f, unit * 0.0022f), cap = StrokeCap.Round)
                    val garlandWireColor = Color(0x552E504B)
                    val bulbCount = if (preview) 7 else 13
                    val bulbPositions = List(bulbCount) { i ->
                        val t = (i + 0.5f) / bulbCount
                        val x = -w * 0.03f + t * (w * 1.06f)
                        val y = if (t < 0.5f) {
                            val u = t * 2f
                            val omt = 1f - u
                            omt * omt * garlandTopY +
                                2f * omt * u * (garlandTopY + garlandSag * 1.45f) +
                                u * u * (garlandTopY + garlandSag * 0.28f)
                        } else {
                            val u = (t - 0.5f) * 2f
                            val omt = 1f - u
                            omt * omt * (garlandTopY + garlandSag * 0.28f) +
                                2f * omt * u * (garlandTopY + garlandSag * 1.50f) +
                                u * u * garlandTopY
                        }
                        Offset(x, y)
                    }
                    val bulbPalette = listOf(
                        Color(0xFFFFDC7A), // champagne gold
                        Color(0xFFFF6D80), // festive ruby
                        Color(0xFFFFBE55), // warm amber
                        Color(0xFF6FE6B2)  // pine emerald
                    )
                    val bulbHaloRadius = unit * (if (preview) 0.065f else 0.038f)
                    val bulbHaloBrushes = bulbPalette.map { tone ->
                        Brush.radialGradient(
                            colors = listOf(tone.copy(alpha = 0.50f), tone.copy(alpha = 0.14f), Color.Transparent),
                            center = Offset.Zero,
                            radius = bulbHaloRadius
                        )
                    }

                    // 5. Sky stars, warm lantern ambient glow, snowfall & bokeh seeds
                    val random = Random(20261231)
                    val skyStars = List(if (preview) 8 else 26) {
                        Offset(random.nextFloat(), random.nextFloat() * 0.42f)
                    }
                    val farSnow = List(if (preview) 10 else 44) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }
                    val nearSnow = List(if (preview) 6 else 26) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }
                    val crystalFlakes = List(if (preview) 3 else 10) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }
                    val bokehOrbs = List(if (preview) 3 else 10) {
                        Offset(random.nextFloat(), random.nextFloat())
                    }

                    val lanternGlowCenter = Offset(w * 0.26f, h * 0.62f)
                    val lanternGlowRadius = unit * 0.48f
                    val lanternGlowBrush = Brush.radialGradient(
                        listOf(Color(0xFFFFCF70).copy(alpha = 0.13f), Color.Transparent),
                        lanternGlowCenter,
                        lanternGlowRadius
                    )

                    val flakeStroke = Stroke(width = max(1f, unit * 0.0022f), cap = StrokeCap.Round)
                    val snowColor = Color(0xFFF3F8FF)
                    val warmBokeh = Color(0xFFFFDCA0)
                    val rubyBokeh = Color(0xFFFF8A98)
                    val sparklePath = Path()

                    // 6. Readability scrims
                    val topReadability = Brush.verticalGradient(
                        0.0f to colors.background.copy(alpha = if (preview) 0.30f else 0.56f),
                        0.26f to colors.background.copy(alpha = if (preview) 0.10f else 0.22f),
                        0.50f to Color.Transparent
                    )
                    val bottomVignette = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1.0f to colors.backgroundDeep.copy(alpha = if (preview) 0.22f else 0.44f)
                    )

                    onDrawBehind {
                        if (w <= 0f || h <= 0f) return@onDrawBehind
                        val p = phase()
                        val a = p * 2f * PI.toFloat()
                        val connected = connectedLevel()
                        val connecting = connectingLevel()
                        val festiveBoost = 1f + connected * 0.45f + connecting * (0.18f + 0.18f * sin(a * 8f))

                        // 1. Snowy Russian New Year night backdrop with subtle parallax
                        if (bg != null && bgSize != null && bgOrigin != null) {
                            val dx = if (preview) 0f else sin(a) * w * 0.008f
                            val dy = if (preview) 0f else sin(a + 0.9f) * h * 0.003f
                            withTransform({ translate(bgOrigin.x + dx, bgOrigin.y + dy) }) {
                                drawImage(
                                    image = bg,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(bg.width, bg.height),
                                    dstOffset = IntOffset.Zero,
                                    dstSize = bgSize,
                                    alpha = if (preview) 0.96f else 0.90f,
                                    filterQuality = FilterQuality.Medium
                                )
                            }
                        }

                        // Subtle breathing warmth around the winter embankment lanterns
                        val lanternPulse = if (preview) 1f else (0.85f + 0.15f * sin(a * 3f)) * (1f + connected * 0.35f)
                        drawCircle(lanternGlowBrush, lanternGlowRadius * lanternPulse, lanternGlowCenter, alpha = (0.85f * festiveBoost).coerceAtMost(1f))

                        // 2. Twinkling upper sky stars
                        skyStars.forEachIndexed { i, seed ->
                            val twinkle = if (preview) 0.55f else 0.25f + 0.75f * (0.5f + 0.5f * sin(a * (2 + i % 3) + i * 1.7f))
                            val tint = if (i % 4 == 0) warmBokeh else snowColor
                            drawCircle(
                                color = tint.copy(alpha = twinkle * 0.42f),
                                radius = unit * (0.0014f + (i % 3) * 0.0006f),
                                center = Offset(seed.x * w, seed.y * h)
                            )
                        }

                        // 3. Far snowfall behind the decorated spruce tree
                        farSnow.forEachIndexed { i, seed ->
                            val speed = 1 + (i % 2)
                            val y = (seed.y + p * speed) % 1f
                            val drift = sin(a * speed + i * 0.8f) * 0.024f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            drawCircle(
                                color = snowColor.copy(alpha = fade * (0.18f + (i % 3) * 0.08f)),
                                radius = unit * (0.0013f + (i % 3) * 0.0007f),
                                center = Offset(x, y * h)
                            )
                        }

                        // 4. Foreground Russian New Year spruce tree with gentle sway & live twinkling lights
                        if (tree != null && treeDst != null && treeOrigin != null && treePivot != null && starCenterLocal != null) {
                            val swayAngle = if (preview) 0f else sin(a * 2f) * 0.85f
                            val starPulse = if (preview) 0.88f else 0.72f + 0.28f * sin(a * 3f)

                            withTransform({
                                translate(treeOrigin.x, treeOrigin.y)
                                rotate(swayAngle, treePivot)
                            }) {
                                if (treeShadowBrush != null) {
                                    drawOval(
                                        brush = treeShadowBrush,
                                        topLeft = Offset(treeDst.width * 0.04f, treeDst.height * 0.86f),
                                        size = Size(treeDst.width * 0.92f, treeDst.height * 0.16f)
                                    )
                                }
                                if (starHaloBrush != null) {
                                    drawCircle(
                                        brush = starHaloBrush,
                                        radius = starHaloRadius * (0.90f + 0.18f * starPulse + connected * 0.22f),
                                        center = starCenterLocal,
                                        alpha = (starPulse * festiveBoost).coerceAtMost(1f)
                                    )
                                }
                                drawImage(
                                    image = tree,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(tree.width, tree.height),
                                    dstOffset = IntOffset.Zero,
                                    dstSize = treeDst,
                                    alpha = if (preview) 0.98f else 0.94f,
                                    filterQuality = FilterQuality.Medium
                                )

                                // Live twinkling fairy lights across the spruce boughs
                                val lightStep = if (preview) 2 else 1
                                for (idx in treeLights.indices step lightStep) {
                                    val pt = treeLights[idx]
                                    val lx = pt.x * treeDst.width
                                    val ly = pt.y * treeDst.height
                                    val wave = if (preview) 0.72f else 0.28f + 0.72f * (0.5f + 0.5f * sin(a * (3 + idx % 3) + idx * 1.4f))
                                    val isRuby = idx % 4 == 1
                                    translate(lx, ly) {
                                        drawCircle(
                                            brush = if (isRuby) rubyLightGlow else goldLightGlow,
                                            radius = treeLightGlowRadius * (1f + connected * 0.30f),
                                            center = Offset.Zero,
                                            alpha = (wave * 0.78f * festiveBoost).coerceAtMost(1f)
                                        )
                                    }
                                    drawCircle(
                                        color = Color(0xFFFFF8E1).copy(alpha = (wave * 0.85f * festiveBoost).coerceAtMost(1f)),
                                        radius = max(1.2f, treeDst.width * 0.0055f),
                                        center = Offset(lx, ly)
                                    )
                                }

                                // Crisp 4-point star glint on the topper star
                                val extent = treeDst.width * (0.040f + 0.014f * starPulse)
                                sparklePath.rewind()
                                sparklePath.moveTo(starCenterLocal.x, starCenterLocal.y - extent * 1.5f)
                                sparklePath.lineTo(starCenterLocal.x + extent * 0.22f, starCenterLocal.y - extent * 0.22f)
                                sparklePath.lineTo(starCenterLocal.x + extent * 1.5f, starCenterLocal.y)
                                sparklePath.lineTo(starCenterLocal.x + extent * 0.22f, starCenterLocal.y + extent * 0.22f)
                                sparklePath.lineTo(starCenterLocal.x, starCenterLocal.y + extent * 1.5f)
                                sparklePath.lineTo(starCenterLocal.x - extent * 0.22f, starCenterLocal.y + extent * 0.22f)
                                sparklePath.lineTo(starCenterLocal.x - extent * 1.5f, starCenterLocal.y)
                                sparklePath.lineTo(starCenterLocal.x - extent * 0.22f, starCenterLocal.y - extent * 0.22f)
                                sparklePath.close()
                                drawPath(sparklePath, Color(0xFFFFF3C4).copy(alpha = starPulse * 0.78f))
                            }
                        }

                        // 5. Readability scrims before top garland & foreground snow so lights stay crisp
                        drawRect(topReadability)
                        drawRect(bottomVignette)

                        // 6. Graceful top fairy-light garland
                        drawPath(garlandPath, garlandWireColor, style = garlandWireStroke)
                        bulbPositions.forEachIndexed { i, pos ->
                            val chase = if (connecting > 0.05f && !preview) {
                                0.55f + 0.45f * sin(a * 10f - i * 0.75f)
                            } else 1f
                            val twinkle = if (preview) {
                                0.75f + 0.20f * sin(i * 1.3f)
                            } else {
                                (0.45f + 0.55f * (0.5f + 0.5f * sin(a * (2 + i % 3) + i * 1.15f))) * chase
                            }
                            val colorIdx = i % bulbPalette.size
                            val bulbRadius = unit * (if (preview) 0.011f else 0.0062f)
                            translate(pos.x, pos.y + bulbRadius * 0.9f) {
                                drawCircle(
                                    brush = bulbHaloBrushes[colorIdx],
                                    radius = bulbHaloRadius * (0.85f + 0.22f * twinkle + connected * 0.25f),
                                    center = Offset.Zero,
                                    alpha = (twinkle * (if (preview) 0.85f else 0.72f) * festiveBoost).coerceAtMost(1f)
                                )
                            }
                            drawCircle(
                                color = bulbPalette[colorIdx].copy(alpha = ((0.65f + 0.35f * twinkle) * (1f + connected * 0.20f)).coerceAtMost(1f)),
                                radius = bulbRadius,
                                center = Offset(pos.x, pos.y + bulbRadius * 0.9f)
                            )
                            drawCircle(
                                color = Color(0xFFFFFBF0).copy(alpha = ((0.55f + 0.40f * twinkle) * (1f + connected * 0.15f)).coerceAtMost(1f)),
                                radius = bulbRadius * 0.44f,
                                center = Offset(pos.x, pos.y + bulbRadius * 0.85f)
                            )
                        }

                        // 7. Foreground snow, crystalline 6-point snowflakes & festive bokeh orbs
                        nearSnow.forEachIndexed { i, seed ->
                            val speed = 2 + (i % 2)
                            val y = (seed.y + p * speed) % 1f
                            val drift = sin(a * 1.5f + i * 1.1f) * 0.036f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            drawCircle(
                                color = snowColor.copy(alpha = fade * (0.34f + (i % 3) * 0.12f)),
                                radius = unit * (0.0022f + (i % 3) * 0.0011f),
                                center = Offset(x, y * h)
                            )
                        }

                        crystalFlakes.forEachIndexed { i, seed ->
                            val speed = 1 + (i % 2)
                            val y = (seed.y + p * speed) % 1f
                            val drift = sin(a + i * 1.4f) * 0.042f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            val r = unit * (0.0075f + (i % 3) * 0.0025f)
                            val flakeColor = snowColor.copy(alpha = fade * 0.36f)
                            val center = Offset(x, y * h)
                            val spin = if (preview) i * 24f else p * 360f * (if (i % 2 == 0) 1f else -1f) + i * 31f
                            rotate(spin, center) {
                                // Three intersecting arms form a clean 6-point winter crystal with zero allocations
                                for (arm in 0 until 3) {
                                    val rad = arm * (PI.toFloat() / 3f)
                                    val dx = cos(rad) * r
                                    val dy = sin(rad) * r
                                    drawLine(
                                        color = flakeColor,
                                        start = Offset(center.x - dx, center.y - dy),
                                        end = Offset(center.x + dx, center.y + dy),
                                        strokeWidth = flakeStroke.width,
                                        cap = StrokeCap.Round
                                    )
                                }
                            }
                        }

                        bokehOrbs.forEachIndexed { i, seed ->
                            val y = (seed.y + p * (1 + i % 2)) % 1f
                            val drift = sin(a + i * 1.9f) * 0.045f
                            val x = ((seed.x + drift + 1f) % 1f) * w
                            val fade = sin(y * PI.toFloat()).coerceAtLeast(0f)
                            val r = unit * (0.010f + (i % 3) * 0.0055f)
                            val tint = if (i % 3 == 0) rubyBokeh else warmBokeh
                            drawCircle(
                                color = tint.copy(alpha = fade * 0.15f),
                                radius = r,
                                center = Offset(x, y * h)
                            )
                        }
                    }
                }
        )
    }
}
