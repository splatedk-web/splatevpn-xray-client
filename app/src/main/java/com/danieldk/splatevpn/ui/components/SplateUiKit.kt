package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import kotlinx.coroutines.delay

/**
 * Unified Liquid-Glass Slider (#1) matching GlassTransparencyControl:
 * pill glass thumb with dual grip bars, gradient track with subtle tick dots, and accent value pill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SplateGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    label: String? = null,
    valueLabel: String? = null,
    startCaption: String? = null,
    endCaption: String? = null,
    accent: Color = LocalAppThemeColors.current.accentCyan
) {
    val colors = LocalAppThemeColors.current
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val thumbScale by animateFloatAsState(if (dragging) 1.08f else 1f, label = "splate_slider_thumb")
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label != null || valueLabel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (label != null) {
                    Text(
                        text = label,
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (valueLabel != null) {
                    Box(
                        modifier = Modifier
                            .liquidGlass(
                                cornerRadius = 9,
                                accentBorder = accent.copy(alpha = 0.45f),
                                tint = accent.copy(alpha = if (colors.isDark) 0.10f else 0.12f),
                                sampleBackdrop = false
                            )
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = valueLabel,
                            color = accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        val tvControls = LocalTvControls.current
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            interactionSource = interaction,
            modifier = Modifier
                .tvFocusOutline()
                .then(
                    if (tvControls) {
                        Modifier.onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown) {
                                val delta = if (steps > 0) span / (steps + 1) else span * 0.05f
                                when (event.key) {
                                    Key.DirectionLeft -> {
                                        val next = (value - delta).coerceIn(valueRange.start, valueRange.endInclusive)
                                        onValueChange(next)
                                        onValueChangeFinished?.invoke()
                                        true
                                    }
                                    Key.DirectionRight -> {
                                        val next = (value + delta).coerceIn(valueRange.start, valueRange.endInclusive)
                                        onValueChange(next)
                                        onValueChangeFinished?.invoke()
                                        true
                                    }
                                    else -> false
                                }
                            } else false
                        }
                    } else Modifier
                )
                .fillMaxWidth()
                .height(42.dp),
            thumb = {
                Row(
                    modifier = Modifier
                        .size(width = 34.dp, height = 28.dp)
                        .graphicsLayer { scaleX = thumbScale; scaleY = thumbScale }
                        .shadow(3.dp, RoundedCornerShape(11.dp))
                        .liquidGlass(
                            cornerRadius = 11,
                            backgroundColor = colors.surfaceElevated,
                            accentBorder = accent,
                            borderAlpha = if (colors.isDark) 0.65f else 0.78f,
                            sampleBackdrop = false
                        ),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(2) {
                        Box(
                            Modifier
                                .size(width = 2.dp, height = 10.dp)
                                .background(accent.copy(alpha = 0.8f), RoundedCornerShape(1.dp))
                        )
                    }
                }
            },
            track = { state ->
                val fraction = ((state.value - valueRange.start) / span).coerceIn(0f, 1f)
                Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                    val corner = CornerRadius(size.height / 2)
                    val trackBg = if (colors.isDark) {
                        listOf(colors.glassSurfaceElevated, colors.borderSubtle.copy(alpha = 0.40f))
                    } else {
                        listOf(colors.borderSubtle.copy(alpha = 0.55f), colors.borderSubtle.copy(alpha = 0.35f))
                    }
                    drawRoundRect(Brush.horizontalGradient(trackBg), cornerRadius = corner)
                    if (fraction > 0f) {
                        drawRoundRect(
                            Brush.horizontalGradient(listOf(accent.copy(alpha = 0.60f), colors.accentSecondary.copy(alpha = 0.88f))),
                            size = Size(size.width * fraction, size.height),
                            cornerRadius = corner
                        )
                    }
                    for (tick in 1..3) {
                        val x = size.width * tick / 4f
                        drawCircle(colors.textPrimary.copy(alpha = 0.28f), 1.dp.toPx(), Offset(x, size.height / 2))
                    }
                }
            }
        )

        if (startCaption != null || endCaption != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(startCaption.orEmpty(), color = colors.textSecondary, fontSize = 10.sp)
                Text(endCaption.orEmpty(), color = colors.textSecondary, fontSize = 10.sp)
            }
        }
    }
}

/**
 * Unified Liquid-Glass Choice Chip (#5) with crisp light/dark contrast.
 */
@Composable
internal fun SplateChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = LocalAppThemeColors.current.accentCyan,
    leading: (@Composable () -> Unit)? = null
) {
    val colors = LocalAppThemeColors.current
    val bg = when {
        selected -> accent.copy(alpha = if (colors.isDark) 0.18f else 0.15f)
        colors.isDark -> colors.surfaceElevated.copy(alpha = 0.55f)
        else -> colors.surfaceElevated.copy(alpha = 0.88f)
    }
    val borderColor = when {
        selected -> accent
        colors.isDark -> colors.borderSubtle
        else -> colors.borderSubtle.copy(alpha = 0.92f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .tvFocusOutline()
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    ) {
        leading?.invoke()
        Text(
            text = label,
            color = if (selected) colors.textPrimary else colors.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Unified settings card header (#7) with icon inside a tinted circle badge.
 */
@Composable
internal fun SplateCardHeader(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    accent: Color = LocalAppThemeColors.current.accentCyan,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = LocalAppThemeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = if (colors.isDark) 0.15f else 0.12f))
                .border(1.dp, accent.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(19.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
        trailing?.invoke()
    }
}

/**
 * Collapsible glass accordion section (#6) for clean hierarchical settings screens.
 */
@Composable
internal fun SplateAccordionSection(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    initiallyExpanded: Boolean = false,
    accent: Color = LocalAppThemeColors.current.accentCyan,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalAppThemeColors.current
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.38f else 0.65f))
            .border(1.dp, colors.borderSubtle.copy(alpha = if (colors.isDark) 0.55f else 0.85f), RoundedCornerShape(14.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = colors.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = colors.textSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content
            )
        }
    }
}

/**
 * Custom Liquid-Glass Checkbox (#3) replacing default Material purple Checkbox.
 */
@Composable
internal fun SplateGlassCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = LocalAppThemeColors.current.accentCyan
) {
    val colors = LocalAppThemeColors.current
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (checked) accent else colors.surfaceElevated.copy(alpha = 0.7f))
            .border(1.5.dp, if (checked) accent else colors.borderSubtle, RoundedCornerShape(7.dp))
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = if (colors.isDark) Color(0xFF061018) else Color.White,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

enum class SplateToastType { INFO, SUCCESS, ERROR }

data class SplateToastMessage(
    val id: Long = System.nanoTime(),
    val text: String,
    val type: SplateToastType = SplateToastType.INFO,
    val durationMs: Long = 2400L
)

class SplateToastController {
    var current by mutableStateOf<SplateToastMessage?>(null)
        private set

    fun show(text: String, type: SplateToastType = SplateToastType.INFO, durationMs: Long = 2400L) {
        current = SplateToastMessage(text = text, type = type, durationMs = durationMs)
    }

    fun dismiss() {
        current = null
    }
}

val LocalSplateToast = staticCompositionLocalOf { SplateToastController() }

/**
 * Floating Liquid-Glass in-app notification pill (#11) replacing harsh system Toasts.
 */
@Composable
internal fun SplateToastHost(
    controller: SplateToastController,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppThemeColors.current
    val msg = controller.current
    LaunchedEffect(msg?.id) {
        if (msg != null) {
            delay(msg.durationMs)
            if (controller.current?.id == msg.id) controller.dismiss()
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        AnimatedVisibility(
            visible = msg != null,
            enter = slideInVertically(tween(220)) { -it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(180)) { -it } + fadeOut(tween(140))
        ) {
            msg?.let { item ->
                val accent = when (item.type) {
                    SplateToastType.SUCCESS -> colors.accentEmerald
                    SplateToastType.ERROR -> colors.accentCrimson
                    SplateToastType.INFO -> colors.accentCyan
                }
                val icon = when (item.type) {
                    SplateToastType.SUCCESS -> Icons.Default.CheckCircle
                    SplateToastType.ERROR -> Icons.Default.ErrorOutline
                    SplateToastType.INFO -> Icons.Default.Info
                }
                Row(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .liquidGlass(
                            cornerRadius = 18,
                            accentBorder = accent.copy(alpha = 0.65f),
                            elevated = true,
                            sampleBackdrop = false
                        )
                        .clickable { controller.dismiss() }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                    Text(
                        text = item.text,
                        color = colors.textPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
