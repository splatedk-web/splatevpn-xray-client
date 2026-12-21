package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.BalancerGoal
import com.danieldk.splatevpn.data.BalancerMetric
import com.danieldk.splatevpn.data.BalancerPreferences
import com.danieldk.splatevpn.data.UiPerformanceSettings
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BalancerQuickControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchSummaryReportsTheServiceThatTimedOut() {
        val goals = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE, BalancerGoal.WHATSAPP)
        val timeout = BalancerGoal.WHATSAPP to com.danieldk.splatevpn.data.ServiceVerdict.TIMEOUT
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                BalancerQuickControls(BalancerPreferences(goals = goals), emptyMap(), {},
                    progress = com.danieldk.splatevpn.data.ServiceProgress(goals, 3, 1, mapOf(timeout to 2)))
            }
        }
        compose.onNodeWithTag("balancer_quick_hint")
            .assertTextContains("Checked 3", substring = true)
            .assertTextContains("Matched 1", substring = true)
            .assertTextContains("WhatsApp — timeout (2)", substring = true)
    }

    @Test fun goalAndSpeedSelectionUpdateIndependentlyAndShowDataBudget() {
        val value = mutableStateOf(BalancerPreferences(speedBudgetMiB = 128))
        compose.setContent {
            SplateVPNTheme(themeSetting = "dark", languageSetting = "en",
                performanceSettings = UiPerformanceSettings(animationsEnabled = false)) {
                Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                    BalancerQuickControls(value.value) { value.value = it }
                }
            }
        }
        compose.onNodeWithTag("balancer_goal").performClick()
        compose.onNodeWithTag("balancer_goal_option_1").performClick()
        compose.runOnIdle { assertEquals(setOf(BalancerGoal.TELEGRAM), value.value.goals) }
        compose.onNodeWithTag("balancer_goal_option_1").assertIsSelected()
        compose.onNodeWithTag("balancer_goal_option_2").performClick()
        compose.runOnIdle { assertEquals(setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE), value.value.goals) }
        compose.onNodeWithTag("balancer_goal_option_2").assertIsSelected()
        compose.onNodeWithTag("balancer_goal_option_2").performClick()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("balancer_quick_hint").assertTextContains("MTProto", substring = true)
        compose.onNodeWithTag("balancer_metric").performClick()
        compose.onNodeWithTag("balancer_metric_option_1").assertTextContains("uses data", substring = true).performClick()
        compose.runOnIdle {
            assertEquals(BalancerMetric.DOWNLOAD, value.value.metric)
            assertEquals(setOf(BalancerGoal.TELEGRAM), value.value.goals)
        }
        compose.onNodeWithTag("balancer_quick_hint").assertTextContains("128 MiB", substring = true)
        compose.onNodeWithTag("balancer_metric").performClick()
        compose.onNodeWithTag("balancer_metric_option_2").assertTextContains("Stability").performClick()
        compose.runOnIdle {
            assertEquals(BalancerMetric.STABILITY, value.value.metric)
            assertEquals(setOf(BalancerGoal.TELEGRAM), value.value.goals)
        }
        compose.onNodeWithTag("balancer_quick_hint").assertTextContains("consistent latency", substring = true)
    }

    @Test fun generalClearsMultipleServicesAndCountryCanBeSelected() {
        val value = mutableStateOf(BalancerPreferences(goals = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE)))
        compose.setContent { SplateVPNTheme(languageSetting = "en") {
            Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                BalancerQuickControls(value.value) { value.value = it }
            }
        } }
        compose.onNodeWithTag("balancer_quick_hint").assertTextContains("All selected services must work", substring = true)
        compose.onNodeWithTag("balancer_goal").performClick()
        compose.onNodeWithTag("balancer_goal_option_0").performClick()
        compose.runOnIdle { assertTrue(value.value.goals.isEmpty()) }
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("balancer_country").performClick()
        compose.onNodeWithTag("balancer_country_option_1").performClick()
        compose.runOnIdle { assertTrue(value.value.preferredCountry.isNotBlank()) }
        compose.onNodeWithTag("balancer_quick_hint").assertTextContains("preferred country first", substring = true)
    }

    @Test fun downloadBudgetAndCountryStatusFitOnOneLineAtStandardTextSize() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1f)) {
                SplateVPNTheme(languageSetting = "ru") {
                    Column(Modifier.width(300.dp)) {
                        BalancerQuickControls(
                            value = BalancerPreferences(metric = BalancerMetric.DOWNLOAD, preferredCountry = "FR", speedBudgetMiB = 256),
                            availableCountryCounts = mapOf("DE" to 1),
                            onChange = {}
                        )
                    }
                }
            }
        }
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("balancer_quick_hint")
            .assertTextEquals("До 256 МБ/ч · Нет проверенных серверов")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.single().lineCount)
        assertFalse(results.single().hasVisualOverflow)
    }

    @Test fun narrowLargeTextControlsHaveEqualWidthAndDoNotClipSelectedLabels() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                SplateVPNTheme(themeSetting = "dark", languageSetting = "en",
                    performanceSettings = UiPerformanceSettings(animationsEnabled = false)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        BalancerQuickControls(BalancerPreferences(goals = setOf(BalancerGoal.YOUTUBE_RU))) {}
                    }
                }
            }
        }
        val goal = compose.onNodeWithTag("balancer_goal").fetchSemanticsNode().boundsInRoot
        val metric = compose.onNodeWithTag("balancer_metric").fetchSemanticsNode().boundsInRoot
        assertEquals(goal.width, metric.width, 1f)
        assertTrue("Controls must not overlap, including when stacked for large text", goal.right <= metric.left || goal.bottom <= metric.top)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("YouTube (RU)", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertTrue(results.isNotEmpty())
        assertFalse(results.any { it.hasVisualOverflow })
        compose.onNodeWithTag("balancer_metric").performClick()
        compose.onNodeWithTag("balancer_metric_option_1").assertIsDisplayed()
    }
}
