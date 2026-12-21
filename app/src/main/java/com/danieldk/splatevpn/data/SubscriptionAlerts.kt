package com.danieldk.splatevpn.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import dagger.hilt.android.EntryPointAccessors
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

internal data class SubscriptionThresholds(val expiry: Int, val quota: Int)

internal fun subscriptionThresholds(sub: SubscriptionEntity, now: Long): SubscriptionThresholds {
    val expiry = when {
        sub.expireTimestamp <= 0 -> 0
        sub.expireTimestamp <= now -> 2
        sub.expireTimestamp - now <= 3 * 86400 -> 1
        else -> 0
    }
    val total = sub.totalBytes
    val uploaded = sub.uploadBytes.coerceAtLeast(0)
    val downloaded = sub.downloadBytes.coerceAtLeast(0)
    fun reached(percent: Int): Boolean {
        val limit = total / 100 * percent + (total % 100 * percent + 99) / 100
        return uploaded >= limit - downloaded
    }
    val quota = when {
        total <= 0 || expiry == 2 -> 0
        reached(95) -> 95
        reached(80) -> 80
        else -> 0
    }
    return SubscriptionThresholds(expiry, quota)
}

class SubscriptionAlerts(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, SubscriptionUpdateWorker.WorkerDependencies::class.java)
        checkSubscriptions(applicationContext, deps.settingsManager(), deps.serverRepository().allSubscriptions.first())
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "subscription_alerts"

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(CHANNEL, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SubscriptionAlerts>(6, TimeUnit.HOURS).build())
        }

        @Synchronized
        fun cancelAll(context: Context) {
            val prefs = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
            val notifications = context.getSystemService(NotificationManager::class.java) ?: return
            for (key in prefs.all.keys) {
                runCatching { notifications.cancel(key, 1) }
            }
        }

        @Synchronized
        fun checkSubscriptions(context: Context, settings: SettingsManager, subscriptions: List<SubscriptionEntity>) {
            if (settings.getNotificationPreferences().stealthNotification) {
                cancelAll(context)
                return
            }
            val prefs = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)
            val notifications = context.getSystemService(NotificationManager::class.java) ?: return
            val resources = localizedResources(context, appLocale(settings.getAppLanguage(), Locale.getDefault()))
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, resources.getString(R.string.subscription_alerts),
                NotificationManager.IMPORTANCE_DEFAULT))
            val allowed = notifications.areNotificationsEnabled() &&
                notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val now = System.currentTimeMillis() / 1000
            val edit = prefs.edit()
            val keys = mutableSetOf<String>()
            for (sub in subscriptions.filter { it.enabled }) {
                val state = subscriptionThresholds(sub, now)
                fun deliver(kind: String, marker: String?, message: String) {
                    val key = kind + ":" + sub.id
                    keys += key
                    val previous = prefs.getString(key, null)
                    if (previous == marker) return
                    if (marker == null) {
                        notifications.cancel(key, 1)
                        edit.remove(key)
                        return
                    }
                    if (!allowed) return
                    val title = sub.name.trim().takeIf { it.isNotBlank() && "://" !in it && it != sub.url }
                        ?.take(80) ?: resources.getString(R.string.subscription_alerts)
                    val disguise = AppDisguiseManager.current(context)
                    val isRussian = resources.configuration.locales[0]?.language.equals("ru", ignoreCase = true)
                    val alertBuilder = NotificationCompat.Builder(context, CHANNEL)
                        .setSmallIcon(disguise.effectiveNotificationIconRes(stealth = false))
                        .setContentTitle(title).setContentText(message)
                        .setContentIntent(open).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    if (disguise.isDisguised) {
                        alertBuilder.extras.putString("android.substName", disguise.notificationAppName(isRussian))
                    }
                    val alert = alertBuilder.build()
                    try {
                        notifications.notify(key, 1, alert)
                        edit.putString(key, marker)
                    } catch (_: SecurityException) { /* Permission changed during delivery. */ }
                }
                deliver("expiry", if (state.expiry == 0) null else sub.expireTimestamp.toString() + ":" + state.expiry,
                    resources.getString(if (state.expiry == 2) R.string.subscription_over else R.string.subscription_soon))
                deliver("quota", if (state.quota == 0) null else sub.totalBytes.toString() + ":" + state.quota,
                    resources.getString(R.string.subscription_percent, state.quota))
            }
            for (stale in prefs.all.keys - keys) {
                notifications.cancel(stale, 1)
                edit.remove(stale)
            }
            edit.apply()
        }
    }
}
