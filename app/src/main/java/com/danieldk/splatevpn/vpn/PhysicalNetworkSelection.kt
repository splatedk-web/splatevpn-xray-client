package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select

internal data class PhysicalNetworkCandidate<T>(
    val network: T,
    val internet: Boolean,
    val unrestricted: Boolean,
    val notVpn: Boolean,
    val validated: Boolean,
    val wifi: Boolean,
    val blocked: Boolean = false,
    val captivePortal: Boolean = false,
    val suspended: Boolean = false
) {
    val usable: Boolean get() = internet && unrestricted && notVpn && !blocked && !captivePortal && !suspended
}

/**
 * Wait long enough for cellular PDN bringup after Wi-Fi drops (typically 1-4s when
 * "Mobile data always active" is off) before treating the device as offline.
 */
internal const val NETWORK_LOST_DEBOUNCE_MS = 4_000L

internal enum class UnderlyingNetworkAction { DEFER_UNTIL_RELOAD, APPLY_IMMEDIATELY }

/**
 * While a non-Tor VPN tunnel is connected, defer publishing a newly selected uplink to Android
 * until reloadVpn() swaps Xray + HEV onto the new network, so long-lived clients (e.g. Telegram)
 * receive the network-ready signal only once the replacement tunnel can carry traffic.
 */
internal fun underlyingNetworkAction(
    vpnConnected: Boolean,
    usingTor: Boolean,
    hasSelectedNetwork: Boolean
): UnderlyingNetworkAction =
    if (vpnConnected && !usingTor && hasSelectedNetwork) {
        UnderlyingNetworkAction.DEFER_UNTIL_RELOAD
    } else {
        UnderlyingNetworkAction.APPLY_IMMEDIATELY
    }

internal data class TunAddressPair(val ipv4: String, val ipv6: String)

/**
 * Alternates link-local TUN addresses across physical network handovers (Wi-Fi <-> Mobile).
 * Changing the TUN IP forces Android's netd (especially on Samsung OneUI) to tear down stale
 * sockets bound to the previous TUN IP via SOCK_DESTROY and emit onLinkPropertiesChanged so
 * persistent clients like Telegram reconnect immediately without manual VPN toggle.
 */
internal fun tunAddressPairForSlot(slot: Int): TunAddressPair =
    if (slot and 1 == 0) TunAddressPair("172.19.0.1", "fd00::1")
    else TunAddressPair("172.19.0.5", "fd00::5")

/** Keep a usable network stable; an unvalidated Wi-Fi must not outrank working mobile data. */
internal fun <T> selectPhysicalNetwork(candidates: List<PhysicalNetworkCandidate<T>>, preferred: T?): T? =
    candidates.filter { it.usable }
        .maxWithOrNull(compareBy<PhysicalNetworkCandidate<T>> { it.validated }
            .thenBy { it.wifi }
            .thenBy { it.network == preferred })?.network

/** Only delay an optional upgrade. Losing a working transport must trigger immediate failover. */
internal fun <T> shouldSettleWifi(previous: PhysicalNetworkCandidate<T>?, next: PhysicalNetworkCandidate<T>?) =
    previous != null && previous.usable && previous.validated && !previous.wifi &&
        next != null && next.usable && next.validated && next.wifi

internal fun <T> shouldReportPortal(candidate: PhysicalNetworkCandidate<T>,
                                    candidates: Collection<PhysicalNetworkCandidate<T>>) =
    candidate.captivePortal && candidate.wifi && !candidate.blocked && candidates.none { it.usable }

/** Release a superseded search even when it's waiting for probe capacity or backing off. */
internal suspend fun <N, T> StateFlow<N>.whileCurrentNetwork(expected: N, action: suspend () -> T): T? =
    coroutineScope {
        if (value != expected) return@coroutineScope null
        val networkChanged = async { first { it != expected } }
        val operation = async { action() }
        try {
            select<T?> {
                networkChanged.onAwait { null }
                operation.onAwait { result -> result.takeIf { value == expected } }
            }
        } finally {
            operation.cancel()
            networkChanged.cancel()
        }
    }

internal data class UplinkSample(val delays: List<Long>) {
    val successes = delays.filter { it > 0 }
    val loss get() = 100 - successes.size * 100 / delays.size.coerceAtLeast(1)
    val cost get() = if (successes.isEmpty()) Double.POSITIVE_INFINITY else
        successes.average() + (successes.max() - successes.min()) * .5 + loss * 12
}

internal fun preferWifi(wifi: UplinkSample, mobile: UplinkSample): Boolean {
    if (mobile.successes.isEmpty() && wifi.successes.isEmpty()) return true
    return wifi.successes.size >= 2 && wifi.cost <= mobile.cost * 1.5 + 100
}
