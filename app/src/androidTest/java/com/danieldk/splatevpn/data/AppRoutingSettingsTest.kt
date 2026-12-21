package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AppRoutingSettingsTest {
    @Test fun separateListsKeepLegacySelectionWhenSwitchingAndReopening() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "app_routing_lists_${java.util.UUID.randomUUID()}_"
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("$prefix$name", mode)
        }
        val browser = setOf("test.browser")
        val bank = setOf("test.bank")
        try {
            context.getSharedPreferences("splate_prefs", Context.MODE_PRIVATE).edit()
                .putBoolean("is_global_app_proxy", false).putString("per_app_mode", "include")
                .putStringSet("per_app_packages", browser).commit()
            val legacy = SettingsManager(context)
            assertEquals(AppRoutingSelection(AppRoutingMode.INCLUDE, included = browser), legacy.appRouting.value)
            legacy.setAppRouting(AppRoutingMode.EXCLUDE, bank)

            val reopened = SettingsManager(context)
            assertEquals(AppRoutingSelection(AppRoutingMode.EXCLUDE, browser, bank), reopened.appRouting.value)
            assertEquals(bank, reopened.getPerAppPackages())
            reopened.setAppRouting(reopened.appRouting.value.copy(mode = AppRoutingMode.INCLUDE))
            assertEquals(browser, reopened.getPerAppPackages())
            assertEquals(bank, reopened.appRouting.value.excluded)

            reopened.setAppRouting(reopened.appRouting.value.copy(mode = AppRoutingMode.ALL))
            assertTrue(reopened.isGlobalAppProxy())
            assertEquals(browser, reopened.getPerAppPackages())
            assertEquals(AppRoutingSelection(AppRoutingMode.ALL, browser, bank), reopened.appRouting.value)
        } finally { app.deleteSharedPreferences("${prefix}splate_prefs") }
    }

    @Test fun completeRulePersistsAndEmptyIncludeDoesNotOverwriteIt() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("app_routing_test_$name", mode)
        }
        try {
            val settings = SettingsManager(context)
            settings.setAppRouting(AppRoutingMode.EXCLUDE, setOf("bank"))
            assertFalse(settings.isGlobalAppProxy())
            assertEquals("exclude", settings.getPerAppMode())
            assertEquals(setOf("bank"), settings.getPerAppPackages())
            try {
                settings.setAppRouting(AppRoutingMode.INCLUDE, emptySet())
                fail("Empty include must be rejected")
            } catch (_: IllegalArgumentException) { }
            val reloaded = SettingsManager(context)
            assertFalse(reloaded.isGlobalAppProxy())
            assertEquals("exclude", reloaded.getPerAppMode())
            assertEquals(setOf("bank"), reloaded.getPerAppPackages())
            reloaded.setAppRouting(AppRoutingMode.ALL, setOf("bank"))
            assertTrue(reloaded.isGlobalAppProxy())
            assertEquals(setOf("bank"), reloaded.getPerAppPackages())
        } finally { app.deleteSharedPreferences("app_routing_test_splate_prefs") }
    }
}
