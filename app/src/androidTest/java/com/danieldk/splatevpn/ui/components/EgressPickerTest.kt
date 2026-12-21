package com.danieldk.splatevpn.ui.components

import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EgressPickerTest {
    @get:Rule val compose = createComposeRule()

    @Test fun multiSelectionSurvivesSearchAndConfirmsOnce() {
        val selected = androidx.compose.runtime.mutableStateOf(emptySet<String>())
        var count = 0
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                EgressPicker(title = "Apps", entries = listOf("Browser", "Player"), id = { it }, search = { it },
                    dismiss = {}, select = { selected.value = selected.value + it },
                    confirm = { SplateTextButton(onClick = { count = selected.value.size }) {
                        Text("Next (${selected.value.size})")
                    } }
                ) { Text(it) }
            }
        }
        compose.onNodeWithText("Browser").performClick()
        compose.onNodeWithTag("egress_search").performTextInput("play")
        compose.onNodeWithText("Player").performClick()
        compose.onNodeWithText("Next (2)").performClick()
        compose.runOnIdle { assertEquals(2, count) }
    }

    @Test fun searchByPackageBeyondFirstEighty() {
        var selected = ""
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                EgressPicker(
                    title = "Apps", entries = (1..150).map { "org.example.app$it" },
                    id = { it }, search = { it }, dismiss = {}, select = { selected = it }
                ) { Text(it) }
            }
        }
        compose.onNodeWithTag("egress_search").performTextInput("APP149")
        compose.onNodeWithText("org.example.app149").performClick()
        compose.runOnIdle { assertEquals("org.example.app149", selected) }
    }
}
