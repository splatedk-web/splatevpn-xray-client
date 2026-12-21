package com.danieldk.splatevpn.vpn

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Authenticated loopback SOCKS5 bridge in front of Tor's app-private Unix domain socket.
 * Rejects unauthenticated local port-scanners (such as RKNHardening outside split tunneling)
 * before any connection reaches Tor.
 */
internal class TorSocksAuthRelay(
    val credentials: LocalProxyCredentials = LocalProxyCredentials.generate(),
    private val upstreamConnector: () -> UpstreamConnection
) : Closeable {

    interface UpstreamConnection : Closeable {
        val inputStream: InputStream
        val outputStream: OutputStream
        /** Returns true if upstream output half-close is supported and succeeded. */
        fun shutdownOutput(): Boolean = false
    }

    private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort
    private val closed = AtomicBoolean(false)
    private val activeConnections = ConcurrentHashMap.newKeySet<Closeable>()
    private val sessionPermits = Semaphore(MAX_CONCURRENT_SESSIONS)
    private val bufferPool = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
    private val bufferPoolSize = java.util.concurrent.atomic.AtomicInteger(0)
    private val bytesDownstream = java.util.concurrent.atomic.AtomicLong(0L)
    private val bytesUpstream = java.util.concurrent.atomic.AtomicLong(0L)

    fun totalBytesRead(): Long = bytesDownstream.get()
    fun totalBytesWritten(): Long = bytesUpstream.get()

    private fun acquireBuffer(): ByteArray {
        val pooled = bufferPool.poll()
        if (pooled != null) {
            bufferPoolSize.decrementAndGet()
            return pooled
        }
        return ByteArray(RELAY_BUFFER_SIZE)
    }

    private fun releaseBuffer(buffer: ByteArray) {
        if (bufferPoolSize.get() < MAX_POOLED_BUFFERS) {
            bufferPoolSize.incrementAndGet()
            bufferPool.offer(buffer)
        }
    }
    private val clientExecutor = ThreadPoolExecutor(
        0,
        MAX_CONCURRENT_SESSIONS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue()
    ) { runnable ->
        Thread(runnable, "splate-tor-client").apply { isDaemon = true }
    }
    private val reverseExecutor = ThreadPoolExecutor(
        0,
        MAX_CONCURRENT_SESSIONS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue()
    ) { runnable ->
        Thread(runnable, "splate-tor-reverse").apply { isDaemon = true }
    }
    private val acceptThread = Thread(::acceptLoop, "splate-tor-accept").apply {
        isDaemon = true
        start()
    }

    private fun acceptLoop() {
        while (!closed.get() && !serverSocket.isClosed) {
            val client = try {
                serverSocket.accept()
            } catch (_: IOException) {
                break
            }
            if (!sessionPermits.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            activeConnections.add(client)
            try {
                clientExecutor.execute {
                    try {
                        handleClient(client)
                    } finally {
                        activeConnections.remove(client)
                        runCatching { client.close() }
                        sessionPermits.release()
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                activeConnections.remove(client)
                runCatching { client.close() }
                sessionPermits.release()
            }
        }
    }

    private fun handleClient(client: Socket) {
        runCatching { client.tcpNoDelay = true }
        client.soTimeout = 5_000
        val clientIn = DataInputStream(client.getInputStream())
        val clientOut = client.getOutputStream()

        // 1. SOCKS5 greeting — require RFC 1929 username/password (0x02), reject No-Auth (0x00).
        val version = try { clientIn.readUnsignedByte() } catch (_: IOException) { return }
        if (version != 5) return
        val methodCount = try { clientIn.readUnsignedByte() } catch (_: IOException) { return }
        if (methodCount <= 0) return
        val methods = ByteArray(methodCount)
        try { clientIn.readFully(methods) } catch (_: IOException) { return }
        if (methods.none { it == 2.toByte() }) {
            runCatching {
                clientOut.write(byteArrayOf(5, 0xFF.toByte()))
                clientOut.flush()
            }
            return
        }
        clientOut.write(byteArrayOf(5, 2))
        clientOut.flush()

        // 2. RFC 1929 subnegotiation with constant-time credential verification.
        val authVer = try { clientIn.readUnsignedByte() } catch (_: IOException) { return }
        if (authVer != 1) return
        val uLen = try { clientIn.readUnsignedByte() } catch (_: IOException) { return }
        val userBytes = ByteArray(uLen)
        try { clientIn.readFully(userBytes) } catch (_: IOException) { return }
        val pLen = try { clientIn.readUnsignedByte() } catch (_: IOException) { return }
        val passBytes = ByteArray(pLen)
        try { clientIn.readFully(passBytes) } catch (_: IOException) { return }

        val userOk = MessageDigest.isEqual(userBytes, credentials.username.toByteArray(Charsets.UTF_8))
        val passOk = MessageDigest.isEqual(passBytes, credentials.password.toByteArray(Charsets.UTF_8))
        if (!userOk || !passOk) {
            runCatching {
                clientOut.write(byteArrayOf(1, 1))
                clientOut.flush()
            }
            return
        }
        clientOut.write(byteArrayOf(1, 0))
        clientOut.flush()
        client.soTimeout = 0

        // 3. Connect to Tor's private Unix domain socket and perform upstream no-auth SOCKS5 greeting.
        val upstream = try {
            upstreamConnector()
        } catch (_: IOException) {
            return
        }
        activeConnections.add(upstream)
        try {
            val upIn = DataInputStream(upstream.inputStream)
            val upOut = upstream.outputStream
            upOut.write(byteArrayOf(5, 1, 0))
            upOut.flush()
            if (upIn.readUnsignedByte() != 5 || upIn.readUnsignedByte() != 0) return

            val reverse = try {
                reverseExecutor.submit {
                    runCatching { copyStream(upIn, clientOut, bytesDownstream) }
                    runCatching { client.shutdownOutput() }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                return
            }
            var cleanClientEof = false
            try {
                copyStream(clientIn, upOut, bytesUpstream)
                cleanClientEof = true
            } catch (_: IOException) {
            } finally {
                if (cleanClientEof && runCatching { upstream.shutdownOutput() }.getOrDefault(false)) {
                    runCatching { reverse.get(15, TimeUnit.SECONDS) }
                }
                runCatching { upstream.close() }
                runCatching { reverse.get(1, TimeUnit.SECONDS) }
            }
        } finally {
            activeConnections.remove(upstream)
            runCatching { upstream.close() }
        }
    }

    private fun copyStream(
        input: InputStream,
        output: OutputStream,
        counter: java.util.concurrent.atomic.AtomicLong
    ) {
        val buffer = acquireBuffer()
        try {
            while (!closed.get()) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                counter.addAndGet(read.toLong())
                if (input.available() == 0) {
                    output.flush()
                }
            }
            runCatching { output.flush() }
        } finally {
            releaseBuffer(buffer)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket.close() }
        activeConnections.forEach { runCatching { it.close() } }
        activeConnections.clear()
        bufferPool.clear()
        bufferPoolSize.set(0)
        clientExecutor.shutdownNow()
        reverseExecutor.shutdownNow()
        acceptThread.interrupt()
    }

    companion object {
        private const val MAX_CONCURRENT_SESSIONS = 64
        private const val RELAY_BUFFER_SIZE = 16 * 1024
        private const val MAX_POOLED_BUFFERS = 64

        fun forUnixSocket(
            unixSocketPath: String,
            credentials: LocalProxyCredentials = LocalProxyCredentials.generate()
        ): TorSocksAuthRelay = TorSocksAuthRelay(credentials) {
            val socket = LocalSocket()
            socket.connect(LocalSocketAddress(unixSocketPath, LocalSocketAddress.Namespace.FILESYSTEM))
            object : UpstreamConnection {
                override val inputStream: InputStream = socket.inputStream
                override val outputStream: OutputStream = socket.outputStream
                override fun shutdownOutput(): Boolean {
                    socket.shutdownOutput()
                    return true
                }
                override fun close() = socket.close()
            }
        }
    }
}
