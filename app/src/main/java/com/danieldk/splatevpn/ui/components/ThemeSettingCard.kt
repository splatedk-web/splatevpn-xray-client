package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.danieldk.splatevpn.data.ConnectButtonStyle
import com.danieldk.splatevpn.data.UiCustomizationPreferences
import com.danieldk.splatevpn.data.UiPerformanceSettings
import com.danieldk.splatevpn.ui.screens.CyberPowerCore
import com.danieldk.splatevpn.ui.screens.HomePingBadge
import com.danieldk.splatevpn.ui.screens.TelemetryHUD
import com.danieldk.splatevpn.ui.screens.VpnStatusBadge
import com.danieldk.splatevpn.ui.theme.BackdropStyle
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import com.danieldk.splatevpn.ui.theme.getProtocolColor
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.ui.theme.resolveThemeColors
import com.danieldk.splatevpn.vpn.VpnState

internal enum class ThemeCategory(val id: String, val titleRu: String, val titleEn: String) {
    ALL("all", "Все", "All"),
    BASIC("basic", "Базовые", "Basic"),
    ATMOSPHERE("atmosphere", "Атмосфера", "Atmosphere"),
    SEASONAL("seasonal", "Сезонные", "Seasonal"),
    CHARACTERS("characters", "Персонажи", "Characters");

    fun matches(themeKey: String): Boolean = when (this) {
        ALL -> true
        BASIC -> themeKey in setOf("dark", "amoled", "light", "system")
        ATMOSPHERE -> themeKey in setOf("cyberpunk", "aurora", "sunset", "ocean", "sakura", "red")
        SEASONAL -> themeKey in setOf("winter_auto", "winter", "winter_light", "new_year", "snow_leopard")
        CHARACTERS -> themeKey in setOf("pony", "winx")
    }
}

private val DiagonalBottomRightShape = GenericShape { size, _ ->
    moveTo(size.width, 0f)
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

@Composable
internal fun ThemeSelectionGrid(
    themes: List<Pair<String, String>>,
    expanded: Boolean,
    selected: String,
    selectedCategory: ThemeCategory = ThemeCategory.ALL,
    onCategoryChange: (ThemeCategory) -> Unit = {},
    onSelect: (String) -> Unit,
    onPreview: (String) -> Unit = {}
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isRussian = strings.localized("ru", "en") == "ru"

    val filteredThemes = remember(themes, selectedCategory) {
        themes.filter { selectedCategory.matches(it.first) }
    }
    val showAllInCategory = expanded || selectedCategory != ThemeCategory.ALL
    val displayedThemes = if (showAllInCategory) filteredThemes else filteredThemes.take(4)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThemeCategory.entries.forEach { category ->
                val active = selectedCategory == category
                val count = remember(themes, category) { themes.count { category.matches(it.first) } }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (active) colors.accentCyan.copy(alpha = 0.18f)
                            else colors.surfaceElevated.copy(alpha = 0.55f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (active) colors.accentCyan else colors.borderSubtle,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onCategoryChange(category) }
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                        .testTag("theme_category:${category.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = if (isRussian) category.titleRu else category.titleEn,
                        color = if (active) colors.textPrimary else colors.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                    )
                    Text(
                        text = "$count",
                        color = if (active) colors.accentCyan else colors.textTertiary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Non-scrolling 2-column rows inside the parent LazyColumn eliminate nested scroll traps.
        val rows = remember(displayedThemes) { displayedThemes.chunked(2) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { (key, label) ->
                        ThemeSettingCard(
                            modifier = Modifier.weight(1f),
                            label = label,
                            themeKey = key,
                            isSelected = selected == key,
                            onClick = { onSelect(key) },
                            onPreview = { onPreview(key) }
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun ThemeSettingCard(
    modifier: Modifier = Modifier,
    label: String,
    themeKey: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    onPreview: (() -> Unit)? = null
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isDark = isSystemInDarkTheme()
    val previewColors = remember(themeKey, isDark) { resolveThemeColors(themeKey, isDark) }
    val isAutoPair = themeKey == "system" || themeKey == "winter_auto"
    val lightSplitColors = remember(themeKey) {
        when (themeKey) {
            "system" -> resolveThemeColors("light", false)
            "winter_auto" -> resolveThemeColors("winter_light", false)
            else -> null
        }
    }
    val darkSplitColors = remember(themeKey) {
        when (themeKey) {
            "system" -> resolveThemeColors("dark", true)
            "winter_auto" -> resolveThemeColors("winter", true)
            else -> null
        }
    }
    val shape = RoundedCornerShape(16.dp)
    val showArtwork = previewColors.backdrop == BackdropStyle.WINTER ||
        previewColors.backdrop == BackdropStyle.SNOW_LEOPARD ||
        previewColors.backdrop == BackdropStyle.NEW_YEAR ||
        hasThemeObject(previewColors.backdrop) ||
        themeKey in listOf("pony", "winx")

    val animatedBorderWidth by animateDpAsState(
        targetValue = if (isSelected) 2.dp else 1.dp,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "theme_card_border_width"
    )

    Column(
        modifier = modifier
            .height(144.dp)
            .clip(shape)
            .background(colors.surface)
            .border(
                width = animatedBorderWidth,
                color = if (isSelected) colors.accentCyan else colors.borderSubtle,
                shape = shape
            )
            .semantics { selected = isSelected }
            .tvFocusOutline()
            .clickable(role = Role.RadioButton, onClick = onClick)
            .testTag("theme_card:$themeKey")
    ) {
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (isAutoPair && lightSplitColors != null && darkSplitColors != null) {
                ThemeBackdropPreview(lightSplitColors, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().clip(DiagonalBottomRightShape)) {
                    ThemeBackdropPreview(darkSplitColors, Modifier.fillMaxSize())
                }
            } else {
                ThemeBackdropPreview(previewColors, Modifier.fillMaxSize())
            }
            // Show the actual surface, text hierarchy and filled accent in every preview.
            Column(
                Modifier
                    .fillMaxWidth(if (showArtwork) 0.48f else 0.78f)
                    .align(if (showArtwork) Alignment.CenterStart else Alignment.Center)
                    .padding(start = if (showArtwork) 6.dp else 0.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(previewColors.glassSurface)
                    .border(1.dp, previewColors.borderMedium, RoundedCornerShape(10.dp))
                    .padding(9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(previewColors.accentCyan))
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.width(42.dp).height(4.dp).clip(CircleShape).background(previewColors.textPrimary.copy(alpha = 0.85f)))
                }
                Box(Modifier.fillMaxWidth(0.68f).height(3.dp).clip(CircleShape).background(previewColors.textSecondary.copy(alpha = 0.7f)))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(previewColors.accentSecondary, previewColors.accentViolet, previewColors.accentEmerald).forEach { tone ->
                        Box(Modifier.size(5.dp).clip(CircleShape).background(tone))
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.width(26.dp).height(9.dp).clip(CircleShape).background(previewColors.accentCyan))
                }
            }
            if (isAutoPair) {
                Text(
                    text = strings.localized("Д/Н", "D/N"),
                    color = colors.textPrimary,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.glassSurface.copy(alpha = 0.88f))
                        .border(0.75.dp, colors.borderMedium, RoundedCornerShape(6.dp))
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
            if (onPreview != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(previewColors.surface.copy(alpha = 0.78f))
                        .border(0.75.dp, previewColors.borderMedium.copy(alpha = 0.8f), CircleShape)
                        .clickable(onClick = onPreview)
                        .testTag("theme_preview:$themeKey"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = strings.localized("Предпросмотр темы", "Preview theme"),
                        tint = previewColors.textPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                color = colors.textPrimary,
                fontSize = 12.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            AnimatedVisibility(
                visible = isSelected,
                enter = fadeIn(tween(200)) + scaleIn(tween(200)),
                exit = fadeOut(tween(150)) + scaleOut(tween(150))
            ) {
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(colors.accentCyan),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Check, null, Modifier.size(12.dp), tint = colors.onAccent)
                }
            }
        }
    }
}

@Composable
internal fun ThemeFullPreviewDialog(
    initialThemeKey: String,
    themes: List<Pair<String, String>>,
    activeThemeKey: String,
    languageSetting: String,
    glassTransparency: Float,
    glassBlurEnabled: Boolean,
    performanceSettings: UiPerformanceSettings,
    customization: UiCustomizationPreferences,
    onApply: (String, ConnectButtonStyle) -> Unit,
    onDismiss: () -> Unit
) {
    var inspectedKey by remember(initialThemeKey) { mutableStateOf(initialThemeKey) }
    var simulatedState by remember { mutableStateOf(VpnState.CONNECTED) }
    var previewButtonStyle by remember(customization.connectButtonStyle) { mutableStateOf(customization.connectButtonStyle) }
    val previewSessionStart = remember(simulatedState) {
        if (simulatedState == VpnState.CONNECTED) System.currentTimeMillis() - 84_000L else 0L
    }
    val sampleWaveform = remember {
        listOf(12f, 18f, 24f, 21f, 32f, 38f, 29f, 41f, 45f, 39f, 48f, 43f, 52f, 49f, 44f)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        SplateVPNTheme(
            themeSetting = inspectedKey,
            languageSetting = languageSetting,
            performanceSettings = performanceSettings,
            customization = customization.copy(connectButtonStyle = previewButtonStyle)
        ) {
            val colors = LocalAppThemeColors.current
            val strings = LocalAppStrings.current
            val isRussian = strings.localized("ru", "en") == "ru"
            val inspectedLabel = themes.firstOrNull { it.first == inspectedKey }?.second ?: inspectedKey
            val isConnected = simulatedState == VpnState.CONNECTED
            val isConnecting = simulatedState == VpnState.CONNECTING
            val cyclePreviewState: () -> Unit = {
                simulatedState = when (simulatedState) {
                    VpnState.DISCONNECTED -> VpnState.CONNECTING
                    VpnState.CONNECTING -> VpnState.CONNECTED
                    else -> VpnState.DISCONNECTED
                }
            }

            LiquidAmbientBackground(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("theme_full_preview_dialog"),
                accentGlow = if (isConnected) colors.accentConnected else colors.accentCyan,
                isConnected = isConnected,
                isConnecting = isConnecting,
                glassTransparency = glassTransparency,
                glassBlurEnabled = glassBlurEnabled
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBars)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Real-style Home Header + Preview Close
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .liquidGlass(
                                        cornerRadius = 12,
                                        accentBorder = if (isConnected) colors.accentConnected.copy(alpha = 0.6f) else colors.accentCyan.copy(alpha = 0.3f),
                                        innerSheen = true
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = if (isConnected) colors.accentConnected else colors.accentCyan,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = inspectedLabel,
                                    color = colors.textPrimary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Black,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = strings.localized("Предпросмотр главного экрана", "Home screen preview"),
                                    color = colors.textSecondary,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .liquidGlass(cornerRadius = 14, innerSheen = true)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = strings.localized("Закрыть", "Close"),
                                tint = colors.textPrimary
                            )
                        }
                    }

                    // Center: Real HomeScreen components (StatusBadge + ConnectButton + ServerCard + TelemetryHUD)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (customization.homeLayout.showSessionTimer) {
                            VpnStatusBadge(
                                vpnState = simulatedState,
                                sessionStartTime = previewSessionStart,
                                isConnected = isConnected,
                                isConnecting = isConnecting
                            )
                            Spacer(Modifier.height(14.dp))
                        }

                        when (previewButtonStyle) {
                            ConnectButtonStyle.CLASSIC -> CyberPowerCore(
                                isConnected = isConnected,
                                vpnState = simulatedState,
                                onClick = cyclePreviewState
                            )
                            ConnectButtonStyle.RADAR -> RadarConnectButton(
                                isConnected = isConnected,
                                vpnState = simulatedState,
                                onClick = cyclePreviewState
                            )
                            ConnectButtonStyle.CAPSULE -> CapsuleConnectButton(
                                isConnected = isConnected,
                                vpnState = simulatedState,
                                onClick = cyclePreviewState
                            )
                            ConnectButtonStyle.AMOLED -> AmoledConnectButton(
                                isConnected = isConnected,
                                vpnState = simulatedState,
                                onClick = cyclePreviewState
                            )
                        }

                        Spacer(Modifier.height(14.dp))

                        val protoColor = getProtocolColor("vless", colors)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .liquidGlass(
                                    cornerRadius = 20,
                                    accentBorder = if (isConnected) colors.accentEmerald.copy(alpha = 0.50f) else protoColor.copy(alpha = 0.25f),
                                    innerSheen = true
                                )
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .liquidGlass(
                                        cornerRadius = 14,
                                        accentBorder = protoColor.copy(alpha = 0.45f),
                                        backgroundColor = protoColor.copy(alpha = 0.08f),
                                        innerSheen = false
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Dns,
                                    contentDescription = null,
                                    tint = protoColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "Frankfurt · DE-01",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "VLESS · REALITY",
                                    color = protoColor,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                            HomePingBadge(if (isConnected) 34L else 42L)
                        }

                        Spacer(Modifier.height(12.dp))

                        TelemetryHUD(
                            isConnected = isConnected,
                            latency = "34 ms",
                            pingMs = if (isConnected) 34L else -1L,
                            downSpeed = "42.8 MB/s",
                            upSpeed = "11.4 MB/s",
                            sessionRxBytes = if (isConnected) 128_400_000L else 0L,
                            sessionTxBytes = if (isConnected) 24_600_000L else 0L,
                            speedHistory = if (isConnected) sampleWaveform else emptyList()
                        )
                    }

                    // Bottom controls: VPN reaction test, button style, theme strip & Apply CTA
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 22, innerSheen = true, elevated = true)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                VpnState.DISCONNECTED to strings.localized("Откл.", "Off"),
                                VpnState.CONNECTING to strings.localized("Поиск", "Connecting"),
                                VpnState.CONNECTED to strings.localized("Подкл.", "Connected")
                            ).forEach { (state, text) ->
                                val active = simulatedState == state
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) colors.accentCyan.copy(alpha = 0.20f) else colors.surfaceElevated.copy(alpha = 0.55f))
                                        .border(1.dp, if (active) colors.accentCyan else colors.borderSubtle, RoundedCornerShape(10.dp))
                                        .clickable { simulatedState = state }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = text,
                                        color = if (active) colors.textPrimary else colors.textSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ConnectButtonStyle.entries.forEach { style ->
                                val active = previewButtonStyle == style
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (active) colors.accentSecondary.copy(alpha = 0.20f) else colors.surfaceElevated.copy(alpha = 0.45f))
                                        .border(1.dp, if (active) colors.accentSecondary else colors.borderSubtle, RoundedCornerShape(9.dp))
                                        .clickable { previewButtonStyle = style }
                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = style.displayTitle(isRussian),
                                        color = if (active) colors.textPrimary else colors.textSecondary,
                                        fontSize = 10.5.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            themes.forEach { (key, label) ->
                                val active = key == inspectedKey
                                Text(
                                    text = label,
                                    color = if (active) colors.onAccent else colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (active) colors.accentCyan else colors.surfaceElevated.copy(alpha = 0.65f))
                                        .border(1.dp, if (active) colors.accentCyan else colors.borderSubtle, RoundedCornerShape(10.dp))
                                        .clickable { inspectedKey = key }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier.weight(1f),
                                border = BorderStroke(1.dp, colors.borderMedium)
                            ) {
                                Text(strings.localized("Закрыть", "Close"), color = colors.textPrimary)
                            }
                            Button(
                                onClick = {
                                    onApply(inspectedKey, previewButtonStyle)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1.3f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.accentCyan,
                                    contentColor = colors.onAccent
                                )
                            ) {
                                Text(
                                    text = if (inspectedKey == activeThemeKey) {
                                        strings.localized("Уже активна", "Already active")
                                    } else {
                                        strings.localized("Применить тему", "Apply theme")
                                    },
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
