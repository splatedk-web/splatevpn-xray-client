package com.danieldk.splatevpn.ui.screens

import android.os.Build
import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import java.io.File
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.ViewModelProvider
import com.danieldk.splatevpn.ui.MainViewModel
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.ui.components.GeoDataCard
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider
import com.danieldk.splatevpn.vpn.SplateVpnService
import dagger.hilt.android.EntryPointAccessors
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** Exercises the production activity and Hilt view model without saving Tor settings or connecting. */
class MainSettingsRegressionTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun geodataLabelsFitAndVpnDownloadIsShownOnce() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[MainViewModel::class.java]
                activity.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                        SplateVPNTheme(languageSetting = "ru") {
                            Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                                GeoDataCard(model)
                            }
                        }
                    }
                }
            }
            val vpnLabel = "Подписки и базы через VPN"
            for (label in listOf("Проверить и обновить", "Вернуть предыдущие базы", vpnLabel)) {
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertFalse(layouts.single().hasVisualOverflow)
            }
            compose.onAllNodesWithText(vpnLabel, useUnmergedTree = true).assertCountEquals(1)
            compose.onAllNodesWithText("Доступ к источникам и восстановление", useUnmergedTree = true).assertCountEquals(0)
        }
    }

    @Test fun simpleSearchAndProRoundTripKeepRoutingAndPreferences() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = EntryPointAccessors.fromApplication(context.applicationContext,
            SplateAppWidgetProvider.WidgetEntryPoint::class.java).settingsManager()
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val mode = com.danieldk.splatevpn.data.AppUiMode.SIMPLE
        try {
            settings.completeOnboarding("ru", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(mode)
            settings.setAutoConnectOnOpen(false)
            settings.setUiAnimationsEnabled(false)
            settings.setMuxEnabled(true)
            settings.setDnsProvider("quad9")
            val routing = settings.appRouting.value
            ActivityScenario.launch(MainActivity::class.java).use {
                fun click(tag: String) {
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick) { it() }
                }
                click("mainTab:SETTINGS")
                val list = compose.onNodeWithTag("settingsList")
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("settingsSearchField").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("activeProSettings").assertIsDisplayed()
                savePreview("settings-simple-ru.png")
                click("settingsCategory:CONNECTION")
                list.performScrollToNode(hasTestTag("settingsAutoConnectOnOpen"))
                click("settingsAutoConnectOnOpen")
                compose.waitUntil(5000) { settings.isAutoConnectOnOpen() }
                list.performScrollToKey("guide")
                click("settingsChanges")
                click("restoreToggle:0")
                compose.waitUntil(5000) { !settings.isAutoConnectOnOpen() }
                click("mainTab:SETTINGS")
                fun replaceSearch(query: String) {
                    compose.waitUntil(15_000) { compose.onAllNodesWithTag("settingsSearchField").fetchSemanticsNodes().size == 1 }
                    compose.onNodeWithTag("settingsSearchField").performTextReplacement(query)
                }
                replaceSearch("банк")
                click("settingsCategory:APPS")
                click("settingsAppsBack")
                replaceSearch("DNS")
                click("settingsCategory:NETWORK")
                assertEquals(mode, settings.getUiMode())
                click("settingsConfirmPro")
                compose.waitUntil(5000) { !settings.getUiMode().isSimple }
                click("settingsGuide")
                click("settingsPin")
                click("settingsPin")
                click("mainTab:SETTINGS")
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("settingsSearchField").fetchSemanticsNodes().size == 1 }
                list.performScrollToKey("header")
                compose.waitUntil(10_000) {
                    val pro = compose.onNodeWithTag("uiMode:PRO").fetchSemanticsNode().boundsInRoot
                    compose.onAllNodesWithTag("categoryCapsule", useUnmergedTree = true).fetchSemanticsNodes()
                        .any { pro.contains(it.boundsInRoot.center) }
                }
                compose.waitForIdle()
                savePreview("settings-pro-ru.png")
                click("uiMode:SIMPLE")
                compose.waitUntil(5000) { settings.getUiMode().isSimple }
                assertEquals("quad9", settings.getDnsProvider())
                assertEquals(true, settings.isMuxEnabled())
                assertEquals(routing, settings.appRouting.value)
                assertFalse(settings.isAutoConnectOnOpen())
            }
        } finally {
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    @Test fun pinnedSearchAlignsWithTheTopOfTheSettingsViewport() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = EntryPointAccessors.fromApplication(context.applicationContext,
            SplateAppWidgetProvider.WidgetEntryPoint::class.java).settingsManager()
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        try {
            settings.completeOnboarding("en", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(com.danieldk.splatevpn.data.AppUiMode.PRO)
            settings.setAutoConnectOnOpen(false)
            settings.setAppTheme("winter")
            settings.setUiAnimationsEnabled(false)
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30_000) {
                    compose.onAllNodesWithTag("mainTab:SETTINGS").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("mainTab:SETTINGS").performClick()
                waitForCatalog()
                val list = compose.onNodeWithTag("settingsList")
                list.performScrollToKey("category:ROUTING")
                val field = compose.onNodeWithTag("settingsSearchField").assertIsDisplayed()
                assertEquals(list.getUnclippedBoundsInRoot().top.value, field.getUnclippedBoundsInRoot().top.value, 1f)
                savePreview("winter-search-pinned.png")
            }
        } finally {
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    @Test fun settingsRetapReturnsToCatalogAndTorSaveRemainsReachable() {
        // This integration test temporarily completes onboarding. Never run that
        // setup against a person's physical device, even with preference rollback.
        assumeTrue("This regression test requires an Android emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse("Do not interrupt an active VPN", SplateVpnService.isServiceActive)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = EntryPointAccessors.fromApplication(context.applicationContext,
            SplateAppWidgetProvider.WidgetEntryPoint::class.java).settingsManager()
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        var activity: ActivityScenario<MainActivity>? = null
        try {
            settings.completeOnboarding("en", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(com.danieldk.splatevpn.data.AppUiMode.PRO)
            settings.setAppTheme("winter")
            settings.setGlassBlurEnabled(false)
            settings.setUiAnimationsEnabled(false)
            activity = ActivityScenario.launch(MainActivity::class.java)
            lateinit var model: MainViewModel
            activity.onActivity { model = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(timeoutMillis = 30_000) {
                !model.isStartupLoading.value &&
                    compose.onAllNodes(hasTestTag("mainTab:SETTINGS")).fetchSemanticsNodes().isNotEmpty()
            }
            savePreview("winter-home.png")
            compose.onNodeWithTag("mainTab:SETTINGS").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("settingsList")).fetchSemanticsNodes().isNotEmpty()
            }
            // Align the row above each target with the sticky search field so the tap lands on the card.
            compose.onNodeWithTag("settingsList").performScrollToKey("header")
            compose.onNodeWithTag("settingsCategory:CONNECTION").performClick()
            waitForSubsection("CONNECTION")
            compose.onNodeWithText("All settings").assertIsDisplayed()

            // A second tap of the already-selected tab must leave the subsection.
            compose.onNodeWithTag("mainTab:SETTINGS").performClick()
            waitForCatalog()
            compose.onNodeWithTag("settingsList").performScrollToKey("category:AI")
            val catalogOffset = scrollOffset()
            compose.onNodeWithTag("settingsCategory:TOR").assertIsDisplayed().performClick()
            waitForSubsection("TOR")
            compose.onNodeWithTag("settingsList").performScrollToKey("tor")
            compose.onNodeWithTag("torAdvanced").performScrollTo()
            if (compose.onAllNodesWithTag("torSave").fetchSemanticsNodes().isEmpty()) {
                // Lazy content extends under the dock; activate the control itself rather than tapping that overlay.
                compose.onNodeWithTag("torAdvanced").performSemanticsAction(SemanticsActions.OnClick) { it() }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("torSave").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("torSave"))
            compose.onNodeWithTag("torSave").assertIsDisplayed().assertIsEnabled()
            val subsectionOffset = scrollOffset()

            // Returning from a subsection and repeatedly tapping the tab preserve the catalog position.
            compose.onNodeWithTag("mainTab:SETTINGS").performClick()
            waitForCatalog()
            assertEquals(catalogOffset, scrollOffset(), .5f)
            repeat(5) { compose.onNodeWithTag("mainTab:SETTINGS").performClick() }
            assertEquals(catalogOffset, scrollOffset(), .5f)
            compose.onNodeWithTag("settingsCategory:TOR").performClick()
            waitForSubsection("TOR")
            assertEquals(subsectionOffset, scrollOffset(), .5f)
            compose.onNodeWithTag("mainTab:SETTINGS").performClick()
            waitForCatalog()
            compose.onNodeWithTag("settingsList").performScrollToKey("category:PRIVACY")
            val appearanceOffset = scrollOffset()
            compose.onNodeWithTag("settingsCategory:APPEARANCE").performClick()
            waitForSubsection("APPEARANCE")
            compose.onNodeWithTag("settingsList").performScrollToKey("categoryTitle")
            compose.onNodeWithText("All settings").performClick()
            waitForCatalog()
            assertEquals(appearanceOffset, scrollOffset(), .5f)
            savePreview("winter-settings.png")
        } catch (failure: Throwable) {
            savePreview("settings-navigation-failure.png")
            throw failure
        } finally {
            activity?.close()
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    private fun scrollOffset() = compose.onNodeWithTag("settingsList").fetchSemanticsNode()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun savePreview(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    private fun waitForSubsection(category: String) {
        // A restored subsection may be scrolled far below its lazy header.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("settingsList").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithTag("settingsCategory:$category").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForCatalog() {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("settingsList")).fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("All settings").fetchSemanticsNodes().isEmpty()
        }
    }
}
