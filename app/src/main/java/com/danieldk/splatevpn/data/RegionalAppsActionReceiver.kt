package com.danieldk.splatevpn.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.vpn.SplateVpnService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class RegionalAppsActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var settingsManager: SettingsManager

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        when (action) {
            RegionalAppsBypassNotifier.ACTION_DISMISS_FOREVER -> {
                settingsManager.setRegionalAppBypassPromptDismissed(true)
                RegionalAppsBypassNotifier.resetSessionThrottle()
                RegionalAppsBypassNotifier.cancel(appContext)
            }

            RegionalAppsBypassNotifier.ACTION_ADD_REGIONAL_BYPASS -> {
                val pending = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        val region = RoutingRegion.fromId(settingsManager.getRoutingRegion())
                        val installed = RegionalAppsBypassNotifier.installedPackageNames(appContext)
                        val currentSelection = settingsManager.appRouting.value
                        val missing = RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(
                            region = region,
                            installedPackages = installed,
                            selection = currentSelection
                        )
                        if (missing.isNotEmpty()) {
                            val updated = RegionalAppsBypassNotifier.buildSelectionWithRegionalBypass(
                                selection = currentSelection,
                                regionalPackages = missing
                            )
                            settingsManager.setAppRouting(updated)
                            if (SplateVpnService.isServiceActive) {
                                val reloadIntent = Intent(appContext, SplateVpnService::class.java).apply {
                                    this.action = "RELOAD"
                                }
                                runCatching { ContextCompat.startForegroundService(appContext, reloadIntent) }
                            }
                            val locale = appLocale(settingsManager.getAppLanguage(), Locale.getDefault())
                            val toastText = RegionalAppsBypassNotifier.copyFor(region, missing.size, locale).addedToast
                            if (toastText.isNotBlank()) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(appContext, toastText, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        RegionalAppsBypassNotifier.resetSessionThrottle()
                        RegionalAppsBypassNotifier.cancel(appContext)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
