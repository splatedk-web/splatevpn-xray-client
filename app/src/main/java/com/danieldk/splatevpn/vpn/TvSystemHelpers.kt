package com.danieldk.splatevpn.vpn

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import com.danieldk.splatevpn.MainActivity

/**
 * Android TV system integrations:
 * - Battery/Doze exemption check & safe fallback to TV Settings
 * - Unknown-sources APK install permission helper for TV self-updates
 * - UsageStats foreground app detector for TV App Auto-Connect
 * - Android TV Home Screen Channel (TvContractCompat-free ContentResolver publisher)
 */
object TvSystemHelpers {

    private const val TV_CHANNELS_URI = "content://android.media.tv/channel"
    private const val TV_PREVIEW_PROGRAMS_URI = "content://android.media.tv/preview_program"

    fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return@runCatching false
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    val isXiaomi: Boolean get() = listOf(Build.MANUFACTURER, Build.BRAND).any {
        it.lowercase() in setOf("xiaomi", "redmi", "poco", "mi")
    }

    private fun launchSettings(context: Context, intent: Intent): Boolean = runCatching {
        // Android TV may resolve unsupported settings to a no-op activity without throwing.
        if (intent.resolveActivity(context.packageManager)?.className?.endsWith(".EmptyStubActivity") == true)
            return@runCatching false
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    fun openAppDetails(context: Context): Boolean = listOf(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS)
    ).any { launchSettings(context, it) }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        for (intent in listOf(direct, list)) {
            if (launchSettings(context, intent)) return true
        }
        return openAppDetails(context)
    }

    fun canInstallUnknownApks(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }.getOrDefault(true)

    fun openUnknownAppSourcesSettings(context: Context): Boolean {
        val direct = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else null
        val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        for (intent in listOfNotNull(direct, fallback)) {
            if (launchSettings(context, intent)) return true
        }
        return false
    }

    fun hasUsageStatsPermission(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return@runCatching false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun openUsageStatsSettings(context: Context): Boolean {
        return listOf(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        ).any { launchSettings(context, it) }
    }

    // UsageStats daily aggregates can point at an app that was closed hours ago.
    @Suppress("DEPRECATION")
    fun detectForegroundPackage(context: Context, since: Long, until: Long): String? {
        val usage = context.getSystemService(UsageStatsManager::class.java) ?: return null
        val events = usage.queryEvents(since, until) ?: return null
        val event = android.app.usage.UsageEvents.Event()
        var latest: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND) {
                latest = event.packageName
            }
        }
        return latest
    }

    /**
     * Publishes or updates the SplateVPN Android TV Home Screen Channel status card using
     * Android's standard `TvContract` ContentProvider (gracefully no-ops on non-TV launchers).
     */
    fun updateHomeScreenChannel(
        context: Context,
        connected: Boolean,
        serverLabel: String?,
        pingMs: Long
    ): Boolean = runCatching {
        val resolver = context.contentResolver
        val prefs = context.getSharedPreferences("splate_tv_channel", Context.MODE_PRIVATE)
        var channelId = prefs.getLong("channel_id", -1L)
        val channelUri = Uri.parse(TV_CHANNELS_URI)
        if (channelId <= 0L) {
            val values = ContentValues().apply {
                put("type", "TYPE_PREVIEW")
                put("display_name", "SplateVPN")
                put("description", "Быстрое управление VPN на Android TV")
                put("app_link_intent_uri", Intent(context, MainActivity::class.java).toUri(Intent.URI_INTENT_SCHEME))
                put("internal_provider_id", "splate_vpn_home_channel")
                put("browsable", 1)
            }
            val inserted = resolver.insert(channelUri, values) ?: return@runCatching false
            channelId = inserted.lastPathSegment?.toLongOrNull() ?: return@runCatching false
            prefs.edit().putLong("channel_id", channelId).apply()
        }
        val programUri = Uri.parse(TV_PREVIEW_PROGRAMS_URI)
        resolver.delete(programUri, "channel_id = ?", arrayOf(channelId.toString()))
        val statusTitle = if (connected) {
            val pingSuffix = if (pingMs > 0L) " · ${pingMs} мс" else ""
            "Подключён: ${serverLabel.orEmpty().ifBlank { "VPN" }}$pingSuffix"
        } else {
            "VPN отключён — нажмите для подключения"
        }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            action = if (connected) "com.danieldk.splatevpn.TV_OPEN" else "com.danieldk.splatevpn.TV_QUICK_CONNECT"
            if (!connected) {
                putExtra(
                    com.danieldk.splatevpn.InternalActivityEntry.EXTRA_TV_CHANNEL_TOKEN,
                    com.danieldk.splatevpn.InternalActivityEntry.tvChannelToken(context)
                )
            }
        }
        val program = ContentValues().apply {
            put("channel_id", channelId)
            put("type", 0) // TYPE_MOVIE / generic preview card
            put("title", statusTitle)
            put("short_description", "SplateVPN Android TV")
            put("intent_uri", launchIntent.toUri(Intent.URI_INTENT_SCHEME))
            put("internal_provider_id", "splate_status_tile")
            put("browsable", 1)
        }
        resolver.insert(programUri, program) != null
    }.getOrDefault(false)
}
