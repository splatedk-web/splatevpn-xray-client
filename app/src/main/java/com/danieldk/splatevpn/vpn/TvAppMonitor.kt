package com.danieldk.splatevpn.vpn

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.TvPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class TvAppMonitor : Service() {
    @Inject lateinit var preferences: TvPreferences
    @Inject lateinit var status: VpnStatusManager
    @Inject lateinit var log: AppLogManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "tv_app_connect"
        val ru = resources.configuration.locales[0].language == "ru"
        val title = if (ru) "Автоподключение VPN" else "VPN auto-connect"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, title, NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, com.danieldk.splatevpn.MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(28461, Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle(title)
            .setContentText(if (ru) "Ожидание выбранных приложений" else "Watching for selected apps")
            .setContentIntent(open).setOngoing(true).build())
        if (worker?.isActive != true) worker = scope.launch {
            try {
                watch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.w("TvMonitor", "Monitor stopped: ${e.javaClass.simpleName}")
            }
            stopSelf()
        }
        return START_STICKY
    }

    private suspend fun watch() {
        val power = getSystemService(PowerManager::class.java)
        val gate = TvAppGate()
        var since = System.currentTimeMillis() - 5000
        var session: String? = null
        var nextPermissionCheck = 0L
        log.i("TvMonitor", "Watching for selected TV apps")
        while (currentCoroutineContext().isActive) {
            val settings = preferences.state.value
            if (!settings.appMonitorEnabled || settings.autoConnectAppPackages.isEmpty()) return
            if (SystemClock.elapsedRealtime() >= nextPermissionCheck) {
                if (!TvSystemHelpers.hasUsageStatsPermission(this) || VpnService.prepare(this) != null) {
                    log.w("TvMonitor", "Usage access or VPN consent missing")
                    return
                }
                nextPermissionCheck = SystemClock.elapsedRealtime() + 30000
            }
            val end = System.currentTimeMillis()
            if (power.isInteractive) {
                val app = TvSystemHelpers.detectForegroundPackage(this, since.coerceIn(end - 15000, end), end)
                val selected = app?.let { it in settings.autoConnectAppPackages }
                val idle = status.state.value in setOf(VpnState.DISCONNECTED, VpnState.FAILED) &&
                    !SplateVpnService.isServiceRunning
                when (gate.step(selected, idle, SystemClock.elapsedRealtime())) {
                    TvAppGate.Action.START -> {
                        val id = UUID.randomUUID().toString()
                        if (VpnService.prepare(this) != null) return
                        if (request(START, id)) session = id
                    }
                    TvAppGate.Action.EXIT -> {
                        if (settings.disconnectOnAppExit && !idle) session?.let { request(STOP, it) }
                        session = null
                    }
                    null -> Unit
                }
                since = end - 500
            }
            delay(if (power.isInteractive) 1500L else 15000L)
        }
    }

    private fun request(action: String, id: String): Boolean = runCatching {
        ContextCompat.startForegroundService(this, Intent(this, SplateVpnService::class.java)
            .setAction(action).putExtra(SESSION, id))
        true
    }.onFailure { log.w("TvMonitor", "VPN request denied: ${it.javaClass.simpleName}") }.getOrDefault(false)

    override fun onDestroy() {
        scope.cancel()
        log.i("TvMonitor", "TV app monitor stopped")
        super.onDestroy()
    }

    companion object {
        const val START = "TV_APP_START"
        const val STOP = "TV_APP_STOP"
        const val SESSION = "tv_session"

        fun sync(context: Context, enabled: Boolean): Boolean = runCatching {
            val intent = Intent(context, TvAppMonitor::class.java)
            if (!enabled) {
                context.stopService(intent)
                true
            } else {
                if (!TvSystemHelpers.hasUsageStatsPermission(context) || VpnService.prepare(context) != null) return false
                ContextCompat.startForegroundService(context, intent)
                true
            }
        }.getOrDefault(false)
    }
}
