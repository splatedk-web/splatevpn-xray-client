package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.data.AntiDpiAction
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import com.danieldk.splatevpn.vpn.VpnState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AntiDpiHomeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tapActivatesAndLongPressManages() {
        var taps = 0
        var manages = 0
        var action by mutableStateOf(AntiDpiAction.RECONNECT)
        compose.setContent {
            SplateVPNTheme(languageSetting = "ru") {
                Box(Modifier.fillMaxSize().background(Color(0xff090e19)), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VpnStatusBadge(VpnState.CONNECTED, System.currentTimeMillis() - 63000, true, false)
                        AntiDpiChip(action, "T204", { taps++ }, { manages++ })
                    }
                }
            }
        }
        val chip = compose.onNodeWithTag("homeAntiDpiBadge")
        chip.assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, taps); action = AntiDpiAction.BUSY }
        chip.assertIsNotEnabled()
        compose.runOnIdle { action = AntiDpiAction.ACTIVE }
        chip.assertTextContains("T204").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(1, taps); assertEquals(1, manages) }
    }
}
