package com.danieldk.splatevpn.vpn

import android.content.Context
import com.danieldk.splatevpn.data.ExtendedProxy
import com.google.gson.Gson
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

internal interface SocksRuntime : Closeable {
    val process: Process
    val port: Int
    val credentials: LocalProxyCredentials
}

internal class LocalTransportRuntime private constructor(
    override val process: Process,
    override val port: Int,
    override val credentials: LocalProxyCredentials,
    private val dir: File
) : SocksRuntime {
    override fun close() {
        process.destroy()
        if (!process.waitFor(800, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            process.waitFor(1200, TimeUnit.MILLISECONDS)
        }
        dir.deleteRecursively()
    }

    companion object {
        suspend fun start(context: Context, link: String): LocalTransportRuntime {
            val naive = link.substringBefore("://").lowercase() in com.danieldk.splatevpn.data.NaiveProfile.schemes
            val core = if (naive) "naive" else "mihomo"
            val auth = LocalProxyCredentials.generate()
            var owned: LocalTransportRuntime? = null
            try {
                return withContext(Dispatchers.IO) {
                    val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
                    val config = if (naive) com.danieldk.splatevpn.data.NaiveProfile.config(link, port, auth.username, auth.password)
                        else mapOf("socks-port" to port, "bind-address" to "127.0.0.1", "allow-lan" to false,
                        "authentication" to listOf(auth.username + ":" + auth.password), "log-level" to "silent",
                        "ipv6" to true, "mode" to "rule", "proxies" to listOf(ExtendedProxy.proxy(link)), "rules" to listOf("MATCH,upstream"))
                    val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "mh-").toFile()
                    val file = File(dir, if (naive) "config.json" else "config.yaml")
                    try {
                        file.writeText(Gson().toJson(config))
                        val binary = File(context.applicationInfo.nativeLibraryDir, "lib$core.so")
                        val builder = if (naive) ProcessBuilder(binary.absolutePath, file.absolutePath)
                            else ProcessBuilder(binary.absolutePath, "-d", dir.absolutePath, "-f", file.absolutePath)
                        val proc = builder.directory(dir).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()
                        val runtime = LocalTransportRuntime(proc, port, auth, dir)
                        owned = runtime
                        withTimeout(8000) {
                            while (true) {
                                ensureActive()
                                check(proc.isAlive) { "$core configuration rejected" }
                                val ready = runCatching {
                                    Socket().use { socket ->
                                        socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                                        // Naive waits for its remote HTTPS preamble before answering a
                                        // SOCKS greeting. Leave that exchange to the actual Xray request.
                                        if (naive) return@use true
                                        socket.soTimeout = 500
                                        socket.getOutputStream().write(byteArrayOf(5, 1, 2))
                                        val input = socket.getInputStream()
                                        input.read() == 5 && input.read() == 2
                                    }
                                }.getOrDefault(false)
                                if (ready) break
                                delay(40)
                            }
                        }
                        runtime
                    } finally {
                        file.delete()
                        if (owned == null) dir.deleteRecursively()
                    }
                }
            } catch (error: Throwable) {
                owned?.close()
                throw error
            }
        }
    }
}
