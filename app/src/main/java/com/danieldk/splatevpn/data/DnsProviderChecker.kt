package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal fun dnsProbeBudgetMs(rtt: Long): Int =
    if (rtt <= 0) 4500 else (3000 + 5 * rtt.coerceAtMost(1000).toInt()).coerceAtMost(7500)

data class DnsProviderEndpoint(val key: String, val label: String, val address: String)
object DnsProviderCatalog {
    val standard = listOf(
        DnsProviderEndpoint("cloudflare", "Cloudflare", "https://1.1.1.1/dns-query"),
        DnsProviderEndpoint("google", "Google", "https://8.8.8.8/dns-query"),
        DnsProviderEndpoint("quad9", "Quad9", "https://9.9.9.9/dns-query"),
        DnsProviderEndpoint("adguard", "AdGuard", "https://94.140.14.14/dns-query"),
        DnsProviderEndpoint("yandex", "Yandex", "tcp://77.88.8.8:53")
    )
    val encrypted = standard.filter { it.address.startsWith("https://") }

    fun endpoints(custom: String) = standard + SmartDnsProviders.all.map {
        DnsProviderEndpoint(it.key, it.label, it.dohUrl)
    } + DnsProviderEndpoint("custom", "", custom.trim())
}

enum class DnsProviderCheckStatus { WAITING, CHECKING, AVAILABLE, FAILED, INVALID }
data class DnsProviderCheckResult(val status: DnsProviderCheckStatus, val latencyMs: Long? = null, val ttlSeconds: Long? = null, val aaaa: Boolean? = null)
data class DnsProviderCheckState(val running: Boolean = false,
    val results: Map<String, DnsProviderCheckResult> = emptyMap(), val viaVpn: Boolean = false, val completedAt: Long = 0)

/** A real A-query, not a ping or a TCP-connect-only check. No settings are modified. */
@Singleton
class DnsProviderChecker @Inject constructor() {
    private val random = SecureRandom()
    private val client by lazy { com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder().connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS)
        .followRedirects(false).retryOnConnectionFailure(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> =
                resolveHostWithFallback(hostname) { Dns.SYSTEM.lookup(it) }
        }).build() }

    internal fun resolveHostWithFallback(
        hostname: String,
        liveLookup: (String) -> List<java.net.InetAddress>
    ): List<java.net.InetAddress> {
        val liveError: java.io.IOException? = try {
            val live = liveLookup(hostname)
            if (live.isNotEmpty()) return live
            null
        } catch (e: java.io.IOException) {
            e
        }
        val preset = SmartDnsProviders.all.firstOrNull { it.host.equals(hostname, true) }
        if (preset != null && preset.bootstrapIpv4.isNotEmpty()) {
            return preset.bootstrapIpv4.map { java.net.InetAddress.getByName(it) }
        }
        if (liveError != null) throw liveError
        throw java.net.UnknownHostException(hostname)
    }

    suspend fun check(endpoint: DnsProviderEndpoint, viaVpn: Boolean, tunnelRttMs: Long = 0, ipv6: Boolean = false): DnsProviderCheckResult {
        val budget = dnsProbeBudgetMs(tunnelRttMs)
        val address = endpoint.address
        val uri = runCatching { URI(address) }.getOrNull()
        val doh = uri?.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null
        val tcp = runCatching { tcpAddress(address) }.getOrNull()
        if (!doh && tcp == null) return DnsProviderCheckResult(DnsProviderCheckStatus.INVALID)
        val id = random.nextInt(65536)
        val query = DnsProbeWire.query(id, ipv6)
        val start = System.nanoTime()
        var ttl: Long? = null
        fun accepted(bytes: ByteArray): Boolean {
            ttl = DnsProbeWire.ttl(bytes, id, ipv6)
            return ttl != null
        }
        val valid = try {
            if (doh) {
                val routed = if (viaVpn) com.danieldk.splatevpn.vpn.LocalProxyAccess.dnsCheckSocksClient(client)
                    else client.newBuilder().proxy(Proxy.NO_PROXY).build()
                val call = routed.newCall(Request.Builder().url(address)
                    .header("Accept", "application/dns-message")
                    .post(query.toRequestBody("application/dns-message".toMediaType())).build())
                call.timeout().timeout(budget.toLong(), TimeUnit.MILLISECONDS)
                BoundedNetworkTask.run(budget, onCancel = call::cancel) {
                    call.execute().use { response ->
                        val body = response.body
                        response.code == 200 && body != null && body.contentLength() <= 65535 &&
                            accepted(body.byteStream().readLimited(65535))
                    }
                } == true
            } else {
                val target = requireNotNull(tcp)
                val socket = Socket()
                try {
                    BoundedNetworkTask.run(budget, onCancel = { socket.close() }) {
                        socket.soTimeout = budget
                        if (viaVpn) com.danieldk.splatevpn.vpn.LocalProxyAccess.connectDnsCheckSocks(
                            socket, target.first, target.second, 3000)
                        else socket.connect(InetSocketAddress(target.first, target.second), 3000)
                        DataOutputStream(socket.getOutputStream()).apply { writeShort(query.size); write(query); flush() }
                        val input = DataInputStream(socket.getInputStream())
                        val size = input.readUnsignedShort()
                        require(size in 12..65535)
                        val response = ByteArray(size).also(input::readFully)
                        accepted(response)
                    } == true
                } finally { socket.close() }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
        return DnsProviderCheckResult(if (valid) DnsProviderCheckStatus.AVAILABLE else DnsProviderCheckStatus.FAILED,
            if (valid) ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1) else null, ttl)
    }

    internal fun tcpAddress(value: String): Pair<String, Int>? {
        val raw = value.trim()
        if (raw.startsWith("tcp://")) {
            val uri = URI(raw)
            if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null ||
                !uri.path.isNullOrEmpty()) return null
            val port = if (uri.port == -1) 53 else uri.port
            return if (port in 1..65535) uri.host to port else null
        }
        if (raw.matches(Regex("(?:\\d{1,3}\\.){3}\\d{1,3}")) && raw.split('.').all { it.toInt() in 0..255 }) return raw to 53
        if (raw.matches(Regex("[0-9a-fA-F:]+")) && raw.count { it == ':' } >= 2) return raw to 53
        return null
    }
}

internal object DnsProbeWire {
    fun query(id: Int, ipv6: Boolean = false): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeShort(id); out.writeShort(0x100); out.writeShort(1)
            repeat(3) { out.writeShort(0) }
            listOf("example", "com").forEach { out.writeByte(it.length); out.writeBytes(it) }
            out.writeByte(0); out.writeShort(if (ipv6) 28 else 1); out.writeShort(1)
        }
        return bytes.toByteArray()
    }
    fun valid(message: ByteArray, id: Int): Boolean = ttl(message, id) != null
    fun ttl(message: ByteArray, id: Int, ipv6: Boolean = false): Long? = runCatching {
        require(message.size in 12..65535)
        var pos = 0
        fun u16(): Int { require(pos + 2 <= message.size); return ((message[pos++].toInt() and 255) shl 8) or (message[pos++].toInt() and 255) }
        require(u16() == id)
        val flags = u16()
        require(flags and 0x8000 != 0 && flags and 0x780f == 0 && flags and 0x200 == 0)
        require(u16() == 1)
        val answers = u16(); require(answers in 1..512)
        u16(); u16()
        fun name(): String {
            var cursor = pos; var end = -1; val labels = mutableListOf<String>(); val seen = hashSetOf<Int>()
            repeat(128) {
                require(cursor in message.indices && seen.add(cursor))
                val size = message[cursor++].toInt() and 255
                if (size == 0) { pos = if (end == -1) cursor else end; return labels.joinToString(".") }
                if (size and 0xc0 == 0xc0) {
                    require(cursor < message.size)
                    if (end == -1) end = cursor + 1
                    cursor = ((size and 63) shl 8) or (message[cursor].toInt() and 255)
                } else {
                    require(size in 1..63 && cursor + size <= message.size)
                    labels += String(message, cursor, size, Charsets.US_ASCII); cursor += size
                }
            }
            error("DNS compression loop")
        }
        val requested = if (ipv6) 28 else 1
        require(name().equals("example.com", true) && u16() == requested && u16() == 1)
        var ttl = Long.MAX_VALUE
        val owners = mutableSetOf("example.com")
        val addresses = mutableSetOf<String>()
        repeat(answers) {
            val owner = name().lowercase()
            val type = u16(); val cls = u16()
            val life = (u16().toLong() shl 16) + u16()
            val length = u16()
            val end = pos + length
            require(end <= message.size)
            if (cls == 1 && type == 5 && owner in owners) {
                require(owners.add(name().lowercase()) && pos == end)
                ttl = minOf(ttl, life)
            } else if (type == 28 && ipv6 && cls == 1) {
                require(length == 16 && owner in owners)
                val ip = java.net.InetAddress.getByAddress(message.copyOfRange(pos, end))
                require(ip is java.net.Inet6Address && !ip.isAnyLocalAddress && !ip.isLoopbackAddress &&
                    !ip.isLinkLocalAddress && !ip.isSiteLocalAddress && !ip.isMulticastAddress &&
                    (message[pos].toInt() and 0xfe) != 0xfc)
                addresses.add(owner)
                ttl = minOf(ttl, life)
            } else if (!ipv6 && type == 1 && cls == 1) {
                require(length == 4 && owner in owners)
                val ip = java.net.InetAddress.getByAddress(message.copyOfRange(pos, end))
                val a = message[pos].toInt() and 255
                val b = message[pos + 1].toInt() and 255
                require(!ip.isLoopbackAddress && !ip.isLinkLocalAddress && !ip.isSiteLocalAddress &&
                    a in 1..223 && !(a == 100 && b in 64..127) && !(a == 198 && b in 18..19))
                addresses.add(owner)
                ttl = minOf(ttl, life)
            }
            pos = end
        }
        require(addresses.isNotEmpty())
        ttl
    }.getOrNull()
}
