package com.danieldk.splatevpn.data

import android.content.res.Resources
import com.danieldk.splatevpn.R

/** Translate service-owned messages at display time, including after an in-session language change. */
internal object ConnectionStatusText {
    fun localize(message: String?, resources: Resources): String? {
        val id = when (message) {
            "Сервера не найдены. Поиск…", "No servers found. Searching…" -> R.string.connection_searching
            "Ожидание сети. Поиск серверов…", "Waiting for network. Searching for servers…" -> R.string.connection_waiting_network
            "Xray core failed to start" -> R.string.connection_core_failed
            "TUN interface creation failed", "TUN interface creation failed during reload" -> R.string.connection_tun_failed
            "Connection timed out" -> R.string.connection_timeout
            "Tor reconnect limit reached" -> R.string.connection_tor_limit
            "Tor configuration changed" -> R.string.connection_tor_changed
            "Tor reconnect failed" -> R.string.connection_tor_failed
            "Tor connection through the selected VPN server timed out" -> R.string.connection_vpn_tor_timeout
            IGARECK_STARTING -> R.string.connection_igareck_starting
            IGARECK_TUNING -> R.string.connection_igareck_tuning
            IGARECK_SETUP_REQUIRED -> R.string.connection_igareck_setup
            IGARECK_ACTIVATION_PENDING -> R.string.connection_igareck_pending
            IGARECK_WIFI_REQUIRED -> R.string.connection_igareck_wifi_required
            IGARECK_DEBUGGING_OFF -> R.string.connection_igareck_debugging_off
            IGARECK_START_FAILED -> R.string.connection_igareck_failed
            else -> return message
        }
        return resources.getString(id)
    }
}
