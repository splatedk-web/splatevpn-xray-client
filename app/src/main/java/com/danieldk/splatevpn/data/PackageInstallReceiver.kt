package com.danieldk.splatevpn.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Dynamically registered receiver (required on Android 8+ / API 26+ where manifest-declared
 * ACTION_PACKAGE_ADDED receivers are not delivered) that detects newly installed regional apps
 * and prompts the user to add them to VPN bypass exclusions in 1 tap.
 */
class PackageInstallReceiver(
    private val settingsManager: SettingsManager
) : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_PACKAGE_ADDED) return
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
        val pkg = intent.data?.schemeSpecificPart?.trim().orEmpty()
        if (pkg.isBlank() || pkg == context.packageName) return

        val region = RoutingRegion.fromId(settingsManager.getRoutingRegion())
        if (region == RoutingRegion.INTERNATIONAL) return
        val matched = RussianAppsPreset.matchPackagesForRegion(listOf(pkg), region)
        if (matched.isNotEmpty()) {
            RegionalAppsBypassNotifier.notifyIfNeeded(context, settingsManager, force = true)
        }
    }
}
