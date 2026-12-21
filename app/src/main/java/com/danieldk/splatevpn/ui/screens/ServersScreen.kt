package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.data.isProtectedWtpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.danieldk.splatevpn.ui.components.frostedGlass

import com.danieldk.splatevpn.ui.components.tvFocusOutline

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateIconButton as IconButton
import com.danieldk.splatevpn.ui.components.SplateSwitch as Switch
import com.danieldk.splatevpn.ui.components.SplateDropdownMenuItem as DropdownMenuItem

import com.danieldk.splatevpn.ui.components.SplateDropdownMenu as DropdownMenu

import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog

import com.danieldk.splatevpn.ui.components.SplateButton as Button

import androidx.compose.ui.draw.alpha

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SubscriptionEntity
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.PageHeader
import com.danieldk.splatevpn.ui.components.SlidingTabStrip
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.components.tactileClickable
import com.danieldk.splatevpn.ui.theme.*
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import com.danieldk.splatevpn.data.LinkParser
import com.danieldk.splatevpn.ui.components.QrCodeGenerator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    val tb = gb / 1024.0
    return when {
        tb >= 1.0 -> String.format(Locale.US, "%.1f TB", tb)
        gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
        else -> "$bytes B"
    }
}

/**
 * Two primary views: unified Nodes & Subscriptions, and isolated Personal Configs.
 */
enum class NodeViewMode {
    ALL,      // Узлы и подписки
    PERSONAL  // Личные конфиги
}

private fun formatSubUpdated(timestamp: Long, strings: AppStrings): String {
    if (timestamp <= 0L) return strings.subscriptionNever
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000L -> strings.subscriptionJustNow
        diff < 3600_000L -> String.format(strings.subscriptionMinutesAgo, diff / 60_000L)
        diff < 86400_000L -> String.format(strings.subscriptionHoursAgo, diff / 3600_000L)
        else -> {
            val sdf = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
            sdf.format(Date(timestamp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServersScreen(
    viewModel: MainViewModel,
    topRequest: Int = 0
) {
    val browsingMode by viewModel.serverBrowserMode.collectAsState()
    BackHandler(enabled = !com.danieldk.splatevpn.ui.components.LocalTvControls.current) {
        if (browsingMode != MainViewModel.ServerConnectionMode.VPN) {
            viewModel.browseServerConnectionMode(MainViewModel.ServerConnectionMode.VPN)
        } else {
            viewModel.selectTab(AppTab.HOME)
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (browsingMode) {
            MainViewModel.ServerConnectionMode.TOR -> {
                com.danieldk.splatevpn.ui.components.ServerConnectionModeSelector(
                    viewModel,
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 16.dp, start = 16.dp, end = 16.dp)
                )
                Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = 20.dp, start = 16.dp, end = 16.dp, bottom = 20.dp + LocalBottomDockInset.current)) {
                    com.danieldk.splatevpn.ui.components.TorSettingsCard(viewModel)
                }
            }
            MainViewModel.ServerConnectionMode.ANTI_DPI -> {
                val strings = LocalAppStrings.current
                val colors = LocalAppThemeColors.current
                com.danieldk.splatevpn.ui.components.ServerConnectionModeSelector(
                    viewModel,
                    Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(top = 16.dp, start = 16.dp, end = 16.dp)
                )
                Column(
                    Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 16.dp, start = 16.dp, end = 16.dp, bottom = 20.dp + LocalBottomDockInset.current),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .liquidGlass(cornerRadius = 16, elevated = true, accentBorder = colors.accentAmber.copy(alpha = 0.3f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            strings.localized("Только Anti-DPI (без VPN и Tor)", "Anti-DPI only (no VPN or Tor)"),
                            color = colors.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                        Text(
                            strings.localized(
                                "Трафик приложений идёт напрямую через локальный модуль Anti-DPI без зарубежного сервера. Включите подключение на главном экране — появится локальный TUN для обхода DPI (например, для YouTube).",
                                "App traffic goes directly through the local Anti-DPI module without a remote VPN server. Tap Connect on Home to enable the local TUN for DPI bypass (e.g. YouTube)."
                            ),
                            color = colors.textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                    com.danieldk.splatevpn.ui.components.IgareckSettingsPanel(
                        viewModel = viewModel,
                        onExternalSocks = { viewModel.selectTab(AppTab.SETTINGS) }
                    )
                }
            }
            MainViewModel.ServerConnectionMode.VPN -> {
                Box(Modifier.weight(1f)) {
                    VpnServersScreen(
                        viewModel = viewModel,
                        topRequest = topRequest,
                        modeSelector = {
                            com.danieldk.splatevpn.ui.components.ServerConnectionModeSelector(
                                viewModel,
                                Modifier.fillMaxWidth()
                            )
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VpnServersScreen(
    viewModel: MainViewModel,
    topRequest: Int,
    modeSelector: @Composable () -> Unit = {}
) {
    val servers by viewModel.allServers.collectAsState()
    val subscriptions by viewModel.allSubscriptions.collectAsState()
    val selectedServer by viewModel.selectedServer.collectAsState()
    val isPinging by viewModel.isPinging.collectAsState()
    val pingProgress by viewModel.pingProgress.collectAsState()
    val isSortByPing by viewModel.isSortByPing.collectAsState()
    val pingMode by viewModel.pingMode.collectAsState()
    val isRealDelay = pingMode.lowercase() in listOf("real_delay", "http", "real")
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val strings = LocalAppStrings.current
    val pingResources = com.danieldk.splatevpn.ui.theme.LocalAppResources.current
    val colors = LocalAppThemeColors.current

    val savedListPreferences = remember { viewModel.getServersListPreferences() }
    var activeViewMode by rememberSaveable {
        mutableStateOf(
            when (savedListPreferences.viewMode) {
                NodeViewMode.PERSONAL.name -> NodeViewMode.PERSONAL
                else -> NodeViewMode.ALL
            }
        )
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // null = show all; "custom" = only personal; or subId = specific subscription
    var selectedFilterSubId by rememberSaveable { mutableStateOf(savedListPreferences.filterSubId) }

    var showAddUnifiedSheet by remember { mutableStateOf(false) }
    var initialImportPayload by remember { mutableStateOf("") }
    var editingServer by remember { mutableStateOf<ServerNode?>(null) }
    var editingSubscription by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var subscriptionUpdateReport by remember { mutableStateOf<com.danieldk.splatevpn.data.SubscriptionUpdateReport?>(null) }
    val autoUpdateInterval by viewModel.autoUpdateInterval.collectAsState()
    var deletingSub by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var deletingServer by remember { mutableStateOf<ServerNode?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val undoScope = rememberCoroutineScope()
    var undoJob by remember { mutableStateOf<Job?>(null) }
    fun quickDeletePersonalServer(server: ServerNode) {
        val snapshot = server.copy(isSelected = false)
        val wasSelected = selectedServer?.id == server.id
        viewModel.deleteServer(server.id)
        undoJob?.cancel()
        snackbarHostState.currentSnackbarData?.dismiss()
        undoJob = undoScope.launch {
            try {
                val res = withTimeoutOrNull(5_000L) {
                    snackbarHostState.showSnackbar(
                        message = strings.localized("Удалён: %s", "Deleted: %s").format(server.name),
                        actionLabel = strings.localized("Отменить", "Undo"),
                        duration = SnackbarDuration.Indefinite
                    )
                }
                if (res == SnackbarResult.ActionPerformed) {
                    viewModel.restoreServer(snapshot, select = wasSelected)
                }
            } finally {
                snackbarHostState.currentSnackbarData?.dismiss()
            }
        }
    }
    var folderSelection by remember { mutableStateOf<Set<String>?>(null) }
    val updatingSubIds by viewModel.updatingSubscriptionIds.collectAsState()
    var isUpdatingAllSubs by remember { mutableStateOf(false) }
    var sharingServer by remember { mutableStateOf<ServerNode?>(null) }
    var sharingSub by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var isGroupedBySub by rememberSaveable { mutableStateOf(savedListPreferences.grouped) }
    var expandedSubIds by rememberSaveable { mutableStateOf(savedListPreferences.expandedGroupIds) }
    var onlyReachable by rememberSaveable { mutableStateOf(false) }
    var isPersonalSelectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedPersonalIdsForDeletion by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    fun exitPersonalSelectionMode() {
        isPersonalSelectionMode = false
        selectedPersonalIdsForDeletion = emptySet()
        showBatchDeleteConfirm = false
    }
    fun enterPersonalSelectionMode(initialId: String? = null) {
        if (activeViewMode != NodeViewMode.PERSONAL) {
            activeViewMode = NodeViewMode.PERSONAL
            selectedFilterSubId = null
        }
        expandedSubIds = expandedSubIds + "personal"
        isPersonalSelectionMode = true
        selectedPersonalIdsForDeletion = if (initialId != null) setOf(initialId) else emptySet()
    }
    val hasExpandedGroups = isGroupedBySub && activeViewMode == NodeViewMode.ALL && selectedFilterSubId == null && expandedSubIds.isNotEmpty()
    val hasLocalBack = folderSelection != null || isPersonalSelectionMode || searchQuery.isNotEmpty() || selectedFilterSubId != null || hasExpandedGroups || activeViewMode != NodeViewMode.ALL
    fun startFolderSelection(folder: String? = null) {
        searchQuery = ""
        selectedFilterSubId = null
        folderSelection = setOfNotNull(folder)
    }
    fun closeFolder() {
        selectedFilterSubId = null
    }
    fun navigateBack() {
        when {
            folderSelection != null -> folderSelection = null
            isPersonalSelectionMode -> exitPersonalSelectionMode()
            searchQuery.isNotEmpty() -> searchQuery = ""
            selectedFilterSubId != null -> closeFolder()
            hasExpandedGroups -> expandedSubIds = emptySet()
            activeViewMode != NodeViewMode.ALL -> activeViewMode = NodeViewMode.ALL
            else -> viewModel.selectTab(AppTab.HOME)
        }
    }
    BackHandler(enabled = hasLocalBack) { navigateBack() }
    LaunchedEffect(activeViewMode) {
        if (activeViewMode != NodeViewMode.PERSONAL && isPersonalSelectionMode) {
            exitPersonalSelectionMode()
        }
    }

    LaunchedEffect(activeViewMode, selectedFilterSubId, isGroupedBySub, expandedSubIds) {
        viewModel.saveServersListPreferences(
            com.danieldk.splatevpn.data.ServersListPreferences(
                activeViewMode.name, selectedFilterSubId, isGroupedBySub, expandedSubIds
            )
        )
    }
    val subscriptionsMap = remember(subscriptions) { subscriptions.associateBy { it.id } }

    // Distinct lists
    val realSubscriptions = remember(subscriptions) {
        subscriptions.filter { it.id != "builtin" }
            .sortedWith(
                compareBy<SubscriptionEntity>(
                    { !it.enabled },
                    { it.id != com.danieldk.splatevpn.SplateConstants.PRESET_SUB_SPONSOR_ID },
                    { it.id in com.danieldk.splatevpn.SplateConstants.PRESET_SUB_IDS },
                    { subscriptionDisplayName(it.id, it.name, strings).lowercase(Locale.getDefault()) }
                )
            )
    }
    val filteredSubscriptions = remember(realSubscriptions, searchQuery, strings) {
        if (searchQuery.isBlank()) realSubscriptions
        else realSubscriptions.filter { sub ->
            com.danieldk.splatevpn.data.filterSubscriptions(listOf(sub), searchQuery).isNotEmpty() ||
                subscriptionDisplayName(sub.id, sub.name, strings).contains(searchQuery.trim(), ignoreCase = true)
        }
    }
    val disabledNodeIds by viewModel.disabledServerIds.collectAsState()
    val disabledSubIds = remember(subscriptions) {
        subscriptions.filter { !it.enabled }.map { it.id }.toSet()
    }
    val hasMissingPresets = remember(realSubscriptions) {
        com.danieldk.splatevpn.data.hasMissingBuiltInSubscriptions(realSubscriptions)
    }
    val restoringPresets by viewModel.restoringPresetSubscriptions.collectAsState()
    LaunchedEffect(subscriptionsMap, selectedFilterSubId) {
        val currentFilter = selectedFilterSubId
        if (currentFilter != null && currentFilter != "custom" && currentFilter !in subscriptionsMap) {
            selectedFilterSubId = null
        }
    }
    val favoriteServerIds by viewModel.favoriteServerIds.collectAsState()
    val candidateMeasurements by viewModel.candidateMeasurements.collectAsState()
    var selectedGoalFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val activeGoalFilter = remember(selectedGoalFilter) {
        selectedGoalFilter?.let { runCatching { com.danieldk.splatevpn.data.BalancerGoal.valueOf(it) }.getOrNull() }
    }
    val browserSnapshot by produceState(
        ServerBrowserSnapshot(), servers, activeViewMode, selectedFilterSubId, isSortByPing, searchQuery, disabledSubIds, disabledNodeIds, favoriteServerIds, onlyReachable, candidateMeasurements, activeGoalFilter, strings
    ) {
        value = withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val activeCount = servers.count { it.subId !in disabledSubIds && viewModel.isNodeEnabled(it, disabledNodeIds, now) }
            val personal = ArrayList<ServerNode>()
            for (s in servers) {
                if (s.subId.isBlank() || s.subId == "custom" || s.subId == "builtin") {
                    personal.add(s)
                }
            }
            val baseList = when (activeViewMode) {
                NodeViewMode.ALL -> {
                    when (selectedFilterSubId) {
                        null -> servers
                        "custom" -> personal
                        else -> servers.filter { it.subId == selectedFilterSubId }
                    }
                }
                NodeViewMode.PERSONAL -> personal
            }

            val visibleNodes = if (activeViewMode == NodeViewMode.ALL && selectedFilterSubId == null) {
                baseList.filter { it.subId !in disabledSubIds }
            } else baseList

            val searched = if (searchQuery.isBlank()) {
                visibleNodes
            } else {
                val q = searchQuery.trim()
                visibleNodes.filter {
                    it.name.contains(q, ignoreCase = true) ||
                            it.address.contains(q, ignoreCase = true) ||
                            it.protocol.contains(q, ignoreCase = true) ||
                            it.subName.contains(q, ignoreCase = true) ||
                            subscriptionDisplayName(it.subId, it.subName, strings).contains(q, ignoreCase = true)
                }
            }

            val unique = searched.distinctBy { it.id }
            val reachableCount = unique.count { it.ping > 0L }
            val goalCounts = buildMap<com.danieldk.splatevpn.data.BalancerGoal, Int> {
                for (node in unique) {
                    val passed = candidateMeasurements[node.id]?.passedGoals.orEmpty()
                    for (goal in passed) {
                        if (goal != com.danieldk.splatevpn.data.BalancerGoal.GENERAL) {
                            put(goal, (get(goal) ?: 0) + 1)
                        }
                    }
                }
            }
            val onlyReachableApplied = onlyReachable && reachableCount > 0
            val appliedGoal = if (activeGoalFilter != null && (goalCounts[activeGoalFilter] ?: 0) > 0) {
                activeGoalFilter
            } else null
            val filteredByHealth = (if (onlyReachableApplied) unique.filter { it.ping > 0L } else unique).let { list ->
                if (appliedGoal != null) {
                    list.filter { appliedGoal in candidateMeasurements[it.id]?.passedGoals.orEmpty() }
                } else list
            }
            val sponsorId = com.danieldk.splatevpn.SplateConstants.PRESET_SUB_SPONSOR_ID
            val visible = when {
                isSortByPing -> filteredByHealth.sortedWith(
                    compareBy<ServerNode> { it.id !in favoriteServerIds }
                        .thenBy { it.subId != sponsorId }
                        .thenBy { if (it.ping > 0) 0 else 1 }
                        .thenBy { if (it.ping > 0) it.ping else Long.MAX_VALUE }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
                searchQuery.isNotBlank() -> filteredByHealth.sortedWith(
                    compareBy<ServerNode> { it.id !in favoriteServerIds }
                        .thenBy { it.subId != sponsorId }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
                else -> filteredByHealth.sortedWith(
                    compareBy<ServerNode> { it.id !in favoriteServerIds }
                        .thenBy { it.subId != sponsorId }
                )
            }
            ServerBrowserSnapshot(
                personal = personal,
                activeCount = activeCount,
                reachableCount = reachableCount,
                unfilteredCount = unique.size,
                onlyReachableApplied = onlyReachableApplied,
                appliedGoalFilter = appliedGoal,
                visible = visible,
                bySubId = servers.groupBy { it.subId },
                goalCounts = goalCounts
            )
        }
    }
    val personalServers = browserSnapshot.personal
    val activeServersCount = browserSnapshot.activeCount
    val reachableServersCount = browserSnapshot.reachableCount
    val filteredServers = browserSnapshot.visible
    val serversBySubId = browserSnapshot.bySubId
    val verifiedGoalCounts = browserSnapshot.goalCounts
    val hasActiveHealthFilter = browserSnapshot.onlyReachableApplied || browserSnapshot.appliedGoalFilter != null
    fun clearNodeFilters() {
        onlyReachable = false
        selectedGoalFilter = null
    }

    // Active sub entity for the banner
    val activeSubEntity = remember(realSubscriptions, selectedFilterSubId) {
        if (selectedFilterSubId != null && selectedFilterSubId != "custom") {
            realSubscriptions.firstOrNull { it.id == selectedFilterSubId }
        } else null
    }


    val headerMetrics = remember { object { var fullHeightPx: Int = 0 } }
    var headerOffsetPx by remember { mutableFloatStateOf(0f) }
    val listState = remember(activeViewMode, selectedFilterSubId) { LazyListState() }
    val twoPane = LocalMainWindowLayout.current == MainWindowLayout.TwoPane
    val canCollapseHeader = !twoPane && searchQuery.isEmpty() && !isPersonalSelectionMode && folderSelection == null
    val headerScope = rememberCoroutineScope()
    var headerSnapJob by remember { mutableStateOf<Job?>(null) }
    val currentAnimationsEnabled by rememberUpdatedState(LocalUiPerformanceSettings.current.animationsEnabled)
    val currentListState by rememberUpdatedState(listState)
    fun snapHeaderTo(target: Float) {
        val start = headerOffsetPx
        if (kotlin.math.abs(start - target) <= 0.5f) {
            headerOffsetPx = target
            return
        }
        headerSnapJob?.cancel()
        headerSnapJob = headerScope.launch {
            if (currentAnimationsEnabled) {
                Animatable(start).animateTo(
                    targetValue = target,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                ) {
                    headerOffsetPx = value
                }
            } else {
                headerOffsetPx = target
            }
        }
    }
    LaunchedEffect(listState, topRequest) {
        headerSnapJob?.cancel()
        headerOffsetPx = 0f
        listState.requestScrollToItem(0)
    }
    LaunchedEffect(canCollapseHeader) {
        if (!canCollapseHeader) {
            headerSnapJob?.cancel()
            headerOffsetPx = 0f
        }
    }

    val currentCanCollapse by rememberUpdatedState(canCollapseHeader)
    val headerScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val maxCollapse = headerMetrics.fullHeightPx.toFloat()
                if (maxCollapse <= 0f || !currentCanCollapse) return Offset.Zero
                val scrollable = currentListState.canScrollForward ||
                    currentListState.canScrollBackward ||
                    currentListState.layoutInfo.totalItemsCount > 0
                if (!scrollable) return Offset.Zero
                if (available.y < 0f && headerOffsetPx > -maxCollapse) {
                    headerSnapJob?.cancel()
                    val previous = headerOffsetPx
                    val next = (previous + available.y).coerceIn(-maxCollapse, 0f)
                    headerOffsetPx = next
                    return Offset(0f, next - previous)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val maxCollapse = headerMetrics.fullHeightPx.toFloat()
                if (maxCollapse <= 0f) return Offset.Zero
                // Nested inside PullToRefreshBox so header reveal completes before refresh pull engages.
                if (available.y > 0f && headerOffsetPx < 0f) {
                    headerSnapJob?.cancel()
                    val previous = headerOffsetPx
                    val next = (previous + available.y).coerceIn(-maxCollapse, 0f)
                    headerOffsetPx = next
                    return Offset(0f, next - previous)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val maxCollapse = headerMetrics.fullHeightPx.toFloat()
                if (maxCollapse <= 0f) return Velocity.Zero
                if (!currentCanCollapse) {
                    if (headerOffsetPx < 0f) snapHeaderTo(0f)
                    return Velocity.Zero
                }
                if (headerOffsetPx !in (-maxCollapse + 0.5f)..(-0.5f)) return Velocity.Zero
                val atTop = !currentListState.canScrollBackward
                // Only finish collapsing/expanding on an intentional fling or tiny <6px edge alignment; never bounce gentle drags back up.
                val target = when {
                    atTop && available.y > 220f -> 0f
                    available.y < -260f -> -maxCollapse
                    headerOffsetPx > -6f -> 0f
                    else -> return Velocity.Zero
                }
                val expanding = target > headerOffsetPx
                snapHeaderTo(target)
                return if (expanding && available.y > 0f) available else Velocity.Zero
            }
        }
    }

    val headerDragState = rememberDraggableState { delta ->
        val maxCollapse = headerMetrics.fullHeightPx.toFloat()
        if (maxCollapse <= 0f || !currentCanCollapse) return@rememberDraggableState
        if (delta < 0f || headerOffsetPx < 0f) {
            headerSnapJob?.cancel()
            headerOffsetPx = (headerOffsetPx + delta).coerceIn(-maxCollapse, 0f)
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        ServerBrowserPanels(
            controls = {
            Column(
                modifier = if (twoPane) Modifier.fillMaxWidth() else Modifier.fillMaxWidth()
                    .draggable(
                        state = headerDragState,
                        orientation = Orientation.Vertical,
                        enabled = canCollapseHeader,
                        onDragStarted = { headerSnapJob?.cancel() },
                        onDragStopped = { velocity ->
                            val maxCollapse = headerMetrics.fullHeightPx.toFloat()
                            if (maxCollapse <= 0f || !currentCanCollapse) return@draggable
                            val target = when {
                                velocity < -260f -> -maxCollapse
                                velocity > 220f -> 0f
                                headerOffsetPx > -6f -> 0f
                                headerOffsetPx < -maxCollapse + 6f -> -maxCollapse
                                else -> return@draggable
                            }
                            snapHeaderTo(target)
                        }
                    )
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(
                            constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
                        )
                        val fullHeight = placeable.height
                        headerMetrics.fullHeightPx = fullHeight
                        val offsetInt = headerOffsetPx.roundToInt().coerceIn(-fullHeight, 0)
                        val visibleHeight = (fullHeight + offsetInt).coerceIn(0, fullHeight)
                        layout(placeable.width, visibleHeight) {
                            placeable.placeRelative(0, offsetInt)
                        }
                    }
                    .graphicsLayer {
                        val h = headerMetrics.fullHeightPx.toFloat()
                        alpha = if (h > 0f) ((h + headerOffsetPx) / h).coerceIn(0f, 1f) else 1f
                    }
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                modeSelector()
                Spacer(modifier = Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (searchQuery.isNotEmpty() || selectedFilterSubId != null) {
                IconButton(onClick = ::navigateBack, modifier = Modifier.size(44.dp).testTag("serversNavigateBack")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, LocalAppResources.current.getString(com.danieldk.splatevpn.R.string.server_back), tint = colors.textPrimary)
                }
                Spacer(Modifier.width(4.dp))
            }
            PageHeader(
                modifier = Modifier.weight(1f),
                title = when (activeViewMode) {
                    NodeViewMode.ALL -> strings.serversPageTitle
                    NodeViewMode.PERSONAL -> strings.personalNodesLabel
                },
                subtitle = when (activeViewMode) {
                    NodeViewMode.PERSONAL -> strings.personalPageSubtitle
                    NodeViewMode.ALL -> strings.serversPageSubtitle
                },
                count = when (activeViewMode) {
                    NodeViewMode.ALL -> filteredServers.size.toString()
                    NodeViewMode.PERSONAL -> personalServers.size.toString()
                },
                countColor = when (activeViewMode) {
                    NodeViewMode.PERSONAL -> colors.accentEmerald
                    NodeViewMode.ALL -> colors.accentCyan
                },
                secondaryCount = if (activeViewMode == NodeViewMode.ALL && realSubscriptions.isNotEmpty()) {
                    "${realSubscriptions.count { it.enabled }}/${realSubscriptions.size}"
                } else null,
                secondaryCountColor = colors.accentAmber,
                trailing = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (activeViewMode == NodeViewMode.ALL && realSubscriptions.any { it.url.isNotBlank() }) {
                            val canRefreshAll = !isUpdatingAllSubs && updatingSubIds.isEmpty() && realSubscriptions.any { it.url.isNotBlank() }
                            OutlinedIconButton(
                                onClick = {
                                    isUpdatingAllSubs = true
                                    viewModel.updateAllSubscriptions { report ->
                                        isUpdatingAllSubs = false
                                        subscriptionUpdateReport = report
                                    }
                                },
                                enabled = canRefreshAll,
                                modifier = Modifier
                                    .size(48.dp)
                                    .liquidGlass(cornerRadius = 14, elevated = true)
                                    .testTag("serversRefreshAllSubs"),
                                colors = IconButtonDefaults.outlinedIconButtonColors(
                                    containerColor = colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.78f else 0.92f),
                                    disabledContainerColor = colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.45f else 0.65f)
                                ),
                                border = BorderStroke(1.dp, if (isUpdatingAllSubs) colors.accentAmber.copy(alpha = 0.7f) else colors.borderMedium),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                if (isUpdatingAllSubs) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentAmber)
                                } else {
                                    Icon(
                                        Icons.Default.Sync,
                                        contentDescription = strings.subscriptionUpdateAll,
                                        modifier = Modifier.size(21.dp),
                                        tint = if (canRefreshAll) colors.accentAmber else colors.textTertiary
                                    )
                                }
                            }
                        }
                        OutlinedIconButton(
                            onClick = { initialImportPayload = ""; showAddUnifiedSheet = true },
                            modifier = Modifier
                                .size(48.dp)
                                .liquidGlass(cornerRadius = 14, elevated = true),
                            colors = IconButtonDefaults.outlinedIconButtonColors(
                                containerColor = colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.78f else 0.92f)
                            ),
                            border = BorderStroke(1.dp, colors.accentCyan.copy(alpha = 0.45f)),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Add, strings.unifiedAddTitle, Modifier.size(24.dp), tint = colors.accentCyan)
                        }
                    }
                }
            )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val isAutoSelect by viewModel.isAutoSelect.collectAsState()
                Row(
                    Modifier.fillMaxWidth().liquidGlass(cornerRadius = 16, innerSheen = true).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ServerToolAction(
                        label = if (isGroupedBySub) strings.serverToolsFolders else strings.serverToolsList,
                        description = strings.serverToolsGrouping,
                        icon = if (isGroupedBySub) Icons.Default.Layers else Icons.AutoMirrored.Filled.FormatListBulleted,
                        accent = colors.accentAmber, selected = isGroupedBySub, modifier = Modifier.weight(1f)
                    ) {
                        isGroupedBySub = !isGroupedBySub
                        Toast.makeText(context, if (isGroupedBySub) strings.serverToolsGrouped else strings.serverToolsUngrouped, Toast.LENGTH_SHORT).show()
                    }
                    ServerToolAction(
                        label = strings.serverToolsSort, description = strings.serverToolsSortDescription,
                        icon = Icons.AutoMirrored.Filled.Sort, accent = colors.accentCyan,
                        selected = isSortByPing, modifier = Modifier.weight(1f)
                    ) { viewModel.toggleSortByPing() }
                    ServerToolAction(
                        label = strings.serverToolsAuto, description = strings.autoSelectTitle,
                        icon = Icons.Default.Bolt, accent = colors.accentCyan,
                        selected = isAutoSelect, enabled = !isPinging, modifier = Modifier.weight(1f)
                    ) {
                        if (isAutoSelect) {
                            viewModel.setAutoSelect(false)
                        } else {
                            viewModel.autoSelectFastestServer(enableAutoBalancer = true) { best ->
                                if (best != null) Toast.makeText(context, strings.autoSelectSelected.format(best.name), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    ServerToolAction(
                        label = if (isRealDelay) "REAL" else "TCP", description = strings.pingModeTitle,
                        icon = Icons.Default.SwapHoriz, accent = colors.accentEmerald,
                        selected = isRealDelay, modifier = Modifier.weight(1f)
                    ) {
                        viewModel.setPingMode(if (isRealDelay) "tcp" else "real_delay")
                        Toast.makeText(context, if (isRealDelay) strings.pingModeTcp else strings.pingModeRealDelay, Toast.LENGTH_SHORT).show()
                    }
                    ServerToolAction(
                        label = when {
                            isPinging && pingProgress != null -> "${((pingProgress ?: 0f) * 100).toInt().coerceIn(0, 100)}%"
                            isPinging -> LocalAppResources.current.getString(com.danieldk.splatevpn.R.string.server_stop_checks_short)
                            else -> strings.serverToolsTest
                        },
                        description = LocalAppResources.current.getString(if (isPinging) com.danieldk.splatevpn.R.string.server_stop_checks else com.danieldk.splatevpn.R.string.server_check_servers),
                        icon = if (isPinging) Icons.Default.Stop else Icons.Default.NetworkCheck, accent = colors.accentCyan,
                        action = true, enabled = true, modifier = Modifier.weight(1f).testTag("serversPingToggle"),
                        iconContent = if (isPinging) {
                            { PingScanProgressIcon(isPinging = true, progress = pingProgress, tint = colors.accentCyan, ringSize = 20.dp, stopIconSize = 10.dp) }
                        } else null
                    ) {
                        if (isPinging) {
                            viewModel.cancelPingChecks()
                        } else {
                            val showResult: (com.danieldk.splatevpn.data.ServerPingSummary) -> Unit = { summary ->
                                val mode = when (pingMode.lowercase()) {
                                    "real_delay", "http", "real" -> "Real Delay"
                                    "icmp" -> "ICMP"
                                    else -> "TCP Ping"
                                }
                                Toast.makeText(context, pingResources.getString(com.danieldk.splatevpn.R.string.server_ping_result,
                                    mode, summary.checked, summary.available), Toast.LENGTH_SHORT).show()
                            }
                            if (activeViewMode == NodeViewMode.ALL && selectedFilterSubId == null) {
                                if (isGroupedBySub && !isSortByPing && searchQuery.isBlank() && !hasActiveHealthFilter) {
                                    val groups = buildServerGroups(
                                        filteredServers, realSubscriptions, subscriptionsMap, serversBySubId, strings
                                    )
                                    val folders = groups.map { group ->
                                        group.id to group.servers.filter { viewModel.isNodeEnabled(it, disabledNodeIds) }
                                    }
                                    viewModel.testFoldersPing(folders, showResult)
                                } else {
                                    viewModel.testAllPings(showResult)
                                }
                            } else {
                                viewModel.testServersPing(filteredServers, showResult)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Unified Compact Search Bar with Inline Quick Actions (Paste & QR/Add)
            SearchBarField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = when (activeViewMode) {
                    NodeViewMode.PERSONAL -> strings.uiPersonalSearch
                    NodeViewMode.ALL -> strings.searchServers
                },
                colors = colors,
                onPasteClick = {
                    val clipText = clipboardManager.getText()?.text
                    initialImportPayload = clipText?.trim() ?: ""
                    showAddUnifiedSheet = true
                },
                onQrClick = {
                    initialImportPayload = ""
                    showAddUnifiedSheet = true
                }
            )

            Spacer(modifier = Modifier.height(6.dp))
            }
            },
            results = { panelModifier ->
            FloatingServerListPanel(
                modifier = panelModifier,
                header = {
                    Column(Modifier.fillMaxWidth()) {
                        ServerCategoryTabs(
                            activeViewMode, activeServersCount,
                            realSubscriptions.count { it.enabled }, realSubscriptions.size, personalServers.size
                        ) { mode ->
                            headerSnapJob?.cancel()
                            headerOffsetPx = 0f
                            if (activeViewMode == mode && selectedFilterSubId == null) listState.requestScrollToItem(0)
                            activeViewMode = mode
                            selectedFilterSubId = null
                            folderSelection = null
                        }
                        if (hasActiveHealthFilter && folderSelection == null) {
                            Spacer(Modifier.height(6.dp))
                            ActiveNodeFilterBanner(
                                onlyReachable = browserSnapshot.onlyReachableApplied,
                                activeGoal = browserSnapshot.appliedGoalFilter,
                                visibleCount = filteredServers.size,
                                totalCount = browserSnapshot.unfilteredCount,
                                onReset = ::clearNodeFilters
                            )
                        }
                    }
                }
            ) {
            Column(Modifier.fillMaxSize()) {
            folderSelection?.let { selected ->
                val folders = remember(realSubscriptions, personalServers.isNotEmpty(), disabledNodeIds) {
                    buildMap {
                        for (sub in realSubscriptions) put(sub.id, sub.enabled)
                        if (personalServers.isNotEmpty()) put(PERSONAL_SERVER_FOLDER, viewModel.isPersonalFolderEnabled(disabledNodeIds))
                    }
                }
                FolderSelectionBar(selected, folders, { folderSelection = it }, { folderSelection = null }, viewModel)
            }
            val commonListPreamble: @Composable () -> Unit = {
                val showSelectFolders = activeViewMode == NodeViewMode.ALL && selectedFilterSubId == null && (realSubscriptions.isNotEmpty() || personalServers.isNotEmpty())
                val showReachableToggle = reachableServersCount > 0
                val showGoalFilters = verifiedGoalCounts.isNotEmpty()
                if (showSelectFolders || showReachableToggle || showGoalFilters) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showSelectFolders) {
                            Row(
                                modifier = Modifier
                                    .testTag("selectServerFolders")
                                    .liquidGlass(cornerRadius = 11, innerSheen = false, accentBorder = colors.accentCyan.copy(alpha = 0.35f), borderAlpha = 0.45f)
                                    .tvFocusOutline()
                                    .clickable(role = Role.Button) { startFolderSelection() }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Checklist,
                                    contentDescription = null,
                                    tint = colors.accentCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = strings.localized("Выбрать папки", "Select folders"),
                                    color = colors.accentCyan,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        if (showReachableToggle) {
                            val activeFilterColor = if (onlyReachable) colors.accentEmerald else colors.textSecondary
                            Row(
                                modifier = Modifier
                                    .testTag("filterReachableServers")
                                    .liquidGlass(
                                        cornerRadius = 11,
                                        innerSheen = onlyReachable,
                                        accentBorder = if (onlyReachable) colors.accentEmerald.copy(alpha = 0.6f) else colors.borderSubtle.copy(alpha = 0.45f),
                                        tint = if (onlyReachable) colors.accentEmerald.copy(alpha = 0.14f) else null,
                                        borderAlpha = 0.45f
                                    )
                                    .tvFocusOutline()
                                    .clickable(role = Role.Checkbox) { onlyReachable = !onlyReachable }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (onlyReachable) Icons.Default.CheckCircle else Icons.Default.SignalCellularAlt,
                                    contentDescription = null,
                                    tint = activeFilterColor,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = strings.localized(
                                        "Только живые (%d)",
                                        "Alive only (%d)"
                                    ).format(reachableServersCount),
                                    color = activeFilterColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        for ((goal, count) in verifiedGoalCounts.entries.sortedBy { it.key.ordinal }) {
                            val badge = serviceBadgeLabel(goal) ?: continue
                            val isGoalActive = activeGoalFilter == goal
                            val chipColor = if (isGoalActive) colors.accentCyan else colors.textSecondary
                            Row(
                                modifier = Modifier
                                    .testTag("filterGoal:${goal.name}")
                                    .liquidGlass(
                                        cornerRadius = 11,
                                        innerSheen = isGoalActive,
                                        accentBorder = if (isGoalActive) colors.accentCyan.copy(alpha = 0.65f) else colors.borderSubtle.copy(alpha = 0.45f),
                                        tint = if (isGoalActive) colors.accentCyan.copy(alpha = 0.14f) else null,
                                        borderAlpha = 0.45f
                                    )
                                    .tvFocusOutline()
                                    .clickable(role = Role.Checkbox) {
                                        selectedGoalFilter = if (isGoalActive) null else goal.name
                                    }
                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "$badge ✓ ($count)",
                                    color = chipColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
                // Secondary Subscription Isolation Strip in ALL Mode (when flat list is active)
                if (activeViewMode == NodeViewMode.ALL && realSubscriptions.isNotEmpty() && !isGroupedBySub) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val isAllActiveSelected = selectedFilterSubId == null
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (isAllActiveSelected) colors.accentCyan.copy(alpha = 0.18f) else colors.surface.copy(alpha = 0.4f))
                                .border(
                                    width = 1.dp,
                                    color = if (isAllActiveSelected) colors.accentCyan else colors.borderSubtle.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(9.dp)
                                )
                                .tvFocusOutline().clickable { selectedFilterSubId = null }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = String.format(strings.uiAllActive, activeServersCount),
                                color = if (isAllActiveSelected) colors.accentCyan else colors.textSecondary,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (isAllActiveSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }

                        realSubscriptions.forEach { sub ->
                            val isSubSelected = selectedFilterSubId == sub.id
                            val isEnabled = sub.enabled
                            val chipColor = when {
                                !isEnabled -> colors.textTertiary
                                sub.id in com.danieldk.splatevpn.SplateConstants.PRESET_SUB_IDS -> colors.accentCyan
                                else -> colors.accentAmber
                            }
                            Row(
                                modifier = Modifier
                                    .graphicsLayer { alpha = if (isEnabled || isSubSelected) 1f else 0.65f }
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(
                                        if (isSubSelected) chipColor.copy(alpha = 0.2f) else colors.surface.copy(alpha = 0.4f)
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (isSubSelected) chipColor else colors.borderSubtle.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(9.dp)
                                    )
                                    .tvFocusOutline().clickable {
                                        selectedFilterSubId = if (selectedFilterSubId == sub.id) null else sub.id
                                    }
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (!isEnabled) {
                                    Icon(
                                        Icons.Default.VisibilityOff,
                                        contentDescription = strings.subscriptionDisabled,
                                        tint = chipColor,
                                        modifier = Modifier.size(11.dp)
                                    )
                                }
                                Text(
                                    text = "${subscriptionDisplayName(sub.id, sub.name, strings)} (${sub.nodeCount})",
                                    color = if (isSubSelected) chipColor else colors.textSecondary,
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (isSubSelected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }

            // Content Area depending on Active View Mode
            when (activeViewMode) {
                NodeViewMode.ALL -> {
                    val pullRefreshState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
                    val onPullRefresh: () -> Unit = {
                        if (!isUpdatingAllSubs && updatingSubIds.isEmpty() && realSubscriptions.any { it.url.isNotBlank() }) {
                            isUpdatingAllSubs = true
                            viewModel.updateAllSubscriptions { report ->
                                isUpdatingAllSubs = false
                                subscriptionUpdateReport = report
                            }
                        }
                    }

                    val listPreamble: @Composable () -> Unit = listPreamble@{
                        if (folderSelection != null) return@listPreamble
                        commonListPreamble()
                        // Active Subscription Banner (when filtered to a specific subscription in flat list mode)
                        if (activeSubEntity != null) {
                            Spacer(modifier = Modifier.height(5.dp))
                            ActiveSubscriptionBanner(
                                sub = activeSubEntity,
                                isUpdating = activeSubEntity.id in updatingSubIds,
                                isPinging = isPinging,
                                pingProgress = pingProgress,
                                onStopPing = viewModel::cancelPingChecks,
                                onToggleEnabled = { enabled ->
                                    viewModel.toggleSubscriptionEnabled(activeSubEntity.id, enabled)
                                    val msg = String.format(
                                        if (enabled) strings.subscriptionEnabledMessage else strings.subscriptionDisabledMessage,
                                        subscriptionDisplayName(activeSubEntity.id, activeSubEntity.name, strings)
                                    )
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                },
                                onToggleAutoUpdate = { auto ->
                                    viewModel.toggleSubscriptionAutoUpdate(activeSubEntity.id, auto)
                                    Toast.makeText(
                                        context,
                                        if (auto) strings.subscriptionAutoEnabledMessage else strings.subscriptionAutoDisabledMessage,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onEdit = { if (!isProtectedWtpn(activeSubEntity.id, activeSubEntity.url)) editingSubscription = activeSubEntity },
                                onDelete = { deletingSub = activeSubEntity },
                                onPing = {
                                    viewModel.testSubscriptionPings(activeSubEntity.id) { summary ->
                                        Toast.makeText(context, pingResources.getString(com.danieldk.splatevpn.R.string.server_ping_result, subscriptionDisplayName(activeSubEntity.id, activeSubEntity.name, strings), summary.checked, summary.available), Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onUpdate = {
                                    viewModel.updateSubscription(activeSubEntity.id) { res ->
                                        res.onSuccess { count ->
                                            Toast.makeText(context, String.format(strings.subUpdatedSuccess, count), Toast.LENGTH_SHORT).show()
                                        }.onFailure { err ->
                                            Toast.makeText(context, String.format(strings.errorPrefix, err.message ?: ""), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                onShare = { if (!isProtectedWtpn(activeSubEntity.id, activeSubEntity.url)) sharingSub = activeSubEntity },
                                onDismiss = ::closeFolder
                            )
                        }

                        // Matching Subscriptions strip during search (so users can find & manage any subscription by name or URL)
                        if (searchQuery.isNotBlank() && selectedFilterSubId == null && filteredSubscriptions.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                filteredSubscriptions.forEach { sub ->
                                    val subNodes = serversBySubId[sub.id].orEmpty()
                                    val isPreset = sub.id in com.danieldk.splatevpn.SplateConstants.PRESET_SUB_IDS
                                    SubscriptionGroupHeader(
                                        group = ServerGroup(
                                            id = sub.id,
                                            title = subscriptionDisplayName(sub.id, sub.name, strings),
                                            isPreset = isPreset,
                                            isPersonal = false,
                                            subId = sub.id,
                                            servers = subNodes
                                        ),
                                        isCollapsed = true,
                                        isEnabled = sub.enabled,
                                        isPinging = isPinging,
                                        pingProgress = pingProgress,
                                        pingEnabled = !isPinging,
                                        onPing = {
                                            viewModel.testSubscriptionPings(sub.id) { summary ->
                                                Toast.makeText(context, pingResources.getString(com.danieldk.splatevpn.R.string.server_ping_result, subscriptionDisplayName(sub.id, sub.name, strings), summary.checked, summary.available), Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onToggleCollapse = {
                                            searchQuery = ""
                                            if (isGroupedBySub) {
                                                expandedSubIds = expandedSubIds + sub.id
                                            } else {
                                                selectedFilterSubId = sub.id
                                            }
                                        },
                                        onToggleEnabled = { enabled ->
                                            viewModel.toggleSubscriptionEnabled(sub.id, enabled)
                                            val msg = String.format(
                                                if (enabled) strings.subscriptionEnabledMessage else strings.subscriptionDisabledMessage,
                                                subscriptionDisplayName(sub.id, sub.name, strings)
                                            )
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        },
                                        onToggleAutoUpdate = { auto ->
                                            viewModel.toggleSubscriptionAutoUpdate(sub.id, auto)
                                            Toast.makeText(
                                                context,
                                                if (auto) strings.subscriptionAutoEnabledMessage else strings.subscriptionAutoDisabledMessage,
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        subscription = sub,
                                        onDetails = { if (!isProtectedWtpn(sub.id, sub.url)) editingSubscription = sub },
                                        onRefresh = {
                                            viewModel.updateSubscription(sub.id) { res ->
                                                res.onSuccess { count ->
                                                    Toast.makeText(context, String.format(strings.subUpdatedSuccess, count), Toast.LENGTH_SHORT).show()
                                                }.onFailure { err ->
                                                    Toast.makeText(context, String.format(strings.errorPrefix, err.message ?: ""), Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        },
                                        isUpdating = sub.id in updatingSubIds,
                                        onStopPing = viewModel::cancelPingChecks,
                                        onShare = { if (!isProtectedWtpn(sub.id, sub.url)) sharingSub = sub },
                                        onDelete = { deletingSub = sub }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                    }

                    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
                        isRefreshing = isUpdatingAllSubs,
                        onRefresh = onPullRefresh,
                        state = pullRefreshState,
                        modifier = Modifier.fillMaxSize(),
                        indicator = {
                            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                                state = pullRefreshState,
                                isRefreshing = isUpdatingAllSubs,
                                modifier = Modifier
                                    .align(Alignment.TopCenter),
                                color = colors.accentCyan,
                                containerColor = colors.surface
                            )
                        }
                    ) {
                        Box(Modifier.fillMaxSize().nestedScroll(headerScrollConnection)) {
                        ServerListSection(
                            listState = listState,
                            topContent = listPreamble,
                            bottomContent = {
                                if (folderSelection == null && searchQuery.isBlank() && selectedFilterSubId == null) {
                                    if (realSubscriptions.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        com.danieldk.splatevpn.ui.components.SourcePrivacyCard(viewModel, compact = true)
                                    }
                                    if (hasMissingPresets) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        TextButton(
                                            modifier = Modifier.fillMaxWidth().testTag("restorePresetSubscriptionsBanner"),
                                            enabled = !restoringPresets,
                                            onClick = {
                                                viewModel.restorePresetSubscriptions { result ->
                                                    val message = result.fold(
                                                        onSuccess = { count ->
                                                            if (count == 0) strings.localized("Все встроенные подписки уже на месте", "All built-in subscriptions are already present")
                                                            else String.format(strings.localized("Восстановлено подписок: %d", "Subscriptions restored: %d"), count)
                                                        },
                                                        onFailure = { strings.localized("Не удалось восстановить подписки. Попробуйте ещё раз.", "Could not restore subscriptions. Try again.") }
                                                    )
                                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        ) {
                                            Icon(Icons.Default.SettingsBackupRestore, null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(if (restoringPresets) strings.localized("Восстанавливаем подписки…", "Restoring subscriptions…") else strings.uiRestorePresets)
                                        }
                                    }
                                }
                            },
                            servers = filteredServers,
                            subscriptions = if (selectedFilterSubId == null && searchQuery.isBlank()) realSubscriptions else emptyList(),
                            suppressEmptyState = (searchQuery.isNotBlank() && filteredSubscriptions.isNotEmpty()) || activeSubEntity != null,
                            selectedServer = selectedServer,
                            isAutoBalancerVisible = folderSelection == null && searchQuery.isBlank() && selectedFilterSubId == null && activeServersCount > 0,
                            isPinging = isPinging,
                            isGrouped = (isGroupedBySub || folderSelection != null) && selectedFilterSubId == null && searchQuery.isBlank(),
                            expandedGroups = if (folderSelection == null) expandedSubIds else emptySet(),
                            folderSelection = folderSelection,
                            onStartFolderSelection = ::startFolderSelection,
                            onToggleFolderSelection = { id ->
                                folderSelection?.let { selected -> folderSelection = if (id in selected) selected - id else selected + id }
                            },
                            onToggleGroupCollapse = { groupId ->
                                expandedSubIds = if (groupId in expandedSubIds) expandedSubIds - groupId else expandedSubIds + groupId
                            },
                            subscriptionsMap = subscriptionsMap,
                            unfilteredServersBySubId = serversBySubId,
                            onClearFilters = if (hasActiveHealthFilter) ::clearNodeFilters else null,
                            onSubscriptionDetails = { if (!isProtectedWtpn(it.id, it.url)) editingSubscription = it },
                            onToggleSubEnabled = { subId, enabled ->
                                viewModel.toggleSubscriptionEnabled(subId, enabled)
                                val sub = subscriptionsMap[subId]
                                val subName = sub?.let { subscriptionDisplayName(it.id, it.name, strings) } ?: ""
                                val msg = String.format(if (enabled) strings.subscriptionEnabledMessage else strings.subscriptionDisabledMessage, subName)
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            },
                            onToggleSubAutoUpdate = { subId, auto ->
                                viewModel.toggleSubscriptionAutoUpdate(subId, auto)
                                Toast.makeText(
                                    context,
                                    if (auto) strings.subscriptionAutoEnabledMessage else strings.subscriptionAutoDisabledMessage,
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onShareSubscription = { sub -> if (!isProtectedWtpn(sub.id, sub.url)) sharingSub = sub },
                            onDeleteSubscription = { sub -> deletingSub = sub },
                            onSelectServer = { viewModel.selectServer(it) },
                            onEditServer = { if (!isProtectedWtpn(it.subId, subscriptionsMap[it.subId]?.url)) editingServer = it },
                            onDeleteServer = { deletingServer = it },
                            onQuickDeleteServer = ::quickDeletePersonalServer,
                            onShareServer = { if (!isProtectedWtpn(it.subId, subscriptionsMap[it.subId]?.url)) sharingServer = it },
                            viewModel = viewModel,
                            onEnterSelectionMode = ::enterPersonalSelectionMode,
                            suppressJumpPill = snackbarHostState.currentSnackbarData != null,
                            onAddClick = {
                                initialImportPayload = ""
                                showAddUnifiedSheet = true
                            }
                        )
                        }
                    }
                }

                NodeViewMode.PERSONAL -> {

                    if (personalServers.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .liquidGlass(cornerRadius = 16, innerSheen = true, accentBorder = colors.accentEmerald.copy(alpha = 0.4f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = colors.accentEmerald, modifier = Modifier.size(28.dp))
                                }
                                Text(
                                    text = strings.uiNoPersonal,
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = strings.uiPersonalHint,
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 24.dp)
                                )
                                Button(
                                    onClick = {
                                        initialImportPayload = ""
                                        showAddUnifiedSheet = true
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accentEmerald),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.uiAddConfig, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    } else {
                        val validPersonalIds = remember(personalServers) { personalServers.mapTo(hashSetOf()) { it.id } }
                        LaunchedEffect(validPersonalIds) {
                            if (selectedPersonalIdsForDeletion.isNotEmpty()) {
                                val pruned = selectedPersonalIdsForDeletion.intersect(validPersonalIds)
                                if (pruned.size != selectedPersonalIdsForDeletion.size) {
                                    selectedPersonalIdsForDeletion = pruned
                                }
                            }
                            if (validPersonalIds.isEmpty() && isPersonalSelectionMode) {
                                exitPersonalSelectionMode()
                            }
                        }
                        val visiblePersonalIds = remember(filteredServers) { filteredServers.mapTo(linkedSetOf()) { it.id } }
                        val allVisibleSelected = visiblePersonalIds.isNotEmpty() && visiblePersonalIds.all { it in selectedPersonalIdsForDeletion }
                        val personalListPreamble: @Composable () -> Unit = {
                            commonListPreamble()
                            AnimatedVisibility(
                                visible = isPersonalSelectionMode && filteredServers.isNotEmpty(),
                                enter = expandVertically(tween(180)) + fadeIn(tween(150)),
                                exit = shrinkVertically(tween(150)) + fadeOut(tween(120))
                            ) {
                                Column {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    PersonalBatchDeleteBar(
                                        selectedCount = selectedPersonalIdsForDeletion.size,
                                        visibleCount = visiblePersonalIds.size,
                                        allVisibleSelected = allVisibleSelected,
                                        onToggleSelectAll = {
                                            selectedPersonalIdsForDeletion = if (allVisibleSelected) {
                                                selectedPersonalIdsForDeletion - visiblePersonalIds
                                            } else {
                                                selectedPersonalIdsForDeletion + visiblePersonalIds
                                            }
                                        },
                                        onDeleteSelected = {
                                            if (selectedPersonalIdsForDeletion.isNotEmpty()) {
                                                showBatchDeleteConfirm = true
                                            }
                                        },
                                        onCancel = ::exitPersonalSelectionMode
                                    )
                                }
                            }
                        }
                        Box(Modifier.fillMaxSize().nestedScroll(headerScrollConnection)) {
                        ServerListSection(
                            listState = listState, topContent = personalListPreamble,
                            servers = filteredServers,
                            unfilteredServersBySubId = serversBySubId,
                            onClearFilters = if (hasActiveHealthFilter) ::clearNodeFilters else null,
                            selectedServer = selectedServer,
                            isAutoBalancerVisible = false,
                            isPinging = isPinging,
                            isGrouped = true,
                            expandedGroups = if (isPersonalSelectionMode) expandedSubIds + "personal" else expandedSubIds,
                            onToggleGroupCollapse = { id -> expandedSubIds = if (id in expandedSubIds) expandedSubIds - id else expandedSubIds + id },
                            onSelectServer = { viewModel.selectServer(it) },
                            onEditServer = { if (!isProtectedWtpn(it.subId, subscriptionsMap[it.subId]?.url)) editingServer = it },
                            onDeleteServer = { deletingServer = it },
                            onQuickDeleteServer = ::quickDeletePersonalServer,
                            onShareServer = { if (!isProtectedWtpn(it.subId, subscriptionsMap[it.subId]?.url)) sharingServer = it },
                            viewModel = viewModel,
                            selectionMode = isPersonalSelectionMode,
                            selectedIdsForDeletion = selectedPersonalIdsForDeletion,
                            onToggleSelection = { id ->
                                selectedPersonalIdsForDeletion = if (id in selectedPersonalIdsForDeletion) {
                                    selectedPersonalIdsForDeletion - id
                                } else {
                                    selectedPersonalIdsForDeletion + id
                                }
                            },
                            onEnterSelectionMode = ::enterPersonalSelectionMode,
                            suppressJumpPill = snackbarHostState.currentSnackbarData != null,
                            onAddClick = {
                                initialImportPayload = ""
                                showAddUnifiedSheet = true
                            }
                        )
                        }
                    }
                }
            }
            }
            }
            }
        )

        deletingServer?.let { server ->
            ConfirmServerManagementDelete(strings.localized("Удалить сервер?", "Delete server?"),
                serverManagementName(server),
                onDismiss = { deletingServer = null },
                onDelete = { viewModel.deleteServer(server.id); deletingServer = null })
        }

        if (showBatchDeleteConfirm && selectedPersonalIdsForDeletion.isNotEmpty()) {
            val targets = selectedPersonalIdsForDeletion.toList()
            val count = targets.size
            AlertDialog(
                onDismissRequest = { showBatchDeleteConfirm = false },
                containerColor = colors.surfaceElevated,
                title = {
                    com.danieldk.splatevpn.ui.components.SplateDialogHeader(
                        title = strings.localized("Удалить выбранные серверы?", "Delete selected servers?"),
                        icon = Icons.Default.DeleteSweep,
                        accent = colors.accentCrimson
                    )
                },
                text = {
                    Text(
                        text = strings.localized(
                            "Будет удалено личных серверов: %d. Это действие нельзя отменить.",
                            "%d personal servers will be deleted. This action cannot be undone."
                        ).format(count),
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showBatchDeleteConfirm = false
                            viewModel.deleteServers(targets) { deleted ->
                                if (deleted > 0) {
                                    Toast.makeText(
                                        context,
                                        String.format(strings.localized("Удалено серверов: %d", "Deleted servers: %d"), deleted),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            exitPersonalSelectionMode()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentCrimson, contentColor = contentColorOn(colors.accentCrimson))
                    ) {
                        Text(
                            text = "${strings.delete} ($count)",
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBatchDeleteConfirm = false }) {
                        Text(strings.cancel, color = colors.textSecondary)
                    }
                }
            )
        }

        editingSubscription?.let { editing ->
            val sub = subscriptions.firstOrNull { it.id == editing.id } ?: editing
            val history by remember(sub.id) { viewModel.subscriptionUpdateHistory(sub.id) }.collectAsState(initial = emptyList())
            SubscriptionDetailsDialog(
                sub = sub,
                autoUpdateInterval = autoUpdateInterval,
                onDismiss = { editingSubscription = null },
                onSave = { name, url, backup, callback -> viewModel.editSubscription(sub.id, name, url, backup, callback) },
                history = history,
                onRetention = { enabled, callback -> viewModel.setSubscriptionRetention(sub.id, enabled, callback) },
                onRules = { enabled, expected, callback -> viewModel.setSubscriptionRulesEnabled(sub.id, enabled, expected, callback) },
                onPurge = { callback -> viewModel.purgeRetainedNodes(sub.id, callback) },
                hwidEnabled = { url -> viewModel.isSubscriptionHwidEnabled(url).takeIf { viewModel.canSendSubscriptionHwid(url) } },
                onHwidChange = viewModel::setSubscriptionHwidEnabled,
                loadDeviceDefaults = viewModel::loadSubscriptionDeviceDefaults,
                getDeviceProfile = viewModel::getSubscriptionDeviceProfile,
                onDeviceProfileChange = viewModel::setSubscriptionDeviceProfile,
                getUserAgent = viewModel::getSubscriptionUserAgent,
                getResolvedUserAgent = viewModel::getLastResolvedSubscriptionUserAgent,
                onUserAgentChange = viewModel::setSubscriptionUserAgent
            )
        }
        subscriptionUpdateReport?.let { report ->
            AlertDialog(
                onDismissRequest = { subscriptionUpdateReport = null },
                containerColor = colors.surface,
                title = {
                    com.danieldk.splatevpn.ui.components.SplateDialogHeader(
                        title = strings.subscriptionUpdateAll,
                        icon = Icons.Default.Sync,
                        accent = if (report.failures.isEmpty()) colors.accentEmerald else colors.accentAmber,
                        onClose = { subscriptionUpdateReport = null }
                    )
                },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.danieldk.splatevpn.ui.components.SplateDialogInsetCard {
                            Text(
                                text = if (report.updated == 0 && report.failures.isEmpty()) strings.subscriptionNoUpdates
                                else String.format(strings.subscriptionRefreshSummary, report.updated, report.failures.size),
                                color = colors.textPrimary,
                                fontSize = 13.sp
                            )
                        }
                        report.failures.forEach { (name, error) ->
                            com.danieldk.splatevpn.ui.components.SplateDialogInsetCard(
                                accentBorder = colors.accentCrimson.copy(alpha = 0.5f),
                                borderAlpha = 0.6f,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(name, color = colors.accentCrimson, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    com.danieldk.splatevpn.ui.subscriptionErrorText(com.danieldk.splatevpn.ui.theme.LocalAppResources.current, error),
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { subscriptionUpdateReport = null }) { Text(strings.close) } }
            )
        }

        // Delete Subscription Confirmation Dialog
        if (deletingSub != null) {
            val targetSub = deletingSub!!
            AlertDialog(
                onDismissRequest = { deletingSub = null },
                containerColor = colors.surface,
                title = {
                    com.danieldk.splatevpn.ui.components.SplateDialogHeader(
                        title = strings.subscriptionDeleteTitle,
                        icon = Icons.Default.DeleteOutline,
                        accent = colors.accentCrimson
                    )
                },
                text = {
                    Text(
                        text = String.format(strings.subscriptionDeleteMessage, subscriptionDisplayName(targetSub.id, targetSub.name, strings), targetSub.nodeCount),
                        color = colors.textSecondary,
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.deleteSubscription(targetSub.id)
                            if (selectedFilterSubId == targetSub.id) closeFolder()
                            deletingSub = null
                            Toast.makeText(context, strings.subDeletedSuccess, Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentCrimson)
                    ) {
                        Text(strings.delete, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deletingSub = null }) {
                        Text(strings.cancel, color = colors.textSecondary)
                    }
                }
            )
        }

        // Edit Server Dialog
        if (editingServer != null) {
            EditServerDialog(
                server = editingServer!!,
                onDismiss = { editingServer = null },
                onSave = { updated, onResult ->
                    viewModel.updateServer(updated) { result ->
                        result.onSuccess { Toast.makeText(context, strings.serverUpdatedSuccess, Toast.LENGTH_SHORT).show() }
                        onResult(result)
                    }
                }
            )
        }

        // Server Share & QR Export Dialog
        if (sharingServer != null) {
            ServerShareDialog(
                server = sharingServer!!,
                onDismiss = { sharingServer = null }
            )
        }

        // Subscription Share & QR Export Dialog
        if (sharingSub != null) {
            SubscriptionShareDialog(
                sub = sharingSub!!,
                onDismiss = { sharingSub = null }
            )
        }

        // Unified Add Config / Subscription Bottom Sheet
        if (showAddUnifiedSheet) {
            AddConfigBottomSheet(
                viewModel = viewModel,
                initialText = initialImportPayload,
                onDismissRequest = {
                    showAddUnifiedSheet = false
                    initialImportPayload = ""
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 720.dp)
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp + LocalBottomDockInset.current)
        ) { data ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .frostedGlass(cornerRadius = 16.dp, elevation = 10.dp)
                    .border(1.dp, colors.borderMedium.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = colors.accentCrimson, modifier = Modifier.size(18.dp))
                Text(
                    text = data.visuals.message,
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                data.visuals.actionLabel?.let { action ->
                    TextButton(
                        onClick = { data.performAction() },
                        modifier = Modifier.testTag("undoDeleteServerAction")
                    ) {
                        Text(action, color = colors.accentCyan, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}


@Composable
private fun ServerBrowserPanels(
    controls: @Composable () -> Unit,
    results: @Composable (Modifier) -> Unit
) {
    if (LocalMainWindowLayout.current == MainWindowLayout.TwoPane) {
        Row(
            Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Column(Modifier.weight(0.44f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                controls()
            }
            results(Modifier.weight(0.56f))
        }
    } else {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(top = 8.dp, start = 16.dp, end = 16.dp)) {
            controls()
            results(Modifier.weight(1f))
        }
    }
}

@Composable
internal fun PingScanProgressIcon(
    isPinging: Boolean,
    progress: Float?,
    tint: Color,
    idleIcon: ImageVector = Icons.Default.NetworkCheck,
    ringSize: Dp = 22.dp,
    stopIconSize: Dp = 11.dp,
    strokeWidth: Dp = 2.dp
) {
    if (!isPinging) {
        Icon(idleIcon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        return
    }
    Box(modifier = Modifier.size(ringSize), contentAlignment = Alignment.Center) {
        if (progress != null) {
            val animatedProgress by animateFloatAsState(
                targetValue = progress.coerceIn(0f, 1f),
                animationSpec = tween(durationMillis = 180),
                label = "pingScanProgress"
            )
            CircularProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxSize(),
                color = tint,
                trackColor = tint.copy(alpha = 0.22f),
                strokeWidth = strokeWidth,
                strokeCap = StrokeCap.Round
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.fillMaxSize(),
                color = tint,
                trackColor = tint.copy(alpha = 0.22f),
                strokeWidth = strokeWidth,
                strokeCap = StrokeCap.Round
            )
        }
        Icon(Icons.Default.Stop, contentDescription = null, tint = tint, modifier = Modifier.size(stopIconSize))
    }
}

@Composable
private fun ServerToolAction(
    label: String,
    description: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    action: Boolean = false,
    enabled: Boolean = true,
    rotation: Float = 0f,
    iconContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val highlighted = selected || action
    val foreground = when {
        !enabled && rotation == 0f -> colors.textTertiary
        highlighted || rotation != 0f -> accent
        else -> colors.textSecondary
    }
    Column(
        modifier.height(48.dp).clip(RoundedCornerShape(12.dp))
            .background(if (highlighted) accent.copy(alpha = if (action) 0.13f else 0.16f) else Color.Transparent)
            .semantics { contentDescription = description; semanticsSelected = selected }
            .tactileClickable(enabled = enabled, targetScale = 0.94f, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        if (iconContent != null) {
            iconContent()
        } else {
            Icon(icon, null, Modifier.size(17.dp).graphicsLayer { rotationZ = rotation }, tint = foreground)
        }
        Text(label, color = foreground, fontSize = 10.5.sp, lineHeight = 13.sp,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ServerCategoryTabs(
    mode: NodeViewMode,
    nodeCount: Int,
    enabledSubscriptionCount: Int,
    subscriptionCount: Int,
    personalCount: Int,
    onSelect: (NodeViewMode) -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labels = listOf(strings.subscriptionNodesLabel, strings.personalNodesLabel)
    val counts = listOf(nodeCount.toString(), personalCount.toString())
    val labelStyle = LocalTextStyle.current.copy(
        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Account for the strip's outer padding (4dp x 2) and the single gap (4dp) between 2 segments.
        val slotWidth = ((maxWidth - 12.dp) / 2).coerceAtLeast(1.dp)
        val widestLabel = labels.maxOf {
            textMeasurer.measure(it, style = labelStyle, softWrap = false, maxLines = 1).size.width
        }
        val showIcons = with(density) { widestLabel.toDp() + 36.dp <= slotWidth }
        val textWidth = (slotWidth - 12.dp - if (showIcons) 24.dp else 0.dp).coerceAtLeast(1.dp)
        // Leave a rounding guard for the Row's integer-pixel weight distribution.
        val textWidthPx = with(density) { (textWidth.roundToPx() - 2).coerceAtLeast(1) }
        val measuredLabels = labels.map {
            textMeasurer.measure(
                it, style = labelStyle, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                constraints = Constraints(maxWidth = textWidthPx)
            )
        }
        val titleHeight = with(density) { measuredLabels.maxOf { it.size.height }.toDp() + 2.dp }
        val requiredHeight = titleHeight + with(density) { 12.sp.toDp() } + 12.dp
        SlidingTabStrip(
            selectedIndex = if (mode == NodeViewMode.PERSONAL) 1 else 0,
            accents = listOf(colors.accentCyan, colors.accentEmerald),
            onSelect = { onSelect(if (it == 1) NodeViewMode.PERSONAL else NodeViewMode.ALL) },
            modifier = Modifier.testTag("serverCategoryTabs"),
            tabHeight = maxOf(48.dp * maxOf(1f, density.fontScale), requiredHeight)
        ) { highlighted ->
            ServerCategorySegment(
                labels[0], counts[0], Icons.Default.Dns, showIcons, titleHeight, labelStyle,
                highlighted == 0, colors.accentCyan, Modifier.weight(1f).testTag("serverCategory:ALL")
            ) { onSelect(NodeViewMode.ALL) }
            ServerCategorySegment(
                labels[1], counts[1], Icons.Default.Lock, showIcons, titleHeight, labelStyle,
                highlighted == 1, colors.accentEmerald, Modifier.weight(1f).testTag("serverCategory:PERSONAL")
            ) { onSelect(NodeViewMode.PERSONAL) }
        }
    }
}

@Composable
private fun ServerCategorySegment(
    label: String,
    count: String,
    icon: ImageVector,
    showIcon: Boolean,
    titleHeight: Dp,
    labelStyle: TextStyle,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    Column(
        modifier = modifier.fillMaxHeight()
            .clip(RoundedCornerShape(10.dp))
            .semantics { semanticsSelected = selected; contentDescription = "$label, $count" }
            .tactileClickable(onClick = onClick).padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Row(
            Modifier.testTag("serverCategoryContent:$label"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showIcon) {
                Icon(
                    icon, contentDescription = null,
                    tint = if (selected) accent else colors.textSecondary,
                    modifier = Modifier.size(18.dp).testTag("serverCategoryIcon:$label")
                )
            }
            Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.heightIn(min = titleHeight), contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        color = if (selected) accent else colors.textSecondary,
                        style = labelStyle, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    count, color = if (selected) accent else colors.textSecondary,
                    fontSize = 10.sp, lineHeight = 12.sp, fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Active Subscription Banner when user filters by a specific subscription in flat list mode.
 */
@Composable
private fun ActiveSubscriptionBanner(
    sub: SubscriptionEntity,
    isUpdating: Boolean,
    isPinging: Boolean = false,
    pingProgress: Float? = null,
    onToggleEnabled: ((Boolean) -> Unit)? = null,
    onToggleAutoUpdate: ((Boolean) -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onPing: () -> Unit = {},
    onUpdate: () -> Unit,
    onShare: () -> Unit = {},
    onDismiss: () -> Unit,
    onStopPing: () -> Unit = {}
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val resources = LocalAppResources.current
    val protectedSub = isProtectedWtpn(sub.id, sub.url)
    val bannerAccent = if (sub.enabled) colors.accentAmber else colors.textTertiary
    var menuOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    cornerRadius = 14,
                    elevated = true,
                    innerSheen = true,
                    accentBorder = bannerAccent.copy(alpha = 0.45f)
                )
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .liquidGlass(cornerRadius = 9, accentBorder = bannerAccent.copy(alpha = 0.45f), innerSheen = sub.enabled),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = bannerAccent, modifier = Modifier.size(16.dp))
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subscriptionDisplayName(sub.id, sub.name, strings),
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (sub.enabled) "${String.format(strings.subscriptionNodes, sub.nodeCount)} · ${formatSubUpdated(sub.lastUpdated, strings)}"
                        else if (sub.lastUpdated > 0L) "${strings.uiDisabledNodesHidden} · ${formatSubUpdated(sub.lastUpdated, strings)}"
                        else strings.uiDisabledNodesHidden,
                    color = if (sub.enabled) colors.accentAmber else colors.accentCrimson.copy(alpha = 0.85f),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            IconButton(
                onClick = if (isPinging) onStopPing else onPing,
                enabled = isPinging || sub.enabled,
                modifier = Modifier.size(44.dp).semantics {
                    contentDescription = resources.getString(if (isPinging) com.danieldk.splatevpn.R.string.server_stop_checks else com.danieldk.splatevpn.R.string.server_check_servers)
                }
            ) {
                PingScanProgressIcon(
                    isPinging = isPinging,
                    progress = pingProgress,
                    tint = if (isPinging || sub.enabled) colors.accentEmerald else colors.textTertiary
                )
            }
            IconButton(
                onClick = onUpdate,
                enabled = !isUpdating,
                modifier = Modifier.size(44.dp)
            ) {
                if (isUpdating) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accentAmber)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = strings.refresh, tint = colors.accentAmber, modifier = Modifier.size(20.dp))
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(44.dp)) {
                    Icon(
                        Icons.Default.MoreVert,
                        resources.getString(com.danieldk.splatevpn.R.string.server_folder_options),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                    if (onEdit != null && !protectedSub) {
                        DropdownMenuItem(text = { Text(strings.edit) }, onClick = { menuOpen = false; onEdit() })
                    }
                    if (onToggleAutoUpdate != null) {
                        DropdownMenuItem(
                            text = { Text("${if (sub.autoUpdate) "✓ " else ""}${strings.subscriptionAutoUpdate}") },
                            onClick = { menuOpen = false; onToggleAutoUpdate(!sub.autoUpdate) }
                        )
                    }
                    if (onToggleEnabled != null) {
                        DropdownMenuItem(
                            text = { Text(resources.getString(if (sub.enabled) com.danieldk.splatevpn.R.string.folder_disable else com.danieldk.splatevpn.R.string.folder_enable)) },
                            onClick = { menuOpen = false; onToggleEnabled(!sub.enabled) }
                        )
                    }
                    if (sub.url.isNotBlank() && !protectedSub) {
                        DropdownMenuItem(text = { Text(strings.shareSubscriptionTitle) }, onClick = { menuOpen = false; onShare() })
                    }
                    if (onDelete != null) {
                        DropdownMenuItem(
                            text = { Text(strings.delete, color = colors.accentCrimson) },
                            enabled = !isUpdating,
                            onClick = { menuOpen = false; onDelete() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(resources.getString(com.danieldk.splatevpn.R.string.server_back)) },
                        onClick = { menuOpen = false; onDismiss() }
                    )
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().liquidGlass(
                cornerRadius = 12,
                backgroundColor = colors.surface.copy(alpha = .97f),
                innerSheen = false
            ).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (sub.lastError.isNotBlank()) {
                SubscriptionErrorStrip(sub = sub, resources = resources, colors = colors)
            }
            SubscriptionUsageSummary(sub)
            com.danieldk.splatevpn.ui.components.SubscriptionPublisherDetails(sub.publisherMetadataJson, compact = true, framed = false)
        }
    }
}

/**
 * Unified Compact Search Bar Field with optional inline quick action buttons
 */
@Composable
private fun SearchBarField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    colors: AppThemeColors,
    onPasteClick: (() -> Unit)? = null,
    onQrClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 14, innerSheen = true)
            .padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(
                color = colors.textPrimary,
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace
            ),
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                innerTextField()
            }
        )
        if (value.isNotEmpty()) {
            IconButton(
                onClick = { onValueChange("") },
                modifier = Modifier.size(38.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else {
            if (onPasteClick != null) {
                IconButton(
                    onClick = onPasteClick,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = "Paste Link",
                        tint = colors.accentCyan,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            if (onQrClick != null) {
                IconButton(
                    onClick = onQrClick,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = "Scan QR / Add",
                        tint = colors.accentAmber,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }
    }
}

internal data class ServerGroup(
    val id: String,
    val title: String,
    val isPreset: Boolean,
    val isPersonal: Boolean,
    val subId: String?,
    val servers: List<ServerNode>,
    val totalNodeCount: Int = servers.size
)

@Composable
private fun ActiveNodeFilterBanner(
    onlyReachable: Boolean,
    activeGoal: com.danieldk.splatevpn.data.BalancerGoal?,
    visibleCount: Int,
    totalCount: Int,
    onReset: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val resources = LocalAppResources.current
    val filterSummary = buildList {
        if (onlyReachable) add(resources.getString(com.danieldk.splatevpn.R.string.server_filter_alive_only))
        activeGoal?.let(::serviceBadgeLabel)?.let { add("$it ✓") }
    }.joinToString(", ")
    if (filterSummary.isEmpty()) return

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("activeNodeFilterBanner")
            .liquidGlass(
                cornerRadius = 12,
                innerSheen = false,
                accentBorder = colors.accentCyan.copy(alpha = 0.45f),
                tint = colors.accentCyan.copy(alpha = 0.10f),
                borderAlpha = 0.5f
            )
            .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Default.FilterAlt,
            contentDescription = null,
            tint = colors.accentCyan,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = resources.getString(
                com.danieldk.splatevpn.R.string.server_active_filter_banner,
                filterSummary,
                visibleCount,
                totalCount
            ),
            color = colors.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        TextButton(
            onClick = onReset,
            modifier = Modifier.testTag("activeNodeFilterReset")
        ) {
            Text(
                text = resources.getString(com.danieldk.splatevpn.R.string.server_filter_reset_short),
                color = colors.accentCyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun SubscriptionUsageSummary(sub: SubscriptionEntity) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val used = sub.uploadBytes.coerceAtLeast(0).let { upload ->
        val download = sub.downloadBytes.coerceAtLeast(0)
        if (Long.MAX_VALUE - upload < download) Long.MAX_VALUE else upload + download
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (sub.totalBytes > 0) {
            val fraction = (used.toDouble() / sub.totalBytes).coerceIn(0.0, 1.0).toFloat()
            Text(String.format(strings.subQuotaRemaining, formatBytes((sub.totalBytes - used).coerceAtLeast(0)), formatBytes(sub.totalBytes)),
                color = colors.textSecondary, fontSize = 12.sp)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(4.dp),
                color = if (fraction >= .9f) colors.accentCrimson else colors.accentAmber)
        } else if (used > 0) {
            Text(strings.localized("Использовано: %s · Безлимит", "Used: %s · Unlimited").format(formatBytes(used)),
                color = colors.textSecondary, fontSize = 12.sp)
        }
        if (sub.expireTimestamp > 0) {
            val expired = System.currentTimeMillis() / 1000 >= sub.expireTimestamp
            val date = remember(sub.expireTimestamp) { SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(sub.expireTimestamp * 1000)) }
            Text(if (expired) strings.subExpired else String.format(strings.subExpireDate, date),
                color = if (expired) colors.accentCrimson else colors.textSecondary, fontSize = 12.sp)
        }
        if (sub.totalBytes <= 0 && used <= 0 && sub.expireTimestamp <= 0) {
            Text(LocalAppResources.current.getString(com.danieldk.splatevpn.R.string.node_limits_unknown), color = colors.textSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun PersonalBatchDeleteBar(
    selectedCount: Int,
    visibleCount: Int,
    allVisibleSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    onCancel: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(
                cornerRadius = 14,
                accentBorder = colors.accentCrimson.copy(alpha = 0.5f),
                innerSheen = true
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("personalSelectionActionBar"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Checklist,
                    contentDescription = null,
                    tint = colors.accentCrimson,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = strings.localized(
                        "Выбрано: %d из %d",
                        "Selected: %d of %d"
                    ).format(selectedCount, visibleCount),
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            IconButton(
                onClick = onCancel,
                modifier = Modifier.size(32.dp).testTag("personalSelectionCancel")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = strings.cancel,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .liquidGlass(cornerRadius = 10, innerSheen = true)
                    .tvFocusOutline()
                    .clickable(onClick = onToggleSelectAll)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
                    .testTag("personalSelectionToggleAll"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (allVisibleSelected) {
                        strings.localized("Снять все", "Clear all")
                    } else {
                        strings.localized("Выбрать все", "Select all")
                    },
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onDeleteSelected,
                enabled = selectedCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentCrimson, contentColor = contentColorOn(colors.accentCrimson)),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .testTag("personalSelectionDelete")
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (selectedCount > 0) "${strings.delete} ($selectedCount)" else strings.delete,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SubscriptionErrorStrip(
    sub: SubscriptionEntity,
    resources: android.content.res.Resources,
    colors: AppThemeColors,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.accentAmber.copy(alpha = 0.12f))
            .border(0.75.dp, colors.accentAmber.copy(alpha = 0.32f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            Icons.Default.WarningAmber,
            contentDescription = null,
            tint = colors.accentAmber,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = com.danieldk.splatevpn.ui.subscriptionErrorText(resources, sub.lastError),
            color = colors.accentAmber,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SubQuickChip(
    label: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    busy: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val fg = if (enabled) accent else colors.textTertiary
    Row(
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) accent.copy(alpha = 0.16f) else colors.surface.copy(alpha = 0.42f))
            .border(
                width = 0.85.dp,
                color = if (active) accent.copy(alpha = 0.55f) else colors.borderSubtle.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp)
            )
            .tvFocusOutline()
            .tactileClickable(enabled = enabled && !busy, targetScale = 0.94f, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.6.dp, color = accent)
        } else {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        }
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SubscriptionGroupHeader(
    group: ServerGroup, isCollapsed: Boolean, isEnabled: Boolean,
    isPinging: Boolean, pingEnabled: Boolean, onPing: () -> Unit,
    onToggleCollapse: () -> Unit, onToggleEnabled: ((Boolean) -> Unit)? = null,
    subscription: SubscriptionEntity? = null, onDetails: () -> Unit = {},
    onRefresh: () -> Unit = {}, isUpdating: Boolean = false,
    onStopPing: () -> Unit = {},
    pingProgress: Float? = null,
    onStartBatchDelete: (() -> Unit)? = null,
    onToggleAutoUpdate: ((Boolean) -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    inGroupFrame: Boolean = false,
    folderSelected: Boolean? = null,
    onStartFolderSelection: (() -> Unit)? = null,
    onToggleFolderSelection: () -> Unit = {}
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val resources = LocalAppResources.current
    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val protectedSub = subscription != null && isProtectedWtpn(subscription.id, subscription.url)
    val accent = if (!isEnabled) colors.textTertiary else if (group.isPersonal) colors.accentEmerald else if (group.isPreset) colors.accentCyan else colors.accentAmber
    val containerModifier = if (inGroupFrame) {
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    } else {
        Modifier.fillMaxWidth()
            .graphicsLayer { alpha = if (isEnabled) 1f else 0.78f }
            .liquidGlass(
                cornerRadius = 16,
                elevated = isEnabled,
                innerSheen = isEnabled,
                accentBorder = if (subscription != null && isEnabled) accent.copy(alpha = if (group.isPreset) 0.38f else 0.25f) else null
            )
            .padding(horizontal = 12.dp, vertical = 6.dp)
    }
    Column(containerModifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .liquidGlass(
                        cornerRadius = 10,
                        accentBorder = accent.copy(alpha = if (isEnabled) 0.45f else 0.2f),
                        innerSheen = isEnabled
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (group.isPersonal) Icons.Default.Lock else Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            val chevronRotation by animateFloatAsState(
                targetValue = if (isCollapsed) 0f else 180f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "folderChevron_${group.id}"
            )
            val subtitleText = if (subscription != null) {
                if (!isEnabled) {
                    val totalCount = maxOf(group.totalNodeCount, subscription.nodeCount)
                    if (subscription.lastUpdated > 0L) {
                        "${strings.subscriptionDisabled} · $totalCount · ${formatSubUpdated(subscription.lastUpdated, strings)}"
                    } else {
                        "${strings.subscriptionDisabled} · $totalCount"
                    }
                } else {
                    val countLabel = formatGroupNodeCount(group.servers.size, group.totalNodeCount, strings)
                    val updated = formatSubUpdated(subscription.lastUpdated, strings)
                    "$countLabel · $updated"
                }
            } else {
                if (isEnabled) formatGroupNodeCount(group.servers.size, group.totalNodeCount, strings)
                else strings.subscriptionDisabled
            }
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .tvFocusOutline()
                    .combinedClickable(
                        role = if (folderSelected == null) Role.Button else Role.Checkbox,
                        onClickLabel = if (folderSelected != null) null else if (isCollapsed) strings.uiExpand else strings.uiCollapse,
                        onLongClickLabel = onStartFolderSelection?.let { strings.localized("Выбрать папки", "Select folders") },
                        onLongClick = onStartFolderSelection.takeIf { folderSelected == null },
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (folderSelected != null) onToggleFolderSelection() else onToggleCollapse()
                        }
                    )
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        group.title,
                        color = if (isEnabled) colors.textPrimary else colors.textSecondary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        subtitleText,
                        color = when {
                            !isEnabled && subscription != null -> colors.accentCrimson.copy(alpha = 0.8f)
                            group.isPreset && isEnabled -> accent.copy(alpha = 0.85f)
                            else -> colors.textTertiary
                        },
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (folderSelected != null) {
                    com.danieldk.splatevpn.ui.components.SplateCheckbox(checked = folderSelected, onCheckedChange = null,
                        colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = colors.accentCyan, uncheckedColor = colors.textSecondary))
                } else Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = if (isCollapsed) strings.uiExpand else strings.uiCollapse,
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer {
                            rotationZ = if (animationsEnabled) chevronRotation else if (isCollapsed) 0f else 180f
                        }
                        .testTag("folderExpand:${group.id}")
                )
            }
            if (folderSelected != null) return@Row
            if (subscription != null && !isEnabled && onToggleEnabled != null) {
                IconButton(
                    onClick = { onToggleEnabled(true) },
                    modifier = Modifier.size(44.dp).testTag("folderEnable:${group.id}")
                ) {
                    Icon(
                        Icons.Default.PowerSettingsNew,
                        contentDescription = resources.getString(com.danieldk.splatevpn.R.string.folder_enable),
                        tint = colors.accentCyan,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else if (shouldShowFolderRefreshAction(
                hasSubscription = subscription != null,
                isEnabled = isEnabled,
                totalNodeCount = group.totalNodeCount,
                isPinging = isPinging
            )) {
                IconButton(
                    onClick = onRefresh,
                    enabled = !isUpdating,
                    modifier = Modifier.size(44.dp).testTag("folderRefresh:${group.id}")
                ) {
                    if (isUpdating) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = colors.accentAmber)
                    } else {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = strings.refresh,
                            tint = colors.accentAmber,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
                IconButton(
                    onClick = if (isPinging) onStopPing else onPing,
                    enabled = isPinging || (pingEnabled && isEnabled),
                    modifier = Modifier.size(44.dp).testTag("folderPing:${group.id}").semantics {
                        contentDescription = resources.getString(if (isPinging) com.danieldk.splatevpn.R.string.server_stop_checks else com.danieldk.splatevpn.R.string.server_check_servers)
                    }
                ) {
                    PingScanProgressIcon(
                        isPinging = isPinging,
                        progress = pingProgress,
                        tint = if (isPinging || (pingEnabled && isEnabled)) colors.accentEmerald else colors.textTertiary
                    )
                }
            }
            Box {
                IconButton(
                    onClick = { menu = true },
                    modifier = Modifier.size(44.dp).semantics {
                        contentDescription = resources.getString(com.danieldk.splatevpn.R.string.server_folder_options)
                    }
                ) {
                    if (isUpdating) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                    else Icon(
                        Icons.Default.MoreVert,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, modifier = Modifier.background(colors.surfaceElevated)) {
                    if (subscription != null) {
                        DropdownMenuItem(
                            text = { Text(strings.refresh) },
                            enabled = !isUpdating,
                            onClick = { menu = false; onRefresh() }
                        )
                        if (!protectedSub) {
                            DropdownMenuItem(
                                text = { Text(strings.edit) },
                                onClick = { menu = false; onDetails() }
                            )
                        }
                        if (onToggleAutoUpdate != null) {
                            DropdownMenuItem(
                                text = { Text("${if (subscription.autoUpdate) "✓ " else ""}${strings.subscriptionAutoUpdate}") },
                                onClick = { menu = false; onToggleAutoUpdate(!subscription.autoUpdate) }
                            )
                        }
                        if (onShare != null && subscription.url.isNotBlank() && !protectedSub) {
                            DropdownMenuItem(
                                text = { Text(strings.shareSubscriptionTitle) },
                                onClick = { menu = false; onShare() }
                            )
                        }
                    }
                    if (onStartBatchDelete != null) {
                        DropdownMenuItem(
                            text = { Text(strings.localized("Выбрать для удаления", "Select to delete")) },
                            onClick = { menu = false; onStartBatchDelete() }
                        )
                    }
                    if (onStartFolderSelection != null) {
                        DropdownMenuItem(
                            text = { Text(strings.localized("Выбрать папки", "Select folders"), color = colors.textPrimary) },
                            onClick = { menu = false; onStartFolderSelection() }
                        )
                    }
                    if (onToggleEnabled != null) {
                        DropdownMenuItem(
                            text = { Text(resources.getString(if (isEnabled) com.danieldk.splatevpn.R.string.folder_disable else com.danieldk.splatevpn.R.string.folder_enable)) },
                            onClick = { menu = false; onToggleEnabled(!isEnabled) }
                        )
                    }
                    if (subscription != null && onDelete != null) {
                        DropdownMenuItem(
                            text = { Text(strings.delete, color = colors.accentCrimson) },
                            enabled = !isUpdating,
                            onClick = { menu = false; onDelete() }
                        )
                    }
                }
            }
        }
        if (folderSelected == null) subscription?.let { sub ->
            CompactSubscriptionQuotaBar(sub = sub, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
            if (sub.lastError.isNotBlank()) {
                SubscriptionErrorStrip(
                    sub = sub,
                    resources = resources,
                    colors = colors,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
            AnimatedVisibility(
                visible = !isCollapsed,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(tween(if (animationsEnabled) 200 else 0)),
                exit = shrinkVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeOut(tween(if (animationsEnabled) 140 else 0)),
                label = "folderDetails_${group.id}"
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 2.dp, bottom = 2.dp)
                            .testTag("folderActions:${sub.id}"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SubQuickChip(
                            label = strings.refresh,
                            icon = Icons.Default.Refresh,
                            accent = colors.accentAmber,
                            busy = isUpdating,
                            modifier = Modifier.testTag("subActionRefresh:${sub.id}"),
                            onClick = onRefresh
                        )
                        if (onToggleAutoUpdate != null) {
                            SubQuickChip(
                                label = resources.getString(
                                    if (sub.autoUpdate) com.danieldk.splatevpn.R.string.server_sub_auto_short
                                    else com.danieldk.splatevpn.R.string.server_sub_manual_short
                                ),
                                icon = if (sub.autoUpdate) Icons.Default.Sync else Icons.Default.SyncDisabled,
                                accent = if (sub.autoUpdate) colors.accentCyan else colors.textSecondary,
                                active = sub.autoUpdate,
                                modifier = Modifier.testTag("subActionAuto:${sub.id}"),
                                onClick = { onToggleAutoUpdate(!sub.autoUpdate) }
                            )
                        }
                        if (!protectedSub) {
                            SubQuickChip(
                                label = strings.edit,
                                icon = Icons.Default.Tune,
                                accent = colors.textPrimary,
                                modifier = Modifier.testTag("subActionEdit:${sub.id}"),
                                onClick = onDetails
                            )
                        }
                        if (onShare != null && sub.url.isNotBlank() && !protectedSub) {
                            SubQuickChip(
                                label = "QR",
                                icon = Icons.Default.QrCode2,
                                accent = colors.accentAmber,
                                modifier = Modifier.testTag("subActionQr:${sub.id}"),
                                onClick = onShare
                            )
                        }
                        if (onToggleEnabled != null) {
                            SubQuickChip(
                                label = resources.getString(
                                    if (isEnabled) com.danieldk.splatevpn.R.string.server_sub_disable_short
                                    else com.danieldk.splatevpn.R.string.server_sub_enable_short
                                ),
                                icon = Icons.Default.PowerSettingsNew,
                                accent = if (isEnabled) colors.textSecondary else colors.accentEmerald,
                                active = !isEnabled,
                                modifier = Modifier.testTag("subActionToggle:${sub.id}"),
                                onClick = { onToggleEnabled(!isEnabled) }
                            )
                        }
                        if (onDelete != null) {
                            SubQuickChip(
                                label = strings.delete,
                                icon = Icons.Default.DeleteOutline,
                                accent = colors.accentCrimson,
                                enabled = !isUpdating,
                                modifier = Modifier.testTag("subActionDelete:${sub.id}"),
                                onClick = onDelete
                            )
                        }
                    }
                    com.danieldk.splatevpn.ui.components.SubscriptionPublisherDetails(sub.publisherMetadataJson, compact = true)
                }
            }
        }
    }
}

@Composable
internal fun CompactSubscriptionQuotaBar(
    sub: SubscriptionEntity,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val usedBytes = sub.uploadBytes.coerceAtLeast(0L).let { upload ->
        val download = sub.downloadBytes.coerceAtLeast(0L)
        if (Long.MAX_VALUE - upload < download) Long.MAX_VALUE else upload + download
    }
    val hasQuota = sub.totalBytes > 0L
    val hasUnlimitedUsage = !hasQuota && usedBytes > 0L
    val hasExpire = sub.expireTimestamp > 0L
    if (!hasQuota && !hasUnlimitedUsage && !hasExpire) return

    val progress = if (hasQuota) (usedBytes.toDouble() / sub.totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat() else 0f
    val isExpired = hasExpire && System.currentTimeMillis() / 1000 >= sub.expireTimestamp
    val expireLabel = if (hasExpire) {
        if (isExpired) strings.subExpired
        else remember(sub.expireTimestamp) {
            SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(sub.expireTimestamp * 1000))
        }
    } else null

    val parts = buildList {
        if (hasQuota) {
            val remaining = (sub.totalBytes - usedBytes).coerceAtLeast(0L)
            add(String.format(strings.subQuotaRemaining, formatBytes(remaining), formatBytes(sub.totalBytes)))
        } else if (hasUnlimitedUsage) {
            add(strings.localized("Использовано: %s · Безлимит", "Used: %s · Unlimited").format(formatBytes(usedBytes)))
        }
        expireLabel?.let(::add)
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = parts.joinToString(" · "),
                color = if (isExpired) colors.accentCrimson else colors.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (hasQuota) {
                Text(
                    text = "${(progress * 100).toInt()}%",
                    color = if (progress >= 0.9f) colors.accentCrimson else colors.accentAmber,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        if (hasQuota) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
                color = if (progress >= 0.9f) colors.accentCrimson else colors.accentAmber,
                trackColor = colors.surface.copy(alpha = 0.5f),
                gapSize = 0.dp,
                drawStopIndicator = {}
            )
        }
    }
}

/** One coherent result prevents filters from seeing partitions from an older server list. */
private data class ServerBrowserSnapshot(
    val personal: List<ServerNode> = emptyList(),
    val activeCount: Int = 0,
    val reachableCount: Int = 0,
    val unfilteredCount: Int = 0,
    val onlyReachableApplied: Boolean = false,
    val appliedGoalFilter: com.danieldk.splatevpn.data.BalancerGoal? = null,
    val visible: List<ServerNode> = emptyList(),
    val bySubId: Map<String, List<ServerNode>> = emptyMap(),
    val goalCounts: Map<com.danieldk.splatevpn.data.BalancerGoal, Int> = emptyMap()
)
