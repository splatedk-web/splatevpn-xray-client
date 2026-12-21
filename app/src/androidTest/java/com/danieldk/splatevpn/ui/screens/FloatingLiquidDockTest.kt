package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.UiPerformanceSettings
import com.danieldk.splatevpn.ui.theme.EnglishAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings
import com.danieldk.splatevpn.ui.theme.resolveThemeColors
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FloatingLiquidDockTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tapWithMicroJitterSelectsTab() {
        val selected = mutableStateOf(AppTab.HOME)
        val strings = EnglishAppStrings()
        compose.setContent {
            val colors = resolveThemeColors("obsidian", isSystemDark = true)
            CompositionLocalProvider(
                LocalAppThemeColors provides colors,
                LocalAppStrings provides strings,
                LocalUiPerformanceSettings provides UiPerformanceSettings(
                    animationsEnabled = false,
                    glassHighlightsEnabled = false
                )
            ) {
                FloatingLiquidDock(
                    currentTab = selected.value,
                    onSelectTab = { selected.value = it },
                    colors = colors,
                    strings = strings
                )
            }
        }

        // Real finger taps almost always produce a small MOVE event before UP.
        compose.onNodeWithTag("mainTab:${AppTab.SETTINGS.name}").performTouchInput {
            down(center)
            moveBy(Offset(2f, 1f), delayMillis = 16)
            up()
        }
        compose.waitForIdle()
        assertEquals(AppTab.SETTINGS, selected.value)
    }

    @Test
    fun horizontalScrubSwitchesTab() {
        val selected = mutableStateOf(AppTab.HOME)
        val strings = EnglishAppStrings()
        compose.setContent {
            val colors = resolveThemeColors("obsidian", isSystemDark = true)
            CompositionLocalProvider(
                LocalAppThemeColors provides colors,
                LocalAppStrings provides strings,
                LocalUiPerformanceSettings provides UiPerformanceSettings(
                    animationsEnabled = false,
                    glassHighlightsEnabled = false
                )
            ) {
                FloatingLiquidDock(
                    currentTab = selected.value,
                    onSelectTab = { selected.value = it },
                    colors = colors,
                    strings = strings
                )
            }
        }

        // The dock is centered and width-limited, while its outer scrim spans the screen.
        val dock = compose.onNodeWithTag("bottomDockArea")
        val origin = dock.fetchSemanticsNode().boundsInRoot.topLeft
        fun tabCenter(tab: AppTab) = compose.onNodeWithTag("mainTab:${tab.name}")
            .fetchSemanticsNode().boundsInRoot.center - origin
        val from = tabCenter(AppTab.HOME)
        val to = tabCenter(AppTab.SETTINGS)
        dock.performTouchInput {
            down(from)
            moveTo(to, delayMillis = 32)
            up()
        }
        compose.waitForIdle()
        assertEquals(AppTab.SETTINGS, selected.value)
    }

    @Test
    fun surroundingDockMarginBlocksPassThroughToContentBelow() {
        val selected = mutableStateOf(AppTab.HOME)
        val behindClicks = mutableIntStateOf(0)
        val strings = EnglishAppStrings()
        compose.setContent {
            val colors = resolveThemeColors("obsidian", isSystemDark = true)
            CompositionLocalProvider(
                LocalAppThemeColors provides colors,
                LocalAppStrings provides strings,
                LocalUiPerformanceSettings provides UiPerformanceSettings(
                    animationsEnabled = false,
                    glassHighlightsEnabled = false
                )
            ) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(120.dp)
                            .testTag("behindDockTarget")
                            .clickable { behindClicks.intValue++ }
                    )
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        FloatingLiquidDock(
                            currentTab = selected.value,
                            onSelectTab = { selected.value = it },
                            colors = colors,
                            strings = strings
                        )
                    }
                }
            }
        }

        // Tap inside the outer horizontal padding of bottomDockArea (outside the dock pill).
        compose.onNodeWithTag("bottomDockArea").performTouchInput {
            down(Offset(4f, centerY))
            up()
        }
        compose.waitForIdle()
        assertEquals("Surrounding dock padding must block touches to views behind it", 0, behindClicks.intValue)
        assertEquals(AppTab.HOME, selected.value)
    }
}
