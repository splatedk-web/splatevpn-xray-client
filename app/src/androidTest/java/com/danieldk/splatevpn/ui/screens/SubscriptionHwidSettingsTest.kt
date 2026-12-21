package com.danieldk.splatevpn.ui.screens

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.danieldk.splatevpn.data.SubscriptionDeviceDefaults
import com.danieldk.splatevpn.data.SubscriptionDeviceProfile
import com.danieldk.splatevpn.data.SubscriptionEntity
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SubscriptionHwidSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val source = "https://private.example/sub/account"
    private val sub get() = SubscriptionEntity("private", "Private", source)

    @Test fun backupMustBeHttpsAndIsSavedSeparately() {
        var saved = ""
        compose.setContent { SplateVPNTheme(languageSetting = "en") {
            SubscriptionDetailsDialog(sub, "24h", {}, { _, url, backup, done ->
                assertEquals(source, url)
                saved = backup
                done(Result.success(Unit))
            }, hwidEnabled = { null }, onHwidChange = { _, _ -> })
        } }
        val input = compose.onNodeWithText("Backup URL (optional)")
        input.performScrollTo().performTextInput("http://backup.example/feed")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        input.performTextReplacement("https://backup.example/feed")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("https://backup.example/feed", saved) }
    }

    @Test fun editingAndCancellingDoesNotChangeTheSavedChoice() {
        var writes = 0
        compose.setContent { SplateVPNTheme(languageSetting = "en") {
            SubscriptionDetailsDialog(sub, "24h", {}, { _, _, _, done -> done(Result.success(Unit)) },
                hwidEnabled = { false }, onHwidChange = { _, _ -> writes++ })
        } }
        compose.onNodeWithTag("subscription_hwid_switch").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertEquals(0, writes) }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(0, writes) }
    }

    @Test fun savePersistsTheChoiceForTheReviewedSourceOnly() {
        var saved: Pair<String, Boolean>? = null
        compose.setContent { SplateVPNTheme(languageSetting = "en") {
            SubscriptionDetailsDialog(sub, "24h", {}, { _, _, _, done -> done(Result.success(Unit)) },
                hwidEnabled = { false }, onHwidChange = { url, enabled -> saved = url to enabled })
        } }
        compose.onNodeWithTag("subscription_hwid_switch").performScrollTo().performClick()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(source to true, saved) }
    }

    @Test fun changingToAnIneligibleSourceHidesBindingAndDoesNotTransferConsent() {
        var writes = 0
        compose.setContent { SplateVPNTheme(languageSetting = "en") {
            SubscriptionDetailsDialog(sub, "24h", {}, { _, _, _, done -> done(Result.success(Unit)) },
                hwidEnabled = { if (it == source) true else null }, onHwidChange = { _, _ -> writes++ })
        } }
        compose.onNodeWithTag("subscription_hwid_switch").assertExists()
        compose.onNode(hasSetTextAction() and hasText(source)).performScrollTo().performTextReplacement("http://private.example/sub/account")
        compose.onNodeWithTag("subscription_hwid_switch").assertDoesNotExist()
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(0, writes) }
    }

    @Test fun enablingHwidShowsOriginalDeviceValuesAndSavesCustomOverrides() {
        val defaults = SubscriptionDeviceDefaults(
            hwid = "11112222333344445555666677778888",
            deviceOs = "Android",
            osVersion = "15",
            deviceModel = "Pixel 8 Pro"
        )
        var savedProfile: SubscriptionDeviceProfile? = null
        compose.setContent {
            SplateVPNTheme(languageSetting = "en") {
                SubscriptionDetailsDialog(
                    sub = sub,
                    autoUpdateInterval = "24h",
                    onDismiss = {},
                    onSave = { _, _, _, done -> done(Result.success(Unit)) },
                    hwidEnabled = { false },
                    loadDeviceDefaults = { defaults },
                    onDeviceProfileChange = { _, profile -> savedProfile = profile }
                )
            }
        }
        compose.onNodeWithTag("subscription_hwid_profile_panel").assertDoesNotExist()
        compose.onNodeWithTag("subscription_hwid_switch").performScrollTo().performClick()
        compose.onNodeWithTag("subscription_hwid_input").performScrollTo().assertTextContains(defaults.hwid)
        compose.onNodeWithTag("subscription_hwid_os_input").performScrollTo().assertTextContains("Android")
        compose.onNodeWithTag("subscription_hwid_os_ver_input").performScrollTo().assertTextContains("15")
        compose.onNodeWithTag("subscription_hwid_model_input").performScrollTo().assertTextContains("Pixel 8 Pro")

        compose.onNodeWithTag("subscription_hwid_input").performScrollTo().performTextReplacement("custom-hwid-9999")
        compose.onNodeWithTag("subscription_hwid_os_input").performScrollTo().performTextReplacement("iOS")
        compose.onNodeWithTag("subscription_hwid_os_ver_input").performScrollTo().performTextReplacement("18.2")
        compose.onNodeWithTag("subscription_hwid_model_input").performScrollTo().performTextReplacement("iPhone 15 Pro")
        compose.onNodeWithTag("subscription_hwid_reset").performScrollTo().assertExists()

        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle {
            assertEquals(
                SubscriptionDeviceProfile(
                    hwid = "custom-hwid-9999",
                    deviceOs = "iOS",
                    osVersion = "18.2",
                    deviceModel = "iPhone 15 Pro"
                ),
                savedProfile
            )
        }
    }
}
