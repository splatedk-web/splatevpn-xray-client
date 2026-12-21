package com.danieldk.splatevpn.data

import android.net.ConnectivityManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.vpn.BalancerServiceFailoverTest
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Optional live check: native Xray -> local SOCKS peer -> HTTPS geolocation. */
class CandidateExitCountryNativeTest {
    @Test fun swedishNodeWithWorkingManualDelayWinsWhenExitGeolocationIsUnavailable() = runBlocking {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.get(repository) as AppDatabase
        val servers = database.serverDao()
        val subscriptions = database.subscriptionDao()
        val physical = requireNotNull(app.getSystemService(ConnectivityManager::class.java).activeNetwork)
        val suffix = UUID.randomUUID().toString()
        val sponsor = SubscriptionEntity("country-qa-$suffix", "Priority fixture", SplateConstants.PRESET_SUB_SPONSOR_URL, autoUpdate = false)
        val exitLookupHosts = setOf("www.cloudflare.com", "1.1.1.1", "api.country.is")
        val blockedLookups = AtomicInteger()
        try {
            settings.setChecksWifiOnly(false)
            settings.setPersonalFolderEnabled(true)
            settings.setBalancerPreferences(BalancerPreferences(preferredCountry = "SE"))
            BalancerServiceFailoverTest.LocalSocksPeer(physical) { host ->
                val allowed = host !in exitLookupHosts
                if (!allowed) blockedLookups.incrementAndGet()
                allowed
            }.use { swedishPeer ->
                BalancerServiceFailoverTest.LocalSocksPeer(physical).use { fallbackPeer ->
                    val swedish = requireNotNull(LinkParser.parse("socks5://127.0.0.1:${swedishPeer.port}"))
                        .copy(id = "swedish-$suffix", name = "🇸🇪 Швеция")
                    val fallback = requireNotNull(LinkParser.parse("socks5://127.0.0.1:${fallbackPeer.port}"))
                        .copy(id = "fallback-$suffix", name = "Fallback", subId = sponsor.id)
                    val excluded = servers.getAllServersSync().mapTo(hashSetOf()) { it.id }
                    subscriptions.insertSubscription(sponsor)
                    servers.insertServers(listOf(swedish, fallback))
                    assertTrue("Manual Real Delay must reach the Swedish fixture", repository.testRealDelay(swedish) > 0)

                    val selected = repository.autoSelectFastestServer(excluded, commitSelection = false)

                    assertEquals(swedish.id, selected?.id)
                    assertTrue("Auto-selection must attempt exit geolocation", blockedLookups.get() > 0)
                    assertNull(repository.candidateMeasurementSnapshot(listOf(swedish))[swedish.id]?.country)
                    assertEquals("The priority fallback should be unused", 0, fallbackPeer.responses.get())
                }
            }
        } finally {
            servers.deleteServers(listOf("swedish-$suffix", "fallback-$suffix"))
            subscriptions.deleteSubscription(sponsor.id)
            settings.restorePreferenceSnapshot(before)
        }
    }

    @Test fun generalModeMeasuresExitCountryThroughTheCandidateTunnel() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val probes = ServerRepository::class.java.getDeclaredField("probes").apply { isAccessible = true }.get(repository) as ServerProbeRepository
        val physical = requireNotNull(app.getSystemService(ConnectivityManager::class.java).activeNetwork)
        try {
            settings.setChecksWifiOnly(false)
            BalancerServiceFailoverTest.LocalSocksPeer(physical).use { peer ->
                val node = requireNotNull(LinkParser.parse("socks5://127.0.0.1:${peer.port}"))
                val performance = CandidatePerformanceRepository(app, probes, settings)
                val proof = performance.qualify(node, BalancerPreferences())
                assertNotNull("Native tunnel qualification must finish", proof)
                assertNotNull("Live HTTPS trace must provide a valid exit country", ExitCountry.normalize(proof?.country))
                assertTrue("The result must travel through the test SOCKS peer", peer.responses.get() > 0)
                assertTrue(proof!!.goals.isEmpty())
                assertTrue(proof.qualified)
            }
        } finally { settings.restorePreferenceSnapshot(before) }
    }
}
