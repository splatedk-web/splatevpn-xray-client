package com.danieldk.splatevpn.ui.components

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.SplateShapes
import kotlin.math.roundToInt

/**
 * Applies Android 12+ (API 31+) cross-window blur to Dialog or Popup windows when
 * system blur is supported and enabled in app settings. Returns true if blur is active.
 */
@Composable
internal fun rememberAndApplyPopupWindowBlur(
    blurBehind: Boolean = true,
    backgroundBlur: Boolean = true
): Boolean {
    val blurEnabled = LocalGlassBlurEnabled.current
    val transparency = LocalGlassTransparency.current
    if (!blurEnabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false

    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val windowManager = remember(context) {
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    } ?: return false

    val crossWindowSupported = runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)
    if (!crossWindowSupported) return false

    // Cap cross-window blur radius to 20..36 px so SurfaceFlinger stays smooth at 60/120 Hz during sheet drags.
    val radiusPx = with(density) { (10f + transparency * 4f).dp.toPx().roundToInt().coerceIn(20, 36) }

    LaunchedEffect(view, radiusPx, blurBehind, backgroundBlur) {
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            runCatching {
                if (blurBehind) {
                    val params = dialogWindow.attributes
                    val needsFlag = (params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0
                    if (needsFlag || params.blurBehindRadius != radiusPx) {
                        params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                        params.blurBehindRadius = radiusPx
                        dialogWindow.attributes = params
                    }
                }
                if (backgroundBlur) {
                    dialogWindow.setBackgroundBlurRadius(radiusPx)
                }
            }
        }
    }
    return true
}

@Composable
internal fun isCrossWindowBlurAvailable(): Boolean {
    if (!LocalGlassBlurEnabled.current || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    val context = LocalContext.current
    val windowManager = remember(context) {
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    } ?: return false
    return runCatching { windowManager.isCrossWindowBlurEnabled }.getOrDefault(false)
}

private fun popupSurfaceAlpha(blurActive: Boolean, transparency: Float): Float =
    if (!blurActive) 1f else (0.90f - transparency * 0.14f).coerceIn(0.76f, 0.92f)

// Popups keep an opaque backing when system cross-window blur is unavailable so text stays readable.
@Composable
internal fun SplateAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = SplateShapes.extraLarge,
    containerColor: Color = LocalAppThemeColors.current.surface,
    iconContentColor: Color = LocalAppThemeColors.current.accentCyan,
    titleContentColor: Color = LocalAppThemeColors.current.textPrimary,
    textContentColor: Color = LocalAppThemeColors.current.textSecondary,
    tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties()
) {
    val transparency = LocalGlassTransparency.current
    val blurAvailable = isCrossWindowBlurAvailable()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            rememberAndApplyPopupWindowBlur(blurBehind = true, backgroundBlur = false)
            confirmButton()
        },
        modifier = modifier
            .clip(shape)
            .background(containerColor.copy(alpha = popupSurfaceAlpha(blurAvailable, transparency)))
            .liquidGlass(cornerRadius = 24, shape = shape, elevated = true),
        dismissButton = dismissButton, icon = icon, title = title, text = text,
        shape = shape, containerColor = Color.Transparent,
        iconContentColor = iconContentColor, titleContentColor = titleContentColor,
        textContentColor = textContentColor, tonalElevation = tonalElevation, properties = properties
    )
}

@Composable
internal fun SplateDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset.Zero,
    scrollState: ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    shape: Shape = SplateShapes.medium,
    containerColor: Color = LocalAppThemeColors.current.surfaceElevated,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 8.dp,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    androidx.compose.material3.DropdownMenu(
        expanded = expanded, onDismissRequest = onDismissRequest,
        modifier = modifier
            .clip(shape)
            .background(containerColor.copy(alpha = 1f))
            .liquidGlass(cornerRadius = 16, shape = shape, elevated = true),
        offset = offset, scrollState = scrollState, properties = properties,
        shape = shape, containerColor = Color.Transparent, tonalElevation = tonalElevation,
        shadowElevation = shadowElevation, border = border,
        content = content
    )
}

internal val SplateDialogFieldShape: Shape = RoundedCornerShape(14.dp)

@Composable
internal fun splateOutlinedTextFieldColors(
    accent: Color = LocalAppThemeColors.current.accentCyan
): TextFieldColors {
    val colors = LocalAppThemeColors.current
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accent,
        unfocusedBorderColor = colors.borderSubtle.copy(alpha = 0.7f),
        errorBorderColor = colors.accentCrimson,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        disabledTextColor = colors.textTertiary,
        focusedLabelColor = accent,
        unfocusedLabelColor = colors.textSecondary,
        focusedPlaceholderColor = colors.textTertiary,
        unfocusedPlaceholderColor = colors.textTertiary,
        focusedContainerColor = colors.surfaceElevated.copy(alpha = 0.28f),
        unfocusedContainerColor = colors.surfaceElevated.copy(alpha = 0.16f),
        cursorColor = accent
    )
}

@Composable
internal fun SplateDialogHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accent: Color = LocalAppThemeColors.current.accentCyan,
    onClose: (() -> Unit)? = null,
    closeContentDescription: String? = null
) {
    val colors = LocalAppThemeColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (onClose != null) {
            SplateIconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = closeContentDescription,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun SplateDialogInsetCard(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 16,
    accentBorder: Color? = LocalAppThemeColors.current.borderSubtle,
    borderAlpha: Float = 0.55f,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = cornerRadius,
                innerSheen = false,
                accentBorder = accentBorder,
                borderAlpha = borderAlpha
            )
            .padding(contentPadding),
        content = content
    )
}

@Composable
internal fun SplateDialogOptionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accent: Color = LocalAppThemeColors.current.accentCyan,
    selected: Boolean = false,
    enabled: Boolean = true,
    showChevron: Boolean = false,
    titleColor: Color? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val colors = LocalAppThemeColors.current
    val resolvedAccent = if (enabled) accent else colors.textTertiary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = 14,
                innerSheen = selected,
                accentBorder = if (selected) resolvedAccent else colors.borderSubtle,
                borderAlpha = if (selected) 0.7f else 0.42f,
                tint = if (selected) resolvedAccent.copy(alpha = 0.12f) else null
            )
            .tvFocusOutline(enabled)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(resolvedAccent.copy(alpha = if (enabled) 0.14f else 0.06f))
                    .border(
                        1.dp,
                        resolvedAccent.copy(alpha = if (enabled) 0.30f else 0.14f),
                        RoundedCornerShape(10.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = resolvedAccent,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = titleColor ?: when {
                    !enabled -> colors.textTertiary
                    selected -> resolvedAccent
                    else -> colors.textPrimary
                },
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when {
            trailing != null -> trailing()
            selected -> Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = resolvedAccent,
                modifier = Modifier.size(18.dp)
            )
            showChevron -> Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SplateModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    maxHeightFraction: Float = 0.90f,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalAppThemeColors.current
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * maxHeightFraction
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = Color.Transparent,
        dragHandle = null
    ) {
        rememberAndApplyPopupWindowBlur(blurBehind = true, backgroundBlur = false)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .popupSurface(28.dp)
                .liquidGlass(cornerRadius = 28, elevated = true)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(top = 10.dp, bottom = 4.dp)
                    .size(38.dp, 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.textTertiary.copy(alpha = 0.45f))
            )
            content()
        }
    }
}
