package com.danieldk.splatevpn.data

import android.os.SystemClock
import android.util.Log
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.vpn.VpnState
import com.danieldk.splatevpn.vpn.VpnStatusManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class SpeedtestError { VPN_REQUIRED, VPN_CHANGED, TIMEOUT, DNS, NETWORK, INVALID_SAMPLE }

enum class SpeedtestPhase { PING, DOWNLOAD }

data class LatencySummary(val pingMs: Long, val jitterMs: Long)

sealed class SpeedtestState {
    data object Idle : SpeedtestState()
    data class Running(
        val progress: Float,
        val currentMbps: Float,
        val downloadedBytes: Long,
        val samples: List<Float> = emptyList(),
        val phase: SpeedtestPhase = SpeedtestPhase.DOWNLOAD,
        val pingMs: Long = -1L,
        val jitterMs: Long = -1L,
        val peakMbps: Float = 0f
    ) : SpeedtestState()
    data class Completed(
        val downloadMbps: Float,
        val pingMs: Long,
        val totalBytes: Long,
        val durationSeconds: Double,
        val endpoint: String,
        val samples: List<Float>,
        val jitterMs: Long = -1L,
        val peakMbps: Float = downloadMbps
    ) : SpeedtestState()
    data class Error(val reason: SpeedtestError) : SpeedtestState()
}

@Singleton
class SpeedtestManager @Inject constructor(private val vpnStatusManager: VpnStatusManager) {
    private val _testState = MutableStateFlow<SpeedtestState>(SpeedtestState.Idle)
    val testState = _testState.asStateFlow()
    val isRunning get() = _testState.value is SpeedtestState.Running
    private val gate = Mutex()
    private val stateLock = Any()
    private var generation = 0L
    @Volatile private var activeJob: Job? = null
    private val connections = ConcurrentHashMap.newKeySet<SampleConnection>()
    private val activeCalls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    // Kotlin Collection.toList() has a size == 1 shortcut that can race a concurrent removal.
    private fun activeCallSnapshot(): List<okhttp3.Call> = buildList { for (call in activeCalls) add(call) }
    private val client = com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(2, java.util.concurrent.TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
    private class SampleConnection(val call: okhttp3.Call, val response: okhttp3.Response) {
        private val closed = java.util.concurrent.atomic.AtomicBoolean()
        val inputStream get() = requireNotNull(response.body).byteStream()
        fun disconnect() {
            if (!closed.compareAndSet(false, true)) return
            call.cancel()
            try { response.close() } catch (_: Exception) { /* Cancellation already closed the socket. */ }
        }
    }

    fun reset() {
        val (job, calls) = synchronized(stateLock) {
            generation++
            _testState.value = SpeedtestState.Idle
            activeJob to activeCallSnapshot()
        }
        job?.cancel()
        // The owning IO coroutine closes response bodies after its readers stop.
        calls.forEach { it.cancel() }
    }

    suspend fun startSpeedtest() = runSpeedtest(listOf(
        SpeedtestEndpoint("https://speed.cloudflare.com/__down?bytes=100000000", 100_000_000L),
        SpeedtestEndpoint("https://cachefly.cachefly.net/100mb.test", 104_857_600L)
    ), ::measureHttpsResponse)

    internal suspend fun runSpeedtest(endpoints: List<SpeedtestEndpoint>, latencyProbe: suspend (() -> Unit) -> Long) {
        val ticket = synchronized(stateLock) { generation }
        withContext(Dispatchers.IO) {
        if (!gate.tryLock()) return@withContext
        fun publish(state: SpeedtestState) = synchronized(stateLock) {
            if (generation == ticket) _testState.value = state
        }
        var cancellationWatcher: Job? = null
        val serverId = vpnStatusManager.connectedServerId
        try {
            val job = currentCoroutineContext()[Job]
            synchronized(stateLock) {
                if (generation != ticket) return@withContext
                activeJob = job
            }
            cancellationWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() }
                finally {
                    val calls = synchronized(stateLock) {
                        if (activeJob === job) activeCallSnapshot() else emptyList()
                    }
                    calls.forEach { it.cancel() }
                }
            }
            if (vpnStatusManager.state.value != VpnState.CONNECTED) {
                publish(SpeedtestState.Error(SpeedtestError.VPN_REQUIRED))
                return@withContext
            }
            fun checkTunnel() {
                if (vpnStatusManager.state.value != VpnState.CONNECTED || vpnStatusManager.connectedServerId != serverId)
                    throw IOException("vpn_changed")
            }
            // Provider UID bypasses TUN: never fall back to measuring a direct connection.
            publish(SpeedtestState.Running(0.02f, 0f, 0L, phase = SpeedtestPhase.PING))
            val latencySummary = measureLatencyAndJitter(::checkTunnel, ::publish, latencyProbe)
            val remainingBytes = AtomicLong(400_000_000L)
            var lastError: Exception? = null
            for (endpoint in endpoints) {
                currentCoroutineContext().ensureActive()
                checkTunnel()
                try {
                    val result = measureDownload(endpoint, remainingBytes, latencySummary, ::checkTunnel, ::publish)
                    currentCoroutineContext().ensureActive()
                    checkTunnel()
                    val peak = maxOf(result.first.mbps, result.second.maxOrNull() ?: result.first.mbps)
                    publish(
                        SpeedtestState.Completed(
                            downloadMbps = result.first.mbps,
                            pingMs = latencySummary.pingMs,
                            totalBytes = result.first.totalBytes,
                            durationSeconds = result.first.seconds,
                            endpoint = URL(endpoint.url).host,
                            samples = result.second,
                            jitterMs = latencySummary.jitterMs,
                            peakMbps = peak
                        )
                    )
                    return@withContext
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    activeCalls.forEach { it.cancel() }
                    activeCalls.clear()
                    connections.forEach { it.disconnect() }
                    connections.clear()
                    lastError = e
                    Log.w("SpeedtestManager", "Download sample failed: ${e.message}")
                    if (e.message == "vpn_changed") throw e
                }
            }
            throw lastError ?: IOException("invalid_sample")
        } catch (e: CancellationException) { publish(SpeedtestState.Idle); throw e }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            publish(SpeedtestState.Error(when {
                e.message == "vpn_changed" || vpnStatusManager.state.value != VpnState.CONNECTED ||
                    vpnStatusManager.connectedServerId != serverId -> SpeedtestError.VPN_CHANGED
                e.message == "invalid_sample" -> SpeedtestError.INVALID_SAMPLE
                e is java.net.SocketTimeoutException -> SpeedtestError.TIMEOUT
                e is java.net.UnknownHostException -> SpeedtestError.DNS
                else -> SpeedtestError.NETWORK
            }))
        } finally {
            cancellationWatcher?.cancel()
            if (!currentCoroutineContext().isActive) publish(SpeedtestState.Idle)
            activeCalls.forEach { it.cancel() }
            activeCalls.clear()
            connections.forEach { it.disconnect() }
            connections.clear()
            activeJob = null
            gate.unlock()
        }
        }
    }

    private suspend fun open(endpoint: SpeedtestEndpoint): SampleConnection {
        currentCoroutineContext().ensureActive()
        val separator = if ('?' in endpoint.url) '&' else '?'
        val reqBuilder = okhttp3.Request.Builder()
            .url("${endpoint.url}${separator}sample=${SystemClock.elapsedRealtimeNanos()}")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache, no-store")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 SplateVPN-Speedtest/1.0")
        if (endpoint.url.contains("cloudflare.com")) {
            reqBuilder.header("Referer", "https://speed.cloudflare.com/")
            reqBuilder.header("Origin", "https://speed.cloudflare.com")
        }
        val call = com.danieldk.splatevpn.vpn.LocalProxyAccess.socksClient(client).newCall(reqBuilder.build())
        // The call is cancellable even while HTTP CONNECT/TLS is still opening.
        activeCalls.add(call)
        val response = try {
            currentCoroutineContext().ensureActive()
            call.execute()
        } catch (error: Exception) { activeCalls.remove(call); call.cancel(); throw error }
        val conn = SampleConnection(call, response)
        connections.add(conn)
        try {
            if (response.code != 200) throw IOException("HTTP ${response.code}")
            if (response.header("Content-Type").orEmpty().let { it.contains("text/", true) || it.contains("json", true) })
                throw IOException("invalid_sample")
            val length = response.body?.contentLength() ?: -1
            if (length > 0 && length != endpoint.bytes) throw IOException("invalid_sample")
            return conn
        } catch (e: Exception) { close(conn); throw e }
    }

    private fun close(conn: SampleConnection) {
        connections.remove(conn)
        activeCalls.remove(conn.call)
        conn.disconnect()
    }

    private suspend fun measureDownload(
        endpoint: SpeedtestEndpoint,
        remainingBytes: AtomicLong,
        latencySummary: LatencySummary,
        checkTunnel: () -> Unit,
        publish: (SpeedtestState) -> Unit
    ): Pair<DownloadMeasurement.Sample, List<Float>> = coroutineScope {
        publish(
            SpeedtestState.Running(
                progress = 0.15f,
                currentMbps = 0f,
                downloadedBytes = 0L,
                phase = SpeedtestPhase.DOWNLOAD,
                pingMs = latencySummary.pingMs,
                jitterMs = latencySummary.jitterMs
            )
        )
        // Open 4 parallel HTTPS streams to saturate high-BDP VPN tunnels (gracefully tolerates partial opens).
        val prepared = (0..3).map {
            async(Dispatchers.IO) { runCatching { open(endpoint) }.getOrNull() }
        }.awaitAll().filterNotNull()
        if (prepared.isEmpty()) throw IOException("network_open_failed")

        val start = SystemClock.elapsedRealtimeNanos()
        val durationNs = 10_000_000_000L
        val warmupNs = 1_500_000_000L
        val windowNs = 1_500_000_000L
        val deadline = start + durationNs
        val finishedNs = AtomicLong(start)
        val meter = DownloadMeasurement(start)
        val samples = mutableListOf<Float>()
        val workers = prepared.map { initial -> async(Dispatchers.IO) {
            var conn: SampleConnection? = initial
            try {
                val buffer = ByteArray(64 * 1024)
                while (isActive && SystemClock.elapsedRealtimeNanos() < deadline && remainingBytes.get() > 0) {
                    checkTunnel()
                    val current = conn ?: open(endpoint).also { conn = it }
                    var payload = 0L
                    current.inputStream.use { input ->
                        while (isActive && SystemClock.elapsedRealtimeNanos() < deadline && remainingBytes.get() > 0) {
                            checkTunnel()
                            val readStart = SystemClock.elapsedRealtimeNanos()
                            val count = input.read(buffer)
                            if (count < 0) {
                                if (payload != endpoint.bytes) throw IOException("invalid_sample")
                                break
                            }
                            payload += count
                            remainingBytes.addAndGet(-count.toLong())
                            meter.record(count, readStart)
                        }
                    }
                    close(current)
                    conn = null
                }
            } finally {
                val end = SystemClock.elapsedRealtimeNanos()
                finishedNs.updateAndGet { maxOf(it, end) }
                conn?.let(::close)
            }
        } }
        val rollingWindow = ArrayDeque<Pair<Long, Long>>()
        var smoothedMbps = 0f
        var peakMbps = 0f
        try {
            while (workers.any { !it.isCompleted }) {
                delay(150)
                checkTunnel()
                val now = SystemClock.elapsedRealtimeNanos()
                val sample = meter.snapshot(now)
                rollingWindow.addLast(now to sample.totalBytes)
                while (rollingWindow.size > 2 && now - rollingWindow.first().first > windowNs) {
                    rollingWindow.removeFirst()
                }
                val oldest = rollingWindow.first()
                val deltaNs = now - oldest.first
                val deltaBytes = (sample.totalBytes - oldest.second).coerceAtLeast(0L)
                val windowMbps = if (deltaNs >= 150_000_000L) {
                    ((deltaBytes * 8.0 * 1000.0) / deltaNs).toFloat().coerceAtLeast(0f)
                } else 0f

                if (windowMbps > 0f) {
                    smoothedMbps = if (smoothedMbps <= 0f) windowMbps else (smoothedMbps * 0.70f + windowMbps * 0.30f)
                    samples.add(smoothedMbps)
                    if (now - start >= warmupNs) {
                        if (smoothedMbps > peakMbps) peakMbps = smoothedMbps
                    }
                }
                val dlFraction = ((now - start).toDouble() / durationNs).toFloat().coerceIn(0f, 1f)
                val totalProgress = (0.15f + dlFraction * 0.84f).coerceIn(0.15f, 0.99f)
                publish(
                    SpeedtestState.Running(
                        progress = totalProgress,
                        currentMbps = smoothedMbps,
                        downloadedBytes = sample.totalBytes,
                        samples = samples.toList(),
                        phase = SpeedtestPhase.DOWNLOAD,
                        pingMs = latencySummary.pingMs,
                        jitterMs = latencySummary.jitterMs,
                        peakMbps = maxOf(peakMbps, smoothedMbps)
                    )
                )
            }
            workers.awaitAll()
            val rawResult = meter.snapshot(finishedNs.get())
            if (rawResult.measuredBytes < 64_000 || rawResult.seconds < .5) throw IOException("invalid_sample")

            rawResult to samples.toList()
        } finally { prepared.forEach(::close) }
    }

    private suspend fun measureLatencyAndJitter(
        checkTunnel: () -> Unit,
        publish: (SpeedtestState) -> Unit,
        fallbackProbe: suspend (() -> Unit) -> Long
    ): LatencySummary {
        val warmRtts = mutableListOf<Long>()
        var coldFallback = -1L
        val reqEndNs = AtomicLong(0L)
        val respStartNs = AtomicLong(0L)
        val timingListener = object : okhttp3.EventListener() {
            override fun requestHeadersEnd(call: okhttp3.Call, request: okhttp3.Request) {
                reqEndNs.set(SystemClock.elapsedRealtimeNanos())
            }
            override fun responseHeadersStart(call: okhttp3.Call) {
                respStartNs.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
            }
        }
        val probeBase = client.newBuilder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .eventListener(timingListener)
            .build()
        val proxyClient = runCatching { com.danieldk.splatevpn.vpn.LocalProxyAccess.socksClient(probeBase) }.getOrNull()
        if (proxyClient == null) {
            val fallback = fallbackProbe(checkTunnel)
            return LatencySummary(pingMs = fallback, jitterMs = -1L)
        }
        // 1 warmup connection + 6 warm HTTP keep-alive RTT probes (like Ookla/Cloudflare Speedtest).
        val totalProbes = 7
        for (i in 0 until totalProbes) {
            currentCoroutineContext().ensureActive()
            checkTunnel()
            reqEndNs.set(0L)
            respStartNs.set(0L)
            val req = okhttp3.Request.Builder()
                .url("https://cp.cloudflare.com/generate_204?t=${SystemClock.elapsedRealtimeNanos()}")
                .header("Cache-Control", "no-cache")
                .header("Connection", "keep-alive")
                .build()
            val call = proxyClient.newCall(req)
            activeCalls.add(call)
            try {
                val started = SystemClock.elapsedRealtimeNanos()
                call.execute().use { resp ->
                    if (resp.code in 200..299) {
                        val reqEnd = reqEndNs.get()
                        val respStart = respStartNs.get()
                        val rttNs = if (reqEnd > 0L && respStart >= reqEnd) {
                            respStart - reqEnd
                        } else {
                            SystemClock.elapsedRealtimeNanos() - started
                        }
                        val ms = (rttNs / 1_000_000L).coerceAtLeast(1L)
                        if (i == 0) coldFallback = ms else warmRtts.add(ms)
                    }
                }
            } catch (_: IOException) {
            } finally {
                activeCalls.remove(call)
            }
            val livePing = warmRtts.minOrNull() ?: coldFallback
            publish(
                SpeedtestState.Running(
                    progress = 0.02f + ((i + 1).toFloat() / totalProbes) * 0.13f,
                    currentMbps = 0f,
                    downloadedBytes = 0L,
                    phase = SpeedtestPhase.PING,
                    pingMs = livePing
                )
            )
            if (i < totalProbes - 1) delay(50)
        }
        val effective = warmRtts.ifEmpty { if (coldFallback > 0) listOf(coldFallback) else emptyList() }
        if (effective.isEmpty()) {
            return LatencySummary(pingMs = fallbackProbe(checkTunnel), jitterMs = -1L)
        }
        val sorted = effective.sorted()
        val pingMs = sorted[(sorted.size / 3).coerceIn(0, sorted.lastIndex)]
        val jitterMs = if (effective.size >= 2) {
            val diffs = (1 until effective.size).map { kotlin.math.abs(effective[it] - effective[it - 1]) }
            kotlin.math.round(diffs.average()).toLong()
        } else 0L
        return LatencySummary(pingMs = pingMs, jitterMs = jitterMs)
    }

    private suspend fun measureHttpsResponse(checkTunnel: () -> Unit): Long {
        val samples = mutableListOf<Long>()
        repeat(3) {
            currentCoroutineContext().ensureActive()
            checkTunnel()
            val base = client.newBuilder().connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS).callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build()
            val call = com.danieldk.splatevpn.vpn.LocalProxyAccess.socksClient(base).newCall(okhttp3.Request.Builder()
                .url("https://cp.cloudflare.com/generate_204").header("Cache-Control", "no-cache").build())
            activeCalls.add(call)
            try {
                val start = SystemClock.elapsedRealtimeNanos()
                call.execute().use { if (it.code in 200..299) samples.add(((SystemClock.elapsedRealtimeNanos() - start) / 1_000_000L).coerceAtLeast(1L)) }
            } catch (_: IOException) { }
            finally { activeCalls.remove(call); call.cancel() }
        }
        return samples.sorted().let { if (it.isEmpty()) -1 else it[it.size / 2] }
    }

}

internal data class SpeedtestEndpoint(val url: String, val bytes: Long)
