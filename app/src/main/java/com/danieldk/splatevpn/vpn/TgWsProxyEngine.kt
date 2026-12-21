package com.danieldk.splatevpn.vpn

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

enum class TgWsTransportMode(
    val id: String,
    val titleRu: String,
    val titleEn: String
) {
    DIRECT("direct", "Напрямую", "Direct"),
    VIA_VPN("vpn", "Через VPN", "Via VPN");

    fun displayTitle(russian: Boolean): String = if (russian) titleRu else titleEn

    companion object {
        fun fromId(id: String?): TgWsTransportMode? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

data class TgWsState(
    val running: Boolean = false,
    val port: Int = TgWsProxyEngine.DEFAULT_PORT,
    val transportMode: TgWsTransportMode = TgWsTransportMode.DIRECT,
    val customWsUrl: String = "",
    val activeConnections: Int = 0,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val lastDc: Int? = null,
    val lastMedia: Boolean = false,
    val lastWsLatencyMs: Long? = null,
    val telegramConnected: Boolean = false,
    val recentLogs: List<String> = emptyList(),
    val lastError: String? = null
)

/**
 * Autonomous Telegram WebSocket Proxy (`tgws` / `tg-ws-proxy` style).
 * Listens on 127.0.0.1:<port> as a SOCKS5 proxy and tunnels Telegram MTProto TCP
 * streams over `wss://kws{1..5}.web.telegram.org/apiws` with `Sec-WebSocket-Protocol: binary`.
 */
@Singleton
class TgWsProxyEngine @Inject constructor() {
    companion object {
        const val DEFAULT_PORT = 10820
        private const val TAG = "TgWsProxy"

        fun telegramSocksDeepLink(port: Int = DEFAULT_PORT): String =
            "tg://socks?server=127.0.0.1&port=$port"

        private val NAMED_DC_HOSTS = mapOf(
            1 to "pluto",
            2 to "venus",
            3 to "aurora",
            4 to "vesta",
            5 to "flora"
        )

        /** Alternative Telegram Web frontend IPs that often bypass ISP IP-throttling of standard DC IPs. */
        internal val WEB_FRONTEND_IPS = listOf(
            "149.154.167.220",
            "149.154.167.222",
            "149.154.175.205"
        )

        /**
         * Parses one or more comma/newline-separated `wss://` relay templates for failover.
         */
        fun parseCustomRelayUrls(rawTemplate: String, dc: Int): List<String> {
            val safeDc = dc.coerceIn(1, 5)
            return rawTemplate
                .split('\n', ',', ';')
                .map { it.trim() }
                .filter { it.startsWith("wss://", ignoreCase = true) }
                .map { it.replace("{dc}", safeDc.toString(), ignoreCase = true) }
                .distinct()
        }

        fun wsUrlForDc(dc: Int, media: Boolean = false, customTemplate: String = ""): String {
            val safeDc = dc.coerceIn(1, 5)
            val customRelays = parseCustomRelayUrls(customTemplate, safeDc)
            if (customRelays.isNotEmpty()) {
                return customRelays.first()
            }
            val suffix = if (media) "-1" else ""
            return "wss://kws$safeDc$suffix.web.telegram.org/apiws"
        }

        fun namedWsUrlForDc(dc: Int, media: Boolean = false): String {
            val safeDc = dc.coerceIn(1, 5)
            val name = NAMED_DC_HOSTS[safeDc] ?: "venus"
            val suffix = if (media) "-1" else ""
            return "wss://$name$suffix.web.telegram.org/apiws"
        }

        /** Maps known Telegram DC IPv4 or IPv6 addresses to DC 1..5. */
        fun dcFromIp(ip: String): Int? {
            val lower = ip.trim().lowercase()
            if (":" in lower) {
                return when {
                    "f001:" in lower -> 1
                    "f002:" in lower -> 2
                    "f003:" in lower -> 3
                    "f004:" in lower -> 4
                    "f005:" in lower -> 5
                    else -> null
                }
            }
            return dcFromIpv4(lower)
        }

        /** Maps known Telegram DC IPv4 ranges to DC 1..5. */
        fun dcFromIpv4(ip: String): Int? {
            val parts = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (parts.size != 4) return null
            val (a, b, c, d) = parts
            return when {
                a == 149 && b == 154 && c == 175 && d in 50..59 -> 1
                a == 149 && b == 154 && c == 175 && d in 100..115 -> 3
                a == 149 && b == 154 && c == 175 -> 1
                a == 149 && b == 154 && c == 167 && d in 40..90 -> 2
                a == 149 && b == 154 && c == 167 && d in 91..99 -> 4
                a == 149 && b == 154 && c in 164..167 -> 2
                a == 149 && b == 154 && c == 171 -> 5
                a == 91 && b == 108 && c in 4..7 -> 4
                a == 91 && b == 108 && c in 56..59 -> 5
                a == 91 && b == 108 && c in 8..11 -> 2
                a == 95 && b == 161 && c == 76 -> 2
                else -> null
            }
        }

        /**
         * Extracts the target Telegram DC (1..5) and whether it's a media DC (negative dc_id)
         * from a 64-byte MTProto obfuscated2 init frame.
         */
        fun extractDcInfoFromObfuscated2Init(init64: ByteArray): Pair<Int, Boolean>? {
            if (init64.size < 64) return null
            return runCatching {
                val key = init64.copyOfRange(8, 40)
                val iv = init64.copyOfRange(40, 56)
                val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                val decrypted = cipher.update(init64) ?: return null
                if (decrypted.size < 64) return null
                val protoTag = ByteBuffer.wrap(decrypted, 56, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val validTag = protoTag == 0xEFEFEFEF.toInt() ||
                    protoTag == 0xEEEEEEEE.toInt() ||
                    protoTag == 0xDDDDDDDD.toInt()
                if (!validTag) return null
                val rawDc = ByteBuffer.wrap(decrypted, 60, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val absDc = kotlin.math.abs(rawDc)
                absDc.takeIf { it in 1..5 }?.let { it to (rawDc < 0) }
            }.getOrNull()
        }

        fun extractDcFromObfuscated2Init(init64: ByteArray): Int? =
            extractDcInfoFromObfuscated2Init(init64)?.first
    }

    private val proxyDispatcher = java.util.concurrent.ThreadPoolExecutor(
        32,
        32,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue()
    ) { task ->
        Thread(task, "splate-tgws").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + proxyDispatcher)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var vpnWatchJob: Job? = null
    private var networkWatchJob: Job? = null
    private val activeSockets = java.util.concurrent.CopyOnWriteArraySet<WebSocket>()
    private val activeClientSockets = java.util.concurrent.CopyOnWriteArraySet<Socket>()
    private val logRing = java.util.ArrayDeque<String>(40)
    private val activeCount = AtomicInteger(0)
    private val rxCounter = AtomicLong(0L)
    private val txCounter = AtomicLong(0L)
    private val lastMetricsPublishMs = AtomicLong(0L)

    @Synchronized
    private fun appendLog(line: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        if (logRing.size >= 40) logRing.removeFirst()
        logRing.addLast("[$ts] $line")
        val snapshot = logRing.toList()
        _state.update { it.copy(recentLogs = snapshot) }
    }

    @Synchronized
    fun exportLogs(): String = logRing.joinToString("\n")

    @Synchronized
    fun clearLogs() {
        logRing.clear()
        _state.update { it.copy(recentLogs = emptyList()) }
    }

    private fun resetActiveWebSockets(reason: String) {
        val wsCount = activeSockets.size
        val clientCount = activeClientSockets.size
        if (wsCount == 0 && clientCount == 0) return
        if (wsCount > 0) appendLog("Reset $wsCount WS ($reason)")
        activeSockets.forEach { ws -> runCatching { ws.cancel() } }
        activeSockets.clear()
        activeClientSockets.forEach { sock -> runCatching { sock.close() } }
        activeClientSockets.clear()
    }

    private val baseWsClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(4500, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    private val webFrontendIpClient: OkHttpClient by lazy {
        baseWsClient.newBuilder()
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname.endsWith(".web.telegram.org", ignoreCase = true)) {
                        return WEB_FRONTEND_IPS.map { InetAddress.getByName(it) }
                    }
                    return okhttp3.Dns.SYSTEM.lookup(hostname)
                }
            })
            .build()
    }

    @Volatile private var activeTransportMode: TgWsTransportMode = TgWsTransportMode.DIRECT
    @Volatile private var activeCustomWsUrl: String = ""
    @Volatile private var preferWebFrontendIp: Boolean = false

    private fun resolveAttemptPlans(dc: Int, isMedia: Boolean): List<Pair<String, OkHttpClient>> {
        val customRelays = parseCustomRelayUrls(activeCustomWsUrl, dc)
        val primaryUrl = wsUrlForDc(dc, media = isMedia, customTemplate = "")
        val hasCustom = customRelays.isNotEmpty()
        return when (activeTransportMode) {
            TgWsTransportMode.DIRECT -> {
                if (hasCustom) {
                    customRelays.map { it to baseWsClient } + listOf(primaryUrl to webFrontendIpClient)
                } else {
                    val namedUrl = namedWsUrlForDc(dc, media = isMedia)
                    if (preferWebFrontendIp) {
                        listOf(
                            primaryUrl to webFrontendIpClient,
                            namedUrl to webFrontendIpClient,
                            primaryUrl to baseWsClient
                        )
                    } else {
                        listOf(
                            primaryUrl to baseWsClient,
                            primaryUrl to webFrontendIpClient,
                            namedUrl to webFrontendIpClient
                        )
                    }
                }
            }
            TgWsTransportMode.VIA_VPN -> {
                if (!LocalProxyAccess.isAvailable) {
                    throw IOException("VPN не подключён. Включите VPN или выберите режим «Напрямую».")
                }
                val client = LocalProxyAccess.socksClient(baseWsClient)
                if (hasCustom) customRelays.map { it to client } + listOf(primaryUrl to client)
                else listOf(primaryUrl to client)
            }
        }
    }

    private val _state = MutableStateFlow(TgWsState())
    val state: StateFlow<TgWsState> = _state.asStateFlow()

    @Synchronized
    fun start(
        port: Int = DEFAULT_PORT,
        transportMode: TgWsTransportMode = TgWsTransportMode.DIRECT,
        customWsUrl: String = ""
    ): Boolean {
        val cleanCustom = customWsUrl.trim()
        if (_state.value.running &&
            serverSocket?.isClosed == false &&
            _state.value.port == port &&
            _state.value.transportMode == transportMode &&
            _state.value.customWsUrl == cleanCustom
        ) {
            return true
        }
        stop()
        return try {
            val socket = ServerSocket(port, 64, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            activeTransportMode = transportMode
            activeCustomWsUrl = cleanCustom
            rxCounter.set(0L)
            txCounter.set(0L)
            activeCount.set(0)
            _state.value = TgWsState(
                running = true,
                port = port,
                transportMode = transportMode,
                customWsUrl = cleanCustom
            )

            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    launch { handleClient(client) }
                }
            }
            vpnWatchJob?.cancel()
            if (transportMode == TgWsTransportMode.VIA_VPN) {
                var lastGen = LocalProxyAccess.generationFlow.value
                vpnWatchJob = scope.launch {
                    LocalProxyAccess.generationFlow.collect { gen ->
                        if (gen != lastGen) {
                            lastGen = gen
                            resetActiveWebSockets("VPN reconnected")
                        }
                    }
                }
            }
            networkWatchJob?.cancel()
            var lastNet = LocalProxyAccess.networkEpochFlow.value
            networkWatchJob = scope.launch {
                LocalProxyAccess.networkEpochFlow.collect { epoch ->
                    if (epoch != lastNet) {
                        lastNet = epoch
                        resetActiveWebSockets("network handover")
                    }
                }
            }
            appendLog("Started :$port (${transportMode.id})")
            Log.i(TAG, "Started tgws SOCKS5 proxy on 127.0.0.1:$port (mode=${transportMode.id})")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start tgws proxy on port $port", e)
            _state.value = TgWsState(
                running = false,
                port = port,
                transportMode = transportMode,
                customWsUrl = cleanCustom,
                lastError = e.localizedMessage
            )
            false
        }
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        vpnWatchJob?.cancel()
        vpnWatchJob = null
        networkWatchJob?.cancel()
        networkWatchJob = null
        resetActiveWebSockets("stop")
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeCount.set(0)
        _state.update { it.copy(running = false, activeConnections = 0) }
    }

    private fun handleClient(client: Socket) {
        activeClientSockets.add(client)
        activeCount.incrementAndGet()
        publishMetrics()
        var webSocket: WebSocket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = 15_000
            val input = DataInputStream(BufferedInputStream(client.getInputStream()))
            val output = client.getOutputStream()

            // 1. SOCKS5 Greeting
            val ver = input.readUnsignedByte()
            if (ver != 0x05) return
            val nMethods = input.readUnsignedByte()
            val methods = ByteArray(nMethods)
            input.readFully(methods)
            output.write(byteArrayOf(0x05, 0x00)) // No auth required
            output.flush()

            // 2. SOCKS5 CONNECT Request
            val reqVer = input.readUnsignedByte()
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()
            if (reqVer != 0x05 || cmd != 0x01) {
                output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            val destHost = when (atyp) {
                0x01 -> {
                    val addr = ByteArray(4)
                    input.readFully(addr)
                    Inet4Address.getByAddress(addr).hostAddress.orEmpty()
                }
                0x03 -> {
                    val len = input.readUnsignedByte()
                    val buf = ByteArray(len)
                    input.readFully(buf)
                    String(buf, Charsets.UTF_8)
                }
                0x04 -> {
                    val addr = ByteArray(16)
                    input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress.orEmpty()
                }
                else -> return
            }
            val destPort = input.readUnsignedShort()

            // Reply SOCKS5 success so Telegram immediately sends its 64-byte obfuscated2 init
            output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
            output.flush()

            // Peek first chunk (up to 64 bytes) to inspect MTProto DC if needed
            val firstBuf = ByteArray(16 * 1024)
            val firstRead = input.read(firstBuf)
            if (firstRead <= 0) return

            val initInfo = if (firstRead >= 64) extractDcInfoFromObfuscated2Init(firstBuf.copyOf(64)) else null
            val dc = initInfo?.first ?: dcFromIp(destHost) ?: 2
            val isMedia = initInfo?.second == true
            _state.update { it.copy(lastDc = dc, lastMedia = isMedia, telegramConnected = true) }
            appendLog("Client -> DC$dc${if (isMedia) " (Media)" else ""} [$destHost:$destPort]")

            // 3. Open WebSocket to Telegram DC (with automatic fallback to Telegram web-frontend IPs & named hosts)
            val attemptPlans = try {
                resolveAttemptPlans(dc, isMedia)
            } catch (e: IOException) {
                _state.update { it.copy(lastError = e.message) }
                return
            }

            var closeLatch = CountDownLatch(1)
            var opened = false
            var lastOpenError: String? = null

            for ((wsUrl, httpClient) in attemptPlans) {
                val openLatch = CountDownLatch(1)
                val currentCloseLatch = CountDownLatch(1)
                var attemptOpened = false
                var attemptError: Throwable? = null

                val request = Request.Builder()
                    .url(wsUrl)
                    .header("Origin", "https://web.telegram.org")
                    .header("Sec-WebSocket-Protocol", "binary")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
                    .build()

                val startedAt = System.currentTimeMillis()
                val activeClient = com.danieldk.splatevpn.di.SharedNetworkPools.activeClient(httpClient)
                val candidateWs = activeClient.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, response: Response) {
                        attemptOpened = true
                        openLatch.countDown()
                    }

                    override fun onMessage(ws: WebSocket, bytes: ByteString) {
                        try {
                            val arr = bytes.toByteArray()
                            output.write(arr)
                            output.flush()
                            rxCounter.addAndGet(arr.size.toLong())
                            publishMetrics(force = false)
                        } catch (_: IOException) {
                            ws.close(1000, "client closed")
                            currentCloseLatch.countDown()
                        }
                    }

                    override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                        ws.close(code, reason)
                        currentCloseLatch.countDown()
                        if (attemptOpened) runCatching { client.close() }
                    }

                    override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                        currentCloseLatch.countDown()
                        if (attemptOpened) runCatching { client.close() }
                    }

                    override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                        attemptError = t
                        openLatch.countDown()
                        currentCloseLatch.countDown()
                        if (attemptOpened) runCatching { client.close() }
                    }
                })

                if (openLatch.await(6, TimeUnit.SECONDS) && attemptOpened) {
                    if (!_state.value.running) {
                        runCatching { candidateWs.cancel() }
                        return
                    }
                    val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                    webSocket = candidateWs
                    activeSockets.add(candidateWs)
                    closeLatch = currentCloseLatch
                    opened = true
                    if (httpClient === webFrontendIpClient) preferWebFrontendIp = true
                    _state.update { it.copy(lastWsLatencyMs = latencyMs) }
                    appendLog("WS OK ${wsUrl.removePrefix("wss://")} (${latencyMs}ms)")
                    break
                } else {
                    runCatching { candidateWs.cancel() }
                    lastOpenError = attemptError?.localizedMessage ?: "WS connect timeout"
                    appendLog("WS FAIL ${wsUrl.removePrefix("wss://")}: $lastOpenError")
                    Log.w(TAG, "WS attempt failed for $wsUrl (dest=$destHost:$destPort): $lastOpenError")
                }
            }

            if (!opened || webSocket == null) {
                val msg = lastOpenError ?: "WS connect timeout"
                val friendlyError = when {
                    msg.contains("ECONNREFUSED", ignoreCase = true) && _state.value.transportMode == TgWsTransportMode.VIA_VPN ->
                        "VPN не запущен. Включите VPN или выберите «Напрямую»."
                    else -> msg
                }
                _state.update { it.copy(lastError = friendlyError) }
                return
            }
            _state.update { it.copy(lastError = null) }

            // Forward initial chunk + stream remaining TCP bytes -> WS binary frames
            client.soTimeout = 0
            webSocket.send(firstBuf.toByteString(0, firstRead))
            txCounter.addAndGet(firstRead.toLong())
            publishMetrics(force = true)

            val buffer = ByteArray(16 * 1024)
            while (closeLatch.count > 0) {
                val read = try {
                    input.read(buffer)
                } catch (_: IOException) {
                    -1
                }
                if (read <= 0) break
                // Avoid unbounded OkHttp WS write queue growth on slow uplinks.
                var waitTries = 0
                while (webSocket.queueSize() > 2L * 1024 * 1024 && closeLatch.count > 0 && waitTries < 200) {
                    Thread.sleep(15)
                    waitTries++
                }
                if (closeLatch.count == 0L || !webSocket.send(buffer.toByteString(0, read))) break
                txCounter.addAndGet(read.toLong())
                publishMetrics(force = false)
            }
        } catch (_: Exception) {
            // Normal socket close / timeout
        } finally {
            activeClientSockets.remove(client)
            webSocket?.let { activeSockets.remove(it) }
            runCatching { webSocket?.close(1000, "done") }
            runCatching { client.close() }
            activeCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            publishMetrics(force = true)
        }
    }

    private fun publishMetrics(force: Boolean = true) {
        if (!force) {
            val now = android.os.SystemClock.elapsedRealtime()
            val prev = lastMetricsPublishMs.get()
            if (now - prev < 250L || !lastMetricsPublishMs.compareAndSet(prev, now)) return
        } else {
            lastMetricsPublishMs.set(android.os.SystemClock.elapsedRealtime())
        }
        _state.update {
            it.copy(
                activeConnections = activeCount.get().coerceAtLeast(0),
                rxBytes = rxCounter.get(),
                txBytes = txCounter.get()
            )
        }
    }
}
