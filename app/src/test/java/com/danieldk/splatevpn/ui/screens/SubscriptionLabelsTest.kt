package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.ui.theme.EnglishAppStrings
import com.danieldk.splatevpn.ui.theme.RussianAppStrings
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionLabelsTest {
    @Test fun builtInNamesFollowTheInterfaceLanguage() {
        val cases = listOf(
            Triple(SplateConstants.PRESET_SUB_CIDR_ID, SplateConstants.PRESET_SUB_CIDR_NAME, "Igareck · Allowlist (CIDR)"),
            Triple(SplateConstants.PRESET_SUB_HARVESTER_ID, SplateConstants.PRESET_SUB_HARVESTER_NAME, "Harvester · Working nodes"),
            Triple(SplateConstants.PRESET_SUB_UNIVERSAL_ID, SplateConstants.PRESET_SUB_UNIVERSAL_NAME, "zieng2 · Allowlist"),
            Triple(SplateConstants.PRESET_SUB_LTE_ID, SplateConstants.PRESET_SUB_LTE_NAME, "hussaroff · Allowlist (LTE)"),
            Triple(SplateConstants.PRESET_SUB_BLACK_ID, SplateConstants.PRESET_SUB_BLACK_NAME, "Igareck · Blacklist")
        )
        for ((id, ruName, enName) in cases) {
            assertEquals(enName, subscriptionDisplayName(id, ruName, EnglishAppStrings()))
            assertEquals(ruName, subscriptionDisplayName(id, ruName, RussianAppStrings()))
        }
    }

    @Test fun userNamesArePreservedEvenForBuiltInSubscriptions() {
        assertEquals("My custom name", subscriptionDisplayName(SplateConstants.PRESET_SUB_CIDR_ID, "My custom name", EnglishAppStrings()))
        assertEquals(SplateConstants.PRESET_SUB_CIDR_NAME,
            subscriptionDisplayName("custom-id", SplateConstants.PRESET_SUB_CIDR_NAME, EnglishAppStrings()))
    }

    @Test fun legacyStoredPresetNamesResolveToUnifiedAuthorFormat() {
        val legacyCases = listOf(
            listOf(SplateConstants.PRESET_SUB_CIDR_ID, "Белый список (CIDR RU)", "Igareck · Белый список (CIDR)", "Igareck · Allowlist (CIDR)"),
            listOf(SplateConstants.PRESET_SUB_HARVESTER_ID, "Harvester (Рабочие узлы)", "Harvester · Рабочие узлы", "Harvester · Working nodes"),
            listOf(SplateConstants.PRESET_SUB_UNIVERSAL_ID, "Белый список (Universal)", "zieng2 · Белый список", "zieng2 · Allowlist"),
            listOf(SplateConstants.PRESET_SUB_LTE_ID, "Белый список (LTE Checked)", "hussaroff · Белый список (LTE)", "hussaroff · Allowlist (LTE)"),
            listOf(SplateConstants.PRESET_SUB_BLACK_ID, "Черный список (Black VLESS)", "Igareck · Чёрный список", "Igareck · Blacklist"),
            listOf(SplateConstants.PRESET_SUB_BLACK_ID, "Чёрный список (Black VLESS)", "Igareck · Чёрный список", "Igareck · Blacklist")
        )
        for ((id, legacyName, expectedRu, expectedEn) in legacyCases) {
            assertEquals(expectedEn, subscriptionDisplayName(id, legacyName, EnglishAppStrings()))
            assertEquals(expectedRu, subscriptionDisplayName(id, legacyName, RussianAppStrings()))
            assertEquals("My source", subscriptionDisplayName(id, "My source", EnglishAppStrings()))
        }
    }

    @Test fun rkpSubscriptionsTranslateDefaultAndUpstreamTitlesAndKeepUserRenames() {
        val wlId = SplateConstants.PRESET_SUB_RKP_WL_ID
        val blId = SplateConstants.PRESET_SUB_RKP_BL_ID
        for (raw in listOf(SplateConstants.PRESET_SUB_RKP_WL_NAME, "🏳#РосКомПозор | Белые списки")) {
            assertEquals("RKP · Allowlist", subscriptionDisplayName(wlId, raw, EnglishAppStrings()))
            assertEquals(SplateConstants.PRESET_SUB_RKP_WL_NAME, subscriptionDisplayName(wlId, raw, RussianAppStrings()))
        }
        for (raw in listOf(SplateConstants.PRESET_SUB_RKP_BL_NAME, "РКП · Черный список", "🏴#РосКомПозор | Чёрные списки")) {
            assertEquals("RKP · Blacklist", subscriptionDisplayName(blId, raw, EnglishAppStrings()))
            assertEquals(SplateConstants.PRESET_SUB_RKP_BL_NAME, subscriptionDisplayName(blId, raw, RussianAppStrings()))
        }
        assertEquals("My RKP", subscriptionDisplayName(wlId, "My RKP", EnglishAppStrings()))
        assertEquals("My RKP", subscriptionDisplayName(blId, "My RKP", EnglishAppStrings()))
    }
}
