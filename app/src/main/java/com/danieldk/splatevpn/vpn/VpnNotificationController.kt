package com.danieldk.splatevpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.AppDisguise
import com.danieldk.splatevpn.data.AppDisguiseManager
import com.danieldk.splatevpn.data.AppUpdateNotifier
import com.danieldk.splatevpn.data.ConnectionStatusText
import com.danieldk.splatevpn.data.RegionalAppsBypassNotifier
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.data.SubscriptionAlerts
import com.danieldk.splatevpn.data.TunnelHealthAdvisor
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import java.util.Locale

internal data class NotificationPresentation(
    val title: String,
    val substName: String,
    @DrawableRes val smallIconRes: Int,
    val stealth: Boolean,
    val disguised: Boolean
)

/**
 * Manages VPN foreground notifications, channel creation, OxygenOS Fluid Cloud metadata,
 * and cached localized Resources (avoiding repeated createConfigurationContext allocations).
 */
internal class VpnNotificationController(
    private val context: Context,
    private val settingsManager: SettingsManager,
    private val vpnStatusManager: VpnStatusManager
) {
    private data class CachedResources(val language: String, val systemTag: String, val resources: Resources)

    @Volatile
    private var cachedResources: CachedResources? = null

    private fun resolveResources(): Resources {
        val language = settingsManager.getAppLanguage()
        val systemLocale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val systemTag = systemLocale.toLanguageTag()
        val cached = cachedResources
        if (cached != null && cached.language == language && cached.systemTag == systemTag) {
            return cached.resources
        }
        val locale = appLocale(language, systemLocale)
        return localizedResources(context, locale).also {
            cachedResources = CachedResources(language, systemTag, it)
        }
    }

    fun text(id: Int, vararg args: Any): String = resolveResources().getString(id, *args)

    fun createChannel() {
        val res = resolveResources()
        createStatusChannel(context, res)
        createStealthChannel(context, res)
    }

    private val cachedContentIntent: PendingIntent by lazy {
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private val cachedDisconnectIntent: PendingIntent by lazy {
        PendingIntent.getService(
            context,
            1,
            Intent(context, SplateVpnService::class.java).apply {
                action = "STOP"
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun build(
        title: String,
        body: String? = null,
        subText: String? = null,
        traffic: Boolean = false
    ): Notification {
        val contentIntent = cachedContentIntent
        val disconnectIntent = cachedDisconnectIntent

        val sessionStart = vpnStatusManager.sessionStartTime.value
        val preferences = settingsManager.getNotificationPreferences()
        val connected = vpnStatusManager.state.value == VpnState.CONNECTED
        val res = resolveResources()
        val disguise = AppDisguiseManager.current(context)
        val isRussian = res.configuration.locales[0]?.language.equals("ru", ignoreCase = true)

        val presentation = resolvePresentation(
            rawTitle = title,
            showServer = preferences.showServer,
            stealth = preferences.stealthNotification,
            disguise = disguise,
            isRussian = isRussian
        )

        if (presentation.stealth) {
            val stealthChannel = createStealthChannel(context, res)
            val builder = NotificationCompat.Builder(context, stealthChannel)
                .setContentTitle(presentation.title)
                .setSmallIcon(presentation.smallIconRes)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            builder.extras.putString("android.substName", presentation.substName)
            return builder.build()
        }

        val details = if (connected || traffic) {
            formatConnectedDetails(
                showSpeed = preferences.showSpeed,
                pingMs = vpnStatusManager.connectionRttMs,
                trafficBody = body,
                pingText = { res.getString(R.string.notification_ping, it) },
                unknownPingText = { res.getString(R.string.notification_ping_unknown) },
                activeText = { res.getString(R.string.notification_active) }
            )
        } else {
            ConnectionStatusText.localize(body, res) ?: res.getString(R.string.notification_active)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(presentation.title)
            .setContentText(details)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setSmallIcon(presentation.smallIconRes)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                res.getString(R.string.notification_disconnect),
                disconnectIntent
            )

        builder.extras.putString("android.substName", presentation.substName)
        if (!presentation.disguised) {
            // OnePlus OxygenOS 14/15 Fluid Cloud / Live Capsule metadata
            builder.extras.putBoolean("oplus_capsule", true)
            builder.extras.putString("oplus_view_type", "capsule")
            builder.extras.putString("oplus.view.type", "capsule")
        }

        if (sessionStart > 0L && preferences.showDuration) {
            builder.setUsesChronometer(true)
            builder.setWhen(sessionStart)
            builder.setShowWhen(true)
        } else {
            builder.setShowWhen(false)
        }

        if (preferences.showSpeed && !subText.isNullOrBlank()) {
            builder.setSubText(subText)
        }

        return builder.build()
    }

    fun update(
        title: String,
        body: String? = null,
        subText: String? = null,
        traffic: Boolean = false
    ) {
        try {
            val notification = build(title, body, subText, traffic)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) {
            // NotificationManager may reject updates if notification permission is revoked.
        }
    }

    companion object {
        const val CHANNEL_ID = "splate_vpn_channel_v2"
        const val STEALTH_CHANNEL_ID = "splate_vpn_stealth_v1"
        const val NOTIFICATION_ID = 1

        internal fun resolvePresentation(
            rawTitle: String,
            showServer: Boolean,
            stealth: Boolean,
            disguise: AppDisguise,
            isRussian: Boolean
        ): NotificationPresentation {
            if (stealth) {
                val stealthTitle = disguise.stealthNotificationTitle(isRussian)
                return NotificationPresentation(
                    title = stealthTitle,
                    substName = stealthTitle,
                    smallIconRes = R.drawable.ic_stealth_notification,
                    stealth = true,
                    disguised = disguise.isDisguised
                )
            }
            val appName = disguise.notificationAppName(isRussian)
            val resolvedTitle = disguise.sanitizeNotificationTitle(rawTitle, showServer, isRussian)
            return NotificationPresentation(
                title = resolvedTitle,
                substName = appName,
                smallIconRes = disguise.effectiveNotificationIconRes(stealth = false),
                stealth = false,
                disguised = disguise.isDisguised
            )
        }

        fun createStatusChannel(context: Context, resources: Resources): String {
            val channel = NotificationChannel(
                CHANNEL_ID,
                resources.getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = resources.getString(R.string.notification_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
            return CHANNEL_ID
        }

        @Volatile private var lastStealthChannelRussian: Boolean? = null

        fun createStealthChannel(context: Context, resources: Resources): String {
            val isRussian = resources.configuration.locales[0]?.language.equals("ru", ignoreCase = true)
            if (lastStealthChannelRussian == isRussian) return STEALTH_CHANNEL_ID
            val channel = NotificationChannel(
                STEALTH_CHANNEL_ID,
                if (isRussian) "Фоновая служба" else "Background service",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = if (isRussian) "Служебные события" else "Service status"
                lockscreenVisibility = Notification.VISIBILITY_SECRET
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
            lastStealthChannelRussian = isRussian
            return STEALTH_CHANNEL_ID
        }

        fun cancelNonEssentialNotifications(context: Context) {
            runCatching { AppUpdateNotifier.cancel(context) }
            runCatching { RegionalAppsBypassNotifier.cancel(context) }
            runCatching { SubscriptionAlerts.cancelAll(context) }
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(TunnelHealthAdvisor.NOTIFICATION_ID_HEALTH_ISSUE)
            }
        }

        internal fun formatConnectedDetails(
            showSpeed: Boolean,
            pingMs: Long,
            trafficBody: String?,
            pingText: (Long) -> String,
            unknownPingText: () -> String,
            activeText: () -> String
        ): String {
            if (!showSpeed) return activeText()
            val latency = if (pingMs > 0) pingText(pingMs) else unknownPingText()
            return if (!trafficBody.isNullOrBlank()) "$latency • $trafficBody" else latency
        }
    }
}
