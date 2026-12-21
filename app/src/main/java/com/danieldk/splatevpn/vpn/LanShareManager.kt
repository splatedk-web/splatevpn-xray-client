package com.danieldk.splatevpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.danieldk.splatevpn.SplateConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton

data class LanEndpoint(
    val interfaceName: String,
    val displayName: String,
    val ipAddress: String,
    val httpPort: Int = SplateConstants.XRAY_LAN_HTTP_PORT,
    val socksPort: Int = SplateConstants.XRAY_LAN_SOCKS_PORT,
    val isHotspot: Boolean = false
) {
    val httpProxyString: String get() = "$ipAddress:$httpPort"
    val socksProxyString: String get() = "$ipAddress:$socksPort"
    val windowsDualProxyString: String get() = windowsHttpProxyString
    val windowsHttpProxyString: String get() = "http=$ipAddress:$httpPort;https=$ipAddress:$httpPort"
}

@Singleton
class LanShareManager @Inject constructor(
    @ApplicationContext private val context: Context
) {

    /**
     * Сканирует активные сетевые интерфейсы устройства и возвращает список
     * доступных IP-адресов точки доступа Wi-Fi, USB-модема и локальной сети.
     */
    fun getActiveLanEndpoints(): List<LanEndpoint> {
        val rawCandidates = mutableListOf<Pair<String, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                if (!isSupportedLanInterface(name)) continue

                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("169.254.")) continue
                        rawCandidates.add(name to host)
                    }
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }

        return classifyLanEndpoints(rawCandidates, activeClientWifiInterfaces())
    }

    private fun activeClientWifiInterfaces(): Set<String>? = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching null
        val names = linkedSetOf<String>()
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            cm.getLinkProperties(network)?.interfaceName
                ?.lowercase()
                ?.takeIf { it.isNotBlank() }
                ?.let(names::add)
        }
        names
    }.getOrNull()

    companion object {
        internal fun isSupportedLanInterface(name: String): Boolean {
            val normalized = name.lowercase()
            return normalized.startsWith("wlan") ||
                normalized.startsWith("swlan") ||
                normalized.startsWith("ap") ||
                normalized.contains("softap") ||
                normalized.startsWith("tether") ||
                normalized.startsWith("rndis") ||
                normalized.startsWith("usb") ||
                normalized.startsWith("ncm") ||
                normalized.startsWith("eth")
        }

        internal fun isUsbInterface(name: String): Boolean {
            val normalized = name.lowercase()
            return normalized.startsWith("rndis") ||
                normalized.startsWith("usb") ||
                normalized.startsWith("ncm")
        }

        internal fun isHotspotEndpoint(
            interfaceName: String,
            host: String,
            clientWifiInterfaces: Set<String>?
        ): Boolean {
            val name = interfaceName.lowercase()
            if (isUsbInterface(name)) return false
            if (name.startsWith("ap") ||
                name.startsWith("swlan") ||
                name.contains("softap") ||
                name.startsWith("tether") ||
                host.startsWith("192.168.43.") ||
                host.startsWith("192.168.50.")
            ) {
                return true
            }
            if (!name.startsWith("wlan")) return false
            if (clientWifiInterfaces != null) {
                if (name in clientWifiInterfaces) return false
                return name != "wlan0" || host.endsWith(".1")
            }
            return name != "wlan0" && host.endsWith(".1")
        }

        internal fun classifyLanEndpoints(
            candidates: List<Pair<String, String>>,
            clientWifiInterfaces: Set<String>? = null
        ): List<LanEndpoint> {
            val endpoints = candidates.mapNotNull { (rawName, host) ->
                val name = rawName.lowercase()
                if (!isSupportedLanInterface(name) || host.startsWith("169.254.")) return@mapNotNull null
                val hotspot = isHotspotEndpoint(name, host, clientWifiInterfaces)
                val displayName = when {
                    isUsbInterface(name) -> "USB-модем ($name)"
                    hotspot -> "Wi-Fi Точка доступа ($name)"
                    name.startsWith("wlan") -> "Сеть Wi-Fi ($name)"
                    name.startsWith("eth") -> "Ethernet ($name)"
                    else -> "Интерфейс $name"
                }
                LanEndpoint(
                    interfaceName = name,
                    displayName = displayName,
                    ipAddress = host,
                    isHotspot = hotspot
                )
            }

            return endpoints.sortedWith(
                compareBy<LanEndpoint> {
                    when {
                        it.isHotspot -> 0
                        isUsbInterface(it.interfaceName) -> 1
                        it.interfaceName.startsWith("wlan") -> 2
                        it.interfaceName.startsWith("eth") -> 3
                        else -> 4
                    }
                }.thenBy { it.interfaceName }.thenBy { it.ipAddress }
            )
        }

        internal fun selectEndpoint(
            endpoints: List<LanEndpoint>,
            selectedInterface: String
        ): LanEndpoint? {
            if (selectedInterface.isBlank()) return endpoints.firstOrNull()
            return endpoints.firstOrNull { it.interfaceName.equals(selectedInterface, ignoreCase = true) }
        }
    }
}
