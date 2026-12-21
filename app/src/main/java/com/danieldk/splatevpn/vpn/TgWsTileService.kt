package com.danieldk.splatevpn.vpn

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import com.danieldk.splatevpn.data.AppDisguiseManager
import com.danieldk.splatevpn.data.SettingsManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.N)
@AndroidEntryPoint
class TgWsTileService : TileService() {

    @Inject
    lateinit var engine: TgWsProxyEngine

    @Inject
    lateinit var settingsManager: SettingsManager

    private val serviceScope = CoroutineScope(
        Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                android.util.Log.w("TgWsTileService", "Unhandled tile coroutine failure", throwable)
            }
        }
    )
    private var statusJob: Job? = null

    companion object {
        fun requestUpdate(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    requestListeningState(
                        context.applicationContext,
                        ComponentName(context.applicationContext, TgWsTileService::class.java)
                    )
                }
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTile(engine.state.value)
        statusJob?.cancel()
        statusJob = serviceScope.launch {
            engine.state.collect { state ->
                updateTile(state)
            }
        }
    }

    override fun onStopListening() {
        super.onStopListening()
        statusJob?.cancel()
        statusJob = null
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { toggleProxy() }
        } else {
            toggleProxy()
        }
    }

    private fun toggleProxy() {
        val current = engine.state.value
        if (current.running) {
            TgWsProxyService.stop(this)
        } else {
            TgWsProxyService.start(
                context = this,
                port = current.port,
                mode = current.transportMode,
                customWsUrl = current.customWsUrl
            )
        }
        updateTile(engine.state.value)
    }

    private fun updateTile(state: TgWsState) {
        val tile = qsTile ?: return
        val disguise = AppDisguiseManager.current(this)
        val stealth = settingsManager.getNotificationPreferences().stealthNotification
        val hideDetails = disguise.isDisguised || stealth
        val isRussian = AppDisguiseManager.isRussian(this, settingsManager.getAppLanguage())

        tile.label = disguise.tileLabel(russian = isRussian, defaultLabel = "TGWS Proxy", stealth = stealth)
        tile.icon = Icon.createWithResource(this, disguise.tileIconRes(stealth = stealth))
        tile.state = if (state.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (hideDetails) {
                if (state.running) (if (isRussian) "Вкл" else "On") else (if (isRussian) "Выкл" else "Off")
            } else {
                when {
                    state.running -> "${state.transportMode.titleRu} :${state.port}"
                    !state.lastError.isNullOrBlank() -> if (isRussian) "Ошибка" else "Error"
                    else -> if (isRussian) "Выкл" else "Off"
                }
            }
        }
        tile.updateTile()
    }
}
