package com.danieldk.splatevpn.data

enum class AccentPreset(
    val id: String,
    val colorArgb: Long?,
    val titleRu: String,
    val titleEn: String
) {
    THEME_DEFAULT("theme", null, "Из темы", "Theme"),
    MATERIAL_YOU("material_you", null, "Material You", "Material You"),
    CYAN("cyan", 0xFF00E5FF, "Циан", "Cyan"),
    EMERALD("emerald", 0xFF10B981, "Изумруд", "Emerald"),
    VIOLET("violet", 0xFF8B5CF6, "Фиолетовый", "Violet"),
    AMBER("amber", 0xFFF59E0B, "Янтарь", "Amber"),
    ROSE("rose", 0xFFF43F5E, "Розовый", "Rose"),
    CRIMSON("crimson", 0xFFEF4444, "Красный", "Crimson"),
    MONOCHROME("mono", 0xFFE2E8F0, "Монохром", "Mono"),
    CUSTOM("custom", null, "Свой цвет", "Custom");

    fun displayTitle(russian: Boolean): String = if (russian) titleRu else titleEn

    companion object {
        fun fromId(id: String?): AccentPreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: THEME_DEFAULT
    }
}

enum class ConnectButtonStyle(
    val id: String,
    val titleRu: String,
    val titleEn: String
) {
    CLASSIC("classic", "Кольцо", "Classic ring"),
    RADAR("radar", "Радар", "Neon radar"),
    CAPSULE("capsule", "Капсула", "iOS capsule"),
    AMOLED("amoled", "AMOLED", "AMOLED");

    fun displayTitle(russian: Boolean): String = if (russian) titleRu else titleEn

    companion object {
        fun fromId(id: String?): ConnectButtonStyle =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: CLASSIC
    }
}

data class HomeLayoutPreferences(
    val showSessionTimer: Boolean = true,
    val showSpeedCard: Boolean = true,
    val showEgressLocation: Boolean = true,
    val showSpeedtest: Boolean = true,
    val showQuickServers: Boolean = true,
    val showServiceBadges: Boolean = true,
    val showBalancerGoal: Boolean = true,
    val showBalancerMetric: Boolean = true,
    val showBalancerCountry: Boolean = true
)

data class WidgetCustomPreferences(
    val opacity: Float = 0.92f,
    val showPing: Boolean = true,
    val showSpeed: Boolean = true,
    val showServerName: Boolean = true,
    val useAccentBorder: Boolean = false
) {
    fun validated(): WidgetCustomPreferences = copy(
        opacity = opacity.coerceIn(0.35f, 1.0f)
    )
}

data class UiCustomizationPreferences(
    val accentPreset: AccentPreset = AccentPreset.THEME_DEFAULT,
    val customAccentArgb: Int? = null,
    val amoledPureBlack: Boolean = false,
    val wallpaperPath: String = "",
    val wallpaperDim: Float = 0.45f,
    val wallpaperBlurDp: Float = 0f,
    val connectButtonStyle: ConnectButtonStyle = ConnectButtonStyle.CLASSIC,
    val homeLayout: HomeLayoutPreferences = HomeLayoutPreferences(),
    val widget: WidgetCustomPreferences = WidgetCustomPreferences()
) {
    fun validated(): UiCustomizationPreferences {
        val normalizedCustom = customAccentArgb?.let { it or (0xFF shl 24) }
        val effectivePreset = if (accentPreset == AccentPreset.CUSTOM && normalizedCustom == null) {
            AccentPreset.THEME_DEFAULT
        } else accentPreset
        return copy(
            accentPreset = effectivePreset,
            customAccentArgb = normalizedCustom,
            wallpaperDim = wallpaperDim.coerceIn(0f, 0.85f),
            wallpaperBlurDp = wallpaperBlurDp.coerceIn(0f, 24f),
            widget = widget.validated()
        )
    }

    companion object {
        const val KEY_ACCENT = "ui_custom_accent"
        const val KEY_CUSTOM_ACCENT = "ui_custom_accent_argb"
        const val KEY_AMOLED = "ui_custom_amoled_black"
        const val KEY_WALLPAPER_PATH = "ui_custom_wallpaper_path"
        const val KEY_WALLPAPER_DIM = "ui_custom_wallpaper_dim"
        const val KEY_WALLPAPER_BLUR = "ui_custom_wallpaper_blur"
        const val KEY_CONNECT_BUTTON = "ui_custom_connect_button"
        const val KEY_HOME_TIMER = "ui_custom_home_timer"
        const val KEY_HOME_SPEED = "ui_custom_home_speed"
        const val KEY_HOME_EGRESS = "ui_custom_home_egress"
        const val KEY_HOME_SPEEDTEST = "ui_custom_home_speedtest"
        const val KEY_HOME_QUICK_SERVERS = "ui_custom_home_quick_servers"
        const val KEY_HOME_SERVICE_BADGES = "ui_custom_home_service_badges"
        const val KEY_HOME_BALANCER_GOAL = "ui_custom_home_balancer_goal"
        const val KEY_HOME_BALANCER_METRIC = "ui_custom_home_balancer_metric"
        const val KEY_HOME_BALANCER_COUNTRY = "ui_custom_home_balancer_country"
        const val KEY_WIDGET_OPACITY = "ui_custom_widget_opacity"
        const val KEY_WIDGET_PING = "ui_custom_widget_ping"
        const val KEY_WIDGET_SPEED = "ui_custom_widget_speed"
        const val KEY_WIDGET_SERVER = "ui_custom_widget_server"
        const val KEY_WIDGET_ACCENT_BORDER = "ui_custom_widget_accent_border"

        fun read(
            getString: (String, String) -> String,
            getBoolean: (String, Boolean) -> Boolean,
            getFloat: (String, Float) -> Float
        ): UiCustomizationPreferences {
            val rawCustom = getString(KEY_CUSTOM_ACCENT, "").trim().removePrefix("#")
            val parsedCustom = rawCustom.takeIf { it.isNotEmpty() }?.toLongOrNull(16)?.toInt()
            return UiCustomizationPreferences(
                accentPreset = AccentPreset.fromId(getString(KEY_ACCENT, AccentPreset.THEME_DEFAULT.id)),
                customAccentArgb = parsedCustom,
                amoledPureBlack = getBoolean(KEY_AMOLED, false),
            wallpaperPath = getString(KEY_WALLPAPER_PATH, ""),
            wallpaperDim = getFloat(KEY_WALLPAPER_DIM, 0.45f),
            wallpaperBlurDp = getFloat(KEY_WALLPAPER_BLUR, 0f),
            connectButtonStyle = ConnectButtonStyle.fromId(getString(KEY_CONNECT_BUTTON, ConnectButtonStyle.CLASSIC.id)),
            homeLayout = HomeLayoutPreferences(
                showSessionTimer = getBoolean(KEY_HOME_TIMER, true),
                showSpeedCard = getBoolean(KEY_HOME_SPEED, true),
                showEgressLocation = getBoolean(KEY_HOME_EGRESS, true),
                showSpeedtest = getBoolean(KEY_HOME_SPEEDTEST, true),
                showQuickServers = getBoolean(KEY_HOME_QUICK_SERVERS, true),
                showServiceBadges = getBoolean(KEY_HOME_SERVICE_BADGES, true),
                showBalancerGoal = getBoolean(KEY_HOME_BALANCER_GOAL, true),
                showBalancerMetric = getBoolean(KEY_HOME_BALANCER_METRIC, true),
                showBalancerCountry = getBoolean(KEY_HOME_BALANCER_COUNTRY, true)
            ),
            widget = WidgetCustomPreferences(
                opacity = getFloat(KEY_WIDGET_OPACITY, 0.92f),
                showPing = getBoolean(KEY_WIDGET_PING, true),
                showSpeed = getBoolean(KEY_WIDGET_SPEED, true),
                showServerName = getBoolean(KEY_WIDGET_SERVER, true),
                useAccentBorder = getBoolean(KEY_WIDGET_ACCENT_BORDER, false)
            )
            ).validated()
        }

        fun formatCustomAccentHex(argb: Int?): String =
            if (argb == null) "" else "%08X".format(argb or (0xFF shl 24))
    }
}
