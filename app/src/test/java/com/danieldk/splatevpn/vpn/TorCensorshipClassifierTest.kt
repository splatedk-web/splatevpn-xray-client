package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.DpiCheckStatus
import com.danieldk.splatevpn.data.DpiInspectionReport
import com.danieldk.splatevpn.data.DpiProbeItem
import org.junit.Assert.*
import org.junit.Test

class TorCensorshipClassifierTest {
    @Test fun throttledObfs4BoostsWebTunnelAndSnowflake() {
        val classifier = TorCensorshipClassifier()
        classifier.recordOutcome("obfs4", success = false, reason = TorBootstrapReason.TIMEOUT)
        classifier.recordOutcome("obfs4", success = false, reason = TorBootstrapReason.RESET)

        val advice = classifier.advise()
        assertEquals(TorCensorshipProfile.OBFS4_THROTTLED, advice.profile)
        assertTrue(advice.forceBridges)
        assertTrue((advice.transportBoosts["webtunnel"] ?: 0.0) > (advice.transportBoosts["obfs4"] ?: 0.0))
        assertTrue((advice.transportBoosts["snowflake"] ?: 0.0) > (advice.transportBoosts["obfs4"] ?: 0.0))
    }

    @Test fun sniDpiCombinedWithObfs4ThrottleEscalatesToStrictDpi() {
        val classifier = TorCensorshipClassifier()
        classifier.updateDpiReport(
            DpiInspectionReport(
                items = listOf(
                    DpiProbeItem("clean_tls", "", "", DpiCheckStatus.PASS),
                    DpiProbeItem("sni_dpi", "", "", DpiCheckStatus.BLOCKED)
                ),
                verdictRu = "",
                verdictEn = "",
                recommendFragment = true,
                recommendAntiDpi = true,
                recommendBlockQuic = false,
                recommendForceIpv4 = false
            )
        )
        classifier.recordOutcome("obfs4", success = false, reason = TorBootstrapReason.TIMEOUT)
        classifier.recordOutcome("obfs4", success = false, reason = TorBootstrapReason.TIMEOUT)

        val advice = classifier.advise()
        assertEquals(TorCensorshipProfile.STRICT_DPI, advice.profile)
        assertTrue(advice.recommendCustomSni)
        assertTrue((advice.transportBoosts["snowflake"] ?: 0.0) > (advice.transportBoosts["obfs4"] ?: 0.0))
        assertTrue((advice.transportBoosts["meek_lite"] ?: 0.0) > (advice.transportBoosts["obfs4"] ?: 0.0))
    }

    @Test fun upstreamSocksUrlFormattingIncludesCredentialsAndIpv6Brackets() {
        val noAuth = TorTransportPool.formatUpstreamProxyUrl(
            com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks("127.0.0.1", 10808)
        )
        assertEquals("socks5://127.0.0.1:10808", noAuth)

        val withAuth = TorTransportPool.formatUpstreamProxyUrl(
            com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks("::1", 10808, "user", "p@ss")
        )
        assertEquals("socks5://user:p%40ss@[::1]:10808", withAuth)
    }
}
