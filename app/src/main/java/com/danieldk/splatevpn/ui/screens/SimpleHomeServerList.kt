package com.danieldk.splatevpn.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.danieldk.splatevpn.ui.components.tvFocusOutline
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.QuickServerSelection
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.SplateOutlinedButton
import com.danieldk.splatevpn.ui.components.SplateTextButton
import com.danieldk.splatevpn.ui.components.SplateCheckbox
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.components.tactileClickable
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.launch

private const val SIMPLE_FOLDER_PAGE_SIZE = 20

private data class SimpleServerFolder(
    val key: String,
    val title: String,
    val subId: String?,
    val isPersonal: Boolean,
    val servers: List<ServerNode>,
    val enabled: Boolean,
    val subscription: com.danieldk.splatevpn.data.SubscriptionEntity? = null
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SimpleHomeServerList(
    viewModel: MainViewModel,
    selectedServerId: String?,
    modifier: Modifier = Modifier
) {
    val allServers by viewModel.allServers.collectAsState()
    val subscriptions by viewModel.allSubscriptions.collectAsState()
    val disabledIds by viewModel.disabledServerIds.collectAsState()
    val isPinging by viewModel.isPinging.collectAsState()
    val activePingIds by viewModel.activePingIds.collectAsState()
    val torSettings by viewModel.torSettings.collectAsState()

    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val resources = com.danieldk.splatevpn.ui.theme.LocalAppResources.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var query by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var selectingId by remember { mutableStateOf<String?>(null) }
    var showAddConfig by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf<String?>(null) }
    val updatingIds by viewModel.updatingSubscriptionIds.collectAsState()
    var serverToDelete by remember { mutableStateOf<ServerNode?>(null) }
    var serverActions by remember { mutableStateOf<ServerNode?>(null) }
    var folderSelection by remember { mutableStateOf<Set<String>?>(null) }
    var isSelectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIdsForDeletionList by remember { mutableStateOf(emptyList<String>()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val selectedIdsForDeletion = remember(selectedIdsForDeletionList) { selectedIdsForDeletionList.toSet() }

    fun exitSelectionMode() {
        isSelectionMode = false
        selectedIdsForDeletionList = emptyList()
        showBatchDeleteConfirm = false
    }

    fun toggleDeletionSelection(id: String) {
        selectedIdsForDeletionList = if (id in selectedIdsForDeletion) {
            selectedIdsForDeletionList.filterNot { it == id }
        } else {
            selectedIdsForDeletionList + id
        }
    }

    fun enterSelectionMode(initialId: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        isSelectionMode = true
        if (initialId !in selectedIdsForDeletion) {
            selectedIdsForDeletionList = selectedIdsForDeletionList + initialId
        }
    }

    BackHandler(enabled = isSelectionMode || folderSelection != null) {
        if (folderSelection != null) folderSelection = null else exitSelectionMode()
    }

    val expandedFolders = remember { mutableStateMapOf<String, Boolean>() }
    val folderLimits = remember { mutableStateMapOf<String, Int>() }

    val personalLabel = strings.localized("Личные серверы", "Personal servers")
    val serverSnapshot = allServers
    val subscriptionSnapshot = subscriptions
    val needle = query.trim()
    val personalEnabled = viewModel.isPersonalFolderEnabled(disabledIds)
    val availableFolders by produceState(emptyList<SimpleServerFolder>(),
        serverSnapshot, subscriptionSnapshot, needle, selectedServerId, personalEnabled, personalLabel, strings) {
        value = withContext(Dispatchers.Default) {
            val subIds = subscriptionSnapshot.mapTo(hashSetOf()) { it.id }
            val nodeOrder = compareByDescending<ServerNode> { it.id == selectedServerId }
                .thenBy { if (it.ping > 0) 0 else if (it.ping == 0L) 1 else 2 }
                .thenBy { if (it.ping > 0) it.ping else Long.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            val nodesByFolder = serverSnapshot.asSequence()
                .filter { QuickServerSelection.isPersonal(it) || it.subId in subIds }
                .filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
                .groupBy { if (QuickServerSelection.isPersonal(it)) PERSONAL_SERVER_FOLDER else it.subId }

            buildList {
                val personalNodes = nodesByFolder[PERSONAL_SERVER_FOLDER].orEmpty()
                if (personalNodes.isNotEmpty()) {
                    add(SimpleServerFolder(
                        key = PERSONAL_SERVER_FOLDER, title = personalLabel, subId = null, isPersonal = true,
                        servers = personalNodes.sortedWith(nodeOrder), enabled = personalEnabled
                    ))
                }
                subscriptionSnapshot.forEach { sub ->
                    val nodes = nodesByFolder[sub.id].orEmpty()
                    if (nodes.isNotEmpty() || needle.isEmpty()) {
                        add(SimpleServerFolder(
                            key = "sub:${sub.id}",
                            title = subscriptionDisplayName(sub.id, sub.name, strings).ifBlank { strings.localized("Подписка", "Subscription") },
                            subId = sub.id, isPersonal = false, servers = nodes.sortedWith(nodeOrder),
                            enabled = sub.enabled, subscription = sub
                        ))
                    }
                }
            }
        }
    }

    val selectingFolders = folderSelection != null
    val folders = remember(availableFolders, selectingFolders) {
        if (selectingFolders) availableFolders else availableFolders.filter { it.enabled }
    }
    val totalCount = remember(folders) { folders.sumOf { it.servers.size } }
    val allVisibleIds = remember(folders, isSelectionMode) {
        if (isSelectionMode) folders.flatMap { folder -> folder.servers.map { it.id } } else emptyList()
    }
    val allVisibleIdSet = remember(allVisibleIds) { allVisibleIds.toSet() }
    val allVisibleSelected = allVisibleIds.isNotEmpty() && allVisibleIds.all { it in selectedIdsForDeletion }

    androidx.compose.runtime.LaunchedEffect(allVisibleIdSet, isSelectionMode) {
        if (isSelectionMode) {
            val pruned = selectedIdsForDeletionList.filter { it in allVisibleIdSet }
            if (pruned.size != selectedIdsForDeletionList.size) {
                selectedIdsForDeletionList = pruned
            }
            if (allVisibleIdSet.isEmpty()) {
                exitSelectionMode()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("simpleHomeServerList"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = String.format(
                    strings.localized("СЕРВЕРЫ (%d)", "SERVERS (%d)"),
                    totalCount
                ),
                color = colors.textTertiary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (allServers.size > 8) {
                    Row(
                        modifier = Modifier
                            .testTag("simpleServersSearchToggle")
                            .tactileClickable(targetScale = 0.92f) {
                                if (searchExpanded) {
                                    searchExpanded = false
                                    query = ""
                                } else {
                                    searchExpanded = true
                                }
                            }
                            .liquidGlass(
                                cornerRadius = 10,
                                accentBorder = if (searchExpanded || query.isNotEmpty()) colors.accentCyan.copy(alpha = 0.55f) else null,
                                tint = if (searchExpanded || query.isNotEmpty()) colors.accentCyan.copy(alpha = 0.12f) else null,
                                innerSheen = true
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = strings.localized("Поиск сервера", "Search server"),
                            tint = if (searchExpanded || query.isNotEmpty()) colors.accentCyan else colors.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .testTag("simpleServersAdd")
                        .tactileClickable(targetScale = 0.92f) { showAddConfig = true }
                        .liquidGlass(
                            cornerRadius = 10,
                            accentBorder = colors.accentEmerald.copy(alpha = 0.45f),
                            tint = colors.accentEmerald.copy(alpha = 0.10f),
                            innerSheen = true
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colors.accentEmerald,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = strings.localized("Добавить", "Add"),
                        color = colors.accentEmerald,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    modifier = Modifier
                        .liquidGlass(cornerRadius = 10, innerSheen = true)
                        .tactileClickable(targetScale = 0.92f) {
                            if (isPinging) viewModel.cancelPingChecks() else viewModel.testAllPings()
                        }
                        .testTag("simpleServersPing")
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isPinging) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.8.dp,
                            color = colors.accentCyan
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = colors.accentCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = if (isPinging) {
                            strings.localized("Стоп", "Stop")
                        } else {
                            strings.localized("Пинг", "Ping")
                        },
                        color = colors.accentCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        updateError?.let { Text(it, color = colors.accentCrimson, fontSize = 12.sp) }

        AnimatedVisibility(
            visible = isSelectionMode && totalCount > 0,
            enter = expandVertically(tween(160)) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140)) + fadeOut(tween(110))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        cornerRadius = 16,
                        accentBorder = colors.accentCrimson.copy(alpha = 0.55f),
                        tint = colors.accentCrimson.copy(alpha = 0.10f),
                        innerSheen = true
                    )
                    .testTag("simpleBatchDeleteBar")
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = strings.localized(
                        "Выбрано: %d",
                        "Selected: %d"
                    ).format(selectedIdsForDeletion.size),
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                SplateTextButton(
                    onClick = {
                        selectedIdsForDeletionList = if (allVisibleSelected) {
                            emptyList()
                        } else {
                            allVisibleIds
                        }
                    },
                    modifier = Modifier.testTag("simpleBatchSelectAll")
                ) {
                    Text(
                        text = if (allVisibleSelected) {
                            strings.localized("Снять", "Clear")
                        } else {
                            strings.localized("Все", "All")
                        },
                        color = colors.accentCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                SplateTextButton(
                    onClick = { if (selectedIdsForDeletion.isNotEmpty()) showBatchDeleteConfirm = true },
                    enabled = selectedIdsForDeletion.isNotEmpty(),
                    modifier = Modifier.testTag("simpleBatchDeleteConfirm")
                ) {
                    Text(
                        text = "${strings.delete} (${selectedIdsForDeletion.size})",
                        color = if (selectedIdsForDeletion.isNotEmpty()) colors.accentCrimson else colors.textTertiary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(
                    onClick = ::exitSelectionMode,
                    modifier = Modifier.size(34.dp).testTag("simpleBatchCancel")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = strings.cancel,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        val searchAnimationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
        AnimatedVisibility(
            visible = allServers.size > 8 && (searchExpanded || query.isNotEmpty()),
            enter = if (searchAnimationsEnabled) expandVertically(tween(120, easing = FastOutSlowInEasing)) + fadeIn(tween(110)) else expandVertically(tween(0)),
            exit = if (searchAnimationsEnabled) shrinkVertically(tween(110, easing = FastOutSlowInEasing)) + fadeOut(tween(90)) else shrinkVertically(tween(0))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 14, innerSheen = true)
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("simpleServersSearch"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accentCyan),
                    textStyle = TextStyle(
                        color = colors.textPrimary,
                        fontSize = 13.5.sp
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 10.dp),
                    decorationBox = { innerTextField ->
                        if (query.isEmpty()) {
                            Text(
                                text = strings.localized("Поиск сервера…", "Search server…"),
                                color = colors.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                        innerTextField()
                    }
                )
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { query = "" },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        if (selectingFolders) {
            val folderStates = remember(availableFolders) { availableFolders.associate { (it.subId ?: PERSONAL_SERVER_FOLDER) to it.enabled } }
            FolderSelectionBar(folderSelection.orEmpty(), folderStates, { folderSelection = it }, { folderSelection = null }, viewModel)
        } else if (!isSelectionMode && availableFolders.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .testTag("selectServerFolders")
                    .liquidGlass(cornerRadius = 11, innerSheen = false, accentBorder = colors.accentCyan.copy(alpha = 0.35f), borderAlpha = 0.45f)
                    .tvFocusOutline()
                    .clickable(role = Role.Button) { folderSelection = emptySet() }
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

        if (folders.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 18, innerSheen = true)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (query.isNotBlank()) {
                        strings.localized("Серверы по запросу не найдены", "No matching servers found")
                    } else {
                        strings.localized("Список серверов пока пуст", "No servers available yet")
                    },
                    color = colors.textSecondary,
                    fontSize = 13.sp
                )
                if (query.isBlank()) {
                    SplateOutlinedButton(onClick = { showAddConfig = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.localized("Добавить сервер или подписку", "Add server or subscription"))
                    }
                }
            }
        } else {
            folders.forEach { folder ->
                val containsSelected = !torSettings.enabled && folder.servers.any { it.id == selectedServerId }
                val defaultExpanded = folders.size == 1 && totalCount <= 10
                val isExpanded = if (query.isNotBlank()) {
                    true
                } else {
                    expandedFolders[folder.key] ?: defaultExpanded
                }
                val folderId = folder.subId ?: PERSONAL_SERVER_FOLDER
                val folderSelected = folderSelection?.contains(folderId)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(
                            cornerRadius = 20,
                            accentBorder = if (containsSelected) colors.accentCyan.copy(alpha = 0.45f) else null,
                            innerSheen = true
                        )
                        .testTag("simpleFolder:${folder.key}")
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                role = if (selectingFolders) Role.Checkbox else Role.Button,
                                onClick = {
                                    val selected = folderSelection
                                    if (selected == null) expandedFolders[folder.key] = !isExpanded
                                    else folderSelection = if (folderId in selected) selected - folderId else selected + folderId
                                },
                                onLongClick = {
                                    if (!selectingFolders) {
                                        exitSelectionMode()
                                        folderSelection = setOf(folderId)
                                    }
                                }
                            )
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (folder.isPersonal) Icons.Default.Folder else Icons.Default.CloudDownload,
                            contentDescription = null,
                            tint = if (containsSelected) colors.accentCyan else colors.accentEmerald,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = folder.title,
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (!folder.enabled) {
                                    strings.subscriptionDisabled
                                } else if (containsSelected) {
                                    String.format(
                                        strings.localized("Узлы (%d) · активный", "Nodes (%d) · active"),
                                        folder.servers.size
                                    )
                                } else {
                                    String.format(
                                        strings.localized("Узлы (%d)", "Nodes (%d)"),
                                        folder.servers.size
                                    )
                                },
                                color = if (containsSelected) colors.accentCyan else colors.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                        if (folderSelected != null) {
                            SplateCheckbox(checked = folderSelected, onCheckedChange = null,
                                colors = CheckboxDefaults.colors(checkedColor = colors.accentCyan, uncheckedColor = colors.textSecondary))
                            return@Row
                        }
                        if (folder.subId != null) {
                            IconButton(
                                onClick = {
                                    updateError = null
                                    viewModel.updateSubscription(folder.subId) { result ->
                                        updateError = result.exceptionOrNull()?.message
                                    }
                                },
                                enabled = folder.subId !in updatingIds,
                                modifier = Modifier.size(36.dp).testTag("simpleFolderRefresh:${folder.key}")
                            ) {
                                if (folder.subId in updatingIds) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentEmerald)
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = resources.getString(com.danieldk.splatevpn.R.string.folder_update),
                                        tint = colors.accentEmerald,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                        val isFolderPinging = isPinging && folder.servers.any { it.id in activePingIds }
                        IconButton(
                            enabled = folder.servers.isNotEmpty() && (!isPinging || isFolderPinging),
                            onClick = {
                                if (isFolderPinging) viewModel.cancelPingChecks()
                                else if (folder.subId != null) viewModel.testSubscriptionPings(folder.subId)
                                else viewModel.testServersPing(folder.servers.filter { viewModel.isNodeEnabled(it, disabledIds) })
                            },
                            modifier = Modifier.size(36.dp).testTag("simpleFolderPing:${folder.key}")
                        ) {
                            Icon(
                                imageVector = if (isFolderPinging) Icons.Default.Close else Icons.Default.Wifi,
                                contentDescription = if (isFolderPinging) strings.localized("Остановить проверку", "Stop check")
                                    else resources.getString(com.danieldk.splatevpn.R.string.folder_ping),
                                tint = colors.accentEmerald,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled
                        val chevronRotation = animateFloatAsState(
                            targetValue = if (isExpanded) 180f else 0f,
                            animationSpec = if (animationsEnabled) {
                                spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium)
                            } else {
                                tween(0)
                            },
                            label = "folder_chevron"
                        )
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer { rotationZ = chevronRotation.value }
                        )
                    }

                    if (selectingFolders) return@Column
                    folder.subscription?.let { sub ->
                        CompactSubscriptionQuotaBar(
                            sub = sub,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    val animationsEnabled = LocalUiPerformanceSettings.current.animationsEnabled && folder.servers.size <= SIMPLE_FOLDER_PAGE_SIZE
                    AnimatedVisibility(
                        visible = isExpanded,
                        enter = if (animationsEnabled) {
                            expandVertically(
                                animationSpec = spring(
                                    dampingRatio = 0.86f,
                                    stiffness = Spring.StiffnessMedium
                                )
                            ) + fadeIn(tween(115, easing = FastOutSlowInEasing))
                        } else {
                            expandVertically(tween(0))
                        },
                        exit = if (animationsEnabled) {
                            shrinkVertically(tween(110, easing = FastOutSlowInEasing)) + fadeOut(tween(90))
                        } else {
                            shrinkVertically(tween(0))
                        }
                    ) {
                        val limit = folderLimits[folder.key] ?: SIMPLE_FOLDER_PAGE_SIZE
                        val visibleNodes = folder.servers.take(limit)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            visibleNodes.forEach { server ->
                                val isSelected = !torSettings.enabled && server.id == selectedServerId
                                val nodeEnabled = viewModel.isNodeEnabled(server, disabledIds)
                                val isMarkedForDeletion = isSelectionMode && server.id in selectedIdsForDeletion
                                val isSelecting = selectingId == server.id
                                val ping = server.ping
                                val pingColor = when {
                                    ping in 1..120 -> colors.accentEmerald
                                    ping in 121..250 -> colors.accentAmber
                                    ping > 250 -> colors.accentCrimson
                                    else -> colors.textTertiary
                                }
                                val displayName = if (server.address.isBlank()) {
                                    server.name
                                } else {
                                    server.name.replace(server.address, "••••")
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("simpleServerItem:${server.id}")
                                        .alpha(if (nodeEnabled || isSelectionMode) 1f else 0.6f)
                                        .liquidGlass(
                                            cornerRadius = 14,
                                            accentBorder = when {
                                                isMarkedForDeletion -> colors.accentCrimson.copy(alpha = 0.75f)
                                                isSelected -> colors.accentCyan.copy(alpha = 0.65f)
                                                else -> null
                                            },
                                            tint = when {
                                                isMarkedForDeletion -> colors.accentCrimson.copy(alpha = 0.14f)
                                                isSelected -> colors.accentCyan.copy(alpha = 0.10f)
                                                else -> null
                                            },
                                            innerSheen = false,
                                            sampleBackdrop = false
                                        )
                                        .combinedClickable(
                                            role = if (isSelectionMode) Role.Checkbox else Role.Button,
                                            onClick = {
                                                if (isSelectionMode) {
                                                    toggleDeletionSelection(server.id)
                                                    return@combinedClickable
                                                }
                                                if (selectingId != null || !nodeEnabled) return@combinedClickable
                                                if (isSelected) {
                                                    viewModel.setAutoSelect(false)
                                                    return@combinedClickable
                                                }
                                                scope.launch {
                                                    selectingId = server.id
                                                    try {
                                                        updateError = viewModel.selectVpnServer(server.id).exceptionOrNull()?.message
                                                    } finally {
                                                        selectingId = null
                                                    }
                                                }
                                            },
                                            onLongClick = {
                                                if (!isSelectionMode && !folder.isPersonal) {
                                                    serverActions = server
                                                } else if (!isSelectionMode) {
                                                    enterSelectionMode(server.id)
                                                } else {
                                                    toggleDeletionSelection(server.id)
                                                }
                                            }
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isSelectionMode && isMarkedForDeletion -> Icons.Default.CheckBox
                                            isSelectionMode -> Icons.Default.CheckBoxOutlineBlank
                                            isSelected -> Icons.Default.CheckCircle
                                            else -> Icons.Default.RadioButtonUnchecked
                                        },
                                        contentDescription = null,
                                        tint = when {
                                            isMarkedForDeletion -> colors.accentCrimson
                                            isSelectionMode -> colors.textSecondary
                                            isSelected -> colors.accentCyan
                                            else -> colors.textTertiary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = displayName,
                                        color = colors.textPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (isSelected || isMarkedForDeletion) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    if (isSelecting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.accentCyan
                                        )
                                    } else {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(pingColor.copy(alpha = 0.12f))
                                                .border(1.dp, pingColor.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = if (ping > 0) "$ping ms" else "---",
                                                color = pingColor,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    if (!isSelectionMode) {
                                        IconButton(
                                            onClick = { if (folder.isPersonal) serverToDelete = server else serverActions = server },
                                            enabled = selectingId == null,
                                            modifier = Modifier.testTag(if (folder.isPersonal) "simpleServerDelete:${server.id}" else "simpleServerActions:${server.id}")
                                        ) {
                                            Icon(if (folder.isPersonal) Icons.Default.DeleteOutline else Icons.Default.MoreVert,
                                                if (folder.isPersonal) strings.delete else strings.localized("Действия", "Actions"),
                                                tint = colors.textSecondary)
                                        }
                                    }
                                }
                            }

                            if (folder.servers.size > visibleNodes.size) {
                                SplateTextButton(
                                    onClick = { folderLimits[folder.key] = limit + SIMPLE_FOLDER_PAGE_SIZE },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("simpleFolderShowMore:${folder.key}")
                                ) {
                                    Text(
                                        text = String.format(
                                            strings.localized("Показать ещё (%d)", "Show more (%d)"),
                                            folder.servers.size - visibleNodes.size
                                        ),
                                        color = colors.accentCyan,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }

    serverActions?.let { server ->
        val enabled = server.id !in disabledIds
        com.danieldk.splatevpn.ui.components.SplateAlertDialog(
            onDismissRequest = { serverActions = null },
            title = {
                com.danieldk.splatevpn.ui.components.SplateDialogHeader(
                    title = serverManagementName(server),
                    subtitle = "${server.protocol.uppercase()} · ${server.address}:${server.port}",
                    icon = Icons.Default.Dns,
                    accent = colors.accentCyan,
                    onClose = { serverActions = null },
                    closeContentDescription = strings.cancel
                )
            },
            text = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                        title = if (enabled) strings.localized("Отключить сервер", "Disable server")
                        else strings.localized("Включить сервер", "Enable server"),
                        icon = if (enabled) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        accent = if (enabled) colors.textSecondary else colors.accentEmerald,
                        onClick = {
                            viewModel.setServerEnabled(server.id, !enabled)
                            serverActions = null
                        }
                    )
                    com.danieldk.splatevpn.ui.components.SplateDialogOptionRow(
                        title = strings.delete,
                        icon = Icons.Default.DeleteOutline,
                        accent = colors.accentCrimson,
                        titleColor = colors.accentCrimson,
                        onClick = {
                            serverActions = null
                            serverToDelete = server
                        }
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                SplateTextButton(onClick = { serverActions = null }) { Text(strings.cancel, color = colors.textSecondary) }
            }
        )
    }

    serverToDelete?.let { server ->
        ConfirmServerManagementDelete(strings.localized("Удалить сервер?", "Delete server?"), serverManagementName(server),
            onDismiss = { serverToDelete = null }, onDelete = { viewModel.deleteServer(server.id); serverToDelete = null })
    }

    if (showBatchDeleteConfirm && selectedIdsForDeletion.isNotEmpty()) {
        val targets = selectedIdsForDeletion.toList()
        val count = targets.size
        ConfirmServerManagementDelete(
            title = strings.localized("Удалить выбранные серверы?", "Delete selected servers?"),
            message = strings.localized("Будет удалено серверов: %d.", "%d servers will be deleted.").format(count),
            onDismiss = { showBatchDeleteConfirm = false },
            onDelete = {
                showBatchDeleteConfirm = false
                viewModel.deleteServers(targets) { deleted ->
                    if (deleted > 0) {
                        android.widget.Toast.makeText(
                            context,
                            String.format(strings.localized("Удалено серверов: %d", "Deleted servers: %d"), deleted),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                exitSelectionMode()
            }
        )
    }

    if (showAddConfig) {
        AddConfigBottomSheet(
            viewModel = viewModel,
            onDismissRequest = { showAddConfig = false }
        )
    }
}
