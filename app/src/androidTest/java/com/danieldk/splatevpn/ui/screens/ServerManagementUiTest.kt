package com.danieldk.splatevpn.ui.screens

import android.graphics.Bitmap
import android.os.Build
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
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ServerManagementUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun proRetapsReturnToTopAndFolderActionsWorkInBothModes() = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val preferences = settings.preferenceSnapshot()
        val needsOnboarding = settings.needsOnboarding.value
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java)
            .serverRepository()
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
            .get(repository) as AppDatabase
        val key = "qa-folders-${UUID.randomUUID()}"
        val bulkId = "$key-bulk"
        val singleId = "$key-single"
        val bulkName = "AAA QA large folder"
        val singleName = "AAB QA small folder"
        val nodes = (0..119).map { index ->
            ServerNode("$key-$index", "QA node ${index.toString().padStart(3, '0')}", "socks", "127.0.0.1", 20000 + index,
                subId = bulkId)
        }
        val single = ServerNode("$key-single-node", "QA subscribed server", "socks", "127.0.0.1", 20120, subId = singleId)
        try {
            settings.completeOnboarding("en", "ru", "global", false)
            settings.setAutoUpdateInterval("off")
            settings.setInitializedPresetSubscriptions(true)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoSelectServer(false)
            settings.setLightUiMode()
            settings.setUiMode(AppUiMode.PRO)
            settings.setServersListPreferences(ServersListPreferences(expandedGroupIds = setOf(bulkId)))
            database.subscriptionDao().insertSubscription(SubscriptionEntity(bulkId, bulkName, "http://127.0.0.1:1/$bulkId", nodeCount = nodes.size, autoUpdate = false))
            database.subscriptionDao().insertSubscription(SubscriptionEntity(singleId, singleName, "http://127.0.0.1:1/$singleId", nodeCount = 1, autoUpdate = false))
            database.serverDao().insertServers(nodes + single)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                waitForTag("selectServerFolders")
                val list = compose.onNodeWithTag("serverNodesList")
                compose.waitUntil(10_000) { compose.onAllNodesWithText(nodes.first().name).fetchSemanticsNodes().isNotEmpty() }
                for (target in listOf("serverCategory:ALL", "mainTab:SERVERS")) {
                    list.performScrollToKey(nodes.last().id)
                    compose.onNodeWithText(nodes.last().name).assertIsDisplayed()
                    compose.onNodeWithTag(target).performClick()
                    waitForTop(target)
                }
                list.performScrollToKey(nodes.last().id)
                compose.onNodeWithTag("mainTab:HOME").performClick()
                compose.waitForIdle()
                compose.onNodeWithTag("mainTab:SERVERS").performClick()
                waitForTop("return to Servers")
                compose.onNodeWithTag("selectServerFolders").assertIsDisplayed().performClick()
                val listAfterReturn = compose.onNodeWithTag("serverNodesList")
                listAfterReturn.performScrollToKey("group_header_$bulkId")
                compose.onNode(hasClickAction() and hasText(bulkName)).performClick()
                listAfterReturn.performScrollToKey("group_header_$singleId")
                compose.onNode(hasClickAction() and hasText(singleName)).performClick()
                compose.onNodeWithTag("disableServerFolders").performClick()
                compose.waitUntil(10_000) { runBlocking { listOf(bulkId, singleId).all { database.subscriptionDao().getSubscriptionById(it)?.enabled == false } } }

                scenario.onActivity { ViewModelProvider(it)[MainViewModel::class.java].setUiMode(AppUiMode.SIMPLE) }
                compose.waitForIdle()
                waitForTag("simpleHomeServerList")
                waitForTag("selectServerFolders")
                compose.waitForIdle()
                compose.onNodeWithTag("selectServerFolders")
                    .performScrollTo()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                waitForTag("serverFolderSelection")
                waitForTag("simpleFolder:sub:$singleId")
                for ((index, title) in listOf(bulkName, singleName).withIndex()) {
                    compose.waitForIdle()
                    compose.onNode(hasClickAction() and hasText(title))
                        .performScrollTo()
                        .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithText("Folders selected: ${index + 1}").fetchSemanticsNodes().isNotEmpty()
                    }
                }
                compose.waitForIdle()
                compose.onNodeWithTag("enableServerFolders")
                    .performScrollTo()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                compose.waitForIdle()
                compose.waitUntil(10_000) { runBlocking { listOf(bulkId, singleId).all { database.subscriptionDao().getSubscriptionById(it)?.enabled == true } } }
                compose.waitUntil(5_000) { compose.onAllNodesWithTag("serverFolderSelection").fetchSemanticsNodes().isEmpty() }

                compose.waitForIdle()
                waitForTag("simpleFolder:sub:$singleId")
                compose.onNode(hasClickAction() and hasText(singleName))
                    .performScrollTo()
                    .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                compose.waitForIdle()
                waitForTag("simpleServerItem:${single.id}")
                val serverNode = compose.onNodeWithTag("simpleServerItem:${single.id}")
                serverNode.performScrollTo()
                compose.waitForIdle()
                serverNode.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Delete").performClick()
                assertNotNull(database.serverDao().getServerById(single.id))
                val directory = requireNotNull(app.getExternalFilesDir(null))
                val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                try {
                    File(directory, "server-management-confirm-qa.png").outputStream().use {
                        screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                } finally {
                    screenshot.recycle()
                }
                compose.onNodeWithTag("confirmServerManagementDelete").performClick()
                compose.waitUntil(10_000) { runBlocking { database.serverDao().getServerById(single.id) == null } }
            }
        } finally {
            for (id in listOf(bulkId, singleId)) {
                database.serverDao().deleteServersBySubId(id)
                database.subscriptionDao().deleteSubscription(id)
            }
            settings.restorePreferenceSnapshot(preferences)
            if (needsOnboarding) settings.showOnboarding()
        }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForTop(action: String) {
        compose.waitUntil("The list returns to the top after $action", 10_000) {
            compose.onAllNodesWithTag("selectServerFolders").fetchSemanticsNodes().isNotEmpty() &&
                compose.onNodeWithTag("selectServerFolders").isDisplayed()
        }
    }
}
