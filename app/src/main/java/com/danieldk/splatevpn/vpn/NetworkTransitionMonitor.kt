package com.danieldk.splatevpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class PhysicalTransport { NONE, WIFI, CELLULAR, ETHERNET, OTHER }

data class NetworkTransitionEvent(
    val from: PhysicalTransport,
    val to: PhysicalTransport,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Watches physical network transport switches (Wi-Fi <-> LTE/5G <-> Ethernet) with debounce
 * so SplateVpnService can softly refresh stalled sockets or apply network-bound profiles.
 */
class NetworkTransitionMonitor(
    context: Context,
    private val scope: CoroutineScope,
    private val debounceMs: Long = 2_000L,
    private val onTransition: (NetworkTransitionEvent) -> Unit
) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val stateLock = Any()
    private val trackedNetworks = LinkedHashMap<Network, NetworkCapabilities>()
    private var registered = false
    private var lastTransport: PhysicalTransport = detectCurrentTransport()
    private var debounceJob: Job? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
            if (caps != null) {
                synchronized(stateLock) { trackedNetworks[network] = caps }
            }
            scheduleCheck()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            synchronized(stateLock) { trackedNetworks[network] = caps }
            scheduleCheck()
        }

        override fun onLost(network: Network) {
            synchronized(stateLock) { trackedNetworks.remove(network) }
            scheduleCheck()
        }
    }

    fun start() {
        synchronized(stateLock) {
            val manager = cm ?: return
            if (registered) return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            runCatching {
                manager.registerNetworkCallback(req, callback)
                registered = true
            }
        }
    }

    fun stop() {
        synchronized(stateLock) {
            debounceJob?.cancel()
            debounceJob = null
            if (registered) {
                runCatching { cm?.unregisterNetworkCallback(callback) }
            }
            trackedNetworks.clear()
            registered = false
        }
    }

    private fun scheduleCheck() {
        synchronized(stateLock) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(debounceMs)
                val current = detectCurrentTransport()
                val event = synchronized(stateLock) {
                    if (current != PhysicalTransport.NONE && current != lastTransport) {
                        val previous = lastTransport
                        lastTransport = current
                        NetworkTransitionEvent(from = previous, to = current)
                    } else null
                }
                if (event != null) {
                    onTransition(event)
                }
            }
        }
    }

    fun detectCurrentTransport(): PhysicalTransport {
        val snapshot = synchronized(stateLock) {
            if (trackedNetworks.isNotEmpty()) trackedNetworks.values.toList() else null
        }
        if (snapshot != null) {
            return selectBestTransport(snapshot)
        }
        val manager = cm ?: return PhysicalTransport.NONE
        @Suppress("DEPRECATION")
        val allCaps = runCatching {
            manager.allNetworks.mapNotNull { net -> runCatching { manager.getNetworkCapabilities(net) }.getOrNull() }
        }.getOrDefault(emptyList())
        if (allCaps.isNotEmpty()) {
            return selectBestTransport(allCaps)
        }
        val activeCaps = runCatching { manager.activeNetwork?.let(manager::getNetworkCapabilities) }.getOrNull()
            ?: return PhysicalTransport.NONE
        return selectBestTransport(listOf(activeCaps))
    }

    private fun selectBestTransport(capabilities: Collection<NetworkCapabilities>): PhysicalTransport {
        val candidates = capabilities.map { caps ->
            TransportCandidate(
                transport = transportOf(caps),
                internet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                unrestricted = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
                notVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN),
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                suspended = Build.VERSION.SDK_INT >= 28 && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            )
        }
        return selectBestTransportCandidate(candidates)
    }

    private fun transportOf(caps: NetworkCapabilities): PhysicalTransport = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> PhysicalTransport.ETHERNET
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> PhysicalTransport.WIFI
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> PhysicalTransport.CELLULAR
        else -> PhysicalTransport.OTHER
    }

    internal data class TransportCandidate(
        val transport: PhysicalTransport,
        val internet: Boolean,
        val unrestricted: Boolean,
        val notVpn: Boolean,
        val validated: Boolean,
        val captivePortal: Boolean = false,
        val suspended: Boolean = false
    ) {
        val usable: Boolean get() = internet && unrestricted && notVpn && !captivePortal && !suspended
    }

    companion object {
        private fun transportPriority(transport: PhysicalTransport): Int = when (transport) {
            PhysicalTransport.ETHERNET -> 4
            PhysicalTransport.WIFI -> 3
            PhysicalTransport.CELLULAR -> 2
            PhysicalTransport.OTHER -> 1
            PhysicalTransport.NONE -> 0
        }

        internal fun selectBestTransportCandidate(candidates: Collection<TransportCandidate>): PhysicalTransport =
            candidates
                .filter { it.usable && it.transport != PhysicalTransport.NONE }
                .maxWithOrNull(
                    compareBy<TransportCandidate> { it.validated }
                        .thenBy { transportPriority(it.transport) }
                )
                ?.transport
                ?: PhysicalTransport.NONE
    }
}
