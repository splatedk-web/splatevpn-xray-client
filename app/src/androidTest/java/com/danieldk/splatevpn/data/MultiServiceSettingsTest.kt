package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class MultiServiceSettingsTest {
    @Test fun legacySingleServiceMigratesAndMultipleServicesSurviveReloadAndBackupDecode() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "multi_service_qa_${java.util.UUID.randomUUID()}_"
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(prefix + name, mode)
        }
        try {
            val raw = context.getSharedPreferences("splate_prefs", Context.MODE_PRIVATE)
            raw.edit().putString("balancer_goal", "TELEGRAM").commit()
            val settings = SettingsManager(context)
            assertEquals(setOf(BalancerGoal.TELEGRAM), settings.getBalancerPreferences().goals)
            val both = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE)
            settings.setBalancerPreferences(BalancerPreferences(goals = both, preferredCountry = "de"))
            val reloaded = SettingsManager(context).getBalancerPreferences()
            assertEquals(both, reloaded.goals)
            assertEquals("DE", reloaded.preferredCountry)
            assertFalse(raw.contains("balancer_goal"))
            val backup = BackupManager.BackupData(settings = mapOf("balancer_goals" to both.map { it.name },
                "balancer_preferred_country" to reloaded.preferredCountry))
            val decoded = BackupValidation.decode(Gson().toJson(backup))
            assertEquals(both, BalancerPreferences.parseGoals((decoded.settings["balancer_goals"] as Collection<*>).filterIsInstance<String>()))
            settings.setBalancerPreferences(reloaded.copy(goals = emptySet()))
            assertTrue(SettingsManager(context).getBalancerPreferences().goals.isEmpty())
        } finally { base.deleteSharedPreferences(prefix + "splate_prefs") }
    }
}
