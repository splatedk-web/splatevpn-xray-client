package com.danieldk.splatevpn.ui.screens

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import com.danieldk.splatevpn.data.AppRoutingMode
import com.danieldk.splatevpn.data.AppRoutingSelection
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AppRoutingScreenTest {
    @get:Rule val compose = createComposeRule()
    private val apps = listOf(AppItem("Browser", "test.browser", null), AppItem("Bank", "test.bank", null))

    @Test fun visibleIconIsLoadedOnceAndReused() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = AppIconCache(context.packageManager)
        val item = AppItem("Installed", context.packageName, cache)
        val visible = mutableStateOf(true)
        assertNull(cache.peek(item.packageName))
        compose.setContent { if (visible.value) item.rememberIcon() }
        compose.waitUntil(5000) { cache.peek(item.packageName) != null }
        val first = cache.peek(item.packageName)
        compose.runOnIdle { visible.value = false }
        compose.runOnIdle { visible.value = true }
        compose.waitForIdle()
        assertSame(first, cache.peek(item.packageName))
    }

    @Test fun listDrawsToScreenBottomButLastCardScrollsAboveDock() {
        val manyApps = (1..40).map { AppItem("Application $it", "test.app$it", null) }
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                CompositionLocalProvider(LocalBottomDockInset provides 96.dp) {
                    AppRoutingContent(AppRoutingSelection(AppRoutingMode.EXCLUDE), false, manyApps, false, {}, {})
                }
            }
        }
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val list = compose.onNodeWithTag("appRoutingList")
        assertEquals(root.bottom.value, list.getUnclippedBoundsInRoot().bottom.value, .5f)
        list.performScrollToKey("app:test.app40")
        val last = compose.onNodeWithTag("app:test.app40").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Last card must clear the dock", last.bottom <= root.bottom - 96.dp)
    }

    @Test fun checkboxesAreDraftsAndApplyCommitsOneCompleteRule() {
        val routing = mutableStateOf(AppRoutingSelection(AppRoutingMode.ALL))
        var applied = 0
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                AppRoutingContent(routing.value, false, apps, false, {}, { choice ->
                    applied++
                    routing.value = choice
                })
            }
        }
        compose.onNodeWithTag("appModeINCLUDE").performClick()
        compose.onNodeWithTag("appRoutingApply").assertIsNotEnabled()
        val list = compose.onNodeWithTag("appRoutingList")
        fun index(packageName: String) = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]("app:$packageName")
        list.performScrollToKey("app:test.browser")
        val browserIndex = index("test.browser")
        assertTrue(index("test.bank") < browserIndex)
        compose.onNodeWithTag("app:test.browser").performClick()
        assertEquals(browserIndex, index("test.browser"))
        compose.runOnIdle { assertEquals(0, applied); assertEquals(AppRoutingMode.ALL, routing.value.mode) }
        compose.onNodeWithTag("appRoutingApply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, applied)
            assertEquals(AppRoutingMode.INCLUDE, routing.value.mode)
            assertEquals(setOf("test.browser"), routing.value.included)
        }
        compose.onNodeWithTag("appRoutingApply").assertDoesNotExist()
        assertTrue(index("test.browser") < index("test.bank"))
    }

    @Test fun exclusionsAndDiscardRemainClearWithLargeRussianText() {
        var applied = 0
        compose.setContent {
            SplateVPNTheme(languageSetting = "ru") {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                    AppRoutingContent(AppRoutingSelection(AppRoutingMode.ALL), true, apps, false, {}, { applied++ })
                }
            }
        }
        compose.onNodeWithTag("appModeEXCLUDE").performScrollTo().performClick()
        compose.onNodeWithTag("appRoutingApply").assertIsDisplayed().assertIsEnabled()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.cacheDir, "app-routing-compact-review.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithTag("appRoutingDiscard").performClick()
        compose.onNodeWithTag("appRoutingApply").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, applied) }
    }

    @Test fun regionalPresetKeepsIncludedAppsAndMergesExistingExclusions() {
        val russianApp = AppItem("Local bank", "ru.sberbankmobile", null)
        val routing = mutableStateOf(AppRoutingSelection(AppRoutingMode.INCLUDE,
            included = setOf("test.browser", russianApp.packageName), excluded = setOf("test.bank")))
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                AppRoutingContent(routing.value, false, apps + russianApp, false, {}, { routing.value = it })
            }
        }
        val list = compose.onNodeWithTag("appRoutingList")
        list.performScrollToKey("ru_apps_preset")
        compose.onNodeWithTag("ruAppsPresetApply").performScrollTo().performClick()
        compose.onNodeWithTag("appRoutingApply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(AppRoutingSelection(AppRoutingMode.INCLUDE, setOf("test.browser"),
                setOf("test.bank")), routing.value)
        }
        list.performScrollToKey("modes")
        compose.onNodeWithTag("appModeSelector").performClick()
        compose.onNodeWithTag("appModeALL").performClick()
        list.performScrollToKey("ru_apps_preset")
        compose.onNodeWithTag("ruAppsPresetApply").performScrollTo().performClick()
        compose.onNodeWithTag("appRoutingApply").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(AppRoutingSelection(AppRoutingMode.EXCLUDE, setOf("test.browser"),
                setOf("test.bank", russianApp.packageName)), routing.value)
        }
        list.performScrollToKey("modes")
        compose.onNodeWithTag("appModeSelector").performClick()
        compose.onNodeWithTag("appModeINCLUDE").performClick()
        list.performScrollToKey("app:test.browser")
        compose.onNodeWithTag("app:test.browser").assertIsOn()
    }

    @Test fun emptySearchAndSelectedOnlyHaveAnExplicitWayBack() {
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                AppRoutingContent(AppRoutingSelection(AppRoutingMode.EXCLUDE), false, apps, false, {}, {})
            }
        }
        val list = compose.onNodeWithTag("appRoutingList")
        list.performScrollToKey("picker")
        compose.onNodeWithTag("appSearch").performTextInput("not-installed")
        list.performScrollToKey("empty")
        compose.onNodeWithText("No applications found. Change your search.").assertIsDisplayed()
        compose.onNodeWithText("Show all applications").performClick()
        list.performScrollToKey("app:test.bank")
        compose.onNodeWithTag("app:test.bank").assertIsDisplayed()
        list.performScrollToKey("picker")
        compose.onNodeWithText("Selected only").performClick()
        list.performScrollToKey("empty")
        compose.onNodeWithText("Nothing selected yet. Show all applications to choose some.").assertIsDisplayed()
    }
}
