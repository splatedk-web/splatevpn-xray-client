package com.danieldk.splatevpn

import android.app.Application
import android.util.Log
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.data.SubscriptionUpdateWorker
import com.danieldk.splatevpn.data.SubscriptionAlerts
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import com.danieldk.splatevpn.vpn.VpnNotificationController
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@HiltAndroidApp
class SplateApplication : Application() {

    @Inject lateinit var settingsManagerLazy: dagger.Lazy<SettingsManager>
    @Inject lateinit var anonymousReportsLazy: dagger.Lazy<com.danieldk.splatevpn.data.AnonymousReportStore>
    @Inject lateinit var cloudBackupsLazy: dagger.Lazy<com.danieldk.splatevpn.data.CloudBackupManager>
    @Inject lateinit var backupManager: dagger.Lazy<com.danieldk.splatevpn.data.BackupManager>
    @Inject lateinit var subscriptions: dagger.Lazy<com.danieldk.splatevpn.data.SubscriptionDao>
    @Inject lateinit var appLogManager: dagger.Lazy<AppLogManager>

    val settingsManager: SettingsManager get() = settingsManagerLazy.get()

    override fun onCreate() {
        super.onCreate()
        if (android.os.Build.VERSION.SDK_INT >= 28 && getProcessName().endsWith(":ai_dns_verifier")) return
        if (android.os.Build.VERSION.SDK_INT < 28) {
            val manager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            if (manager.runningAppProcesses?.any { it.pid == android.os.Process.myPid() && it.processName.endsWith(":ai_dns_verifier") } == true) return
        }
        com.danieldk.splatevpn.data.AppPerformance.processCreated()
        val settings = settingsManagerLazy.get()
        if (IgareckRuntime.isSupported) {
            val resolveAntiDpiChannel = {
                val systemLocale = resources.configuration.locales[0] ?: Locale.getDefault()
                val locale = appLocale(settings.getAppLanguage(), systemLocale)
                val localized = localizedResources(this, locale)
                if (settings.getNotificationPreferences().stealthNotification) {
                    VpnNotificationController.createStealthChannel(this, localized)
                } else {
                    VpnNotificationController.createStatusChannel(this, localized)
                }
            }
            IgareckRuntime.setProxyNotificationChannel(this, resolveAntiDpiChannel)
            runCatching {
                IgareckRuntime.setNotificationStyleProvider(this) {
                    val channelId = resolveAntiDpiChannel()
                    com.danieldk.splatevpn.data.AppDisguiseManager.buildIgareckNotificationStyle(
                        context = this,
                        settingsManager = settings,
                        channelId = channelId
                    )
                }
            }.onFailure { Log.w("IgareckAntiDPI", "Unable to set up Anti-DPI stealth notification style", it) }
            runCatching {
                IgareckRuntime.setForegroundCoordinator(
                    context = this,
                    recorder = { owner, id ->
                        com.danieldk.splatevpn.vpn.ForegroundNotificationCoordinator.markActive(owner, id)
                    },
                    releaser = { owner ->
                        com.danieldk.splatevpn.vpn.ForegroundNotificationCoordinator.release(owner)
                    },
                    otherOwnerChecker = { owner, id ->
                        com.danieldk.splatevpn.vpn.ForegroundNotificationCoordinator.hasOtherOwnerOn(owner, id)
                    }
                )
            }.onFailure { Log.w("IgareckAntiDPI", "Unable to set up Anti-DPI foreground coordinator", it) }
            runCatching {
                IgareckRuntime.setDiagnosticListener(this) { tag, detail ->
                    appLogManager.get().w(tag, detail)
                }
            }.onFailure { Log.w("IgareckAntiDPI", "Unable to set up Anti-DPI diagnostics", it) }
        }
        com.danieldk.splatevpn.data.AppUpgradeManager.runIfNeeded(this)
        if (com.danieldk.splatevpn.data.BackupImportJournal.exists(this)) {
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                backupManager.get().recoverInterruptedImport()
            }
        }
        if (IgareckRuntime.isAdbNfqwsSupported) {
            com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                settings.chainProxyConfig.collect { config ->
                    runCatching { IgareckRuntime.syncWifiRestore(this@SplateApplication, config) }
                        .onFailure { Log.w("IgareckAntiDPI", "Cannot update Wi-Fi recovery", it) }
                }
            }
        }
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {
                if (activity is MainActivity) {
                    com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val all = subscriptions.get().getAllSubscriptionsSync()
                        runCatching { SubscriptionAlerts.checkSubscriptions(this@SplateApplication, settings, all) }
                        val interval = settings.getAutoUpdateInterval()
                        val now = System.currentTimeMillis()
                        if (com.danieldk.splatevpn.data.SubscriptionUpdatePolicy.canRun(
                                interval, settings.needsOnboarding.value, settings.canUseNetworkSettings()
                            ) && com.danieldk.splatevpn.data.subscriptionsToUpdate(all, manual = false)
                                .any { com.danieldk.splatevpn.data.SubscriptionUpdatePolicy.isDue(it, interval, now) }
                        ) {
                            SubscriptionUpdateWorker.enqueueCatchUp(this@SplateApplication, interval)
                        }
                    }
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = com.danieldk.splatevpn.data.AppPerformance.started()
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = com.danieldk.splatevpn.data.AppPerformance.stopped()
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
        val previousUncaught = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { appLogManager.get().recordCrashSync(thread.name, error) }
            if (previousUncaught != null) previousUncaught.uncaughtException(thread, error)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        anonymousReportsLazy.get().installCrashHandler()
        // Defer non-critical background schedulers & ShortcutManager IPC off the cold-start Main thread.
        com.danieldk.splatevpn.di.SharedNetworkPools.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (IgareckRuntime.isSupported) {
                runCatching { IgareckRuntime.reattach(this@SplateApplication) }
            }
            runCatching { SubscriptionAlerts.schedule(this@SplateApplication) }
            launch {
                subscriptions.get().getAllSubscriptions().collect { all ->
                    runCatching { SubscriptionAlerts.checkSubscriptions(this@SplateApplication, settings, all) }
                        .onFailure { Log.w("SubscriptionAlerts", "Could not check subscription limits", it) }
                }
            }
            runCatching { SubscriptionUpdateWorker.schedule(this@SplateApplication, settings.getAutoUpdateInterval()) }
            runCatching { cloudBackupsLazy.get().start() }
            runCatching { com.danieldk.splatevpn.data.AdFilterUpdateWorker.schedule(this@SplateApplication) }
            runCatching { com.danieldk.splatevpn.data.GeoDataUpdateWorker.schedule(this@SplateApplication) }
            runCatching { com.danieldk.splatevpn.data.AppUpdateCheckWorker.schedule(this@SplateApplication) }
            runCatching { InternalActivityEntry.publishDynamicShortcuts(this@SplateApplication) }
        }
    }
}
