package com.danieldk.splatevpn.ui.screens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.danieldk.splatevpn.ui.components.tvFocusOutline
import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateIconButton as IconButton
import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog
import com.danieldk.splatevpn.ui.components.SplateCheckbox as Checkbox
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.alpha
import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.danieldk.splatevpn.ui.components.frostedGlass
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import com.danieldk.splatevpn.ui.components.sampleGlassBackdrop
import com.danieldk.splatevpn.ui.components.LocalGlassTransparency
import com.danieldk.splatevpn.ui.components.LocalGlassBlurEnabled
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SubscriptionEntity
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.components.tactileClickable
import com.danieldk.splatevpn.ui.theme.*
import com.danieldk.splatevpn.data.LinkParser
import com.danieldk.splatevpn.data.isProtectedWtpn

enum class SubscriptionFramePosition {
    HEADER,
    MIDDLE_NODE,
    LAST_NODE
}

@Composable
internal fun Modifier.subscriptionGroupFrame(
    position: SubscriptionFramePosition,
    accentColor: Color,
    cornerRadius: Dp = 16.dp,
    strokeWidth: Dp = 1.dp
): Modifier {
    val colors = LocalAppThemeColors.current
    val transparency = LocalGlassTransparency.current
    val opacityScale = (1f - transparency * 0.24f).coerceIn(0.74f, 1f)
    val baseSurface = colors.glassSurface.copy(
        alpha = (maxOf(colors.glassSurface.alpha, if (colors.isDark) 0.84f else 0.90f) * opacityScale).coerceIn(0.66f, 0.95f)
    )

    val shape: Shape = when (position) {
        SubscriptionFramePosition.HEADER -> RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius, bottomStart = 0.dp, bottomEnd = 0.dp)
        SubscriptionFramePosition.MIDDLE_NODE -> RectangleShape
        SubscriptionFramePosition.LAST_NODE -> RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = cornerRadius, bottomEnd = cornerRadius)
    }

    val baseBorder = if (colors.isDark) colors.borderSubtle else colors.glassBorderDark
    val frameBorderColor: Color = androidx.compose.ui.graphics.lerp(baseBorder, accentColor, 0.20f).copy(alpha = 0.42f)
    val dividerColor: Color = baseBorder.copy(alpha = 0.20f)

    return this
        .clip(shape)
        .background(baseSurface)
        .drawWithCache {
            val r = cornerRadius.toPx()
            val strokePx = strokeWidth.toPx()
            val halfStroke = strokePx / 2f
            val w = size.width
            val h = size.height

            val left = halfStroke
            val top = halfStroke
            val right = (w - halfStroke).coerceAtLeast(left)
            val bottom = (h - halfStroke).coerceAtLeast(top)

            val strokePath = Path()

            when (position) {
                SubscriptionFramePosition.HEADER -> {
                    strokePath.moveTo(left, h)
                    strokePath.lineTo(left, top + r)
                    strokePath.arcTo(
                        rect = Rect(left, top, left + 2 * r, top + 2 * r),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false
                    )
                    strokePath.lineTo(right - r, top)
                    strokePath.arcTo(
                        rect = Rect(right - 2 * r, top, right, top + 2 * r),
                        startAngleDegrees = 270f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false
                    )
                    strokePath.lineTo(right, h)
                }
                SubscriptionFramePosition.MIDDLE_NODE -> {
                    strokePath.moveTo(left, 0f)
                    strokePath.lineTo(left, h)
                    strokePath.moveTo(right, 0f)
                    strokePath.lineTo(right, h)
                }
                SubscriptionFramePosition.LAST_NODE -> {
                    strokePath.moveTo(left, 0f)
                    strokePath.lineTo(left, bottom - r)
                    strokePath.arcTo(
                        rect = Rect(left, bottom - 2 * r, left + 2 * r, bottom),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = -90f,
                        forceMoveTo = false
                    )
                    strokePath.lineTo(right - r, bottom)
                    strokePath.arcTo(
                        rect = Rect(right - 2 * r, bottom - 2 * r, right, bottom),
                        startAngleDegrees = 90f,
                        sweepAngleDegrees = -90f,
                        forceMoveTo = false
                    )
                    strokePath.lineTo(right, 0f)
                }
            }

            // Delicate specular light matching liquidGlass in GlassEffect
            val strokeStyle = Stroke(width = strokePx)
            if (position == SubscriptionFramePosition.MIDDLE_NODE) {
                return@drawWithCache onDrawWithContent {
                    drawContent()
                    drawPath(strokePath, color = frameBorderColor, style = strokeStyle)
                }
            }

            val specularLight = androidx.compose.ui.graphics.lerp(Color.White, colors.glassSpecular, 0.06f)

            // Subtle surface reflection over the header
            val headerSurfaceSheen = Brush.verticalGradient(
                0f to specularLight.copy(alpha = if (colors.isDark) 0.08f else 0.14f),
                0.24f to specularLight.copy(alpha = if (colors.isDark) 0.02f else 0.04f),
                0.55f to Color.Transparent
            )

            // Delicate top-left corner radial blik (блик) matching collapsed card
            val cornerBlik = Brush.radialGradient(
                listOf(
                    specularLight.copy(alpha = if (colors.isDark) 0.08f else 0.12f),
                    Color.Transparent
                ),
                center = Offset(w * 0.12f, -h * 0.32f),
                radius = minOf(w * 0.85f, h * 1.7f).coerceAtLeast(1f)
            )

            // Delicate hairline edge gleam
            val rimGleam = Brush.linearGradient(
                listOf(
                    specularLight.copy(alpha = 0.09f),
                    specularLight.copy(alpha = 0.02f),
                    specularLight.copy(alpha = 0.06f)
                ),
                start = Offset.Zero,
                end = Offset(w, h)
            )

            // Restrained horizontal top sheen
            val topSheenBrush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.20f to specularLight.copy(alpha = 0.16f),
                0.50f to specularLight.copy(alpha = 0.10f),
                0.80f to specularLight.copy(alpha = 0.03f),
                1f to Color.Transparent
            )

            val topSheenPath = Path().apply {
                moveTo(left + r, top)
                lineTo(right - r, top)
            }

            onDrawWithContent {
                if (position == SubscriptionFramePosition.HEADER) {
                    drawRect(headerSurfaceSheen)
                    drawRect(cornerBlik)
                }

                drawContent()

                when (position) {
                    SubscriptionFramePosition.HEADER -> {
                        drawPath(strokePath, brush = rimGleam, style = Stroke(width = strokePx * 1.5f))
                        drawPath(strokePath, color = frameBorderColor, style = strokeStyle)
                        drawPath(topSheenPath, brush = topSheenBrush, style = Stroke(width = strokePx * 1.2f))
                        drawLine(
                            color = dividerColor,
                            start = Offset(left + 12.dp.toPx(), h - halfStroke),
                            end = Offset(right - 12.dp.toPx(), h - halfStroke),
                            strokeWidth = 0.8.dp.toPx()
                        )
                    }
                    SubscriptionFramePosition.MIDDLE_NODE -> Unit
                    SubscriptionFramePosition.LAST_NODE -> {
                        drawPath(strokePath, brush = rimGleam, style = Stroke(width = strokePx * 1.3f))
                        drawPath(strokePath, color = frameBorderColor, style = strokeStyle)
                    }
                }
            }
        }
}

/**
 * Server list section rendering cards with animated placement and optional subscription grouping
 */
@Composable
internal fun ServerListSection(
    servers: List<ServerNode>,
    selectedServer: ServerNode?,
    isAutoBalancerVisible: Boolean,
    isPinging: Boolean,
    isGrouped: Boolean = false,
    expandedGroups: Set<String> = emptySet(),
    onToggleGroupCollapse: (String) -> Unit = {},
    subscriptions: List<SubscriptionEntity> = emptyList(),
    subscriptionsMap: Map<String, SubscriptionEntity> = emptyMap(),
    unfilteredServersBySubId: Map<String, List<ServerNode>> = emptyMap(),
    onClearFilters: (() -> Unit)? = null,
    onToggleSubEnabled: ((String, Boolean) -> Unit)? = null,
    onToggleSubAutoUpdate: ((String, Boolean) -> Unit)? = null,
    onSubscriptionDetails: (SubscriptionEntity) -> Unit = {},
    onShareSubscription: ((SubscriptionEntity) -> Unit)? = null,
    onDeleteSubscription: ((SubscriptionEntity) -> Unit)? = null,
    onSelectServer: (String) -> Unit,
    onEditServer: (ServerNode) -> Unit,
    onDeleteServer: (ServerNode) -> Unit,
    onQuickDeleteServer: ((ServerNode) -> Unit)? = null,
    onShareServer: (ServerNode) -> Unit = {},
    viewModel: MainViewModel,
    onAddClick: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    selectedIdsForDeletion: Set<String> = emptySet(),
    onToggleSelection: (String) -> Unit = {},
    onEnterSelectionMode: ((String?) -> Unit)? = null,
    folderSelection: Set<String>? = null,
    onStartFolderSelection: ((String) -> Unit)? = null,
    onToggleFolderSelection: (String) -> Unit = {},
    suppressEmptyState: Boolean = false,
    suppressJumpPill: Boolean = false,
    listState: LazyListState,
    topContent: @Composable () -> Unit = {},
    bottomContent: @Composable () -> Unit = {}
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val pingResources = com.danieldk.splatevpn.ui.theme.LocalAppResources.current
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val disabledNodeIds by viewModel.disabledServerIds.collectAsState()
    val favoriteIds by viewModel.favoriteServerIds.collectAsState()
    val candidateMeasurements by viewModel.candidateMeasurements.collectAsState()
    val updatingIds by viewModel.updatingSubscriptionIds.collectAsState()
    val pingMode by viewModel.pingMode.collectAsState()
    val isRealDelay = pingMode.lowercase() in listOf("real_delay", "http", "real")

    val showEmptyState = servers.isEmpty() && (!isGrouped || subscriptions.isEmpty()) && !suppressEmptyState

    if (showEmptyState) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("serverNodesList"),
            state = listState,
            contentPadding = PaddingValues(top = 8.dp, bottom = 58.dp + LocalBottomDockInset.current)
        ) {
            item(key = "server_list_top") { topContent() }
            item(key = "server_list_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 32.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 20, innerSheen = true, elevated = true)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .liquidGlass(
                                    cornerRadius = 18,
                                    innerSheen = true,
                                    accentBorder = colors.accentCyan.copy(alpha = 0.5f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudQueue,
                                contentDescription = null,
                                tint = colors.accentCyan,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        Text(
                            text = strings.noServersFound,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )

                        Text(
                            text = strings.emptyServersHint,
                            color = colors.textSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )

                        if (onAddClick != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(colors.accentCyan, colors.accentCyan.copy(alpha = 0.85f))
                                        )
                                    )
                                    .tactileClickable(targetScale = 0.95f) {
                                        onAddClick()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        tint = LocalAppThemeColors.current.onAccent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = strings.emptyServersCta,
                                        color = LocalAppThemeColors.current.onAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item(key = "server_list_bottom", contentType = "footer") { bottomContent() }
        }
    } else {
        val activePingIds by viewModel.activePingIds.collectAsState()
        val activePingFolderId by viewModel.activePingFolderId.collectAsState()
        // ServersScreen already deduplicates by id on Dispatchers.Default; avoid re-allocating a HashSet on UI thread.
        val distinctServers = servers
        val retentionNow = remember(distinctServers, disabledNodeIds) { System.currentTimeMillis() }

        val groupedServers by produceState<List<ServerGroup>>(
            emptyList(), distinctServers, subscriptions, subscriptionsMap, unfilteredServersBySubId, isGrouped, strings
        ) {
            value = withContext(Dispatchers.Default) {
                if (isGrouped) buildServerGroups(distinctServers, subscriptions, subscriptionsMap, unfilteredServersBySubId, strings)
                else emptyList()
            }
        }

        var menuServer by remember { mutableStateOf<ServerNode?>(null) }
        val pingProgress by viewModel.pingProgress.collectAsState()
        val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
        val jumpScope = rememberCoroutineScope()
        var pendingJumpServerId by remember { mutableStateOf<String?>(null) }

        val indexLookup = remember(
            isGrouped, groupedServers, expandedGroups, distinctServers,
            subscriptionsMap, disabledNodeIds, isAutoBalancerVisible
        ) {
            val serverToIdx = HashMap<String, Int>(distinctServers.size.coerceAtLeast(8))
            val anchors = mutableListOf<Pair<Int, String>>()
            var cursor = 1 + if (isAutoBalancerVisible) 1 else 0
            if (isGrouped) {
                groupedServers.forEach { group ->
                    val isCollapsed = group.id !in expandedGroups
                    val subEntity = group.subId?.let { subscriptionsMap[it] }
                    val isSubEnabled = if (group.isPersonal) viewModel.isPersonalFolderEnabled(disabledNodeIds) else subEntity?.enabled ?: true
                    val hasVisibleServers = !isCollapsed && isSubEnabled && group.servers.isNotEmpty()
                    val hasStatusFooter = !isCollapsed && subEntity != null && (!isSubEnabled || group.servers.isEmpty())
                    val isExpandedFrame = hasVisibleServers || hasStatusFooter
                    anchors += cursor to group.title
                    cursor += 1 // group_header
                    if (isExpandedFrame) {
                        if (hasStatusFooter) {
                            cursor += 1
                        } else {
                            group.servers.forEach { server ->
                                serverToIdx[server.id] = cursor
                                cursor += 1
                            }
                        }
                        cursor += 1 // group_spacer
                    }
                }
            } else {
                distinctServers.forEachIndexed { idx, server ->
                    val rowIdx = cursor + idx
                    serverToIdx[server.id] = rowIdx
                    if (idx % 12 == 0) anchors += rowIdx to server.name.take(18)
                }
            }
            serverToIdx to anchors.toList()
        }
        val serverIndexMap = indexLookup.first
        val sectionAnchors = indexLookup.second

        LaunchedEffect(pendingJumpServerId, serverIndexMap) {
            val targetId = pendingJumpServerId ?: return@LaunchedEffect
            val targetIdx = serverIndexMap[targetId] ?: return@LaunchedEffect
            pendingJumpServerId = null
            jumpScope.launch {
                listState.animateScrollToItem((targetIdx - 1).coerceAtLeast(0))
            }
        }

        val itemSpring = remember {
            spring<IntOffset>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        }
        val fadeSpring = remember {
            spring<Float>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        }

        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("serverNodesList"),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(if (isGrouped) 0.dp else 8.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 58.dp + LocalBottomDockInset.current)
        ) {
            item(key = "server_list_preamble", contentType = "preamble") {
                topContent()
                if (isGrouped) Spacer(Modifier.height(8.dp))
            }
            if (isAutoBalancerVisible) {
                item(key = "auto_balancer_item", contentType = "balancer") {
                    val isAutoSelect by viewModel.isAutoSelect.collectAsState()
                    AutoBalancerCard(
                        isAutoSelect = isAutoSelect,
                        isPinging = isPinging,
                        activeServerName = selectedServer?.name,
                        activeServerPing = selectedServer?.ping ?: 0L,
                        onToggle = {
                            viewModel.toggleAutoSelectServer { best ->
                                if (best != null) {
                                    Toast.makeText(context, String.format(strings.autoSelectSelected, best.name), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    )
                    if (isGrouped) Spacer(Modifier.height(8.dp))
                }
            }

            if (isGrouped) {
                groupedServers.forEach { group ->
                    val isCollapsed = group.id !in expandedGroups
                    val subEntity = group.subId?.let { subscriptionsMap[it] }
                    val isSubEnabled = if (group.isPersonal) viewModel.isPersonalFolderEnabled(disabledNodeIds) else subEntity?.enabled ?: true
                    val folderId = if (group.isPersonal) PERSONAL_SERVER_FOLDER else group.id
                    val folderStatus = resolveSubscriptionFolderStatus(
                        isEnabled = isSubEnabled,
                        visibleNodeCount = group.servers.size,
                        totalNodeCount = group.totalNodeCount
                    )
                    val hasVisibleServers = !isCollapsed && isSubEnabled && group.servers.isNotEmpty()
                    val hasStatusFooter = !isCollapsed && subEntity != null && folderStatus != SubscriptionFolderStatus.NONE
                    val isExpandedFrame = hasVisibleServers || hasStatusFooter
                    val groupAccent = if (!isSubEnabled) colors.textTertiary
                        else if (group.id == activePingFolderId) colors.accentCyan
                        else if (group.isPersonal) colors.accentEmerald
                        else if (group.isPreset) colors.accentCyan
                        else colors.accentAmber
                    val allGroupServers = when {
                        group.subId != null -> unfilteredServersBySubId[group.subId] ?: group.servers
                        group.isPersonal -> unfilteredPersonalServers(unfilteredServersBySubId).ifEmpty { group.servers }
                        else -> group.servers
                    }
                    val refreshGroup: () -> Unit = {
                        group.subId?.let { id ->
                            viewModel.updateSubscription(id) { result ->
                                result.onSuccess { count ->
                                    Toast.makeText(context, String.format(strings.subUpdatedSuccess, count), Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(context, String.format(strings.errorPrefix, err.message ?: ""), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    val pingGroup: () -> Unit = {
                        val targets = resolveFolderPingTargets(group, unfilteredServersBySubId, disabledNodeIds)
                        if (targets.isNotEmpty()) {
                            viewModel.testFoldersPing(listOf(group.id to targets)) { summary ->
                                Toast.makeText(
                                    context,
                                    pingResources.getString(
                                        com.danieldk.splatevpn.R.string.server_ping_result,
                                        group.title,
                                        summary.checked,
                                        summary.available
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }

                    if (!isExpandedFrame) {
                        item(key = "group_header_${group.id}", contentType = "header") {
                            val itemModifier = if (animationsEnabled) {
                                Modifier.animateItem(
                                    fadeInSpec = fadeSpring,
                                    placementSpec = itemSpring,
                                    fadeOutSpec = fadeSpring
                                )
                            } else Modifier
                            Box(modifier = itemModifier.fillMaxWidth()) {
                                SubscriptionGroupHeader(
                                    group = group,
                                    subscription = subEntity,
                                    onDetails = { subEntity?.let(onSubscriptionDetails) },
                                    isUpdating = group.subId in updatingIds,
                                    onRefresh = refreshGroup,
                                    isCollapsed = true,
                                    isEnabled = isSubEnabled,
                                    isPinging = isPinging && (group.id == activePingFolderId || allGroupServers.any { it.id in activePingIds }),
                                    pingProgress = pingProgress,
                                    pingEnabled = !isPinging,
                                    onPing = pingGroup,
                                    onStopPing = viewModel::cancelPingChecks,
                                    folderSelected = folderSelection?.contains(folderId),
                                    onStartFolderSelection = onStartFolderSelection?.let { enter -> { enter(folderId) } },
                                    onToggleFolderSelection = { onToggleFolderSelection(folderId) },
                                    onToggleCollapse = { onToggleGroupCollapse(group.id) },
                                    onToggleEnabled = if (group.subId != null && onToggleSubEnabled != null) {
                                        { enabled -> onToggleSubEnabled(group.subId, enabled) }
                                    } else if (group.isPersonal) { enabled -> viewModel.setPersonalFolderEnabled(enabled) } else null,
                                    onToggleAutoUpdate = if (group.subId != null && onToggleSubAutoUpdate != null) {
                                        { auto -> onToggleSubAutoUpdate(group.subId, auto) }
                                    } else null,
                                    onShare = if (subEntity != null && onShareSubscription != null) {
                                        { onShareSubscription(subEntity) }
                                    } else null,
                                    onDelete = if (subEntity != null && onDeleteSubscription != null) {
                                        { onDeleteSubscription(subEntity) }
                                    } else null,
                                    onStartBatchDelete = if (group.isPersonal && onEnterSelectionMode != null && !selectionMode) {
                                        { onEnterSelectionMode(null) }
                                    } else null,
                                    inGroupFrame = false
                                )
                            }
                            Spacer(itemModifier.height(8.dp))
                        }
                    } else {
                        item(key = "group_header_${group.id}", contentType = "header") {
                            val itemModifier = if (animationsEnabled) {
                                Modifier.animateItem(
                                    fadeInSpec = fadeSpring,
                                    placementSpec = itemSpring,
                                    fadeOutSpec = fadeSpring
                                )
                            } else Modifier
                            Box(
                                modifier = itemModifier
                                    .fillMaxWidth()
                                    .subscriptionGroupFrame(
                                        position = SubscriptionFramePosition.HEADER,
                                        accentColor = groupAccent
                                    )
                            ) {
                                SubscriptionGroupHeader(
                                    group = group,
                                    subscription = subEntity,
                                    onDetails = { subEntity?.let(onSubscriptionDetails) },
                                    isUpdating = group.subId in updatingIds,
                                    onRefresh = refreshGroup,
                                    isCollapsed = false,
                                    isEnabled = isSubEnabled,
                                    isPinging = isPinging && (group.id == activePingFolderId || allGroupServers.any { it.id in activePingIds }),
                                    pingProgress = pingProgress,
                                    pingEnabled = !isPinging,
                                    onPing = pingGroup,
                                    onStopPing = viewModel::cancelPingChecks,
                                    folderSelected = folderSelection?.contains(folderId),
                                    onStartFolderSelection = onStartFolderSelection?.let { enter -> { enter(folderId) } },
                                    onToggleFolderSelection = { onToggleFolderSelection(folderId) },
                                    onToggleCollapse = { onToggleGroupCollapse(group.id) },
                                    onToggleEnabled = if (group.subId != null && onToggleSubEnabled != null) {
                                        { enabled -> onToggleSubEnabled(group.subId, enabled) }
                                    } else if (group.isPersonal) { enabled -> viewModel.setPersonalFolderEnabled(enabled) } else null,
                                    onToggleAutoUpdate = if (group.subId != null && onToggleSubAutoUpdate != null) {
                                        { auto -> onToggleSubAutoUpdate(group.subId, auto) }
                                    } else null,
                                    onShare = if (subEntity != null && onShareSubscription != null) {
                                        { onShareSubscription(subEntity) }
                                    } else null,
                                    onDelete = if (subEntity != null && onDeleteSubscription != null) {
                                        { onDeleteSubscription(subEntity) }
                                    } else null,
                                    onStartBatchDelete = if (group.isPersonal && onEnterSelectionMode != null && !selectionMode) {
                                        { onEnterSelectionMode(null) }
                                    } else null,
                                    inGroupFrame = true
                                )
                            }
                        }

                        val statusSub = if (hasStatusFooter) subEntity else null
                        if (statusSub != null) {
                            item(key = "group_status_${group.id}", contentType = "group_status") {
                                val itemModifier = if (animationsEnabled) {
                                    Modifier.animateItem(
                                        fadeInSpec = fadeSpring,
                                        placementSpec = itemSpring,
                                        fadeOutSpec = fadeSpring
                                    )
                                } else Modifier
                                Row(
                                    modifier = itemModifier
                                        .fillMaxWidth()
                                        .subscriptionGroupFrame(
                                            position = SubscriptionFramePosition.LAST_NODE,
                                            accentColor = groupAccent
                                        )
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    val statusIcon = when (folderStatus) {
                                        SubscriptionFolderStatus.DISABLED -> Icons.Default.VisibilityOff
                                        SubscriptionFolderStatus.FILTERED_EMPTY -> Icons.Default.FilterAlt
                                        SubscriptionFolderStatus.EMPTY, SubscriptionFolderStatus.NONE -> Icons.Default.CloudOff
                                    }
                                    val statusTint = if (folderStatus == SubscriptionFolderStatus.FILTERED_EMPTY) {
                                        colors.accentCyan
                                    } else {
                                        colors.textTertiary
                                    }
                                    val statusText = when (folderStatus) {
                                        SubscriptionFolderStatus.DISABLED ->
                                            pingResources.getString(com.danieldk.splatevpn.R.string.server_sub_disabled_hint)
                                        SubscriptionFolderStatus.FILTERED_EMPTY ->
                                            pingResources.getString(
                                                com.danieldk.splatevpn.R.string.server_sub_filtered_empty_hint,
                                                group.totalNodeCount
                                            )
                                        SubscriptionFolderStatus.EMPTY, SubscriptionFolderStatus.NONE ->
                                            pingResources.getString(com.danieldk.splatevpn.R.string.server_sub_empty_hint)
                                    }
                                    Icon(
                                        imageVector = statusIcon,
                                        contentDescription = null,
                                        tint = statusTint,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = statusText,
                                        color = colors.textSecondary,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    when (folderStatus) {
                                        SubscriptionFolderStatus.DISABLED -> if (onToggleSubEnabled != null) {
                                            TextButton(onClick = { onToggleSubEnabled(statusSub.id, true) }) {
                                                Text(
                                                    pingResources.getString(com.danieldk.splatevpn.R.string.server_sub_enable_short),
                                                    color = colors.accentCyan,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                        SubscriptionFolderStatus.FILTERED_EMPTY -> if (onClearFilters != null) {
                                            TextButton(
                                                onClick = onClearFilters,
                                                modifier = Modifier.testTag("folderResetFilters:${group.id}")
                                            ) {
                                                Text(
                                                    pingResources.getString(com.danieldk.splatevpn.R.string.server_filter_reset_short),
                                                    color = colors.accentCyan,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                        SubscriptionFolderStatus.EMPTY -> {
                                            TextButton(
                                                onClick = refreshGroup,
                                                enabled = statusSub.id !in updatingIds
                                            ) {
                                                Text(
                                                    strings.refresh,
                                                    color = colors.accentAmber,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                        SubscriptionFolderStatus.NONE -> Unit
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(
                                items = group.servers,
                                key = { _, server -> server.id },
                                contentType = { _, _ -> "server_node" }
                            ) { index, server ->
                                val isLast = index == group.servers.lastIndex
                                val framePos = if (isLast) SubscriptionFramePosition.LAST_NODE else SubscriptionFramePosition.MIDDLE_NODE
                                val topPad = if (index == 0) 6.dp else 3.dp
                                val bottomPad = if (isLast) 8.dp else 3.dp
                                val itemModifier = if (animationsEnabled && group.servers.size <= 40) {
                                    Modifier.animateItem(
                                        fadeInSpec = fadeSpring,
                                        placementSpec = itemSpring,
                                        fadeOutSpec = fadeSpring
                                    )
                                } else Modifier
                                Box(
                                    modifier = itemModifier
                                        .fillMaxWidth()
                                        .subscriptionGroupFrame(
                                            position = framePos,
                                            accentColor = groupAccent
                                        )
                                        .padding(
                                            start = 8.dp,
                                            end = 8.dp,
                                            top = topPad,
                                            bottom = bottomPad
                                        )
                                ) {
                                    ServerCard(
                                        server = server,
                                        verifiedCountryCode = com.danieldk.splatevpn.data.ExitCountry.normalize(candidateMeasurements[server.id]?.country),
                                        verifiedGoals = candidateMeasurements[server.id]?.passedGoals.orEmpty(),
                                        nodeEnabled = viewModel.isNodeEnabled(server, disabledNodeIds, retentionNow),
                                        isSelected = selectedServer?.id == server.id,
                                        isFavorite = server.id in favoriteIds,
                                        onToggleFavorite = { viewModel.toggleFavoriteServer(server.id) },
                                        isTestingPing = server.id in activePingIds,
                                        onTestPing = {
                                            viewModel.testServerPing(server) { delay ->
                                                val modeDesc = if (isRealDelay) "Real Delay (HTTP 204)" else "TCP Ping"
                                                if (delay > 0) {
                                                    Toast.makeText(context, "«${server.name}»: $modeDesc $delay ms", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        String.format(
                                                            strings.localized("«%s»: Ошибка (%s недоступен)", "\"%s\": Error (%s unavailable)"),
                                                            server.name,
                                                            modeDesc
                                                        ),
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        },
                                        onSelect = { onSelectServer(server.id) },
                                        onEdit = { onEditServer(server) },
                                        onSwipeDelete = if (group.isPersonal && onQuickDeleteServer != null) {
                                            { onQuickDeleteServer(server) }
                                        } else null,
                                        protectedSource = isProtectedWtpn(server.subId, subscriptionsMap[server.subId]?.url),
                                        onMoreMenu = { menuServer = server },
                                        inGroup = true,
                                        selectionMode = selectionMode,
                                        isMarkedForDeletion = server.id in selectedIdsForDeletion,
                                        onToggleSelection = { onToggleSelection(server.id) },
                                        onLongClick = {
                                            if (group.isPersonal && onEnterSelectionMode != null) onEnterSelectionMode(server.id)
                                            else menuServer = server
                                        }
                                    )
                                }
                            }
                        }

                        item(key = "group_spacer_${group.id}", contentType = "spacer") {
                            val itemModifier = if (animationsEnabled) {
                                Modifier.animateItem(
                                    fadeInSpec = fadeSpring,
                                    placementSpec = itemSpring,
                                    fadeOutSpec = fadeSpring
                                )
                            } else Modifier
                            Spacer(itemModifier.height(10.dp))
                        }
                    }
                }
            } else {
                items(
                    items = distinctServers,
                    key = { it.id },
                    contentType = { "server_node" }
                ) { server ->
                    ServerCard(
                        server = server,
                        verifiedCountryCode = com.danieldk.splatevpn.data.ExitCountry.normalize(candidateMeasurements[server.id]?.country),
                        verifiedGoals = candidateMeasurements[server.id]?.passedGoals.orEmpty(),
                        nodeEnabled = viewModel.isNodeEnabled(server, disabledNodeIds, retentionNow) && subscriptionsMap[server.subId]?.enabled != false,

                        isSelected = selectedServer?.id == server.id,
                        isFavorite = server.id in favoriteIds,
                        onToggleFavorite = { viewModel.toggleFavoriteServer(server.id) },
                        isTestingPing = server.id in activePingIds,
                        onTestPing = {

                            viewModel.testServerPing(server) { delay ->

                                val modeDesc = if (isRealDelay) "Real Delay (HTTP 204)" else "TCP Ping"
                                if (delay > 0) {
                                    Toast.makeText(context, "«${server.name}»: $modeDesc $delay ms", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        String.format(
                                            strings.localized("«%s»: Ошибка (%s недоступен)", "\"%s\": Error (%s unavailable)"),
                                            server.name,
                                            modeDesc
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        onSelect = { onSelectServer(server.id) },
                        onEdit = { onEditServer(server) },
                        onSwipeDelete = if (com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(server) && onQuickDeleteServer != null) {
                            { onQuickDeleteServer(server) }
                        } else null,
                                protectedSource = isProtectedWtpn(server.subId, subscriptionsMap[server.subId]?.url),
                        onMoreMenu = { menuServer = server },
                        selectionMode = selectionMode,
                        isMarkedForDeletion = server.id in selectedIdsForDeletion,
                        onToggleSelection = { onToggleSelection(server.id) },
                        onLongClick = {
                            if (com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(server) && onEnterSelectionMode != null) {
                                onEnterSelectionMode(server.id)
                            } else menuServer = server
                        }
                    )
                }
            }
            item(key = "server_list_bottom", contentType = "footer") {
                bottomContent()
            }
        }

        // Fast-scroll vertical thumb + folder/position bubble (activates on long lists >= 18 items)
        FastScrollOverlay(
            listState = listState,
            sectionAnchors = sectionAnchors,
            bottomInset = LocalBottomDockInset.current,
            modifier = Modifier.matchParentSize()
        )

        // Floating pill to jump directly to the currently selected server when scrolled away
        val selectedId = selectedServer?.id
        val selectedInList = remember(selectedId, distinctServers) {
            selectedId != null && distinctServers.any { it.id == selectedId }
        }
        val isSelectedVisible by remember(selectedId) {
            derivedStateOf {
                selectedId != null && listState.layoutInfo.visibleItemsInfo.any { it.key == selectedId }
            }
        }
        val showJumpPill = selectedInList && !isSelectedVisible && !selectionMode && folderSelection == null && !suppressJumpPill
        val pingFolderIndex = groupedServers.indexOfFirst { it.id == activePingFolderId }
        val pingFolder = groupedServers.getOrNull(pingFolderIndex)
        val pingFolderAnchor = sectionAnchors.getOrNull(pingFolderIndex)?.first
        if (pingFolder != null && pingFolderAnchor != null && !selectionMode && folderSelection == null) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 14.dp + LocalBottomDockInset.current)
                    .widthIn(max = 245.dp)
                    .heightIn(min = 44.dp)
                    .testTag("jumpToPingFolder")
                    .frostedGlass(cornerRadius = 22.dp, elevation = 8.dp)
                    .border(1.dp, colors.accentCyan.copy(alpha = 0.4f), RoundedCornerShape(22.dp))
                    .tvFocusOutline()
                    .clickable(
                        onClickLabel = strings.localized("Перейти к проверяемой папке", "Jump to the folder being tested"),
                        role = Role.Button
                    ) {
                        if (pingFolder.id !in expandedGroups) onToggleGroupCollapse(pingFolder.id)
                        jumpScope.launch { listState.animateScrollToItem(pingFolderAnchor) }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.NetworkCheck, null, tint = colors.accentCyan, modifier = Modifier.size(17.dp))
                Text(
                    strings.localized("Пинг · %s", "Ping · %s").format(pingFolder.title),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        AnimatedVisibility(
            visible = showJumpPill,
            enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.85f),
            exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.85f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 14.dp + LocalBottomDockInset.current)
        ) {
            val activeNode = selectedServer ?: return@AnimatedVisibility
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .testTag("jumpToSelectedServer")
                    .frostedGlass(cornerRadius = 21.dp, elevation = 8.dp)
                    .border(1.dp, colors.accentCyan.copy(alpha = 0.4f), CircleShape)
                    .tactileClickable(targetScale = 0.94f) {
                        val groupId = if (com.danieldk.splatevpn.data.QuickServerSelection.isPersonal(activeNode)) {
                            "personal"
                        } else {
                            activeNode.subId
                        }
                        if (isGrouped && groupId.isNotBlank() && groupId !in expandedGroups) {
                            onToggleGroupCollapse(groupId)
                        }
                        val immediateIdx = serverIndexMap[activeNode.id]
                        if (immediateIdx != null) {
                            jumpScope.launch { listState.animateScrollToItem((immediateIdx - 1).coerceAtLeast(0)) }
                        } else {
                            pendingJumpServerId = activeNode.id
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.MyLocation,
                    contentDescription = strings.localized("Перейти к выбранному серверу", "Jump to active server"),
                    tint = colors.accentCyan,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        }

        // Hoisted Single Action Dialog for selected server (eliminates 200 embedded DropdownMenus)
        val currentServer = menuServer
        if (currentServer != null) {
            val protected = isProtectedWtpn(currentServer.subId, subscriptionsMap[currentServer.subId]?.url)
            AlertDialog(
                onDismissRequest = { menuServer = null },
                title = {
                    com.danieldk.splatevpn.ui.components.SplateDialogHeader(
                        title = serverManagementName(currentServer),
                        subtitle = "${currentServer.protocol.uppercase()} · ${currentServer.address}:${currentServer.port}",
                        icon = Icons.Default.Dns,
                        accent = colors.accentCyan,
                        onClose = { menuServer = null },
                        closeContentDescription = strings.cancel
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!protected) {
                            com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                                title = strings.copyLink,
                                icon = Icons.Default.ContentCopy,
                                accent = colors.accentCyan,
                                onClick = {
                                    val link = currentServer.rawLink.ifBlank { LinkParser.toShareLink(currentServer) }
                                    clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(link))
                                    Toast.makeText(context, strings.linkCopied, Toast.LENGTH_SHORT).show()
                                    menuServer = null
                                }
                            )
                            com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                                title = strings.shareAction,
                                icon = Icons.Default.QrCode2,
                                accent = colors.accentAmber,
                                showChevron = true,
                                onClick = {
                                    val s = currentServer
                                    menuServer = null
                                    onShareServer(s)
                                }
                            )
                        }
                        val isPersonalServer = currentServer.subId.isBlank() || currentServer.subId == "custom" || currentServer.subId == "builtin"
                        if (isPersonalServer && onEnterSelectionMode != null && !selectionMode) {
                            com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                                title = strings.localized("Выбрать для удаления", "Select to delete"),
                                icon = Icons.Default.Checklist,
                                accent = colors.accentAmber,
                                onClick = {
                                    val id = currentServer.id
                                    menuServer = null
                                    onEnterSelectionMode(id)
                                }
                            )
                        }
                        val nodeEnabled = currentServer.id !in disabledNodeIds
                        val toggleLabel = if (nodeEnabled) strings.localized("Отключить сервер", "Disable server")
                            else strings.localized("Включить сервер", "Enable server")
                        com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                            title = toggleLabel,
                            icon = if (nodeEnabled) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            accent = if (nodeEnabled) colors.textSecondary else colors.accentEmerald,
                            onClick = {
                                viewModel.setServerEnabled(currentServer.id, !nodeEnabled)
                                menuServer = null
                            }
                        )
                        com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                            title = strings.delete,
                            icon = Icons.Default.DeleteOutline,
                            accent = colors.accentCrimson,
                            titleColor = colors.accentCrimson,
                            onClick = {
                                menuServer = null
                                onDeleteServer(currentServer)
                            }
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { menuServer = null }) {
                        Text(strings.cancel, color = colors.textSecondary)
                    }
                },
                containerColor = colors.surfaceElevated,
                shape = RoundedCornerShape(24.dp)
            )
        }
    }
}

/** Compact identity and metadata rows; long names can use a second line. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ServerCard(
    modifier: Modifier = Modifier,
    server: ServerNode,
    isSelected: Boolean,
    isFavorite: Boolean = false,
    verifiedCountryCode: String? = null,
    verifiedGoals: Set<com.danieldk.splatevpn.data.BalancerGoal> = emptySet(),
    onToggleFavorite: (() -> Unit)? = null,
    isTestingPing: Boolean = false,
    onTestPing: () -> Unit = {},
    onSelect: () -> Unit,
    nodeEnabled: Boolean = true,
    onEdit: () -> Unit,
    onSwipeDelete: (() -> Unit)? = null,
    onMoreMenu: () -> Unit,
    protectedSource: Boolean = isProtectedWtpn(server.subId),
    inGroup: Boolean = false,
    selectionMode: Boolean = false,
    isMarkedForDeletion: Boolean = false,
    onToggleSelection: () -> Unit = {},
    onLongClick: (() -> Unit)? = null
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val haptic = LocalHapticFeedback.current
    val swipeScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 64.dp.toPx() }
    val maxSwipePx = with(density) { 92.dp.toPx() }
    val swipeOffset = remember(server.id) { Animatable(0f) }
    var dragTarget by remember(server.id) { mutableFloatStateOf(0f) }
    var hapticArmed by remember(server.id) { mutableStateOf(false) }
    val hasLeftAction = true
    val draggableState = rememberDraggableState { delta ->
        if (selectionMode) return@rememberDraggableState
        val minDrag = if (hasLeftAction) -maxSwipePx else 0f
        val next = (dragTarget + delta).coerceIn(minDrag, maxSwipePx)
        dragTarget = next
        val crossed = abs(next) >= swipeThresholdPx
        if (crossed && !hapticArmed) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            hapticArmed = true
        } else if (!crossed && hapticArmed) {
            hapticArmed = false
        }
        swipeScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            swipeOffset.snapTo(next)
        }
    }
    val (displayName, description) = remember(server.protocol, server.name, server.rawLink, server.fullConfigJson) {
        val hasJsonDesc = server.fullConfigJson?.contains("serverDescription") == true
        val hasLinkDesc = server.name.contains("?serverDescription=") || server.rawLink.contains("?serverDescription=")
        when {
            !hasJsonDesc && !hasLinkDesc -> server.name to null
            server.protocol.equals("vless", ignoreCase = true) -> {
                val (name, legacyDescription) = LinkParser.splitVlessLabel(server.name)
                name to (LinkParser.vlessServerDescription(server.rawLink) ?: legacyDescription
                    ?: LinkParser.jsonServerDescription(server.fullConfigJson))
            }
            else -> server.name to LinkParser.jsonServerDescription(server.fullConfigJson)
        }
    }
    val protoColor = getProtocolColor(server.protocol, colors)
    val origin = remember(server.subId, server.subName, strings) {
        val isPreset = server.subId in com.danieldk.splatevpn.SplateConstants.PRESET_SUB_IDS
        val isFromSubscription = server.subId.isNotBlank() && server.subId !in setOf("custom", "builtin")
        when {
            isPreset -> String.format(strings.uiPresetTag, subscriptionDisplayName(server.subId, server.subName, strings).ifBlank { "VPN" })
            isFromSubscription -> String.format(strings.uiSubscriptionTag, subscriptionDisplayName(server.subId, server.subName, strings).ifBlank { "PRO" })
            else -> strings.uiPersonalTag
        }
    }
    val cardRadius = if (inGroup) 14 else 18
    val cardBorder = when {
        selectionMode && isMarkedForDeletion -> colors.accentCrimson.copy(alpha = 0.75f)
        isTestingPing -> colors.accentAmber
        isSelected -> colors.accentCyan
        else -> null
    }
    val cardModifier = Modifier
        .fillMaxWidth()
        .offset { IntOffset(swipeOffset.value.roundToInt(), 0) }
        .liquidGlass(
            cornerRadius = cardRadius,
            accentBorder = cardBorder,
            elevated = inGroup,
            innerSheen = true,
            sampleBackdrop = false
        )
        .alpha(if (nodeEnabled || selectionMode) 1f else .55f)
        .tvFocusOutline()
        .then(
            when {
                selectionMode -> Modifier.clickable(role = Role.Checkbox, onClick = onToggleSelection)
                onLongClick != null -> Modifier.combinedClickable(
                    onClick = { if (nodeEnabled) onSelect() },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    }
                )
                else -> Modifier.clickable(enabled = nodeEnabled, onClick = onSelect)
            }
        )
        .padding(horizontal = 12.dp, vertical = 8.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(cardRadius.dp))
            .draggable(
                state = draggableState,
                orientation = Orientation.Horizontal,
                enabled = !selectionMode,
                onDragStarted = {
                    dragTarget = swipeOffset.value
                },
                onDragStopped = {
                    val releasedAt = dragTarget
                    dragTarget = 0f
                    hapticArmed = false
                    swipeScope.launch {
                        swipeOffset.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = 420f))
                    }
                    when {
                        releasedAt >= swipeThresholdPx -> (onToggleFavorite ?: onTestPing).invoke()
                        releasedAt <= -swipeThresholdPx && onSwipeDelete != null -> onSwipeDelete()
                        releasedAt <= -swipeThresholdPx -> onMoreMenu()
                    }
                }
            )
    ) {
        // Quantize swipe offset to discrete visual states so ServerCard only recomposes on threshold crossings.
        val swipeVisualState by remember(swipeThresholdPx) {
            derivedStateOf {
                val x = swipeOffset.value
                when {
                    x >= swipeThresholdPx -> 2
                    x > 2f -> 1
                    x <= -swipeThresholdPx -> -2
                    x < -2f -> -1
                    else -> 0
                }
            }
        }
        if (swipeVisualState != 0) {
            val isRight = swipeVisualState > 0
            val ready = abs(swipeVisualState) == 2
            val actionColor = when {
                isRight && onToggleFavorite != null -> colors.accentAmber
                isRight -> colors.accentCyan
                onSwipeDelete != null -> colors.accentCrimson
                else -> colors.accentCyan
            }
            val actionIcon = when {
                isRight && onToggleFavorite != null -> if (isFavorite) Icons.Default.StarBorder else Icons.Default.Star
                isRight -> Icons.Default.NetworkCheck
                onSwipeDelete != null -> Icons.Default.DeleteOutline
                else -> Icons.Default.MoreVert
            }
            val actionLabel = when {
                isRight && onToggleFavorite != null -> if (isFavorite) strings.localized("Убрать", "Unstar") else strings.localized("Избранное", "Favorite")
                isRight -> strings.localized("Пинг", "Ping")
                onSwipeDelete != null -> strings.delete
                else -> strings.localized("Действия", "Actions")
            }
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .background(actionColor.copy(alpha = if (ready) 0.24f else 0.12f), RoundedCornerShape(cardRadius.dp))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (isRight) Arrangement.Start else Arrangement.End
            ) {
                Icon(actionIcon, contentDescription = actionLabel, tint = actionColor, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(actionLabel, color = actionColor, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    Column(cardModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(origin, color = colors.textSecondary, fontSize = 9.sp, lineHeight = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            if (!selectionMode) {
                if (onToggleFavorite != null) {
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(28.dp).testTag("serverFavorite:${server.id}")) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = if (isFavorite) {
                                strings.localized("Убрать из избранного", "Remove from favorites")
                            } else {
                                strings.localized("В избранное", "Add to favorites")
                            },
                            tint = if (isFavorite) colors.accentAmber else colors.textTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                ServerPingBadge(server.ping, isTestingPing, onTestPing)
                if (!protectedSource) IconButton(onClick = onEdit, modifier = Modifier.size(28.dp).testTag("serverEdit:${server.id}")) {
                    Icon(Icons.Default.Edit, strings.edit, tint = colors.textSecondary, modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = onMoreMenu, modifier = Modifier.size(28.dp).testTag("serverMore:${server.id}")) {
                    Icon(Icons.Default.MoreVert, strings.uiActions, tint = colors.textSecondary, modifier = Modifier.size(17.dp))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selectionMode) {
                Checkbox(
                    checked = isMarkedForDeletion,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(
                        checkedColor = colors.accentCrimson,
                        uncheckedColor = colors.borderMedium,
                        checkmarkColor = contentColorOn(colors.accentCrimson)
                    ),
                    modifier = Modifier.size(20.dp).testTag("serverSelectCheckbox:${server.id}")
                )
            } else {
                Box(Modifier.size(18.dp).clip(CircleShape)
                    .border(1.5.dp, if (isSelected) colors.accentCyan else colors.borderMedium, CircleShape), contentAlignment = Alignment.Center) {
                    if (isSelected) Box(Modifier.size(8.dp).clip(CircleShape).background(colors.accentCyan))
                }
            }
            Text(if (protectedSource && server.address.isNotBlank()) displayName.replace(server.address, "••••", ignoreCase = true) else displayName, color = colors.textPrimary, fontSize = 13.5.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (server.isRetained) Text(strings.localized("Резерв · нет в текущей подписке", "Reserved · missing from current subscription"),
            color = colors.accentAmber, style = MaterialTheme.typography.labelSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val protoBadge = when (server.protocol.lowercase()) {
                "hysteria2" -> "HY2"
                "shadowsocks" -> "SS"
                "amneziawg" -> "AWG"
                "wireguard" -> "WG"
                "warp" -> "WARP"
                "tuic" -> "TUIC"
                "anytls" -> "ANYTLS"
                "naive" -> "NaiveProxy"
                else -> server.protocol.uppercase()
            }
            TagPill(protoBadge, protoColor)
            if (verifiedCountryCode != null) {
                TagPill("${com.danieldk.splatevpn.data.ExitCountry.flag(verifiedCountryCode)} $verifiedCountryCode", colors.accentCyan)
            }
            if (server.security.isNotBlank() && server.security != "none") TagPill(server.security.uppercase(), colors.accentEmerald)
            if (server.network.isNotBlank()) {
                val transport = if (server.protocol == "naive" && server.network == "tcp") "HTTPS" else server.network.uppercase()
                TagPill(transport, colors.accentViolet)
            }
            if (description != null) TagPill(description.take(32), colors.textSecondary)
            if (!protectedSource) Text("${server.address}:${server.port}", color = colors.textSecondary, fontSize = 10.sp,
                lineHeight = 16.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    }
}

@Composable
private fun ServerPingBadge(ping: Long, testing: Boolean, onTest: () -> Unit) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val tint = when {
        testing -> colors.accentCyan
        ping in 1..120 -> colors.accentEmerald
        ping in 121..250 -> colors.accentAmber
        ping != 0L -> colors.accentCrimson
        else -> colors.textTertiary
    }
    val shape = RoundedCornerShape(10.dp)
    Row(Modifier.heightIn(min = 30.dp).clip(shape)
        .background(colors.glassBorderLight.copy(alpha = 0.10f))
        .border(0.5.dp, colors.glassBorderLight.copy(alpha = 0.30f), shape)
        .tvFocusOutline().clickable(enabled = !testing, onClick = onTest)
        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            testing -> {
                CircularProgressIndicator(Modifier.size(12.dp), color = tint, strokeWidth = 1.5.dp)
                Text(strings.pinging, color = colors.textPrimary, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            ping < 0 -> Icon(Icons.Default.ErrorOutline, strings.pingNoResponse, tint = tint, modifier = Modifier.size(18.dp))
            else -> {
                if (ping > 0) ServerSignalBars(ping)
                Text(if (ping > 0) "$ping ms" else "—", color = tint, fontSize = 12.sp, lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ServerSignalBars(pingMs: Long) {
    val colors = LocalAppThemeColors.current
    val activeBars = when {
        pingMs <= 0 -> 0
        pingMs <= 120 -> 3
        pingMs <= 250 -> 2
        else -> 1
    }
    val barColor = when (activeBars) {
        3 -> colors.accentEmerald
        2 -> colors.accentAmber
        1 -> colors.accentCrimson
        else -> colors.textTertiary
    }
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.height(10.dp)
    ) {
        val heights = listOf(3.5.dp, 6.5.dp, 9.5.dp)
        heights.forEachIndexed { index, h ->
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(h)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (index < activeBars) barColor else colors.borderMedium.copy(alpha = 0.35f))
            )
        }
    }
}

internal fun serviceBadgeLabel(goal: com.danieldk.splatevpn.data.BalancerGoal): String? = when (goal) {
    com.danieldk.splatevpn.data.BalancerGoal.AI -> "AI"
    com.danieldk.splatevpn.data.BalancerGoal.YOUTUBE, com.danieldk.splatevpn.data.BalancerGoal.YOUTUBE_RU -> "YT"
    com.danieldk.splatevpn.data.BalancerGoal.TELEGRAM -> "TG"
    com.danieldk.splatevpn.data.BalancerGoal.DISCORD -> "DC"
    com.danieldk.splatevpn.data.BalancerGoal.INSTAGRAM -> "IG"
    com.danieldk.splatevpn.data.BalancerGoal.TWITCH -> "TW"
    com.danieldk.splatevpn.data.BalancerGoal.TIKTOK -> "TT"
    com.danieldk.splatevpn.data.BalancerGoal.WHATSAPP -> "WA"
    com.danieldk.splatevpn.data.BalancerGoal.GENERAL -> null
}

@Composable
fun TagPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .border(0.5.dp, color.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.5.sp,
            lineHeight = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun AutoBalancerCard(
    isAutoSelect: Boolean,
    isPinging: Boolean,
    activeServerName: String?,
    activeServerPing: Long,
    onToggle: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val boltRotationState = if (isPinging && LocalUiPerformanceSettings.current.animationsEnabled) {
        val infiniteTransition = rememberInfiniteTransition(label = "balancer_anim")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "bolt_spin"
        )
    } else {
        rememberUpdatedState(0f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = 12,
                accentBorder = if (isAutoSelect) colors.accentCyan.copy(alpha = 0.55f) else null,
                innerSheen = true
            )
            .tactileClickable(targetScale = 0.98f) { onToggle() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Bolt,
            contentDescription = null,
            tint = if (isAutoSelect) colors.accentCyan else colors.textTertiary,
            modifier = Modifier
                .size(16.dp)
                .graphicsLayer {
                    if (isPinging) rotationZ = boltRotationState.value
                }
        )

        Spacer(modifier = Modifier.width(8.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = strings.uiAutoSelect,
                color = colors.textPrimary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (isAutoSelect && !activeServerName.isNullOrBlank()) {
                    "• $activeServerName" + if (activeServerPing > 0) " (${activeServerPing}ms)" else ""
                } else {
                    "• ${if (isAutoSelect) strings.uiFastest else strings.uiOff}"
                },
                color = if (isAutoSelect) colors.accentCyan else colors.textSecondary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        Box(
            modifier = Modifier
                .liquidGlass(
                    cornerRadius = 6,
                    accentBorder = if (isAutoSelect) colors.accentEmerald.copy(alpha = 0.5f) else null,
                    innerSheen = true
                )
                .background(
                    if (isAutoSelect) colors.accentEmerald.copy(alpha = 0.15f) else Color.Transparent,
                    RoundedCornerShape(6.dp)
                )
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = if (isAutoSelect) strings.onUpper else strings.offUpper,
                color = if (isAutoSelect) colors.accentEmerald else colors.textTertiary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun FastScrollOverlay(
    listState: LazyListState,
    sectionAnchors: List<Pair<Int, String>>,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppThemeColors.current
    val totalItems by remember { derivedStateOf { listState.layoutInfo.totalItemsCount } }
    if (totalItems < 18) return

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(1) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(listState.isScrollInProgress, isDragging) {
        if (listState.isScrollInProgress || isDragging) {
            visible = true
        } else if (visible) {
            delay(1400L)
            visible = false
        }
    }

    val scrollFraction by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val visCount = info.visibleItemsInfo.size
            if (total <= visCount || total <= 1) 0f
            else (listState.firstVisibleItemIndex.toFloat() / (total - visCount).coerceAtLeast(1)).coerceIn(0f, 1f)
        }
    }
    val fraction = if (isDragging) dragFraction else scrollFraction
    val thumbHeightDp = 44.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val usableHeightPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val latestUsableHeightPx by rememberUpdatedState(usableHeightPx)
    val thumbOffsetPx = (fraction * usableHeightPx).roundToInt()

    val currentTargetIndex = remember(fraction, totalItems) {
        val maxIdx = (totalItems - 1).coerceAtLeast(0)
        (fraction * maxIdx).roundToInt().coerceIn(0, maxIdx)
    }
    val currentSectionLabel = remember(currentTargetIndex, sectionAnchors) {
        sectionAnchors.lastOrNull { it.first <= currentTargetIndex }?.second
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(260)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 12.dp, bottom = 14.dp + bottomInset)
        ) {
            if (isDragging) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(x = -with(density) { 28.dp.roundToPx() }, y = thumbOffsetPx) }
                        .frostedGlass(cornerRadius = 12.dp, elevation = 8.dp)
                        .border(1.dp, colors.accentCyan.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!currentSectionLabel.isNullOrBlank()) {
                        Text(
                            text = currentSectionLabel,
                            color = colors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 140.dp)
                        )
                    }
                    Text(
                        text = "${currentTargetIndex + 1}/$totalItems",
                        color = colors.accentCyan,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(16.dp)
                    .testTag("serverFastScrollThumb")
                    .onSizeChanged { trackHeightPx = it.height }
                    .pointerInput(totalItems) {
                        detectVerticalDragGestures(
                            onDragStart = { offset ->
                                isDragging = true
                                val next = ((offset.y - thumbHeightPx / 2f) / latestUsableHeightPx).coerceIn(0f, 1f)
                                dragFraction = next
                                val idx = (next * (totalItems - 1)).roundToInt().coerceIn(0, totalItems - 1)
                                scope.launch { listState.scrollToItem(idx) }
                            },
                            onDragEnd = { isDragging = false },
                            onDragCancel = { isDragging = false },
                            onVerticalDrag = { change, _ ->
                                change.consume()
                                val next = ((change.position.y - thumbHeightPx / 2f) / latestUsableHeightPx).coerceIn(0f, 1f)
                                dragFraction = next
                                val idx = (next * (totalItems - 1)).roundToInt().coerceIn(0, totalItems - 1)
                                scope.launch { listState.scrollToItem(idx) }
                            }
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(x = 0, y = thumbOffsetPx) }
                        .padding(end = 2.dp)
                        .width(if (isDragging) 6.dp else 4.dp)
                        .height(thumbHeightDp)
                        .clip(CircleShape)
                        .background(
                            if (isDragging) colors.accentCyan
                            else colors.textSecondary.copy(alpha = 0.52f)
                        )
                )
            }
        }
    }
}
