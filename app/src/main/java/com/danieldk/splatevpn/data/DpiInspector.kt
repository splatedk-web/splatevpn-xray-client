package com.danieldk.splatevpn.data

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class DpiCheckStatus { PASS, BLOCKED, TIMEOUT }

data class DpiProbeItem(
    val id: String,
    val titleRu: String,
    val titleEn: String,
    val status: DpiCheckStatus,
    val latencyMs: Long? = null,
    val detail: String = ""
)

data class DpiInspectionReport(
    val items: List<DpiProbeItem>,
    val verdictRu: String,
    val verdictEn: String,
    val recommendFragment: Boolean,
    val recommendAntiDpi: Boolean,
    val recommendBlockQuic: Boolean,
    val recommendForceIpv4: Boolean
)

/**
 * Interactive ISP DPI Inspector: checks HTTP Host, TLS SNI (clean vs filtered),
 * QUIC/UDP 443, Telegram WebSocket, and IPv6 reachability directly over the physical network.
 */
object DpiInspector {

    private val directClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    private fun clientFor(physical: Network?): OkHttpClient {
        if (physical == null) return directClient
        return directClient.newBuilder()
            .socketFactory(physical.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    physical.getAllByName(hostname).toList()
            })
            .build()
    }

    private fun resolveOn(host: String, physical: Network?): InetAddress =
        if (physical != null) physical.getByName(host) else InetAddress.getByName(host)

    suspend fun runInspection(): DpiInspectionReport = withContext(Dispatchers.IO) {
        val physical = NetworkAccessPolicy.underlyingVpnNetwork()
        val httpClient = clientFor(physical)
        coroutineScope {
            val httpJob = async { probeHttpHost(httpClient) }
            val cleanTlsJob = async { probeTlsSni("clean_tls", "TLS · Cloudflare", "TLS · Cloudflare", "1.1.1.1", "cloudflare.com", physical) }
            val filteredSniJob = async { probeTlsSni("sni_dpi", "TLS · Discord", "TLS · Discord", "discord.com", "discord.com", physical) }
            val quicJob = async { probeQuicUdp(physical) }
            val tgWsJob = async { probeTelegramWs(httpClient) }
            val ipv6Job = async { probeIpv6(physical) }

            val items = listOf(
                httpJob.await(),
                cleanTlsJob.await(),
                filteredSniJob.await(),
                quicJob.await(),
                tgWsJob.await(),
                ipv6Job.await()
            )
            buildReport(items)
        }
    }

    internal fun buildReport(items: List<DpiProbeItem>): DpiInspectionReport {
        val byId = items.associateBy { it.id }
        val sniBlocked = byId["sni_dpi"]?.status != DpiCheckStatus.PASS && byId["clean_tls"]?.status == DpiCheckStatus.PASS
        val tgWsBlocked = byId["tgws"]?.status != DpiCheckStatus.PASS
        val ipv6Broken = byId["ipv6"]?.status != DpiCheckStatus.PASS

        val passed = items.count { it.status == DpiCheckStatus.PASS }
        val verdictRu = when {
            sniBlocked -> "Обнаружена фильтрация SNI. Рекомендуется Anti-DPI или TLS-фрагментация."
            tgWsBlocked -> "Прямой доступ к Telegram ограничен. Помогут VPN, TGWS или фрагментация."
            passed == items.size -> "Явной фильтрации SNI на прямой линии не обнаружено ($passed из ${items.size})."
            ipv6Broken && passed == items.size - 1 -> "Фильтрация SNI не обнаружена; IPv6 в этой сети недоступен."
            else -> "Пройдено $passed из ${items.size} проверок прямой сети."
        }
        val verdictEn = when {
            sniBlocked -> "SNI filtering detected. Anti-DPI or TLS fragmentation is recommended."
            tgWsBlocked -> "Direct Telegram access appears restricted. Use VPN, TGWS, or fragmentation."
            passed == items.size -> "No obvious SNI filtering detected on direct link ($passed/${items.size})."
            ipv6Broken && passed == items.size - 1 -> "No SNI filtering detected; IPv6 is unavailable on this network."
            else -> "$passed of ${items.size} direct network checks passed."
        }

        return DpiInspectionReport(
            items = items,
            verdictRu = verdictRu,
            verdictEn = verdictEn,
            recommendFragment = sniBlocked || tgWsBlocked,
            recommendAntiDpi = sniBlocked,
            recommendBlockQuic = false,
            recommendForceIpv4 = ipv6Broken
        )
    }

    private fun shortErrorDetail(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "timeout"
        is java.net.UnknownHostException -> "dns error"
        is javax.net.ssl.SSLException -> "tls error"
        is java.net.ConnectException -> "refused"
        is java.net.SocketException -> {
            val msg = e.message.orEmpty().lowercase()
            when {
                "reset" in msg -> "tcp reset"
                "unreachable" in msg -> "unreachable"
                else -> "socket error"
            }
        }
        else -> "blocked"
    }

    private fun probeHttpHost(client: OkHttpClient): DpiProbeItem {
        val start = System.currentTimeMillis()
        return try {
            val req = Request.Builder().url("http://connectivitycheck.gstatic.com/generate_204").build()
            client.newCall(req).execute().use { resp ->
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1)
                DpiProbeItem("http", "HTTP 204", "HTTP 204", if (resp.code == 204) DpiCheckStatus.PASS else DpiCheckStatus.BLOCKED, ms, "HTTP ${resp.code}")
            }
        } catch (e: Exception) {
            val status = if (e is java.net.SocketTimeoutException) DpiCheckStatus.TIMEOUT else DpiCheckStatus.BLOCKED
            DpiProbeItem("http", "HTTP 204", "HTTP 204", status, detail = shortErrorDetail(e))
        }
    }

    private fun probeTlsSni(
        id: String,
        ru: String,
        en: String,
        host: String,
        sni: String,
        physical: Network?
    ): DpiProbeItem {
        val start = System.currentTimeMillis()
        return try {
            val targetAddr = resolveOn(host, physical)
            val socket = Socket()
            val ssl = try {
                physical?.let { runCatching { it.bindSocket(socket) } }
                socket.connect(InetSocketAddress(targetAddr, 443), 3500)
                socket.soTimeout = 3500
                (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(socket, sni, 443, true) as SSLSocket
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
            ssl.use {
                it.startHandshake()
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1)
                DpiProbeItem(id, ru, en, DpiCheckStatus.PASS, ms, it.session.protocol)
            }
        } catch (e: Exception) {
            val status = if (e is java.net.SocketTimeoutException) DpiCheckStatus.TIMEOUT else DpiCheckStatus.BLOCKED
            DpiProbeItem(id, ru, en, status, detail = shortErrorDetail(e))
        }
    }

    private fun probeQuicUdp(physical: Network?): DpiProbeItem {
        val start = System.currentTimeMillis()
        return try {
            DatagramSocket().use { sock ->
                physical?.let { runCatching { it.bindSocket(sock) } }
                sock.soTimeout = 2500
                val payload = ByteArray(1200)
                val ids = ByteArray(16).also(java.security.SecureRandom()::nextBytes)
                payload[0] = 0xc0.toByte()
                for (i in 1..4) payload[i] = 0x0a
                payload[5] = 8
                ids.copyInto(payload, destinationOffset = 6, endIndex = 8)
                payload[14] = 8
                ids.copyInto(payload, destinationOffset = 15, startIndex = 8)
                val addr = InetAddress.getByName("1.1.1.1")
                sock.connect(addr, 443)
                sock.send(DatagramPacket(payload, payload.size, addr, 443))
                val recv = DatagramPacket(ByteArray(1500), 1500)
                sock.receive(recv)
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1)
                DpiProbeItem("quic", "Ответ UDP 443", "UDP 443 reply", DpiCheckStatus.PASS, ms, "${recv.length}B")
            }
        } catch (e: Exception) {
            val status = if (e is java.net.SocketTimeoutException) DpiCheckStatus.TIMEOUT else DpiCheckStatus.BLOCKED
            DpiProbeItem("quic", "Ответ UDP 443", "UDP 443 reply", status, detail = if (e is java.net.SocketTimeoutException) "no reply" else shortErrorDetail(e))
        }
    }

    private fun probeTelegramWs(client: OkHttpClient): DpiProbeItem {
        val start = System.currentTimeMillis()
        return try {
            val req = Request.Builder().url("https://web.telegram.org/").build()
            client.newCall(req).execute().use { resp ->
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1)
                DpiProbeItem("tgws", "Telegram HTTPS", "Telegram HTTPS", if (resp.isSuccessful) DpiCheckStatus.PASS else DpiCheckStatus.BLOCKED, ms, "HTTP ${resp.code}")
            }
        } catch (e: Exception) {
            val status = if (e is java.net.SocketTimeoutException) DpiCheckStatus.TIMEOUT else DpiCheckStatus.BLOCKED
            DpiProbeItem("tgws", "Telegram HTTPS", "Telegram HTTPS", status, detail = shortErrorDetail(e))
        }
    }

    private fun probeIpv6(physical: Network?): DpiProbeItem {
        val start = System.currentTimeMillis()
        return try {
            val addr = Inet6Address.getByName("2606:4700:4700::1111")
            Socket().use { s ->
                physical?.let { runCatching { it.bindSocket(s) } }
                s.connect(InetSocketAddress(addr, 443), 2500)
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1)
                DpiProbeItem("ipv6", "IPv6 связность", "IPv6 connectivity", DpiCheckStatus.PASS, ms, "OK")
            }
        } catch (e: Exception) {
            DpiProbeItem("ipv6", "IPv6 связность", "IPv6 connectivity", DpiCheckStatus.TIMEOUT, detail = "unavailable")
        }
    }
}
