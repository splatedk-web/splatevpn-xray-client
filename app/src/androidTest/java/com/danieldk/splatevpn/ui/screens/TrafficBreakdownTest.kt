package com.danieldk.splatevpn.ui.screens

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.TrafficDay
import com.danieldk.splatevpn.data.TrafficDetails
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test

class TrafficBreakdownTest {
    @get:Rule val compose = createComposeRule()

    @Test fun switchesPeriodsAndMetrics() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val details = TrafficDetails(app)
        compose.setContent {
            SplateVPNTheme(languageSetting = "ru") {
                TrafficStatisticsSheet(listOf(TrafficDay(LocalDate.now(), 1000000, 500000, 60000)), {}, {}, details)
            }
        }
        compose.onNodeWithText("Неделя").performClick()
        compose.onNodeWithText("Итоги недели").assertExists()
        compose.onNodeWithText("Задержка").performScrollTo().performClick()
        compose.onNodeWithText("Сеансы").performScrollTo().performClick()
        compose.onNodeWithText("Детализация соединений").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Месяц").performScrollTo().performClick()
        compose.onNodeWithText("Итоги месяца").assertExists()
    }
}
