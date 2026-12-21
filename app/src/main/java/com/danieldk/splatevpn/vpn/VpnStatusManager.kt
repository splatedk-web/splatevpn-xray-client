package com.danieldk.splatevpn.vpn

import android.util.Log
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.readLimited
import com.danieldk.splatevpn.data.NetworkAccessPolicy
import com.danieldk.splatevpn.data.VerifiedDelayOutcome
import com.danieldk.splatevpn.data.WifiRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

enum class VpnState {
    DISCONNECTED,
    SELECTING_SERVER,
    STARTING_CORE,
    CONNECTING,
    HEALTH_CHECKING,
    CONNECTED,
    RECONNECTING,
    FAILED
}

@Singleton
class VpnStatusManager @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context
) {
    private val systemUpdates = Channel<Unit>(Channel.CONFLATED)
    private val systemUpdateScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            if (throwable !is CancellationException) {
                Log.w("VpnStatusManager", "Uncaught status update coroutine failure", throwable)
            }
        }
    )
    init {
        systemUpdateScope.launch {
            val powerManager = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
            val appWidgetManager = runCatching { android.appwidget.AppWidgetManager.getInstance(context) }.getOrNull()
            val mainWidget = android.content.ComponentName(context, com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider::class.java)
            val quickWidget = android.content.ComponentName(context, com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider::class.java)
            for (signal in systemUpdates) {
                // STARTING_CORE/CONNECTING/CONNECTED often arrive in one short burst.
                // Widgets read the latest state; queued intermediate broadcasts add UI work.
                delay(75)
                while (systemUpdates.tryReceive().isSuccess) { /* coalesce pending states */ }
                try {
                    val interactive = powerManager?.isInteractive != false
                    if (interactive) {
                        if (appWidgetManager == null || appWidgetManager.getAppWidgetIds(mainWidget).isNotEmpty()) {
                            com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(context)
                        }
                        if (appWidgetManager == null || appWidgetManager.getAppWidgetIds(quickWidget).isNotEmpty()) {
                            com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(context)
                        }
                    }
                    SplateTileService.requestUpdate(context)
                } catch (e: Exception) {
                    Log.w("VpnStatusManager", "System status update failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private val _state = MutableStateFlow(VpnState.DISCONNECTED)
    val state = _state.asStateFlow()
    private val _activeRouting = MutableStateFlow<ActiveRouting?>(null)
    internal val activeRouting = _activeRouting.asStateFlow()
    internal fun confirmRouting(routing: ActiveRouting?) { _activeRouting.value = routing }

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage = _errorMessage.asStateFlow()
    val statusMessage = errorMessage

    private val _uploadSpeed = MutableStateFlow("0 KB/s")
    val uploadSpeed = _uploadSpeed.asStateFlow()

    private val _downloadSpeed = MutableStateFlow("0 KB/s")
    val downloadSpeed = _downloadSpeed.asStateFlow()

    private val _downBytesPerSec = MutableStateFlow(0L)
    val downBytesPerSec = _downBytesPerSec.asStateFlow()

    // Real-time speed history (KB/s) for live waveform chart (last 30 seconds)
    private val _speedHistory = MutableStateFlow<List<Float>>(List(30) { 0f })
    val speedHistory = _speedHistory.asStateFlow()

    private val _countryFlag = MutableStateFlow("🌐")
    val countryFlag = _countryFlag.asStateFlow()

    private val _countryName = MutableStateFlow("")
    val countryName = _countryName.asStateFlow()

    private val _exitCountryCode = MutableStateFlow<String?>(null)
    val exitCountryCode = _exitCountryCode.asStateFlow()

    private val _currentIp = MutableStateFlow("")
    val currentIp = _currentIp.asStateFlow()

    private val _isDetectingIp = MutableStateFlow(false)
    val isDetectingIp = _isDetectingIp.asStateFlow()

    internal val insights = ConnectionInsights(context)
    private val _rttMs = MutableStateFlow(-1L)
    val rttMs = _rttMs.asStateFlow()
    @Volatile internal var tunnelRttMsValue: Long = -1L
        private set
    @Volatile private var consecutiveHealthFailures: Int = 0
    private val _torRttMs = MutableStateFlow(-1L)
    internal val torRttMs = _torRttMs.asStateFlow()
    private val _outboundStats = MutableStateFlow<Map<String, OutboundTrafficStats>>(emptyMap())
    val outboundStats = _outboundStats.asStateFlow()
    internal val temporaryDnsProvider = MutableStateFlow<String?>(null)
    private val _failedMultiEgressTags = MutableStateFlow<Set<String>>(emptySet())
    val failedMultiEgressTags = _failedMultiEgressTags.asStateFlow()
    private val _lastFailoverNotice = MutableStateFlow<String?>(null)
    val lastFailoverNotice = _lastFailoverNotice.asStateFlow()
    @Volatile private var torTrafficActive = false
    internal val connectionRttMs: Long get() = if (torTrafficActive) _torRttMs.value else _rttMs.value
    private val connectionGeneration = AtomicLong()
    private data class PayloadProof(val generation: Long, val port: Int,
        val credentials: LocalProxyCredentials?, val checkedAtMs: Long)
    private val payloadHealthMutex = Mutex()
    private var payloadProof: PayloadProof? = null
    internal val sessionToken: Long get() = connectionGeneration.get()
    @Synchronized internal fun invalidateNetworkChecks() {
        connectionGeneration.incrementAndGet()
        tunnelRttMsValue = -1L
        consecutiveHealthFailures = 0
        _torRttMs.value = -1L
    }
    private val ipRequestGeneration = AtomicLong()

    @Volatile
    var connectedServerId: String? = null
        internal set
    @Volatile
    var connectedServerProfile: com.danieldk.splatevpn.data.ServerNode? = null
        internal set

    // Session start timestamp — wall-clock for Notification.setWhen, monotonic elapsedRealtime for UI clock
    private val _sessionStartTime = MutableStateFlow(0L)
    val sessionStartTime = _sessionStartTime.asStateFlow()
    private val _sessionStartElapsedMs = MutableStateFlow(0L)
    val sessionStartElapsedMs = _sessionStartElapsedMs.asStateFlow()

    // Session cumulative traffic bytes
    private val _sessionRxBytes = MutableStateFlow(0L)
    val sessionRxBytes = _sessionRxBytes.asStateFlow()

    private val _sessionTxBytes = MutableStateFlow(0L)
    val sessionTxBytes = _sessionTxBytes.asStateFlow()

    @Synchronized fun setState(newState: VpnState, errorMsg: String? = null, preserveSession: Boolean = false) {
        if (newState == VpnState.DISCONNECTED || newState == VpnState.FAILED) {
            com.danieldk.splatevpn.data.AppPerformance.stats.stop()
        }
        if (_state.value != newState) connectionGeneration.incrementAndGet()
        if (newState !in setOf(VpnState.CONNECTED, VpnState.RECONNECTING) && !preserveSession) {
            connectedServerId = null
            connectedServerProfile = null
        }
        if (_state.value != newState) {
            Log.i("VpnStatusManager", "VPN State: ${_state.value} → $newState")
            _state.value = newState
        }
        if (newState != VpnState.CONNECTED) _torRttMs.value = -1L
        _errorMessage.value = errorMsg

        when (newState) {
            VpnState.SELECTING_SERVER, VpnState.STARTING_CORE -> {
                if (!preserveSession) {
                    _sessionStartTime.value = 0L
                    _sessionStartElapsedMs.value = 0L
                    _sessionRxBytes.value = 0L
                    _sessionTxBytes.value = 0L
                    _speedHistory.value = List(30) { 0f }
                }
            }
            VpnState.CONNECTED -> {
                // Mark session start only on fresh connection (not during reconnects)
                if (_sessionStartTime.value == 0L) {
                    _sessionStartTime.value = System.currentTimeMillis()
                    _sessionStartElapsedMs.value = android.os.SystemClock.elapsedRealtime()
                    _sessionRxBytes.value = 0L
                    _sessionTxBytes.value = 0L
                }
            }
            VpnState.DISCONNECTED, VpnState.FAILED -> {
                _activeRouting.value = null
                _uploadSpeed.value = "0 KB/s"
                _downloadSpeed.value = "0 KB/s"
                _downBytesPerSec.value = 0L
                _rttMs.value = -1L
                tunnelRttMsValue = -1L
                consecutiveHealthFailures = 0
                torTrafficActive = false
                _sessionStartTime.value = 0L
                _sessionStartElapsedMs.value = 0L
                _sessionRxBytes.value = 0L
                _sessionTxBytes.value = 0L
                _speedHistory.value = List(30) { 0f }
                _outboundStats.value = emptyMap()
                _failedMultiEgressTags.value = emptySet()
                resetIpDetails()
            }
            else -> {}
        }

        systemUpdates.trySend(Unit)
    }

    @Synchronized fun updateSpeeds(up: String, down: String, downBytesPerSec: Long = 0L) {
        if (_uploadSpeed.value != up) _uploadSpeed.value = up
        if (_downloadSpeed.value != down) _downloadSpeed.value = down
        if (_downBytesPerSec.value != downBytesPerSec) _downBytesPerSec.value = downBytesPerSec
        val kbps = (downBytesPerSec / 1024f).coerceAtLeast(0f)
        val currentList = _speedHistory.value
        if (kbps == 0f && currentList.all { it == 0f }) return
        val next = ArrayList<Float>(currentList.size)
        for (i in 1 until currentList.size) next.add(currentList[i])
        next.add(kbps)
        _speedHistory.value = next
    }

    @Synchronized fun updateSessionBytes(rxDelta: Long, txDelta: Long) {
        if (rxDelta > 0) _sessionRxBytes.value += rxDelta
        if (txDelta > 0) _sessionTxBytes.value += txDelta
    }

    @Synchronized internal fun seedInitialRtt(pingMs: Long) {
        consecutiveHealthFailures = 0
        val next = if (pingMs > 0L) pingMs else -1L
        if (_rttMs.value != next) {
            _rttMs.value = next
            systemUpdates.trySend(Unit)
        }
    }

    @Synchronized internal fun updateRttIfCurrent(expectedSession: Long, pingMs: Long) {
        if (pingMs > 0 && expectedSession == connectionGeneration.get() && _state.value == VpnState.CONNECTED) {
            consecutiveHealthFailures = 0
            val prev = _rttMs.value
            if (prev != pingMs) {
                _rttMs.value = pingMs
                val pm = context.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                if (pm?.isInteractive != false && (prev <= 0L || kotlin.math.abs(pingMs - prev) >= 15L)) {
                    systemUpdates.trySend(Unit)
                }
            }
        }
    }

    @Synchronized internal fun setTorTrafficActive(active: Boolean) {
        torTrafficActive = active
        tunnelRttMsValue = -1L
        _torRttMs.value = -1L
    }

    @Synchronized internal fun updateTorRttIfCurrent(expectedSession: Long, pingMs: Long): Boolean {
        if (!torTrafficActive || expectedSession != sessionToken || _state.value != VpnState.CONNECTED) return false
        if (pingMs > 0L) recordResponse(expectedSession)
        val next = if (pingMs > 0L) pingMs else -1L
        if (next != _torRttMs.value) {
            _torRttMs.value = next
            systemUpdates.trySend(Unit)
        }
        return true
    }

    @Synchronized fun resetIpDetails() {
        ipRequestGeneration.incrementAndGet()
        _countryFlag.value = "🌐"
        _countryName.value = ""
        _exitCountryCode.value = null
        _currentIp.value = ""
        _isDetectingIp.value = false
    }

    /** A small HTTPS response needs a recent >16 KiB payload proof from this same tunnel. */
    suspend fun performHealthCheck(
        timeoutMs: Int = 3500,
        forcePayload: Boolean = false,
        publishDisplayRtt: Boolean = true
    ): Boolean = checkTunnel(timeoutMs, forcePayload, publishDisplayRtt).delayMs > 0L

    internal suspend fun checkTunnel(
        timeoutMs: Int,
        forcePayload: Boolean,
        publishDisplayRtt: Boolean,
        payloadMaxAgeMs: Long = 30_000L
    ): VerifiedDelayOutcome {
        val unavailable = VerifiedDelayOutcome(-1L, smallResponsePassed = false)
        if (timeoutMs <= 0) return unavailable
        val generation = connectionGeneration.get()
        val port = LocalProxyAccess.activeSocksPort
        val credentials = LocalProxyAccess.active
        fun current() = generation == connectionGeneration.get() &&
            _state.value in setOf(VpnState.CONNECTED, VpnState.RECONNECTING) &&
            LocalProxyAccess.isAvailable && LocalProxyAccess.activeSocksPort == port &&
            LocalProxyAccess.active == credentials
        if (!current()) return unavailable
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, port))
        var smallResponsePassed = false
        val ping = try {
            NetworkAccessPolicy.withChecks(context) {
                // Give 204 latency and 48 KiB payload verification independent budgets so a 2s 204 never starves payload.
                withTimeoutOrNull(timeoutMs.toLong() * 2L + 1000L) {
                    val measured = TunnelProbe.measure(proxy, TunnelProbe.PRIMARY_URL, timeoutMs,
                        priority = true, credentials = credentials)
                    if (!current()) return@withTimeoutOrNull -1L
                    smallResponsePassed = measured > 0L
                    if (smallResponsePassed) recordResponse(generation)
                    payloadHealthMutex.withLock {
                        if (!current()) return@withLock -1L
                        if (measured <= 0L) {
                            payloadProof = null
                            return@withLock -1L
                        }
                        val now = System.nanoTime() / 1_000_000
                        val fresh = payloadProof?.let { proof ->
                            proof.generation == generation && proof.port == port && proof.credentials == credentials &&
                                now - proof.checkedAtMs in 0L..payloadMaxAgeMs
                        } == true
                        if (!forcePayload && fresh) return@withLock measured
                        payloadProof = null
                        val transferred = TunnelProbe.verifyPayload(proxy, timeoutMs, priority = true, credentials = credentials)
                        if (!transferred || !current()) {
                            payloadProof = null
                            if (current()) Log.w("VpnStatusManager", "HTTP 204 succeeded but the tunnel failed the payload transfer check")
                            return@withLock -1L
                        }
                        payloadProof = PayloadProof(generation, port, credentials, System.nanoTime() / 1_000_000)
                        measured
                    }
                } ?: -1L
            }
        } catch (_: WifiRequiredException) { return unavailable }
        val displayChanged = synchronized(this) {
            if (!current()) return unavailable
            if (!torTrafficActive && _state.value == VpnState.CONNECTED) {
                insights.update(ms = ping)
                if (ping <= 0 && smallResponsePassed) insights.payloadDrops.value++
                else if (ping > 0) insights.payloadDrops.value = 0
            }
            tunnelRttMsValue = ping
            if (ping > 0L) {
                consecutiveHealthFailures = 0
                if (publishDisplayRtt) {
                    val changed = _rttMs.value != ping
                    _rttMs.value = ping
                    changed
                } else {
                    false
                }
            } else {
                consecutiveHealthFailures++
                // Avoid flashing "—" in notifications on a single transient probe timeout while traffic is active.
                if (consecutiveHealthFailures >= 2 && _rttMs.value != -1L) {
                    _rttMs.value = -1L
                    true
                } else {
                    false
                }
            }
        }
        if (displayChanged) systemUpdates.trySend(Unit)
        com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(context)
        com.danieldk.splatevpn.ui.widget.SplateQuickWidgetProvider.notifyUpdate(context)
        return VerifiedDelayOutcome(ping, smallResponsePassed)
    }

    fun updateOutboundStats(stats: Map<String, OutboundTrafficStats>) {
        _outboundStats.value = stats
    }

    fun updateFailedMultiEgressTags(tags: Set<String>) {
        _failedMultiEgressTags.value = tags
    }

    fun publishFailoverNotice(message: String) {
        _lastFailoverNotice.value = message
    }

    fun clearFailoverNotice() {
        _lastFailoverNotice.value = null
    }

    /** Direct-IP HTTPS check over the active tunnel, bypassing DNS to isolate DoH/DNS failures from dead nodes. */
    suspend fun probeDirectIpViaTunnel(timeoutMs: Int = 3000): Boolean {
        val port = LocalProxyAccess.activeSocksPort
        val credentials = LocalProxyAccess.active
        if (!LocalProxyAccess.isAvailable || port !in 1..65535) return false
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, port))
        return try {
            NetworkAccessPolicy.withChecks(context) {
                TunnelProbe.probeDirectIpConnectivity(proxy, timeoutMs = timeoutMs, priority = true, credentials = credentials)
            }
        } catch (_: WifiRequiredException) {
            false
        }
    }

    internal suspend fun measureXrayRtt(timeoutMs: Int): Long {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(SplateConstants.XRAY_SOCKS_ADDRESS, LocalProxyAccess.activeSocksPort))
        return TunnelProbe.measure(proxy, TunnelProbe.PRIMARY_URL, timeoutMs, priority = true, credentials = LocalProxyAccess.active)
    }
    /**
     * Fetches egress IP and geolocation details via Xray SOCKS5 proxy.
     * Tries multiple fallback providers.
     */
    suspend fun fetchCurrentIpDetails() = fetchCurrentIpDetailsUsing { host, path -> fetchJsonOverSocks5(host, path) }

    internal suspend fun fetchCurrentIpDetailsUsing(fetch: suspend (String, String) -> String?) = withContext(Dispatchers.IO) {
        val request = synchronized(this@VpnStatusManager) {
            _isDetectingIp.value = true
            ipRequestGeneration.incrementAndGet()
        }
        var confirmedIp: String? = null
        try {
            // 1. Fast, rate-limit-free trace first so real exit IP & country appear immediately.
            ensureActive()
            if (request != ipRequestGeneration.get()) return@withContext
            val traceText = runCatching { fetch("cloudflare.com", "/cdn-cgi/trace") }.getOrNull()
            if (!traceText.isNullOrBlank()) {
                val trace = traceText.lineSequence()
                    .mapNotNull { line ->
                        val idx = line.indexOf('=')
                        if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                    }
                    .toMap()
                val ip = trace["ip"].orEmpty()
                val code = trace["loc"].orEmpty().uppercase(java.util.Locale.ROOT)
                if (ip.isNotBlank()) {
                    confirmedIp = ip
                    val isRealCountry = code.length == 2 && code in ISO_COUNTRY_CODES
                    if (isRealCountry) {
                        val localizedCountry = java.util.Locale("", code).getDisplayCountry(java.util.Locale.getDefault())
                            .ifBlank { code }
                        synchronized(this@VpnStatusManager) {
                            if (request != ipRequestGeneration.get()) return@withContext
                            _countryName.value = localizedCountry
                            _exitCountryCode.value = code
                            _currentIp.value = ip
                            _countryFlag.value = countryCodeToEmoji(code)
                        }
                    } else if (code == "T1") {
                        // Cloudflare returns loc=T1 for Tor exit nodes; show interim Tor label while Step 2 resolves the actual country.
                        synchronized(this@VpnStatusManager) {
                            if (request != ipRequestGeneration.get()) return@withContext
                            _countryName.value = "Tor"
                            _currentIp.value = ip
                            _countryFlag.value = "🧅"
                        }
                    }
                }
            }

            // 2. Enrich with city (only if IP matches) or fallback when Cloudflare trace is unavailable.
            val geoEndpoints = listOf(
                "ipinfo.io" to "/json",
                "api.ip.sb" to "/geoip",
                "ipwho.is" to "/",
                "check.torproject.org" to "/api/ip"
            )
            for ((host, path) in geoEndpoints) {
                ensureActive()
                if (request != ipRequestGeneration.get()) return@withContext
                try {
                    val text = fetch(host, path)
                    ensureActive()
                    if (text.isNullOrBlank()) continue
                    val json = JSONObject(text)
                    if (host == "ipwho.is" && !json.optBoolean("success", false)) continue
                    val ip = json.optString("ip").ifBlank { json.optString("IP") }
                    if (ip.isBlank()) continue
                    if (confirmedIp != null && ip != confirmedIp) continue
                    val isTor = json.optBoolean("IsTor", false)
                    val rawCountry = json.optString("country")
                    val code = if (host == "ipinfo.io") rawCountry else json.optString("country_code")
                    val country = when {
                        code.length == 2 && rawCountry.equals(code, ignoreCase = true) ->
                            java.util.Locale("", code.uppercase()).getDisplayCountry(java.util.Locale.getDefault()).ifBlank { rawCountry }
                        rawCountry.isNotBlank() -> rawCountry
                        isTor -> "Tor Network"
                        else -> ""
                    }
                    val city = json.optString("city")
                    val countryName = when {
                        isTor && host == "check.torproject.org" -> "Tor Exit Node"
                        city.isNotBlank() && country.isNotBlank() -> "$city, $country"
                        country.isNotBlank() -> country
                        isTor -> "Tor Network"
                        else -> continue
                    }
                    val emoji = when {
                        isTor -> "🧅"
                        else -> json.optJSONObject("flag")?.optString("emoji").orEmpty().ifBlank { countryCodeToEmoji(code) }
                    }
                    val normalizedCode = if (isTor) null else code.trim().uppercase(java.util.Locale.ROOT)
                        .takeIf { it.length == 2 && it in ISO_COUNTRY_CODES }
                    synchronized(this@VpnStatusManager) {
                        if (request != ipRequestGeneration.get()) return@withContext
                        _countryName.value = countryName
                        if (normalizedCode != null) _exitCountryCode.value = normalizedCode
                        _currentIp.value = ip
                        _countryFlag.value = emoji
                    }
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("VpnStatusManager", "$host failed: ${e.message}")
                }
            }
        } finally {
            synchronized(this@VpnStatusManager) {
                if (request == ipRequestGeneration.get()) _isDetectingIp.value = false
            }
        }
        try { com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider.notifyUpdate(context) }
        catch (_: Exception) { }
    }
    private val baseGeoHttpClient: okhttp3.OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    @Synchronized private fun recordResponse(generation: Long) {
        if (generation == sessionToken && (_state.value == VpnState.CONNECTED || _state.value == VpnState.RECONNECTING)) {
            com.danieldk.splatevpn.data.AppPerformance.stats.success(android.os.SystemClock.elapsedRealtime())
        }
    }

    private fun fetchJsonOverSocks5(host: String, path: String): String? {
        val generation = sessionToken
        return try {
            LocalProxyAccess.socksClient(baseGeoHttpClient).newCall(
                okhttp3.Request.Builder()
                    .url("https://$host$path")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                    .header("Accept", "*/*")
                    .build()
            ).execute().use { response ->
                if (response.isSuccessful) response.body?.byteStream()?.use {
                    it.readLimited(1_000_000).toString(Charsets.UTF_8).also { body ->
                        if (body.isNotEmpty()) recordResponse(generation)
                    }
                } else null
            }
        } catch (e: Exception) {
            Log.w("VpnStatusManager", "SOCKS5 request error for $host: ${e.message}")
            null
        }
    }

    private fun countryCodeToEmoji(code: String): String {
        val upper = code.uppercase(java.util.Locale.ROOT)
        if (upper.length != 2 || upper[0] !in 'A'..'Z' || upper[1] !in 'A'..'Z' || upper !in ISO_COUNTRY_CODES) {
            return "🌐"
        }
        return try {
            val firstChar = Character.codePointAt(upper, 0) - 0x41 + 0x1F1E6
            val secondChar = Character.codePointAt(upper, 1) - 0x41 + 0x1F1E6
            String(Character.toChars(firstChar)) + String(Character.toChars(secondChar))
        } catch (e: Exception) {
            "🌐"
        }
    }

    companion object {
        private val ISO_COUNTRY_CODES: Set<String> = java.util.Locale.getISOCountries().toSet()
    }
}
