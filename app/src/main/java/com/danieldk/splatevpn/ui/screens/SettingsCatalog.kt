package com.danieldk.splatevpn.ui.screens

internal enum class SettingsGroup(val ru: String, val en: String) {
    ESSENTIALS("Основные", "Essentials"),
    NETWORKING("Сеть и маршруты", "Network & routing"),
    PERSONAL("Приложение", "App"),
    TOOLS_DATA("Инструменты и данные", "Tools & data"),
    SYSTEM("Система", "System")
}

internal enum class SettingsCategory(
    val ru: String,
    val en: String,
    val hintsRu: String,
    val hintsEn: String,
    val keywords: String,
    val group: SettingsGroup
) {
    CONNECTION("Подключение", "Connection", "Автозапуск, подписки и разрешения", "Automatic connection, subscriptions and permissions", "чтобы сам включался автоматически при открытии перезагрузка подписки запуск wifi wi-fi вайфай auto автоматизация батарея battery boot плитка tile обновление update permissions разрешения автозапуск autostart желательно recommended", SettingsGroup.ESSENTIALS),
    APPS("Приложения", "Applications", "Каким приложениям нужен VPN", "Choose which apps use VPN", "банк не работает банк исключения через впн раздельное туннелирование split tunneling bypass bank apps", SettingsGroup.ESSENTIALS),
    NOTIFICATIONS("Уведомления", "Notifications", "Что показывать при подключении", "What to show when connected", "оповещения уведомления статус шторка notifications status", SettingsGroup.PERSONAL),
    PRIVACY("Конфиденциальность", "Privacy", "Защита входа и маскировка приложения", "App lock and disguise", "защитить скрыть приложение вход пароль отпечаток лицо биометрия маскировка duress pin иконка disguise biometric lock stealth icon калькулятор заметки погода скрытное уведомление паника panic", SettingsGroup.PERSONAL),
    BALANCER("Балансировка", "Load balancing", "Выбор сервера и резервное подключение", "Server selection and fallback", "быстрее скорость балансировщик пинг резерв горячий hot standby failover latency balancer", SettingsGroup.NETWORKING),
    APPEARANCE("Оформление и язык", "Appearance and language", "Темы, обои, эффекты и язык", "Themes, wallpaper, effects and language", "theme темы блюр blur glass стекло dark light светлая барс snow leopard winx pony язык language wallpaper обои палитра palette галерея accent акцент material you amoled кнопка button конструктор виджет widget", SettingsGroup.PERSONAL),
    PROTECTION("Защита и реклама", "Protection and ads", "Kill Switch, IPv6, трекеры по категориям и реклама", "Kill Switch, IPv6, tracker categories and ad blocker", "убрать рекламу слежка отслеживание kill switch adblock фильтр исключения filter whitelist утечки leak блокировка телеметрия telemetry соцсети social фишинг phishing malware малварь трекеры", SettingsGroup.ESSENTIALS),
    NETWORK("Сеть и DNS", "Network and DNS", "Маршрутизация, общий DNS, режим и потоки пинга", "Routing, general DNS, ping mode and concurrency", "cloudflare google quad9 adguard yandex doh tcp real delay маршрут потоки concurrency tspu тспу fakeip fakedns", SettingsGroup.NETWORKING),
    ROUTING("Правила и маршруты", "Rules and routing", "Multi-Egress, WARP-out, AND/OR, сайты, IP и профили", "Multi-Egress, WARP-out, AND/OR, domains, IPs and profiles", "and or логика составные правила маршруты суффикс keyword domain routing rules multi-egress мульти-выход раздельные выходы ai youtube warp wireguard", SettingsGroup.NETWORKING),
    AI("Нейросети", "AI services", "SmartDNS, Gemini, ChatGPT и автоподбор", "SmartDNS, Gemini, ChatGPT and auto-selection", "claude geohide malw zapret dns-ai tls фрагментация обход регион", SettingsGroup.NETWORKING),
    TOR("Tor и мосты", "Tor and bridges", "Мосты, подписки GitHub и выбор нод", "Bridges, GitHub subscriptions and node selection", "tor мост мосты bridge bridges onion github ноды nodes", SettingsGroup.NETWORKING),
    SHARING("Прокси и раздача VPN", "Proxy and VPN sharing", "TGWS, MTProto, AntiDPI, VPN + Tor, PAC и LAN", "TGWS, MTProto, AntiDPI, VPN + Tor, PAC and LAN", "lan wifi hotspot usb tethering раздача прокси mixed socks http username password логин пароль авторизация chain frontal цепочка цепочный фронтальный antidpi igareck byedpi orbot dialer vpn+tor tor onion tgws telegram mtproto pac remote пульт", SettingsGroup.TOOLS_DATA),
    BACKUP("Резервные копии", "Backup and restore", "Импорт по облачной ссылке, экспорт и восстановление", "Cloud link import, export and restore", "перенос телефон телевизор android tv qr backup cloud drive google link облако ссылка бэкап бекап import импорт export экспорт копия", SettingsGroup.TOOLS_DATA),
    SYNC("Перенос и синхронизация", "Transfer and sync", "Облачные копии, Android TV, Wi-Fi QR и WebDAV", "Cloud backup, Android TV, Wi-Fi QR and WebDAV", "sync lan transfer webdav cloud drive google облако автокопия приватность privacy синхронизация перенос телевизор tv qr wifi", SettingsGroup.TOOLS_DATA),
    DIAGNOSTICS("Диагностика", "Diagnostics", "Журнал событий, отчёты об ошибках и проверка сети", "Event log, error reports and network checks", "vpn впн сам отключается нет интернета не работает интернет медленно лог logs ошибка error трафик traffic speed скорость test тест отчёт отчет reports crash вылет dpi inspector ttfb youtube telegram openai warp-out anonymity аудит", SettingsGroup.TOOLS_DATA),
    ADVANCED("Дополнительно", "Advanced", "XHTTP, FakeDNS/FakeIP, QUIC, пресеты фрагментации и Mux", "XHTTP, FakeDNS/FakeIP, QUIC, fragment presets and Mux", "tls fragment фрагментация пресеты tspu mixed sni mtu мту mux multiplexing sniff transport транспорт fakeip fakedns tuic anytls", SettingsGroup.SYSTEM),
    ABOUT("О приложении", "About", "Версия ядра, Telegram-канал и обновления", "Core version, Telegram channel and updates", "xray architecture архитектура версия version обновить apk telegram канал", SettingsGroup.SYSTEM);

    fun title(russian: Boolean) = if (russian) ru else en
    fun hint(russian: Boolean) = if (russian) hintsRu else hintsEn
    fun matches(query: String): Boolean {
        val haystack = "$ru $en $hintsRu $hintsEn $keywords".lowercase()
        return query.trim().lowercase().split(Regex("\\s+")).all { it in haystack }
    }
}

internal fun visibleSettingsCategories(mode: com.danieldk.splatevpn.data.AppUiMode, tv: Boolean = false): List<SettingsCategory> =
    SettingsCategory.entries.filter { category ->
        when {
            tv && category in setOf(SettingsCategory.PRIVACY, SettingsCategory.APPS, SettingsCategory.BALANCER) -> false
            !mode.isSimple -> true
            tv && category == SettingsCategory.NETWORK -> true
            else -> category in simpleCategories
        }
    }.sortedBy { it.group.ordinal }

private val simpleCategories = setOf(
    SettingsCategory.CONNECTION, SettingsCategory.APPS, SettingsCategory.PROTECTION,
    SettingsCategory.APPEARANCE, SettingsCategory.NOTIFICATIONS, SettingsCategory.PRIVACY,
    SettingsCategory.BACKUP, SettingsCategory.DIAGNOSTICS, SettingsCategory.ABOUT
)
