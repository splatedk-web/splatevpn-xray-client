package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.SplateConstants as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuSubscriptionListModeTest {

    private fun sub(id: String, enabled: Boolean = true) =
        SubscriptionEntity(id = id, name = id, url = "https://example.invalid/$id", enabled = enabled)

    @Test
    fun blacklistModeRepresentsAllEnabledAndWhitelistModeRepresentsWhitelistOnly() {
        val allEnabledDefault = listOf(
            sub(C.PRESET_SUB_CIDR_ID, enabled = true),
            sub(C.PRESET_SUB_BLACK_ID, enabled = true),
            sub(C.PRESET_SUB_SPONSOR_ID, enabled = true),
            sub("personal-1", enabled = true)
        )
        assertTrue(hasRuListPresets(allEnabledDefault))
        assertEquals(RuSubscriptionListMode.BLACKLIST, resolveRuListMode(allEnabledDefault))

        val whitelistOnly = listOf(
            sub(C.PRESET_SUB_CIDR_ID, enabled = true),
            sub(C.PRESET_SUB_UNIVERSAL_ID, enabled = true),
            sub(C.PRESET_SUB_LTE_ID, enabled = true),
            sub(C.PRESET_SUB_RKP_WL_ID, enabled = true),
            sub(C.PRESET_SUB_BLACK_ID, enabled = false),
            sub(C.PRESET_SUB_RKP_BL_ID, enabled = false),
            sub(C.PRESET_SUB_HARVESTER_ID, enabled = false),
            sub("personal-1", enabled = true)
        )
        assertEquals(RuSubscriptionListMode.WHITELIST, resolveRuListMode(whitelistOnly))

        val blacklistOnly = listOf(
            sub(C.PRESET_SUB_CIDR_ID, enabled = false),
            sub(C.PRESET_SUB_BLACK_ID, enabled = true),
            sub(C.PRESET_SUB_SPONSOR_ID, enabled = true)
        )
        assertEquals(RuSubscriptionListMode.BLACKLIST, resolveRuListMode(blacklistOnly))

        val allDisabled = listOf(
            sub(C.PRESET_SUB_CIDR_ID, enabled = false),
            sub(C.PRESET_SUB_BLACK_ID, enabled = false)
        )
        assertNull(resolveRuListMode(allDisabled))
    }

    @Test
    fun personalAndSponsorSubscriptionsDoNotCountAsRuListPresets() {
        val personalOnly = listOf(
            sub(C.PRESET_SUB_SPONSOR_ID, enabled = true),
            sub("personal-sub", enabled = true)
        )
        assertFalse(hasRuListPresets(personalOnly))
        assertNull(resolveRuListMode(personalOnly))
    }
}
