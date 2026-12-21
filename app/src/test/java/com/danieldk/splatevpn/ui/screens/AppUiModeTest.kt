package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.data.AppUiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUiModeTest {
    @Test
    fun defaultsToSimpleOnUnknownOrNullId() {
        assertEquals(AppUiMode.SIMPLE, AppUiMode.fromId(null))
        assertEquals(AppUiMode.SIMPLE, AppUiMode.fromId(""))
        assertEquals(AppUiMode.SIMPLE, AppUiMode.fromId("unknown"))
        assertEquals(AppUiMode.SIMPLE, AppUiMode.fromId("SIMPLE"))
        assertEquals(AppUiMode.PRO, AppUiMode.fromId("pro"))
        assertEquals(AppUiMode.PRO, AppUiMode.fromId(" PRO "))
    }

    @Test fun tvKeepsConnectionFirstAndDnsAvailableInBothModes() {
        AppUiMode.entries.forEach { mode ->
            val categories = visibleSettingsCategories(mode, tv = true)
            assertEquals(SettingsCategory.CONNECTION, categories.first())
            assertTrue(SettingsCategory.NETWORK in categories)
            assertEquals(categories.size, categories.distinct().size)
            assertFalse(SettingsCategory.PRIVACY in categories)
        }
    }

    @Test fun plainLanguageSearchFindsRealDestinations() {
        assertTrue(SettingsCategory.APPS.matches("не работает банк"))
        assertTrue(SettingsCategory.CONNECTION.matches("чтобы сам включался"))
        assertTrue(SettingsCategory.PROTECTION.matches("убрать рекламу"))
        assertTrue(SettingsCategory.DIAGNOSTICS.matches("VPN сам отключается"))
        assertTrue(SettingsCategory.PRIVACY.matches("отпечаток"))
    }

    @Test
    fun simpleModeShowsOnlyHomeAndSettingsTabs() {
        assertEquals(listOf(AppTab.HOME, AppTab.SETTINGS), visibleAppTabs(AppUiMode.SIMPLE))
        assertEquals(AppTab.entries, visibleAppTabs(AppUiMode.PRO))
    }

    @Test
    fun simpleModeFiltersAdvancedSettingsCategories() {
        val simpleCategories = visibleSettingsCategories(AppUiMode.SIMPLE)
        assertEquals(
            listOf(
                SettingsCategory.CONNECTION,
                SettingsCategory.APPS,
                SettingsCategory.PROTECTION,
                SettingsCategory.NOTIFICATIONS,
                SettingsCategory.PRIVACY,
                SettingsCategory.APPEARANCE,
                SettingsCategory.BACKUP,
                SettingsCategory.DIAGNOSTICS,
                SettingsCategory.ABOUT
            ),
            simpleCategories
        )
        assertFalse(SettingsCategory.ADVANCED in simpleCategories)
        assertFalse(SettingsCategory.TOR in simpleCategories)
        assertFalse(SettingsCategory.ROUTING in simpleCategories)

        val proCategories = visibleSettingsCategories(AppUiMode.PRO)
        assertTrue(proCategories.containsAll(SettingsCategory.entries))
    }
}
