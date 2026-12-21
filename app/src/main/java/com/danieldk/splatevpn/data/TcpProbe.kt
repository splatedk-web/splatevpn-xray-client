package com.danieldk.splatevpn.data

import android.net.Network
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

/** Measures TCP reachability only; protocol authentication belongs to the Xray URL test. */
internal object TcpProbe {
    suspend fun measure(host: String, port: Int, timeoutMs: Int, network: Network? = null): Long {
        val socketRef = AtomicReference<Socket?>()
        return BoundedNetworkTask.run(timeoutMs, onCancel = { socketRef.getAndSet(null)?.close() }) {
            try {
                val targetAddress = if (network != null) {
                    val resolved = runCatching { network.getByName(host) }.getOrNull()
                    if (resolved != null) InetSocketAddress(resolved, port) else InetSocketAddress(host, port)
                } else {
                    InetSocketAddress(host, port)
                }
                val started = System.nanoTime()
                Socket().also { socketRef.set(it) }.use { socket ->
                    network?.bindSocket(socket)
                    socket.connect(targetAddress, timeoutMs)
                }
                ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1L)
            } catch (_: Exception) {
                -1L
            } finally {
                try { socketRef.getAndSet(null)?.close() } catch (_: Exception) { }
            }
        } ?: -1L
    }
}
