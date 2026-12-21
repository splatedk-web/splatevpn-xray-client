package com.danieldk.splatevpn.vpn

import android.content.Context
import android.content.ContextWrapper
import com.danieldk.splatevpn.data.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class TorBridgeBenchmarkState(val running: Boolean = false, val completed: Int = 0, val total: Int = 0, val failed: Boolean = false)
private class TorProbeCleanupException : IllegalStateException("Tor speed probe could not stop")

/** A small sample of whole Tor circuits, never a download from a bridge's camouflage website. */
@Singleton
class TorBridgeBenchmark @Inject constructor(
    @ApplicationContext private val context: Context,
    private val probes: TorBridgeProbeRepository
) {
    private val gate = Mutex()
    // Candidate and connected-circuit downloads share the same physical bandwidth.
    private val downloads = Semaphore(1)
    private val _state = MutableStateFlow(TorBridgeBenchmarkState())
    val state = _state.asStateFlow()

    private data class StashedWarmSession(
        val context: TorBridgeSpeedContext,
        val settings: TorSettings,
        val speedMbps: Double,
        val stashedAtMs: Long,
        val session: WarmTorSession
    )
    private val warmLock = Any()
    private var stashedWarm: StashedWarmSession? = null
    private val expiryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var expiry: Job? = null

    internal fun consumeWarmSession(settings: TorSettings, network: String): WarmTorSession? {
        val expected = TorBridgeSpeedContext.from(settings, network)
        val now = System.nanoTime() / 1_000_000L
        val current = synchronized(warmLock) {
            val cached = stashedWarm ?: return null
            stashedWarm = null
            expiry?.cancel()
            expiry = null
            cached
        }
        if (now - current.stashedAtMs in 0..45_000L && current.context == expected &&
            current.settings == settings && current.session.bridge in settings.bridges &&
            current.session.process.isAlive) return current.session
        disposeStashed(current.session)
        return null
    }

    private fun stashWarmCandidate(settings: TorSettings, network: String, speedMbps: Double, session: WarmTorSession) {
        val ctx = TorBridgeSpeedContext.from(settings, network)
        val now = System.nanoTime() / 1_000_000L
        val evicted: WarmTorSession?
        synchronized(warmLock) {
            val prev = stashedWarm
            if (prev != null && prev.context == ctx && prev.settings == settings && now - prev.stashedAtMs in 0..45_000L && prev.speedMbps >= speedMbps && prev.session.process.isAlive) {
                evicted = session
            } else {
                evicted = prev?.session
                stashedWarm = StashedWarmSession(ctx, settings, speedMbps, now, session)
                expiry?.cancel()
                expiry = expiryScope.launch {
                    delay(45_000)
                    val expired = synchronized(warmLock) {
                        if (stashedWarm?.session !== session) return@launch
                        stashedWarm = null
                        expiry = null
                        session
                    }
                    disposeStashed(expired)
                }
            }
        }
        evicted?.let(::disposeStashed)
    }

    private fun disposeStashed(session: WarmTorSession) {
        session.outputReader?.cancel()
        runCatching { session.controlSocket.close() }
        runCatching { session.process.destroyForcibly() }
        runCatching { session.socksRelay?.close() }
        runCatching { session.transportLease?.close() }
        runCatching { session.tempDirectory?.deleteRecursively() }
    }

    internal suspend fun confirmConnection(
        settings: TorSettings,
        network: String,
        bridge: String,
        port: Int,
        stillCurrent: () -> Boolean,
        credentials: LocalProxyCredentials? = null
    ) = downloads.withPermit {
        NetworkAccessPolicy.withChecks(context) {
            if (!stillCurrent()) return@withChecks
            val token = probes.cacheGeneration()
            val speed = withProbeClient(port, credentials, timeoutSeconds = 14, ::measureTorDownloadWithFallback)
            if (speed != null && stillCurrent() && NetworkAccessPolicy.physicalNetworkKey(context)?.toString() == network) {
                probes.recordSpeeds(settings, network, mapOf(bridge to speed), token)
            }
        }
    }

    private suspend fun withProbeClient(
        port: Int,
        credentials: LocalProxyCredentials?,
        timeoutSeconds: Long,
        measure: suspend (OkHttpClient) -> Double?
    ): Double? {
        // A client derived from the application singleton would also shut down its dispatcher.
        val base = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        try {
            return measure(LocalProxyAccess.socksClient(base, port, credentials = credentials, requireRunningVpn = false))
        } finally {
            base.connectionPool.evictAll()
            base.dispatcher.executorService.shutdown()
        }
    }

    suspend fun measure(
        settings: TorSettings,
        network: String,
        delays: Map<String, Long>,
        refresh: Boolean = false,
        upstreamSocks: ChainFrontOutbound.LocalSocks? = null
    ): Map<String, Double> =
        gate.withLock { NetworkAccessPolicy.withChecks(context) {
            if (!refresh) probes.speedsFor(settings, network).takeIf { it.isNotEmpty() }?.let { return@withChecks it }
            val candidates = probes.speedCandidates(settings, network, delays)
            if (candidates.isEmpty()) return@withChecks emptyMap()
            val token = probes.cacheGeneration()
            val results = ConcurrentHashMap<String, Double>()
            val fastCount = java.util.concurrent.atomic.AtomicInteger()
            val workers = Semaphore(2)
            _state.value = TorBridgeBenchmarkState(true, 0, candidates.size)
            try {
                withTimeoutOrNull(55_000L) {
                    coroutineScope {
                        candidates.map { bridge -> launch(Dispatchers.IO) { workers.withPermit {
                            try {
                                if (results.size >= 3 && fastCount.get() >= 1) return@withPermit
                                probes.speedProbeStarted(settings, network, bridge)
                                sampleBridge(settings, network, bridge, downloads, upstreamSocks)?.let { mbps ->
                                    results[bridge] = mbps
                                    if (mbps >= 2.0) fastCount.incrementAndGet()
                                    if (NetworkAccessPolicy.physicalNetworkKey(context)?.toString() == network) {
                                        probes.recordSpeeds(settings, network, mapOf(bridge to mbps), token)
                                    }
                                }
                            } catch (error: CancellationException) { throw error
                            } catch (error: TorProbeCleanupException) {
                                android.util.Log.w("TorBenchmark", "Speed sample cleanup failed: transport=${torBridgeTransport(bridge)}, error=${error.message}")
                            } catch (error: Exception) {
                                android.util.Log.w("TorBenchmark", "Speed sample failed: transport=${torBridgeTransport(bridge)}, error=${error.javaClass.simpleName}")
                            } finally { synchronized(_state) { _state.value = _state.value.copy(completed = _state.value.completed + 1) } }
                        } } }.joinAll()
                    }
                }
                currentCoroutineContext().ensureActive()
                if (NetworkAccessPolicy.physicalNetworkKey(context)?.toString() != network) return@withChecks emptyMap()
                _state.value = _state.value.copy(failed = results.isEmpty())
                if (results.isNotEmpty()) probes.speedsFor(settings, network) else emptyMap()
            } finally { _state.value = _state.value.copy(running = false) }
        } }

    private suspend fun sampleBridge(
        settings: TorSettings,
        network: String,
        bridge: String,
        downloads: Semaphore,
        upstreamSocks: ChainFrontOutbound.LocalSocks? = null
    ): Double? {
        // Tor binds a filesystem Unix socket inside this directory. Keep the full path short.
        val name = "tor-speed-${UUID.randomUUID().toString().take(13)}"
        val directory = File(context.cacheDir, name).apply { check(mkdirs()) }
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = context.getSharedPreferences("$name-$key", mode)
        }
        val runtime = TorRuntime(isolated)
        runtime.bridgeTimings = TorBridgeTimings(earlyStallMillis = 8_000)
        var handedOff = false
        try {
            // Only public directory documents are shared. Guard state, cookies and keys stay separate.
            val original = File(context.noBackupFilesDir, "tor/data")
            val data = File(directory, "tor/data").apply { mkdirs() }
            for (file in listOf("cached-microdesc-consensus", "cached-microdescs", "cached-microdescs.new", "cached-certs")) {
                File(original, file).takeIf { it.isFile && it.length() <= 16 * 1024 * 1024 }?.copyTo(File(data, file))
            }
            val port = withTimeoutOrNull(20_000L) { runtime.start(settings.copy(
                bridges = listOf(bridge), selectedBridge = bridge, useBridges = true,
                autoSelectFastestBridge = false, bridgeSelectionMetric = "latency"
            ), initialHandshakeProbe = true, upstreamSocks = upstreamSocks) } ?: run {
                android.util.Log.w("TorBenchmark", "Bootstrap sample budget expired: transport=${torBridgeTransport(bridge)}, progress=${runtime.state.value.progress}%")
                return null
            }
            val speed = downloads.withPermit {
                withProbeClient(port, runtime.socksCredentials, timeoutSeconds = 12) { client ->
                    val first = measureTorDownloadWithFallback(client)
                    // Exit-node isolation (#14): if first circuit is suspiciously slow (< 0.5 Mbps), rotate Exit via NEWNYM and retry once.
                    if (first != null && first < 0.5 && runtime.newIdentity()) {
                        val second = measureTorDownloadWithFallback(client)
                        if (second != null) maxOf(first, second) else first
                    } else first
                }
            }
            // Warm Handoff (#2): stash the live process for the fastest measured bridge so TorRuntime can adopt it without re-bootstrapping.
            if (upstreamSocks == null && speed != null && speed > 0.0 && NetworkAccessPolicy.physicalNetworkKey(context)?.toString() == network) {
                runtime.detachWarmSession(tempDirectory = directory)?.let { session ->
                    stashWarmCandidate(settings, network, speed, session)
                    handedOff = true
                }
            }
            return speed
        } finally {
            withContext(NonCancellable) {
                if (!handedOff) {
                    runtime.stop()
                    if (runtime.hasRunningProcess()) throw TorProbeCleanupException()
                    directory.deleteRecursively()
                }
                context.deleteSharedPreferences("$name-tor_bridge_preference")
            }
        }
    }
}

internal suspend fun measureTorDownloadWithFallback(client: OkHttpClient): Double? {
    // Prefer Tor-friendly binary endpoints first; Cloudflare frequently serves 403/Turnstile to Tor exits.
    val urls = listOf(
        "https://cachefly.cachefly.net/1mb.test",
        "https://speed.cloudflare.com/__down?bytes=524288",
        "https://proof.ovh.net/files/1Mb.dat"
    )
    for (url in urls) {
        val speed = try {
            measureTorDownload(client, url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (speed != null) return speed
    }
    return null
}

internal suspend fun measureTorDownload(client: OkHttpClient,
    url: String = "https://speed.cloudflare.com/__down?bytes=524288"): Double? {
    val caller = currentCoroutineContext()
    val request = Request.Builder().url(url).header("Cache-Control", "no-cache")
        .header("Accept-Encoding", "identity").build()
    return client.newCall(request).awaitConsumedResponse { response ->
        val contentType = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
        if (response.code != 200 || (contentType.isNotEmpty() && contentType != "application/octet-stream" && contentType != "binary/octet-stream"))
            return@awaitConsumedResponse null
        val input = response.body?.byteStream() ?: return@awaitConsumedResponse null
        var started = System.nanoTime()
        val buffer = ByteArray(8192)
        var bytes = 0
        var warmup = 8 * 1024
        val maxMeasureBytes = 512 * 1024 - 8 * 1024
        while (bytes < maxMeasureBytes && System.nanoTime() - started < 4_000_000_000L) {
            caller.ensureActive()
            val remaining = if (warmup > 0) warmup else maxMeasureBytes - bytes
            val count = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (count < 0) break
            if (warmup > 0) {
                warmup -= count
                started = System.nanoTime()
            } else {
                bytes += count
                val elapsedNs = System.nanoTime() - started
                // Early-stop (#15): cut very slow links (< 0.2 Mbps after 1.5s) and fast links (>= 256 KB at > 10 Mbps).
                if (elapsedNs >= 1_500_000_000L && bytes < 38_000) break
                if (bytes >= 256 * 1024 && elapsedNs > 0L && (bytes * 8.0 / elapsedNs * 1000.0) >= 10.0) break
            }
        }
        if (bytes < 16 * 1024) null else bytes * 8.0 / (System.nanoTime() - started).coerceAtLeast(1) * 1000.0
    }
}
