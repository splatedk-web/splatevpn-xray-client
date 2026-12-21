package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsSchemaContractTest {
    @Test fun notificationKeysAreCheckedBeforeTheirDelegatedGettersRun() {
        NotificationPreferences.keys.forEach { assertEquals("Boolean", SettingsRecovery.expectedTypes[it]) }
    }

    @Test fun everyLiteralTypedGetterHasTheSameRecoveryType() {
        val relative = "src/main/java/com/danieldk/splatevpn/data/SettingsManager.kt"
        val source = listOf(File(relative), File("app/$relative")).first { it.isFile }.readText()
        val getters = Regex("prefs\\.get(StringSet|String|Boolean|Int|Long|Float)\\(\\s*\"([^\"$]+)\"")
            .findAll(source).toList()
        assertTrue("The source contract must actually inspect the getters", getters.size > 80)
        getters.forEach { match ->
            assertEquals("Recovery type for ${match.groupValues[2]}", match.groupValues[1],
                SettingsRecovery.expectedTypes[match.groupValues[2]])
        }
    }
}
