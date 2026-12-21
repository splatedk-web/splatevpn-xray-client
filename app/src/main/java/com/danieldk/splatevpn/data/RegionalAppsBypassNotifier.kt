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
import com.danieldk.splatevpn.ui.theme.appLocale
import java.util.Locale

internal data class RegionalBypassCopy(
    val title: String,
    val body: String,
    val addAction: String,
    val neverAction: String,
    val addedToast: String
)

internal object RegionalAppsBypassNotifier {
    const val CHANNEL_ID = "splate_regional_apps"
    const val NOTIFICATION_ID = 4105
    const val ACTION_ADD_REGIONAL_BYPASS = "com.danieldk.splatevpn.ACTION_ADD_REGIONAL_BYPASS"
    const val ACTION_DISMISS_FOREVER = "com.danieldk.splatevpn.ACTION_DISMISS_REGIONAL_BYPASS_FOREVER"

    @Volatile
    private var lastNotifiedSignature: String? = null

    fun findUnexcludedRegionalPackages(
        region: RoutingRegion,
        installedPackages: Iterable<String>,
        selection: AppRoutingSelection
    ): Set<String> {
        if (region == RoutingRegion.INTERNATIONAL) return emptySet()
        val matched = RussianAppsPreset.matchPackagesForRegion(installedPackages, region)
        if (matched.isEmpty()) return emptySet()
        return when (selection.mode) {
            AppRoutingMode.ALL -> matched
            AppRoutingMode.EXCLUDE -> matched - selection.excluded
            AppRoutingMode.INCLUDE -> matched.intersect(selection.included)
        }
    }

    fun buildSelectionWithRegionalBypass(
        selection: AppRoutingSelection,
        regionalPackages: Set<String>
    ): AppRoutingSelection {
        if (regionalPackages.isEmpty()) return selection
        return when (selection.mode) {
            AppRoutingMode.ALL, AppRoutingMode.EXCLUDE -> selection.copy(
                mode = AppRoutingMode.EXCLUDE,
                excluded = selection.excluded + regionalPackages
            )
            AppRoutingMode.INCLUDE -> {
                val remainingIncluded = selection.included - regionalPackages
                if (remainingIncluded.isNotEmpty()) {
                    selection.copy(
                        mode = AppRoutingMode.INCLUDE,
                        included = remainingIncluded
                    )
                } else {
                    selection.copy(
                        mode = AppRoutingMode.EXCLUDE,
                        excluded = selection.excluded + regionalPackages
                    )
                }
            }
        }
    }

    fun installedPackageNames(context: Context): List<String> = runCatching {
        val pm = context.packageManager
        val flags = 0
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(flags)
        }
        apps.mapNotNull { info -> info.packageName?.takeIf { it != context.packageName } }
    }.getOrDefault(emptyList())

    fun notifyIfNeeded(
        context: Context,
        settingsManager: SettingsManager,
        installedPackages: Iterable<String> = installedPackageNames(context),
        force: Boolean = false
    ): Boolean {
        if (settingsManager.needsOnboarding.value || settingsManager.getNotificationPreferences().stealthNotification) {
            cancel(context)
            return false
        }
        if (settingsManager.isRegionalAppBypassPromptDismissed()) {
            cancel(context)
            return false
        }
        val region = RoutingRegion.fromId(settingsManager.getRoutingRegion())
        val selection = settingsManager.appRouting.value
        val missing = findUnexcludedRegionalPackages(region, installedPackages, selection)
        if (missing.isEmpty()) {
            lastNotifiedSignature = null
            cancel(context)
            return false
        }
        val signature = "${region.id}:${selection.mode.name}:${missing.size}"
        if (!force && lastNotifiedSignature == signature) return false
        if (!canPostNotifications(context)) return false

        val locale = appLocale(settingsManager.getAppLanguage(), Locale.getDefault())
        ensureChannel(context, locale)
        val copy = copyFor(region, missing.size, locale)

        val openAppsIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("OPEN_TAB", "apps")
        }
        val contentPending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            openAppsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val addIntent = Intent(context, RegionalAppsActionReceiver::class.java).apply {
            action = ACTION_ADD_REGIONAL_BYPASS
        }
        val addPending = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID + 1,
            addIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissIntent = Intent(context, RegionalAppsActionReceiver::class.java).apply {
            action = ACTION_DISMISS_FOREVER
        }
        val dismissPending = PendingIntent.getBroadcast(
            context,
            NOTIFICATION_ID + 2,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disguise = AppDisguiseManager.current(context)
        val russian = locale.language.equals("ru", ignoreCase = true)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(disguise.effectiveNotificationIconRes(stealth = false))
            .setContentTitle(copy.title)
            .setContentText(copy.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(contentPending)
            .addAction(android.R.drawable.ic_input_add, copy.addAction, addPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, copy.neverAction, dismissPending)
        if (disguise.isDisguised) {
            builder.extras.putString("android.substName", disguise.notificationAppName(russian))
        }
        val notification = builder.build()

        return try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            lastNotifiedSignature = signature
            true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    fun syncDismissedOrEmpty(context: Context, settingsManager: SettingsManager) {
        if (settingsManager.isRegionalAppBypassPromptDismissed() ||
            RoutingRegion.fromId(settingsManager.getRoutingRegion()) == RoutingRegion.INTERNATIONAL
        ) {
            lastNotifiedSignature = null
            cancel(context)
        }
    }

    fun resetSessionThrottle() {
        lastNotifiedSignature = null
    }

    fun cancel(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    fun copyFor(region: RoutingRegion, missingCount: Int, locale: Locale): RegionalBypassCopy {
        val lang = locale.language.lowercase(Locale.ROOT)
        return when (lang) {
            "ru" -> when (region) {
                RoutingRegion.RUSSIA -> RegionalBypassCopy(
                    title = "Добавьте РФ-приложения в исключения",
                    body = "Найдено приложений ($missingCount): банки, Госуслуги, маркетплейсы. Для безопасности добавьте их в обход VPN.",
                    addAction = "Добавить",
                    neverAction = "Больше не показывать",
                    addedToast = "В исключения добавлено приложений: $missingCount"
                )
                RoutingRegion.CHINA -> RegionalBypassCopy(
                    title = "Добавьте приложения Китая в исключения",
                    body = "Найдено местных приложений ($missingCount): WeChat, Alipay, банки и др. Для безопасности добавьте их в обход VPN.",
                    addAction = "Добавить",
                    neverAction = "Больше не показывать",
                    addedToast = "В исключения добавлено приложений: $missingCount"
                )
                RoutingRegion.IRAN -> RegionalBypassCopy(
                    title = "Добавьте приложения Ирана в исключения",
                    body = "Найдено местных приложений ($missingCount): Snapp, банки и др. Для безопасности добавьте их в обход VPN.",
                    addAction = "Добавить",
                    neverAction = "Больше не показывать",
                    addedToast = "В исключения добавлено приложений: $missingCount"
                )
                RoutingRegion.INTERNATIONAL -> RegionalBypassCopy("", "", "Добавить", "Больше не показывать", "")
            }
            "zh" -> when (region) {
                RoutingRegion.RUSSIA -> RegionalBypassCopy(
                    title = "将俄罗斯应用加入分流绕过",
                    body = "检测到 $missingCount 个本地应用（银行、政务等）。为安全起见，建议将其加入 VPN 绕过名单。",
                    addAction = "添加",
                    neverAction = "不再显示",
                    addedToast = "已将 $missingCount 个应用加入绕过名单"
                )
                RoutingRegion.CHINA -> RegionalBypassCopy(
                    title = "将中国本地应用加入分流绕过",
                    body = "检测到 $missingCount 个本地应用（微信、支付宝、银行等）。为安全起见，建议将其加入 VPN 绕过名单。",
                    addAction = "添加",
                    neverAction = "不再显示",
                    addedToast = "已将 $missingCount 个应用加入绕过名单"
                )
                RoutingRegion.IRAN -> RegionalBypassCopy(
                    title = "将伊朗本地应用加入分流绕过",
                    body = "检测到 $missingCount 个本地应用。为安全起见，建议将其加入 VPN 绕过名单。",
                    addAction = "添加",
                    neverAction = "不再显示",
                    addedToast = "已将 $missingCount 个应用加入绕过名单"
                )
                RoutingRegion.INTERNATIONAL -> RegionalBypassCopy("", "", "添加", "不再显示", "")
            }
            "fa" -> when (region) {
                RoutingRegion.RUSSIA -> RegionalBypassCopy(
                    title = "افزودن برنامه‌های روسی به استثناها",
                    body = "$missingCount برنامه محلی شناسایی شد. برای امنیت بیشتر، آن‌ها را به دور زدن VPN اضافه کنید.",
                    addAction = "افزودن",
                    neverAction = "دیگر نشان نده",
                    addedToast = "$missingCount برنامه به استثناها اضافه شد"
                )
                RoutingRegion.CHINA -> RegionalBypassCopy(
                    title = "افزودن برنامه‌های چین به استثناها",
                    body = "$missingCount برنامه محلی شناسایی شد. برای امنیت بیشتر، آن‌ها را به دور زدن VPN اضافه کنید.",
                    addAction = "افزودن",
                    neverAction = "دیگر نشان نده",
                    addedToast = "$missingCount برنامه به استثناها اضافه شد"
                )
                RoutingRegion.IRAN -> RegionalBypassCopy(
                    title = "افزودن برنامه‌های ایران به استثناها",
                    body = "$missingCount برنامه محلی (بانک‌ها، اسنپ و غیره) شناسایی شد. برای امنیت بیشتر، آن‌ها را از VPN مستثنا کنید.",
                    addAction = "افزودن",
                    neverAction = "دیگر نشان نده",
                    addedToast = "$missingCount برنامه به استثناها اضافه شد"
                )
                RoutingRegion.INTERNATIONAL -> RegionalBypassCopy("", "", "افزودن", "دیگر نشان نده", "")
            }
            else -> when (region) {
                RoutingRegion.RUSSIA -> RegionalBypassCopy(
                    title = "Exclude Russian apps from VPN",
                    body = "Found $missingCount local apps (banking, Gosuslugi, marketplaces). Add them to exclusions for safety.",
                    addAction = "Add",
                    neverAction = "Never show again",
                    addedToast = "Excluded $missingCount local apps"
                )
                RoutingRegion.CHINA -> RegionalBypassCopy(
                    title = "Exclude Chinese apps from VPN",
                    body = "Found $missingCount local apps (WeChat, Alipay, banks). Add them to exclusions for safety.",
                    addAction = "Add",
                    neverAction = "Never show again",
                    addedToast = "Excluded $missingCount local apps"
                )
                RoutingRegion.IRAN -> RegionalBypassCopy(
                    title = "Exclude Iranian apps from VPN",
                    body = "Found $missingCount local apps (Snapp, banks). Add them to exclusions for safety.",
                    addAction = "Add",
                    neverAction = "Never show again",
                    addedToast = "Excluded $missingCount local apps"
                )
                RoutingRegion.INTERNATIONAL -> RegionalBypassCopy("", "", "Add", "Never show again", "")
            }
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

    private fun ensureChannel(context: Context, locale: Locale) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val lang = locale.language.lowercase(Locale.ROOT)
        val (name, desc) = when (lang) {
            "ru" -> "Рекомендации по исключениям" to "Подсказки добавить банковские и местные приложения в обход VPN"
            "zh" -> "本地应用绕过建议" to "提醒将银行及本地应用加入 VPN 绕过名单"
            "fa" -> "پیشنهاد استثنا کردن برنامه‌ها" to "یادآوری افزودن برنامه‌های محلی و بانکی به دور زدن VPN"
            else -> "App exclusion tips" to "Security tips to exclude banking and local apps from VPN"
        }
        val channel = NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = desc
        }
        manager.createNotificationChannel(channel)
    }
}
