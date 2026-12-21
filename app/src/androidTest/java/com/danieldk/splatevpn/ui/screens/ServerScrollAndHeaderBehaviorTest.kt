package com.danieldk.splatevpn.ui.screens

import android.os.Build
import android.os.SystemClock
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
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class ServerScrollAndHeaderBehaviorTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun massiveServerListFastFlingAndGentleHeaderScrollStaySmoothAndStable(): Unit = runBlocking {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeFalse(SplateVpnService.isServiceActive)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }
            .get(EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()) as AppDatabase
        val key = "qa-1500-${UUID.randomUUID()}"
        val subId = "$key-sub"
        val subscription = SubscriptionEntity(subId, "QA 1500 Bulk", "http://127.0.0.1:1/$subId", nodeCount = 1500, autoUpdate = false)
        val nodes = (0 until 1500).map { i ->
            ServerNode(
                id = "$key-$i",
                name = "QA Stress Node ${i.toString().padStart(4, '0')} · US-East",
                protocol = if (i % 2 == 0) "vless" else "vmess",
                address = "198.51.100.${(i % 250) + 1}",
                port = 443 + (i % 100),
                network = "tcp",
                security = "reality",
                ping = ((i % 200) + 20).toLong(),
                rawLink = "vless://00000000-0000-0000-0000-000000000000@198.51.100.1:443?security=reality#Node$i?serverDescription=R0lGODlhAQAB",
                subId = subId,
                subName = "QA 1500 Bulk"
            )
        }
        try {
            settings.completeOnboarding("en", "ru", "global", false)
            settings.setAutoUpdateInterval("off")
            settings.setInitializedPresetSubscriptions(true)
            settings.setAutoConnectOnOpen(false)
            settings.setAutoSelectServer(false)
            settings.restoreFullUiEffects()
            settings.setGlassTransparency(0.35f)
            settings.setUiMode(AppUiMode.PRO)
            settings.setServersListPreferences(
                ServersListPreferences(
                    viewMode = NodeViewMode.ALL.name,
                    filterSubId = null,
                    grouped = true,
                    expandedGroupIds = setOf(subId)
                )
            )
            database.subscriptionDao().insertSubscription(subscription)
            nodes.chunked(400).forEach { database.serverDao().insertServers(it) }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    ViewModelProvider(it)[MainViewModel::class.java].apply {
                        browseServerMode(false)
                        selectTab(AppTab.SERVERS)
                    }
                }
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag("serversPingToggle").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithTag("serverNodesList").fetchSemanticsNodes().isNotEmpty() &&
                        compose.onAllNodesWithText("QA Stress Node 0000 · US-East").fetchSemanticsNodes().isNotEmpty()
                }
                compose.waitForIdle()
                val initialTop = compose.onNodeWithTag("serversPingToggle").fetchSemanticsNode().boundsInRoot.top
                instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
                    try {
                        java.io.File(requireNotNull(app.getExternalFilesDir(null)), "qa-expanded-cards.png").outputStream().use {
                            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                        }
                    } finally {
                        bmp.recycle()
                    }
                }

                // 1. Gentle partial drag downward at top must NOT spring back up to the initial top.
                compose.onNodeWithTag("serverNodesList").performTouchInput {
                    val h = (bottom - top).coerceAtLeast(200f)
                    down(center)
                    moveBy(androidx.compose.ui.geometry.Offset(0f, -minOf(90f, h * 0.14f)), delayMillis = 80L)
                    moveBy(androidx.compose.ui.geometry.Offset(0f, -10f), delayMillis = 120L)
                    up()
                }
                compose.waitForIdle()
                delay(450)
                compose.waitForIdle()
                val afterGentleTop = compose.onNodeWithTag("serversPingToggle").fetchSemanticsNode().boundsInRoot.top
                assertTrue(
                    "Header must stay where dragged on gentle downward scroll (initial=$initialTop, after=$afterGentleTop)",
                    afterGentleTop < initialTop - 15f
                )

                // 2. Rapid aggressive downward flings across 1500+ grouped cards with full glass enabled.
                val flingStart = SystemClock.elapsedRealtime()
                repeat(8) {
                    compose.onNodeWithTag("serverNodesList").performTouchInput {
                        val h = (bottom - top).coerceAtLeast(300f)
                        swipeUp(startY = top + h * 0.85f, endY = top + h * 0.10f, durationMillis = 70L)
                    }
                }
                compose.onNodeWithTag("serverNodesList").performScrollToKey(nodes[1499].id)
                compose.waitForIdle()
                val elapsedGrouped = SystemClock.elapsedRealtime() - flingStart
                android.util.Log.i("ServerScrollStressQA", "1500 grouped fast flings completed in ${elapsedGrouped}ms")

                // 3. Also switch to flat ungrouped 1500-server list, return to top, and fling rapidly.
                compose.onNodeWithTag("serverNodesList").performScrollToKey(nodes.first().id)
                compose.onNodeWithTag("serverNodesList").performTouchInput {
                    val h = (bottom - top).coerceAtLeast(300f)
                    swipeDown(startY = top + h * 0.15f, endY = top + h * 0.80f, durationMillis = 110L)
                }
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Folders").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Folders").performClick()
                compose.waitUntil(5_000) { compose.onAllNodesWithText("List").fetchSemanticsNodes().isNotEmpty() }
                val flatStart = SystemClock.elapsedRealtime()
                repeat(8) {
                    compose.onNodeWithTag("serverNodesList").performTouchInput {
                        val h = (bottom - top).coerceAtLeast(300f)
                        swipeUp(startY = top + h * 0.85f, endY = top + h * 0.10f, durationMillis = 70L)
                    }
                }
                compose.onNodeWithTag("serverNodesList").performScrollToKey(nodes[1499].id)
                compose.waitForIdle()
                val elapsedFlat = SystemClock.elapsedRealtime() - flatStart
                android.util.Log.i("ServerScrollStressQA", "1500 flat fast flings completed in ${elapsedFlat}ms")
                compose.onNodeWithTag("serverCategoryTabs").assertIsDisplayed()
            }
        } finally {
            database.serverDao().deleteServersBySubId(subId)
            database.subscriptionDao().deleteSubscription(subId)
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }
}
