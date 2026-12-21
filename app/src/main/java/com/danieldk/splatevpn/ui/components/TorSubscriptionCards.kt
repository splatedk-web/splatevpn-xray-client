package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.RussianAppStrings
import com.danieldk.splatevpn.ui.theme.localized
import com.danieldk.splatevpn.vpn.TorPhase
import com.danieldk.splatevpn.vpn.VpnState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FOLDER_FAVORITES = "__tor_favorites__"
private const val FOLDER_MANUAL = "__tor_manual__"
private const val INITIAL_BRIDGE_LIMIT = 20

internal fun formatTorBridgeLabel(bridge: String): String {
    val type = torBridgeTransport(bridge)
    val address = if (type == "vanilla") bridge.substringBefore(' ') else bridge.substringAfter(' ').substringBefore(' ')
    val typeLabel = when (type) {
        "vanilla" -> "Vanilla"
        "webtunnel" -> "WebTunnel"
        "snowflake" -> "Snowflake"
        else -> "obfs4"
    }
    return "$typeLabel · $address"
}

internal fun extractTorBridgeFingerprint(bridge: String): String =
    bridge.split(' ').getOrNull(if (torBridgeTransport(bridge) == "vanilla") 1 else 2).orEmpty()

internal fun formatTorTransportBreakdown(bridges: List<String>, strings: AppStrings): String {
    if (bridges.isEmpty()) return ""
    return bridges.groupingBy(::torBridgeTransport).eachCount().entries.joinToString(" · ") { (transport, count) ->
        val label = when (transport) {
            "vanilla" -> strings.localized("Обычные", "Vanilla")
            "webtunnel" -> "WebTunnel"
            "snowflake" -> "Snowflake"
            else -> "obfs4"
        }
        "$label $count"
    }
}

@Composable
internal fun TorSubscriptionCards(viewModel: MainViewModel, showAutoUpdate: Boolean = false) {
    val settings by viewModel.torSettings.collectAsState()
    val runtime by viewModel.torState.collectAsState()
    val vpnState by viewModel.vpnState.collectAsState()
    val bridgeLatencies by viewModel.torBridgeLatencies.collectAsState()
    val bridgeSpeeds by viewModel.torBridgeSpeeds.collectAsState()
    val isProbing by viewModel.isProbingTorBridges.collectAsState()
    val benchmark by viewModel.torBridgeBenchmarkState.collectAsState()
    val resources = LocalAppResources.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val scope = rememberCoroutineScope()

    val disconnected = vpnState in setOf(VpnState.DISCONNECTED, VpnState.FAILED)
    val editableSettings = !settings.enabled || disconnected
    val sources = settings.bridgeSubscriptions
    val manualBridges = remember(settings.bridges, settings.bridgeSubscriptions, settings.manualBridgeEntries) {
        settings.manualBridges()
    }
    val favoriteSet = remember(settings.favoriteBridges) { settings.favoriteBridges.toHashSet() }
    val metric = TorBridgeMetric.fromId(settings.bridgeSelectionMetric)
    val probing = isProbing || benchmark.running

    val liveActiveBridge = runtime.activeBridge?.takeIf {
        settings.enabled && settings.useBridges && runtime.phase == TorPhase.RUNNING
    }
    val connectingBridge = runtime.activeBridge?.takeIf {
        settings.enabled && settings.useBridges && runtime.phase == TorPhase.STARTING
    }
    val pinnedBridge = settings.selectedBridge.takeIf { settings.useBridges && it.isNotBlank() }

    var adding by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var removingAllManual by rememberSaveable { mutableStateOf(false) }
    var removingManualBridge by rememberSaveable { mutableStateOf<String?>(null) }
    var activeUrl by remember { mutableStateOf<String?>(null) }
    var savingAutoUpdate by remember { mutableStateOf(false) }
    var selectingBridge by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var expandedFolders by rememberSaveable { mutableStateOf(emptyList<String>()) }

    val canActOnSubscriptions = activeUrl == null && !savingAutoUpdate && !selectingBridge

    fun toggleFolder(key: String) {
        expandedFolders = if (key in expandedFolders) expandedFolders - key else expandedFolders + key
    }

    fun runFor(url: String, action: suspend () -> Result<*>) {
        if (!canActOnSubscriptions) return
        activeUrl = url
        error = null
        scope.launch {
            try {
                error = action().exceptionOrNull()?.localizedMessage
            } finally {
                activeUrl = null
            }
        }
    }

    fun selectBridge(bridge: String) {
        if (selectingBridge) return
        selectingBridge = true
        error = null
        scope.launch {
            try {
                val target = if (pinnedBridge == bridge) "" else bridge
                error = viewModel.selectTorBridge(target, "auto").exceptionOrNull()?.localizedMessage
            } finally {
                selectingBridge = false
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().testTag("torSubscriptions"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 14, innerSheen = true)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                strings.localized("Подписки Tor", "Tor subscriptions"),
                Modifier.weight(1f),
                color = colors.textPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (settings.bridges.size > 4) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (showSearch) colors.accentCyan.copy(alpha = 0.18f) else colors.surfaceElevated.copy(alpha = 0.75f))
                        .border(1.dp, if (showSearch) colors.accentCyan.copy(alpha = 0.6f) else colors.borderMedium, RoundedCornerShape(10.dp))
                        .tvFocusOutline()
                        .clickable {
                            showSearch = !showSearch
                            if (!showSearch) searchQuery = ""
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (showSearch) Icons.Default.SearchOff else Icons.Default.Search,
                        contentDescription = strings.localized("Поиск мостов", "Search bridges"),
                        tint = if (showSearch) colors.accentCyan else colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (settings.bridges.isNotEmpty()) {
                val canProbe = runtime.phase != TorPhase.STARTING
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (probing) colors.accentAmber.copy(alpha = 0.18f) else colors.surfaceElevated.copy(alpha = 0.75f))
                        .border(1.dp, if (probing) colors.accentAmber.copy(alpha = 0.6f) else colors.borderMedium, RoundedCornerShape(10.dp))
                        .tvFocusOutline(canProbe)
                        .clickable(enabled = canProbe) {
                            if (probing) viewModel.cancelTorBridgeProbes()
                            else viewModel.probeTorBridges()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (probing) Icons.Default.Close else Icons.Default.Speed,
                        contentDescription = strings.localized("Проверить мосты", "Test bridges"),
                        tint = if (probing) colors.accentAmber else colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentCyan.copy(alpha = if (canActOnSubscriptions) 0.14f else 0.06f))
                    .border(1.dp, colors.accentCyan.copy(alpha = if (canActOnSubscriptions) 0.55f else 0.25f), RoundedCornerShape(10.dp))
                    .tvFocusOutline(canActOnSubscriptions)
                    .clickable(enabled = canActOnSubscriptions) { adding = true }
                    .padding(horizontal = 10.dp)
                    .testTag("torAddSubscription"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Default.Add, null, tint = colors.accentCyan, modifier = Modifier.size(15.dp))
                Text(
                    strings.add,
                    color = colors.accentCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        if (probing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = colors.accentCyan,
                trackColor = colors.borderSubtle
            )
        }

        if (pinnedBridge != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accentCyan.copy(alpha = 0.10f))
                    .border(1.dp, colors.accentCyan.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PushPin, null, tint = colors.accentCyan, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = strings.localized("Выбран вручную: ", "Pinned manually: ") + formatTorBridgeLabel(pinnedBridge),
                    color = colors.textPrimary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                SplateTextButton(
                    onClick = { selectBridge(pinnedBridge) },
                    enabled = !selectingBridge
                ) {
                    Text(strings.localized("Авто", "Auto"), fontSize = 12.sp)
                }
            }
        }

        AnimatedVisibility(
            visible = showSearch && settings.bridges.size > 4,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        strings.localized("Транспорт, IP, SNI или отпечаток…", "Transport, IP, SNI, or fingerprint…"),
                        fontSize = 12.sp
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, null, Modifier.size(16.dp))
                        }
                    }
                }
            )
        }

        if (settings.favoriteBridges.isNotEmpty()) {
            val favBridges = settings.favoriteBridges
            val isExpanded = FOLDER_FAVORITES in expandedFolders || searchQuery.isNotBlank()
            val folderBadge = folderStatusBadge(favBridges, liveActiveBridge, connectingBridge, pinnedBridge, strings)
            TorFolderCard(
                folderKey = FOLDER_FAVORITES,
                title = strings.localized("Избранные мосты", "Favorite bridges"),
                subtitle = strings.localized(
                    "Мостов: %d · приоритет при автоподборе",
                    "Bridges: %d · prioritized in auto-select"
                ).format(favBridges.size),
                leadingIcon = Icons.Default.Star,
                leadingTint = colors.accentAmber,
                badge = folderBadge,
                expanded = isExpanded,
                canExpand = favBridges.isNotEmpty(),
                onToggleExpand = { toggleFolder(FOLDER_FAVORITES) },
                trailingActions = {
                    IconButton(
                        onClick = { viewModel.probeTorBridges(favBridges) },
                        enabled = !probing && runtime.phase != TorPhase.STARTING,
                        modifier = Modifier.size(38.dp).tvFocusOutline()
                    ) {
                        Icon(
                            Icons.Default.Speed,
                            strings.localized("Проверить избранные", "Probe favorites"),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            ) {
                TorFolderBridgeList(
                    bridges = favBridges,
                    searchQuery = searchQuery,
                    favoriteSet = favoriteSet,
                    liveActiveBridge = liveActiveBridge,
                    connectingBridge = connectingBridge,
                    pinnedBridge = pinnedBridge,
                    metric = metric,
                    bridgeLatencies = bridgeLatencies,
                    bridgeSpeeds = bridgeSpeeds,
                    sourceResolver = { settings.sourceLabelForBridge(it, strings is RussianAppStrings) },
                    resources = resources,
                    onSelectBridge = ::selectBridge,
                    onToggleFavorite = viewModel::toggleFavoriteTorBridge
                )
            }
        }

        for (source in sources) key(source.url) {
            val isTop100 = source.url == TOR_TOP100_SUBSCRIPTION
            val pending = activeUrl == source.url
            val needsDownload = source.bridges.isEmpty()
            val refreshLabel = if (needsDownload) strings.localized("Загрузить", "Download")
            else strings.localized("Обновить", "Refresh")
            val isExpanded = !needsDownload && (source.url in expandedFolders || searchQuery.isNotBlank())
            val breakdown = remember(source.bridges, strings) { formatTorTransportBreakdown(source.bridges, strings) }
            val subtitle = when {
                needsDownload -> strings.localized("Мосты ещё не загружены", "Bridges not downloaded")
                breakdown.isNotEmpty() -> strings.localized("Мостов: %d", "Bridges: %d").format(source.bridges.size) + " · $breakdown"
                else -> strings.localized("Мостов: %d", "Bridges: %d").format(source.bridges.size)
            }
            val folderBadge = folderStatusBadge(source.bridges, liveActiveBridge, connectingBridge, pinnedBridge, strings)
            val otherBridgeCount = remember(settings.bridges, source.url, sources, manualBridges) {
                (manualBridges + sources.filterNot { it.url == source.url }.flatMap { it.bridges }).distinct().size
            }
            val canDeleteSource = canActOnSubscriptions &&
                !(settings.enabled && !disconnected && settings.useBridges && otherBridgeCount == 0 && source.bridges.isNotEmpty())

            TorFolderCard(
                folderKey = source.url,
                title = if (isTop100) "Tor TOP-100" else source.url.removePrefix("https://").removePrefix("http://"),
                subtitle = subtitle,
                leadingIcon = Icons.Default.Public,
                leadingTint = colors.accentEmerald,
                badge = folderBadge,
                expanded = isExpanded,
                canExpand = !needsDownload,
                onToggleExpand = { if (!needsDownload) toggleFolder(source.url) },
                trailingActions = {
                    if (pending) {
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        }
                    } else if (needsDownload) {
                        SplateTextButton(
                            onClick = { runFor(source.url) { viewModel.updateTorSubscription(source.url) } },
                            enabled = canActOnSubscriptions,
                            modifier = Modifier.testTag("torDownloadTop100")
                        ) { Text(refreshLabel) }
                    } else {
                        IconButton(
                            onClick = { viewModel.probeTorBridges(source.bridges) },
                            enabled = !probing && runtime.phase != TorPhase.STARTING,
                            modifier = Modifier.size(38.dp).tvFocusOutline()
                        ) {
                            Icon(
                                Icons.Default.Speed,
                                strings.localized("Проверить подписку", "Probe subscription"),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { runFor(source.url) { viewModel.updateTorSubscription(source.url) } },
                            enabled = canActOnSubscriptions,
                            modifier = Modifier.size(38.dp).tvFocusOutline()
                        ) {
                            Icon(Icons.Default.Refresh, refreshLabel, modifier = Modifier.size(19.dp))
                        }
                    }
                    IconButton(
                        onClick = { removing = source.url },
                        enabled = canDeleteSource,
                        modifier = Modifier.size(38.dp).tvFocusOutline()
                    ) {
                        Icon(Icons.Default.DeleteOutline, strings.delete, modifier = Modifier.size(19.dp))
                    }
                }
            ) {
                TorFolderBridgeList(
                    bridges = source.bridges,
                    searchQuery = searchQuery,
                    favoriteSet = favoriteSet,
                    liveActiveBridge = liveActiveBridge,
                    connectingBridge = connectingBridge,
                    pinnedBridge = pinnedBridge,
                    metric = metric,
                    bridgeLatencies = bridgeLatencies,
                    bridgeSpeeds = bridgeSpeeds,
                    sourceResolver = null,
                    resources = resources,
                    onSelectBridge = ::selectBridge,
                    onToggleFavorite = viewModel::toggleFavoriteTorBridge
                )
            }
        }

        if (manualBridges.isNotEmpty()) {
            val isExpanded = FOLDER_MANUAL in expandedFolders || searchQuery.isNotBlank()
            val breakdown = remember(manualBridges, strings) { formatTorTransportBreakdown(manualBridges, strings) }
            val subtitle = if (breakdown.isNotEmpty()) {
                strings.localized("Мостов: %d", "Bridges: %d").format(manualBridges.size) + " · $breakdown"
            } else {
                strings.localized("Мостов: %d", "Bridges: %d").format(manualBridges.size)
            }
            val folderBadge = folderStatusBadge(manualBridges, liveActiveBridge, connectingBridge, pinnedBridge, strings)
            val subscribedBridgeCount = remember(sources) { sources.flatMap { it.bridges }.distinct().size }
            val canDeleteAllManual = canActOnSubscriptions &&
                !(settings.enabled && !disconnected && settings.useBridges && subscribedBridgeCount == 0 && manualBridges.isNotEmpty())
            val canDeleteSingleManual = canActOnSubscriptions &&
                !(settings.enabled && !disconnected && settings.useBridges && subscribedBridgeCount == 0 && manualBridges.size <= 1)
            TorFolderCard(
                folderKey = FOLDER_MANUAL,
                title = strings.localized("Ручные мосты", "Manual bridges"),
                subtitle = subtitle,
                leadingIcon = Icons.Default.Tune,
                leadingTint = colors.accentCyan,
                badge = folderBadge,
                expanded = isExpanded,
                canExpand = true,
                onToggleExpand = { toggleFolder(FOLDER_MANUAL) },
                trailingActions = {
                    IconButton(
                        onClick = { viewModel.probeTorBridges(manualBridges) },
                        enabled = !probing && runtime.phase != TorPhase.STARTING,
                        modifier = Modifier.size(38.dp).tvFocusOutline()
                    ) {
                        Icon(
                            Icons.Default.Speed,
                            strings.localized("Проверить ручные мосты", "Probe manual bridges"),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { removingAllManual = true },
                        enabled = canDeleteAllManual,
                        modifier = Modifier.size(38.dp).tvFocusOutline().testTag("torDeleteManualBridges")
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            strings.localized("Удалить ручные мосты", "Delete manual bridges"),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            ) {
                TorFolderBridgeList(
                    bridges = manualBridges,
                    searchQuery = searchQuery,
                    favoriteSet = favoriteSet,
                    liveActiveBridge = liveActiveBridge,
                    connectingBridge = connectingBridge,
                    pinnedBridge = pinnedBridge,
                    metric = metric,
                    bridgeLatencies = bridgeLatencies,
                    bridgeSpeeds = bridgeSpeeds,
                    sourceResolver = null,
                    resources = resources,
                    onSelectBridge = ::selectBridge,
                    onToggleFavorite = viewModel::toggleFavoriteTorBridge,
                    onDeleteBridge = { removingManualBridge = it },
                    canDeleteBridge = canDeleteSingleManual
                )
            }
        }

        if (showAutoUpdate && sources.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    strings.localized("Автообновление каждые 12 часов", "Auto-update every 12 hours"),
                    Modifier.weight(1f),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                SplateSwitch(
                    checked = settings.autoUpdate,
                    enabled = editableSettings && canActOnSubscriptions,
                    onCheckedChange = {
                        savingAutoUpdate = true
                        error = null
                        scope.launch {
                            try {
                                error = viewModel.saveTorSettings(settings.copy(autoUpdate = it))
                                    .exceptionOrNull()?.localizedMessage
                            } finally {
                                savingAutoUpdate = false
                            }
                        }
                    }
                )
            }
        }

        error?.let {
            Text(it, color = colors.accentCrimson, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (adding) {
        AddTorSubscriptionDialog(
            viewModel = viewModel,
            enabled = canActOnSubscriptions,
            onDismiss = { adding = false }
        )
    }
    removing?.let { url ->
        SplateAlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(strings.localized("Удалить подписку Tor?", "Delete Tor subscription?")) },
            text = {
                Text(
                    strings.localized(
                        "Мосты, доступные только в этой подписке, тоже удалятся.",
                        "Bridges provided only by this subscription will also be removed."
                    )
                )
            },
            confirmButton = {
                SplateTextButton(
                    enabled = canActOnSubscriptions,
                    onClick = {
                        removing = null
                        runFor(url) { viewModel.removeTorSubscription(url) }
                    }
                ) { Text(strings.delete) }
            },
            dismissButton = {
                SplateTextButton(onClick = { removing = null }) { Text(strings.cancel) }
            }
        )
    }
    if (removingAllManual) {
        val subscribedBridgeCount = remember(sources) { sources.flatMap { it.bridges }.distinct().size }
        val canDeleteAllManual = canActOnSubscriptions &&
            !(settings.enabled && !disconnected && settings.useBridges && subscribedBridgeCount == 0 && manualBridges.isNotEmpty())
        SplateAlertDialog(
            onDismissRequest = { removingAllManual = false },
            title = { Text(strings.localized("Удалить ручные мосты?", "Delete manual bridges?")) },
            text = {
                Text(
                    strings.localized(
                        "Все мосты, добавленные вручную (%d), будут удалены.",
                        "All manually added bridges (%d) will be removed."
                    ).format(manualBridges.size)
                )
            },
            confirmButton = {
                SplateTextButton(
                    enabled = canDeleteAllManual,
                    onClick = {
                        removingAllManual = false
                        runFor(FOLDER_MANUAL) { viewModel.clearManualTorBridges() }
                    }
                ) { Text(strings.delete) }
            },
            dismissButton = {
                SplateTextButton(onClick = { removingAllManual = false }) { Text(strings.cancel) }
            }
        )
    }
    removingManualBridge?.let { bridge ->
        val subscribedBridgeCount = remember(sources) { sources.flatMap { it.bridges }.distinct().size }
        val canDeleteSingleManual = canActOnSubscriptions &&
            !(settings.enabled && !disconnected && settings.useBridges && subscribedBridgeCount == 0 && manualBridges.size <= 1)
        SplateAlertDialog(
            onDismissRequest = { removingManualBridge = null },
            title = { Text(strings.localized("Удалить ручной мост?", "Delete manual bridge?")) },
            text = { Text(formatTorBridgeLabel(bridge)) },
            confirmButton = {
                SplateTextButton(
                    enabled = canDeleteSingleManual,
                    onClick = {
                        removingManualBridge = null
                        runFor(bridge) { viewModel.removeManualTorBridge(bridge) }
                    }
                ) { Text(strings.delete) }
            },
            dismissButton = {
                SplateTextButton(onClick = { removingManualBridge = null }) { Text(strings.cancel) }
            }
        )
    }
}

private data class TorFolderBadge(val label: String, val kind: Kind) {
    enum class Kind { ACTIVE, CONNECTING, PINNED }
}

private fun folderStatusBadge(
    bridges: List<String>,
    liveActiveBridge: String?,
    connectingBridge: String?,
    pinnedBridge: String?,
    strings: AppStrings
): TorFolderBadge? = when {
    liveActiveBridge != null && liveActiveBridge in bridges ->
        TorFolderBadge(strings.localized("АКТИВЕН", "ACTIVE"), TorFolderBadge.Kind.ACTIVE)
    connectingBridge != null && connectingBridge in bridges ->
        TorFolderBadge(strings.localized("ПОДКЛЮЧЕНИЕ", "CONNECTING"), TorFolderBadge.Kind.CONNECTING)
    pinnedBridge != null && pinnedBridge in bridges ->
        TorFolderBadge(strings.localized("ВЫБРАН", "PINNED"), TorFolderBadge.Kind.PINNED)
    else -> null
}

@Composable
private fun TorFolderCard(
    folderKey: String,
    title: String,
    subtitle: String,
    leadingIcon: ImageVector,
    leadingTint: Color,
    badge: TorFolderBadge?,
    expanded: Boolean,
    canExpand: Boolean,
    onToggleExpand: () -> Unit,
    trailingActions: @Composable RowScope.() -> Unit,
    expandedContent: @Composable () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val accentBorder = when (badge?.kind) {
        TorFolderBadge.Kind.ACTIVE -> colors.accentEmerald.copy(alpha = 0.55f)
        TorFolderBadge.Kind.CONNECTING -> colors.accentAmber.copy(alpha = 0.45f)
        TorFolderBadge.Kind.PINNED -> colors.accentCyan.copy(alpha = 0.45f)
        null -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 16, accentBorder = accentBorder, innerSheen = true)
            .testTag("torFolder:$folderKey")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (canExpand) Modifier.clickable(onClick = onToggleExpand)
                    else Modifier
                )
                .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(leadingTint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(leadingIcon, contentDescription = null, tint = leadingTint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    badge?.let { statusBadge ->
                        val badgeColor = when (statusBadge.kind) {
                            TorFolderBadge.Kind.ACTIVE -> colors.accentEmerald
                            TorFolderBadge.Kind.CONNECTING -> colors.accentAmber
                            TorFolderBadge.Kind.PINNED -> colors.accentCyan
                        }
                        Text(
                            text = statusBadge.label,
                            color = badgeColor,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(badgeColor.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = subtitle,
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            trailingActions()
            if (canExpand) {
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.size(36.dp).tvFocusOutline()
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = expanded && canExpand,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.6f))
                Spacer(Modifier.height(2.dp))
                expandedContent()
            }
        }
    }
}

@Composable
private fun TorFolderBridgeList(
    bridges: List<String>,
    searchQuery: String,
    favoriteSet: Set<String>,
    liveActiveBridge: String?,
    connectingBridge: String?,
    pinnedBridge: String?,
    metric: TorBridgeMetric,
    bridgeLatencies: Map<String, Long>,
    bridgeSpeeds: Map<String, Double>,
    sourceResolver: ((String) -> String?)?,
    resources: android.content.res.Resources,
    onSelectBridge: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteBridge: ((String) -> Unit)? = null,
    canDeleteBridge: Boolean = true
) {
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    var visibleCount by rememberSaveable(bridges.size, searchQuery) { mutableIntStateOf(INITIAL_BRIDGE_LIMIT) }

    val filtered = remember(
        bridges,
        searchQuery,
        favoriteSet,
        liveActiveBridge,
        connectingBridge,
        pinnedBridge,
        metric,
        bridgeLatencies,
        bridgeSpeeds
    ) {
        val q = searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) bridges else bridges.filter { bridge ->
            bridge.lowercase().contains(q) || formatTorBridgeLabel(bridge).lowercase().contains(q)
        }
        matched.sortedWith(
            compareBy<String> { bridge ->
                when (bridge) {
                    liveActiveBridge -> 0
                    connectingBridge -> 1
                    pinnedBridge -> 2
                    else -> if (bridge in favoriteSet) 3 else 4
                }
            }.thenByDescending { bridge ->
                if (metric == TorBridgeMetric.SPEED) bridgeSpeeds[bridge] ?: 0.0 else 0.0
            }.thenBy { bridge ->
                bridgeLatencies[bridge]?.takeIf { it > 0L } ?: Long.MAX_VALUE
            }
        )
    }

    if (filtered.isEmpty()) {
        Text(
            text = strings.localized("Ничего не найдено по запросу.", "No bridges match your search."),
            color = colors.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp)
        )
        return
    }

    val displayed = filtered.take(visibleCount)
    for (bridge in displayed) key(bridge) {
        val isActive = bridge == liveActiveBridge
        val isConnecting = bridge == connectingBridge
        val isPinned = bridge == pinnedBridge
        val isFavorite = bridge in favoriteSet
        val latency = bridgeLatencies[bridge]
        val speed = bridgeSpeeds[bridge]
        val metricText = when {
            metric == TorBridgeMetric.SPEED && speed != null ->
                resources.getString(R.string.tor_metric_speed_value, speed)
            latency == null -> ""
            latency > 0 -> "$latency ms"
            else -> strings.localized("недоступен", "unreachable")
        }
        val metricColor = when {
            metric == TorBridgeMetric.SPEED && speed != null -> colors.accentEmerald
            latency == null -> colors.textTertiary
            latency in 1..499 -> colors.accentEmerald
            latency in 500..1499 -> colors.accentAmber
            else -> colors.accentCrimson
        }
        val sni = remember(bridge) { TorConfigParser.extractBridgeSni(bridge) }
        val fingerprint = remember(bridge) { extractTorBridgeFingerprint(bridge) }
        val sourceName = sourceResolver?.invoke(bridge)

        val borderColor = when {
            isActive -> colors.accentEmerald.copy(alpha = 0.60f)
            isConnecting -> colors.accentAmber.copy(alpha = 0.50f)
            isPinned -> colors.accentCyan.copy(alpha = 0.50f)
            else -> colors.borderSubtle.copy(alpha = 0.45f)
        }
        val bgColor = when {
            isActive -> colors.accentEmerald.copy(alpha = 0.10f)
            isConnecting -> colors.accentAmber.copy(alpha = 0.08f)
            isPinned -> colors.accentCyan.copy(alpha = 0.08f)
            else -> colors.glassSurface
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .clickable { onSelectBridge(bridge) }
                .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = formatTorBridgeLabel(bridge),
                        color = colors.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (isActive || isPinned) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    when {
                        isActive -> BridgeStatusPill(strings.localized("АКТИВЕН", "ACTIVE"), colors.accentEmerald)
                        isConnecting -> BridgeStatusPill(strings.localized("ПОДКЛЮЧЕНИЕ…", "CONNECTING…"), colors.accentAmber)
                        isPinned -> BridgeStatusPill(strings.localized("ВЫБРАН", "PINNED"), colors.accentCyan)
                    }
                    Spacer(Modifier.weight(1f))
                    if (metricText.isNotEmpty()) {
                        Text(
                            text = metricText,
                            color = metricColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                if (!sni.isNullOrBlank()) {
                    Text(
                        text = "SNI: $sni",
                        color = colors.accentCyan,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (fingerprint.isNotBlank()) {
                        Text(
                            text = fingerprint.take(12) + "…",
                            color = colors.textTertiary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (!sourceName.isNullOrBlank()) {
                        Text(
                            text = "· $sourceName",
                            color = colors.textSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            IconButton(
                onClick = { onToggleFavorite(bridge) },
                modifier = Modifier.size(36.dp).tvFocusOutline()
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = strings.localized("В избранное", "Toggle favorite"),
                    tint = if (isFavorite) colors.accentAmber else colors.textTertiary,
                    modifier = Modifier.size(19.dp)
                )
            }
            if (onDeleteBridge != null) {
                IconButton(
                    onClick = { onDeleteBridge(bridge) },
                    enabled = canDeleteBridge,
                    modifier = Modifier.size(36.dp).tvFocusOutline()
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = strings.delete,
                        tint = if (canDeleteBridge) colors.accentCrimson.copy(alpha = 0.85f) else colors.textTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }

    if (filtered.size > displayed.size) {
        SplateOutlinedButton(
            onClick = { visibleCount += 25 },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                strings.localized(
                    "Показать ещё (%d)",
                    "Show more (%d)"
                ).format(filtered.size - displayed.size),
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun BridgeStatusPill(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    )
}

@Composable
internal fun AddTorSubscriptionDialog(
    viewModel: MainViewModel,
    enabled: Boolean,
    onDismiss: () -> Unit,
    initialUrl: String = ""
) {
    val settings by viewModel.torSettings.collectAsState()
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val hasTop100 = settings.bridgeSubscriptions.any { it.url == TOR_TOP100_SUBSCRIPTION }
    val trimmed = input.trim()
    val looksLikeUrl = trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)
    val subLimitReached = settings.bridgeSubscriptions.size >= TorConfigParser.MAX_SUBSCRIPTIONS
    val canSubmit = enabled && !busy && trimmed.isNotEmpty() && (!looksLikeUrl || !subLimitReached)

    fun add(action: suspend () -> Result<*>) {
        if (!enabled || busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action().fold(
                    onSuccess = { onDismiss() },
                    onFailure = { error = it.localizedMessage }
                )
            } finally {
                busy = false
            }
        }
    }

    SplateAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(strings.localized("Добавить подписку или мосты Tor", "Add Tor subscription or bridges")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = enabled && !busy,
                    minLines = 1,
                    maxLines = 4,
                    label = {
                        Text(strings.localized("Ссылка HTTPS или строки мостов", "HTTPS URL or bridge lines"))
                    }
                )
                if (!hasTop100 && !subLimitReached) {
                    SplateOutlinedButton(
                        onClick = { add { viewModel.addTorTop100Subscription() } },
                        enabled = enabled && !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Tor TOP-100") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (subLimitReached && looksLikeUrl) {
                    Text(
                        strings.localized("Достигнут лимит подписок", "Subscription limit reached"),
                        color = colors.textSecondary
                    )
                }
                error?.let { Text(it, color = colors.accentCrimson) }
            }
        },
        confirmButton = {
            SplateTextButton(
                onClick = {
                    if (looksLikeUrl) {
                        add { viewModel.updateTorSubscription(trimmed) }
                    } else {
                        add {
                            try {
                                val imported = withContext(Dispatchers.Default) { TorConfigParser.parsePasted(trimmed) }
                                if (imported.bridges.isEmpty()) {
                                    Result.failure<Unit>(
                                        IllegalArgumentException(
                                            strings.localized(
                                                "Введите ссылку https:// или корректные строки мостов Tor.",
                                                "Enter an https:// URL or valid Tor bridge lines."
                                            )
                                        )
                                    )
                                } else {
                                    viewModel.applyTorConnectionSettings(
                                        settings.withBridgeSources(manual = settings.manualBridges() + imported.bridges).copy(
                                            useBridges = imported.useBridges ?: (imported.bridges.isNotEmpty() || settings.useBridges),
                                            directOnly = imported.useBridges?.let { !it } ?: settings.directOnly,
                                            selectedBridge = "",
                                            bridgeTransport = "auto",
                                            lastImportSkipped = imported.skippedBridges
                                        )
                                    )
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure<Unit>(e)
                            }
                        }
                    }
                },
                enabled = canSubmit,
                modifier = Modifier.testTag("torLoadSubscription")
            ) { Text(strings.add) }
        },
        dismissButton = {
            SplateTextButton(onClick = onDismiss, enabled = !busy) { Text(strings.cancel) }
        }
    )
}
