package com.danieldk.splatevpn.ui.screens

import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.danieldk.splatevpn.ui.components.rememberTvInitialFocus
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danieldk.splatevpn.data.TvPreferences
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.*
import com.danieldk.splatevpn.vpn.TvAppMonitor
import com.danieldk.splatevpn.vpn.TvSystemHelpers

@Composable
internal fun TvOnResume(callback: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(callback)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) current()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

@Composable
internal fun TvAppPicker(vm: MainViewModel, access: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val strings = LocalAppStrings.current
    val settings by vm.tvSettings.collectAsState()
    val apps by vm.installedApps.collectAsState()
    val chosen = settings.autoConnectAppPackages
    val first = rememberTvInitialFocus()
    var error by remember { mutableStateOf(false) }
    fun enable(enabled: Boolean) {
        vm.updateTvSettings { it.copy(appMonitorEnabled = enabled) }
        error = !TvAppMonitor.sync(context, enabled)
        if (error) vm.updateTvSettings { it.copy(appMonitorEnabled = false) }
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) enable(true) else error = true
    }
    fun select(packages: Set<String>) {
        if (packages.isEmpty() && settings.appMonitorEnabled) enable(false)
        vm.updateTvSettings { it.copy(autoConnectAppPackages = packages) }
    }
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.localized("Автоподключение VPN", "VPN auto-connect"), style = MaterialTheme.typography.titleLarge)
                Text(strings.localized("SplateVPN проверяет открытые приложения на этом ТВ. История не сохраняется.",
                    "SplateVPN checks which app is open locally. No history is stored."))
                if (error) Text(strings.localized("Проверьте доступ к статистике и разрешение VPN", "Check usage access and VPN consent"))
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        TvActionButton(when {
                            settings.appMonitorEnabled -> strings.localized("Выключить автоподключение", "Disable auto-connect")
                            !access -> strings.localized("Разрешить доступ к статистике", "Grant usage access")
                            chosen.isEmpty() -> strings.localized("Выберите приложения ниже", "Select apps below")
                            else -> strings.localized("Включить для выбранных", "Enable for selected apps")
                        }, {
                            when {
                                settings.appMonitorEnabled -> enable(false)
                                !access -> error = !TvSystemHelpers.openUsageStatsSettings(context)
                                chosen.isNotEmpty() -> runCatching {
                                    val intent = VpnService.prepare(context)
                                    if (intent == null) enable(true) else consent.launch(intent)
                                }.onFailure { error = true }
                            }
                        }, first, tag = "tvMonitorToggle", selected = settings.appMonitorEnabled)

                    }
                    item {
                        TvActionButton(strings.localized("Отключать через 15 с после выхода", "Disconnect 15s after leaving"), {
                            vm.updateTvSettings { it.copy(disconnectOnAppExit = !it.disconnectOnAppExit) }
                        }, selected = settings.disconnectOnAppExit, tag = "tvMonitorExit",
                            trailingText = if (settings.disconnectOnAppExit) "✓" else "—")
                    }
                    item {
                        TvActionButton(if (chosen.isEmpty()) strings.localized("Выбрать YouTube и кинотеатры", "Select YouTube and streaming apps")
                            else strings.localized("Снять выбор", "Clear selection") + " (${chosen.size})", {
                            select(if (chosen.isEmpty()) TvPreferences.STREAMING_YOUTUBE_PACKAGES + TvPreferences.STREAMING_CINEMA_PACKAGES else emptySet())
                        }, tag = "tvMonitorPreset")
                    }
                    items(apps, key = { it.packageName }) { app ->
                        val pkg = app.packageName
                        TvActionButton(app.name, { select(if (pkg in chosen) chosen - pkg else chosen + pkg) },
                            selected = pkg in chosen, trailingText = if (pkg in chosen) "✓" else null, tag = "tvMonitor:$pkg")
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            vm.loadInstalledApps(forceReload = true)
        }
    }
}

@Composable
internal fun TvPalette(vm: MainViewModel, close: () -> Unit) {
    val strings = LocalAppStrings.current
    val current by vm.appTheme.collectAsState()
    val themes = listOf("dark" to strings.localized("Тёмная", "Dark"), "amoled" to "AMOLED",
        "light" to strings.localized("Светлая", "Light"), "ocean" to strings.localized("Океан", "Ocean"),
        "aurora" to strings.localized("Сияние", "Aurora"), "sunset" to strings.localized("Закат", "Sunset"),
        "winter" to strings.localized("Зима", "Winter"), "cyberpunk" to "Cyberpunk")
    val first = rememberTvInitialFocus()
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(20.dp)) {
            LazyColumn(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(strings.localized("Тема оформления", "Theme"), style = MaterialTheme.typography.titleLarge) }
                items(themes, key = { it.first }) { (key, name) ->
                    val palette = resolveThemeColors(key, true)
                    Row(Modifier.fillMaxWidth().background(palette.background, RoundedCornerShape(14.dp)).padding(6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        listOf(palette.accentCyan, palette.accentEmerald, palette.textPrimary).forEach {
                            Box(Modifier.padding(4.dp).size(18.dp).background(it, androidx.compose.foundation.shape.CircleShape))
                        }
                        TvActionButton(name, { vm.setAppTheme(key); close() },
                            if (key == "dark") first else Modifier,
                            selected = key == current, trailingText = if (key == current) "✓" else null, tag = "tvTheme:$key")
                    }
                }
            }
        }
    }
}
