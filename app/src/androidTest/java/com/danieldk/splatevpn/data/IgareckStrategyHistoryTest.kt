package com.danieldk.splatevpn.data

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IgareckStrategyHistoryTest {
    @Test
    fun wifiAndMobileKeepIndependentProfilesAndCheckTimes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "igareck-history-test-${UUID.randomUUID()}"
        val preferences = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        val wifi = IgareckTransport.WIFI
        val mobile = IgareckTransport.CELLULAR
        val day = 86_400_000L
        val firstCheck = 3 * day
        val mobileCheck = firstCheck + 60_000L
        try {
            preferences.edit().putString("tcp_strategy", "T5").putLong("last_strategy_check_ms", firstCheck).commit()
            val history = IgareckStrategyHistory(preferences)
            assertEquals("T5", history.profileFor(wifi))
            assertEquals("T5", history.profileFor(mobile))
            assertTrue(history.isDue(wifi, firstCheck))
            assertTrue(history.isDue(mobile, firstCheck))

            history.recordCheck(wifi, firstCheck, "T2")
            assertTrue(history.isDue(mobile, mobileCheck))
            history.recordCheck(mobile, mobileCheck)
            val reopened = IgareckStrategyHistory(context.getSharedPreferences(file, Context.MODE_PRIVATE))
            assertEquals("T2", reopened.profileFor(wifi))
            assertEquals("T5", reopened.profileFor(mobile))
            assertFalse(reopened.isDue(wifi, firstCheck + day - 1))
            assertTrue(reopened.isDue(wifi, firstCheck + day))
            assertFalse(reopened.isDue(mobile, firstCheck + day))
            assertTrue(reopened.isDue(mobile, mobileCheck + day))

            reopened.saveProfile(mobile, "T3")
            assertEquals("T3", history.profileFor(mobile))
            assertEquals("T2", history.profileFor(wifi))
            assertEquals("T5", history.profileFor(null))
        } finally {
            context.deleteSharedPreferences(file)
        }
    }
}
