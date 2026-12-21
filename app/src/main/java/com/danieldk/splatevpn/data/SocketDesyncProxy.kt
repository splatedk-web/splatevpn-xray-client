package com.danieldk.splatevpn.data

import android.net.Network
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Method
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Low-level first-payload sender hook so JVM unit tests can exercise all strategies
 * without Android Os calls while real Android runtime uses native `android.system.Os`
 * (`IP_TTL`, `IPV6_UNICAST_HOPS`, `TCP_NODELAY`, `MSG_OOB`).
 */
internal interface DesyncPayloadSender {
    fun sendFirstPayload(socket: Socket, data: ByteArray, length: Int, strategy: SocketDesyncStrategy)
}

internal object AndroidOsDesyncSender : DesyncPayloadSender {
    private const val DEFAULT_TTL = 64

    override fun sendFirstPayload(socket: Socket, data: ByteArray, length: Int, strategy: SocketDesyncStrategy) {
        if (length <= 0) return
        val out = socket.getOutputStream()
        runCatching { socket.tcpNoDelay = true }

        val tls = TlsClientHelloParser.parse(data, length)
        if (tls != null) {
            sendTlsPayload(socket, out, data, length, tls, strategy)
            return
        }
        val http = HttpDesyncTransform.parse(data, length)
        if (http != null) {
            sendHttpPayload(socket, out, data, length, http, strategy)
            return
        }
        // Unknown binary protocol (e.g., Shadowsocks / VMess / obfs4): split first 2 bytes + rest.
        if (length > 4) {
            val splitAt = minOf(2, length - 1)
            writeChunk(out, data, 0, splitAt)
            pause(strategy.splitDelayMs)
            writeChunk(out, data, splitAt, length - splitAt)
        } else {
            writeChunk(out, data, 0, length)
        }
    }

    private fun sendTlsPayload(
        socket: Socket,
        out: OutputStream,
        data: ByteArray,
        length: Int,
        tls: TlsClientHelloInfo,
        strategy: SocketDesyncStrategy
    ) {
        val midPayload = ((tls.midSld ?: (tls.payloadStart + tls.recordLength / 2)) - tls.payloadStart)
            .coerceIn(1, (tls.recordLength - 1).coerceAtLeast(1))
        val hostStartPayload = tls.hostStart?.let { (it - tls.payloadStart).coerceIn(1, tls.recordLength - 1) }
        val hostEndPayload = tls.hostEnd?.let { (it - tls.payloadStart).coerceIn(1, tls.recordLength - 1) }
        val sniExtPayload = tls.sniExtOffset?.let { (it - tls.payloadStart).coerceIn(1, tls.recordLength - 1) }

        when (strategy.method) {
            DesyncMethod.TLS_RECORD_SPLIT -> {
                val cuts = if (strategy.splitAtPos1) listOf(1, midPayload) else listOf(midPayload)
                val records = TlsClientHelloParser.splitFirstRecord(data, length, tls, cuts)
                writeRecordsWithPause(out, records, strategy.splitDelayMs)
            }

            DesyncMethod.TLS_RECORD_MICRO_SPLIT -> {
                val step = strategy.recordChunkBytes.coerceIn(8, 128)
                val cuts = buildList {
                    var offset = step
                    while (offset < tls.recordLength) {
                        add(offset)
                        offset += step
                    }
                }
                val records = TlsClientHelloParser.splitFirstRecord(data, length, tls, cuts)
                writeRecordsWithPause(out, records, strategy.splitDelayMs)
            }

            DesyncMethod.TCP_MULTI_SPLIT -> {
                val cuts = buildList {
                    add(1)
                    sniExtPayload?.let { add(tls.payloadStart + it + 1) }
                    hostStartPayload?.let { add(tls.payloadStart + it + 1) }
                    add(tls.payloadStart + midPayload)
                    hostEndPayload?.let { add(tls.payloadStart + it - 1) }
                }.filter { it in 1 until length }.distinct().sorted()
                writeRawSplits(out, data, length, cuts, strategy.splitDelayMs)
            }

            DesyncMethod.DISORDER_TTL -> {
                val splitAt = (tls.payloadStart + midPayload).coerceIn(1, length - 1)
                sendWithDisorderTtl(socket, out, data, 0, splitAt, splitAt, length - splitAt, strategy.ttl, strategy.splitDelayMs)
            }

            DesyncMethod.TLS_RECORD_AND_DISORDER, DesyncMethod.HTTP_AND_TLS_COMBO -> {
                val records = TlsClientHelloParser.splitFirstRecord(data, length, tls, listOf(midPayload))
                if (records.size >= 2) {
                    sendRecordPairWithDisorderTtl(socket, out, records, strategy.ttl, strategy.splitDelayMs)
                } else {
                    writeRecordsWithPause(out, records, strategy.splitDelayMs)
                }
            }

            DesyncMethod.OOB_URGENT -> {
                val splitAt = if (strategy.splitAtPos1) 1 else (tls.payloadStart + midPayload).coerceIn(1, length - 1)
                sendWithOob(socket, out, data, 0, splitAt, splitAt, length - splitAt, strategy.oobByte, strategy.splitDelayMs)
            }

            DesyncMethod.TLS_RECORD_AND_OOB -> {
                val records = TlsClientHelloParser.splitFirstRecord(data, length, tls, listOf(midPayload))
                if (records.size >= 2) {
                    val first = records[0]
                    writeChunk(out, first, 0, first.size)
                    sendOobByte(socket, strategy.oobByte)
                    pause(strategy.splitDelayMs)
                    for (i in 1 until records.size) {
                        writeChunk(out, records[i], 0, records[i].size)
                        if (i + 1 < records.size) pause(strategy.splitDelayMs)
                    }
                } else {
                    writeRecordsWithPause(out, records, strategy.splitDelayMs)
                }
            }

            DesyncMethod.DISORDER_AND_OOB -> {
                val splitAt = (tls.payloadStart + midPayload).coerceIn(1, length - 1)
                withLowTtl(socket, strategy.ttl) {
                    writeChunk(out, data, 0, splitAt)
                    sendOobByte(socket, strategy.oobByte)
                }
                pause(strategy.splitDelayMs)
                writeChunk(out, data, splitAt, length - splitAt)
            }
        }
    }

    private fun sendHttpPayload(
        socket: Socket,
        out: OutputStream,
        data: ByteArray,
        length: Int,
        http: HttpDesyncTransform.HttpInfo,
        strategy: SocketDesyncStrategy
    ) {
        val transformed = if (strategy.httpHostCase) {
            HttpDesyncTransform.applyHostCase(data, length, http)
        } else {
            data.copyOf(length)
        }
        val midHost = (http.hostValueStart + ((http.hostValueEnd - http.hostValueStart) / 2).coerceAtLeast(1))
            .coerceIn(1, transformed.size - 1)
        when (strategy.method) {
            DesyncMethod.DISORDER_TTL,
            DesyncMethod.TLS_RECORD_AND_DISORDER,
            DesyncMethod.HTTP_AND_TLS_COMBO -> {
                sendWithDisorderTtl(
                    socket, out, transformed, 0, midHost, midHost, transformed.size - midHost,
                    strategy.ttl, strategy.splitDelayMs
                )
            }

            DesyncMethod.OOB_URGENT,
            DesyncMethod.TLS_RECORD_AND_OOB,
            DesyncMethod.DISORDER_AND_OOB -> {
                sendWithOob(
                    socket, out, transformed, 0, midHost, midHost, transformed.size - midHost,
                    strategy.oobByte, strategy.splitDelayMs
                )
            }

            else -> {
                writeRawSplits(
                    out, transformed, transformed.size,
                    listOf(2, http.hostValueStart + 1, midHost).filter { it in 1 until transformed.size }.distinct().sorted(),
                    strategy.splitDelayMs
                )
            }
        }
    }

    private fun writeRecordsWithPause(out: OutputStream, records: List<ByteArray>, delayMs: Long) {
        records.forEachIndexed { idx, rec ->
            writeChunk(out, rec, 0, rec.size)
            if (idx + 1 < records.size) pause(delayMs)
        }
    }

    private fun writeRawSplits(out: OutputStream, data: ByteArray, length: Int, cuts: List<Int>, delayMs: Long) {
        var prev = 0
        for (cut in cuts) {
            if (cut > prev && cut < length) {
                writeChunk(out, data, prev, cut - prev)
                pause(delayMs)
                prev = cut
            }
        }
        if (prev < length) writeChunk(out, data, prev, length - prev)
    }

    private fun sendWithDisorderTtl(
        socket: Socket,
        out: OutputStream,
        data: ByteArray,
        firstOff: Int,
        firstLen: Int,
        secondOff: Int,
        secondLen: Int,
        ttl: Int,
        delayMs: Long
    ) {
        withLowTtl(socket, ttl) {
            writeChunk(out, data, firstOff, firstLen)
        }
        pause(delayMs)
        writeChunk(out, data, secondOff, secondLen)
    }

    private fun sendRecordPairWithDisorderTtl(
        socket: Socket,
        out: OutputStream,
        records: List<ByteArray>,
        ttl: Int,
        delayMs: Long
    ) {
        withLowTtl(socket, ttl) {
            writeChunk(out, records[0], 0, records[0].size)
        }
        pause(delayMs)
        for (i in 1 until records.size) {
            writeChunk(out, records[i], 0, records[i].size)
            if (i + 1 < records.size) pause(delayMs)
        }
    }

    private fun sendWithOob(
        socket: Socket,
        out: OutputStream,
        data: ByteArray,
        firstOff: Int,
        firstLen: Int,
        secondOff: Int,
        secondLen: Int,
        oobByte: Byte,
        delayMs: Long
    ) {
        writeChunk(out, data, firstOff, firstLen)
        sendOobByte(socket, oobByte)
        pause(delayMs)
        writeChunk(out, data, secondOff, secondLen)
    }

    private inline fun withLowTtl(socket: Socket, ttl: Int, block: () -> Unit) {
        val safeTtl = ttl.coerceIn(1, 16)
        val isIpv6 = socket.inetAddress is Inet6Address
        val applied = setSocketTtl(socket, safeTtl, isIpv6)
        try {
            block()
        } finally {
            if (applied) setSocketTtl(socket, DEFAULT_TTL, isIpv6)
        }
    }

    private val socketGetFdMethod: Method? by lazy {
        runCatching { Socket::class.java.getMethod("getFileDescriptor\$") }.getOrNull()
    }

    private val datagramGetFdMethod: Method? by lazy {
        runCatching { DatagramSocket::class.java.getMethod("getFileDescriptor\$") }.getOrNull()
    }

    /**
     * Safely borrows the OS [FileDescriptor] of a live [Socket] without closing or invalidating it.
     * On API 29+ (Android 10+), [ParcelFileDescriptor.fromSocket] dup()s the FD so `.use {}` is safe.
     * On API 26-28 (Android 8-9), `fromSocket` wraps the original `impl.fd` without dup(), so closing
     * or detaching the PFD would break the live socket; read `getFileDescriptor$()` directly instead.
     */
    internal inline fun <T> withSocketFd(
        socket: Socket,
        sdkInt: Int = Build.VERSION.SDK_INT,
        block: (FileDescriptor) -> T
    ): T? {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            return ParcelFileDescriptor.fromSocket(socket)?.use { pfd -> block(pfd.fileDescriptor) }
        }
        val fd = (socketGetFdMethod?.invoke(socket) as? FileDescriptor)?.takeIf { it.valid() } ?: return null
        return block(fd)
    }

    internal inline fun <T> withDatagramSocketFd(
        socket: DatagramSocket,
        sdkInt: Int = Build.VERSION.SDK_INT,
        block: (FileDescriptor) -> T
    ): T? {
        if (sdkInt >= Build.VERSION_CODES.Q) {
            return ParcelFileDescriptor.fromDatagramSocket(socket)?.use { pfd -> block(pfd.fileDescriptor) }
        }
        val fd = (datagramGetFdMethod?.invoke(socket) as? FileDescriptor)?.takeIf { it.valid() } ?: return null
        return block(fd)
    }

    private fun setSocketTtl(socket: Socket, ttl: Int, isIpv6: Boolean): Boolean = try {
        withSocketFd(socket) { fd ->
            if (isIpv6) {
                Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, OsConstants.IPV6_UNICAST_HOPS, ttl)
            } else {
                Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, OsConstants.IP_TTL, ttl)
            }
            true
        } ?: false
    } catch (error: Throwable) {
        Log.v("SocketDesync", "IP_TTL setsockopt skipped: ${error.message}")
        false
    }

    private fun sendOobByte(socket: Socket, oobByte: Byte) {
        try {
            val sent = withSocketFd(socket) { fd ->
                Os.sendto(fd, byteArrayOf(oobByte), 0, 1, OsConstants.MSG_OOB, null, 0)
                true
            } ?: false
            if (!sent) {
                runCatching { socket.sendUrgentData(oobByte.toInt() and 0xFF) }
            }
        } catch (error: Throwable) {
            // Fallback to Java Socket.sendUrgentData if OS/JVM blocks MSG_OOB via Os.sendto.
            runCatching { socket.sendUrgentData(oobByte.toInt() and 0xFF) }
        }
    }

    private fun writeChunk(out: OutputStream, data: ByteArray, offset: Int, length: Int) {
        out.write(data, offset, length)
        out.flush()
    }

    private fun pause(ms: Long) {
        if (ms > 0L) {
            try {
                Thread.sleep(ms)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}

/**
 * Pure Kotlin/Android-Os Zero-Root / Zero-ADB local SOCKS5 Anti-DPI proxy.
 * Works on Android 8.0+ (API 26+) and all Android TV form factors (Wi-Fi and Ethernet `eth0`).
 */
internal class SocketDesyncInstance(
    val strategy: SocketDesyncStrategy,
    private val requestedPort: Int,
    private val networkSupplier: () -> Network? = { NetworkAccessPolicy.underlyingVpnNetwork() },
    private val socketProtector: ((Socket) -> Boolean)? = null,
    private val datagramSocketProtector: ((DatagramSocket) -> Boolean)? = null,
    private val payloadSender: DesyncPayloadSender = AndroidOsDesyncSender,
    private val dohFallbackResolver: (String, Network?, ((Socket) -> Boolean)?) -> List<String> = { host, net, protector ->
        SmartDnsBootstrap.resolveViaDoh(host, net, protector)
    },
    val credentials: com.danieldk.splatevpn.vpn.LocalProxyCredentials? = null
) : Closeable {
    private data class CachedDnsEntry(val address: InetAddress, val expiresAtNs: Long)

    private val running = AtomicBoolean(false)
    private val activeSockets = java.util.Collections.synchronizedSet(mutableSetOf<Closeable>())
    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()
    private val executor: ExecutorService = ThreadPoolExecutor(
        4,
        MAX_WORKER_THREADS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { r -> Thread(r, "splate-desync-${strategy.id}").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile var boundPort: Int = 0
        private set
    val totalConnections = AtomicLong(0)
    val activeConnections = AtomicInteger(0)

    fun start(): Int {
        if (!running.compareAndSet(false, true)) return boundPort
        val server = ServerSocket()
        serverSocket = server
        try {
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), requestedPort), 128)
            boundPort = server.localPort
            executor.execute { acceptLoop(server) }
            return boundPort
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    val isRunning: Boolean
        get() = running.get() && serverSocket?.isClosed == false

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        val snapshot = synchronized(activeSockets) {
            activeSockets.toList().also { activeSockets.clear() }
        }
        snapshot.forEach { runCatching { it.close() } }
        dnsCache.clear()
        executor.shutdownNow()
    }

    private fun trackSocket(socket: Closeable): Boolean = synchronized(activeSockets) {
        running.get() && activeSockets.add(socket)
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get() && !server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            if (!trackSocket(client)) {
                runCatching { client.close() }
                break
            }
            totalConnections.incrementAndGet()
            val task = Runnable {
                activeConnections.incrementAndGet()
                try {
                    handleClient(client)
                } catch (_: Throwable) {
                    // Normal disconnect or client reset.
                } finally {
                    activeConnections.decrementAndGet()
                    activeSockets.remove(client)
                    runCatching { client.close() }
                }
            }
            try {
                executor.execute(task)
            } catch (error: RejectedExecutionException) {
                activeSockets.remove(client)
                runCatching { client.close() }
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.soTimeout = HANDSHAKE_TIMEOUT_MS
        client.tcpNoDelay = true
        val input = client.getInputStream()
        val output = client.getOutputStream()

        // SOCKS5 Greeting (RFC 1928) + optional mandatory RFC 1929 authentication
        val ver = input.read()
        if (ver != 0x05) return
        val nMethods = input.read()
        if (nMethods <= 0) return
        val methods = ByteArray(nMethods)
        readFully(input, methods)
        val requiredCreds = credentials
        if (requiredCreds != null) {
            if (methods.none { it == 0x02.toByte() }) {
                output.write(byteArrayOf(0x05, 0xFF.toByte()))
                output.flush()
                return
            }
            output.write(byteArrayOf(0x05, 0x02))
            output.flush()
            val authVer = input.read()
            if (authVer != 0x01) return
            val uLen = input.read()
            if (uLen <= 0 || uLen > 255) return
            val userBytes = ByteArray(uLen)
            readFully(input, userBytes)
            val pLen = input.read()
            if (pLen <= 0 || pLen > 255) return
            val passBytes = ByteArray(pLen)
            readFully(input, passBytes)
            val userOk = java.security.MessageDigest.isEqual(
                userBytes,
                requiredCreds.username.toByteArray(StandardCharsets.UTF_8)
            )
            val passOk = java.security.MessageDigest.isEqual(
                passBytes,
                requiredCreds.password.toByteArray(StandardCharsets.UTF_8)
            )
            if (!userOk || !passOk) {
                output.write(byteArrayOf(0x01, 0x01))
                output.flush()
                return
            }
            output.write(byteArrayOf(0x01, 0x00))
            output.flush()
        } else {
            if (methods.none { it == 0x00.toByte() }) {
                output.write(byteArrayOf(0x05, 0xFF.toByte()))
                output.flush()
                return
            }
            output.write(byteArrayOf(0x05, 0x00))
            output.flush()
        }

        // SOCKS5 Request
        val header = ByteArray(4)
        readFully(input, header)
        if (header[0] != 0x05.toByte()) return
        val cmd = header[1].toInt() and 0xFF
        val atyp = header[3].toInt() and 0xFF

        val targetHost: String = when (atyp) {
            0x01 -> {
                val raw = ByteArray(4)
                readFully(input, raw)
                InetAddress.getByAddress(raw).hostAddress ?: return
            }
            0x03 -> {
                val len = input.read()
                if (len <= 0) return
                val raw = ByteArray(len)
                readFully(input, raw)
                String(raw, StandardCharsets.US_ASCII)
            }
            0x04 -> {
                val raw = ByteArray(16)
                readFully(input, raw)
                InetAddress.getByAddress(raw).hostAddress ?: return
            }
            else -> {
                sendReply(output, 0x08)
                return
            }
        }
        val portBytes = ByteArray(2)
        readFully(input, portBytes)
        val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

        when (cmd) {
            0x01 -> handleConnect(client, input, output, targetHost, targetPort)
            0x03 -> handleUdpAssociate(client, input, output)
            else -> sendReply(output, 0x07)
        }
    }

    private fun handleConnect(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        host: String,
        port: Int
    ) {
        if (port !in 1..65535) {
            sendReply(clientOut, 0x04)
            return
        }
        val remote = try {
            openProtectedSocket(host, port)
        } catch (_: IOException) {
            sendReply(clientOut, 0x05)
            return
        }
        try {
            sendReply(clientOut, 0x00, remote.localAddress, remote.localPort)
            client.soTimeout = FIRST_PAYLOAD_TIMEOUT_MS
            remote.soTimeout = RELAY_SO_TIMEOUT_MS

            val firstBuf = ByteArray(FIRST_PACKET_MAX_BYTES)
            val firstRead = try {
                clientIn.read(firstBuf)
            } catch (_: SocketTimeoutException) {
                // Server-speaks-first protocol (e.g., SSH / SMTP): start full relay immediately.
                -2
            }
            if (firstRead == -1) return
            if (firstRead > 0) {
                payloadSender.sendFirstPayload(remote, firstBuf, firstRead, strategy)
            }

            // Long-lived VPN tunnel streams can be silent in one or both directions for minutes/hours;
            // never kill an active tunnel with a short per-direction read timeout.
            client.soTimeout = RELAY_SO_TIMEOUT_MS
            runCatching { client.keepAlive = true }
            runCatching { remote.keepAlive = true }
            val remoteIn = remote.getInputStream()
            val remoteOut = remote.getOutputStream()

            val down = try {
                executor.submit {
                    relayStream(remoteIn, clientOut)
                    runCatching { client.shutdownOutput() }
                }
            } catch (_: RejectedExecutionException) {
                return
            }
            try {
                relayStream(clientIn, remoteOut)
                runCatching { remote.shutdownOutput() }
            } finally {
                runCatching { down.get() }
            }
        } finally {
            activeSockets.remove(remote)
            runCatching { remote.close() }
        }
    }

    private fun handleUdpAssociate(client: Socket, clientIn: InputStream, clientOut: OutputStream) {
        val relay = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val upstream = try {
            DatagramSocket()
        } catch (error: IOException) {
            relay.close()
            throw error
        }
        try {
            if (!trackSocket(relay) || !trackSocket(upstream)) return
            val net = networkSupplier()
            if (net != null) runCatching { net.bindSocket(upstream) }
            datagramSocketProtector?.invoke(upstream)
            relay.soTimeout = 500
            upstream.soTimeout = 500
            sendReply(clientOut, 0x00, InetAddress.getByName("127.0.0.1"), relay.localPort)

            val alive = AtomicBoolean(true)
            val clientAddr = AtomicReference<InetSocketAddress?>(null)
            val seenTargets = ConcurrentHashMap.newKeySet<String>()

            val upToClient = try {
                executor.submit {
                    val buf = ByteArray(65535)
                    val pkt = DatagramPacket(buf, buf.size)
                    while (alive.get() && running.get()) {
                        try {
                            upstream.receive(pkt)
                            val peer = clientAddr.get() ?: continue
                            val wrapped = wrapSocksUdp(pkt.address, pkt.port, pkt.data, pkt.length)
                            relay.send(DatagramPacket(wrapped, wrapped.size, peer))
                        } catch (_: SocketTimeoutException) {
                        } catch (_: IOException) {
                            break
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                return
            }

            val clientToUp = try {
                executor.submit {
                    val buf = ByteArray(65535)
                    val pkt = DatagramPacket(buf, buf.size)
                    while (alive.get() && running.get()) {
                        try {
                            relay.receive(pkt)
                            clientAddr.set(InetSocketAddress(pkt.address, pkt.port))
                            val parsed = unwrapSocksUdp(pkt.data, pkt.length) ?: continue
                            val destAddr = resolveAddress(parsed.host) ?: continue
                            val key = "${destAddr.hostAddress}:${parsed.port}"
                            if (parsed.port == 443 && parsed.payload.size >= 32 &&
                                seenTargets.size < MAX_UDP_TRACKED_TARGETS && seenTargets.add(key)
                            ) {
                                sendUdpFakeWithLowTtl(upstream, destAddr, parsed.port, strategy.ttl)
                            }
                            upstream.send(DatagramPacket(parsed.payload, parsed.payload.size, destAddr, parsed.port))
                        } catch (_: SocketTimeoutException) {
                        } catch (_: IOException) {
                            break
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                alive.set(false)
                runCatching { upToClient.cancel(true) }
                return
            }

            // Hold UDP association open until the controlling TCP socket closes.
            client.soTimeout = 1000
            val probe = ByteArray(16)
            while (running.get() && !client.isClosed) {
                try {
                    if (clientIn.read(probe) == -1) break
                } catch (_: SocketTimeoutException) {
                } catch (_: IOException) {
                    break
                }
            }
            alive.set(false)
            runCatching { relay.close() }
            runCatching { upstream.close() }
            runCatching { upToClient.cancel(true) }
            runCatching { clientToUp.cancel(true) }
        } finally {
            activeSockets.remove(relay)
            activeSockets.remove(upstream)
            runCatching { relay.close() }
            runCatching { upstream.close() }
        }
    }

    private fun sendUdpFakeWithLowTtl(socket: DatagramSocket, dst: InetAddress, port: Int, ttl: Int) {
        val fake = ByteArray(64) { index -> (0x40 + (index and 0x3F)).toByte() }
        val isIpv6 = dst is Inet6Address
        try {
            AndroidOsDesyncSender.withDatagramSocketFd(socket) { fd ->
                val safeTtl = ttl.coerceIn(1, 8)
                if (isIpv6) {
                    Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, OsConstants.IPV6_UNICAST_HOPS, safeTtl)
                } else {
                    Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, OsConstants.IP_TTL, safeTtl)
                }
                try {
                    socket.send(DatagramPacket(fake, fake.size, dst, port))
                } finally {
                    if (isIpv6) {
                        Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, OsConstants.IPV6_UNICAST_HOPS, 64)
                    } else {
                        Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, OsConstants.IP_TTL, 64)
                    }
                }
            }
        } catch (_: Throwable) {
            // Non-fatal: real UDP packet still goes out normally.
        }
    }

    private fun openProtectedSocket(host: String, port: Int): Socket {
        val address = resolveAddress(host) ?: throw IOException("Unable to resolve $host")
        val socket = Socket()
        try {
            if (!trackSocket(socket)) throw IOException("Anti-DPI proxy is stopping")
            socket.tcpNoDelay = true
            val net = networkSupplier()
            if (net != null) {
                runCatching { net.bindSocket(socket) }
            }
            socketProtector?.invoke(socket)
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            return socket
        } catch (error: Exception) {
            activeSockets.remove(socket)
            runCatching { socket.close() }
            throw error
        }
    }

    internal fun resolveAddress(host: String): InetAddress? {
        val clean = host.trim().removeSurrounding("[", "]")
        if (clean.isEmpty()) return null
        if (SmartDnsBootstrap.isIpLiteral(clean) || clean.equals("localhost", ignoreCase = true)) {
            return runCatching { InetAddress.getByName(clean) }.getOrNull()
        }
        val net = networkSupplier()
        val netKey = if (net != null) runCatching { net.networkHandle }.getOrDefault(1L) else 0L
        val cacheKey = "$netKey:${clean.lowercase()}"
        val nowNs = System.nanoTime()
        dnsCache[cacheKey]?.let { entry ->
            if (nowNs < entry.expiresAtNs) return entry.address
            dnsCache.remove(cacheKey, entry)
        }

        val addresses = try {
            if (net != null) net.getAllByName(clean) else InetAddress.getAllByName(clean)
        } catch (_: Exception) {
            runCatching { InetAddress.getAllByName(clean) }.getOrNull()
        }.orEmpty()

        // Prefer validated public IPv4 to match IP_TTL behavior and reject ISP DNS poisoning stubs.
        val publicIpv4 = SmartDnsBootstrap.publicIpv4(addresses.toList())
        val resolved: InetAddress? = if (publicIpv4.isNotEmpty()) {
            runCatching { InetAddress.getByName(publicIpv4.first()) }.getOrNull()
        } else if (SmartDnsBootstrap.isPublicResolvableDomain(clean)) {
            // System DNS failed or returned only private/poisoned IPs for a public domain: fall back to protected DoH.
            val dohIps = runCatching { dohFallbackResolver(clean, net, socketProtector) }.getOrDefault(emptyList())
            dohIps.firstOrNull()?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
                ?: addresses.firstOrNull { it is Inet4Address }
                ?: addresses.firstOrNull()
        } else {
            addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        }

        if (resolved != null) {
            if (dnsCache.size >= DNS_CACHE_MAX_ENTRIES) {
                dnsCache.entries.removeIf { nowNs >= it.value.expiresAtNs }
                if (dnsCache.size >= DNS_CACHE_MAX_ENTRIES) dnsCache.clear()
            }
            dnsCache[cacheKey] = CachedDnsEntry(resolved, nowNs + TimeUnit.MILLISECONDS.toNanos(DNS_CACHE_TTL_MS))
        }
        return resolved
    }

    private fun relayStream(input: InputStream, output: OutputStream) {
        val buffer = relayBufferPool.poll() ?: ByteArray(RELAY_BUFFER_BYTES)
        try {
            while (running.get()) {
                val read = try {
                    input.read(buffer)
                } catch (_: IOException) {
                    break
                }
                if (read <= 0) break
                try {
                    output.write(buffer, 0, read)
                    output.flush()
                } catch (_: IOException) {
                    break
                }
            }
        } finally {
            relayBufferPool.offer(buffer)
        }
    }

    private fun sendReply(out: OutputStream, rep: Int, addr: InetAddress? = null, port: Int = 0) {
        val bytes = addr?.address
        val isV6 = bytes != null && bytes.size == 16
        val addrBytes = if (bytes != null && (bytes.size == 4 || bytes.size == 16)) bytes else byteArrayOf(0, 0, 0, 0)
        val atyp = if (isV6) 0x04.toByte() else 0x01.toByte()
        val resp = ByteArray(4 + addrBytes.size + 2)
        resp[0] = 0x05
        resp[1] = rep.toByte()
        resp[2] = 0x00
        resp[3] = atyp
        System.arraycopy(addrBytes, 0, resp, 4, addrBytes.size)
        resp[4 + addrBytes.size] = ((port ushr 8) and 0xFF).toByte()
        resp[5 + addrBytes.size] = (port and 0xFF).toByte()
        out.write(resp)
        out.flush()
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val n = input.read(target, offset, target.size - offset)
            if (n < 0) throw IOException("Unexpected EOF during SOCKS5 handshake")
            offset += n
        }
    }

    private data class UdpDatagram(val host: String, val port: Int, val payload: ByteArray)

    private fun unwrapSocksUdp(buf: ByteArray, len: Int): UdpDatagram? {
        if (len < 10 || buf[2] != 0x00.toByte()) return null // Frag != 0 not supported
        val atyp = buf[3].toInt() and 0xFF
        var pos = 4
        val host = when (atyp) {
            0x01 -> {
                if (pos + 4 + 2 > len) return null
                InetAddress.getByAddress(buf.copyOfRange(pos, pos + 4)).hostAddress.also { pos += 4 } ?: return null
            }
            0x03 -> {
                val dLen = buf[pos].toInt() and 0xFF
                pos++
                if (pos + dLen + 2 > len) return null
                String(buf, pos, dLen, StandardCharsets.US_ASCII).also { pos += dLen }
            }
            0x04 -> {
                if (pos + 16 + 2 > len) return null
                InetAddress.getByAddress(buf.copyOfRange(pos, pos + 16)).hostAddress.also { pos += 16 } ?: return null
            }
            else -> return null
        }
        val port = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        return UdpDatagram(host, port, buf.copyOfRange(pos, len))
    }

    private fun wrapSocksUdp(addr: InetAddress, port: Int, data: ByteArray, len: Int): ByteArray {
        val raw = addr.address
        val atyp = if (raw.size == 16) 0x04.toByte() else 0x01.toByte()
        val out = ByteArray(4 + raw.size + 2 + len)
        out[3] = atyp
        System.arraycopy(raw, 0, out, 4, raw.size)
        out[4 + raw.size] = ((port ushr 8) and 0xFF).toByte()
        out[5 + raw.size] = (port and 0xFF).toByte()
        System.arraycopy(data, 0, out, 6 + raw.size, len)
        return out
    }

    companion object {
        private const val HANDSHAKE_TIMEOUT_MS = 5_000
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val FIRST_PAYLOAD_TIMEOUT_MS = 4_000
        internal const val RELAY_SO_TIMEOUT_MS = 0
        private const val FIRST_PACKET_MAX_BYTES = 16_384
        private const val MAX_UDP_TRACKED_TARGETS = 1024
        internal const val MAX_WORKER_THREADS = 128
        internal const val RELAY_BUFFER_BYTES = 32 * 1024
        private const val RELAY_BUFFER_POOL_SIZE = 32
        private const val DNS_CACHE_TTL_MS = 60_000L
        private const val DNS_CACHE_MAX_ENTRIES = 256
        private val relayBufferPool = ArrayBlockingQueue<ByteArray>(RELAY_BUFFER_POOL_SIZE)
    }
}

/**
 * Process-wide coordinator for the Zero-Root / Zero-ADB SocketDesync SOCKS5 runtime.
 */
internal object SocketDesyncRuntime {
    private val lock = Any()
    @Volatile private var mainInstance: SocketDesyncInstance? = null
    private val batchInstances = mutableListOf<SocketDesyncInstance>()
    @Volatile private var lastFailure: String = ""
    @Volatile private var socketProtector: ((Socket) -> Boolean)? = null
    @Volatile private var datagramSocketProtector: ((DatagramSocket) -> Boolean)? = null

    fun setSocketProtector(protector: ((Socket) -> Boolean)?) {
        socketProtector = protector
    }

    fun setDatagramSocketProtector(protector: ((DatagramSocket) -> Boolean)?) {
        datagramSocketProtector = protector
    }

    val isRunning: Boolean
        get() = mainInstance?.isRunning == true

    val activeProfile: String
        get() = mainInstance?.takeIf { it.isRunning }?.strategy?.id.orEmpty()

    val activePort: Int
        get() = mainInstance?.takeIf { it.isRunning }?.boundPort ?: 0

    val activeCredentials: com.danieldk.splatevpn.vpn.LocalProxyCredentials?
        get() = mainInstance?.takeIf { it.isRunning }?.credentials

    val failure: String
        get() = lastFailure

    fun runningInstance(): SocketDesyncInstance? = mainInstance?.takeIf { it.isRunning }

    fun credentialsForPort(port: Int): com.danieldk.splatevpn.vpn.LocalProxyCredentials? = synchronized(lock) {
        mainInstance?.takeIf { it.isRunning && it.boundPort == port }?.credentials
            ?: batchInstances.firstOrNull { it.isRunning && it.boundPort == port }?.credentials
    }

    fun createInstance(
        strategy: SocketDesyncStrategy,
        port: Int = 0,
        credentials: com.danieldk.splatevpn.vpn.LocalProxyCredentials? = com.danieldk.splatevpn.vpn.LocalProxyCredentials.generate()
    ): SocketDesyncInstance =
        SocketDesyncInstance(
            strategy = strategy,
            requestedPort = port,
            socketProtector = { socket -> socketProtector?.invoke(socket) ?: false },
            datagramSocketProtector = { socket -> datagramSocketProtector?.invoke(socket) ?: false },
            credentials = credentials
        )

    fun start(profileId: String, port: Int = 0, restart: Boolean = false): Int =
        synchronized(lock) {
            val strategy = SocketDesyncCatalog.resolve(profileId)
            val current = mainInstance
            if (!restart && current != null && current.isRunning &&
                current.strategy.id == strategy.id && (port == 0 || current.boundPort == port)
            ) {
                lastFailure = ""
                return current.boundPort
            }
            stopMainLocked()
            stopBatchLocked()
            try {
                val next = createInstance(strategy, port)
                val bound = next.start()
                mainInstance = next
                lastFailure = ""
                bound
            } catch (error: Exception) {
                lastFailure = error.message ?: error.javaClass.simpleName
                throw error
            }
        }

    fun stop() = synchronized(lock) {
        stopMainLocked()
        stopBatchLocked()
        lastFailure = ""
    }

    fun startBatch(profileIds: List<String>): Map<String, Int> = synchronized(lock) {
        stopMainLocked()
        stopBatchLocked()
        val result = linkedMapOf<String, Int>()
        try {
            for (rawId in profileIds.distinct().take(IGARECK_BATCH_SIZE)) {
                val strategy = SocketDesyncCatalog.resolve(rawId)
                val instance = createInstance(strategy, port = 0)
                val port = instance.start()
                batchInstances.add(instance)
                result[strategy.id] = port
            }
            result
        } catch (error: Exception) {
            stopBatchLocked()
            throw error
        }
    }

    fun stopBatch() = synchronized(lock) {
        stopBatchLocked()
    }

    private fun stopMainLocked() {
        runCatching { mainInstance?.close() }
        mainInstance = null
    }

    private fun stopBatchLocked() {
        batchInstances.forEach { runCatching { it.close() } }
        batchInstances.clear()
    }
}
