package com.danieldk.splatevpn.data

import android.content.Context
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateApplication
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class AuditRegressionTest {
    private fun app() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as SplateApplication
    private fun repository(app: SplateApplication) = EntryPointAccessors.fromApplication(app,
        SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
    private fun probes(repository: ServerRepository) = ServerRepository::class.java.getDeclaredField("probes")
        .apply { isAccessible = true }.get(repository) as ServerProbeRepository

    @Suppress("UNCHECKED_CAST")
    @Test fun changingTunnelSettingsRevokesQuickAndStandbyProofs(): Unit = runBlocking {
        val app = app()
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val probes = probes(repository(app))
        val node = ServerNode("config-${UUID.randomUUID()}", "Fixture", "socks", "127.0.0.1", 9)
        val state = ServerProbeRepository::class.java.getDeclaredField("_verifiedDelays")
            .apply { isAccessible = true }.get(probes) as MutableStateFlow<Map<String, VerifiedServerDelay>>
        val previous = state.value
        try {
            settings.setChecksWifiOnly(false)
            val network = requireNotNull(probes.currentNetworkKey())
            val now = System.currentTimeMillis()
            state.value = previous + (node.id to VerifiedServerDelay(QuickServerSelection.profile(node),
                50, now, network, settings.probeConfiguration()))
            assertTrue(probes.hasFreshTunnelProof(node))
            settings.setTlsFragmentEnabled(!settings.isTlsFragmentEnabled())
            assertFalse(probes.hasFreshTunnelProof(node))
            assertTrue(QuickServerSelection.candidates(listOf(node), state.value, QuickServerSource.ALL,
                now, network, settings.probeConfiguration()) { true }.isEmpty())
        } finally {
            state.value = previous
            settings.restorePreferenceSnapshot(before, rescheduleUpdates = false)
        }
    }

    @Test fun queuedSuccessCannotPublishProofForChangedTunnelSettings(): Unit = runBlocking {
        val app = app()
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        val repository = repository(app)
        val probes = probes(repository)
        val database = ServerRepository::class.java.getDeclaredField("database")
            .apply { isAccessible = true }.get(repository) as AppDatabase
        val node = ServerNode("config-race-${UUID.randomUUID()}", "Fixture", "socks", "127.0.0.1", 9)
        val release = CompletableDeferred<Unit>()
        var blocker: Job? = null
        var success: Job? = null
        try {
            settings.setChecksWifiOnly(false)
            database.serverDao().insertServer(node)
            val configuration = settings.probeConfiguration()
            val network = requireNotNull(probes.currentNetworkKey())
            val entered = CompletableDeferred<Unit>()
            blocker = launch(Dispatchers.IO) { database.withTransaction { entered.complete(Unit); release.await() } }
            withTimeout(5000) { entered.await() }
            success = launch(Dispatchers.IO) { probes.recordTunnelSuccess(node, 50, configuration, network) }
            delay(200)
            assertTrue(success.isActive)
            settings.setTlsFragmentEnabled(!settings.isTlsFragmentEnabled())
            release.complete(Unit)
            withTimeout(5000) { success.join(); blocker.join() }
            assertFalse(probes.hasFreshTunnelProof(node))
            assertFalse(probes.verifiedDelays.value.containsKey(node.id))
        } finally {
            withContext(NonCancellable) {
                release.complete(Unit)
                success?.cancelAndJoin(); blocker?.cancelAndJoin()
                database.serverDao().deleteServer(node.id)
                probes.invalidateServerQuality(node.id)
                settings.restorePreferenceSnapshot(before, rescheduleUpdates = false)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun explicitRefreshRetriesMissingCountryWithoutRepeatingServiceOrSpeedChecks(): Unit = runBlocking {
        val app = app()
        val settings = app.settingsManager
        val before = settings.preferenceSnapshot()
        try {
            settings.setChecksWifiOnly(false)
            settings.setChainProxyConfig(ChainProxyConfig())
            val performance = CandidatePerformanceRepository(app, probes(repository(app)), settings)
            val requests = AtomicInteger()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                assertEquals("/cdn-cgi/trace", chain.request().url.encodedPath)
                requests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("ip=203.0.113.1\nloc=DE\n".toResponseBody()).build()
            }.build()
            CandidatePerformanceRepository::class.java.getDeclaredField("baseProbeClient\$delegate")
                .apply { isAccessible = true }.set(performance, lazy { client })
            val node = ServerNode("country-${UUID.randomUUID()}", "Fixture", "socks", "127.0.0.1", 9)
            val prefs = BalancerPreferences(goals = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE), metric = BalancerMetric.DOWNLOAD)
            val cached = CandidateMeasurement(QuickServerSelection.profile(node),
                requireNotNull(probes(repository(app)).currentNetworkKey()), performance.configuration(),
                System.currentTimeMillis() - 1000, prefs.goals, true, downloadMbps = 12.0)
            val state = CandidatePerformanceRepository::class.java.getDeclaredField("_measurements")
                .apply { isAccessible = true }.get(performance) as MutableStateFlow<Map<String, CandidateMeasurement>>
            state.value = mapOf(node.id to cached)
            val refreshed = requireNotNull(performance.qualify(node, prefs, refreshCountry = true))
            assertEquals("DE", refreshed.country)
            assertEquals(cached.checkedAt, refreshed.checkedAt)
            assertEquals(cached.downloadCheckedAt, refreshed.downloadCheckedAt)
            assertEquals(cached.downloadMbps, refreshed.downloadMbps)
            assertEquals(1, requests.get())
            performance.qualify(node, prefs, refreshCountry = true)
            assertEquals(1, requests.get())
        } finally { settings.restorePreferenceSnapshot(before, rescheduleUpdates = false) }
    }

    @Test fun recoveryRejectsMalformedTypesBeforeNewSettingsGettersRun() {
        val app = app()
        val name = "audit-regression-${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val directory = File(app.noBackupFilesDir, "settings-recovery/$name")
        val recovery = SettingsRecovery(app, name)
        try {
            val good = mapOf("balancer_goals" to setOf("TELEGRAM", "YOUTUBE"),
                "balancer_preferred_country" to "DE", "vpn_mtu" to 1500, "chain_proxy_socks_port" to 1080)
            directory.mkdirs()
            File(directory, "last-good.json").writeText(PreferenceValues.encode(good))
            prefs.edit().putString("balancer_goals", "TELEGRAM").putInt("balancer_preferred_country", 1)
                .putString("vpn_mtu", "invalid").putString("chain_proxy_socks_port", "invalid").commit()
            val restored = recovery.open(prefs)
            assertEquals(good, restored.all)
            assertEquals(setOf("TELEGRAM", "YOUTUBE"), restored.getStringSet("balancer_goals", null))
            assertEquals("DE", restored.getString("balancer_preferred_country", ""))
            assertEquals(1500, restored.getInt("vpn_mtu", 1400))
            assertEquals(true, recovery.notice.value?.recovered)
        } finally {
            recovery.close()
            app.deleteSharedPreferences(name)
            directory.deleteRecursively()
        }
    }
}
