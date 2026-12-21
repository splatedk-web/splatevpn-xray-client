package com.danieldk.splatevpn.data

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class NetworkQualityHistoryTest {
    @Test fun learnedMtuAndChecksStayWithTheirPhysicalNetwork() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val store = "test-" + UUID.randomUUID()
        fun open() = com.danieldk.splatevpn.vpn.ConnectionInsights(ctx, store)
        val insights = open()
        try {
            insights.applied("wifi_a", 1340, "custom", 2, 1)
            insights.update(ms = 100)
            insights.update(mtu = 1340)
            insights.resolverSample("google", 50)
            insights.resolverSample("google", null)
            assertEquals(50, insights.resolvers.value.getValue("google").success)
            insights.applied("mobile_12345", 1400, "custom", 0, 0)
            assertTrue(insights.resolvers.value.isEmpty())
            insights.update(ms = 400)
            insights.applied("session_wifi_1", 1280, "custom", 0, 0)
            insights.update(mtu = 1280)
            val copy = open()
            copy.applied("wifi_a", 1340, "custom", 0, 0)
            assertEquals(50, copy.resolvers.value.getValue("google").success)
            assertEquals(1340, copy.history("wifi_a").mtu)
            assertEquals(listOf(400L), copy.history("mobile_12345").samples)
            assertEquals(0, copy.history("session_wifi_1").mtu)
            repeat(50) { insights.note("test", "test") }
            assertEquals(40, insights.events.value.size)
            insights.clear()
            assertTrue(open().history("wifi_a").samples.isEmpty())
        } finally { insights.clear() }
    }

    @Test fun restoringDoesNotRenewProofOrMixNetworksAndProfileEditsClearAllCopies() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "quality-test-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val store = NetworkQualityStore(prefs)
            val tracker = ServerQualityTracker { 600_000L }
            tracker.attachPersistentStore(store)
            tracker.onNetworkChanged(1L, "wifi_a")
            store.updateFragmentProfile("wifi_a", "server", "short")
            tracker.recordSuccess("server", 45L)
            val first = NetworkQualityStore(prefs).snapshotForNetwork("wifi_a").getValue("server")
            assertEquals("short", first.fragmentProfileId)
            tracker.recordFailure("server", FailureReason.TIMEOUT)
            val saved = NetworkQualityStore(prefs).snapshotForNetwork("wifi_a").getValue("server")
            assertEquals(first.lastSuccessWallMs, saved.lastSuccessWallMs)
            tracker.onNetworkChanged(2L, "mobile_12345")
            assertNull(tracker.scoringEngine.observationOf("server"))
            tracker.recordSuccess("server", 210L)
            tracker.onNetworkChanged(3L, "wifi_a")
            val restored = requireNotNull(tracker.scoringEngine.observationOf("server"))
            assertEquals(saved.reliability, restored.reliability, .0001)
            assertEquals(saved.trials, restored.trials)
            assertFalse(tracker.hasFreshSuccess("server", 600_000L))
            assertTrue(tracker.recentLatencies("server").isEmpty())
            tracker.onNetworkChanged(4L, "none")
            tracker.recordSuccess("server", 900L)
            assertEquals(saved, store.snapshotForNetwork("wifi_a").getValue("server"))
            tracker.forget("server")
            val reopened = NetworkQualityStore(prefs)
            assertTrue(reopened.snapshotForNetwork("wifi_a").isEmpty())
            assertTrue(reopened.snapshotForNetwork("mobile_12345").isEmpty())
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
