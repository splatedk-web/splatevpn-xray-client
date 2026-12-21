package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConnectionRecoveryTest {
    private val reserve = DnsReserve("google", "quad9", "node", 12)
    private val primary = DnsProviderCatalog.encrypted.first { it.key == reserve.primary }
    private val ok = DnsProviderCheckResult(DnsProviderCheckStatus.AVAILABLE, 120)

    @Test fun automaticDnsIsOptInAndNeverOverridesSpecialResolvers() {
        assertTrue(reserve.applies(true, "google", "node", 12))
        assertFalse(reserve.applies(false, "google", "node", 12))
        assertFalse(reserve.applies(true, "cloudflare", "node", 12))
        assertFalse(reserve.applies(true, "google", "another", 12))
        assertFalse(reserve.applies(true, "google", "node", 13))
        for (key in listOf("custom", "dns_ai", "yandex")) {
            assertFalse(reserve.copy(primary = key).applies(true, key, "node", 12))
            assertFalse(reserve.copy(backup = key).applies(true, "google", "node", 12))
        }
        assertFalse(reserve.copy(backup = "google").applies(true, "google", "node", 12))
    }

    @Test fun failedOrStalePrimaryIsNeverRestored() = runBlocking {
        var count = 0
        assertFalse(primaryDnsRecovered(primary, { true }, {}) { if (++count == 1) ok else null })
        assertEquals(2, count)
        var active = true
        count = 0
        assertFalse(primaryDnsRecovered(primary, { active }, { active = false }) { count++; ok })
        assertEquals(1, count)
        assertTrue(primaryDnsRecovered(primary, { true }, {}) { ok })
    }

    @Test fun unavailableUplinkAndTruncatedPayloadAreNotResolverFailures() {
        assertEquals(RecoveryStep.WAIT, recoveryStep(true, false, false, true))
        assertEquals(RecoveryStep.WAIT, recoveryStep(false, true, false, true))
        assertEquals(RecoveryStep.CHECK_DNS, recoveryStep(true, true, false, true))
        assertEquals(RecoveryStep.CHECK_SERVER, recoveryStep(true, true, true, true))
        assertEquals(RecoveryStep.CHECK_SERVER, recoveryStep(true, true, false, false))
    }

    @Test fun budgetsRespondToOrdinaryLatencyWithoutOverflow() {
        assertEquals(4500, dnsProbeBudgetMs(-1))
        assertTrue(dnsProbeBudgetMs(60) < dnsProbeBudgetMs(410))
        assertEquals(7500, dnsProbeBudgetMs(Long.MAX_VALUE))
        assertTrue(tunnelProbeBudgetMs(30) < tunnelProbeBudgetMs(220))
        assertTrue(tunnelProbeBudgetMs(150, true) > tunnelProbeBudgetMs(150))
        assertEquals(8000, tunnelProbeBudgetMs(Long.MAX_VALUE, true))
    }

    @Test fun recoveryPermissionSurvivesProfileRoundTripWithoutChangingActiveRoute() {
        val values = mapOf("dns_auto_recovery" to true, "dns_provider" to "google")
        NetworkPreferences.validate(values)
        assertEquals(true, NetworkPreferences.captureProfile(values)["dns_auto_recovery"])
        assertEquals(false, NetworkPreferences.captureProfile(emptyMap<String, Any>())["dns_auto_recovery"])
        assertFalse("dns_auto_recovery" in NetworkPreferences.capture(values))
    }
}
