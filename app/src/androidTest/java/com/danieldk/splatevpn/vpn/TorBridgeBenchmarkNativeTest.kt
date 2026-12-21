package com.danieldk.splatevpn.vpn

import android.content.ContextWrapper
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.UUID

class TorBridgeBenchmarkNativeTest {
    @Test fun subscriptionDownloadsSurviveTorSpeedProbeCleanup() = verifySubscriptionDownloads(stopDispatcher = false)

    @Test fun existingSubscriptionsRecoverFromTerminatedDispatcher() = verifySubscriptionDownloads(stopDispatcher = true)

    private fun verifySubscriptionDownloads(stopDispatcher: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val transport = SubscriptionTransport()
        val loopback = InetAddress.getByName("127.0.0.1")
        val listener = ServerSocket(0, 16, loopback)
        val source = launch(Dispatchers.IO) {
            while (isActive) {
                val connection = try {
                    listener.accept()
                } catch (error: SocketException) {
                    if (listener.isClosed) break else throw error
                }
                connection.use { socket ->
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val body = "socks5://127.0.0.1:8080#fixture"
                    socket.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()
                    )
                }
            }
        }
        suspend fun fetch(index: Int) = transport.fetch("http://127.0.0.1:${listener.localPort}/$index", "test")
        try {
            assertTrue(fetch(0).isSuccessful)
            val original = com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient
            if (stopDispatcher) {
                original.dispatcher.executorService.shutdown()
            } else {
                val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
                val benchmark = TorBridgeBenchmark(context, TorBridgeProbeRepository())
                benchmark.confirmConnection(TorSettings(), "test", "127.0.0.1:$closedPort", closedPort, { true })
                assertFalse(original.dispatcher.executorService.isShutdown)
            }

            val results = withTimeout(15_000) {
                (1..10).map { index -> async { fetch(index) } }.awaitAll()
            }
            assertEquals(10, results.count { it.isSuccessful && it.content.endsWith("#fixture") })
            val recovered = com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient
            assertFalse(recovered.dispatcher.executorService.isShutdown)
            assertSame(original.connectionPool, recovered.connectionPool)
            if (stopDispatcher) assertNotSame(original.dispatcher, recovered.dispatcher)
        } finally {
            listener.close()
            source.cancelAndJoin()
        }
    }

    @Test fun cancellingParallelBridgeMeasurementsStopsEveryTorChild() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "tb-${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
            override fun getCacheDir() = directory
        }
        val listeners = List(3) { ServerSocket(0) }
        val probes = TorBridgeProbeRepository()
        val benchmark = TorBridgeBenchmark(context, probes)
        val settings = TorSettings(useBridges = true, bridgeSelectionMetric = "speed", bridges = listeners.mapIndexed { index, server ->
            "127.0.0.1:${server.localPort} " + ("%040x".format(index + 1))
        })
        val network = NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none"
        val task = async(Dispatchers.IO) { benchmark.measure(settings, network, emptyMap()) }
        try {
            suspend fun awaitPids(): List<Int> {
                while (true) {
                    val found = context.cacheDir.listFiles().orEmpty().mapNotNull { worker ->
                        runCatching { File(worker, "tor/tor.pid").readText().trim().toIntOrNull() }.getOrNull()
                    }
                    if (found.size == 2) return found
                    check(task.isActive) { "Benchmark stopped before starting parallel Tor processes" }
                    delay(25)
                }
            }
            val pids = withTimeout(12_000) { awaitPids() }
            task.cancelAndJoin()
            assertFalse(benchmark.state.value.running)
            assertTrue(probes.bridgeSpeeds.value.isEmpty())
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("tor-speed-") })
            pids.forEach { pid ->
                try { Os.kill(pid, 0); fail("A cancelled speed measurement left a Tor process alive") }
                catch (error: ErrnoException) { assertEquals(OsConstants.ESRCH, error.errno) }
            }
        } finally {
            task.cancelAndJoin(); listeners.forEach { it.close() }; directory.deleteRecursively()
        }
    }

    @Test fun livePublicBridgeSpeedsWhenExplicitlyRequested() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("run_live_tor_speed") == "true")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "tl-${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
            override fun getCacheDir() = directory
        }
        try {
            val document = SubscriptionTransport().fetch(TOR_TOP100_SUBSCRIPTION, "SplateVPN/TorDiagnostic")
            assertTrue("Public bridge list unavailable", document.isSuccessful)
            val bridges = TorConfigParser.parseSubscription(document.content).bridges
            val settings = TorSettings(useBridges = true, bridges = bridges, bridgeSelectionMetric = "speed")
            val network = NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none"
            val probes = TorBridgeProbeRepository()
            val delays = probes.probeBridges(bridges, totalBudgetMs = 1800)
            val benchmark = TorBridgeBenchmark(context, probes)
            val results = benchmark.measure(settings, network, delays)
            android.util.Log.i("TorLiveSpeed", "sampled=${results.size}; mbps=${results.values}")
            assertTrue("No full Tor circuit completed the speed sample on this route", results.isNotEmpty())
            fun sampleCount(): Int {
                val history = TorBridgeProbeRepository::class.java.getDeclaredField("speedHistory")
                    .apply { isAccessible = true }.get(probes)
                synchronized(history) {
                    val samples = history.javaClass.getDeclaredField("samples").apply { isAccessible = true }
                        .get(history) as Map<*, *>
                    return samples.values.sumOf { (it as List<*>).size }
                }
            }
            val before = sampleCount()
            val runtime = TorRuntime(context, torBridgeProbeRepository = probes, torBridgeBenchmark = benchmark)
            try {
                withTimeout(120_000) { runtime.start(settings) }
                withTimeout(20_000) { while (sampleCount() <= before) delay(100) }
                assertEquals(TorPhase.RUNNING, runtime.state.value.phase)
                android.util.Log.i("TorLiveSpeed", "Connected circuit added a speed observation")
            } finally {
                withContext(NonCancellable) { runtime.stop() }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun speedModeStillBenchmarksEvenWhenPreviousLatencyBridgeIsCached() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ts-${UUID.randomUUID().toString().take(8)}"
        val directory = File(app.cacheDir, name).apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
            override fun getCacheDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
        }
        val listeners = List(2) { ServerSocket(0) }
        val bridges = listeners.mapIndexed { index, server ->
            "127.0.0.1:${server.localPort} " + ("%040x".format(index + 1))
        }
        val probes = TorBridgeProbeRepository()
        val benchmark = TorBridgeBenchmark(context, probes)
        val runtime = TorRuntime(context, torBridgeProbeRepository = probes, torBridgeBenchmark = benchmark)
        val netKey = NetworkAccessPolicy.physicalNetworkKey(context)?.toString() ?: "none"
        context.getSharedPreferences("tor_bridge_preference", android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("successful_bridge_hash", TorBridgeSelection.fingerprint(bridges.first()))
            .putString("successful_bridge_network", netKey)
            .putLong("successful_bridge_at", System.currentTimeMillis())
            .commit()
        val settings = TorSettings(useBridges = true, bridgeSelectionMetric = "speed", bridges = bridges)
        val benchmarkStarted = async(Dispatchers.Default) {
            withTimeout(10_000) {
                while (!benchmark.state.value.running) delay(20)
                true
            }
        }
        val start = launch(Dispatchers.IO) { runCatching { runtime.start(settings) } }
        try {
            assertTrue("Speed mode must not skip benchmarking just because a prior bridge exists", benchmarkStarted.await())
        } finally {
            benchmarkStarted.cancelAndJoin()
            start.cancelAndJoin()
            withContext(NonCancellable) { runtime.stop() }
            listeners.forEach { it.close() }
            directory.deleteRecursively()
            app.deleteSharedPreferences("$name-tor_bridge_preference")
        }
    }
}
