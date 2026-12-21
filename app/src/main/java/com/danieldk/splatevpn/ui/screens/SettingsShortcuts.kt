package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.flow.StateFlow

// Only reversible toggles are eligible. Never retain a preference snapshot, keys, URLs or credentials.
internal class SettingsShortcut(
    val category: SettingsCategory,
    val title: String,
    val hint: String,
    val keywords: String,
    val current: StateFlow<Boolean>,
    val update: (Boolean) -> Unit
) {
    fun matches(query: String): Boolean {
        val text = "$title $hint $keywords".lowercase()
        return query.trim().lowercase().split(Regex("\\s+")).all { it in text }
    }
}

internal fun settingsShortcuts(vm: MainViewModel, s: AppStrings) = listOf(
    SettingsShortcut(SettingsCategory.CONNECTION, s.localized("Подключаться при открытии", "Connect when opening the app"),
        s.localized("При входе в приложение запустится выбранный VPN или Tor.", "Start the selected VPN or Tor when opening the app."),
        "автозапуск сам включался запуск auto connect on open", vm.autoConnectOnOpen, vm::setAutoConnectOnOpen),
    SettingsShortcut(SettingsCategory.CONNECTION, s.autoConnectOnBootTitle, s.autoConnectOnBootSubtitle,
        "автозапуск после перезагрузки чтобы сам включался boot", vm.isAutoConnectOnBoot, vm::setAutoConnectOnBoot),
    SettingsShortcut(SettingsCategory.CONNECTION, s.localized("Выбирать сервер автоматически", "Choose a server automatically"),
        s.localized("Приложение само выберет подходящий сервер из списка.", "The app picks a suitable server from your list."),
        "быстрее лучший сервер скорость auto select", vm.isAutoSelect, vm::setAutoSelect),
    SettingsShortcut(SettingsCategory.PROTECTION, s.localized("Блокировать рекламу", "Block ads"),
        s.localized("Скрывает часть рекламы на сайтах и в приложениях.", "Blocks some ads in apps and on websites."),
        "убрать рекламу adblock фильтр", vm.isAdBlocker, vm::setAdBlocker),
    SettingsShortcut(SettingsCategory.PROTECTION, s.blockIpv6Title, s.blockIpv6Subtitle,
        "ipv6 утечки", vm.isBlockIpv6, vm::setBlockIpv6),
    SettingsShortcut(SettingsCategory.ADVANCED, s.fakeDnsTitle, s.fakeDnsSubtitle,
        "fakeip fakedns", vm.isFakeDns, vm::setFakeDns),
    SettingsShortcut(SettingsCategory.ADVANCED, s.blockQuicTitle, s.blockQuicSubtitle,
        "quic udp 443", vm.isBlockQuic, vm::setBlockQuic),
    SettingsShortcut(SettingsCategory.ADVANCED, s.muxTitle, s.muxSubtitle,
        "mux мультиплексирование", vm.isMux, vm::setMux),
    SettingsShortcut(SettingsCategory.ADVANCED, s.tlsFragmentTitle, s.tlsFragmentSubtitle,
        "tls фрагментация", vm.isTlsFragment, vm::setTlsFragment)
)

@Composable
internal fun ShortcutResults(options: List<SettingsShortcut>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).liquidGlass(cornerRadius = 20).padding(horizontal = 14.dp)) {
        options.forEach { option ->
            val value by option.current.collectAsState()
            SettingToggleRow(Icons.Default.Tune, option.title, option.hint, value, option.update)
        }
    }
}

@Composable
internal fun SessionChanges(options: List<SettingsShortcut>, start: Map<StateFlow<Boolean>, Boolean>,
                            page: SettingsCategory?) {
    val s = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val changes = options.filter { it.current.collectAsState().value != start[it.current] }
    if (changes.isEmpty()) return
    var show by remember { mutableStateOf(false) }
    val label = if (page == null) s.localized("Изменённые переключатели", "Changed switches")
        else s.localized("Вернуть прежние значения", "Restore previous values")
    TextButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth().testTag("settingsChanges")) {
        Icon(Icons.Default.History, null, tint = colors.accentCyan)
        Spacer(Modifier.width(8.dp))
        Text("$label · ${changes.size}", color = colors.accentCyan)
    }
    if (show) AlertDialog(
        onDismissRequest = { show = false },
        title = { Text(s.localized("Изменения за этот сеанс", "Changes this session")) },
        text = {
            androidx.compose.foundation.lazy.LazyColumn {
                items(changes.size) { index ->
                    val item = changes[index]
                    val old = start.getValue(item.current)
                    TextButton(onClick = { if (item.current.value != old) item.update(old) },
                        modifier = Modifier.fillMaxWidth().testTag("restoreToggle:$index")) {
                        Text(item.title, Modifier.weight(1f))
                        Text(if (old) s.localized("Включить", "Turn on") else s.localized("Выключить", "Turn off"))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { show = false }) { Text(s.localized("Закрыть", "Close")) } }
    )
}
