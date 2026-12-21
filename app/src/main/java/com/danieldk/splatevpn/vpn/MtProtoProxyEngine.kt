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
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

data class MtProtoProxyState(
    val running: Boolean = false,
    val port: Int = MtProtoProxyEngine.DEFAULT_PORT,
    val secret: String = MtProtoProxyEngine.generateDdSecret(),
    val allowLan: Boolean = false,
    val activeConnections: Int = 0,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val lastError: String? = null
)

/**
 * Lightweight local MTProto Proxy supporting standard `dd`-padded secrets (34 hex chars: "dd" + 16 random bytes).
 * Clients connect via `tg://proxy?server=<ip>&port=10821&secret=dd...`.
 * Decodes the client obfuscated2 handshake using the shared secret, extracts the target DC, and
 * forwards the encrypted MTProto stream to the Telegram DC (via active VPN SOCKS when running, or directly).
 */
@Singleton
class MtProtoProxyEngine @Inject constructor() {
    companion object {
        const val DEFAULT_PORT = 10821
        private const val TAG = "MtProtoProxy"

        private val DC_IPV4 = mapOf(
            1 to "149.154.175.53",
            2 to "149.154.167.51",
            3 to "149.154.175.100",
            4 to "149.154.167.91",
            5 to "91.108.56.130"
        )

        fun generateDdSecret(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return "dd" + bytes.joinToString("") { "%02x".format(it) }
        }

        fun telegramProxyDeepLink(host: String = "127.0.0.1", port: Int = DEFAULT_PORT, secret: String): String =
            "tg://proxy?server=$host&port=$port&secret=$secret"

        fun hexToSecretBytes(secret: String): ByteArray? {
            val clean = secret.trim().lowercase().removePrefix("dd")
            if (clean.length != 32 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return ByteArray(16) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        }

        internal fun isValidObfuscated2Init(init: ByteArray): Boolean {
            if (init.size < 64) return false
            if (init[0] == 0xEF.toByte()) return false
            val first4 = ((init[0].toInt() and 0xFF) shl 24) or
                ((init[1].toInt() and 0xFF) shl 16) or
                ((init[2].toInt() and 0xFF) shl 8) or
                (init[3].toInt() and 0xFF)
            val forbiddenPrefix = first4 == 0x48454144 || // HEAD
                first4 == 0x504F5354 || // POST
                first4 == 0x47455420 || // GET 
                first4 == 0x4F505449 || // OPTI
                first4 == 0xEEEEEEEE.toInt() ||
                first4 == 0xDDDDDDDD.toInt() ||
                first4 == 0x16030102 // TLS ClientHello
            if (forbiddenPrefix) return false
            if (init[4] == 0.toByte() && init[5] == 0.toByte() && init[6] == 0.toByte() && init[7] == 0.toByte()) {
                return false
            }
            return true
        }

        internal fun generateValidObfuscated2Init(random: SecureRandom = SecureRandom()): ByteArray {
            val buf = ByteArray(64)
            do {
                random.nextBytes(buf)
            } while (!isValidObfuscated2Init(buf))
            return buf
        }
    }

    private val proxyDispatcher = java.util.concurrent.ThreadPoolExecutor(
        32,
        32,
        30L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue()
    ) { task ->
        Thread(task, "splate-mtproto").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + proxyDispatcher)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var lifecycleWatchJob: Job? = null
    private val activeSockets = java.util.concurrent.CopyOnWriteArraySet<Socket>()
    private val activeCount = AtomicInteger(0)
    private val rxCounter = AtomicLong(0L)
    private val txCounter = AtomicLong(0L)
    private val lastMetricsPublishMs = AtomicLong(0L)

    private val _state = MutableStateFlow(MtProtoProxyState())
    val state: StateFlow<MtProtoProxyState> = _state.asStateFlow()

    @Synchronized
    fun regenerateSecret(): String {
        val next = generateDdSecret()
        val wasRunning = _state.value.running
        val port = _state.value.port
        val allowLan = _state.value.allowLan
        _state.value = _state.value.copy(secret = next)
        if (wasRunning) {
            start(port = port, secret = next, allowLan = allowLan)
        }
        return next
    }

    @Synchronized
    fun start(
        port: Int = DEFAULT_PORT,
        secret: String = _state.value.secret,
        allowLan: Boolean = false
    ): Boolean {
        val secretBytes = hexToSecretBytes(secret) ?: run {
            _state.value = _state.value.copy(lastError = "Некорректный dd-секрет")
            return false
        }
        stop()
        return try {
            val bindAddr = InetAddress.getByName(if (allowLan) "0.0.0.0" else "127.0.0.1")
            val socket = ServerSocket(port, 64, bindAddr)
            serverSocket = socket
            rxCounter.set(0L)
            txCounter.set(0L)
            activeCount.set(0)
            _state.value = MtProtoProxyState(
                running = true,
                port = port,
                secret = secret,
                allowLan = allowLan
            )
            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    launch { handleClient(client, secretBytes) }
                }
            }
            lifecycleWatchJob?.cancel()
            lifecycleWatchJob = scope.launch {
                launch {
                    var lastGen = LocalProxyAccess.generationFlow.value
                    LocalProxyAccess.generationFlow.collect { gen ->
                        if (gen != lastGen) {
                            lastGen = gen
                            resetActiveSockets("VPN reconnected")
                        }
                    }
                }
                launch {
                    var lastNet = LocalProxyAccess.networkEpochFlow.value
                    LocalProxyAccess.networkEpochFlow.collect { epoch ->
                        if (epoch != lastNet) {
                            lastNet = epoch
                            resetActiveSockets("network changed")
                        }
                    }
                }
            }
            Log.i(TAG, "Started MTProto proxy on ${bindAddr.hostAddress}:$port")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start MTProto proxy", e)
            _state.value = _state.value.copy(running = false, lastError = e.localizedMessage)
            false
        }
    }

    private fun resetActiveSockets(reason: String) {
        if (activeSockets.isEmpty()) return
        Log.i(TAG, "Resetting ${activeSockets.size} MTProto sockets ($reason)")
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        lifecycleWatchJob?.cancel()
        lifecycleWatchJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        activeCount.set(0)
        _state.update { it.copy(running = false, activeConnections = 0) }
    }

    private fun handleClient(client: Socket, secretBytes: ByteArray) {
        activeSockets.add(client)
        activeCount.incrementAndGet()
        publishMetrics()
        var upstream: Socket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = 15_000
            val clientIn = DataInputStream(client.getInputStream())
            val clientOut = client.getOutputStream()

            val init64 = ByteArray(64)
            clientIn.readFully(init64)

            val decKey = MessageDigest.getInstance("SHA-256").run {
                update(init64, 8, 32)
                update(secretBytes)
                digest()
            }
            val decIv = init64.copyOfRange(40, 56)
            val rev = init64.copyOfRange(8, 56).reversedArray()
            val encKey = MessageDigest.getInstance("SHA-256").run {
                update(rev, 0, 32)
                update(secretBytes)
                digest()
            }
            val encIv = rev.copyOfRange(32, 48)

            val clientDecrypt = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(decKey, "AES"), IvParameterSpec(decIv))
            }
            val clientEncrypt = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(encIv))
            }

            val decryptedInit = clientDecrypt.update(init64) ?: return
            val protoTag = ByteBuffer.wrap(decryptedInit, 56, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val validTag = protoTag == 0xEFEFEFEF.toInt() ||
                protoTag == 0xEEEEEEEE.toInt() ||
                protoTag == 0xDDDDDDDD.toInt()
            if (!validTag) return

            val rawDc = ByteBuffer.wrap(decryptedInit, 60, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            val dc = kotlin.math.abs(rawDc).coerceIn(1, 5)
            val dcIp = DC_IPV4[dc] ?: "149.154.167.51"

            // Build fresh obfuscated2 handshake to real Telegram DC (excluding forbidden prefixes)
            val dcInit = generateValidObfuscated2Init()
            System.arraycopy(decryptedInit, 56, dcInit, 56, 8)
            val dcEncKey = dcInit.copyOfRange(8, 40)
            val dcEncIv = dcInit.copyOfRange(40, 56)
            val dcRev = dcInit.copyOfRange(8, 56).reversedArray()
            val dcDecKey = dcRev.copyOfRange(0, 32)
            val dcDecIv = dcRev.copyOfRange(32, 48)

            val dcEncrypt = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(dcEncKey, "AES"), IvParameterSpec(dcEncIv))
            }
            val dcDecrypt = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(dcDecKey, "AES"), IvParameterSpec(dcDecIv))
            }
            val encryptedDcInit = dcEncrypt.update(dcInit) ?: return
            System.arraycopy(encryptedDcInit, 56, dcInit, 56, 8)

            upstream = openUpstreamSocket(dcIp, 443)
            activeSockets.add(upstream)
            upstream.tcpNoDelay = true
            val upOut = upstream.getOutputStream()
            val upIn = upstream.getInputStream()
            upOut.write(dcInit)
            upOut.flush()

            client.soTimeout = 0
            var downJob: Job? = null
            try {
                downJob = scope.launch {
                    val buf = ByteArray(16 * 1024)
                    try {
                        while (isActive) {
                            val n = upIn.read(buf)
                            if (n <= 0) break
                            val plain = dcDecrypt.update(buf, 0, n) ?: continue
                            val reEnc = clientEncrypt.update(plain) ?: continue
                            clientOut.write(reEnc)
                            clientOut.flush()
                            rxCounter.addAndGet(n.toLong())
                            publishMetrics(force = false)
                        }
                    } catch (_: Exception) {
                    } finally {
                        runCatching { client.close() }
                    }
                }

                val upBuf = ByteArray(16 * 1024)
                while (true) {
                    val n = try {
                        clientIn.read(upBuf)
                    } catch (_: IOException) {
                        -1
                    }
                    if (n <= 0) break
                    val plain = clientDecrypt.update(upBuf, 0, n) ?: continue
                    val reEnc = dcEncrypt.update(plain) ?: continue
                    upOut.write(reEnc)
                    upOut.flush()
                    txCounter.addAndGet(n.toLong())
                    publishMetrics(force = false)
                }
            } finally {
                downJob?.cancel()
            }
        } catch (_: IOException) {
            // Normal socket closure / reset
        } catch (e: Exception) {
            if (_state.value.running) _state.update { it.copy(lastError = e.localizedMessage) }
        } finally {
            upstream?.let { activeSockets.remove(it) }
            activeSockets.remove(client)
            runCatching { upstream?.close() }
            runCatching { client.close() }
            activeCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            publishMetrics(force = true)
        }
    }

    private fun openUpstreamSocket(host: String, port: Int): Socket {
        if (LocalProxyAccess.isAvailable) {
            return Socket().apply {
                LocalProxyAccess.connectSocks(
                    socket = this,
                    proxyPort = LocalProxyAccess.activeSocksPort,
                    credentials = LocalProxyAccess.active,
                    host = host,
                    port = port,
                    timeoutMs = 8_000
                )
            }
        }
        return Socket().apply {
            connect(InetSocketAddress(host, port), 8_000)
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
