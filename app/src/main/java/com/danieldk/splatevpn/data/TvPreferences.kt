package com.danieldk.splatevpn.data

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class TvUiModeOverride(val id: String) {
    AUTO("auto"),
    FORCE_TV("tv"),
    FORCE_STANDARD("standard");

    companion object {
        fun fromId(raw: String?): TvUiModeOverride =
            entries.firstOrNull { it.id == raw } ?: AUTO
    }
}

data class TvSettingsState(
    val uiModeOverride: TvUiModeOverride = TvUiModeOverride.AUTO,
    val uiScalePercent: Int = 100,
    val overscanPercent: Int = 3,
    val litePerformanceMode: Boolean = true,
    val reconnectOnWake: Boolean = true,
    val keepScreenOn: Boolean = true,
    val oledDarkDefault: Boolean = true,
    val oledIdleDimEnabled: Boolean = true,
    val guestPinSequence: String = "",
    val appMonitorEnabled: Boolean = false,
    val disconnectOnAppExit: Boolean = false,
    val autoConnectAppPackages: Set<String> = emptySet(),
    val showFailoverToasts: Boolean = true
) {
    val isGuestLockEnabled: Boolean get() = guestPinSequence.length == 4
    val scaleFactor: Float get() = uiScalePercent.coerceIn(70, 150) / 100f
    val overscanHorizontalDp: Int get() = (overscanPercent.coerceIn(0, 10) * 10)
    val overscanVerticalDp: Int get() = (overscanPercent.coerceIn(0, 10) * 7)

    fun validated(): TvSettingsState = copy(
        uiScalePercent = uiScalePercent.coerceIn(70, 150),
        overscanPercent = overscanPercent.coerceIn(0, 10),
        guestPinSequence = guestPinSequence.uppercase().filter { it in "UDLR" }.take(4)
    )
}

/**
 * Device-local Android TV settings (UI scale, overscan, Lite render mode, Zero-ADB AntiDPI,
 * wake-reconnect, guest 4-arrow PIN, OLED protection, auto-connect apps).
 * Stored separately from synced phone settings so transferring configs never overwrites TV display tuning.
 */
@Singleton
class TvPreferences internal constructor(
    private val prefs: SharedPreferences
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<TvSettingsState> = _state.asStateFlow()

    private fun loadState(): TvSettingsState = TvSettingsState(
        uiModeOverride = TvUiModeOverride.fromId(prefs.getString(KEY_UI_MODE, TvUiModeOverride.AUTO.id)),
        uiScalePercent = prefs.getInt(KEY_SCALE_PERCENT, 100),
        overscanPercent = prefs.getInt(KEY_OVERSCAN_PERCENT, 3),
        litePerformanceMode = prefs.getBoolean(KEY_LITE_MODE, true),
        reconnectOnWake = prefs.getBoolean(KEY_RECONNECT_WAKE, true),
        keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, true),
        oledDarkDefault = prefs.getBoolean(KEY_OLED_DARK, true),
        oledIdleDimEnabled = prefs.getBoolean(KEY_OLED_IDLE_DIM, true),
        guestPinSequence = prefs.getString(KEY_GUEST_PIN, "").orEmpty(),
        appMonitorEnabled = prefs.getBoolean("monitor_enabled", false),
        disconnectOnAppExit = prefs.getBoolean("disconnect_on_exit", false),
        autoConnectAppPackages = prefs.getStringSet(KEY_AUTO_APPS, emptySet()).orEmpty().toSet(),
        showFailoverToasts = prefs.getBoolean(KEY_FAILOVER_TOASTS, true)
    ).validated()

    fun update(transform: (TvSettingsState) -> TvSettingsState) {
        val next = transform(_state.value).validated()
        _state.value = next
        prefs.edit()
            .putString(KEY_UI_MODE, next.uiModeOverride.id)
            .putInt(KEY_SCALE_PERCENT, next.uiScalePercent)
            .putInt(KEY_OVERSCAN_PERCENT, next.overscanPercent)
            .putBoolean(KEY_LITE_MODE, next.litePerformanceMode)
            .putBoolean(KEY_RECONNECT_WAKE, next.reconnectOnWake)
            .putBoolean(KEY_KEEP_SCREEN_ON, next.keepScreenOn)
            .putBoolean(KEY_OLED_DARK, next.oledDarkDefault)
            .putBoolean(KEY_OLED_IDLE_DIM, next.oledIdleDimEnabled)
            .putString(KEY_GUEST_PIN, next.guestPinSequence)
            .putBoolean("monitor_enabled", next.appMonitorEnabled)
            .putBoolean("disconnect_on_exit", next.disconnectOnAppExit)
            .putStringSet(KEY_AUTO_APPS, next.autoConnectAppPackages)
            .putBoolean(KEY_FAILOVER_TOASTS, next.showFailoverToasts)
            .apply()
    }

    fun verifyGuestPin(input: String): Boolean {
        val expected = _state.value.guestPinSequence
        if (expected.length != 4) return true
        return input.uppercase().filter { it in "UDLR" } == expected
    }

    companion object {
        private const val PREFS_NAME = "splate_tv_prefs_v1"
        private const val KEY_UI_MODE = "tv_ui_mode_override"
        private const val KEY_SCALE_PERCENT = "tv_ui_scale_percent"
        private const val KEY_OVERSCAN_PERCENT = "tv_overscan_percent"
        private const val KEY_LITE_MODE = "tv_lite_perf_mode"
        private const val KEY_RECONNECT_WAKE = "tv_reconnect_on_wake"
        private const val KEY_KEEP_SCREEN_ON = "tv_keep_screen_on"
        private const val KEY_OLED_DARK = "tv_oled_dark_default"
        private const val KEY_OLED_IDLE_DIM = "tv_oled_idle_dim"
        private const val KEY_GUEST_PIN = "tv_guest_pin_seq"
        private const val KEY_AUTO_APPS = "tv_auto_connect_apps"
        private const val KEY_FAILOVER_TOASTS = "tv_failover_toasts"

        val SCALE_STEPS = listOf(75, 85, 95, 100, 110, 125, 140)
        val OVERSCAN_STEPS = listOf(0, 2, 4, 6, 8)

        /** Curated streaming / media package prefixes for 1-tap TV Split Tunneling & Auto-Connect presets. */
        val STREAMING_YOUTUBE_PACKAGES = setOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube",
            "com.liskovsoft.smarttubetv.beta",
            "com.liskovsoft.smarttubetv",
            "com.teamsmart.videomanager.tv"
        )
        val STREAMING_CINEMA_PACKAGES = setOf(
            "com.netflix.ninja",
            "com.netflix.mediaclient",
            "tv.twitch.android.app",
            "com.amazon.amazonvideo.livingroom",
            "com.disney.disneyplus",
            "com.hbo.hbonow",
            "org.xbmc.kodi",
            "com.plexapp.android",
            "org.jellyfin.androidtv",
            "ru.kinopoisk.tv"
        )
    }
}
