package com.danieldk.splatevpn.vpn

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.SettingsManager
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var settingsManager: SettingsManager

    @Inject
    lateinit var appLogManager: Lazy<AppLogManager>

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val log = appLogManager.get()
        val autoConnect = settingsManager.isAutoConnectOnBoot()
        val backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        log.i(
            "BootReceiver",
            "BOOT_COMPLETED; uptime_seconds=${SystemClock.elapsedRealtime() / 1_000}; " +
                "auto_connect_on_boot=$autoConnect; auto_connect_on_open=${settingsManager.isAutoConnectOnOpen()}; " +
                "background_restricted=$backgroundRestricted"
        )
        // A paired helper can be restored after unlock even if VPN auto-start is off.
        runCatching { IgareckRuntime.syncWifiRestore(context, settingsManager.getChainProxyConfig(), boot = true) }
            .onFailure { log.w("BootReceiver", "Anti-DPI Wi-Fi recovery unavailable: " + it.javaClass.simpleName) }
        if (com.danieldk.splatevpn.data.TvPreferences(context).state.value.appMonitorEnabled &&
            !TvAppMonitor.sync(context, true)
        ) log.w("BootReceiver", "TV app monitor needs permission or foreground launch")
        if (!autoConnect) return

        try {
            if (VpnService.prepare(context) != null) {
                log.w("BootReceiver", "VPN startup needs system VPN consent")
                return
            }
            val vpnIntent = Intent(context, SplateVpnService::class.java).setAction(SplateVpnService.ACTION_START_ON_BOOT)
            ContextCompat.startForegroundService(context, vpnIntent)
            log.i("BootReceiver", "VPN foreground service start requested")
        } catch (error: IllegalStateException) {
            log.w("BootReceiver", "Android did not allow background VPN startup: ${error.javaClass.simpleName}")
        } catch (error: SecurityException) {
            log.w("BootReceiver", "Android denied VPN startup: ${error.javaClass.simpleName}")
        }
    }
}
