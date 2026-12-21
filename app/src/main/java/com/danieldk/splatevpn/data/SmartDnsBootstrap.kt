package com.danieldk.splatevpn.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Process
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Runtime DNS bootstrap hardening executed before launching `libxray.so`:
 * 1. Refreshes any SmartDNS provider host explicitly pinned in `dns.hosts`.
 * 2. Rescues VPN server bootstrap hostnames (`address == "localhost"`) via encrypted DoH
 *    over the physical network if ISP DNS fails or returns poisoned/private stub IPs.
 * 3. Replaces `"localhost"` on 32-bit Android (`armeabi-v7a` / `x86`, where static Go `libxray.so`
 *    has no `/etc/resolv.conf`) with the physical network's real DNS IP + TCP fallbacks.
 * 4. Adds resilient direct bootstrap fallbacks (`tcp://77.88.8.1:53`, physical DNS, `tcp://1.1.1.1:53`)
 *    when `tcp://77.88.8.8:53` is blocked on mobile or corporate networks.
 */
internal object SmartDnsBootstrap {
    private data class Key(val network: Long, val host: String)
    private data class Entry(val addresses: List<String>, val expires: Long, val rescuedByDoh: Boolean = false)

    private val cache = ConcurrentHashMap<Key, Entry>()
    private val dohFallbackCache = ConcurrentHashMap<String, Entry>()
    private val dnsLabelRegex = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    private val ipv4Regex = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
    private val dohEndpoints = listOf(
        "https://1.1.1.1/dns-query",
        "https://8.8.8.8/dns-query",
        "https://9.9.9.9/dns-query"
    )
    private val dohMediaType = "application/dns-message".toMediaType()
    private val baseDohClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    internal fun publicIpv4(addresses: List<InetAddress>): List<String> = addresses.filterIsInstance<Inet4Address>()
        .filter { !it.isAnyLocalAddress && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress && !it.isMulticastAddress }
        .filter {
            val bytes = it.address.map { b -> b.toInt() and 255 }
            bytes[0] !in setOf(0, 127) && bytes[0] < 224 &&
                !(bytes[0] == 198 && bytes[1] in 18..19) &&
                !(bytes[0] == 100 && bytes[1] in 64..127)
        }.map { it.hostAddress!! }.distinct().take(8)

    internal fun isIpLiteral(host: String): Boolean {
        val clean = host.trim().removeSurrounding("[", "]")
        return clean.matches(ipv4Regex) || clean.contains(':')
    }

    internal fun isPublicResolvableDomain(host: String): Boolean {
        val clean = host.trim().removeSuffix(".")
        if (clean.length !in 1..253 || isIpLiteral(clean)) return false
        if (clean.equals("localhost", ignoreCase = true) || clean.endsWith(".local", ignoreCase = true)) return false
        val labels = clean.split('.')
        return labels.size >= 2 && labels.all(dnsLabelRegex::matches)
    }

    /**
     * Resolves [host] via encrypted RFC 8484 DoH directly to IP-addressed resolvers (no bootstrap DNS)
     * bound to [network] and protected via [socketProtector]. Returns only validated public IPv4s.
     */
    internal fun resolveViaDoh(
        host: String,
        network: Network? = null,
        socketProtector: ((Socket) -> Boolean)? = null,
        timeoutMs: Int = 2_000
    ): List<String> {
        val clean = host.trim().removeSuffix(".")
        if (!isPublicResolvableDomain(clean)) return emptyList()
        val now = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000L }
        val cacheKey = "${network?.let { runCatching { it.networkHandle }.getOrNull() } ?: 0L}:$clean"
        dohFallbackCache[cacheKey]?.takeIf { it.expires > now }?.let { return it.addresses }

        val query = runCatching { AiDnsWire.query(clean) }.getOrNull() ?: return emptyList()
        val client = baseDohClient.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeoutMs.toLong() * 2L).coerceAtMost(4_000L), TimeUnit.MILLISECONDS)
            .socketFactory(protectedSocketFactory(network, socketProtector, timeoutMs))
            .build()

        var resolved: List<String> = emptyList()
        for (endpoint in dohEndpoints) {
            val request = Request.Builder()
                .url(endpoint)
                .post(query.toRequestBody(dohMediaType))
                .header("Accept", "application/dns-message")
                .build()
            val candidate = runCatching {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use emptyList()
                    val body = response.body?.bytes() ?: return@use emptyList()
                    AiDnsWire.addresses(body, query)
                }
            }.getOrDefault(emptyList())
            if (candidate.isNotEmpty()) {
                resolved = candidate.distinct().take(8)
                break
            }
        }

        if (dohFallbackCache.size > 128) {
            dohFallbackCache.entries.removeIf { it.value.expires <= now }
        }
        dohFallbackCache[cacheKey] = Entry(resolved, now + if (resolved.isEmpty()) 20_000L else 5 * 60_000L)
        return resolved
    }

    private fun protectedSocketFactory(
        network: Network?,
        socketProtector: ((Socket) -> Boolean)?,
        timeoutMs: Int
    ): SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = Socket().also { s ->
            if (network != null) runCatching { network.bindSocket(s) }
            socketProtector?.invoke(s)
        }

        override fun createSocket(host: String, port: Int): Socket = createSocket().apply {
            connect(InetSocketAddress(host, port), timeoutMs)
        }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localHost, localPort))
                connect(InetSocketAddress(host, port), timeoutMs)
            }

        override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply {
            connect(InetSocketAddress(host, port), timeoutMs)
        }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localAddress, localPort))
                connect(InetSocketAddress(address, port), timeoutMs)
            }
    }

    private fun extractUsableLinkDnsIpv4(context: Context, network: Network?): List<String> {
        if (network == null) return emptyList()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()
        val linkDns = runCatching { cm.getLinkProperties(network)?.dnsServers }.getOrNull().orEmpty()
        return linkDns.filterIsInstance<Inet4Address>()
            .filter { addr ->
                val bytes = addr.address.map { it.toInt() and 255 }
                !addr.isAnyLocalAddress &&
                    !addr.isLoopbackAddress &&
                    !addr.isMulticastAddress &&
                    !(bytes[0] == 198 && bytes[1] in 18..19) &&
                    !(bytes[0] == 172 && bytes[1] == 19 && bytes[2] == 0)
            }
            .mapNotNull { it.hostAddress }
            .distinct()
            .take(2)
    }

    private fun resolvePhysicalNetwork(context: Context, handle: Long): Network? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching { Network.fromNetworkHandle(handle) }.getOrNull()
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { it.networkHandle == handle }
    }

    private fun is64BitProcess(): Boolean = runCatching { Process.is64Bit() }.getOrDefault(true)

    internal fun applyBootstrapHardening(
        root: JsonObject,
        is64Bit: Boolean,
        physicalDnsServers: List<String>,
        rescuedHosts: Map<String, List<String>>
    ) {
        val dns = root.getAsJsonObject("dns") ?: return
        val hosts = dns.getAsJsonObject("hosts") ?: JsonObject().also { dns.add("hosts", it) }
        rescuedHosts.forEach { (host, ips) ->
            if (ips.isNotEmpty()) {
                val existing = hosts[host]
                val isAdblockZero = existing != null && existing.isJsonArray &&
                    existing.asJsonArray.any { it.isJsonPrimitive && it.asString == "0.0.0.0" }
                if (!isAdblockZero) {
                    hosts.add(host, JsonArray().apply { ips.forEach { add(it) } })
                }
            }
        }

        val servers = dns.getAsJsonArray("servers") ?: return
        val rewritten = JsonArray()
        var needsDirectBootstrapRule = false

        val cleanLinkDns = physicalDnsServers.filter { it.matches(ipv4Regex) }.distinct()

        for (element in servers) {
            when {
                element.isJsonPrimitive && element.asJsonPrimitive.isString && element.asString == "localhost" -> {
                    if (is64Bit) {
                        rewritten.add(element.deepCopy())
                    } else if (cleanLinkDns.isNotEmpty()) {
                        rewritten.add(cleanLinkDns.first())
                    }
                    // On 32-bit static Xray builds without /etc/resolv.conf, omit bare "localhost"
                    // if no LinkProperties IP exists; subsequent TCP/DoH servers remain active.
                }

                element.isJsonObject -> {
                    val obj = element.asJsonObject
                    val address = obj["address"]?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    val tag = obj["tag"]?.takeIf { it.isJsonPrimitive }?.asString
                    val domains = obj.getAsJsonArray("domains")

                    when {
                        address == "localhost" && domains != null && domains.size() > 0 && !is64Bit -> {
                            val candidates = buildList {
                                cleanLinkDns.firstOrNull()?.let { add(it) }
                                add("tcp://77.88.8.8:53")
                                add("tcp://1.1.1.1:53")
                            }.distinct()
                            candidates.forEachIndexed { idx, fallbackAddr ->
                                rewritten.add(JsonObject().apply {
                                    addProperty("address", fallbackAddr)
                                    addProperty("tag", "dns-bootstrap-direct")
                                    addProperty("skipFallback", true)
                                    if (idx == candidates.lastIndex) addProperty("finalQuery", true)
                                    add("domains", domains.deepCopy())
                                })
                            }
                            needsDirectBootstrapRule = true
                        }

                        tag == "dns-bootstrap-direct" && obj["finalQuery"]?.takeIf { it.isJsonPrimitive }?.asBoolean == true &&
                            domains != null && domains.size() > 0 -> {
                            val fallbacks = buildList {
                                if (address.contains("77.88.8.8")) {
                                    add("tcp://77.88.8.1:53")
                                    cleanLinkDns.firstOrNull()?.let { add(it) }
                                    add("tcp://1.1.1.1:53")
                                } else {
                                    add("tcp://8.8.8.8:53")
                                    cleanLinkDns.firstOrNull()?.let { add(it) }
                                    add("tcp://77.88.8.8:53")
                                }
                            }.filter { it != address }.distinct()

                            val primaryCopy = obj.deepCopy()
                            if (fallbacks.isNotEmpty()) {
                                primaryCopy.addProperty("finalQuery", false)
                            }
                            rewritten.add(primaryCopy)
                            fallbacks.forEachIndexed { idx, fbAddr ->
                                rewritten.add(JsonObject().apply {
                                    addProperty("address", fbAddr)
                                    addProperty("tag", "dns-bootstrap-direct")
                                    addProperty("skipFallback", true)
                                    if (idx == fallbacks.lastIndex) addProperty("finalQuery", true)
                                    add("domains", domains.deepCopy())
                                })
                            }
                            needsDirectBootstrapRule = true
                        }

                        address == "tcp://77.88.8.8:53" && tag == null &&
                            obj["skipFallback"]?.takeIf { it.isJsonPrimitive }?.asBoolean == true &&
                            domains != null && domains.size() > 0 -> {
                            rewritten.add(obj.deepCopy())
                            rewritten.add(JsonObject().apply {
                                addProperty("address", "tcp://77.88.8.1:53")
                                addProperty("skipFallback", true)
                                add("domains", domains.deepCopy())
                            })
                        }

                        else -> rewritten.add(element.deepCopy())
                    }
                }

                else -> rewritten.add(element.deepCopy())
            }
        }
        dns.add("servers", rewritten)

        if (needsDirectBootstrapRule) {
            ensureDirectBootstrapRoutingRule(root)
        }
    }

    private fun ensureDirectBootstrapRoutingRule(root: JsonObject) {
        val routing = root.getAsJsonObject("routing") ?: return
        val rules = routing.getAsJsonArray("rules") ?: return
        val alreadyExists = rules.any { el ->
            el.isJsonObject && el.asJsonObject.getAsJsonArray("inboundTag")?.any {
                it.isJsonPrimitive && it.asString == "dns-bootstrap-direct"
            } == true
        }
        if (alreadyExists) return

        val outbounds = root.getAsJsonArray("outbounds")
        val directTag = when {
            outbounds?.any { it.isJsonObject && it.asJsonObject["tag"]?.asString == "direct" } == true -> "direct"
            outbounds?.any { it.isJsonObject && it.asJsonObject["tag"]?.asString == "dns-probe" } == true -> "dns-probe"
            else -> return
        }
        val rule = JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add("dns-bootstrap-direct") })
            addProperty("outboundTag", directTag)
        }
        val updated = JsonArray()
        var inserted = false
        for (existing in rules) {
            updated.add(existing)
            if (!inserted && existing.isJsonObject && existing.asJsonObject["outboundTag"]?.asString == "dns-out") {
                updated.add(rule)
                inserted = true
            }
        }
        if (!inserted) {
            val prepended = JsonArray().apply {
                add(rule)
                updated.forEach { add(it) }
            }
            routing.add("rules", prepended)
        } else {
            routing.add("rules", updated)
        }
    }

    suspend fun refresh(context: Context, root: JsonObject) = coroutineScope {
        val dns = root.getAsJsonObject("dns") ?: return@coroutineScope
        val hosts = dns.getAsJsonObject("hosts")
        val is64Bit = is64BitProcess()
        val handle = NetworkAccessPolicy.physicalNetworkKey(context)?.takeIf { it > 1 }
        val physicalNet = handle?.let { resolvePhysicalNetwork(context, it) }
        val physicalDns = extractUsableLinkDnsIpv4(context, physicalNet)

        // 1. Existing SmartDNS hosts pinned explicitly in dns.hosts (e.g., SmartDnsBootstrapNativeTest).
        val pinnedSmartDnsHosts = if (hosts != null) {
            SmartDnsProviders.all.map { it.host }.filter { hosts.has(it) }
        } else emptyList()

        // 2. Proxy bootstrap hosts from `address == "localhost"` scoped DNS entry.
        val proxyBootstrapHosts = dns.getAsJsonArray("servers")
            ?.filter { it.isJsonObject && it.asJsonObject["address"]?.takeIf(JsonElement::isJsonPrimitive)?.asString == "localhost" }
            ?.flatMap { server ->
                server.asJsonObject.getAsJsonArray("domains")
                    ?.mapNotNull { it.takeIf(JsonElement::isJsonPrimitive)?.asString?.removePrefix("full:") }
                    .orEmpty()
            }
            ?.filter(::isPublicResolvableDomain)
            ?.distinct()
            .orEmpty()

        val rescued = linkedMapOf<String, List<String>>()

        if (handle != null && (pinnedSmartDnsHosts.isNotEmpty() || proxyBootstrapHosts.isNotEmpty())) {
            val allTargets = (pinnedSmartDnsHosts + proxyBootstrapHosts).distinct()
            val resolvedPairs = allTargets.map { host ->
                async {
                    val mustPinIfValid = host in pinnedSmartDnsHosts || !is64Bit
                    val key = Key(handle, host)
                    val now = android.os.SystemClock.elapsedRealtime()
                    val stored = cache[key]?.takeIf { it.expires > now }
                    if (stored != null) {
                        return@async host to if (mustPinIfValid || stored.rescuedByDoh) stored.addresses else emptyList()
                    }
                    val sysResolved = try {
                        BoundedNetworkTask.run(1500) {
                            val addresses = (physicalNet?.getAllByName(host) ?: InetAddress.getAllByName(host)).toList()
                            publicIpv4(addresses)
                        }.orEmpty()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }

                    // If system DNS failed or returned only private/poisoned IPs, rescue via encrypted DoH.
                    val dohRescued = if (sysResolved.isEmpty()) {
                        try {
                            BoundedNetworkTask.run(2200) {
                                resolveViaDoh(host, physicalNet)
                            }.orEmpty()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    } else emptyList()

                    val finalIps = when {
                        dohRescued.isNotEmpty() -> dohRescued
                        mustPinIfValid -> sysResolved
                        else -> emptyList()
                    }
                    val cacheValue = if (dohRescued.isNotEmpty()) dohRescued else sysResolved
                    Entry(
                        addresses = cacheValue,
                        expires = now + if (cacheValue.isEmpty()) 30_000 else 10 * 60_000,
                        rescuedByDoh = dohRescued.isNotEmpty()
                    ).also {
                        if (cache.size > 128) cache.entries.removeIf { item -> item.value.expires <= now }
                        cache[key] = it
                    }
                    host to finalIps
                }
            }.awaitAll()

            resolvedPairs.forEach { (host, ips) ->
                if (ips.isNotEmpty()) rescued[host] = ips
            }
        }

        applyBootstrapHardening(
            root = root,
            is64Bit = is64Bit,
            physicalDnsServers = physicalDns,
            rescuedHosts = rescued
        )
    }
}
