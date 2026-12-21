package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.AppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings
import com.danieldk.splatevpn.vpn.VpnState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private fun VpnState.isTransitioning(): Boolean =
    this == VpnState.SELECTING_SERVER ||
        this == VpnState.STARTING_CORE ||
        this == VpnState.CONNECTING ||
        this == VpnState.HEALTH_CHECKING ||
        this == VpnState.RECONNECTING

private fun statusColorFor(vpnState: VpnState, isConnected: Boolean, colors: AppThemeColors): Color = when {
    isConnected -> colors.accentConnected
    vpnState == VpnState.FAILED -> colors.accentCrimson
    vpnState.isTransitioning() -> colors.accentAmber
    else -> colors.accentCyan
}

private fun statusLabelFor(vpnState: VpnState, strings: AppStrings): String = when (vpnState) {
    VpnState.DISCONNECTED -> strings.coreConnect
    VpnState.SELECTING_SERVER -> strings.coreDiscSelect
    VpnState.STARTING_CORE -> strings.coreDiscBoot
    VpnState.CONNECTING -> strings.coreDiscLink
    VpnState.HEALTH_CHECKING -> strings.coreDiscVerify
    VpnState.CONNECTED -> strings.coreConnected
    VpnState.RECONNECTING -> strings.coreDiscRetry
    VpnState.FAILED -> strings.coreDiscError
}

@Composable
private fun AnimatedConnectIcon(
    isConnected: Boolean,
    isTransitioning: Boolean,
    isFailed: Boolean,
    tint: Color,
    glowTint: Color,
    iconSize: Dp,
    spinDegrees: State<Float>,
    breathingGlow: State<Float>
) {
    val visualKey = when {
        isConnected -> 2
        isTransitioning -> 1
        isFailed -> 3
        else -> 0
    }
    AnimatedContent(
        targetState = visualKey,
        transitionSpec = {
            (scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(200)))
                .togetherWith(scaleOut(spring(dampingRatio = Spring.DampingRatioNoBouncy)) + fadeOut(tween(140)))
        },
        label = "connect_icon_transition"
    ) { stateKey ->
        val icon = when (stateKey) {
            2 -> Icons.Default.Shield
            1 -> Icons.Default.Sync
            3 -> Icons.Default.ErrorOutline
            else -> Icons.Default.PowerSettingsNew
        }
        Box(contentAlignment = Alignment.Center) {
            if (stateKey != 0) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = glowTint.copy(alpha = 0.34f),
                    modifier = Modifier
                        .size(iconSize + 10.dp)
                        .graphicsLayer {
                            val g = breathingGlow.value
                            alpha = g
                            val s = 1.10f + g * 0.08f
                            scaleX = s
                            scaleY = s
                            if (stateKey == 1) rotationZ = spinDegrees.value
                        }
                )
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(iconSize)
                    .graphicsLayer {
                        if (stateKey == 1) rotationZ = spinDegrees.value
                    }
            )
        }
    }
}

@Composable
internal fun RadarConnectButton(
    isConnected: Boolean,
    vpnState: VpnState,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
    val isTransitioning = vpnState.isTransitioning()
    val isFailed = vpnState == VpnState.FAILED
    val isActive = isConnected || isTransitioning

    val coreColor by animateColorAsState(
        targetValue = statusColorFor(vpnState, isConnected, colors),
        animationSpec = tween(280),
        label = "radar_color"
    )

    val infinite = if (animationsEnabled && (isActive || isFailed)) rememberInfiniteTransition(label = "radar_anim") else null

    val sweepAngleState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 1150 else 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_angle"
    ) ?: rememberUpdatedState(300f)

    val pulseState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 1200 else 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_ring"
    ) ?: rememberUpdatedState(0.35f)

    val spinState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = -360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "radar_icon_spin"
    ) ?: rememberUpdatedState(0f)

    val breathingState = infinite?.animateFloat(
        initialValue = if (isTransitioning) 0.45f else 0.30f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 600 else 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "radar_glow"
    ) ?: rememberUpdatedState(0.6f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(204.dp)
            .semantics { role = Role.Button }
            .tactileClickable(targetScale = 0.94f, onClick = onClick)
            .testTag("connectButton:radar")
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            val pulse = pulseState.value
            val sweepAngle = sweepAngleState.value

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActive || isFailed) 0.26f * breathingState.value else 0.10f),
                        coreColor.copy(alpha = if (isActive || isFailed) 0.09f else 0.02f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = r
                ),
                radius = r,
                center = center
            )

            val gridColor = coreColor.copy(alpha = if (isActive) 0.15f else 0.07f)
            drawLine(gridColor, Offset(center.x - r * 0.92f, center.y), Offset(center.x + r * 0.92f, center.y), strokeWidth = 0.8.dp.toPx())
            drawLine(gridColor, Offset(center.x, center.y - r * 0.92f), Offset(center.x, center.y + r * 0.92f), strokeWidth = 0.8.dp.toPx())

            val ringStroke = Stroke(width = 1.dp.toPx())
            val ringColor = coreColor.copy(alpha = if (isActive || isFailed) 0.24f else 0.12f)
            drawCircle(color = ringColor, radius = r * 0.64f, center = center, style = ringStroke)
            drawCircle(color = ringColor, radius = r * 0.80f, center = center, style = ringStroke)
            drawCircle(color = ringColor, radius = r * 0.95f, center = center, style = ringStroke)

            for (i in 0 until 24) {
                val angle = (i * 15.0) * PI / 180.0
                val isMajor = i % 6 == 0
                val inner = r * (if (isMajor) 0.87f else 0.91f)
                val outer = r * 0.95f
                drawLine(
                    color = coreColor.copy(alpha = if (isMajor) 0.48f else 0.20f),
                    start = Offset(center.x + (cos(angle) * inner).toFloat(), center.y + (sin(angle) * inner).toFloat()),
                    end = Offset(center.x + (cos(angle) * outer).toFloat(), center.y + (sin(angle) * outer).toFloat()),
                    strokeWidth = if (isMajor) 1.6.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            if (isActive || isFailed) {
                // Primary sonar wave
                drawCircle(
                    color = coreColor.copy(alpha = (1f - pulse) * 0.55f),
                    radius = r * (0.58f + pulse * 0.38f),
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                // Secondary staggered sonar wave during search/connecting
                if (isTransitioning) {
                    val pulse2 = (pulse + 0.5f) % 1f
                    drawCircle(
                        color = coreColor.copy(alpha = (1f - pulse2) * 0.40f),
                        radius = r * (0.58f + pulse2 * 0.38f),
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
                if (isActive) {
                    rotate(sweepAngle, pivot = center) {
                        drawArc(
                            brush = Brush.sweepGradient(
                                0.0f to Color.Transparent,
                                0.72f to Color.Transparent,
                                0.94f to coreColor.copy(alpha = if (isTransitioning) 0.34f else 0.22f),
                                1.0f to coreColor.copy(alpha = if (isTransitioning) 0.65f else 0.48f)
                            ),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = true,
                            topLeft = Offset(center.x - r * 0.94f, center.y - r * 0.94f),
                            size = Size(r * 1.88f, r * 1.88f)
                        )
                        drawLine(
                            color = coreColor.copy(alpha = 0.95f),
                            start = center,
                            end = Offset(center.x + r * 0.94f, center.y),
                            strokeWidth = 2.2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(120.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(colors.glassSurfaceElevated, colors.background, colors.backgroundDeep)
                    )
                )
                .border(
                    width = 1.5.dp,
                    brush = Brush.sweepGradient(
                        listOf(
                            coreColor.copy(alpha = if (isActive || isFailed) 0.95f else 0.45f),
                            coreColor.copy(alpha = 0.20f),
                            Color.White.copy(alpha = if (colors.isDark) 0.38f else 0.55f),
                            coreColor.copy(alpha = if (isActive || isFailed) 0.95f else 0.45f)
                        )
                    ),
                    shape = CircleShape
                )
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (colors.isDark) 0.20f else 0.35f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.16f),
                        radius = size.width * 0.48f
                    ),
                    topLeft = Offset(size.width * 0.14f, size.height * 0.04f),
                    size = Size(size.width * 0.72f, size.height * 0.44f)
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                AnimatedConnectIcon(
                    isConnected = isConnected,
                    isTransitioning = isTransitioning,
                    isFailed = isFailed,
                    tint = coreColor,
                    glowTint = coreColor,
                    iconSize = 34.dp,
                    spinDegrees = spinState,
                    breathingGlow = breathingState
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = statusLabelFor(vpnState, strings),
                    color = coreColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 0.8.sp,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun CapsuleConnectButton(
    isConnected: Boolean,
    vpnState: VpnState,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
    val isTransitioning = vpnState.isTransitioning()
    val isFailed = vpnState == VpnState.FAILED
    val isActive = isConnected || isTransitioning

    val accent by animateColorAsState(
        targetValue = statusColorFor(vpnState, isConnected, colors),
        animationSpec = tween(260),
        label = "capsule_accent"
    )

    val infinite = if (animationsEnabled && (isActive || isFailed)) rememberInfiniteTransition(label = "capsule_anim") else null

    val shimmerProgressState = if (animationsEnabled && isTransitioning) {
        infinite!!.animateFloat(
            initialValue = -0.3f,
            targetValue = 1.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(1050, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "capsule_shimmer"
        )
    } else rememberUpdatedState(0.5f)

    val thumbBobDpState = if (animationsEnabled && isTransitioning) {
        infinite!!.animateFloat(
            initialValue = -10f,
            targetValue = 10f,
            animationSpec = infiniteRepeatable(
                animation = tween(650, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "capsule_bob"
        )
    } else rememberUpdatedState(0f)

    val spinState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = -360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "capsule_icon_spin"
    ) ?: rememberUpdatedState(0f)

    val breathingState = infinite?.animateFloat(
        initialValue = if (isTransitioning) 0.45f else 0.30f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 600 else 2000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "capsule_glow"
    ) ?: rememberUpdatedState(0.6f)

    val baseThumbOffsetState = animateDpAsState(
        targetValue = if (isConnected) 154.dp else if (isTransitioning) 81.dp else 7.dp,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 360f),
        label = "capsule_thumb"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(vertical = 22.dp)
    ) {
        Box(
            modifier = Modifier
                .width(232.dp)
                .height(84.dp)
                .semantics { role = Role.Switch }
                .tactileClickable(targetScale = 0.95f, onClick = onClick)
                .clip(RoundedCornerShape(42.dp))
                .background(
                    if (isActive || isFailed) {
                        Brush.horizontalGradient(
                            listOf(
                                accent.copy(alpha = 0.34f),
                                colors.accentSecondary.copy(alpha = 0.22f),
                                colors.glassSurfaceElevated
                            )
                        )
                    } else {
                        Brush.verticalGradient(listOf(colors.glassSurfaceElevated, colors.backgroundDeep))
                    }
                )
                .border(
                    width = 1.5.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            if (isActive || isFailed) accent.copy(alpha = 0.90f) else colors.glassBorderLight,
                            if (isActive || isFailed) colors.accentSecondary.copy(alpha = 0.45f) else colors.borderSubtle
                        )
                    ),
                    shape = RoundedCornerShape(42.dp)
                )
                .testTag("connectButton:capsule")
        ) {
            // Animated scanning light beam across track during search/connecting
            if (isTransitioning) {
                Canvas(Modifier.fillMaxSize()) {
                    val beamX = size.width * shimmerProgressState.value
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Transparent, accent.copy(alpha = 0.38f), Color.Transparent),
                            startX = beamX - size.width * 0.28f,
                            endX = beamX + size.width * 0.28f
                        )
                    )
                }
            }

            // Top glass specular line
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 2.dp)
                    .width(156.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = if (colors.isDark) 0.16f else 0.32f), Color.Transparent)
                        )
                    )
            )

            Text(
                text = "ON",
                color = if (isConnected) accent else Color.Transparent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.4.sp,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 28.dp)
            )
            Text(
                text = "OFF",
                color = if (!isActive && !isFailed) colors.textTertiary else Color.Transparent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.4.sp,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 28.dp)
            )

            // Volumetric glowing sliding thumb
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset {
                        val xPx = (baseThumbOffsetState.value + thumbBobDpState.value.dp).roundToPx()
                        androidx.compose.ui.unit.IntOffset(xPx, 0)
                    }
                    .size(70.dp)
                    .clip(CircleShape)
                    .background(
                        if (isActive || isFailed) {
                            Brush.radialGradient(listOf(accent, accent.copy(alpha = 0.85f)))
                        } else {
                            Brush.radialGradient(listOf(colors.surfaceElevated, colors.background))
                        }
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (isActive || isFailed) Color.White.copy(alpha = 0.55f) else colors.glassBorderLight,
                        shape = CircleShape
                    )
            ) {
                AnimatedConnectIcon(
                    isConnected = isConnected,
                    isTransitioning = isTransitioning,
                    isFailed = isFailed,
                    tint = if (isActive || isFailed) colors.onAccent else colors.accentCyan,
                    glowTint = if (isActive || isFailed) colors.onAccent else colors.accentCyan,
                    iconSize = 30.dp,
                    spinDegrees = spinState,
                    breathingGlow = breathingState
                )
            }
        }
        Text(
            text = statusLabelFor(vpnState, strings),
            color = if (isActive || isFailed) accent else colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.6.sp
        )
    }
}

@Composable
internal fun AmoledConnectButton(
    isConnected: Boolean,
    vpnState: VpnState,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
    val isTransitioning = vpnState.isTransitioning()
    val isFailed = vpnState == VpnState.FAILED
    val isActive = isConnected || isTransitioning

    val neonColor by animateColorAsState(
        targetValue = statusColorFor(vpnState, isConnected, colors),
        animationSpec = tween(260),
        label = "amoled_neon"
    )

    val infinite = if (animationsEnabled && (isActive || isFailed)) rememberInfiniteTransition(label = "amoled_anim") else null

    val orbitAngleState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 1000 else 4800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "amoled_angle"
    ) ?: rememberUpdatedState(225f)

    val counterOrbitAngleState = infinite?.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 1600 else 7200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "amoled_counter_angle"
    ) ?: rememberUpdatedState(45f)

    val spinState = infinite?.animateFloat(
        initialValue = 0f,
        targetValue = -360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "amoled_icon_spin"
    ) ?: rememberUpdatedState(0f)

    val breathingState = infinite?.animateFloat(
        initialValue = if (isTransitioning) 0.45f else 0.30f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (isTransitioning) 600 else 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "amoled_glow"
    ) ?: rememberUpdatedState(0.6f)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(188.dp)
            .semantics { role = Role.Button }
            .tactileClickable(targetScale = 0.94f, onClick = onClick)
            .testTag("connectButton:amoled")
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            if (isActive || isFailed) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(neonColor.copy(alpha = 0.30f * breathingState.value), Color.Transparent),
                        center = center,
                        radius = r
                    ),
                    radius = r,
                    center = center
                )
            }

            drawCircle(color = Color.Black, radius = r * 0.84f, center = center)

            // Counter-rotating inner neon arc during search/connect/connected
            rotate(counterOrbitAngleState.value, pivot = center) {
                drawCircle(
                    brush = if (isTransitioning) {
                        Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.60f to Color.Transparent,
                            0.92f to neonColor.copy(alpha = 0.70f),
                            1.0f to Color.Transparent
                        )
                    } else {
                        Brush.sweepGradient(
                            0.0f to (if (isActive || isFailed) neonColor.copy(alpha = 0.25f) else Color(0xFF242424)),
                            1.0f to (if (isActive || isFailed) neonColor.copy(alpha = 0.25f) else Color(0xFF242424))
                        )
                    },
                    radius = r * 0.74f,
                    center = center,
                    style = Stroke(width = if (isTransitioning) 1.6.dp.toPx() else 1.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Outer orbiting neon arc
            rotate(orbitAngleState.value, pivot = center) {
                drawCircle(
                    brush = if (isActive || isFailed) {
                        Brush.sweepGradient(
                            0.0f to neonColor.copy(alpha = 0.16f),
                            0.55f to neonColor.copy(alpha = 0.38f),
                            0.85f to neonColor,
                            1.0f to Color.White.copy(alpha = 0.92f)
                        )
                    } else {
                        Brush.sweepGradient(
                            0.0f to Color(0xFF2A2A2A),
                            0.75f to Color(0xFF3E3E3E),
                            1.0f to neonColor.copy(alpha = 0.55f)
                        )
                    },
                    radius = r * 0.84f,
                    center = center,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AnimatedConnectIcon(
                isConnected = isConnected,
                isTransitioning = isTransitioning,
                isFailed = isFailed,
                tint = if (isActive || isFailed) neonColor else Color.White,
                glowTint = neonColor,
                iconSize = 38.dp,
                spinDegrees = spinState,
                breathingGlow = breathingState
            )
            Text(
                text = statusLabelFor(vpnState, strings),
                color = if (isActive || isFailed) neonColor else Color(0xFF8A8A8A),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.2.sp,
                maxLines = 1
            )
        }
    }
}
