package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.selectResponsiveCandidate
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * Tracks per-endpoint health across probes so a rate-limited or region-blocked test target
 * (e.g. Cloudflare speed endpoint returning 403/429) is temporarily rotated out instead of
 * falsely condemning healthy VPN nodes.
 */
internal class ProbeEndpointPool(
    private val endpoints: List<String>,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val failureThreshold: Int = 3,
    private val quarantineMs: Long = 5 * 60_000L
) {
    private data class EndpointHealth(
        var consecutiveFailures: Int = 0,
        var quarantinedUntilMs: Long = Long.MIN_VALUE
    )

    private val health = ConcurrentHashMap<String, EndpointHealth>()
    private val cursor = AtomicInteger(0)

    @Synchronized
    fun selectPair(): List<String> {
        if (endpoints.size <= 2) return endpoints
        val now = clockMs()
        val healthy = endpoints.filter { url ->
            val h = health[url]
            h == null || now >= h.quarantinedUntilMs
        }
        val pool = if (healthy.size >= 2) healthy else endpoints
        val start = Math.floorMod(cursor.getAndIncrement(), pool.size)
        val first = pool[start]
        val second = pool[(start + 1) % pool.size]
        return listOf(first, second).distinct()
    }

    @Synchronized
    fun recordSuccess(url: String) {
        health[url] = EndpointHealth(consecutiveFailures = 0, quarantinedUntilMs = Long.MIN_VALUE)
    }

    @Synchronized
    fun recordFailure(url: String) {
        val now = clockMs()
        val prev = health[url] ?: EndpointHealth()
        val nextFailures = prev.consecutiveFailures + 1
        val until = if (nextFailures >= failureThreshold) now + quarantineMs else prev.quarantinedUntilMs
        health[url] = EndpointHealth(consecutiveFailures = nextFailures, quarantinedUntilMs = until)
    }

    @Synchronized
    fun isQuarantined(url: String): Boolean {
        val h = health[url] ?: return false
        return clockMs() < h.quarantinedUntilMs
    }

    @Synchronized
    fun reset() {
        health.clear()
        cursor.set(0)
    }
}

/** A total deadline covers both parallel endpoints, including executor queue time. */
internal object TunnelProbe {
    const val PRIMARY_URL = "https://cp.cloudflare.com/generate_204"
    const val FALLBACK_URL = "https://www.gstatic.com/generate_204"
    const val PAYLOAD_PRIMARY_URL = "https://speed.cloudflare.com/__down?bytes=65536"
    const val PAYLOAD_FALLBACK_URL = "https://cachefly.cachefly.net/100mb.test"
    const val PAYLOAD_MIN_BYTES = 49_152

    val STATUS_204_ENDPOINTS = listOf(
        PRIMARY_URL,
        FALLBACK_URL,
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://clients3.google.com/generate_204",
        "https://www.google.com/generate_204"
    )

    val PAYLOAD_ENDPOINTS = listOf(
        PAYLOAD_PRIMARY_URL,
        PAYLOAD_FALLBACK_URL,
        "https://proof.ovh.net/files/1Mb.dat",
        "https://ash-speed.hetzner.com/100MB.bin"
    )

    val DIRECT_IP_ENDPOINTS = listOf(
        "https://1.1.1.1/cdn-cgi/trace",
        "https://8.8.8.8/dns-query"
    )

    internal val status204Pool = ProbeEndpointPool(STATUS_204_ENDPOINTS)
    internal val payloadPool = ProbeEndpointPool(PAYLOAD_ENDPOINTS)

    private val httpClient = com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    // Up to MAX_PING_CONCURRENCY UI probes plus BALANCER_PROBE_PARALLELISM balancer probes, each racing two endpoints.
    // Core threads time out after 30s idle so 48 threads are not held permanently when VPN/UI are idle.
    private val workers = java.util.concurrent.ThreadPoolExecutor(
        (com.danieldk.splatevpn.data.MAX_PING_CONCURRENCY + com.danieldk.splatevpn.data.BALANCER_PROBE_PARALLELISM) * 2,
        (com.danieldk.splatevpn.data.MAX_PING_CONCURRENCY + com.danieldk.splatevpn.data.BALANCER_PROBE_PARALLELISM) * 2,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue()
    ) { task ->
        Thread(task, "splate-connectivity-probe").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    private val healthWorkers = java.util.concurrent.ThreadPoolExecutor(
        4,
        4,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue()
    ) { task ->
        Thread(task, "splate-health-probe").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    suspend fun measure(
        proxy: Proxy, primaryUrl: String, timeoutMs: Int,
        fallbackUrl: String = FALLBACK_URL, priority: Boolean = false,
        credentials: LocalProxyCredentials? = null,
        client: OkHttpClient = httpClient
    ): Long {
        val useManagedPool = primaryUrl == PRIMARY_URL && fallbackUrl == FALLBACK_URL && client === httpClient
        val rawTargets = if (useManagedPool) status204Pool.selectPair() else listOf(primaryUrl, fallbackUrl)
        // A plaintext response cannot establish that TLS works through this candidate.
        val targets = rawTargets.distinct().filter {
            it.toHttpUrlOrNull()?.let { url -> url.isHttps && url.username.isEmpty() && url.password.isEmpty() } == true
        }
        if (targets.isEmpty()) return -1L
        val failedInRace = java.util.concurrent.CopyOnWriteArrayList<String>()
        val winner = withTimeoutOrNull(timeoutMs.toLong()) {
            selectResponsiveCandidate(targets, settleMs = 0, score = { _, ping -> ping }) { target ->
                val delay = request(proxy, target, timeoutMs, priority, credentials, client)
                if (delay <= 0L) failedInRace.add(target)
                delay
            }
        }
        if (useManagedPool && winner != null) {
            status204Pool.recordSuccess(winner.first)
            // Only penalize a peer endpoint when another endpoint succeeded on the same tunnel
            // (proving the tunnel itself is alive and the peer endpoint failed independently).
            failedInRace.forEach { if (it != winner.first) status204Pool.recordFailure(it) }
        }
        return winner?.second ?: -1L
    }

    /**
     * Direct-IP HTTPS reachability probe bypassing DNS resolution.
     * Used to separate "VPN tunnel is dead" from "DoH / DNS resolver is broken"
     * so healthy VPN nodes are not quarantined when only DNS fails.
     */
    suspend fun probeDirectIpConnectivity(
        proxy: Proxy,
        timeoutMs: Int = 3000,
        priority: Boolean = true,
        credentials: LocalProxyCredentials? = null,
        targets: List<String> = DIRECT_IP_ENDPOINTS,
        client: OkHttpClient = httpClient
    ): Boolean {
        val valid = targets.distinct().filter {
            it.toHttpUrlOrNull()?.let { url -> url.isHttps && url.username.isEmpty() && url.password.isEmpty() } == true
        }
        if (valid.isEmpty() || timeoutMs <= 0) return false
        return withTimeoutOrNull(timeoutMs.toLong()) {
            selectResponsiveCandidate(valid, settleMs = 0, score = { _, ping -> ping }) { target ->
                directIpRequest(proxy, target, timeoutMs, priority, credentials, client)
            } != null
        } ?: false
    }

    /**
     * Verifies sustained HTTPS data transfer (>36 KB DPI/hosting cutoff) through the tunnel.
     * Catches half-dead nodes that pass a 0-byte 204 probe or 16-36 KB partial transfer but stall on real traffic.
     */
    suspend fun verifyPayload(
        proxy: Proxy,
        timeoutMs: Int,
        primaryUrl: String = PAYLOAD_PRIMARY_URL,
        fallbackUrl: String = PAYLOAD_FALLBACK_URL,
        minBytes: Int = PAYLOAD_MIN_BYTES,
        priority: Boolean = false,
        credentials: LocalProxyCredentials? = null,
        client: OkHttpClient = httpClient
    ): Boolean {
        if (minBytes <= 0 || timeoutMs <= 0) return false
        val useManagedPool = primaryUrl == PAYLOAD_PRIMARY_URL && fallbackUrl == PAYLOAD_FALLBACK_URL && client === httpClient
        val rawTargets = if (useManagedPool) payloadPool.selectPair() else listOf(primaryUrl, fallbackUrl)
        val targets = rawTargets.distinct().filter {
            it.toHttpUrlOrNull()?.let { url -> url.isHttps && url.username.isEmpty() && url.password.isEmpty() } == true
        }
        if (targets.isEmpty()) return false
        val failedInRace = java.util.concurrent.CopyOnWriteArrayList<String>()
        val winner = withTimeoutOrNull(timeoutMs.toLong()) {
            selectResponsiveCandidate(targets, settleMs = 0, score = { _, ping -> ping }) { target ->
                val result = payloadRequest(proxy, target, timeoutMs, minBytes, priority, credentials, client)
                if (result <= 0L) failedInRace.add(target)
                result
            }
        }
        if (useManagedPool && winner != null) {
            payloadPool.recordSuccess(winner.first)
            failedInRace.forEach { if (it != winner.first) payloadPool.recordFailure(it) }
        }
        return winner != null
    }

    private suspend fun directIpRequest(
        proxy: Proxy,
        target: String,
        budgetMs: Int,
        priority: Boolean,
        credentials: LocalProxyCredentials?,
        client: OkHttpClient
    ): Long = suspendCancellableCoroutine { continuation ->
        val activeCall = AtomicReference<okhttp3.Call?>()
        val future = (if (priority) healthWorkers else workers).submit {
            val started = System.nanoTime()
            var result = -1L
            try {
                if (!continuation.isActive) return@submit
                val proxyPort = (proxy.address() as? java.net.InetSocketAddress)?.port
                val base = client.newBuilder().connectTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS).callTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                    .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                    .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
                val routed = if (proxyPort != null && (proxy.type() == Proxy.Type.SOCKS || credentials != null ||
                    LocalProxyAccess.isOwnedPort(proxyPort))) {
                    LocalProxyAccess.socksClient(base, proxyPort, credentials)
                } else {
                    base.newBuilder().proxy(proxy).build()
                }
                val call = routed.newCall(okhttp3.Request.Builder().url(target)
                    .header("Connection", "close").header("User-Agent", "Splate/IpCheck").build())
                activeCall.set(call)
                if (!continuation.isActive) { call.cancel(); return@submit }
                call.execute().use { resp ->
                    // Any valid TLS + HTTP response (200/204/301/302/400/404/405) proves the tunnel reaches IP directly.
                    if (resp.code in 200..499) {
                        result = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
                    }
                }
            } catch (_: Exception) {
                result = -1L
            } catch (_: OutOfMemoryError) {
                result = -1L
            }
            if (continuation.isActive) continuation.resume(result)
        }
        continuation.invokeOnCancellation {
            future.cancel(true)
            activeCall.getAndSet(null)?.cancel()
        }
    }

    private suspend fun payloadRequest(
        proxy: Proxy,
        target: String,
        budgetMs: Int,
        minBytes: Int,
        priority: Boolean,
        credentials: LocalProxyCredentials?,
        client: OkHttpClient
    ): Long = suspendCancellableCoroutine { continuation ->
        val activeCall = AtomicReference<okhttp3.Call?>()
        val requestEndByte = maxOf(minBytes + 8192, 65_536) - 1
        val future = (if (priority) healthWorkers else workers).submit {
            val started = System.nanoTime()
            var result = -1L
            try {
                if (!continuation.isActive) return@submit
                val proxyPort = (proxy.address() as? java.net.InetSocketAddress)?.port
                val base = client.newBuilder().connectTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS).callTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                    .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                    .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
                val routed = if (proxyPort != null && (proxy.type() == Proxy.Type.SOCKS || credentials != null ||
                    LocalProxyAccess.isOwnedPort(proxyPort))) {
                    LocalProxyAccess.socksClient(base, proxyPort, credentials)
                } else {
                    base.newBuilder().proxy(proxy).build()
                }
                val call = routed.newCall(okhttp3.Request.Builder().url(target)
                    .header("Range", "bytes=0-$requestEndByte")
                    .header("Accept-Encoding", "identity")
                    .header("Cache-Control", "no-store")
                    .header("Connection", "close")
                    .header("User-Agent", "Splate/ConnectivityCheck").build())
                activeCall.set(call)
                if (!continuation.isActive) { call.cancel(); return@submit }
                call.execute().use { response ->
                    if (response.code == 200 || response.code == 206) {
                        val stream = response.body?.byteStream()
                        if (stream != null) {
                            val buffer = ByteArray(8192)
                            var total = 0
                            while (total < minBytes && continuation.isActive && !Thread.currentThread().isInterrupted) {
                                val read = stream.read(buffer, 0, minOf(buffer.size, minBytes - total))
                                if (read <= 0) break
                                total += read
                            }
                            if (total >= minBytes) {
                                result = ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                result = -1L
            } catch (_: OutOfMemoryError) {
                result = -1L
            }
            if (continuation.isActive) continuation.resume(result)
        }
        continuation.invokeOnCancellation {
            future.cancel(true)
            activeCall.getAndSet(null)?.cancel()
        }
    }

    private suspend fun request(proxy: Proxy, target: String, budgetMs: Int, priority: Boolean, credentials: LocalProxyCredentials?, client: OkHttpClient): Long =
        suspendCancellableCoroutine { continuation ->
            val activeCall = AtomicReference<okhttp3.Call?>()
            val future = (if (priority) healthWorkers else workers).submit {
                val started = System.nanoTime()
                var reqEndNs = 0L
                var respStartNs = 0L
                var result = -1L
                try {
                    if (!continuation.isActive) return@submit
                    val proxyPort = (proxy.address() as? java.net.InetSocketAddress)?.port
                    val timingListener = object : okhttp3.EventListener() {
                        override fun requestHeadersEnd(call: okhttp3.Call, request: okhttp3.Request) {
                            reqEndNs = System.nanoTime()
                        }
                        override fun responseHeadersStart(call: okhttp3.Call) {
                            if (respStartNs == 0L) respStartNs = System.nanoTime()
                        }
                    }
                    val base = client.newBuilder().connectTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                        .readTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS).callTimeout(budgetMs.toLong(), TimeUnit.MILLISECONDS)
                        .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
                        .eventListener(timingListener)
                        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
                    val routed = if (proxyPort != null && (proxy.type() == Proxy.Type.SOCKS || credentials != null ||
                        LocalProxyAccess.isOwnedPort(proxyPort))) {
                        LocalProxyAccess.socksClient(base, proxyPort, credentials)
                    } else {
                        base.newBuilder().proxy(proxy).build()
                    }
                    val call = routed.newCall(okhttp3.Request.Builder().url(target)
                        .header("Connection", "close").header("User-Agent", "Splate/ConnectivityCheck").build())
                    activeCall.set(call)
                    if (!continuation.isActive) { call.cancel(); return@submit }
                    call.execute().use {
                        if (it.code == 204) {
                            // Measure clean single-RTT HTTP exchange over the established tunnel (excluding cold DNS + TLS handshake).
                            val rttNs = if (reqEndNs > 0L && respStartNs >= reqEndNs) {
                                respStartNs - reqEndNs
                            } else {
                                System.nanoTime() - started
                            }
                            result = (rttNs / 1_000_000L).coerceAtLeast(1L)
                        }
                    }
                } catch (_: Exception) {
                    result = -1L
                } catch (_: OutOfMemoryError) {
                    result = -1L
                }
                if (continuation.isActive) continuation.resume(result)
            }
            continuation.invokeOnCancellation {
                future.cancel(true)
                activeCall.getAndSet(null)?.cancel()
            }
        }
}
