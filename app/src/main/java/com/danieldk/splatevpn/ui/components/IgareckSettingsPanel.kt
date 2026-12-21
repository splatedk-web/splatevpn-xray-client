package com.danieldk.splatevpn.ui.components

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.ConnectionStatusText
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.SocketDesyncCatalog
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext

internal const val IGARECK_MANAGE_MODULE = "manage_anti_dpi_module"

internal fun openIgareckSetup(context: Context, manageModule: Boolean = false) {
    context.startActivity(
        Intent(context, MainActivity::class.java)
            .setAction(IgareckRuntime.SETUP_ACTION)
            .putExtra(IGARECK_MANAGE_MODULE, manageModule)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
}

@Composable
internal fun IgareckSettingsPanel(viewModel: MainViewModel, onExternalSocks: () -> Unit) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val busy by viewModel.igareckBusy.collectAsState()
    val operationRunning by viewModel.igareckOperationRunning.collectAsState()
    val vpnStatusMessage by viewModel.vpnStatusMessage.collectAsState()
    val feedback by viewModel.igareckFeedback.collectAsState()
    val chain by viewModel.chainProxyConfig.collectAsState()
    val enabled = chain.mode == ChainProxyMode.IGARECK
    val preferredEngine = chain.engine
    val resources = LocalAppResources.current
    var status by remember { mutableStateOf<IgareckRuntime.Status?>(null) }
    var backendError by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showingAbout by remember { mutableStateOf(false) }
    var pickingStrategy by remember { mutableStateOf(false) }

    LaunchedEffect(context) {
        IgareckRuntime.observeStatus(context).catch { backendError = true }.collect { status = it }
    }

    val isTv = remember(context) { IgareckRuntime.isTelevision(context) }
    val effectiveEngine = remember(preferredEngine, status, isTv) {
        status?.let { IgareckRuntime.resolveEffectiveEngine(preferredEngine, it, isTv = isTv) }
            ?: if (preferredEngine != HybridBypassEngine.AUTO) preferredEngine
            else if (!isTv && IgareckRuntime.isAdbNfqwsSupported) HybridBypassEngine.ADB_NFQWS2
            else HybridBypassEngine.SOCKET_ZERO_ROOT
    }
    val adbUsable = IgareckRuntime.isAdbNfqwsSupported && (status?.adbTapCompatible != false)
    val rootRelevant = IgareckRuntime.isRootNfqwsSupported &&
        (status?.rootSuPresent == true || status?.rootActivated == true || preferredEngine == HybridBypassEngine.ROOT_NFQWS2)

    val running = status?.anyRunning == true
    val engineReady = when (effectiveEngine) {
        HybridBypassEngine.ROOT_NFQWS2 -> status?.rootActivated == true
        HybridBypassEngine.ADB_NFQWS2 -> status?.activated == true
        HybridBypassEngine.SOCKET_ZERO_ROOT, HybridBypassEngine.AUTO -> true
    }
    val savedProfile = remember(feedback, status?.effectiveProfile, effectiveEngine) {
        viewModel.currentIgareckProfile(effectiveEngine)
    }
    val activeProfile = (if (running) status?.effectiveProfile else null)
        ?.takeIf { it.isNotBlank() } ?: savedProfile

    val displayedEngine = status?.activeEngine ?: effectiveEngine
    val engineLabel: String? = when (displayedEngine) {
        HybridBypassEngine.ROOT_NFQWS2 -> "Root"
        HybridBypassEngine.SOCKET_ZERO_ROOT -> strings.localized("Без Root", "Zero-Root")
        HybridBypassEngine.ADB_NFQWS2, HybridBypassEngine.AUTO -> null
    }
    val profileDisplay = if (engineLabel != null) "$engineLabel · $activeProfile" else activeProfile
    val savedDisplay = if (engineLabel != null) "$engineLabel · $savedProfile" else savedProfile

    val summary = when {
        backendError -> strings.localized("Модуль недоступен", "Module unavailable")
        running && enabled -> strings.localized("Включён · %s", "On · %s").format(profileDisplay)
        engineReady && enabled -> strings.localized("Автозапуск · %s", "Auto-start · %s").format(savedDisplay)
        engineReady -> strings.localized("Готов · %s", "Ready · %s").format(savedDisplay)
        status == null -> strings.localized("Проверяем…", "Checking…")
        effectiveEngine == HybridBypassEngine.ROOT_NFQWS2 ->
            strings.localized("Нужен Root-доступ (su)", "Root access (su) required")
        enabled -> strings.localized("Модуль отключён", "Module disconnected")
        else -> strings.localized("Нужно подключить модуль", "Connect the module to get started")
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Anti-DPI", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = if (running && enabled) colors.accentEmerald else colors.textSecondary
            )
        }
        Box {
            IconButton(
                onClick = { menuOpen = true },
                enabled = !operationRunning,
                modifier = Modifier.testTag("igareckOptions")
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = strings.localized("Ещё действия Anti-DPI", "More Anti-DPI actions"),
                    tint = colors.textSecondary
                )
            }
            SplateDropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
                if (engineReady) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Подобрать стратегию", "Find a strategy")) },
                        enabled = !busy,
                        onClick = { menuOpen = false; viewModel.chooseIgareckStrategy() }
                    )
                }
                if (adbUsable) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Управление модулем", "Manage module")) },
                        onClick = { menuOpen = false; openIgareckSetup(context, manageModule = true) }
                    )
                }
                if (IgareckRuntime.isRootNfqwsSupported && status?.rootActivated != true) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Подключить через Root (su)", "Connect via Root (su)")) },
                        enabled = !busy,
                        onClick = { menuOpen = false; viewModel.activateRootAntiDpi(enableAfter = true) }
                    )
                }
                if (status?.rootActivated == true) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Отключить Root-модуль", "Disconnect Root module")) },
                        enabled = !busy,
                        onClick = { menuOpen = false; viewModel.shutdownRootAntiDpi() }
                    )
                }
                if (!backendError) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Выбрать стратегию вручную", "Choose a strategy manually")) },
                        enabled = !busy,
                        modifier = Modifier.testTag("igareckStrategyPicker"),
                        onClick = { menuOpen = false; pickingStrategy = true }
                    )
                }
                if (enabled && !engineReady) {
                    SplateDropdownMenuItem(
                        text = { Text(strings.localized("Выключить Anti-DPI", "Turn off Anti-DPI")) },
                        onClick = { menuOpen = false; viewModel.stopIgareckStrategy() }
                    )
                }
                SplateDropdownMenuItem(
                    text = { Text(strings.localized("Внешний SOCKS5", "External SOCKS5")) },
                    onClick = { menuOpen = false; onExternalSocks() }
                )
                SplateDropdownMenuItem(
                    text = { Text(strings.localized("Об Anti-DPI", "About Anti-DPI")) },
                    onClick = { menuOpen = false; showingAbout = true }
                )
            }
        }
    }

    val engineChoices = remember(adbUsable, rootRelevant, status?.rootActivated, status?.activated, isTv, strings) {
        buildList {
            if (adbUsable) {
                val label = if (isTv) {
                    if (status?.activated == true) "ADB ✓" else "ADB 5555"
                } else {
                    if (status?.activated == true) strings.localized("Стандартный ✓", "Standard ✓")
                    else strings.localized("Стандартный", "Standard")
                }
                add(HybridBypassEngine.ADB_NFQWS2 to label)
            }
            if (rootRelevant) {
                val rootLabel = if (status?.rootActivated == true) "Root ✓" else "Root (su)"
                add(HybridBypassEngine.ROOT_NFQWS2 to rootLabel)
            }
            add(HybridBypassEngine.SOCKET_ZERO_ROOT to strings.localized("Без Root", "Zero-Root"))
            add(HybridBypassEngine.AUTO to strings.localized("Авто", "Auto"))
        }
    }
    if (engineChoices.size >= 2) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            engineChoices.forEach { (choice, label) ->
                FilterChip(
                    selected = preferredEngine == choice,
                    onClick = { if (!busy) viewModel.setIgareckEngine(choice) },
                    enabled = !busy,
                    label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accentCyan.copy(alpha = 0.16f),
                        selectedLabelColor = colors.accentCyan
                    )
                )
            }
        }
    }

    val allowConnectSetupWhileVpnWaits = enabled && !engineReady && !operationRunning
    val canQuickWifiReconnect = !engineReady &&
        effectiveEngine == HybridBypassEngine.ADB_NFQWS2 &&
        status?.let {
            it.paired && !it.pairingRequired && it.networkPermission &&
                it.wifiConnected && !it.adbLocalNetworkDenied &&
                (it.wirelessEnabled != 0 || it.wirelessCanEnable)
        } == true
    SplateButton(
        onClick = {
            when {
                engineReady && enabled -> viewModel.stopIgareckStrategy()
                engineReady -> viewModel.enableIgareck()
                effectiveEngine == HybridBypassEngine.ROOT_NFQWS2 -> viewModel.activateRootAntiDpi(enableAfter = true)
                canQuickWifiReconnect -> viewModel.reconnectAdbAntiDpi(
                    enableAfter = !enabled,
                    onFallbackToSetup = { openIgareckSetup(context) }
                )
                allowConnectSetupWhileVpnWaits -> openIgareckSetup(context)
                else -> openIgareckSetup(context)
            }
        },
        enabled = (!busy || allowConnectSetupWhileVpnWaits) && !backendError && status != null,
        modifier = Modifier.fillMaxWidth().testTag("igareckActivate")
    ) {
        Text(
            when {
                busy -> strings.localized("Подождите…", "Working…")
                engineReady && enabled -> strings.localized("Выключить Anti-DPI", "Turn off Anti-DPI")
                engineReady -> strings.localized("Включить Anti-DPI", "Turn on Anti-DPI")
                effectiveEngine == HybridBypassEngine.ROOT_NFQWS2 ->
                    strings.localized("Подключить через Root (su)", "Connect via Root (su)")
                canQuickWifiReconnect && !enabled ->
                    strings.localized("Включить Anti-DPI", "Turn on Anti-DPI")
                canQuickWifiReconnect ->
                    strings.localized("Подключить по Wi-Fi", "Connect over Wi-Fi")
                else -> strings.localized("Подключить модуль", "Connect module")
            }
        )
    }

    if (!busy &&
        effectiveEngine == HybridBypassEngine.SOCKET_ZERO_ROOT &&
        IgareckRuntime.isRootNfqwsSupported &&
        status?.rootSuPresent == true &&
        status?.rootActivated != true
    ) {
        SplateOutlinedButton(
            onClick = { viewModel.activateRootAntiDpi(enableAfter = true) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(strings.localized("Усилить: подключить Root (nfqws2)", "Upgrade: connect Root (nfqws2)"))
        }
    }

    if (busy) {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = colors.accentCyan,
            trackColor = colors.borderSubtle
        )
        SplateOutlinedButton(
            onClick = { viewModel.cancelIgareckOperation() },
            modifier = Modifier.fillMaxWidth().testTag("igareckCancel")
        ) {
            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
            androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
            Text(
                if (operationRunning) strings.localized("Отменить подбор", "Cancel scan")
                else strings.localized("Отменить подключение", "Cancel connection")
            )
        }
    }

    if (engineReady && !backendError) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SplateOutlinedButton(
                onClick = { viewModel.chooseIgareckStrategy() },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                Text(strings.localized("Автоподбор", "Auto-tune"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SplateOutlinedButton(
                onClick = { pickingStrategy = true },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                Text(
                    strings.localized("Профиль: %s", "Profile: %s").format(activeProfile),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    val statusLine = vpnStatusMessage?.takeIf { busy && !operationRunning && it.isNotBlank() }
        ?: feedback
        ?: status?.effectiveFailure?.takeIf { enabled && it.isNotBlank() }
    statusLine?.let {
        Text(
            ConnectionStatusText.localize(it, resources) ?: it,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }

    if (pickingStrategy) {
        IgareckStrategyDialog(
            engine = effectiveEngine,
            currentProfile = activeProfile,
            onDismiss = { pickingStrategy = false }
        ) { profile ->
            pickingStrategy = false
            if (engineReady && enabled) viewModel.applyIgareckStrategy(profile)
            else viewModel.saveIgareckPreference(profile)
        }
    }
    if (showingAbout) IgareckAboutDialog(onDismiss = { showingAbout = false })
}

@Composable
private fun IgareckStrategyDialog(
    engine: HybridBypassEngine,
    currentProfile: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val isSocketEngine = engine == HybridBypassEngine.SOCKET_ZERO_ROOT
    var query by remember { mutableStateOf("") }
    var filterGroup by remember { mutableStateOf("all") }
    var profiles by remember { mutableStateOf<List<String>?>(null) }

    LaunchedEffect(context, engine) {
        profiles = withContext(Dispatchers.IO) {
            runCatching { IgareckRuntime.profilesForEngine(context, engine) }.getOrDefault(emptyList())
        }
    }

    val matches = remember(profiles, query, filterGroup, isSocketEngine) {
        val q = query.trim()
        profiles.orEmpty().filter { id ->
            if (isSocketEngine) {
                val strategy = SocketDesyncCatalog.byId[id]
                val groupOk = when (filterGroup) {
                    "recommended" -> strategy?.recommended == true
                    else -> true
                }
                val textMatch = q.isEmpty() || id.contains(q, ignoreCase = true) ||
                    (strategy?.titleRu?.contains(q, ignoreCase = true) == true) ||
                    (strategy?.titleEn?.contains(q, ignoreCase = true) == true)
                groupOk && textMatch
            } else {
                val isGolden = id.drop(1).toIntOrNull()?.let { it <= 45 } == true
                val groupOk = when (filterGroup) {
                    "recommended" -> id in com.danieldk.splatevpn.data.IGARECK_RECOMMENDED_PROFILES
                    "golden" -> isGolden
                    "silver" -> !isGolden
                    else -> true
                }
                groupOk && (q.isEmpty() || id.contains(q, ignoreCase = true))
            }
        }
    }

    ToolDialog(onDismiss, maxWidth = 420.dp, maxHeight = 560.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .liquidGlass(cornerRadius = 11, accentBorder = colors.accentCyan.copy(alpha = 0.55f), innerSheen = true),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = colors.accentCyan, modifier = Modifier.size(19.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isSocketEngine) {
                            strings.localized("Сокетная стратегия (без Root)", "Zero-Root socket strategy")
                        } else {
                            strings.localized("TCP-стратегия (nfqws2)", "TCP strategy (nfqws2)")
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = profiles?.let {
                            strings.localized("Доступно стратегий: %d", "Available strategies: %d").format(it.size)
                        } ?: strings.localized("Загрузка…", "Loading…"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SplateIconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, contentDescription = strings.cancel, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                }
            }
            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.45f))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(strings.localized("Поиск по номеру", "Search by number")) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentCyan,
                    unfocusedBorderColor = colors.borderSubtle,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary
                ),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val tabs = if (isSocketEngine) {
                    listOf(
                        "all" to strings.localized("Все", "All"),
                        "recommended" to strings.localized("★ Топ", "★ Top")
                    )
                } else {
                    listOf(
                        "all" to strings.localized("Все", "All"),
                        "recommended" to strings.localized("★ Топ", "★ Top"),
                        "golden" to "Golden",
                        "silver" to "Silver"
                    )
                }
                tabs.forEach { (key, label) ->
                    FilterChip(
                        selected = filterGroup == key,
                        onClick = { filterGroup = key },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accentCyan.copy(alpha = 0.16f),
                            selectedLabelColor = colors.accentCyan
                        )
                    )
                }
            }
            if (matches.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(cornerRadius = 14, innerSheen = false, borderAlpha = 0.4f)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (profiles == null) strings.localized("Загрузка…", "Loading…")
                        else strings.localized("Стратегий нет", "No strategies found"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(matches, key = { it }) { id ->
                        val isCurrent = id == currentProfile
                        val socketInfo = if (isSocketEngine) SocketDesyncCatalog.byId[id] else null
                        val isGolden = !isSocketEngine && id.drop(1).toIntOrNull()?.let { it <= 45 } == true
                        val badgeColor = if (isSocketEngine || isGolden) colors.accentAmber else colors.accentCyan
                        val group = when {
                            isSocketEngine -> strings.localized("Сокет", "Socket")
                            isGolden -> "Golden"
                            else -> "Silver"
                        }
                        val isTop = if (isSocketEngine) {
                            socketInfo?.recommended == true
                        } else {
                            id in com.danieldk.splatevpn.data.IGARECK_RECOMMENDED_PROFILES
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .liquidGlass(
                                    cornerRadius = 12,
                                    innerSheen = isCurrent,
                                    accentBorder = if (isCurrent) colors.accentEmerald.copy(alpha = 0.6f) else null,
                                    tint = if (isCurrent) colors.accentEmerald.copy(alpha = 0.10f) else null,
                                    borderAlpha = 0.45f
                                )
                                .tvFocusOutline()
                                .clickable(role = Role.Button) { onSelect(id) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = id,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isCurrent) colors.accentEmerald else colors.textPrimary
                                    )
                                    if (isTop) {
                                        Icon(
                                            Icons.Default.Star,
                                            contentDescription = null,
                                            tint = colors.accentAmber,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = group,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeColor,
                                        modifier = Modifier
                                            .background(badgeColor.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                    if (isCurrent) {
                                        Text(
                                            text = strings.localized("Выбрана", "Active"),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.accentEmerald
                                        )
                                    }
                                }
                                if (socketInfo != null) {
                                    Text(
                                        text = strings.localized(socketInfo.titleRu, socketInfo.titleEn),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = if (isCurrent) colors.accentEmerald else colors.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.35f))
            SplateOutlinedButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(strings.cancel)
            }
        }
    }
}
