package com.danieldk.splatevpn.ui.components

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import com.danieldk.splatevpn.ui.screens.rememberIcon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.AdvancedRoutingRules
import com.danieldk.splatevpn.data.BalancerGoal
import com.danieldk.splatevpn.data.CandidateMeasurement
import com.danieldk.splatevpn.data.MultiEgressConfig
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.launch


@Composable
internal fun MultiEgressSettingsCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val scope = rememberCoroutineScope()
    val config by viewModel.multiEgressConfig.collectAsState()
    val tor by viewModel.torSettings.collectAsState()
    val servers by viewModel.allServers.collectAsState()
    val measurements by viewModel.candidateMeasurements.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val advancedRoutingJson by viewModel.advancedRouting.collectAsState()
    val subscriptions by viewModel.allSubscriptions.collectAsState()
    val disabled by viewModel.disabledServerIds.collectAsState()
    val xrayServers = remember(servers, subscriptions, disabled) {
        val sources = subscriptions.filterNot { it.enabled }.mapTo(hashSetOf()) { it.id }
        val now = System.currentTimeMillis()
        servers.filter {
            it.subId !in sources && viewModel.isNodeEnabled(it, disabled, now) && MultiEgressConfig.isXrayCompatible(it)
        }
    }
    val perAppRules = remember(advancedRoutingJson) {
        AdvancedRoutingRules.decode(advancedRoutingJson)
            .filter(MultiEgressConfig::isAppRule)
    }

    var batch by remember { mutableStateOf(emptyMap<String, String>()) }
    val countries by viewModel.availableCountryCounts.collectAsState()
    val groups = buildMap {
        put(MultiEgressConfig.APP_AUTO, strings.localized("Авто по задержке", "Auto by latency"))
        put(MultiEgressConfig.FAVORITES, strings.localized("Избранное", "Favorites"))
        xrayServers.filter { it.subId.isNotBlank() && it.subName.isNotBlank() }.distinctBy { it.subId }.forEach {
            put(MultiEgressConfig.subscription(it.subId), com.danieldk.splatevpn.ui.screens.subscriptionDisplayName(it.subId, it.subName, strings))
        }
        countries.keys.sorted().forEach { code ->
            put("@country:$code", com.danieldk.splatevpn.data.ExitCountry.flag(code) + " " +
                java.util.Locale.Builder().setRegion(code).build().displayCountry)
        }
    }
    var selectedPkg by remember { mutableStateOf<String?>(null) }
    val global by viewModel.isGlobalAppProxy.collectAsState()
    val mode by viewModel.perAppMode.collectAsState()
    val packages by viewModel.perAppPackages.collectAsState()
    fun captured(pkg: String) = global || ((pkg in packages) == (mode == "include"))
    val supported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 20, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.AutoMirrored.Filled.AltRoute,
            title = strings.localized("Раздельные серверы для сервисов", "Separate servers per service"),
            subtitle = strings.localized(
                "Назначьте отдельные серверы для AI, YouTube, Discord, Telegram, стриминга и конкретных приложений.",
                "Assign dedicated servers for AI, YouTube, Discord, Telegram, streaming, and specific apps alongside your primary server."
            )
        )

        if (config.isEnabled && !viewModel.domainSniffingEnabled()) Text(
            strings.localized("Для правил по доменам включите определение доменов.",
                "Enable domain detection for domain rules."),
            color = colors.accentAmber
        )
        if (tor.enabled) Text(
            strings.localized("В режиме Tor эти правила не действуют.", "These rules are inactive in Tor mode."),
            color = colors.accentAmber
        )
        MultiEgressSelectorRow(
            title = strings.localized("AI (ChatGPT, Claude, Gemini)", "AI (ChatGPT, Claude, Gemini)"),
            icon = Icons.Default.AutoAwesome,
            selectedId = config.aiServerId,
            goal = BalancerGoal.AI,
            badgeLabel = "AI ✓",
            servers = xrayServers,
            measurements = measurements,
            tag = "multi_egress_ai",
            onSelect = { viewModel.setMultiEgressConfig(config.copy(aiServerId = it)) }
        )

        MultiEgressSelectorRow(
            title = strings.localized("YouTube / Видео", "YouTube / Video"),
            icon = Icons.Default.PlayCircle,
            selectedId = config.videoServerId,
            goal = BalancerGoal.YOUTUBE,
            badgeLabel = "YT ✓",
            servers = xrayServers,
            measurements = measurements,
            tag = "multi_egress_video",
            onSelect = { viewModel.setMultiEgressConfig(config.copy(videoServerId = it)) }
        )

        MultiEgressSelectorRow(
            title = strings.localized("Discord / Игры", "Discord / Gaming"),
            icon = Icons.Default.HeadsetMic,
            selectedId = config.discordServerId,
            goal = BalancerGoal.DISCORD,
            badgeLabel = "DC ✓",
            servers = xrayServers,
            measurements = measurements,
            tag = "multi_egress_discord",
            onSelect = { viewModel.setMultiEgressConfig(config.copy(discordServerId = it)) }
        )

        MultiEgressSelectorRow(
            title = strings.localized("Telegram", "Telegram"),
            icon = Icons.AutoMirrored.Filled.Send,
            selectedId = config.telegramServerId,
            goal = BalancerGoal.TELEGRAM,
            badgeLabel = "TG ✓",
            servers = xrayServers,
            measurements = measurements,
            tag = "multi_egress_telegram",
            onSelect = { viewModel.setMultiEgressConfig(config.copy(telegramServerId = it)) }
        )

        MultiEgressSelectorRow(
            title = strings.localized("Стриминг (Netflix, Twitch, Spotify)", "Streaming (Netflix, Twitch, Spotify)"),
            icon = Icons.Default.LiveTv,
            selectedId = config.streamingServerId,
            goal = BalancerGoal.TWITCH,
            badgeLabel = "TW ✓",
            servers = xrayServers,
            measurements = measurements,
            tag = "multi_egress_streaming",
            onSelect = { viewModel.setMultiEgressConfig(config.copy(streamingServerId = it)) }
        )

        HorizontalDivider(color = colors.borderSubtle)

        // Per-App separate server
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.Apps, null, tint = colors.accentCyan, modifier = Modifier.size(18.dp))
            Text(
                text = strings.localized("Отдельный сервер для приложения", "Dedicated server for an app"),
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            SplateOutlinedButton(
                onClick = {
                    viewModel.loadInstalledApps(context, forceReload = true)
                    batch = emptyMap()
                    selectedPkg = ""
                },
                enabled = supported,
                modifier = Modifier.testTag("per_app_egress_add")
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.localized("Добавить", "Add"))
            }
        }

        if (!supported) {
            Text(strings.localized("Нужен Android 10 или новее", "Requires Android 10 or later"))
        }
        if (perAppRules.isEmpty()) {
            Text(
                text = strings.localized(
                    "Выберите приложение (например, Discord или браузер), чтобы оно работало через свой сервер.",
                    "Assign a dedicated server to any specific app (e.g. Discord or a browser)."
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        } else {
            for (rule in perAppRules) {
                val pkg = rule.packages.firstOrNull().orEmpty()
                val srvName = groups[rule.targetServerId] ?: xrayServers.firstOrNull { it.id == rule.targetServerId }?.name
                    ?: strings.localized("Сервер недоступен", "Server unavailable")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = supported) { batch = emptyMap(); selectedPkg = pkg }
                        .liquidGlass(cornerRadius = 12, innerSheen = false)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.name.removePrefix("Egress: "), color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!captured(pkg) || !rule.enabled) {
                            Text(if (!rule.enabled) strings.localized("Отключено", "Disabled")
                                else strings.localized("Вне VPN", "Outside VPN"), color = colors.textSecondary)
                        }
                        Text("$pkg → $srvName", color = colors.accentCyan, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SplateIconButton(
                        onClick = {
                            scope.launch {
                                viewModel.removeAdvancedRoute(rule.id).onSuccess {
                                    if (rule.id in viewModel.reserves.value) viewModel.setReserve(rule.id, null)
                                }.onFailure {
                                    Toast.makeText(context, it.localizedMessage ?: "Error", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Default.Close, strings.localized("Удалить", "Remove"), tint = colors.textSecondary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        val slots = listOf(
            Triple(MultiEgressConfig.AI_OUTBOUND_TAG, "AI", config.aiServerId),
            Triple(MultiEgressConfig.VIDEO_OUTBOUND_TAG, "YouTube", config.videoServerId),
            Triple(MultiEgressConfig.DISCORD_OUTBOUND_TAG, "Discord", config.discordServerId),
            Triple(MultiEgressConfig.TELEGRAM_OUTBOUND_TAG, "Telegram", config.telegramServerId),
            Triple(MultiEgressConfig.STREAMING_OUTBOUND_TAG, strings.localized("Стриминг", "Streaming"), config.streamingServerId)
        ).filter { it.third.isNotBlank() } + perAppRules.filter { it.enabled }.map {
            Triple(it.id, it.name.removePrefix("Egress: "), it.targetServerId.orEmpty())
        }
        if (slots.isNotEmpty()) {
            val reserves by viewModel.reserves.collectAsState()
            var expanded by remember { mutableStateOf(false) }
            var dnsSlot by remember { mutableStateOf<String?>(null) }
            var choosing by remember { mutableStateOf<String?>(null) }
            HorizontalDivider(color = colors.borderSubtle)
            SplateTextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                Text(strings.localized("Резервные серверы", "Fallback servers") + " · " +
                    slots.count { it.first in reserves } + "/" + slots.size + if (expanded) "  ▲" else "  ▼")
            }
            if (expanded) {
                Text(strings.localized("Если резерв тоже недоступен, трафик пойдёт через основной VPN. Возврат после проверки передачи данных.",
                    "If the fallback fails, traffic uses the main VPN. Return requires a successful transfer check."),
                    color = colors.textSecondary, fontSize = 13.sp)
                slots.forEach { (key, label, primary) ->
                    val saved = reserves[key]
                    val name = if (saved == null) strings.localized("Основной VPN", "Main VPN")
                        else xrayServers.find { it.id == saved && it.id != primary }?.name
                            ?: strings.localized("Недоступен", "Unavailable")
                    SplateTextButton(onClick = { choosing = key }, modifier = Modifier.fillMaxWidth()) {
                        Text("$label · $name", maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (key.endsWith("-egress")) {
                        val providers = com.danieldk.splatevpn.data.DnsProviderCatalog.encrypted
                        val dnsKey = "dns:$key"
                        SplateTextButton(onClick = { dnsSlot = key }) {
                            Text("DNS · " + (providers.find { it.key == reserves[dnsKey] }?.label
                                ?: strings.localized("Как у VPN", "VPN default")))
                        }
                        if (dnsSlot == key) EgressPicker(
                            title = "DNS · $label", entries = providers, id = { it.key }, search = { it.label },
                            dismiss = { dnsSlot = null }, select = { viewModel.setReserve(dnsKey, it.key); dnsSlot = null },
                            actions = {
                                SplateTextButton(onClick = { viewModel.setReserve(dnsKey, null); dnsSlot = null }) {
                                    Text(strings.localized("Как у VPN", "VPN default"))
                                }
                            }
                        ) { Text(it.label) }
                    }
                    if (choosing == key) EgressPicker(
                        title = strings.localized("Резерв", "Fallback") + " · " + label,
                        entries = xrayServers.filter { it.id != primary },
                        id = { it.id }, search = { "${it.name} ${it.protocol} ${it.address}" },
                        dismiss = { choosing = null },
                        select = { viewModel.setReserve(key, it.id); choosing = null },
                        actions = {
                            SplateTextButton(onClick = { viewModel.setReserve(key, null); choosing = null }) {
                                Text(strings.localized("Основной VPN", "Main VPN"))
                            }
                        }
                    ) { ServerChoice(it, it.id == saved) }
                }
            }
        }
    }

    val pkg = selectedPkg
    if (pkg == "") {
        val loading by viewModel.isLoadingApps.collectAsState()
        EgressPicker(
            title = strings.localized("Выберите приложение", "Choose app"),
            entries = installedApps,
            loading = loading,
            id = { it.packageName },
            search = { it.searchText },
            dismiss = { selectedPkg = null },
            confirm = {
                SplateTextButton(enabled = batch.isNotEmpty(), onClick = { selectedPkg = batch.keys.first() }) {
                    Text(strings.localized("Далее", "Next") + " (${batch.size})")
                }
            },
            select = { app ->
                batch = if (app.packageName in batch) batch - app.packageName
                    else batch + (app.packageName to app.name)
            }
        ) { app ->
            val icon = app.rememberIcon()
            if (icon != null) Image(icon, null, Modifier.size(32.dp))
            else Icon(Icons.Default.Apps, null, Modifier.size(32.dp))
            Column(Modifier.weight(1f)) {
                Text(app.name)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
            Checkbox(checked = app.packageName in batch, onCheckedChange = null)
        }
    } else if (pkg != null) {
        val current = perAppRules.firstOrNull { pkg in it.packages }
        val label = installedApps.find { it.packageName == pkg }?.name
            ?: current?.name?.removePrefix("Egress: ") ?: pkg
        var saving by remember(pkg) { mutableStateOf(false) }
        var pickingGroup by remember(pkg) { mutableStateOf(false) }
        val apps = batch.ifEmpty { mapOf(pkg to label) }
        fun save(id: String) {
            if (saving) return
            saving = true
            scope.launch {
                try {
                    viewModel.assignApplications(apps, id).getOrThrow()
                    batch = emptyMap()
                    selectedPkg = null
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, e.localizedMessage ?: "Error", Toast.LENGTH_LONG).show()
                } finally { saving = false }
            }
        }
        if (pickingGroup) EgressPicker(
            title = strings.localized("Авто, группа или страна", "Auto, group or country"),
            entries = groups.entries.toList(), id = { it.key }, search = { it.value + " " + it.key },
            dismiss = { if (!saving) pickingGroup = false }, select = { save(it.key) }
        ) { Text(it.value) }
        else EgressPicker(
            title = if (apps.size == 1) label else strings.localized("Приложений", "Apps") + " · " + apps.size,
            note = apps.keys.filterNot(::captured).takeIf { it.isNotEmpty() }?.let {
                strings.localized("Вне VPN", "Outside VPN") + " · " + it.size
            },
            entries = xrayServers, id = { it.id }, search = { "${it.name} ${it.protocol} ${it.address}" },
            dismiss = { if (!saving) selectedPkg = null },
            actions = {
                SplateTextButton(onClick = { pickingGroup = true }) {
                    Text(strings.localized("Авто, группа или страна", "Auto, group or country"))
                }
            },
            select = { save(it.id) }
        ) { server -> ServerChoice(server, current?.targetServerId == server.id) }
    }
}

@Composable
internal fun <T> EgressPicker(
    title: String,
    entries: List<T>,
    id: (T) -> String,
    search: (T) -> String,
    dismiss: () -> Unit,
    select: (T) -> Unit,
    note: String? = null,
    loading: Boolean = false,
    actions: @Composable () -> Unit = {},
    confirm: @Composable () -> Unit = {},
    content: @Composable RowScope.(T) -> Unit
) {
    val strings = LocalAppStrings.current
    var query by remember { mutableStateOf("") }
    val results = remember(entries, query) {
        val term = query.trim()
        if (term.isEmpty()) entries else entries.filter { search(it).contains(term, ignoreCase = true) }
    }
    SplateAlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        confirmButton = confirm,
        dismissButton = { SplateTextButton(onClick = dismiss) { Text(strings.cancel) } },
        text = {
            Column(Modifier.fillMaxWidth()) {
                note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(strings.localized("Поиск", "Search")) },
                    modifier = Modifier.fillMaxWidth().testTag("egress_search")
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                key(query) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        if (query.isBlank()) item { actions() }
                        if (!loading && results.isEmpty()) item {
                            Text(strings.localized("Ничего не найдено", "No matches"), Modifier.padding(12.dp))
                        }
                        items(results, key = id) { entry ->
                            Row(
                                Modifier.fillMaxWidth().clickable { select(entry) }
                                    .heightIn(min = 52.dp).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) { content(entry) }
                        }
                    }
                }
            }
        }
    )
}

@Composable
private fun RowScope.ServerChoice(server: ServerNode, selected: Boolean, badge: String = "") {
    Column(Modifier.weight(1f)) {
        Text(server.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val ping = if (server.ping > 0) " · ${server.ping} ms" else ""
        Text("${server.protocol}$ping $badge", style = MaterialTheme.typography.bodySmall)
    }
    if (selected) Icon(Icons.Default.Check, null, tint = LocalAppThemeColors.current.accentCyan)
}

@Composable
private fun MultiEgressSelectorRow(
    title: String,
    icon: ImageVector,
    selectedId: String,
    goal: BalancerGoal,
    badgeLabel: String,
    servers: List<ServerNode>,
    measurements: Map<String, CandidateMeasurement>,
    tag: String,
    onSelect: (String) -> Unit
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    var expanded by remember { mutableStateOf(false) }

    val currentLabel = when (selectedId) {
        "" -> strings.localized("Выкл (основной сервер)", "Off (primary server)")
        MultiEgressConfig.AUTO_SERVER_ID -> strings.localized("Авто (лучший $badgeLabel)", "Auto (best $badgeLabel)")
        else -> servers.firstOrNull { it.id == selectedId }?.name
            ?: strings.localized("Сервер не найден", "Server not found")
    }

    Box(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(cornerRadius = 14, innerSheen = false)
                .clickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(icon, contentDescription = null, tint = colors.accentCyan, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
                Text(
                    text = currentLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Default.ExpandMore, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
        }

        if (expanded) EgressPicker(
            title = title,
            entries = remember(servers, measurements, goal) {
                val now = System.currentTimeMillis()
                servers.sortedWith(
                    compareBy<ServerNode> { measurements[it.id]?.passedRecently(goal, now) != true }
                        .thenBy { if (it.ping > 0L) 0 else 1 }
                        .thenBy { if (it.ping > 0L) it.ping else Long.MAX_VALUE }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                )
            },
            id = { it.id },
            search = { "${it.name} ${it.protocol} ${it.address}" },
            dismiss = { expanded = false },
            select = { expanded = false; onSelect(it.id) },
            actions = {
                SplateTextButton(onClick = { expanded = false; onSelect("") }) {
                    Text(strings.localized("Выкл (основной сервер)", "Off (primary server)"))
                }
                SplateTextButton(onClick = { expanded = false; onSelect(MultiEgressConfig.AUTO_SERVER_ID) }) {
                    Text(strings.localized("Авто (лучший проверенный $badgeLabel)", "Auto (best verified $badgeLabel)"))
                }
            }
        ) { server ->
            val passed = measurements[server.id]?.passedRecently(goal) == true
            ServerChoice(server, selectedId == server.id, if (passed) badgeLabel else "")
        }
    }
}
