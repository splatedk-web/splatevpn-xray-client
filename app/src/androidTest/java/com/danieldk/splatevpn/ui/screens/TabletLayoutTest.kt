package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.AppRoutingMode
import com.danieldk.splatevpn.data.AppRoutingSelection
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TabletLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun railFollowsVerticalDragAndTap() {
        val selected = mutableStateOf(AppTab.HOME)
        compose.setContent {
            SplateVPNTheme(themeSetting = "dark", languageSetting = "ru") {
                TabletNavigationRail(selected.value, AppTab.entries) { selected.value = it }
            }
        }
        compose.onNodeWithTag("mainNavigationRail").performTouchInput {
            down(Offset(centerX, height * 0.12f))
            moveTo(Offset(centerX, height * 0.88f), delayMillis = 48)
            up()
        }
        compose.onNodeWithTag("mainTab:SETTINGS").assertIsSelected()
        compose.onNodeWithTag("mainTab:SERVERS").performClick().assertIsSelected()
    }

    @Test fun navigationUsesAvailableWindowSpace() {
        assertEquals(MainWindowLayout.Compact, mainWindowLayout(412.dp, 820.dp))
        assertEquals(MainWindowLayout.Compact, mainWindowLayout(940.dp, 380.dp))
        assertEquals(MainWindowLayout.Rail, mainWindowLayout(800.dp, 1200.dp))
        assertEquals(MainWindowLayout.TwoPane, mainWindowLayout(920.dp, 600.dp))
    }

    @Test fun homeReflowsAndServerScrollingKeepsConnectionVisible() {
        val layout = mutableStateOf(MainWindowLayout.Compact)
        compose.setContent {
            CompositionLocalProvider(LocalMainWindowLayout provides layout.value) {
                HomePanels(
                    connection = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("connection")) },
                    servers = { Box(Modifier.fillMaxWidth().height(2000.dp).testTag("servers")) },
                    telemetry = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("telemetry")) },
                    tools = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("tools")) }
                )
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertEquals(bounds("connection").bottom, bounds("servers").top)
        assertEquals(bounds("servers").bottom, bounds("telemetry").top)
        compose.runOnIdle { layout.value = MainWindowLayout.TwoPane }
        assertTrue(bounds("connection").right < bounds("servers").left)
        assertEquals(bounds("connection").bottom, bounds("telemetry").top)
        compose.onNodeWithTag("tools").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("connection").assertIsDisplayed()
    }

    @Test fun shortTabletPanelsUseTheViewportAndIdleLabelIsNeutral() {
        compose.setContent {
            SplateVPNTheme(languageSetting = "ru") {
                CompositionLocalProvider(LocalMainWindowLayout provides MainWindowLayout.TwoPane) {
                    Box(Modifier.testTag("homeViewport")) {
                        HomePanels(
                            connection = {
                                VpnStatusBadge(com.danieldk.splatevpn.vpn.VpnState.DISCONNECTED,
                                    0L, false, false, modifier = Modifier.testTag("idle"))
                                Box(Modifier.weight(1f))
                            },
                            servers = { Box(Modifier.fillMaxWidth().height(52.dp).testTag("filters")) },
                            telemetry = { Box(Modifier.fillMaxWidth().height(60.dp).testTag("metrics")) },
                            tools = { Box(Modifier.weight(1f)); Box(Modifier.fillMaxWidth().height(60.dp).testTag("toolBottom")) }
                        )
                    }
                }
            }
        }
        // Tablet content has its own density. Compare all coordinates in root pixels.
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val viewport = bounds("homeViewport")
        val limit = with(compose.density) { 32.dp.toPx() }
        assertTrue(bounds("idle").top - viewport.top in 0f..limit)
        assertTrue(bounds("filters").top - viewport.top in 0f..limit)
        assertTrue(viewport.bottom - bounds("metrics").bottom in 0f..limit)
        assertTrue(viewport.bottom - bounds("toolBottom").bottom in 0f..limit)
        compose.onNodeWithText("Ожидание").assertIsDisplayed()
    }

    @Test fun pendingAppActionsStayInTheFiltersPane() {
        compose.setContent {
            SplateVPNTheme(languageSetting = "ru") {
                CompositionLocalProvider(LocalMainWindowLayout provides MainWindowLayout.TwoPane) {
                    AppRoutingContent(
                        saved = AppRoutingSelection(AppRoutingMode.EXCLUDE),
                        isConnected = false,
                        apps = listOf(AppItem("Browser", "test.browser", null)),
                        isLoadingApps = false,
                        onRefresh = {},
                        onApply = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("app:test.browser").performClick()
        val apply = compose.onNodeWithTag("appRoutingApply").assertIsDisplayed().getUnclippedBoundsInRoot()
        val list = compose.onNodeWithTag("appRoutingList").getUnclippedBoundsInRoot()
        assertTrue(apply.right <= list.left)
    }
}
