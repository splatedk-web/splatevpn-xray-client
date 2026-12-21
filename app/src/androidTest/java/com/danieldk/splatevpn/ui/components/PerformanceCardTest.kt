package com.danieldk.splatevpn.ui.components

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.danieldk.splatevpn.data.AppPerformance
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Rule
import org.junit.Test

class PerformanceCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun refreshAndResetUseLocalSamples() {
        val stats = AppPerformance.stats
        stats.reset()
        stats.start(10)
        stats.success(1234)
        compose.setContent { SplateVPNTheme(languageSetting = "en") { PerformanceCard() } }
        compose.onNodeWithText("1224 ms").assertExists()
        stats.lost(200)
        stats.success(313)
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("113 ms").assertExists()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("1224 ms").assertDoesNotExist()
        compose.onNodeWithText("113 ms").assertDoesNotExist()
    }
}
