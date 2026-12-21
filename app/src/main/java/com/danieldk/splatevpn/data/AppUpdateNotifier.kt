package com.danieldk.splatevpn.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.R
import java.util.Locale

internal object AppUpdateNotifier {
    const val CHANNEL_ID = "splate_app_updates"
    const val NOTIFICATION_ID = 4102
    const val EXTRA_OPEN_UPDATE = "OPEN_UPDATE"
    private const val PREFS_NAME = "app_update_notifications"
    private const val KEY_LAST_NOTIFIED_VERSION = "last_notified_version"

    fun cancel(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    internal fun shouldNotifyVersion(lastNotifiedVersion: String?, candidateVersion: String): Boolean {
        val normalized = candidateVersion.trim().removePrefix("v")
        if (normalized.isEmpty()) return false
        val previous = lastNotifiedVersion?.trim()?.removePrefix("v")
        return previous != normalized
    }

    fun notifyIfNew(
        context: Context,
        info: UpdateInfo,
        stealthNotification: Boolean = false
    ): Boolean {
        if (stealthNotification) {
            cancel(context)
            return false
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_VERSION, null)
        if (!shouldNotifyVersion(lastNotified, info.version)) return false

        if (!canPostNotifications(context)) return false

        ensureChannel(context)
        val russian = isRussianLocale(context)
        val disguise = AppDisguiseManager.current(context)
        val appName = disguise.notificationAppName(russian)
        val title = if (russian) {
            "Доступно обновление $appName v${info.version}"
        } else {
            "$appName v${info.version} is available"
        }
        val body = info.changelog
            .lineSequence()
            .map { it.trim().removePrefix("#").removePrefix("-").removePrefix("*").trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(140)
            ?: if (russian) {
                "Откройте приложение, чтобы скачать и установить новую версию."
            } else {
                "Open the app to download and install the new version."
            }

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATE, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(disguise.effectiveNotificationIconRes(stealth = false))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
        if (disguise.isDisguised) {
            builder.extras.putString("android.substName", appName)
        }
        val notification = builder.build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            prefs.edit()
                .putString(KEY_LAST_NOTIFIED_VERSION, info.version.trim().removePrefix("v"))
                .apply()
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val russian = isRussianLocale(context)
        val channel = NotificationChannel(
            CHANNEL_ID,
            if (russian) "Обновления приложения" else "App updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = if (russian) {
                "Уведомления о выходе новых версий SplateVPN"
            } else {
                "Notifications when a new version of SplateVPN is released"
            }
        }
        manager.createNotificationChannel(channel)
    }

    private fun isRussianLocale(context: Context): Boolean {
        val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        } ?: Locale.getDefault()
        return locale.language.equals("ru", ignoreCase = true)
    }
}
