package com.danieldk.splatevpn.vpn

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.AppDisguiseManager
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.N)
@AndroidEntryPoint
class SplateTileService : TileService() {

    @Inject
    lateinit var vpnStatusManager: VpnStatusManager

    @Inject
    lateinit var settingsManager: SettingsManager

    private val serviceScope = CoroutineScope(
        Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                android.util.Log.w("SplateTileService", "Unhandled tile coroutine failure", throwable)
            }
        }
    )
    private var statusJob: Job? = null

    companion object {
        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestListeningState(
                        context.applicationContext,
                        ComponentName(context.applicationContext, SplateTileService::class.java)
                    )
                } catch (e: Exception) {
                    // ignore if QS tile is not bound or system error
                }
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState(vpnStatusManager.state.value)
        statusJob?.cancel()
        statusJob = serviceScope.launch {
            vpnStatusManager.state.collect { state ->
                updateTileState(state)
            }
        }
    }

    override fun onStopListening() {
        super.onStopListening()
        statusJob?.cancel()
        statusJob = null
    }

    private fun tileStrings(): android.content.res.Resources {
        val locale = appLocale(settingsManager.getAppLanguage(), resources.configuration.locales[0])
        return localizedResources(this, locale)
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    private fun handleTileClick() {
        val currentState = vpnStatusManager.state.value
        val isConnectedOrConnecting = currentState == VpnState.CONNECTED ||
                currentState == VpnState.SELECTING_SERVER ||
                currentState == VpnState.STARTING_CORE ||
                currentState == VpnState.CONNECTING ||
                currentState == VpnState.HEALTH_CHECKING ||
                currentState == VpnState.RECONNECTING
        val res = tileStrings()
        val disguise = AppDisguiseManager.current(this)
        val stealth = settingsManager.getNotificationPreferences().stealthNotification
        val hideDetails = disguise.isDisguised || stealth
        val isRussian = res.configuration.locales[0]?.language.equals("ru", ignoreCase = true)

        if (isConnectedOrConnecting) {
            // Мгновенная визуальная обратная связь в шторке
            val tile = qsTile
            if (tile != null) {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = if (hideDetails) {
                        if (isRussian) "Выкл" else "Off"
                    } else {
                        res.getString(R.string.widget_disconnecting)
                    }
                }
                tile.updateTile()
            }
            val stopIntent = Intent(this, SplateVpnService::class.java).apply {
                action = "STOP"
            }
            try {
                startService(stopIntent)
            } catch (error: IllegalStateException) {
                android.util.Log.w("SplateTileService", "Stop service skipped while app in background", error)
            }
        } else {
            val vpnPrepareIntent = VpnService.prepare(this)
            if (vpnPrepareIntent != null) {
                // Требуется подтверждение разрешения VPN диалогом системы
                val appIntent = com.danieldk.splatevpn.InternalActivityEntry.intent(this).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("AUTO_CONNECT", true)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pendingIntent = PendingIntent.getActivity(
                        this, 0, appIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pendingIntent)
                } else {
                    @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                    startActivityAndCollapse(appIntent)
                }
            } else {
                // Разрешение уже есть — мгновенно стартуем VPN
                val tile = qsTile
                if (tile != null) {
                    tile.state = Tile.STATE_ACTIVE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        tile.subtitle = if (hideDetails) {
                            if (isRussian) "Вкл" else "On"
                        } else {
                            res.getString(R.string.widget_connecting)
                        }
                    }
                    tile.updateTile()
                }
                val startIntent = Intent(this, SplateVpnService::class.java).apply {
                    action = "START"
                }
                try {
                    ContextCompat.startForegroundService(this, startIntent)
                } catch (error: IllegalStateException) {
                    android.util.Log.w("SplateTileService", "Background foreground service start blocked", error)
                }
            }
        }
    }

    private fun updateTileState(state: VpnState) {
        val tile = qsTile ?: return
        val res = tileStrings()
        val disguise = AppDisguiseManager.current(this)
        val stealth = settingsManager.getNotificationPreferences().stealthNotification
        val hideDetails = disguise.isDisguised || stealth
        val isRussian = res.configuration.locales[0]?.language.equals("ru", ignoreCase = true)
        val isActiveState = state == VpnState.CONNECTED ||
            state == VpnState.SELECTING_SERVER ||
            state == VpnState.STARTING_CORE ||
            state == VpnState.CONNECTING ||
            state == VpnState.HEALTH_CHECKING ||
            state == VpnState.RECONNECTING

        tile.state = if (isActiveState) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE

        tile.label = disguise.tileLabel(russian = isRussian, defaultLabel = "SplateVPN", stealth = stealth)
        tile.icon = Icon.createWithResource(this, disguise.tileIconRes(stealth = stealth))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (hideDetails) {
                if (isActiveState) (if (isRussian) "Вкл" else "On") else (if (isRussian) "Выкл" else "Off")
            } else {
                when (state) {
                    VpnState.CONNECTED -> {
                        val serverName = if (vpnStatusManager.connectedServerId == "splate-tor") "Tor" else settingsManager.getSelectedServerName()
                        if (serverName.isNotBlank()) serverName else res.getString(R.string.widget_connected)
                    }
                    VpnState.SELECTING_SERVER, VpnState.STARTING_CORE, VpnState.CONNECTING, VpnState.HEALTH_CHECKING, VpnState.RECONNECTING -> res.getString(R.string.widget_connecting)
                    VpnState.FAILED -> res.getString(R.string.widget_failed)
                    else -> res.getString(R.string.widget_disconnected)
                }
            }
        }

        tile.updateTile()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
