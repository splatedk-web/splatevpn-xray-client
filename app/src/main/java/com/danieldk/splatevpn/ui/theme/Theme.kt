package com.danieldk.splatevpn.ui.theme

import androidx.compose.ui.unit.dp

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.danieldk.splatevpn.data.AccentPreset
import com.danieldk.splatevpn.data.UiCustomizationPreferences
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import kotlin.math.abs

/**
 * Строит Material3 ColorScheme из палитры приложения, чтобы стандартные
 * компоненты (Switch, Slider, Checkbox, диалоги, bottom sheet, поля ввода)
 * автоматически подхватывали цвета выбранной темы.
 */
private fun buildColorScheme(c: AppThemeColors): ColorScheme {
    val primaryContainer = c.accentCyan.copy(alpha = if (c.isDark) 0.22f else 0.16f).compositeOver(c.surface)
    val secondaryContainer = c.accentSecondary.copy(alpha = if (c.isDark) 0.20f else 0.14f).compositeOver(c.surface)
    val tertiaryContainer = c.accentViolet.copy(alpha = if (c.isDark) 0.20f else 0.14f).compositeOver(c.surface)

    return if (c.isDark) {
        darkColorScheme(
            primary = c.accentCyan,
            onPrimary = c.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = c.textPrimary,
            secondary = c.accentSecondary,
            onSecondary = contentColorOn(c.accentSecondary),
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = c.textPrimary,
            tertiary = c.accentViolet,
            onTertiary = contentColorOn(c.accentViolet),
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = c.textPrimary,
            background = c.background,
            onBackground = c.textPrimary,
            surface = c.surface,
            onSurface = c.textPrimary,
            surfaceVariant = c.surfaceElevated,
            onSurfaceVariant = c.textSecondary,
            surfaceTint = c.accentCyan,
            surfaceContainerLowest = c.backgroundDeep,
            surfaceContainerLow = c.background,
            surfaceContainer = c.surface,
            surfaceContainerHigh = c.surfaceElevated,
            surfaceContainerHighest = c.surfaceElevated,
            outline = c.borderMedium,
            outlineVariant = c.borderSubtle,
            error = c.accentCrimson,
            onError = contentColorOn(c.accentCrimson),
            scrim = Color.Black
        )
    } else {
        lightColorScheme(
            primary = c.accentCyan,
            onPrimary = c.onAccent,
            primaryContainer = primaryContainer,
            onPrimaryContainer = c.textPrimary,
            secondary = c.accentSecondary,
            onSecondary = contentColorOn(c.accentSecondary),
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = c.textPrimary,
            tertiary = c.accentViolet,
            onTertiary = contentColorOn(c.accentViolet),
            tertiaryContainer = tertiaryContainer,
            onTertiaryContainer = c.textPrimary,
            background = c.background,
            onBackground = c.textPrimary,
            surface = c.surface,
            onSurface = c.textPrimary,
            surfaceVariant = c.surfaceElevated,
            onSurfaceVariant = c.textSecondary,
            surfaceTint = c.accentCyan,
            surfaceContainerLowest = c.surface,
            surfaceContainerLow = c.surfaceElevated,
            surfaceContainer = c.surfaceElevated,
            surfaceContainerHigh = c.backgroundDeep,
            surfaceContainerHighest = c.backgroundDeep,
            outline = c.borderMedium,
            outlineVariant = c.borderSubtle,
            error = c.accentCrimson,
            onError = contentColorOn(c.accentCrimson),
            scrim = Color.Black
        )
    }
}

val LocalUiCustomization = staticCompositionLocalOf { UiCustomizationPreferences() }

internal fun deriveHarmonicSecondary(primary: Color, isDark: Boolean): Color {
    val r = primary.red
    val g = primary.green
    val b = primary.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) * 0.5f
    val d = max - min
    if (d < 0.04f) {
        return if (isDark) Color(0xFF93C5FD) else Color(0xFF3B82F6)
    }
    val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
    var h = when (max) {
        r -> ((g - b) / d + (if (g < b) 6f else 0f))
        g -> ((b - r) / d + 2f)
        else -> ((r - g) / d + 4f)
    } * 60f
    // Shift hue by 34° for rich two-tone gradients and keep lightness readable.
    h = (h + 34f) % 360f
    val outS = (s * 0.92f).coerceIn(0.35f, 0.92f)
    val outL = if (isDark) l.coerceIn(0.58f, 0.78f) else l.coerceIn(0.34f, 0.52f)
    val c = (1f - abs(2f * outL - 1f)) * outS
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = outL - c * 0.5f
    val (rr, gg, bb) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (rr + m).coerceIn(0f, 1f),
        green = (gg + m).coerceIn(0f, 1f),
        blue = (bb + m).coerceIn(0f, 1f),
        alpha = 1f
    )
}

internal fun applyUiCustomization(
    base: AppThemeColors,
    customization: UiCustomizationPreferences,
    dynamicPrimary: Color? = null,
    dynamicSecondary: Color? = null
): AppThemeColors {
    var result = base
    val accentOverride = when (customization.accentPreset) {
        AccentPreset.THEME_DEFAULT -> null
        AccentPreset.MATERIAL_YOU -> dynamicPrimary
        AccentPreset.CUSTOM -> customization.customAccentArgb?.let { Color(it or (0xFF shl 24)) }
        else -> customization.accentPreset.colorArgb?.let { Color(it) }
    }
    if (accentOverride != null) {
        val secondaryOverride = if (customization.accentPreset == AccentPreset.MATERIAL_YOU && dynamicSecondary != null) {
            dynamicSecondary
        } else {
            deriveHarmonicSecondary(accentOverride, result.isDark)
        }
        val harmonizedBorderLight = lerp(
            result.glassBorderLight,
            accentOverride.copy(alpha = result.glassBorderLight.alpha),
            0.72f
        )
        val harmonizedBorderDark = lerp(
            result.glassBorderDark,
            secondaryOverride.copy(alpha = result.glassBorderDark.alpha),
            0.55f
        )
        val harmonizedSpecular = lerp(
            result.glassSpecular,
            accentOverride.copy(alpha = result.glassSpecular.alpha),
            0.55f
        )
        result = result.copy(
            accentCyan = accentOverride,
            accentConnected = accentOverride,
            accentSecondary = secondaryOverride,
            onAccent = contentColorOn(accentOverride),
            glassBorderLight = harmonizedBorderLight,
            glassBorderDark = harmonizedBorderDark,
            glassSpecular = harmonizedSpecular,
            ambientB = lerp(result.ambientB, secondaryOverride, 0.72f),
            ambientC = lerp(result.ambientC, accentOverride, 0.65f)
        )
    }
    if (customization.amoledPureBlack && result.isDark) {
        result = result.copy(
            background = Color.Black,
            backgroundDeep = Color.Black,
            surface = Color(0xFF0A0A0A),
            surfaceElevated = Color(0xFF141414),
            glassSurface = Color(0xCC080808),
            glassSurfaceElevated = Color(0xD9121212)
        )
    }
    return result
}

@Composable
fun SplateVPNTheme(
    themeSetting: String = "dark",
    languageSetting: String = "system",
    performanceSettings: com.danieldk.splatevpn.data.UiPerformanceSettings = com.danieldk.splatevpn.data.UiPerformanceSettings(),
    customization: UiCustomizationPreferences = UiCustomizationPreferences(),
    content: @Composable () -> Unit
) {
    val isSystemDark = isSystemInDarkTheme()
    val context = androidx.compose.ui.platform.LocalContext.current
    val baseColors = resolveThemeColors(themeSetting, isSystemDark)
    val dynamicScheme = remember(customization.accentPreset, baseColors.isDark, context) {
        if (customization.accentPreset == AccentPreset.MATERIAL_YOU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                if (baseColors.isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }.getOrNull()
        } else null
    }
    val appColors = remember(baseColors, customization, dynamicScheme) {
        applyUiCustomization(
            base = baseColors,
            customization = customization,
            dynamicPrimary = dynamicScheme?.primary,
            dynamicSecondary = dynamicScheme?.secondary
        )
    }
    val appStrings = getStringsForLanguage(languageSetting)

    val locale = appLocale(languageSetting, androidx.compose.ui.platform.LocalConfiguration.current.locales[0])
    val resources = remember(context, locale, androidx.compose.ui.platform.LocalConfiguration.current) { localizedResources(context, locale) }
    val direction = if (
        androidx.core.text.TextUtilsCompat.getLayoutDirectionFromLocale(locale) == android.view.View.LAYOUT_DIRECTION_RTL
    ) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr
    val colorScheme = remember(appColors) { buildColorScheme(appColors) }
    val selectionColors = remember(appColors) {
        TextSelectionColors(
            handleColor = appColors.accentCyan,
            backgroundColor = appColors.accentCyan.copy(alpha = 0.32f)
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            var ctx: android.content.Context? = view.context
            while (ctx is android.content.ContextWrapper && ctx !is Activity) {
                ctx = ctx.baseContext
            }
            val window = (ctx as? Activity)?.window ?: return@SideEffect
            // Status bar/Nav bar colors are handled by enableEdgeToEdge() in SDK 35+
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !appColors.isDark
            controller.isAppearanceLightNavigationBars = !appColors.isDark
            // Убираем системную полупрозрачную подложку навигационной панели (3-кнопочная навигация),
            // иначе внизу появляется тёмная полоса поверх контента.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    CompositionLocalProvider(
        LocalUiPerformanceSettings provides performanceSettings,
        LocalUiCustomization provides customization,
        LocalAppResources provides resources,
        androidx.compose.ui.platform.LocalLayoutDirection provides direction,
        LocalAppThemeColors provides appColors,
        androidx.compose.material3.LocalContentColor provides appColors.textPrimary,
        LocalAppStrings provides appStrings,
        LocalTextSelectionColors provides selectionColors
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typographyFor(locale.language),
            shapes = SplateShapes,
            content = content
        )
    }
}
