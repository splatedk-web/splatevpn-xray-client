package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.danieldk.splatevpn.data.WallpaperStore
import com.danieldk.splatevpn.ui.theme.LocalUiCustomization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.BackdropStyle
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private fun Color.opacity(value: Float) = copy(alpha = value.coerceIn(0f, 1f))

private val STATIC_PREVIEW_PHASE: () -> Float = { 0.18f }

/** Theme cards use the same artwork as the full-screen background. */
@Composable
fun ThemeBackdropPreview(
    colors: AppThemeColors,
    modifier: Modifier = Modifier,
    isConnected: Boolean = false,
    isConnecting: Boolean = false
) {
    if (LocalUiPerformanceSettings.current.decorativeBackgroundEnabled) {
        BackdropArtwork(
            colors = colors,
            glow = colors.accentCyan,
            modifier = modifier.clipToBounds(),
            phase = STATIC_PREVIEW_PHASE,
            preview = true,
            connectedLevel = { if (isConnected) 1f else 0f },
            connectingLevel = { if (isConnecting && !isConnected) 1f else 0f }
        )
    } else Box(modifier.background(colors.background))
}

/** Cached geometry and gradients; animation state is read only during drawing. */
@Composable
private fun BackdropArtwork(
    colors: AppThemeColors,
    glow: Color,
    modifier: Modifier,
    intensity: Float = 1f,
    phase: () -> Float,
    preview: Boolean = false,
    connectedLevel: () -> Float = { 0f },
    connectingLevel: () -> Float = { 0f }
) {
    if (colors.backdrop == BackdropStyle.SNOW_LEOPARD) {
        SnowLeopardBackdrop(colors, modifier, phase, preview = preview, connectedLevel = connectedLevel, connectingLevel = connectingLevel)
        return
    }
    if (colors.backdrop == BackdropStyle.NEW_YEAR) {
        NewYearBackdrop(colors, modifier, phase, preview = preview, connectedLevel = connectedLevel, connectingLevel = connectingLevel)
        return
    }
    if (colors.backdrop == BackdropStyle.WINTER) {
        WinterBackdrop(colors, modifier, phase, preview = preview, connectedLevel = connectedLevel, connectingLevel = connectingLevel)
        return
    }
    if (hasThemeObject(colors.backdrop)) {
        ThemeObjectBackdrop(colors, modifier, phase, glow, preview = preview, connectedLevel = connectedLevel, connectingLevel = connectingLevel)
        return
    }
    Box(modifier.drawWithCache {
        val w = size.width
        val h = size.height
        val unit = size.minDimension
        val drawDetails = createBackdropDetails(colors, w, h, connectedLevel, connectingLevel)
        val k = colors.ambientIntensity * intensity
        val base = Brush.verticalGradient(listOf(colors.background, colors.backgroundDeep))
        val dim = if (colors.isDark) 0.13f else 0.06f
        val atmosphere = if (colors.backdrop == BackdropStyle.STARS) 0.06f else 1f
        val glowCenter = Offset(w * 0.86f, h * 0.13f)
        val glowRadius = unit * 1.05f
        val glowBrush = Brush.radialGradient(
            listOf(glow.opacity(dim * k * atmosphere), Color.Transparent), glowCenter, glowRadius
        )
        val lowerCenter = Offset(w * 0.04f, h * 0.86f)
        val lowerRadius = unit * 0.95f
        val lowerBrush = Brush.radialGradient(
            listOf(colors.ambientB.opacity(dim * k * 0.72f * atmosphere), Color.Transparent),
            lowerCenter, lowerRadius
        )
        val silkBrush = Brush.horizontalGradient(listOf(Color.Transparent, colors.accentSecondary.opacity(0.06f * k), Color.Transparent))
        val silkPath = Path().apply {
            moveTo(-w * 0.2f, h * 0.26f)
            cubicTo(w * 0.24f, h * 0.54f, w * 0.44f, h * 0.12f, w * 1.2f, h * 0.50f)
        }
        val random = Random(7341)
        val stars = if (colors.backdrop == BackdropStyle.STARS) List(90) { Offset(random.nextFloat() * w, random.nextFloat() * h) } else emptyList()
        val starRadii = if (colors.backdrop == BackdropStyle.STARS) List(90) { i -> unit * if (i % 13 == 0) 0.0023f else 0.0012f } else emptyList()
        val fineStroke = Stroke(width = unit * 0.0015f, cap = StrokeCap.Round)
        val silkWideStroke = Stroke(width = unit * 0.12f)
        val readability = Brush.verticalGradient(
            0f to colors.background.opacity(if (colors.isDark) 0.10f else 0.05f),
            0.45f to Color.Transparent,
            1f to colors.backgroundDeep.opacity(if (colors.isDark) 0.30f else 0.10f)
        )

        onDrawBehind {
            if (w <= 0f || h <= 0f) return@onDrawBehind
            val progress = phase()
            val angle = progress * 2f * PI.toFloat()
            val drift = sin(angle)
            val connected = connectedLevel()
            val connecting = connectingLevel()
            val vpnGain = (1f + connected * 0.48f + connecting * (0.20f + 0.16f * sin(angle * 6f))).coerceAtMost(1.8f)
            drawRect(base)
            translate(left = drift * unit * 0.075f, top = cos(angle) * unit * 0.04f) {
                drawCircle(glowBrush, glowRadius * (1f + connected * 0.16f), glowCenter, alpha = (0.9f * vpnGain).coerceAtMost(1f))
                drawCircle(lowerBrush, lowerRadius * (1f + connected * 0.12f), lowerCenter, alpha = (0.9f * vpnGain).coerceAtMost(1f))
            }
            drawDetails(progress)
            when (colors.backdrop) {
                BackdropStyle.STARS -> stars.forEachIndexed { i, center ->
                    val twinkle = (0.12f + 0.12f * (sin(angle * (1 + i % 3) + i * 2.1f) + 1f)) * (1f + connected * 0.45f)
                    val shifted = Offset(center.x + drift * unit * 0.025f, center.y + cos(angle) * unit * 0.025f)
                    val starColor = if (i % 13 == 0) {
                        if (connected > 0.1f) colors.accentConnected else colors.accentSecondary
                    } else Color(0xFFD7E3F4)
                    drawCircle(starColor.opacity(twinkle), starRadii[i], shifted)
                }
                BackdropStyle.SOFT, BackdropStyle.PASTEL -> {
                    translate(top = drift * unit * 0.05f) {
                        drawPath(silkPath, silkBrush, style = silkWideStroke, alpha = vpnGain.coerceAtMost(1.5f))
                        drawPath(silkPath, silkBrush, style = fineStroke, alpha = vpnGain.coerceAtMost(1.5f))
                    }
                }
                else -> Unit
            }
            drawRect(readability)
        }
    }) {
        ThemeCharacterArtwork(colors, Modifier.fillMaxSize(), phase, preview = preview)
        ThemeCharacterMagic(colors, Modifier.fillMaxSize(), phase, connectedLevel, connectingLevel)
    }
}

@Composable
fun LiquidAmbientBackground(
    modifier: Modifier = Modifier,
    accentGlow: Color? = null,
    isConnected: Boolean = false,
    isConnecting: Boolean = false,
    glassTransparency: Float = 0f,
    glassBlurEnabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LocalAppThemeColors.current
    val performance = LocalUiPerformanceSettings.current
    val customization = LocalUiCustomization.current
    var customWallpaper by remember(customization.wallpaperPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(customization.wallpaperPath) {
        customWallpaper = withContext(Dispatchers.IO) {
            val file = WallpaperStore.resolveReadableFile(customization.wallpaperPath) ?: return@withContext null
            runCatching {
                android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            }.getOrNull()
        }
    }
    CompositionLocalProvider(LocalGlassTransparency provides glassTransparency,
        LocalGlassBlurEnabled provides glassBlurEnabled) {
        val targetGlow = accentGlow ?: colors.accentCyan
        val animateBackground = customWallpaper == null && performance.decorativeBackgroundEnabled && performance.animationsEnabled
        val glow = if (animateBackground) {
            animateColorAsState(targetGlow, tween(300), label = "ambient_glow").value
        } else targetGlow
        val targetConnected = if (isConnected) 1f else 0f
        val targetConnecting = if (isConnecting && !isConnected) 1f else 0f
        val connectedLevel: () -> Float = if (animateBackground) {
            val anim = animateFloatAsState(targetConnected, tween(700), label = "vpn_connected_level")
            remember(anim) { { anim.value } }
        } else {
            { targetConnected }
        }
        val connectingLevel: () -> Float = if (animateBackground) {
            val anim = animateFloatAsState(targetConnecting, tween(450), label = "vpn_connecting_level")
            remember(anim) { { anim.value } }
        } else {
            { targetConnecting }
        }
        val phase: () -> Float = if (animateBackground) {
            val transition = rememberInfiniteTransition(label = "ambient_motion")
            val animated = transition.animateFloat(0f, 1f,
                infiniteRepeatable(tween(28000, easing = LinearEasing), RepeatMode.Restart),
                label = "ambient_phase")
            remember(animated) { { animated.value } }
        } else STATIC_PREVIEW_PHASE
        val hasRenderableBackdrop = customWallpaper != null ||
            (performance.decorativeBackgroundEnabled && !(customization.amoledPureBlack && colors.isDark))
        val (capture, backdrop) = rememberAmbientBlurCapture(
            hasRenderableBackdrop && glassBlurEnabled, glassTransparency)
        // Keep the content at one composition location when effects change. Recreating it
        // would discard settings navigation, scroll positions and other remembered state.
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
            Box(modifier.fillMaxSize().background(colors.background)) {
                val wallpaper = customWallpaper
                if (wallpaper != null) {
                    Box(Modifier.fillMaxSize().then(capture)) {
                        Image(
                            bitmap = wallpaper,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (customization.wallpaperBlurDp > 0.5f && android.os.Build.VERSION.SDK_INT >= 31) {
                                        Modifier.blur(customization.wallpaperBlurDp.dp)
                                    } else Modifier
                                )
                        )
                        if (customization.wallpaperDim > 0.01f) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = customization.wallpaperDim)))
                        }
                    }
                } else if (performance.decorativeBackgroundEnabled && !(customization.amoledPureBlack && colors.isDark)) {
                    BackdropArtwork(
                        colors = colors,
                        glow = glow,
                        modifier = Modifier.fillMaxSize().then(capture),
                        intensity = if (isConnected) 1.14f else if (isConnecting) 1.07f else 1f,
                        phase = phase,
                        connectedLevel = connectedLevel,
                        connectingLevel = connectingLevel
                    )
                }
                content()
            }
        }
    }
}

/** Allocate offscreen layers only when the background is actually sampled with blur. */
@Composable
private fun rememberAmbientBlurCapture(
    glassBlurEnabled: Boolean,
    glassTransparency: Float
): Pair<Modifier, GlassBackdrop?> {
    val blurEnabled = glassBlurEnabled && glassTransparency > .001f && android.os.Build.VERSION.SDK_INT >= 31
    if (!blurEnabled) {
        return Modifier to null
    }
    val sourceLayer = rememberGraphicsLayer()
    val blurredLayer = rememberGraphicsLayer()
    val view = LocalView.current
    val backdrop = remember(blurredLayer, view) { GlassBackdrop(blurredLayer, view) }
    val location = remember { IntArray(2) }
    val blurRadius = with(LocalDensity.current) { (14 + glassTransparency * 14).dp.toPx() }
    blurredLayer.renderEffect = remember(blurRadius) { BlurEffect(blurRadius, blurRadius, TileMode.Clamp) }
    val capture = Modifier.onGloballyPositioned { coordinates ->
        view.getLocationOnScreen(location)
        backdrop.origin = coordinates.positionInRoot() + Offset(location[0].toFloat(), location[1].toFloat())
    }.drawWithContent {
        val nowNanos = System.nanoTime()
        if (size.width >= 1f && size.height >= 1f && backdrop.shouldRecordBlur(size, nowNanos)) {
            sourceLayer.record { this@drawWithContent.drawContent() }
            blurredLayer.record { drawLayer(sourceLayer) }
            drawLayer(sourceLayer)
            backdrop.markRecorded(size, nowNanos)
        } else {
            drawContent()
        }
    }
    return capture to backdrop
}
