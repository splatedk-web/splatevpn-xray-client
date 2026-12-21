package com.danieldk.splatevpn.data

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.InternalActivityEntry
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import com.danieldk.splatevpn.vpn.SplateTileService
import com.danieldk.splatevpn.vpn.TgWsProxyService
import com.danieldk.splatevpn.vpn.TgWsTileService
import com.danieldk.splatevpn.vpn.VpnNotificationController
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppDisguise(
    val id: String,
    val aliasClassName: String,
    val titleRu: String,
    val titleEn: String,
    @DrawableRes val launcherIconRes: Int,
    @DrawableRes val notificationIconRes: Int
) {
    DEFAULT(
        id = "default",
        aliasClassName = "com.danieldk.splatevpn.LauncherDefault",
        titleRu = "SplateVPN",
        titleEn = "SplateVPN",
        launcherIconRes = R.mipmap.ic_launcher,
        notificationIconRes = R.drawable.ic_stealth_notification
    ),
    CALCULATOR(
        id = "calculator",
        aliasClassName = "com.danieldk.splatevpn.LauncherCalculator",
        titleRu = "Калькулятор",
        titleEn = "Calculator",
        launcherIconRes = R.drawable.ic_disguise_calculator,
        notificationIconRes = R.drawable.ic_notif_disguise_calculator
    ),
    NOTES(
        id = "notes",
        aliasClassName = "com.danieldk.splatevpn.LauncherNotes",
        titleRu = "Заметки",
        titleEn = "Notes",
        launcherIconRes = R.drawable.ic_disguise_notes,
        notificationIconRes = R.drawable.ic_notif_disguise_notes
    ),
    WEATHER(
        id = "weather",
        aliasClassName = "com.danieldk.splatevpn.LauncherWeather",
        titleRu = "Погода",
        titleEn = "Weather",
        launcherIconRes = R.drawable.ic_disguise_weather,
        notificationIconRes = R.drawable.ic_notif_disguise_weather
    ),
    SYSTEM(
        id = "system",
        aliasClassName = "com.danieldk.splatevpn.LauncherSystem",
        titleRu = "Сервис",
        titleEn = "System Service",
        launcherIconRes = R.drawable.ic_disguise_system,
        notificationIconRes = R.drawable.ic_notif_disguise_system
    );

    val isDisguised: Boolean
        get() = this != DEFAULT

    fun displayTitle(russian: Boolean): String = if (russian) titleRu else titleEn

    fun stealthNotificationTitle(russian: Boolean): String =
        if (russian) "Фоновая служба" else "Background service"

    fun notificationAppName(russian: Boolean): String =
        if (isDisguised) {
            if (russian) "Служба" else "Service"
        } else {
            "SplateVPN"
        }

    @DrawableRes
    fun effectiveNotificationIconRes(stealth: Boolean): Int =
        if (stealth) R.drawable.ic_stealth_notification
        else if (isDisguised) notificationIconRes
        else R.drawable.ic_qs_vpn

    fun sanitizeNotificationTitle(rawTitle: String, showServer: Boolean, russian: Boolean): String {
        val appName = notificationAppName(russian)
        if (!showServer) return appName
        if (!isDisguised) return rawTitle
        val trimmed = rawTitle.trim()
        return if (trimmed.equals("SplateVPN", ignoreCase = true) || trimmed.equals("Splate VPN", ignoreCase = true)) {
            appName
        } else {
            rawTitle
                .replace("Splate VPN", appName, ignoreCase = true)
                .replace("SplateVPN", appName, ignoreCase = true)
        }
    }

    fun tileLabel(russian: Boolean, defaultLabel: String, stealth: Boolean): String = when {
        isDisguised -> displayTitle(russian)
        stealth -> if (russian) "Служба" else "Service"
        else -> defaultLabel
    }

    @DrawableRes
    fun tileIconRes(stealth: Boolean, @DrawableRes defaultIconRes: Int = R.drawable.ic_qs_vpn): Int =
        if (isDisguised || stealth) notificationIconRes else defaultIconRes

    companion object {
        fun fromId(id: String?): AppDisguise =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

object AppDisguiseManager {
    private val _disguiseVersion = MutableStateFlow(0)
    val disguiseVersion: StateFlow<Int> = _disguiseVersion.asStateFlow()
    @Volatile private var cachedDisguiseVersion: Int = -1
    @Volatile private var cachedDisguiseValue: AppDisguise? = null

    fun current(context: Context): AppDisguise {
        val ver = _disguiseVersion.value
        cachedDisguiseValue?.let { cached ->
            if (cachedDisguiseVersion == ver) return cached
        }
        val pm = context.packageManager
        val pkg = context.packageName
        var resolved = AppDisguise.DEFAULT
        for (option in AppDisguise.entries) {
            val state = runCatching {
                pm.getComponentEnabledSetting(ComponentName(pkg, option.aliasClassName))
            }.getOrNull() ?: continue
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                resolved = option
                break
            }
        }
        cachedDisguiseValue = resolved
        cachedDisguiseVersion = ver
        return resolved
    }

    fun apply(context: Context, target: AppDisguise) {
        val pm = context.packageManager
        val pkg = context.packageName
        // Enable target first so Android never observes zero enabled launcher aliases.
        pm.setComponentEnabledSetting(
            ComponentName(pkg, target.aliasClassName),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        for (option in AppDisguise.entries) {
            if (option == target) continue
            pm.setComponentEnabledSetting(
                ComponentName(pkg, option.aliasClassName),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
        cachedDisguiseValue = target
        _disguiseVersion.value += 1
        cachedDisguiseVersion = _disguiseVersion.value
    }

    fun isRussian(context: Context, languageSetting: String): Boolean {
        val systemLocale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        return appLocale(languageSetting, systemLocale).language.equals("ru", ignoreCase = true)
    }

    fun applyTaskDescription(
        activity: Activity,
        languageSetting: String,
        disguise: AppDisguise = current(activity)
    ) {
        runCatching {
            val russian = isRussian(activity, languageSetting)
            val label = disguise.displayTitle(russian)
            activity.title = label
            val bitmap = renderTaskIconBitmap(activity, disguise.launcherIconRes)
            val description = if (bitmap != null) {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription(label, bitmap)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityManager.TaskDescription.Builder()
                    .setLabel(label)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                ActivityManager.TaskDescription(label)
            }
            activity.setTaskDescription(description)
        }
    }

    fun buildIgareckNotificationStyle(
        context: Context,
        settingsManager: SettingsManager,
        channelId: String
    ): Bundle {
        val prefs = settingsManager.getNotificationPreferences()
        val disguise = current(context)
        val russian = isRussian(context, settingsManager.getAppLanguage())
        val stealth = prefs.stealthNotification
        val title = when {
            stealth -> disguise.stealthNotificationTitle(russian)
            disguise.isDisguised -> if (russian) "Сетевой модуль" else "Network module"
            else -> "SplateVPN · Anti-DPI"
        }
        return Bundle().apply {
            putBoolean("stealth", stealth)
            putBoolean("disguised", disguise.isDisguised)
            putString("channel_id", channelId)
            putString("title", title)
            putInt("small_icon", disguise.effectiveNotificationIconRes(stealth))
        }
    }

    fun isStealthChannelHiddenInSystem(context: Context): Boolean {
        val compat = NotificationManagerCompat.from(context)
        if (!compat.areNotificationsEnabled()) return true
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(VpnNotificationController.STEALTH_CHANNEL_ID) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    fun openStealthChannelSettings(context: Context, languageSetting: String) {
        runCatching {
            val systemLocale = context.resources.configuration.locales[0] ?: Locale.getDefault()
            val locale = appLocale(languageSetting, systemLocale)
            VpnNotificationController.createStealthChannel(context, localizedResources(context, locale))
        }
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, VpnNotificationController.STEALTH_CHANNEL_ID)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appNotificationsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val detailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(channelIntent) }
            .recoverCatching { context.startActivity(appNotificationsIntent) }
            .recoverCatching { context.startActivity(detailsIntent) }
    }

    fun syncStealthSurfaces(context: Context, stealthNotification: Boolean) {
        val appContext = context.applicationContext
        runCatching { InternalActivityEntry.publishDynamicShortcuts(appContext) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { SplateTileService.requestUpdate(appContext) }
            runCatching { TgWsTileService.requestUpdate(appContext) }
        }
        if (stealthNotification) {
            runCatching { VpnNotificationController.cancelNonEssentialNotifications(appContext) }
        }
        runCatching { IgareckRuntime.refreshProxyNotification(appContext) }
        runCatching { TgWsProxyService.refreshNotification(appContext) }
    }

    private fun renderTaskIconBitmap(context: Context, @DrawableRes resId: Int): Bitmap? {
        val drawable = ContextCompat.getDrawable(context, resId) ?: return null
        val sizePx = (96f * context.resources.displayMetrics.density).toInt().coerceIn(96, 256)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bitmap
    }
}
