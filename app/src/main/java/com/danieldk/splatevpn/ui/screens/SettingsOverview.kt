package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.components.liquidGlass
import com.danieldk.splatevpn.ui.theme.*
import com.danieldk.splatevpn.ui.screens.SettingsCategory.*

internal fun AppStrings.settingsTitleFor(category: SettingsCategory, simple: Boolean): String {
    if (simple) when (category) {
        DIAGNOSTICS -> return localized("Проблемы с подключением", "Connection problems")
        BACKUP -> return localized("Копии и перенос", "Backup and transfer")
        PROTECTION -> return localized("Защита", "Protection")
        else -> Unit
    }
    return localized(category.ru, category.en)
}

@Composable
internal fun categorySummary(vm: MainViewModel, category: SettingsCategory, simple: Boolean): String {
    val s = LocalAppStrings.current
    val base = s.localized(category.hintsRu, category.hintsEn)
    return when (category) {
        CONNECTION -> {
            val boot by vm.isAutoConnectOnBoot.collectAsState()
            val open by vm.autoConnectOnOpen.collectAsState()
            when {
                open && boot -> s.localized("При открытии и после перезагрузки", "On app open and device restart")
                boot -> s.localized("Подключаться после перезагрузки", "Connect after a restart")
                open -> s.localized("Подключаться при открытии", "Connect when opening the app")
                simple -> s.localized("Когда включать VPN и как выбирать сервер", "When to connect and how to pick a server")
                else -> base
            }
        }
        APPS -> {
            val routing by vm.appRouting.collectAsState()
            s.appRouting.title(routing.mode) + if (routing.packages().isEmpty()) "" else " · ${routing.packages().size}"
        }
        BALANCER -> {
            val auto by vm.isAutoSelect.collectAsState()
            val prefs by vm.balancerPreferences.collectAsState()
            when {
                !auto -> s.localized("Сервер выбираете вы", "Manual server selection")
                prefs.warmStandby -> s.localized("Автовыбор и горячий резерв", "Auto-select and warm standby")
                else -> s.localized("Автоматический выбор сервера", "Automatic server selection")
            }
        }
        PROTECTION -> if (vm.isAdBlocker.collectAsState().value)
            s.localized("Блокировка рекламы включена", "Ad blocking is on")
        else s.localized("Блокировка рекламы выключена", "Ad blocking is off")
        NETWORK -> {
            val dns by vm.dnsProvider.collectAsState()
            val provider = when (dns.lowercase()) {
                "cloudflare" -> "Cloudflare"
                "google" -> "Google"
                "quad9" -> "Quad9"
                "adguard" -> "AdGuard"
                else -> null // Never print a custom endpoint or its credentials.
            }
            provider?.let { "DNS · $it" } ?: base
        }
        TOR -> if (vm.torSettings.collectAsState().value.useBridges)
            s.localized("Использовать мосты", "Use bridges") else base
        SHARING -> if (vm.isShareLan.collectAsState().value)
            s.localized("Раздача VPN включена", "VPN sharing is on") else base
        BACKUP -> if (simple) s.localized("Сохранить настройки или перенести на другое устройство", "Save settings or move to another device") else base
        DIAGNOSTICS -> if (simple) s.localized("Проверить связь и найти причину сбоя", "Check the connection and investigate problems") else base
        else -> base
    }
}

@Composable
internal fun SettingsGuide(category: SettingsCategory) {
    val s = LocalAppStrings.current
    val c = LocalAppThemeColors.current
    var expanded by remember(category) { mutableStateOf(false) }
    val explanation = when (category) {
        CONNECTION -> s.localized("При открытии приложения и после перезагрузки — два независимых варианта запуска. Если хотите подключаться только сами, выключите оба.", "Opening the app and restarting the device are separate triggers. Turn both off to connect manually.")
        BALANCER -> s.localized("Горячий резерв помогает быстрее сменить недоступный сервер. Проверки запасных серверов расходуют трафик и заряд батареи.", "Warm standby can speed up switching when a server fails. Checking backup servers uses data and battery.")
        PROTECTION -> s.localized("Фильтр может мешать работе отдельных сайтов. Их можно добавить в исключения. Блокировку интернета без VPN задаёт Android. Если её включить, при обрыве связи интернет станет недоступен.", "If filtering breaks a website, add an exception. Android controls blocking connections without VPN. If enabled, internet access stops when VPN drops.")
        NETWORK -> s.localized("DNS находит адрес сайта по его имени. Если сайты перестали открываться после смены DNS, верните предыдущий вариант. Пинг показывает время ответа сервера.", "DNS looks up a website’s address. If sites stop loading after a DNS change, restore the previous provider. Ping measures server response time.")
        ADVANCED -> s.localized("MTU ограничивает размер пакета. Mux объединяет несколько потоков в одном соединении. Меняйте по одному параметру и проверяйте подключение. Некоторые изменения требуют переподключения.", "MTU limits packet size. Mux combines streams in one connection. Change one option at a time and check connectivity. Some changes require reconnecting.")
        ROUTING -> s.localized("Правила определяют, какие сайты открывать через VPN. Multi-Egress позволяет использовать разные серверы для разных сайтов.", "Rules select which sites use VPN. Multi-Egress lets different sites use different servers.")
        DIAGNOSTICS -> s.localized("Если не открывается только одно приложение, проверьте его в разделе «Приложения». Если не работают все сайты, проверьте сеть и попробуйте другой сервер. При частых отключениях проверьте ограничения батареи для SplateVPN.", "If one app fails, check Applications. If all sites fail, check the network and try another server. For frequent disconnects, check battery restrictions for SplateVPN.")
        PRIVACY -> s.localized("Перед изменением маскировки запомните способ входа. Сохраните секретный код в надёжном месте.", "Before changing the disguise, remember how to open the app. Keep your secret code safe.")
        BACKUP, SYNC -> s.localized("Копия может содержать ключи доступа к серверам. Храните её в безопасном месте. Перед восстановлением проверьте, будут ли данные добавлены или заменены.", "Backups can include server access keys. Store them safely and check whether restoring merges or replaces existing data.")
        TOR -> s.localized("Мосты помогают подключиться к сети Tor, когда обычное подключение недоступно. Используйте только доверенные источники мостов.", "Bridges help when a direct connection to Tor is unavailable. Use trusted bridge sources.")
        SHARING -> s.localized("Раздача позволяет другим устройствам использовать ваше соединение. Включайте её только в доверенной сети и проверяйте защиту паролем.", "Sharing lets other devices use your connection. Use a trusted network and check password protection.")
        AI -> s.localized("Эти параметры относятся к выбранным сервисам. Общий DNS для остальных сайтов настраивается в разделе «Сеть и DNS».", "These options apply to selected services. General DNS is under Network and DNS.")
        NOTIFICATIONS -> s.localized("Настройки Android также влияют на видимость уведомлений. Если нужные сообщения не появляются, проверьте разрешения приложения.", "Android also controls notifications. Check app permissions if alerts are missing.")
        APPEARANCE -> s.localized("Если интерфейс работает медленно, отключите размытие и анимации. Выбранная тема сохранится.", "If the interface feels slow, turn off blur and animations. Your theme will be preserved.")
        else -> return
    }
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 16).padding(horizontal = 12.dp)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag("settingsGuide")) {
            Icon(Icons.Default.Info, null, tint = c.accentCyan, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (category == DIAGNOSTICS) s.localized("С чего начать проверку", "Where to start") else
                s.localized("Как это работает", "How it works"), color = c.textPrimary, modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = c.textSecondary)
        }
        if (expanded) Text(explanation, color = c.textSecondary, fontSize = 14.sp, lineHeight = 20.sp,
            modifier = Modifier.padding(bottom = 14.dp))
    }
}

@Composable
internal fun SettingsAppsPage(vm: MainViewModel, twoPane: Boolean, modifier: Modifier, back: () -> Unit) {
    val s = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    Column(modifier.fillMaxSize()) {
        if (!twoPane) TextButton(onClick = back, modifier = Modifier.padding(start = 14.dp).testTag("settingsAppsBack")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = colors.accentCyan)
            Text(s.localized("Все настройки", "All settings"), color = colors.textPrimary)
        }
        Box(Modifier.weight(1f)) { PerAppScreen(vm) }
    }
}

@Composable
internal fun ActiveProSettings(vm: MainViewModel, open: (SettingsCategory) -> Unit) {
    val s = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val sharing by vm.isShareLan.collectAsState()
    val tor by vm.torSettings.collectAsState()
    val routes by vm.multiEgressConfig.collectAsState()
    val mux by vm.isMux.collectAsState()
    val fragment by vm.isTlsFragment.collectAsState()
    val active = buildList {
        if (sharing) add(SHARING to s.localized("Раздача VPN включена", "VPN sharing is on"))
        if (tor.enabled) add(TOR to "Tor")
        if (routes.isEnabled) add(ROUTING to "Multi-Egress")
        if (mux) add(ADVANCED to s.muxTitle)
        if (fragment) add(ADVANCED to s.tlsFragmentTitle)
    }
    if (active.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag("activeProSettings")) {
            Icon(Icons.Default.Tune, null, tint = colors.accentCyan)
            Spacer(Modifier.width(8.dp))
            Text(s.localized("Включено в Профи", "Enabled in Pro") + " · ${active.size}", color = colors.textPrimary,
                modifier = Modifier.weight(1f))
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = colors.textSecondary)
        }
        if (expanded) active.forEach { (category, title) ->
            TextButton(onClick = { open(category) }) { Text(title, color = colors.accentCyan) }
        }
    }
}
