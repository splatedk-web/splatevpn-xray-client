package com.danieldk.splatevpn.vpn

import IPtProxy.Controller
import android.content.Context
import java.io.Closeable
import java.io.File

internal class TorTransportInitializationException(cause: Throwable) :
    IllegalStateException("Tor transport library could not initialize its private storage or native controller", cause)

internal data class TorSnowflakeConfig(
    val brokerUrl: String = "",
    val frontDomains: String = "",
    val ampCacheUrl: String = "",
    val iceServers: String = "",
    val maxPeers: Int = 0
)

/** IPtProxy has process-global initialization. Runtime/benchmark circuits share listeners, not Tor state. */
internal object TorTransportPool {
    private var controller: Controller? = null
    private val users = mutableMapOf<String, Int>()
    private val activeProxies = mutableMapOf<String, String>()

    class Lease internal constructor(val ports: Map<String, Int>) : Closeable {
        private var closed = false
        override fun close() = synchronized(TorTransportPool) {
            if (!closed) { closed = true; release(ports.keys) }
        }
    }

    /** Formats a local SOCKS5 upstream proxy as a URL accepted by IPtProxy Controller.start(name, proxy). */
    internal fun formatUpstreamProxyUrl(upstream: com.danieldk.splatevpn.data.ChainFrontOutbound.LocalSocks?): String {
        if (upstream == null) return ""
        val host = upstream.host.trim()
        val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val auth = if (upstream.username.isNotEmpty() || upstream.password.isNotEmpty()) {
            val u = java.net.URLEncoder.encode(upstream.username, "UTF-8")
            val p = java.net.URLEncoder.encode(upstream.password, "UTF-8")
            "$u:$p@"
        } else ""
        return "socks5://$auth$formattedHost:${upstream.port}"
    }

    @Synchronized fun acquire(
        context: Context,
        names: Set<String>,
        upstreamProxyUrl: String = "",
        snowflakeConfig: TorSnowflakeConfig? = null
    ): Lease {
        if (names.isEmpty()) return Lease(emptyMap())
        val current = controller ?: try {
            val directory = File(context.applicationContext.noBackupFilesDir, "tor-transports")
            check(directory.isDirectory || directory.mkdirs()) { "Cannot create private transport directory" }
            File.createTempFile("transport-", ".check", directory).also {
                check(it.delete()) { "Cannot remove private storage check" }
            }
            Controller(directory.absolutePath, false, false, "ERROR", null).also { controller = it }
        } catch (error: Exception) { throw TorTransportInitializationException(error) }
        if ("snowflake" in names && snowflakeConfig != null) {
            if (snowflakeConfig.brokerUrl.isNotBlank()) current.snowflakeBrokerUrl = snowflakeConfig.brokerUrl
            if (snowflakeConfig.frontDomains.isNotBlank()) current.snowflakeFrontDomains = snowflakeConfig.frontDomains
            if (snowflakeConfig.ampCacheUrl.isNotBlank()) current.snowflakeAmpCacheUrl = snowflakeConfig.ampCacheUrl
            if (snowflakeConfig.iceServers.isNotBlank()) current.snowflakeIceServers = snowflakeConfig.iceServers
            if (snowflakeConfig.maxPeers > 0) current.snowflakeMaxPeers = snowflakeConfig.maxPeers.toLong()
        }
        val acquired = linkedMapOf<String, Int>()
        try {
            names.forEach { name ->
                val count = users.getOrDefault(name, 0)
                if (count == 0) {
                    current.start(name, upstreamProxyUrl)
                    activeProxies[name] = upstreamProxyUrl
                } else if (activeProxies[name] != upstreamProxyUrl) {
                    // Proxy changed while another lease held this transport; restart only when uncontested.
                }
                val port = current.port(name).toInt()
                require(port in 1..65535) { "Bridge transport did not open its SOCKS port" }
                users[name] = count + 1
                acquired[name] = port
            }
            return Lease(acquired.toMap())
        } catch (error: Exception) {
            release(acquired.keys)
            names.filter { it !in acquired && users.getOrDefault(it, 0) == 0 }
                .forEach {
                    activeProxies.remove(it)
                    runCatching { current.stop(it) }
                }
            throw error
        }
    }

    private fun release(names: Set<String>) {
        names.forEach { name ->
            val remaining = users.getOrDefault(name, 0) - 1
            if (remaining > 0) users[name] = remaining
            else {
                users.remove(name)
                activeProxies.remove(name)
                controller?.stop(name)
            }
        }
    }
}
