package com.danieldk.splatevpn.ui.screens

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.vpn.SplateVpnService
import com.danieldk.splatevpn.vpn.VpnState
import com.danieldk.splatevpn.vpn.VpnStatusManager
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class UiPolishVerificationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun restorePresetsAppearsAtEndAndDisappearsAfterRestoration() = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val db = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.get(repository) as AppDatabase
        val missing = builtInSubscriptions.single { it.id == com.danieldk.splatevpn.SplateConstants.PRESET_SUB_RKP_BL_ID }
        val previous = db.subscriptionDao().getAllSubscriptionsSync().associateBy { it.id }
        val addedIds = builtInSubscriptions.map { it.id }.filterNot { it in previous }
        val personal = ServerNode("qa-dead-personal", "QA personal node", "vless", "192.0.2.31", 443, ping = -1L)
        try {
            settings.completeOnboarding("en", "international", "global", false)
            settings.setUiMode(AppUiMode.PRO)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoUpdateInterval("off")
            settings.setServersListPreferences(ServersListPreferences(expandedGroupIds = emptySet()))
            db.subscriptionDao().deleteSubscription(missing.id)
            db.subscriptionDao().insertSubscriptions(builtInSubscriptions.filter { it.id != missing.id }.map {
                previous[it.id] ?: SubscriptionEntity(it.id, it.name, it.url, autoUpdate = false)
            })
            db.serverDao().insertServer(personal)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                val restore = compose.onNodeWithTag("restorePresetSubscriptionsBanner")
                val list = compose.onNodeWithTag("serverNodesList")
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("selectServerFolders").fetchSemanticsNodes().isNotEmpty() }
                restore.assertDoesNotExist()
                compose.onNodeWithTag("cleanupDeadPersonalServers").assertDoesNotExist()
                list.performScrollToKey("server_list_bottom")
                restore.performScrollTo().assertIsDisplayed()
                restore.performSemanticsAction(SemanticsActions.OnClick) { it() }
                compose.waitUntil(15_000) { compose.onAllNodesWithTag("restorePresetSubscriptionsBanner").fetchSemanticsNodes().isEmpty() }
                assertTrue(db.subscriptionDao().getSubscriptionById(missing.id) != null)
            }
        } finally {
            (addedIds + missing.id).distinct().forEach { id ->
                if (id !in previous) {
                    db.serverDao().deleteServersBySubId(id)
                    db.subscriptionDao().deleteSubscription(id)
                    db.subscriptionDao().deleteUpdateHistory(id)
                }
            }
            previous[missing.id]?.let { db.subscriptionDao().insertSubscription(it) }
            db.serverDao().deleteServers(listOf(personal.id))
            settings.restorePreferenceSnapshot(before)
        }
    }

    @Test
    fun smartDnsButtonRunsWithConnectedProfileEvenWhenNoServerIsSelected() = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val connected = ServerNode("qa-dns-connected", "Connected profile", "vless", "192.0.2.38", 443,
            uuid = "00000000-0000-0000-0000-000000000038")
        val statusField = MainViewModel::class.java.getDeclaredField("vpnStatusManager").apply { isAccessible = true }
        try {
            settings.completeOnboarding("en", "international", "global", false)
            settings.setUiMode(AppUiMode.PRO)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoUpdateInterval("off")
            settings.setBypassAi(true)
            settings.setAiRoutingMode("dns_vpn")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var viewModel: MainViewModel
                lateinit var status: VpnStatusManager
                scenario.onActivity {
                    viewModel = ViewModelProvider(it)[MainViewModel::class.java]
                    status = statusField.get(viewModel) as VpnStatusManager
                    status.setState(VpnState.CONNECTED)
                    viewModel.selectTab(AppTab.SETTINGS)
                }
                try {
                    val settingsList = compose.onNodeWithTag("settingsList")
                    settingsList.performScrollToKey("category:AI")
                    compose.onNodeWithTag("settingsCategory:AI")
                        .performSemanticsAction(SemanticsActions.OnClick) { it() }
                    compose.waitForIdle()
                    settingsList.performScrollToKey("ai:3")
                    val start = compose.onNode(hasText("Find and apply") or hasText("Подобрать и применить"))
                    start.performScrollTo()
                    start.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick) { it() }
                    compose.waitUntil(10_000) { viewModel.aiDnsSelection.value.error == "vpn_route_missing" }

                    scenario.onActivity {
                        status.connectedServerProfile = connected
                        status.connectedServerId = connected.id
                    }
                    start.performSemanticsAction(SemanticsActions.OnClick) { it() }
                    compose.waitUntil(10_000) { viewModel.aiDnsSelection.value.running }
                    compose.onNode(hasText("Stop selection") or hasText("Остановить подбор"))
                        .performSemanticsAction(SemanticsActions.OnClick) { it() }
                    compose.waitUntil(10_000) { viewModel.aiDnsSelection.value.phase == AiDnsSelectionPhase.CANCELLED }
                } finally {
                    scenario.onActivity {
                        viewModel.cancelAiDnsSelection()
                        status.setState(VpnState.DISCONNECTED)
                    }
                }
            }
        } finally {
            settings.restorePreferenceSnapshot(before)
        }
    }

    @Test
    fun serversScrollSingleReturnAndIgareckLicenseDialogsRenderCleanly() = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
            .get(EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()) as AppDatabase
        val key = "qa-ui-polish-${UUID.randomUUID()}"
        val subIds = (1..5).map { "$key-sub-$it" }
        val subscriptions = subIds.mapIndexed { idx, id ->
            SubscriptionEntity(id, "QA Folder ${idx + 1}", "http://127.0.0.1:1/$id", nodeCount = 16, autoUpdate = false)
        }
        val nodes = subIds.flatMapIndexed { sIdx, subId ->
            (1..16).map { nIdx ->
                ServerNode("$subId-node-$nIdx", "QA Node ${sIdx + 1}-$nIdx", "vless", "127.0.0.1", 21000 + sIdx * 20 + nIdx, subId = subId)
            }
        }
        fun saveScreen(name: String) {
            compose.waitForIdle()
            val dir = requireNotNull(app.getExternalFilesDir(null))
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                try {
                    File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        try {
            settings.completeOnboarding("ru", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(AppUiMode.PRO)
            settings.restoreFullUiEffects()
            settings.setGlassBlurEnabled(false)
            settings.setGlassTransparency(.85f)
            settings.setAppTheme("snow_leopard")
            settings.setAutoUpdateInterval("off")
            settings.setInitializedPresetSubscriptions(true)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoSelectServer(false)
            settings.setServersListPreferences(ServersListPreferences(expandedGroupIds = emptySet()))
            subscriptions.forEach { database.subscriptionDao().insertSubscription(it) }
            database.serverDao().insertServers(nodes)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("serverNodesList").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithTag("serversPingToggle").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("serversPingToggle").assertIsDisplayed()
                compose.onNodeWithTag("selectServerFolders").assertIsDisplayed()
                saveScreen("qa-servers-initial.png")

                // Scroll down past item 0 (staying well above the floating bottom dock) so the header collapses
                repeat(2) {
                    compose.onNodeWithTag("serverNodesList").performTouchInput {
                        val h = (bottom - top).coerceAtLeast(100f)
                        swipeUp(startY = top + h * 0.55f, endY = top + h * 0.10f, durationMillis = 160L)
                    }
                    compose.waitForIdle()
                }
                compose.onNodeWithTag("serverCategoryTabs").assertIsDisplayed()
                saveScreen("qa-servers-scrolled.png")

                // Single return gesture back to the top must reveal the collapsible header immediately
                compose.onNodeWithTag("serverNodesList").performTouchInput {
                    val h = (bottom - top).coerceAtLeast(100f)
                    swipeDown(startY = top + h * 0.12f, endY = top + h * 0.68f, durationMillis = 120L)
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("serversPingToggle").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onNodeWithTag("serversPingToggle").isDisplayed()
                }
                val toggleBounds = compose.onNodeWithTag("serversPingToggle").fetchSemanticsNode().boundsInRoot
                assertTrue("Header toolbar must be fully expanded after one return swipe", toggleBounds.top > 0f && toggleBounds.height > 20f)
                compose.onNodeWithTag("selectServerFolders").assertIsDisplayed()
                saveScreen("qa-servers-back-top.png")

                // Verify Anti-DPI About and Licenses dialogs visually and functionally
                scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].selectTab(AppTab.SETTINGS) }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("settingsList").fetchSemanticsNodes().isNotEmpty() }
                compose.waitForIdle()
                compose.onNodeWithTag("settingsList").performScrollToKey("category:SHARING")
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("settingsCategory:SHARING").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("settingsCategory:SHARING").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("AntiDPI").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("AntiDPI").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("igareckOptions").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("igareckOptions").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) { it() }
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Об Anti-DPI").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Об Anti-DPI").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Лицензии").fetchSemanticsNodes().isNotEmpty() }
                saveScreen("qa-about-root.png")

                compose.onNodeWithText("Лицензии").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Лицензии Anti-DPI").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Igareck AntiDPI · GPL-3.0-or-later").assertIsDisplayed()
                compose.onNodeWithText("Сторонние компоненты и изменения").assertIsDisplayed()
                compose.onNodeWithText("Назад").assertIsDisplayed()
                saveScreen("qa-about-licenses.png")

                compose.onNodeWithText("Igareck AntiDPI · GPL-3.0-or-later").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("GNU General Public License v3").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Назад").assertIsDisplayed()
                saveScreen("qa-about-gpl.png")

                compose.onNodeWithText("Назад").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Лицензии Anti-DPI").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Назад").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Лицензии").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Закрыть").performClick()
                compose.waitForIdle()
            }
        } finally {
            subIds.forEach {
                database.serverDao().deleteServersBySubId(it)
                database.subscriptionDao().deleteSubscription(it)
            }
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    @Test
    fun expandedServerCardsAndScanProgressRenderCleanly() = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
            .get(EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()) as AppDatabase
        val key = "qa-ui-cards-${UUID.randomUUID()}"
        val subId = "$key-sub"
        val subscription = SubscriptionEntity(subId, "QA Visual Folder", "http://127.0.0.1:1/$subId", nodeCount = 6, autoUpdate = false)
        val nodes = (1..6).map { idx ->
            ServerNode("$subId-node-$idx", "QA Frankfurt #$idx", "vless", "127.0.0.1", 22000 + idx, subId = subId, ping = 42L + idx * 7)
        }
        fun saveScreen(name: String) {
            compose.waitForIdle()
            val dir = requireNotNull(app.getExternalFilesDir(null))
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            if (bitmap != null) {
                try {
                    File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        try {
            settings.completeOnboarding("ru", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(AppUiMode.PRO)
            settings.restoreFullUiEffects()
            settings.setGlassBlurEnabled(true)
            settings.setGlassTransparency(.85f)
            settings.setAppTheme("snow_leopard")
            settings.setPingMode("real_delay")
            settings.setChecksWifiOnly(false)
            settings.setAutoUpdateInterval("off")
            settings.setInitializedPresetSubscriptions(true)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoSelectServer(false)
            settings.setServersListPreferences(ServersListPreferences(expandedGroupIds = setOf(subId)))
            database.subscriptionDao().insertSubscription(subscription)
            database.serverDao().insertServers(nodes)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("serverNodesList").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("serverNodesList").performScrollToNode(hasText("QA Frankfurt #1"))
                compose.waitForIdle()
                saveScreen("qa-servers-expanded.png")

                var vm: MainViewModel? = null
                scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
                compose.onNodeWithTag("serverNodesList").performScrollToNode(hasTestTag("folderPing:$subId"))
                compose.onNodeWithTag("folderPing:$subId").performClick()
                compose.waitUntil(5_000) { vm?.isPinging?.value == true }
                compose.onNodeWithTag("jumpToPingFolder").assertIsDisplayed()
                saveScreen("qa-servers-ping-progress.png")
                scenario.onActivity { vm?.cancelPingChecks() }
                compose.waitUntil(5_000) { vm?.isPinging?.value == false }
            }
        } finally {
            database.serverDao().deleteServersBySubId(subId)
            database.subscriptionDao().deleteSubscription(subId)
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    @Test
    fun swipeActionsJumpToSelectedAndFastScrollWorkCleanly(): Unit = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val repo = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
            .get(repo) as AppDatabase
        val previousActiveId = database.serverDao().getSelectedServerSync()?.id
        val key = "qa-gestures-${UUID.randomUUID()}"
        val subId = "$key-sub"
        val sub = SubscriptionEntity(subId, "QA Gesture Folder", "http://127.0.0.1:1/$subId", nodeCount = 30, autoUpdate = false)
        val subNodes = (1..30).map { idx ->
            ServerNode("$subId-n-$idx", "QA Sub Node $idx", "vless", "127.0.0.1", 23000 + idx, subId = subId, isSelected = idx == 30)
        }
        val personalNode = ServerNode("$key-personal-1", "QA Personal Swipe", "vless", "127.0.0.1", 23999, subId = "custom", subName = "Пользовательские")

        try {
            settings.completeOnboarding("ru", settings.getRoutingRegion(), "global", false)
            settings.setUiMode(AppUiMode.PRO)
            settings.setAutoUpdateInterval("off")
            settings.setInitializedPresetSubscriptions(true)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoSelectServer(false)
            settings.setServersListPreferences(ServersListPreferences(grouped = true, expandedGroupIds = setOf("personal")))
            database.subscriptionDao().insertSubscription(sub)
            database.serverDao().insertServers(subNodes + personalNode)
            repo.setActiveServer("$subId-n-30")

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("jumpToSelectedServer").fetchSemanticsNodes().isNotEmpty()
                }
                // 1. Tap floating pill -> expands collapsed folder & scrolls directly to node #30
                compose.onNodeWithTag("jumpToSelectedServer").performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText("QA Sub Node 30").fetchSemanticsNodes().isNotEmpty()
                }

                // 2. Scroll to personal node & center it clear of bottomDockArea via node below -> swipe left deletes with Undo
                compose.onNodeWithTag("serverNodesList").performScrollToNode(hasText("QA Personal Swipe"))
                compose.onNodeWithTag("serverNodesList").performScrollToNode(hasText("QA Sub Node 1"))
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("QA Personal Swipe").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("QA Personal Swipe").performTouchInput {
                    swipeLeft(startX = centerX + 160f, endX = centerX - 180f, durationMillis = 220L)
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("undoDeleteServerAction").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("undoDeleteServerAction").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithText("QA Personal Swipe").fetchSemanticsNodes().isNotEmpty()
                }

                // 3. Scroll shows fast-scroll thumb when >= 18 items exist in list
                compose.onNodeWithTag("serverNodesList").performTouchInput {
                    swipeUp(startY = centerY, endY = top + 60f, durationMillis = 160L)
                }
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("serverFastScrollThumb").fetchSemanticsNodes().isNotEmpty()
                }
            }
        } finally {
            database.serverDao().deleteServersBySubId(subId)
            database.serverDao().deleteServers(listOf(personalNode.id))
            database.subscriptionDao().deleteSubscription(subId)
            previousActiveId?.let { repo.setActiveServer(it) }
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }
}
