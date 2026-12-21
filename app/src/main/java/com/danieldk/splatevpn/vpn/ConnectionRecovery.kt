package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.DnsProviderCatalog
import com.danieldk.splatevpn.data.DnsProviderCheckStatus
import com.danieldk.splatevpn.data.DnsProviderEndpoint
import com.danieldk.splatevpn.data.DnsProviderCheckResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

/** A resolver override belongs to one uplink and selected exit, never to preferences. */
internal data class DnsReserve(
    val primary: String, val backup: String, val server: String, val generation: Long
) {
    fun applies(enabled: Boolean, selected: String, node: String, networkGeneration: Long) =
        enabled && primary == selected && server == node && generation == networkGeneration &&
            backup != primary && listOf(primary, backup).all { key ->
                DnsProviderCatalog.encrypted.any { it.key == key }
            }
}

internal suspend fun primaryDnsRecovered(
    endpoint: DnsProviderEndpoint,
    current: () -> Boolean,
    pause: suspend () -> Unit = { delay(2_000) },
    check: suspend (DnsProviderEndpoint) -> DnsProviderCheckResult?
): Boolean {
    repeat(2) { attempt ->
        if (attempt > 0) pause()
        currentCoroutineContext().ensureActive()
        if (!current() || check(endpoint)?.status != DnsProviderCheckStatus.AVAILABLE || !current()) return false
    }
    return true
}

internal enum class RecoveryStep { WAIT, CHECK_DNS, CHECK_SERVER }

internal fun recoveryStep(current: Boolean, physicalAvailable: Boolean, smallResponsePassed: Boolean,
                          ipReachable: Boolean): RecoveryStep = when {
    !current || !physicalAvailable -> RecoveryStep.WAIT
    !smallResponsePassed && ipReachable -> RecoveryStep.CHECK_DNS
    else -> RecoveryStep.CHECK_SERVER
}

/** Leave a fixed transfer budget in addition to the measured round trips. */
internal fun tunnelProbeBudgetMs(rtt: Long, confirmation: Boolean = false, recent: List<Long> = emptyList()): Int {
    if (rtt <= 0) return if (confirmation) 6000 else 5000
    val base = if (confirmation) 4900 else 3600
    val limit = if (confirmation) 8000 else 6500
    val allowance = com.danieldk.splatevpn.data.latencyAllowanceMs(recent)
    return (base + rtt.coerceAtMost(2000).toInt() * 4 + allowance).coerceAtMost(limit)
}

internal data class UplinkProperties(
    val dns: List<String>, val defaultRoutes: Set<String>, val privateDns: String?, val mtu: Int = 0
)
