package com.danieldk.splatevpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.danieldk.splatevpn.data.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tracks and probes the underlying physical network outside the VPN tunnel
 * so failover and stats logic can distinguish ISP loss from node failure.
 */
internal class VpnPhysicalNetworkProbe(
    private val context: Context,
    private val settingsManager: SettingsManager,
    private val scope: CoroutineScope,
    private val connectivityManagerProvider: () -> ConnectivityManager?,
    private val currentNetworkProvider: () -> Network?
) {
    private var physicalProbeJob: Job? = null
    @Volatile private var lastPhysicalProbeAlive: Boolean = true
    @Volatile private var lastPhysicalProbeAtMs: Long = 0L

    fun physicalNetworkKind(network: Network?): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val caps = network?.let(cm::getNetworkCapabilities) ?: return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> null
        }
    }

    fun networkCandidate(network: Network, caps: NetworkCapabilities, blocked: Boolean = false) =
        PhysicalNetworkCandidate(
            network,
            internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            unrestricted = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
            notVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            blocked = blocked,
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            suspended = Build.VERSION.SDK_INT >= 28 && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        )

    @Suppress("DEPRECATION")
    fun getPhysicalNetwork(): Network? {
        val cm = connectivityManagerProvider()
            ?: (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?: return null
        return try {
            val candidates = cm.allNetworks.mapNotNull { network ->
                cm.getNetworkCapabilities(network)?.let { networkCandidate(network, it) }
            }
            selectPhysicalNetwork(candidates, cm.activeNetwork)
        } catch (e: Exception) {
            Log.w("SplateVpn", "Error querying physical networks: ${e.message}")
            null
        }
    }

    /**
     * Проверяет, доступен ли физический интернет на самом устройстве (Wi-Fi или сотовая связь)
     * в обход VPN-туннеля. Это позволяет балансировщику строго отличать падение связи на телефоне
     * от гибели конкретного сервера VPN.
     */
    suspend fun awaitPhysicalNetworkSettled(maxWaitMs: Long = 1_200L) {
        val cm = connectivityManagerProvider()
            ?: context.getSystemService(ConnectivityManager::class.java)
            ?: return
        val deadline = SystemClock.elapsedRealtime() + maxWaitMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val net = currentNetworkProvider() ?: return
            val caps = cm.getNetworkCapabilities(net)
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) return
            delay(150L)
        }
    }

    /** A provider blocking Android's direct check endpoints must not prevent testing VPN servers. */
    fun canProbePhysicalNetwork(): Boolean =
        settingsManager.areChecksAllowed() && hasUsablePhysicalNetwork()

    fun hasUsablePhysicalNetwork(): Boolean {
        val cm = connectivityManagerProvider()
            ?: context.getSystemService(ConnectivityManager::class.java)
            ?: return false
        val network = currentNetworkProvider() ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return networkCandidate(network, caps).usable
    }

    suspend fun isPhysicalInternetAlive(): Boolean = withContext(Dispatchers.IO) {
        val cm = connectivityManagerProvider()
            ?: (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
        val physNet = currentNetworkProvider() ?: return@withContext false
        val caps = cm?.getNetworkCapabilities(physNet) ?: return@withContext false
        if (!settingsManager.areChecksAllowed()) {
            return@withContext caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        // 1. Проверяем базовое наличие возможности выхода в интернет
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return@withContext false
        }

        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return@withContext true

        // 2. Прямой зонд вне VPN-интерфейса через сокет, привязанный к физической сети
        val probeTargets = listOf(
            "http://connectivitycheck.gstatic.com/generate_204",
            "http://cp.cloudflare.com/generate_204"
        )

        for (target in probeTargets) {
            if (!settingsManager.areChecksAllowed()) return@withContext false
            var conn: HttpURLConnection? = null
            try {
                val url = URL(target)
                conn = (physNet.openConnection(url) as HttpURLConnection).apply {
                    connectTimeout = 2000
                    readTimeout = 2000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Mobile)")
                }
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NO_CONTENT) {
                    return@withContext true
                }
            } catch (_: Exception) {
                // Пробуем следующий endpoint
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }

        return@withContext false
    }

    fun resetPhysicalProbeCache() {
        physicalProbeJob?.cancel()
        physicalProbeJob = null
        lastPhysicalProbeAtMs = 0L
        lastPhysicalProbeAlive = true
    }

    fun checkPhysicalInternetForStats(rxDelta: Long): Boolean {
        val cm = connectivityManagerProvider()
            ?: (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
        val physNet = currentNetworkProvider() ?: return false
        val caps = cm?.getNetworkCapabilities(physNet) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            lastPhysicalProbeAlive = true
            return true
        }
        if (!settingsManager.areChecksAllowed()) return false
        if (rxDelta > 0L) {
            lastPhysicalProbeAlive = true
            return true
        }
        val nowMs = SystemClock.elapsedRealtime()
        if (physicalProbeJob?.isActive != true && (lastPhysicalProbeAtMs == 0L || nowMs - lastPhysicalProbeAtMs >= 15_000L)) {
            lastPhysicalProbeAtMs = nowMs
            val probeNet = physNet
            physicalProbeJob = scope.launch {
                val alive = isPhysicalInternetAlive()
                if (currentNetworkProvider() == probeNet) {
                    lastPhysicalProbeAlive = alive
                }
            }
        }
        return lastPhysicalProbeAlive
    }
}
