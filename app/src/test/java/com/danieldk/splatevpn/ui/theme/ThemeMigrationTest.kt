package com.danieldk.splatevpn.ui.theme

import org.junit.Assert.*
import org.junit.Test

class ThemeMigrationTest {
    @Test fun legacyPreferencesAndBackupsResolveToReplacementThemes() {
        assertEquals("cyberpunk", canonicalThemeKey("CYBERPUNK"))
        assertEquals("red", canonicalThemeKey("oneplus"))
        assertEquals(CyberpunkThemeColors, resolveThemeColors("cyberpunk", true))
        assertEquals(RedThemeColors, resolveThemeColors("oneplus", true))
        assertEquals(BackdropStyle.WINTER, resolveThemeColors("winter", false).backdrop)
        assertTrue("cyberpunk" in ThemeKeys)
        assertFalse("oneplus" in ThemeKeys)
        assertTrue("winter" in ThemeKeys && "red" in ThemeKeys)
    }

    @Test fun winterHasIndependentLightAndDarkPalettes() {
        assertTrue(resolveThemeColors("winter", false).isDark)
        assertFalse(resolveThemeColors("winter_light", true).isDark)
        assertNotEquals(WinterThemeColors.background, WinterLightThemeColors.background)
        assertEquals(BackdropStyle.WINTER, WinterLightThemeColors.backdrop)
        assertTrue("winter_light" in ThemeKeys)
        assertTrue("winter_auto" in ThemeKeys)
        assertEquals(WinterThemeColors, resolveThemeColors("winter_auto", true))
        assertEquals(WinterLightThemeColors, resolveThemeColors("winter_auto", false))
    }

    @Test fun newYearThemeResolvesWithAliasesAndDedicatedBackdrop() {
        assertTrue("new_year" in ThemeKeys)
        assertEquals("new_year", canonicalThemeKey("NEW_YEAR"))
        assertEquals("new_year", canonicalThemeKey("christmas"))
        assertEquals("new_year", canonicalThemeKey("xmas"))
        assertEquals(NewYearThemeColors, resolveThemeColors("new_year", false))
        assertEquals(NewYearThemeColors, resolveThemeColors("christmas", true))
        assertTrue(NewYearThemeColors.isDark)
        assertEquals(BackdropStyle.NEW_YEAR, NewYearThemeColors.backdrop)
    }
}
