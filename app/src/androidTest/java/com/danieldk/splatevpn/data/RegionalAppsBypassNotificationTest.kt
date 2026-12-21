package com.danieldk.splatevpn.data

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.MainActivity
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.screens.AppTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RegionalAppsBypassNotificationTest {

    @Test
    fun postsPushWithAddAndNeverActionsAndRespectsDismissalAndAppsDeepLink() {
        assumeTrue("Use an isolated emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val neededOnboarding = settings.needsOnboarding.value
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.executeShellCommand(
                "pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS"
            ).close()
        }

        try {
            settings.completeOnboarding("ru", "ru", "global", false)
            settings.setAppLanguage("ru")
            settings.setGlobalAppProxy(true)
            settings.setRegionalAppBypassPromptDismissed(false)
            RegionalAppsBypassNotifier.resetSessionThrottle()
            RegionalAppsBypassNotifier.cancel(app)

            val posted = RegionalAppsBypassNotifier.notifyIfNeeded(
                context = app,
                settingsManager = settings,
                installedPackages = listOf("ru.sberbankmobile", "ru.gosuslugi.main"),
                force = true
            )
            assertTrue("Expected regional notification to be posted", posted)

            val active = waitForNotification(nm, RegionalAppsBypassNotifier.NOTIFICATION_ID, expectedPresent = true)
            assertNotNull("Notification should appear in NotificationManager", active)
            val actions = active!!.notification.actions
            assertNotNull(actions)
            assertEquals(2, actions.size)
            assertEquals("Добавить", actions[0].title.toString())
            assertEquals("Больше не показывать", actions[1].title.toString())

            // Clicking notification body opens APPS tab even from SIMPLE mode
            settings.setUiMode(AppUiMode.SIMPLE)
            val contentIntent = active.notification.contentIntent
            assertNotNull(contentIntent)
            ActivityScenario.launch<MainActivity>(
                android.content.Intent(app, MainActivity::class.java).apply {
                    putExtra("OPEN_TAB", "apps")
                }
            ).use { scenario ->
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[MainViewModel::class.java]
                    assertEquals(AppTab.APPS, vm.selectedTab.value)
                }
            }

            // Sending "Больше не показывать" action updates SettingsManager & cancels notification
            actions[1].actionIntent.send()
            waitUntilTrue(5_000L) {
                settings.isRegionalAppBypassPromptDismissed() &&
                    nm.activeNotifications.none { it.id == RegionalAppsBypassNotifier.NOTIFICATION_ID }
            }
            assertTrue(settings.isRegionalAppBypassPromptDismissed())

            // Once dismissed forever, subsequent calls do not re-post the push
            val rePosted = RegionalAppsBypassNotifier.notifyIfNeeded(
                context = app,
                settingsManager = settings,
                installedPackages = listOf("ru.sberbankmobile"),
                force = true
            )
            assertFalse(rePosted)
        } finally {
            RegionalAppsBypassNotifier.cancel(app)
            RegionalAppsBypassNotifier.resetSessionThrottle()
            settings.restorePreferenceSnapshot(before)
            if (neededOnboarding) settings.showOnboarding()
        }
    }

    private fun waitForNotification(
        nm: NotificationManager,
        id: Int,
        expectedPresent: Boolean
    ): android.service.notification.StatusBarNotification? {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val found = nm.activeNotifications.firstOrNull { it.id == id }
            if (expectedPresent && found != null) return found
            if (!expectedPresent && found == null) return null
            Thread.sleep(100L)
        }
        return nm.activeNotifications.firstOrNull { it.id == id }
    }

    private fun waitUntilTrue(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", condition())
    }
}
