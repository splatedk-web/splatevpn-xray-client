package com.danieldk.splatevpn.ui.screens

import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.HybridBypassEngine
import com.danieldk.splatevpn.data.IgareckRuntime
import com.danieldk.splatevpn.data.TvSetupPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class TvMainNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private fun activate(tag: String) = compose.onNodeWithTag(tag).performScrollTo()
        .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }

    @Test fun tvAntiDpiHelpDiagnosticsAndRestart() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(isTelevisionDevice(context) && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val settings = (context.applicationContext as SplateApplication).settingsManager
        val previous = settings.getChainProxyConfig()
        assumeTrue(previous.mode == ChainProxyMode.OFF && !IgareckRuntime.status(context).anyRunning)
        settings.completeOnboarding("en", "ru", "global", false)
        settings.setInitializedPresetSubscriptions(true)
        settings.setAutoUpdateInterval("off")
        settings.setAutoConnectOnBoot(false)
        TvSetupPreferences(context).finishOffer()
        fun waitFor(tag: String) = compose.waitUntil(30000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(tag: String) = compose.onNodeWithTag(tag)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        try {
            settings.setChainProxyConfig(previous.copy(engine = HybridBypassEngine.SOCKET_ZERO_ROOT))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor("tvQuickAntiDpi")
                activate("tvQuickAntiDpi")
                waitFor("tvAntiDpiHelp")
                click("tvAntiDpiHelp")
                waitFor("tvAntiDpiDetailsClose")
                compose.onNode(hasText("Which mode should I use?") and hasAnyAncestor(isDialog())).assertExists()
                click("tvAntiDpiDetailsClose")
                click("tvAdbDiagnostics")
                compose.waitUntil(15000) {
                    compose.onAllNodes(hasTestTag("tvAdbExport") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                }
                click("tvAdbExport")
                waitFor("reportSave")
                compose.onNodeWithText("Loopback TCP 5555", substring = true).assertExists()
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                waitFor("tvAntiDpiDetailsClose")
                click("tvAntiDpiDetailsClose")
                click("tvAntiDpiToggle")
                compose.waitUntil(15000) { IgareckRuntime.status(context).socketRunning }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                IgareckRuntime.socketStop()
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                waitFor("tvAntiDpiRestore")
                click("tvAntiDpiRestore")
                compose.waitUntil(15000) { IgareckRuntime.status(context).socketRunning }
                assertEquals(HybridBypassEngine.SOCKET_ZERO_ROOT, settings.getChainProxyConfig().engine)
                compose.waitUntil(10000) { compose.onAllNodesWithTag("tvAntiDpiRestore").fetchSemanticsNodes().isEmpty() }
                click("tvAntiDpiToggle")
                compose.waitUntil(15000) { settings.getChainProxyConfig().mode == ChainProxyMode.OFF &&
                    !IgareckRuntime.status(context).socketRunning }
            }
        } finally {
            IgareckRuntime.socketStop()
            settings.setChainProxyConfig(previous)
        }
    }

    @Test fun tvAppMonitorCanStartAndStopFromRemote() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(isTelevisionDevice(context) && android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val settings = (context.applicationContext as SplateApplication).settingsManager
        settings.completeOnboarding("en", "ru", "global", false)
        settings.setInitializedPresetSubscriptions(true)
        settings.setAutoUpdateInterval("off")
        TvSetupPreferences(context).finishOffer()
        val manager = context.getSystemService(android.app.ActivityManager::class.java)
        @Suppress("DEPRECATION")
        fun running() = manager.getRunningServices(100).any {
            it.service.className == com.danieldk.splatevpn.vpn.TvAppMonitor::class.java.name && it.foreground
        }
        val automation = instrumentation.uiAutomation
        fun grant(mode: String) {
            automation.executeShellCommand("appops set ${context.packageName} GET_USAGE_STATS $mode").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
        }
        val granted = com.danieldk.splatevpn.vpn.TvSystemHelpers.hasUsageStatsPermission(context)
        try {
            if (!granted) grant("allow")
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.waitUntil(30000) { compose.onAllNodesWithTag("tvMainScreen").fetchSemanticsNodes().isNotEmpty() }
                activate("tvPage:SETTINGS")
                activate("tvAutoConnectApps")
                activate("tvMonitorPreset")
                activate("tvMonitorToggle")
                compose.waitUntil(10000) { running() }
                activate("tvMonitorToggle")
                compose.waitUntil(10000) { !running() }
                activate("tvMonitorPreset")
            }
        } finally {
            if (!granted) grant("default")
        }
    }

    @Test fun tvHasRemoteAccessibleBalancerDnsFullSettingsSubscriptionsAndApps() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue("Requires an Android TV image", isTelevisionDevice(context))
        val settings = (context.applicationContext as SplateApplication).settingsManager
        settings.completeOnboarding("en", "ru", "global", false)
        settings.setInitializedPresetSubscriptions(true)
        settings.setAutoUpdateInterval("off")
        settings.setAutoConnectOnBoot(false)
        settings.setAutoSelectServer(false)
        TvSetupPreferences(context).finishOffer()
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(30000) { compose.onAllNodesWithTag("tvMainScreen").fetchSemanticsNodes().isNotEmpty() }
            activate("tvAutoBalancer")
            compose.runOnIdle { assertTrue(settings.isAutoSelectServer()) }
            compose.onNodeWithTag("tvAutoBalancer").assertIsOn()
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(context.cacheDir, "tv-dns-qa-main.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            activate("tvAutoBalancer")
            compose.runOnIdle { assertFalse(settings.isAutoSelectServer()) }
            val previousTheme = settings.getAppTheme()
            activate("tvPalette")
            activate("tvTheme:ocean")
            compose.runOnIdle { assertEquals("ocean", settings.getAppTheme()) }
            settings.setAppTheme(previousTheme)
            val off = settings.getChainProxyConfig().mode == ChainProxyMode.OFF
            if (off) compose.onNodeWithTag("tvQuickAntiDpi").assertTextContains("Off").assertIsNotSelected()
            activate("tvQuickAntiDpi")
            compose.onNodeWithTag("tvAntiDpiToggle").assertIsFocused()
            if (off) compose.onNodeWithTag("tvAntiDpiToggle").assertTextContains("Off").assertIsNotSelected()
            compose.onNodeWithTag("tvPage:CONNECTION").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .performKeyInput { pressKey(Key.DirectionCenter) }
            activate("tvNetworkSettings")
            compose.onNodeWithText("Network and DNS").assertIsDisplayed()
            compose.onNodeWithText("All settings").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5000) { compose.onAllNodesWithTag("settingsCategory:CONNECTION").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("settingsCategory:CONNECTION").assertIsFocused()
            activate("settingsCategory:CONNECTION")
            compose.waitUntil(5000) { compose.onAllNodes(hasText("All settings") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
            // Automation comes first on TV, directly below the back button.
            compose.onNode(isFocused(), useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNodeWithTag("settingsAutoBalancer").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionCenter) }
            compose.runOnIdle { assertTrue(settings.isAutoSelectServer()) }
            activate("settingsAutoBalancer")
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(context.cacheDir, "tv-dns-qa-settings.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            // Sidebar buttons are outside the content list and stay reachable from every section.
            compose.onNodeWithTag("tvPage:SERVERS").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .performKeyInput { pressKey(Key.DirectionCenter) }
            activate("tvManageServers")
            compose.waitUntil(5000) { compose.onAllNodesWithTag("serverCategory:PERSONAL").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("serverCategory:PERSONAL").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("serverCategory:PERSONAL") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("serverCategory:PERSONAL").assertIsSelected()
            compose.onNodeWithTag("tvPage:APPS").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
                .performKeyInput { pressKey(Key.DirectionCenter) }
            activate("tvAppsOpenFull")
            compose.waitUntil(10000) { compose.onAllNodesWithTag("appRoutingList").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("appRoutingList").assertIsDisplayed()
        }
    }
}
