package com.danieldk.splatevpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.AppDisguiseManager
import com.danieldk.splatevpn.data.SettingsManager
import com.danieldk.splatevpn.ui.theme.appLocale
import com.danieldk.splatevpn.ui.theme.localizedResources
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class TgWsProxyService : Service() {
    @Inject lateinit var engine: TgWsProxyEngine
    @Inject lateinit var settingsManager: SettingsManager

    private var activePort: Int = TgWsProxyEngine.DEFAULT_PORT
    private var activeMode: TgWsTransportMode = TgWsTransportMode.DIRECT
    private var activeNotificationId: Int = NOTIFICATION_ID

    private fun resolveNotificationId(): Int =
        if (settingsManager.getNotificationPreferences().stealthNotification) {
            ForegroundNotificationCoordinator.SHARED_STEALTH_NOTIFICATION_ID
        } else {
            NOTIFICATION_ID
        }

    private fun promoteForeground(port: Int, mode: TgWsTransportMode) {
        val targetId = resolveNotificationId()
        val previousId = activeNotificationId
        val notification = buildNotification(port, mode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(targetId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(targetId, notification)
        }
        activeNotificationId = targetId
        ForegroundNotificationCoordinator.markActive(ForegroundNotificationCoordinator.OWNER_TGWS, targetId)
        if (previousId != targetId &&
            !ForegroundNotificationCoordinator.hasOtherOwnerOn(ForegroundNotificationCoordinator.OWNER_TGWS, previousId)
        ) {
            getSystemService(NotificationManager::class.java)?.cancel(previousId)
        }
    }

    private fun stopForegroundCoordinated() {
        val flag = ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_TGWS)
        stopForeground(flag)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                isServiceRunning = false
                engine.stop()
                TgWsTileService.requestUpdate(this)
                stopForegroundCoordinated()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOTIFICATION -> {
                if (!isServiceRunning || !engine.state.value.running) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                runCatching {
                    promoteForeground(activePort, activeMode)
                }.onFailure {
                    val targetId = resolveNotificationId()
                    getSystemService(NotificationManager::class.java)?.notify(targetId, buildNotification(activePort, activeMode))
                }
                return START_STICKY
            }
            else -> {
                val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                // A sticky restart must never silently change a removed transport to direct access.
                val modeId = if (intent == null) prefs.getString(EXTRA_MODE, null) else intent.getStringExtra(EXTRA_MODE)
                val mode = TgWsTransportMode.fromId(modeId) ?: run {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val port = intent?.getIntExtra(EXTRA_PORT, TgWsProxyEngine.DEFAULT_PORT)
                    ?: prefs.getInt(EXTRA_PORT, TgWsProxyEngine.DEFAULT_PORT)
                val customUrl = if (intent == null) prefs.getString(EXTRA_CUSTOM_WS_URL, "").orEmpty()
                    else intent.getStringExtra(EXTRA_CUSTOM_WS_URL).orEmpty()
                if (intent != null) {
                    prefs.edit()
                        .putInt(EXTRA_PORT, port)
                        .putString(EXTRA_MODE, mode.id)
                        .putString(EXTRA_CUSTOM_WS_URL, customUrl)
                        .apply()
                }
                activePort = port
                activeMode = mode
                createChannel()
                promoteForeground(port, mode)
                if (!engine.start(port, mode, customUrl)) {
                    isServiceRunning = false
                    TgWsTileService.requestUpdate(this)
                    stopForegroundCoordinated()
                    stopSelf()
                    return START_NOT_STICKY
                }
                isServiceRunning = true
                TgWsTileService.requestUpdate(this)
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_TGWS)
        engine.stop()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Telegram WS Proxy (tgws)",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(port: Int, mode: TgWsTransportMode): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 20,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 21,
            Intent(this, TgWsProxyService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prefs = settingsManager.getNotificationPreferences()
        val disguise = AppDisguiseManager.current(this)
        val systemLocale = resources.configuration.locales[0] ?: Locale.getDefault()
        val locale = appLocale(settingsManager.getAppLanguage(), systemLocale)
        val localized = localizedResources(this, locale)
        val isRussian = locale.language.equals("ru", ignoreCase = true)

        if (prefs.stealthNotification) {
            val stealthChannel = VpnNotificationController.createStealthChannel(this, localized)
            val title = disguise.stealthNotificationTitle(isRussian)
            val builder = NotificationCompat.Builder(this, stealthChannel)
                .setContentTitle(title)
                .setSmallIcon(R.drawable.ic_stealth_notification)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setLocalOnly(true)
                .setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            return builder.build()
        }

        createChannel()
        if (disguise.isDisguised) {
            val title = if (isRussian) "Локальный прокси" else "Local proxy"
            val builder = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText("127.0.0.1:$port")
                .setSmallIcon(disguise.notificationIconRes)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(openIntent)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    if (isRussian) "Остановить" else "Stop",
                    stopIntent
                )
            return builder.build()
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Telegram WS Proxy (tgws)")
            .setContentText("SOCKS5 127.0.0.1:$port · ${mode.titleEn}")
            .setSmallIcon(R.drawable.ic_qs_vpn)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "com.danieldk.splatevpn.TGWS_START"
        const val ACTION_STOP = "com.danieldk.splatevpn.TGWS_STOP"
        const val ACTION_REFRESH_NOTIFICATION = "com.danieldk.splatevpn.TGWS_REFRESH_NOTIFICATION"
        const val EXTRA_PORT = "port"
        const val EXTRA_MODE = "mode"
        const val EXTRA_CUSTOM_WS_URL = "custom_ws_url"
        private const val PREFS_NAME = "splate_tgws_service"
        private const val CHANNEL_ID = "splate_tgws_channel"
        private const val NOTIFICATION_ID = 42

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        fun start(
            context: Context,
            port: Int = TgWsProxyEngine.DEFAULT_PORT,
            mode: TgWsTransportMode = TgWsTransportMode.DIRECT,
            customWsUrl: String = ""
        ) {
            val intent = Intent(context, TgWsProxyService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_MODE, mode.id)
                putExtra(EXTRA_CUSTOM_WS_URL, customWsUrl)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(Intent(context, TgWsProxyService::class.java).apply {
                    action = ACTION_STOP
                })
            }
        }

        fun refreshNotification(context: Context) {
            if (!isServiceRunning) return
            runCatching {
                context.startService(Intent(context, TgWsProxyService::class.java).apply {
                    action = ACTION_REFRESH_NOTIFICATION
                })
            }
        }
    }
}
