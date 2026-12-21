package com.danieldk.splatevpn.data

import android.content.Context
import com.danieldk.splatevpn.vpn.LocalProxyAccess
import com.danieldk.splatevpn.vpn.LocalProxyCredentials
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import com.danieldk.splatevpn.vpn.YouTubeMediaProbe
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Socket
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CandidatePerformanceRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val probes: ServerProbeRepository,
    private val settings: SettingsManager
) {
    private val _measurements = MutableStateFlow<Map<String, CandidateMeasurement>>(emptyMap())
    val measurements = _measurements.asStateFlow()
    private val budgetPrefs = context.getSharedPreferences("balancer_probe_budget", Context.MODE_PRIVATE)
    private val countryPrefs = context.getSharedPreferences("verified_exit_countries", Context.MODE_PRIVATE)
    private val rememberedCountryCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>().apply {
        val now = System.currentTimeMillis()
        for ((k, raw) in countryPrefs.all) {
            val s = raw as? String ?: continue
            val sep = s.indexOf(':')
            if (sep <= 0) continue
            val code = ExitCountry.normalize(s.substring(0, sep)) ?: continue
            val ts = s.substring(sep + 1).toLongOrNull() ?: continue
            if (now - ts in 0..EXIT_COUNTRY_CACHE_TTL_MS) put(k, code to ts)
        }
    }
    private val budget = ProbeTrafficBudget()
    /** Shared Adaptive Scoring Engine (#33) for consistent EWMA/jitter/UCB1 candidate scoring across VPN & Tor. */
    val scoringEngine = AdaptiveScoringEngine()
    // Concurrent downloads compete for the same access link and distort the comparison.
    private val speedGate = Semaphore(1)
    private val baseProbeClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    fun configuration(): List<Any> = settings.probeConfiguration()

    internal fun geoIpMatcher(countryCode: String): GeoIpDatLookup.CountryIpMatcher? =
        GeoIpDatLookup.matcherForCountry(context, countryCode)

    private fun countryCacheKey(server: ServerNode): String =
        "${server.protocol.lowercase()}|${server.address.trim().lowercase()}|${server.port}|${server.uuid.take(12)}|${server.sni.trim().lowercase()}"

    internal fun rememberedCountry(server: ServerNode, now: Long = System.currentTimeMillis()): String? {
        val entry = rememberedCountryCache[countryCacheKey(server)] ?: return null
        return if (now - entry.second in 0..EXIT_COUNTRY_CACHE_TTL_MS) entry.first else null
    }

    internal fun recordObservedExitCountry(server: ServerNode, countryCode: String?, now: Long = System.currentTimeMillis()) {
        val normalized = ExitCountry.normalize(countryCode) ?: return
        recordRememberedCountry(server, normalized, now)
        val network = NetworkAccessPolicy.physicalNetworkKey(context) ?: return
        val configuration = configuration()
        val profile = QuickServerSelection.profile(server)
        _measurements.update { existing ->
            val current = existing[server.id]
            val updated = if (current != null && current.matchesContext(server, network, configuration, now)) {
                current.copy(country = normalized, countryCheckedAt = now)
            } else {
                CandidateMeasurement(
                    profile = profile,
                    network = network,
                    configuration = configuration,
                    checkedAt = now,
                    goals = emptySet(),
                    qualified = true,
                    country = normalized,
                    countryCheckedAt = now
                )
            }
            existing + (server.id to updated)
        }
    }

    internal fun recordRememberedCountry(server: ServerNode, country: String?, now: Long = System.currentTimeMillis()) {
        val normalized = ExitCountry.normalize(country) ?: return
        val key = countryCacheKey(server)
        val prev = rememberedCountryCache[key]
        if (prev != null && prev.first == normalized && now - prev.second < 60 * 60_000L) return
        rememberedCountryCache[key] = normalized to now
        val editor = countryPrefs.edit().putString(key, "$normalized:$now")
        if (rememberedCountryCache.size > MAX_REMEMBERED_COUNTRIES) {
            val expired = rememberedCountryCache.entries
                .sortedBy { it.value.second }
                .take(rememberedCountryCache.size - MAX_REMEMBERED_COUNTRIES + 32)
            for (e in expired) {
                rememberedCountryCache.remove(e.key)
                editor.remove(e.key)
            }
        }
        editor.apply()
    }

    fun fresh(server: ServerNode, prefs: BalancerPreferences = settings.getBalancerPreferences()): CandidateMeasurement? =
        measurements.value[server.id]?.takeIf {
            it.matches(server, NetworkAccessPolicy.physicalNetworkKey(context), configuration(), prefs.goals) &&
                (!prefs.metric.measuresSpeed || it.freshDownload() != null)
        }?.let { if (it.country == null || it.freshCountry() != null) it else it.copy(country = null, countryCheckedAt = null) }

    /** One consistent context for UI metadata; selection still revalidates its own tunnel proof. */
    internal fun freshSnapshot(nodes: List<ServerNode>): Map<String, CandidateMeasurement> {
        val network = NetworkAccessPolicy.physicalNetworkKey(context)
        val configuration = configuration()
        val now = System.currentTimeMillis()
        val measured = measurements.value
        return nodes.mapNotNull { node ->
            measured[node.id]?.takeIf { it.matchesContext(node, network, configuration, now) }
                ?.let { it.copy(downloadMbps = it.freshDownload(now), country = it.freshCountry(now)) }
                ?.let { node.id to it }
        }.toMap()
    }

    internal fun speedBudgetResumesAt(): Long? {
        val now = System.currentTimeMillis()
        val started = budgetPrefs.getLong("started", 0)
        return if (budget.reserve(now, started, budgetPrefs.getLong("used", 0),
                settings.getBalancerPreferences().speedBudgetMiB) == null) started + ProbeTrafficBudget.WINDOW_MS else null
    }

    @Synchronized private fun reserveSpeedSample(limitMiB: Int, purpose: SpeedProbePurpose): Boolean {
        val reservation = budget.reserve(System.currentTimeMillis(), budgetPrefs.getLong("started", 0),
            budgetPrefs.getLong("used", 0), limitMiB, purpose) ?: return false
        // Commit before any I/O so a process restart cannot reset the allowance.
        return budgetPrefs.edit().putLong("started", reservation.first).putLong("used", reservation.second).commit()
    }

    internal suspend fun qualify(server: ServerNode, prefs: BalancerPreferences, purpose: SpeedProbePurpose = SpeedProbePurpose.CANDIDATE, priority: Boolean = false, refreshCountry: Boolean = false): CandidateMeasurement? {
        val cached = fresh(server, prefs)
        if (cached != null && (!refreshCountry || cached.freshCountry() != null)) return cached
        val network = NetworkAccessPolicy.physicalNetworkKey(context) ?: return null
        val configuration = configuration()
        val tunnelTimeoutMs = 10_000L + serviceBudgetMs(prefs.goals.size) + if (prefs.metric.measuresSpeed) 8_000L else 0L
        val result = try {
            probes.withServerTunnel(server, tunnelTimeoutMs, useBalancerGate = priority) { port, access ->
                if (cached != null) {
                    val country = probeCountry(port, access, network)
                    cached.copy(country = country, countryCheckedAt = country?.let { System.currentTimeMillis() })
                } else executeQualification(server, port, access, prefs, network, configuration, purpose)
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (wifi: WifiRequiredException) { throw wifi
        } catch (_: Exception) { null }
        return publishMeasurement(server, prefs, network, configuration, result)
    }

    /** Reuse an already-open Real Delay probe tunnel for goal & throughput verification without spawning a second Xray process. */
    internal suspend fun qualifyWithOpenTunnel(
        server: ServerNode,
        port: Int,
        access: LocalProxyCredentials?,
        prefs: BalancerPreferences,
        checkedContext: VerifiedTunnelContext,
        purpose: SpeedProbePurpose = SpeedProbePurpose.CANDIDATE
    ): CandidateMeasurement? {
        val network = checkedContext.network
        val configuration = checkedContext.configuration
        if (network != NetworkAccessPolicy.physicalNetworkKey(context) || configuration != configuration()) return null
        val cached = fresh(server, prefs)
        if (cached != null && (prefs.preferredCountry.isEmpty() || cached.freshCountry() != null)) {
            return cached
        }
        val result = try {
            if (cached != null) {
                val country = probeCountry(port, access, network)
                cached.copy(country = country, countryCheckedAt = country?.let { System.currentTimeMillis() })
            } else {
                executeQualification(server, port, access, prefs, network, configuration, purpose)
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (wifi: WifiRequiredException) { throw wifi
        } catch (_: Exception) { null }
        return publishMeasurement(server, prefs, network, configuration, result)
    }

    private suspend fun executeQualification(
        server: ServerNode,
        port: Int,
        access: LocalProxyCredentials?,
        prefs: BalancerPreferences,
        network: Long,
        configuration: List<Any>,
        purpose: SpeedProbePurpose
    ): CandidateMeasurement? {
        suspend fun checkService(goal: BalancerGoal, country: String?): Boolean? {
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            val currentCall = AtomicReference<Call?>()
            val currentSocket = AtomicReference<Socket?>()
            return BoundedNetworkTask.run(14_000, onCancel = {
                cancelled.set(true)
                currentCall.getAndSet(null)?.cancel()
                runCatching { currentSocket.getAndSet(null)?.close() }
            }) {
                val client = LocalProxyAccess.socksClient(baseProbeClient, port, access)
                try {
                    fun checkAllowed() {
                        if (cancelled.get() || Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Probe cancelled")
                        settings.requireChecksNetwork()
                        if (network != NetworkAccessPolicy.physicalNetworkKey(context)) throw java.io.InterruptedIOException("Network changed")
                    }
                    fun get(url: String, limit: Int, domain: String? = null): ByteArray? =
                        read(client, currentCall, url, limit, ::checkAllowed, domain)
                    checkAllowed()
                    when (goal) {
                        BalancerGoal.GENERAL -> true
                        BalancerGoal.TELEGRAM -> Socket().use { socket ->
                            checkAllowed()
                            currentSocket.set(socket)
                            try {
                                checkAllowed()
                                TelegramAvailabilityProbe.measure(port, access, socket)
                            } finally { currentSocket.set(null) }
                        }
                        BalancerGoal.YOUTUBE, BalancerGoal.YOUTUBE_RU ->
                            (goal != BalancerGoal.YOUTUBE_RU || country == "RU") && runBlocking {
                                YouTubeMediaProbe.check(client, { currentCall.set(it) }, ::checkAllowed)
                            }
                        BalancerGoal.TIKTOK -> tiktokAccessible(get("https://www.tiktok.com/@tiktok", 1024 * 1024))
                        BalancerGoal.INSTAGRAM, BalancerGoal.WHATSAPP, BalancerGoal.TWITCH ->
                            ServiceWebProbe.check(client, goal, { currentCall.set(it) }, ::checkAllowed)
                        BalancerGoal.DISCORD -> {
                            val response = get("https://discord.com/api/v10/gateway", 4096, "discord.com")
                            response?.let { bytes ->
                                runCatching {
                                    val url = JsonParser.parseString(bytes.toString(Charsets.UTF_8))
                                        .asJsonObject.get("url").asString
                                    val gateway = URI(url)
                                    gateway.scheme == "wss" && gateway.host == "gateway.discord.gg"
                                }.getOrDefault(false)
                            } == true
                        }
                        BalancerGoal.AI ->
                            ServiceWebProbe.checkAi(client, { currentCall.set(it) }, ::checkAllowed)
                    }
                } finally {
                    cancelled.set(true)
                    currentCall.getAndSet(null)?.cancel()
                }
            }
        }
        val (country, verdicts) = coroutineScope {
            val location = async { probeCountry(port, access, network) }
            val results = checkServices(prefs.goals) { goal ->
                checkService(goal, if (goal == BalancerGoal.YOUTUBE_RU) location.await() else null)
            }
            if (results.values.any { it != ServiceVerdict.PASSED }) {
                location.cancel()
                null to results
            } else location.await() to results
        }
        val passed = verdicts.filterValues { it == ServiceVerdict.PASSED }.keys
        val qualified = passed == prefs.goals
        settings.requireChecksNetwork()
        if (network != NetworkAccessPolicy.physicalNetworkKey(context)) return null
        // Hold speedGate exclusively around the actual download so Xray startup and goal checks run in parallel.
        val mbps = if (qualified && prefs.metric.measuresSpeed) {
            withTimeoutOrNull(8_000L) {
                speedGate.withPermit {
                    settings.requireChecksNetwork()
                    if (network != NetworkAccessPolicy.physicalNetworkKey(context)) return@withPermit null
                    if (!reserveSpeedSample(prefs.speedBudgetMiB, purpose)) return@withPermit null
                    val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
                    val currentCall = AtomicReference<Call?>()
                    BoundedNetworkTask.run(6_000, onCancel = {
                        cancelled.set(true)
                        currentCall.getAndSet(null)?.cancel()
                    }) {
                        val client = LocalProxyAccess.socksClient(baseProbeClient, port, access)
                        try {
                            downloadSample(client, currentCall) {
                                if (cancelled.get() || Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Probe cancelled")
                                settings.requireChecksNetwork()
                                if (network != NetworkAccessPolicy.physicalNetworkKey(context)) throw java.io.InterruptedIOException("Network changed")
                            }
                        } finally {
                            cancelled.set(true)
                            currentCall.getAndSet(null)?.cancel()
                        }
                    }
                }
            }
        } else null
        settings.requireChecksNetwork()
        if (network != NetworkAccessPolicy.physicalNetworkKey(context)) return null
        return CandidateMeasurement(
            QuickServerSelection.profile(server), network, configuration,
            System.currentTimeMillis(), prefs.goals, qualified, mbps, country, passedGoals = passed.toSet(),
            serviceFailure = verdicts.entries.firstOrNull { it.value != ServiceVerdict.PASSED }?.let { it.key to it.value }
        )
    }

    private suspend fun probeCountry(port: Int, access: LocalProxyCredentials?, network: Long): String? {
        val currentCall = AtomicReference<Call?>()
        return BoundedNetworkTask.run(3_500, onCancel = { currentCall.getAndSet(null)?.cancel() }) {
            val client = LocalProxyAccess.socksClient(baseProbeClient, port, access)
            try {
                readCountry(client, currentCall) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Probe cancelled")
                    settings.requireChecksNetwork()
                    if (network != NetworkAccessPolicy.physicalNetworkKey(context)) throw java.io.InterruptedIOException("Network changed")
                }
            } finally { currentCall.getAndSet(null)?.cancel() }
        }
    }

    private fun readCountry(client: OkHttpClient, active: AtomicReference<Call?>, checkAllowed: () -> Unit): String? {
        val traceClient = client.newBuilder().callTimeout(2500, TimeUnit.MILLISECONDS).build()
        val primary = read(
            traceClient, active,
            "https://www.cloudflare.com/cdn-cgi/trace", 4096, checkAllowed, "cloudflare.com"
        )?.toString(Charsets.UTF_8)?.let(ExitCountry::fromTrace)
        if (primary != null) return primary
        val secondary = read(
            traceClient, active,
            "https://1.1.1.1/cdn-cgi/trace", 4096, checkAllowed, "1.1.1.1"
        )?.toString(Charsets.UTF_8)?.let(ExitCountry::fromTrace)
        if (secondary != null) return secondary
        return read(
            traceClient, active,
            "https://api.country.is/", 1024, checkAllowed, "api.country.is"
        )?.toString(Charsets.UTF_8)?.let { body ->
            runCatching {
                ExitCountry.normalize(JsonParser.parseString(body).asJsonObject.get("country")?.asString)
            }.getOrNull()
        }
    }

    @Volatile
    private var lastMeasurementsPruneAt = 0L

    private suspend fun publishMeasurement(
        server: ServerNode,
        prefs: BalancerPreferences,
        network: Long,
        configuration: List<Any>,
        result: CandidateMeasurement?
    ): CandidateMeasurement? {
        settings.requireChecksNetwork()
        if (network != NetworkAccessPolicy.physicalNetworkKey(context) || configuration != configuration()) return null
        if (result != null) {
            kotlin.coroutines.coroutineContext[ServiceSearch]?.record(server.id, result)
            recordRememberedCountry(server, result.country)
            val now = System.currentTimeMillis()
            val shouldPrune = now - lastMeasurementsPruneAt >= 30_000L
            if (shouldPrune) lastMeasurementsPruneAt = now
            _measurements.update { existing ->
                val base = if (shouldPrune && existing.size >= 64) {
                    existing.filterValues { now - it.checkedAt in 0..QuickServerSelection.FRESH_FOR_MS }
                } else existing
                base + (server.id to (existing[server.id]?.takeIf { it.checkedAt > result.checkedAt }
                    ?: result.retainDownload(existing[server.id]).retainCountry(existing[server.id]).retainPassedGoals(existing[server.id])))
            }
        }
        return if (result == null) null else fresh(server, prefs)
    }

    private fun read(client: OkHttpClient, active: AtomicReference<Call?>, url: String, limit: Int, checkAllowed: () -> Unit, domain: String? = null): ByteArray? {
        checkAllowed()
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
            .header("Cache-Control", "no-cache").build()
        val call = client.newCall(request)
        active.set(call)
        return try {
            checkAllowed()
            call.execute().use { response ->
                if (!response.isSuccessful || !response.request.url.isHttps) return null
                val host = response.request.url.host
                if (domain != null && host != domain && !host.endsWith(".$domain")) return null
                response.body?.byteStream()?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (output.size() < limit) {
                        checkAllowed()
                        val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                        if (count <= 0) break
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
            }
        } catch (wifi: WifiRequiredException) { throw wifi
        } catch (_: java.io.InterruptedIOException) { checkAllowed(); null
        } catch (_: java.io.IOException) { null }
        finally { active.compareAndSet(call, null) }
    }

    private fun downloadSample(client: OkHttpClient, active: AtomicReference<Call?>, checkAllowed: () -> Unit): Double? {
        checkAllowed()
        val call = client.newCall(Request.Builder()
            .url("https://speed.cloudflare.com/__down?bytes=${ProbeTrafficBudget.SAMPLE_BYTES}")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
            .header("Accept-Encoding", "identity").header("Cache-Control", "no-store").build())
        active.set(call)
        return try {
            checkAllowed()
            call.execute().use { response ->
                if (response.code != 200 || response.header("Content-Type").orEmpty()
                        .substringBefore(';').trim() != "application/octet-stream") return null
                val body = response.body ?: return null
                if (body.contentLength() != ProbeTrafficBudget.SAMPLE_BYTES.toLong()) return null
                val started = System.nanoTime()
                var bytes = 0L
                var steadyStartNs = 0L
                var steadyStartBytes = 0L
                val warmupBytes = 128L * 1024L
                val maxDurationNs = 3_500_000_000L
                val stallCheckNs = 1_500_000_000L
                body.byteStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (bytes < ProbeTrafficBudget.SAMPLE_BYTES) {
                        val elapsed = System.nanoTime() - started
                        if (elapsed >= maxDurationNs) break
                        // Abort crawling nodes early (< ~0.7 Mbps after 1.5s) so speedGate isn't monopolized.
                        if (elapsed >= stallCheckNs && bytes < warmupBytes) break
                        checkAllowed()
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), ProbeTrafficBudget.SAMPLE_BYTES - bytes).toInt())
                        if (count <= 0) break
                        bytes += count
                        if (steadyStartNs == 0L && bytes >= warmupBytes) {
                            steadyStartNs = System.nanoTime()
                            steadyStartBytes = bytes
                        }
                    }
                }
                val endNs = System.nanoTime()
                if (bytes < 128 * 1024) null
                else {
                    val steadyBytes = bytes - steadyStartBytes
                    val steadyNs = endNs - steadyStartNs
                    val overallMbps = bytes * 8_000.0 / (endNs - started).coerceAtLeast(1)
                    if (steadyStartNs > 0L && steadyBytes >= 256 * 1024 && steadyNs >= 200_000_000L) {
                        val steadyMbps = steadyBytes * 8_000.0 / steadyNs
                        maxOf(steadyMbps, overallMbps)
                    } else {
                        overallMbps
                    }
                }
            }
        } catch (wifi: WifiRequiredException) { throw wifi
        } catch (_: java.io.InterruptedIOException) { checkAllowed(); null
        } catch (_: java.io.IOException) { null }
        finally { active.compareAndSet(call, null) }
    }

    companion object {
        private const val EXIT_COUNTRY_CACHE_TTL_MS = 7 * 24 * 60 * 60_000L
        private const val MAX_REMEMBERED_COUNTRIES = 1024

        internal fun tiktokAccessible(bytes: ByteArray?): Boolean {
            val html = bytes?.toString(Charsets.UTF_8) ?: return false
            val challenge = Regex("""<(?:div|form|iframe)\b[^>]*(?:id|class)\s*=\s*["'][^"']*(?:verify-center|captcha)[^"']*["']""",
                RegexOption.IGNORE_CASE)
            if (challenge.containsMatchIn(html)) return false
            val script = Regex("""<script\b[^>]*\bid\s*=\s*["']__UNIVERSAL_DATA_FOR_REHYDRATION__["'][^>]*>(.*?)</script\s*>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1) ?: return false
            return runCatching {
                val data = JsonParser.parseString(script).asJsonObject.getAsJsonObject("__DEFAULT_SCOPE__")
                    ?.getAsJsonObject("webapp.user-detail") ?: return false
                data.get("statusCode")?.asInt == 0 &&
                    data.getAsJsonObject("userInfo")?.getAsJsonObject("user")?.get("id")?.asString?.isNotBlank() == true
            }.getOrDefault(false)
        }
        internal fun extractPlayer(html: String): JsonObject? = runCatching {
            // Mobile pages can assign null before supplying the actual player object.
            val marker = Regex("(?:var\\s+)?ytInitialPlayerResponse\\s*=\\s*(?=\\{)").find(html) ?: return null
            val start = marker.range.last + 1
            if (start >= html.length || html[start] != '{') return null
            var depth = 0; var quoted = false; var escaped = false
            for (i in start until html.length) {
                val char = html[i]
                if (quoted) {
                    if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
                } else when (char) {
                    '"' -> quoted = true
                    '{', '[' -> { depth++; if (depth > 64) return null }
                    '}', ']' -> { depth--; if (depth == 0) return JsonParser.parseString(html.substring(start, i + 1)).asJsonObject }
                }
            }
            null
        }.getOrNull()
    }
}
