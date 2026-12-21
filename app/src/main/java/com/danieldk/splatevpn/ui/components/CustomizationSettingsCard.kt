package com.danieldk.splatevpn.ui.components

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BorderOuter
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RoundedCorner
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.danieldk.splatevpn.ui.theme.deriveHarmonicSecondary
import kotlin.math.abs
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.AccentPreset
import com.danieldk.splatevpn.data.ConnectButtonStyle
import com.danieldk.splatevpn.data.UiCustomizationPreferences
import com.danieldk.splatevpn.data.WallpaperStore
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.ui.widget.WidgetAppearance
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun CustomizationSettingsCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val isRussian = strings.localized("ru", "en") == "ru"
    val custom by viewModel.uiCustomization.collectAsState()
    val scope = rememberCoroutineScope()

    val wallpaperPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val imported = WallpaperStore.importFromUri(context, uri)
                if (imported != null) {
                    viewModel.setUiCustomization(custom.copy(wallpaperPath = imported))
                    Toast.makeText(
                        context,
                        strings.localized("Обои установлены", "Wallpaper applied"),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        context,
                        strings.localized("Не удалось загрузить изображение", "Could not load image"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Custom Accent + Material You + AMOLED Pure Black + Wallpaper
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 20, innerSheen = true)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SplateCardHeader(
                icon = Icons.Default.Palette,
                title = strings.localized("Персонализация и фон", "Personalization & wallpaper"),
                subtitle = strings.localized("Акцент, AMOLED и свои обои из галереи", "Accent color, AMOLED black and custom wallpaper")
            )

            // Accent color picker
            Text(
                text = strings.localized("Акцентный цвет", "Accent color"),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (preset in AccentPreset.entries) {
                    if (preset == AccentPreset.MATERIAL_YOU && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) continue
                    val selected = custom.accentPreset == preset
                    val swatchColor = when (preset) {
                        AccentPreset.THEME_DEFAULT -> colors.accentCyan
                        AccentPreset.MATERIAL_YOU -> colors.accentViolet
                        AccentPreset.CUSTOM -> custom.customAccentArgb?.let { Color(it or (0xFF shl 24)) } ?: colors.accentCyan
                        else -> preset.colorArgb?.let { Color(it) } ?: colors.accentCyan
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (selected) swatchColor.copy(alpha = 0.20f)
                                else colors.surfaceElevated.copy(alpha = 0.55f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) swatchColor else colors.borderSubtle,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                if (preset == AccentPreset.CUSTOM) {
                                    val seedArgb = custom.customAccentArgb ?: colors.accentCyan.toArgb()
                                    viewModel.setUiCustomization(custom.copy(accentPreset = AccentPreset.CUSTOM, customAccentArgb = seedArgb))
                                } else {
                                    viewModel.setUiCustomization(custom.copy(accentPreset = preset))
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                            .testTag("accent_preset:${preset.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (preset == AccentPreset.MATERIAL_YOU) {
                            Icon(Icons.Default.AutoAwesome, null, tint = swatchColor, modifier = Modifier.size(14.dp))
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(1.dp, Color.White.copy(alpha = 0.4f), CircleShape)
                            )
                        }
                        Text(
                            text = preset.displayTitle(isRussian),
                            color = if (selected) colors.textPrimary else colors.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }

            AnimatedVisibility(visible = custom.accentPreset == AccentPreset.CUSTOM) {
                CustomAccentColorEditor(
                    argb = custom.customAccentArgb ?: colors.accentCyan.toArgb(),
                    isDark = colors.isDark,
                    isRussian = isRussian,
                    onColorChange = { nextArgb ->
                        viewModel.setUiCustomization(
                            custom.copy(accentPreset = AccentPreset.CUSTOM, customAccentArgb = nextArgb)
                        )
                    }
                )
            }

            var wallpaperPalette by remember(custom.wallpaperPath) { mutableStateOf<List<Int>>(emptyList()) }
            LaunchedEffect(custom.wallpaperPath) {
                wallpaperPalette = if (custom.wallpaperPath.isNotBlank()) {
                    WallpaperStore.extractPaletteColors(custom.wallpaperPath)
                } else emptyList()
            }
            if (wallpaperPalette.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = strings.localized("Палитра из обоев:", "Wallpaper palette:"),
                        color = colors.textSecondary,
                        fontSize = 11.5.sp
                    )
                    wallpaperPalette.forEach { argb ->
                        val opaqueArgb = argb or (0xFF shl 24)
                        val isExactSelected = custom.accentPreset == AccentPreset.CUSTOM && custom.customAccentArgb == opaqueArgb
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color(opaqueArgb))
                                .border(
                                    width = if (isExactSelected) 2.5.dp else 1.5.dp,
                                    color = if (isExactSelected) colors.textPrimary else Color.White.copy(alpha = 0.55f),
                                    shape = CircleShape
                                )
                                .clickable {
                                    viewModel.setUiCustomization(
                                        custom.copy(accentPreset = AccentPreset.CUSTOM, customAccentArgb = opaqueArgb)
                                    )
                                }
                        )
                    }
                }
            }

            InteractiveOptionTile(
                icon = Icons.Default.Contrast,
                label = strings.localized("AMOLED Pure Black (#000000) в тёмных темах", "AMOLED Pure Black (#000000) in dark themes"),
                selected = custom.amoledPureBlack,
                accentColor = colors.accentCyan,
                tag = "custom_amoled",
                modifier = Modifier.fillMaxWidth()
            ) { viewModel.setUiCustomization(custom.copy(amoledPureBlack = !custom.amoledPureBlack)) }

            HorizontalDivider(color = colors.borderSubtle)

            // Custom Wallpaper
            val hasWallpaper = WallpaperStore.resolveReadableFile(custom.wallpaperPath) != null
            Text(
                text = strings.localized("Свои обои из галереи", "Custom wallpaper from gallery"),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplateOutlinedButton(
                    onClick = { wallpaperPicker.launch("image/*") },
                    modifier = Modifier.weight(1f).testTag("pick_wallpaper")
                ) {
                    Icon(Icons.Default.Image, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (hasWallpaper) strings.localized("Сменить фото", "Change photo")
                        else strings.localized("Выбрать фото", "Choose photo")
                    )
                }
                if (hasWallpaper) {
                    SplateOutlinedButton(
                        onClick = {
                            WallpaperStore.clear(context)
                            viewModel.setUiCustomization(custom.copy(wallpaperPath = ""))
                        },
                        modifier = Modifier.testTag("clear_wallpaper")
                    ) {
                        Icon(Icons.Default.DeleteOutline, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.localized("Сброс", "Reset"))
                    }
                }
            }

            if (hasWallpaper) {
                SplateGlassSlider(
                    value = custom.wallpaperDim,
                    onValueChange = { viewModel.setUiCustomization(custom.copy(wallpaperDim = it)) },
                    valueRange = 0f..0.85f,
                    label = strings.localized("Затемнение фона", "Wallpaper dim"),
                    valueLabel = "${(custom.wallpaperDim * 100).roundToInt()}%",
                    startCaption = strings.localized("Ярче", "Brighter"),
                    endCaption = strings.localized("Темнее", "Darker")
                )
                if (Build.VERSION.SDK_INT >= 31) {
                    SplateGlassSlider(
                        value = custom.wallpaperBlurDp,
                        onValueChange = { viewModel.setUiCustomization(custom.copy(wallpaperBlurDp = it)) },
                        valueRange = 0f..24f,
                        label = strings.localized("Размытие фона", "Wallpaper blur"),
                        valueLabel = "${custom.wallpaperBlurDp.roundToInt()} dp",
                        startCaption = strings.localized("Чётко", "Sharp"),
                        endCaption = strings.localized("Мягко", "Soft")
                    )
                }
            }
        }

        // 2. Connect Button Style + Interactive Home Screen Constructor
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 18, innerSheen = true)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SplateCardHeader(
                icon = Icons.Default.AutoAwesome,
                title = strings.localized("Главный экран и кнопка", "Home screen & connect button"),
                subtitle = strings.localized("Выберите стиль кнопки и нажмите на блоки ниже", "Pick a button style and tap blocks below")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (style in ConnectButtonStyle.entries) {
                    val selected = custom.connectButtonStyle == style
                    val tileBg by animateColorAsState(
                        targetValue = if (selected) colors.accentCyan.copy(alpha = 0.18f) else colors.surfaceElevated.copy(alpha = 0.55f),
                        animationSpec = tween(180),
                        label = "btnStyleBg"
                    )
                    val tileBorder by animateColorAsState(
                        targetValue = if (selected) colors.accentCyan else colors.borderSubtle,
                        animationSpec = tween(180),
                        label = "btnStyleBorder"
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(tileBg)
                            .border(1.dp, tileBorder, RoundedCornerShape(14.dp))
                            .clickable { viewModel.setUiCustomization(custom.copy(connectButtonStyle = style)) }
                            .padding(vertical = 10.dp, horizontal = 4.dp)
                            .testTag("button_style:${style.id}"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ConnectButtonMiniPreview(style = style, selected = selected)
                        Text(
                            text = style.displayTitle(isRussian),
                            color = if (selected) colors.textPrimary else colors.textSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            SplateAccordionSection(
                title = strings.localized("Конструктор главного экрана", "Home screen constructor"),
                subtitle = strings.localized("Интерактивный макет: таймер, график, IP и серверы", "Interactive layout: timer, chart, IP and servers"),
                initiallyExpanded = true
            ) {
                val layout = custom.homeLayout
                val toggleSpeedtest = {
                    val current = viewModel.uiCustomization.value
                    val home = current.homeLayout
                    viewModel.setUiCustomization(current.copy(homeLayout = home.copy(showSpeedtest = !home.showSpeedtest)))
                }
                val toggleBalancerGoal = {
                    val current = viewModel.uiCustomization.value
                    val home = current.homeLayout
                    viewModel.setUiCustomization(current.copy(homeLayout = home.copy(showBalancerGoal = !home.showBalancerGoal)))
                }
                val toggleBalancerMetric = {
                    val current = viewModel.uiCustomization.value
                    val home = current.homeLayout
                    viewModel.setUiCustomization(current.copy(homeLayout = home.copy(showBalancerMetric = !home.showBalancerMetric)))
                }
                val toggleBalancerCountry = {
                    val current = viewModel.uiCustomization.value
                    val home = current.homeLayout
                    viewModel.setUiCustomization(current.copy(homeLayout = home.copy(showBalancerCountry = !home.showBalancerCountry)))
                }
                LiveHomeLayoutPreview(
                    custom = custom,
                    onToggleTimer = { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showSessionTimer = !layout.showSessionTimer))) },
                    onToggleSpeed = { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showSpeedCard = !layout.showSpeedCard))) },
                    onToggleEgress = { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showEgressLocation = !layout.showEgressLocation))) },
                    onToggleServers = { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showQuickServers = !layout.showQuickServers))) },
                    onToggleSpeedtest = toggleSpeedtest,
                    onToggleBalancerGoal = toggleBalancerGoal,
                    onToggleBalancerMetric = toggleBalancerMetric,
                    onToggleBalancerCountry = toggleBalancerCountry
                )

                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.Timer,
                        label = strings.localized("Статус и таймер", "Status & timer"),
                        selected = layout.showSessionTimer,
                        accentColor = colors.accentCyan,
                        tag = "home_block_timer",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showSessionTimer = !layout.showSessionTimer))) }
                    InteractiveOptionTile(
                        icon = Icons.AutoMirrored.Filled.ShowChart,
                        label = strings.localized("График скорости", "Speed chart"),
                        selected = layout.showSpeedCard,
                        accentColor = colors.accentEmerald,
                        tag = "home_block_speed",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showSpeedCard = !layout.showSpeedCard))) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.Public,
                        label = strings.localized("IP и страна", "Exit IP & country"),
                        selected = layout.showEgressLocation,
                        accentColor = colors.accentViolet,
                        tag = "home_block_egress",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showEgressLocation = !layout.showEgressLocation))) }
                    InteractiveOptionTile(
                        icon = Icons.Default.Storage,
                        label = strings.localized("Быстрые серверы", "Quick servers"),
                        selected = layout.showQuickServers,
                        accentColor = colors.accentCyan,
                        tag = "home_block_servers",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(homeLayout = layout.copy(showQuickServers = !layout.showQuickServers))) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.Speed,
                        label = strings.localized("Скорость и задержка", "Speed or latency"),
                        selected = layout.showBalancerMetric,
                        accentColor = colors.accentCyan,
                        tag = "home_block_balancer_metric",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = toggleBalancerMetric
                    )
                    InteractiveOptionTile(
                        icon = Icons.Default.Public,
                        label = strings.localized("Приоритет страны", "Preferred country"),
                        selected = layout.showBalancerCountry,
                        accentColor = colors.accentViolet,
                        tag = "home_block_balancer_country",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = toggleBalancerCountry
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.TrackChanges,
                        label = LocalAppResources.current.getString(R.string.bqc_goal_title),
                        selected = layout.showBalancerGoal,
                        accentColor = colors.accentCyan,
                        tag = "home_block_balancer_goal",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = toggleBalancerGoal
                    )
                    InteractiveOptionTile(
                        icon = Icons.Default.NetworkCheck,
                        label = strings.localized("Спидтест в инструментах", "Speedtest in connection tools"),
                        selected = layout.showSpeedtest,
                        accentColor = colors.accentAmber,
                        tag = "home_block_speedtest",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onClick = toggleSpeedtest
                    )
                }
            }
        }

        // 3. Live Widget Preview Editor + Theme Share
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 18, innerSheen = true)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val toast = LocalSplateToast.current
            val appTheme by viewModel.appTheme.collectAsState()
            SplateAccordionSection(
                title = strings.localized("Редактор виджетов рабочего стола", "Home screen widget editor"),
                subtitle = strings.localized("Живое превью, прозрачность, рамка и поля виджета", "Live preview, opacity, border and fields"),
                initiallyExpanded = false
            ) {
                LiveWidgetPreview(custom = custom, themeKey = appTheme)

                val w = custom.widget
                SplateGlassSlider(
                    value = w.opacity,
                    onValueChange = { viewModel.setUiCustomization(custom.copy(widget = w.copy(opacity = it))) },
                    valueRange = 0.35f..1.0f,
                    label = strings.localized("Непрозрачность фона", "Background opacity"),
                    valueLabel = "${(w.opacity * 100).roundToInt()}%",
                    startCaption = strings.localized("Прозрачнее", "Clearer"),
                    endCaption = strings.localized("Плотнее", "More solid")
                )
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.BorderOuter,
                        label = strings.localized("Акцентная рамка", "Accent border"),
                        selected = w.useAccentBorder,
                        accentColor = colors.accentCyan,
                        tag = "widget_accent_border",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(widget = w.copy(useAccentBorder = !w.useAccentBorder))) }
                    InteractiveOptionTile(
                        icon = Icons.Default.Storage,
                        label = strings.localized("Имя сервера", "Server name"),
                        selected = w.showServerName,
                        accentColor = colors.accentViolet,
                        tag = "widget_show_server",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(widget = w.copy(showServerName = !w.showServerName))) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InteractiveOptionTile(
                        icon = Icons.Default.NetworkCheck,
                        label = strings.localized("Пинг", "Ping"),
                        selected = w.showPing,
                        accentColor = colors.accentAmber,
                        tag = "widget_show_ping",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(widget = w.copy(showPing = !w.showPing))) }
                    InteractiveOptionTile(
                        icon = Icons.Default.Speed,
                        label = strings.localized("Скорость ↓↑", "Speed ↓↑"),
                        selected = w.showSpeed,
                        accentColor = colors.accentEmerald,
                        tag = "widget_show_speed",
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) { viewModel.setUiCustomization(custom.copy(widget = w.copy(showSpeed = !w.showSpeed))) }
                }
            }

            // #23 Share / Import Theme Code + 1-tap Reset
            val glassTransparency by viewModel.glassTransparency.collectAsState()
            val glassBlurEnabled by viewModel.glassBlurEnabled.collectAsState()
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            Text(
                text = strings.localized("Поделиться оформлением (splate-theme://)", "Share theme preset (splate-theme://)"),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            SplateOutlinedButton(
                onClick = {
                    WallpaperStore.clear(context)
                    viewModel.setUiCustomization(com.danieldk.splatevpn.data.UiCustomizationPreferences())
                    toast.show(
                        strings.localized("Оформление сброшено к стандартному", "Customization reset to defaults"),
                        SplateToastType.SUCCESS
                    )
                },
                modifier = Modifier.fillMaxWidth().testTag("reset_all_customization")
            ) {
                Icon(Icons.Default.DeleteOutline, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.localized("Сбросить всё оформление", "Reset all customization"), fontSize = 12.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SplateOutlinedButton(
                    onClick = {
                        val code = com.danieldk.splatevpn.data.ThemeShareCodec.encode(
                            com.danieldk.splatevpn.data.SharedThemePreset(
                                themeKey = appTheme,
                                glassTransparency = glassTransparency,
                                glassBlurEnabled = glassBlurEnabled,
                                customization = custom
                            )
                        )
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(code))
                        Toast.makeText(
                            context,
                            strings.localized("Код темы скопирован", "Theme link copied"),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.weight(1f).testTag("theme_share_export")
                ) {
                    Text(strings.localized("Скопировать тему", "Copy theme"))
                }
                SplateOutlinedButton(
                    onClick = {
                        val raw = clipboard.getText()?.text.orEmpty()
                        val decoded = com.danieldk.splatevpn.data.ThemeShareCodec.decode(raw, existingWallpaperPath = custom.wallpaperPath)
                        if (decoded != null) {
                            viewModel.setAppTheme(decoded.themeKey)
                            viewModel.setGlassTransparency(decoded.glassTransparency)
                            viewModel.setGlassBlurEnabled(decoded.glassBlurEnabled)
                            viewModel.setUiCustomization(decoded.customization)
                            Toast.makeText(
                                context,
                                strings.localized("Тема применена!", "Theme applied!"),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                context,
                                strings.localized("В буфере нет кода splate-theme://", "No splate-theme:// link in clipboard"),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("theme_share_import")
                ) {
                    Text(strings.localized("Вставить тему", "Import theme"))
                }
            }
        }
    }
}

@Composable
private fun LiveWidgetPreview(
    custom: UiCustomizationPreferences,
    themeKey: String
) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val widget = custom.widget
    var expandedSize by remember { mutableStateOf(false) }

    val widthDp = if (expandedSize) 320 else 250
    val heightDp = if (expandedSize) 128 else 72

    val previewData = remember(context, themeKey, custom.accentPreset, custom.amoledPureBlack, widget.opacity, widget.useAccentBorder, expandedSize) {
        val appearance = WidgetAppearance(context, overrideCustomization = custom, overrideThemeKey = themeKey)
        Pair(
            appearance.palette,
            Triple(
                appearance.previewBackdrop(widthDp, heightDp).asImageBitmap(),
                appearance.previewAction(VpnState.CONNECTED).asImageBitmap(),
                appearance.previewShield(VpnState.CONNECTED).asImageBitmap() to appearance.previewServers().asImageBitmap()
            )
        )
    }
    val (widgetColors, bitmaps) = previewData
    val (backdropBmp, actionBmp, extras) = bitmaps
    val (shieldBmp, serversBmp) = extras

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                false to strings.localized("Компактный (4×1)", "Compact (4×1)"),
                true to strings.localized("Полный (4×2)", "Expanded (4×2)")
            ).forEach { (isExpandedOption, label) ->
                val active = expandedSize == isExpandedOption
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) colors.accentCyan.copy(alpha = 0.16f) else colors.surfaceElevated.copy(alpha = 0.5f))
                        .border(1.dp, if (active) colors.accentCyan else colors.borderSubtle, RoundedCornerShape(10.dp))
                        .clickable { expandedSize = isExpandedOption }
                        .padding(vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        color = if (active) colors.textPrimary else colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        // Exact 1:1 replica of widget_splate.xml backed by real WidgetAppearance bitmaps
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (expandedSize) 128.dp else 76.dp)
                .testTag("widget_live_preview")
        ) {
            Image(
                bitmap = backdropBmp,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (expandedSize) {
                        Image(
                            bitmap = shieldBmp,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 10.dp)
                                .size(30.dp)
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (expandedSize) {
                            Text(
                                text = "SPLATEVPN",
                                color = widgetColors.textSecondary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 1.2.sp,
                                maxLines = 1
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "●",
                                color = widgetColors.accentConnected,
                                fontSize = 7.sp
                            )
                            Text(
                                text = strings.localized("ПОДКЛЮЧЕНО", "CONNECTED"),
                                color = widgetColors.accentConnected,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (expandedSize && widget.showPing) {
                                Text(
                                    text = "38 ms",
                                    color = widgetColors.textSecondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(widgetColors.surface.copy(alpha = 0.55f))
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                        if (widget.showServerName) {
                            Text(
                                text = strings.localized("🇩🇪 Германия [#РКП]", "🇩🇪 Germany [#RKP]"),
                                color = widgetColors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (expandedSize) {
                        Image(
                            bitmap = serversBmp,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .size(44.dp)
                        )
                    }
                    Image(
                        bitmap = actionBmp,
                        contentDescription = null,
                        modifier = Modifier.size(46.dp)
                    )
                }

                if (expandedSize && widget.showSpeed) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(strings.localized("ЗАГРУЗКА", "DOWNLOAD"), color = widgetColors.textSecondary, fontSize = 9.sp)
                            Text("42.8 MB/s", color = widgetColors.accentConnected, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .width(1.dp)
                                .height(24.dp)
                                .background(widgetColors.borderSubtle)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(strings.localized("ОТДАЧА", "UPLOAD"), color = widgetColors.textSecondary, fontSize = 9.sp)
                            Text("11.4 MB/s", color = widgetColors.accentSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectButtonMiniPreview(style: ConnectButtonStyle, selected: Boolean) {
    val colors = LocalAppThemeColors.current
    val tint = if (selected) colors.accentCyan else colors.textSecondary
    when (style) {
        ConnectButtonStyle.CLASSIC -> Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f))
                .border(2.dp, tint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PowerSettingsNew, null, tint = tint, modifier = Modifier.size(16.dp))
        }
        ConnectButtonStyle.RADAR -> Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .border(1.dp, tint.copy(alpha = 0.45f), CircleShape)
                .padding(4.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.18f))
                .border(1.5.dp, tint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.TrackChanges, null, tint = tint, modifier = Modifier.size(14.dp))
        }
        ConnectButtonStyle.CAPSULE -> Box(
            modifier = Modifier.height(34.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tint.copy(alpha = 0.22f))
                    .border(1.5.dp, tint, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.RoundedCorner, null, tint = tint, modifier = Modifier.size(14.dp))
            }
        }
        ConnectButtonStyle.AMOLED -> Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.85f))
                .border(1.5.dp, if (selected) colors.accentConnected else tint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Contrast,
                null,
                tint = if (selected) colors.accentConnected else tint,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun LiveHomeLayoutPreview(
    custom: UiCustomizationPreferences,
    onToggleTimer: () -> Unit,
    onToggleSpeed: () -> Unit,
    onToggleEgress: () -> Unit,
    onToggleServers: () -> Unit,
    onToggleSpeedtest: () -> Unit,
    onToggleBalancerGoal: () -> Unit,
    onToggleBalancerMetric: () -> Unit,
    onToggleBalancerCountry: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val layout = custom.homeLayout

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceElevated.copy(alpha = 0.65f))
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(16.dp))
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = strings.localized("Макет главного экрана (нажмите на блок)", "Home layout preview (tap any block)"),
                color = colors.textSecondary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = strings.localized("ЖИВОЕ", "LIVE"),
                color = colors.accentCyan,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.accentCyan.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            )
        }

        AnimatedVisibility(visible = layout.showSessionTimer) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentConnected.copy(alpha = 0.14f))
                    .border(1.dp, colors.accentConnected.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onToggleTimer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("●", color = colors.accentConnected, fontSize = 8.sp)
                Text(
                    text = strings.localized("Подключено · 00:14:32", "Connected · 00:14:32"),
                    color = colors.textPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        ConnectButtonMiniPreview(style = custom.connectButtonStyle, selected = true)

        val balancerBlocks = listOfNotNull(
            LocalAppResources.current.getString(R.string.bqc_goal_title).takeIf { layout.showBalancerGoal }?.let { it to onToggleBalancerGoal },
            strings.localized("Подбор по", "Rank by").takeIf { layout.showBalancerMetric }?.let { it to onToggleBalancerMetric },
            strings.localized("Приоритет страны", "Preferred country").takeIf { layout.showBalancerCountry }?.let { it to onToggleBalancerCountry }
        )
        if (balancerBlocks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, toggle) in balancerBlocks) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.accentCyan.copy(alpha = 0.12f))
                            .border(1.dp, colors.accentCyan.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = toggle)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        color = colors.textPrimary,
                        fontSize = 10.sp
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (layout.showSpeedCard) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentEmerald.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentEmerald.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleSpeed)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "↓ 42 MB/s · ↑ 11 MB/s",
                        color = colors.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (layout.showEgressLocation) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentViolet.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentViolet.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleEgress)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = strings.localized("🇩🇪 DE · 185.x.x.x", "🇩🇪 DE · 185.x.x.x"),
                        color = colors.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (layout.showQuickServers) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentCyan.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentCyan.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleServers)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = strings.localized("Серверы и профили", "Quick servers"),
                        color = colors.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (layout.showSpeedtest) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentAmber.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentAmber.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onToggleSpeedtest)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = strings.localized("Спидтест", "Speedtest"),
                        color = colors.textPrimary,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomizationToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = LocalAppThemeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(subtitle, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        SplateSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun CustomAccentColorEditor(
    argb: Int,
    isDark: Boolean,
    isRussian: Boolean,
    onColorChange: (Int) -> Unit
) {
    val colors = LocalAppThemeColors.current
    val initialHsl = remember(argb) { argbToHsl(argb) }
    var hue by remember { mutableFloatStateOf(initialHsl[0]) }
    var sat by remember { mutableFloatStateOf(initialHsl[1]) }
    var light by remember { mutableFloatStateOf(initialHsl[2]) }

    LaunchedEffect(argb) {
        val currentComputed = hslToArgb(hue, sat, light)
        if ((currentComputed and 0xFFFFFF) != (argb and 0xFFFFFF)) {
            val next = argbToHsl(argb)
            hue = next[0]
            sat = next[1]
            light = next[2]
        }
    }

    val primaryColor = Color(argb or (0xFF shl 24))
    val secondaryColor = remember(primaryColor, isDark) { deriveHarmonicSecondary(primaryColor, isDark) }
    val hexLabel = remember(argb) { "#%06X".format(argb and 0xFFFFFF) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceElevated.copy(alpha = 0.55f))
            .border(1.dp, colors.borderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp)
            .testTag("custom_accent_picker"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(primaryColor)
                    .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape)
            )
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(secondaryColor)
                    .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (isRussian) "Свой оттенок и градиент" else "Custom accent & gradient",
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = hexLabel,
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        SplateGlassSlider(
            value = hue,
            onValueChange = { nextHue ->
                hue = nextHue
                onColorChange(hslToArgb(hue, sat, light))
            },
            valueRange = 0f..360f,
            label = if (isRussian) "Оттенок" else "Hue",
            valueLabel = "${hue.roundToInt()}°"
        )
        SplateGlassSlider(
            value = sat,
            onValueChange = { nextSat ->
                sat = nextSat
                onColorChange(hslToArgb(hue, sat, light))
            },
            valueRange = 0.20f..1.0f,
            label = if (isRussian) "Насыщенность" else "Saturation",
            valueLabel = "${(sat * 100).roundToInt()}%"
        )
        SplateGlassSlider(
            value = light,
            onValueChange = { nextLight ->
                light = nextLight
                onColorChange(hslToArgb(hue, sat, light))
            },
            valueRange = 0.28f..0.82f,
            label = if (isRussian) "Яркость" else "Lightness",
            valueLabel = "${(light * 100).roundToInt()}%"
        )
    }
}

private fun argbToHsl(argb: Int): FloatArray {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val l = (max + min) * 0.5f
    val d = max - min
    if (d < 1e-4f) return floatArrayOf(190f, 0.7f, l.coerceIn(0.28f, 0.82f))
    val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
    val h = (when (max) {
        r -> (g - b) / d + (if (g < b) 6f else 0f)
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    } * 60f) % 360f
    return floatArrayOf(h, s.coerceIn(0.20f, 1f), l.coerceIn(0.28f, 0.82f))
}

private fun hslToArgb(hue: Float, sat: Float, light: Float): Int {
    val h = ((hue % 360f) + 360f) % 360f
    val s = sat.coerceIn(0f, 1f)
    val l = light.coerceIn(0f, 1f)
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = l - c * 0.5f
    val (rr, gg, bb) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val ri = ((rr + m) * 255f).roundToInt().coerceIn(0, 255)
    val gi = ((gg + m) * 255f).roundToInt().coerceIn(0, 255)
    val bi = ((bb + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
}
