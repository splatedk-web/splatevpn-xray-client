package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.DpiCheckStatus
import com.danieldk.splatevpn.data.DpiInspectionReport
import java.util.concurrent.ConcurrentHashMap

enum class TorCensorshipProfile {
    NONE,
    SNI_FILTERING,
    OBFS4_THROTTLED,
    STRICT_DPI
}

data class TorTransportAdvice(
    val profile: TorCensorshipProfile,
    val forceBridges: Boolean,
    val transportBoosts: Map<String, Double>,
    val recommendCustomSni: Boolean
)

/**
 * Classifies network censorship patterns (#18) from DpiInspector results and observed
 * Tor bootstrap failure reasons per transport, outputting adaptive transport multipliers
 * for AdaptiveScoringEngine.
 */
internal class TorCensorshipClassifier {
    private val failuresByTransport = ConcurrentHashMap<String, MutableList<TorBootstrapReason?>>()
    private val successesByTransport = ConcurrentHashMap<String, Int>()
    @Volatile
    private var latestDpiReport: DpiInspectionReport? = null

    fun updateDpiReport(report: DpiInspectionReport?) {
        latestDpiReport = report
    }

    fun recordOutcome(transport: String, success: Boolean, reason: TorBootstrapReason? = null) {
        val key = transport.lowercase()
        if (success) {
            successesByTransport.merge(key, 1, Int::plus)
            failuresByTransport.remove(key)
        } else {
            val list = failuresByTransport.computeIfAbsent(key) { mutableListOf() }
            synchronized(list) {
                list += reason
                if (list.size > 10) list.removeAt(0)
            }
        }
    }

    fun reset() {
        failuresByTransport.clear()
        successesByTransport.clear()
    }

    fun advise(): TorTransportAdvice {
        val dpi = latestDpiReport
        val sniBlocked = dpi?.items?.firstOrNull { it.id == "sni_dpi" }?.status != DpiCheckStatus.PASS &&
            dpi?.items?.firstOrNull { it.id == "clean_tls" }?.status == DpiCheckStatus.PASS
        val obfs4Fails = failureCount("obfs4")
        val obfs4Timeouts = failureReasons("obfs4").count { it == TorBootstrapReason.TIMEOUT || it == TorBootstrapReason.RESET }
        val directFails = failureCount("direct") + failureCount("vanilla")
        val webtunnelResets = failureReasons("webtunnel").count { it == TorBootstrapReason.RESET }

        val obfs4Throttled = obfs4Fails >= 2 && obfs4Timeouts >= 2 && (successesByTransport["obfs4"] ?: 0) == 0
        val strictDpi = (sniBlocked && obfs4Throttled) || (obfs4Throttled && webtunnelResets >= 2)

        val profile = when {
            strictDpi -> TorCensorshipProfile.STRICT_DPI
            obfs4Throttled -> TorCensorshipProfile.OBFS4_THROTTLED
            sniBlocked || directFails >= 1 -> TorCensorshipProfile.SNI_FILTERING
            else -> TorCensorshipProfile.NONE
        }

        val boosts = when (profile) {
            TorCensorshipProfile.NONE -> mapOf(
                "webtunnel" to 1.15,
                "obfs4" to 1.12,
                "snowflake" to 0.95,
                "meek_lite" to 0.88,
                "vanilla" to 0.60
            )
            TorCensorshipProfile.SNI_FILTERING -> mapOf(
                "vanilla" to 0.65,
                "obfs4" to 1.15,
                "webtunnel" to 1.15,
                "snowflake" to 1.05,
                "meek_lite" to 1.05
            )
            TorCensorshipProfile.OBFS4_THROTTLED -> mapOf(
                "vanilla" to 0.50,
                "obfs4" to 0.45,
                "webtunnel" to 1.35,
                "snowflake" to 1.25,
                "meek_lite" to 1.20
            )
            TorCensorshipProfile.STRICT_DPI -> mapOf(
                "vanilla" to 0.35,
                "obfs4" to 0.40,
                "webtunnel" to 1.10,
                "snowflake" to 1.45,
                "meek_lite" to 1.40
            )
        }

        return TorTransportAdvice(
            profile = profile,
            forceBridges = profile != TorCensorshipProfile.NONE,
            transportBoosts = boosts,
            recommendCustomSni = sniBlocked || webtunnelResets >= 1
        )
    }

    private fun failureCount(transport: String): Int =
        failuresByTransport[transport]?.let { synchronized(it) { it.size } } ?: 0

    private fun failureReasons(transport: String): List<TorBootstrapReason?> =
        failuresByTransport[transport]?.let { synchronized(it) { it.toList() } } ?: emptyList()
}
