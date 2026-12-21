package com.danieldk.splatevpn.data

import android.app.Notification
import android.app.NotificationManager
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateApplication
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SubscriptionAlertsTest {
    @Test fun deliversOncePerThresholdAndResetsAfterRenewal() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val manager = app.getSystemService(NotificationManager::class.java)!!
        assumeTrue(manager.areNotificationsEnabled())
        val id = UUID.randomUUID().toString()
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(id + name, mode)
        }
        val now = System.currentTimeMillis() / 1000
        val sub = SubscriptionEntity(id, "Test", "https://test.invalid/secret", uploadBytes = 80, totalBytes = 100, expireTimestamp = now + 3600)
        fun check(row: SubscriptionEntity) {
            SubscriptionAlerts.checkSubscriptions(context, app.settingsManager, listOf(row))
            Thread.sleep(450)
        }
        fun notifications() = manager.activeNotifications.filter { it.tag?.endsWith(id) == true }
        fun quota() = notifications().single { it.tag == "quota:$id" }
        try {
            check(sub)
            assertEquals(2, notifications().size)
            val first = quota()
            assertTrue(first.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("80%"))
            check(sub)
            assertEquals(first.postTime, quota().postTime)
            check(sub.copy(uploadBytes = 96))
            assertTrue(quota().notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("95%"))
            check(sub.copy(uploadBytes = 1, expireTimestamp = now + 30 * 86400))
            assertTrue(notifications().isEmpty())
            check(sub.copy(expireTimestamp = now - 1))
            assertEquals("expiry:$id", notifications().single().tag)
        } finally {
            manager.cancel("quota:$id", 1)
            manager.cancel("expiry:$id", 1)
            app.deleteSharedPreferences(id + "subscription_alerts")
        }
    }
}
