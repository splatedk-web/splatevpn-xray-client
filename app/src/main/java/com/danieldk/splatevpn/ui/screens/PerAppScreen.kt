package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.ui.components.tvFocusOutline

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateIconButton as IconButton
import com.danieldk.splatevpn.ui.components.SplateRadioButton as RadioButton

import com.danieldk.splatevpn.ui.components.SplateButton as Button

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.AppRoutingMode
import com.danieldk.splatevpn.data.AppRoutingSelection
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.ui.components.PageHeader
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.appRouting
import com.danieldk.splatevpn.ui.theme.contentColorOn

data class AppItem(
    val name: String,
    val packageName: String,
    val iconCache: AppIconCache?,
    val isSystem: Boolean = false
) {
    internal val sortName = name.lowercase()
    internal val searchText = "$name $packageName"
}

// One bounded cache per package scan. A manual refresh also invalidates updated icons.
class AppIconCache(private val pm: android.content.pm.PackageManager) {
    private val icons = object : android.util.LruCache<String, Bitmap>(3 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val workers = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)

    fun peek(pkg: String): Bitmap? = icons.get(pkg)

    suspend fun load(pkg: String): Bitmap? = kotlinx.coroutines.withContext(workers) {
        peek(pkg) ?: try {
            drawableToBitmap(pm.getApplicationIcon(pkg)).also { icons.put(pkg, it) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Package removed or unavailable while scrolling.
        }
    }
}

@Composable
internal fun AppItem.rememberIcon(): androidx.compose.ui.graphics.ImageBitmap? {
    val cache = iconCache ?: return null
    val bitmap = remember(cache, packageName) { mutableStateOf(cache.peek(packageName)) }
    LaunchedEffect(cache, packageName) {
        if (bitmap.value == null) bitmap.value = cache.load(packageName)
    }
    val current = bitmap.value
    return remember(current) { current?.asImageBitmap() }
}

@Composable
fun PerAppScreen(viewModel: MainViewModel) {
    val appRouting by viewModel.appRouting.collectAsState()
    val connected by viewModel.isConnected.collectAsState()
    val apps by viewModel.installedApps.collectAsState()
    val loading by viewModel.isLoadingApps.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(Unit) { viewModel.loadInstalledApps(context, forceReload = apps.size <= 1) }
    val routingRegion by viewModel.routingRegion.collectAsState()
    AppRoutingContent(appRouting, connected, apps, loading,
        onRefresh = { viewModel.loadInstalledApps(context, forceReload = true) },
        onApply = viewModel::applyAppRouting,
        routingRegion = routingRegion)
}

@Composable
internal fun AppRoutingContent(
    saved: AppRoutingSelection,
    isConnected: Boolean,
    apps: List<AppItem>,
    isLoadingApps: Boolean,
    onRefresh: () -> Unit,
    onApply: (AppRoutingSelection) -> Unit,
    routingRegion: String = com.danieldk.splatevpn.data.RoutingRegion.RUSSIA.id
) {
    val common = LocalAppStrings.current
    val strings = common.appRouting
    val colors = LocalAppThemeColors.current
    var draftName by rememberSaveable(saved) { mutableStateOf(saved.mode.name) }
    var draftIncluded by rememberSaveable(saved) { mutableStateOf(saved.included.toList()) }
    var draftExcluded by rememberSaveable(saved) { mutableStateOf(saved.excluded.toList()) }
    var search by rememberSaveable { mutableStateOf("") }
    var selectedOnly by rememberSaveable { mutableStateOf(false) }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var modesExpanded by rememberSaveable { mutableStateOf(saved.mode == AppRoutingMode.ALL) }
    val draft = remember(draftName, draftIncluded, draftExcluded) {
        AppRoutingSelection(AppRoutingMode.valueOf(draftName), draftIncluded.toSet(), draftExcluded.toSet())
    }
    val mode = draft.mode
    val selected = draft.packages()
    val appliedPackages = saved.packages()
    val dirty = draft != saved
    val valid = mode.canApply(selected)
    val accent = if (mode == AppRoutingMode.EXCLUDE) colors.accentAmber else colors.accentCyan
    val bottomInset = 8.dp + if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) 0.dp else LocalBottomDockInset.current
    val density = LocalDensity.current
    var actionHeightPx by remember { mutableIntStateOf(0) }
    val listBottomPadding = if (dirty) maxOf(bottomInset + 64.dp, with(density) { actionHeightPx.toDp() } + 16.dp) else bottomInset + 16.dp
    val hasSystemApps = remember(apps) { apps.any { it.isSystem } }
    val ordered = remember(apps, appliedPackages) {
        apps.sortedWith(compareByDescending<AppItem> { it.packageName in appliedPackages }
            .thenBy { it.sortName }.thenBy { it.packageName })
    }
    val searched = remember(ordered, search) {
        if (search.isBlank()) ordered else ordered.filter {
            it.name.contains(search, true) || it.packageName.contains(search, true)
        }
    }
    val matching = remember(searched, showSystem, hasSystemApps, selected, appliedPackages) {
        if (showSystem || !hasSystemApps) searched else searched.filter {
            !it.isSystem || it.packageName in selected || it.packageName in appliedPackages
        }
    }
    val filtered = remember(matching, selected, selectedOnly) {
        if (selectedOnly) matching.filter { it.packageName in selected } else matching
    }
    fun discard() {
        draftName = saved.mode.name
        draftIncluded = saved.included.toList()
        draftExcluded = saved.excluded.toList()
    }
    fun updateSelection(packages: Set<String>) {
        when (mode) {
            AppRoutingMode.INCLUDE -> draftIncluded = packages.toList()
            AppRoutingMode.EXCLUDE -> draftExcluded = packages.toList()
            AppRoutingMode.ALL -> Unit
        }
    }

    val activeRegion = com.danieldk.splatevpn.data.RoutingRegion.fromId(routingRegion)
    val matchedRegionalPackages = remember(apps, activeRegion) {
        if (activeRegion == com.danieldk.splatevpn.data.RoutingRegion.INTERNATIONAL) emptySet()
        else com.danieldk.splatevpn.data.RussianAppsPreset.matchPackagesForRegion(
            apps.map { it.packageName },
            activeRegion
        )
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val twoPane = LocalMainWindowLayout.current == MainWindowLayout.TwoPane && mode != AppRoutingMode.ALL
        val panelWidth = if (twoPane) 1240.dp else 760.dp
        Box(Modifier.widthIn(max = panelWidth).fillMaxSize().imePadding()) {
            val controls: LazyListScope.() -> Unit = {
                item("header") {
                    PageHeader(strings.title, strings.subtitle, trailing = {
                        IconButton(onClick = onRefresh, enabled = !isLoadingApps,
                            modifier = Modifier.size(48.dp).liquidGlass(cornerRadius = 12).tvFocusOutline(!isLoadingApps)) {
                            if (isLoadingApps) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = accent)
                            else Icon(Icons.Default.Refresh, common.refresh, tint = colors.textSecondary)
                        }
                    })
                }
                item("modes") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!modesExpanded) {
                            Row(Modifier.fillMaxWidth().testTag("appModeSelector").liquidGlass(cornerRadius = 16)
                                .tvFocusOutline().clickable(role = Role.Button) { modesExpanded = true }.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(strings.title(mode), color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(strings.description(mode), color = colors.textSecondary, fontSize = 11.sp, lineHeight = 14.sp)
                                }
                                Spacer(Modifier.width(10.dp))
                                Icon(Icons.Default.ExpandMore, strings.changeMode, tint = accent)
                            }
                        } else Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 16).selectableGroup()) {
                            AppRoutingMode.entries.forEachIndexed { index, option ->
                                if (index > 0) HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(horizontal = 14.dp))
                                Row(Modifier.fillMaxWidth().testTag("appMode${option.name}")
                                    .tvFocusOutline().selectable(selected = mode == option, role = Role.RadioButton, onClick = { draftName = option.name; modesExpanded = false })
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = mode == option, onClick = null,
                                        colors = RadioButtonDefaults.colors(selectedColor = accent))
                                    Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(strings.title(option), color = colors.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                        Text(strings.description(option), color = colors.textSecondary, fontSize = 11.sp, lineHeight = 14.sp)
                                    }
                                }
                            }
                        }
                        if (mode == AppRoutingMode.ALL || (mode == AppRoutingMode.INCLUDE && selected.isEmpty())) {
                            Text(
                                text = if (mode == AppRoutingMode.ALL) strings.allNote else strings.emptyInclude,
                                color = if (mode == AppRoutingMode.INCLUDE) colors.accentAmber else colors.textSecondary,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                        }
                    }
                }
                if (matchedRegionalPackages.isNotEmpty()) {
                    item("ru_apps_preset") {
                        val missingRegionalPackages = remember(matchedRegionalPackages, draft.excluded) {
                            matchedRegionalPackages - draft.excluded
                        }
                        val includedRegionalPackages = remember(matchedRegionalPackages, draft.included) {
                            matchedRegionalPackages.intersect(draft.included)
                        }
                        val allRegionalBypassed = when (mode) {
                            AppRoutingMode.INCLUDE -> includedRegionalPackages.isEmpty()
                            AppRoutingMode.EXCLUDE -> missingRegionalPackages.isEmpty()
                            AppRoutingMode.ALL -> false
                        }
                        val presetTitle = when (activeRegion) {
                            com.danieldk.splatevpn.data.RoutingRegion.RUSSIA ->
                                common.localized("РФ-приложения (${matchedRegionalPackages.size})", "Russian apps (${matchedRegionalPackages.size})")
                            com.danieldk.splatevpn.data.RoutingRegion.CHINA ->
                                common.localized("Приложения CN (${matchedRegionalPackages.size})", "Chinese apps (${matchedRegionalPackages.size})")
                            com.danieldk.splatevpn.data.RoutingRegion.IRAN ->
                                common.localized("Приложения IR (${matchedRegionalPackages.size})", "Iranian apps (${matchedRegionalPackages.size})")
                            com.danieldk.splatevpn.data.RoutingRegion.INTERNATIONAL -> ""
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ruAppsPresetCard")
                                .liquidGlass(
                                    cornerRadius = 14,
                                    accentBorder = if (allRegionalBypassed) colors.accentEmerald.copy(alpha = 0.55f) else colors.accentAmber.copy(alpha = 0.45f),
                                    tint = if (allRegionalBypassed) colors.accentEmerald.copy(alpha = 0.08f) else colors.accentAmber.copy(alpha = 0.06f)
                                )
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (allRegionalBypassed) Icons.Default.CheckCircle else Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (allRegionalBypassed) colors.accentEmerald else colors.accentAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Text(presetTitle, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = if (allRegionalBypassed) common.localized("Все уже идут напрямую", "All bypassed")
                                    else common.localized("Пустить напрямую в обход VPN", "Route directly outside VPN"),
                                    color = if (allRegionalBypassed) colors.accentEmerald else colors.textSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            if (!allRegionalBypassed) {
                                Button(
                                    onClick = {
                                        if (mode == AppRoutingMode.INCLUDE) {
                                            draftIncluded = (draft.included - includedRegionalPackages).toList()
                                        } else {
                                            draftName = AppRoutingMode.EXCLUDE.name
                                            modesExpanded = false
                                            draftExcluded = (draft.excluded + matchedRegionalPackages).toList()
                                        }
                                    },
                                    modifier = Modifier.testTag("ruAppsPresetApply"),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colors.accentAmber,
                                        contentColor = colors.onAccent
                                    )
                                ) {
                                    Text(
                                        text = if (mode == AppRoutingMode.INCLUDE) common.localized("Убрать", "Remove")
                                        else common.localized("Исключить", "Exclude"),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
                if (mode != AppRoutingMode.ALL) {
                    item("picker") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .liquidGlass(cornerRadius = 16, innerSheen = true)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(search, onValueChange = { search = it }, singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("appSearch"),
                                placeholder = { Text(common.searchApps, fontSize = 13.sp, color = colors.textSecondary) },
                                leadingIcon = { Icon(Icons.Default.Search, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
                                trailingIcon = { if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(Icons.Default.Close, strings.clearSearch, tint = colors.textSecondary) } },
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent,
                                    unfocusedBorderColor = colors.borderMedium,
                                    focusedContainerColor = colors.surface.copy(alpha = 0.45f),
                                    unfocusedContainerColor = colors.surface.copy(alpha = 0.30f),
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary
                                ))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(strings.selected(selected.size), color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (hasSystemApps) {
                                        FilterChip(
                                            selected = showSystem,
                                            onClick = { showSystem = !showSystem },
                                            modifier = Modifier.height(30.dp).testTag("appShowSystem"),
                                            label = { Text(common.localized("Системные", "System"), fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                containerColor = colors.surface.copy(alpha = 0.45f),
                                                labelColor = colors.textPrimary,
                                                selectedContainerColor = accent.copy(alpha = 0.22f),
                                                selectedLabelColor = accent
                                            )
                                        )
                                    }
                                    FilterChip(
                                        selected = selectedOnly,
                                        onClick = { selectedOnly = !selectedOnly },
                                        modifier = Modifier.height(30.dp),
                                        label = { Text(strings.selectedOnly, fontSize = 11.sp) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            containerColor = colors.surface.copy(alpha = 0.45f),
                                            labelColor = colors.textPrimary,
                                            selectedContainerColor = accent.copy(alpha = 0.22f),
                                            selectedLabelColor = accent
                                        )
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val canSelectAll = matching.any { it.packageName !in selected }
                                Text(
                                    text = if (search.isBlank()) strings.selectAll else strings.selectVisible,
                                    color = if (canSelectAll) accent else colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = canSelectAll) { updateSelection(selected + matching.map { it.packageName }) }
                                        .padding(horizontal = 4.dp, vertical = 3.dp)
                                )
                                Text(
                                    text = strings.clearSelection,
                                    color = if (selected.isNotEmpty()) colors.textSecondary else colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = selected.isNotEmpty()) { updateSelection(emptySet()) }
                                        .padding(horizontal = 4.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
            val appItems: LazyListScope.() -> Unit = {
                if (mode != AppRoutingMode.ALL) {
                    if (isLoadingApps) item("loading") {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = accent, modifier = Modifier.size(28.dp))
                        }
                    } else if (filtered.isEmpty()) item("empty") {
                        Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 14).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(when { search.isNotBlank() -> strings.noMatches; selectedOnly -> strings.noSelected; else -> strings.noApps },
                                color = colors.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)
                            if (selectedOnly || search.isNotBlank()) TextButton(onClick = { selectedOnly = false; search = "" }) { Text(strings.showAll) }
                        }
                    } else items(filtered, key = { "app:${it.packageName}" }) { app ->
                        AppRow(app = app, isChecked = app.packageName in selected,
                            usesVpn = mode.usesVpn(app.packageName, selected), excludeMode = mode == AppRoutingMode.EXCLUDE,
                            onToggle = { updateSelection(if (app.packageName in selected) selected - app.packageName else selected + app.packageName) })
                    }
                }
            }
            val actions: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.fillMaxWidth().onSizeChanged { actionHeightPx = it.height }
                    .padding(start = 16.dp, end = 16.dp, bottom = bottomInset)
                    .background(colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.94f else 0.96f), RoundedCornerShape(16.dp))
                    .liquidGlass(cornerRadius = 16, innerSheen = true, elevated = true, sampleBackdrop = false).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = ::discard, modifier = Modifier.weight(1f).testTag("appRoutingDiscard")) {
                            Text(LocalAppStrings.current.cancel, fontSize = 12.sp)
                        }
                        Button(onClick = { onApply(draft) }, enabled = valid,
                            modifier = Modifier.weight(if (twoPane) 1.6f else 1f).heightIn(min = 48.dp).testTag("appRoutingApply"),
                            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = colors.onAccent)) {
                            Text(
                                text = if (isConnected) {
                                    common.localized("Применить и переподключить", "Apply & reconnect")
                                } else {
                                    strings.apply
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = if (twoPane) 2 else 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            val contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 20.dp,
                bottom = if (twoPane) 16.dp else listBottomPadding
            )
            Row(Modifier.fillMaxSize()) {
                if (twoPane) {
                    Column(Modifier.weight(0.44f).fillMaxHeight()) {
                        LazyColumn(
                            Modifier.weight(1f, fill = false).testTag("appRoutingControls"),
                            contentPadding = contentPadding,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = controls
                        )
                        if (dirty) actions(Modifier)
                    }
                }
                LazyColumn(
                    Modifier.weight(0.56f).fillMaxHeight().testTag("appRoutingList"),
                    contentPadding = contentPadding,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!twoPane) controls()
                    appItems()
                }
            }
            if (dirty && !twoPane) actions(Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
fun AppRow(modifier: Modifier = Modifier, app: AppItem, isChecked: Boolean, usesVpn: Boolean, excludeMode: Boolean, onToggle: () -> Unit) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current.appRouting
    val accent = if (excludeMode) colors.accentAmber else colors.accentCyan
    val borderColor by animateColorAsState(
        targetValue = if (isChecked) accent.copy(alpha = 0.72f) else colors.borderSubtle.copy(alpha = 0.45f),
        animationSpec = tween(180),
        label = "appRowBorder"
    )
    val badgeBg by animateColorAsState(
        targetValue = if (isChecked) accent else colors.surfaceElevated.copy(alpha = 0.7f),
        animationSpec = tween(180),
        label = "appRowCheckBg"
    )
    Row(
        modifier
            .fillMaxWidth()
            .testTag("app:${app.packageName}")
            .liquidGlass(
                cornerRadius = 15,
                innerSheen = isChecked,
                accentBorder = borderColor,
                tint = if (isChecked) accent.copy(alpha = 0.11f) else null
            )
            .tvFocusOutline()
            .toggleable(isChecked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val iconBitmap = app.rememberIcon()
        if (iconBitmap != null) Image(iconBitmap, null, Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)))
        else Box(Modifier.size(38.dp).background(colors.surfaceElevated, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Apps, null, tint = colors.textSecondary, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(app.name, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = strings.destination(usesVpn),
                color = if (isChecked) accent else if (usesVpn) colors.accentCyan else colors.textSecondary,
                fontSize = 11.sp,
                fontWeight = if (isChecked) FontWeight.Medium else FontWeight.Normal,
                lineHeight = 15.sp
            )
            Text(app.packageName, color = colors.textTertiary, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(badgeBg)
                .border(
                    width = if (isChecked) 0.dp else 1.5.dp,
                    color = if (isChecked) accent else colors.borderMedium,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isChecked) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = contentColorOn(accent),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

fun drawableToBitmap(drawable: Drawable, maxSizePx: Int = 96): Bitmap {
    val cap = maxSizePx.coerceAtLeast(32)
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        val src = drawable.bitmap
        if (src.width <= cap && src.height <= cap) return src
        val scale = minOf(cap.toFloat() / src.width, cap.toFloat() / src.height)
        val targetW = (src.width * scale).toInt().coerceAtLeast(1)
        val targetH = (src.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, targetW, targetH, true)
    }
    val rawW = drawable.intrinsicWidth.takeIf { it > 0 } ?: cap
    val rawH = drawable.intrinsicHeight.takeIf { it > 0 } ?: cap
    val scale = if (rawW > cap || rawH > cap) minOf(cap.toFloat() / rawW, cap.toFloat() / rawH) else 1f
    val width = (rawW * scale).toInt().coerceAtLeast(1)
    val height = (rawH * scale).toInt().coerceAtLeast(1)
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
        drawable.setBounds(0, 0, width, height)
        drawable.draw(Canvas(bitmap))
    }
}
