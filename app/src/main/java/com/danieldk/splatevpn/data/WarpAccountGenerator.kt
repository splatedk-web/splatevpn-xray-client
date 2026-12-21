package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LocalProxyAccess
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 1-click free Cloudflare WARP account generator + endpoint latency scanner (#7).
 * Implements pure-Kotlin RFC 7748 X25519 keypair generation with zero external crypto dependencies.
 */
object WarpAccountGenerator {

    private const val CF_REG_URL = "https://api.cloudflareclient.com/v0a2158/reg"
    private const val CF_DEFAULT_PUBKEY = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="

    private val CANDIDATE_ENDPOINTS = listOf(
        "162.159.192.1" to 2408,
        "162.159.193.1" to 2408,
        "162.159.195.1" to 2408,
        "188.114.96.1" to 2408,
        "188.114.97.1" to 2408,
        "engage.cloudflareclient.com" to 2408
    )

    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)

    private val baseClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    /** Generates a standard WireGuard/WARP X25519 keypair as Base64 strings (privateKey, publicKey). */
    fun generateX25519KeyPair(): Pair<String, String> {
        val priv = ByteArray(32).also { SecureRandom().nextBytes(it) }
        priv[0] = (priv[0].toInt() and 248).toByte()
        priv[31] = (priv[31].toInt() and 127).toByte()
        priv[31] = (priv[31].toInt() or 64).toByte()
        val pub = x25519ScalarMultBase(priv)
        val enc = Base64.getEncoder()
        return enc.encodeToString(priv) to enc.encodeToString(pub)
    }

    internal fun x25519ScalarMultBase(scalar: ByteArray): ByteArray {
        val k = decodeLittleEndian(scalar)
        val u = BigInteger.valueOf(9)
        var x1 = u
        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = u
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (k.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val sumDaCb = da.add(cb).mod(P)
            val diffDaCb = da.subtract(cb).mod(P)
            x3 = sumDaCb.multiply(sumDaCb).mod(P)
            z3 = x1.multiply(diffDaCb.multiply(diffDaCb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P)
        }
        if (swap != 0) {
            x2 = x3
            z2 = z3
        }
        val res = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2L)), P)).mod(P)
        return encodeLittleEndian32(res)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val rev = ByteArray(bytes.size + 1)
        for (i in bytes.indices) {
            rev[bytes.size - i] = bytes[i]
        }
        return BigInteger(rev)
    }

    private fun encodeLittleEndian32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        for (i in 0 until minOf(32, raw.size)) {
            out[i] = raw[raw.size - 1 - i]
        }
        return out
    }

    internal fun decodeReservedBytes(clientIdBase64: String?): String {
        if (clientIdBase64.isNullOrBlank()) return ""
        return runCatching {
            val decoded = Base64.getDecoder().decode(clientIdBase64.trim())
            if (decoded.size >= 3) {
                "${decoded[0].toInt() and 0xFF},${decoded[1].toInt() and 0xFF},${decoded[2].toInt() and 0xFF}"
            } else ""
        }.getOrDefault("")
    }

    suspend fun scanBestEndpoint(): Pair<String, Int> = withContext(Dispatchers.IO) {
        coroutineScope {
            val results = CANDIDATE_ENDPOINTS.map { (host, port) ->
                async {
                    val start = System.currentTimeMillis()
                    val ok = runCatching {
                        Socket().use { s ->
                            s.connect(InetSocketAddress(host, 443), 1800)
                        }
                        true
                    }.getOrDefault(false)
                    val latency = if (ok) (System.currentTimeMillis() - start).coerceAtLeast(1L) else Long.MAX_VALUE
                    Triple(host, port, latency)
                }
            }.awaitAll()
            val best = results.minByOrNull { it.third }
            if (best != null && best.third < Long.MAX_VALUE) best.first to best.second
            else "engage.cloudflareclient.com" to 2408
        }
    }

    suspend fun generateAndScan(): Result<ServerNode> = withContext(Dispatchers.IO) {
        try {
            val (privKey, pubKey) = generateX25519KeyPair()
            val isoNow = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.format(Date())

            val payload = JsonObject().apply {
                addProperty("key", pubKey)
                addProperty("install_id", "")
                addProperty("fcm_token", "")
                addProperty("tos", isoNow)
                addProperty("model", "Android")
                addProperty("serial_number", "")
                addProperty("locale", "en_US")
            }.toString()

            val client = if (LocalProxyAccess.isAvailable) LocalProxyAccess.socksClient(baseClient) else baseClient
            val req = Request.Builder()
                .url(CF_REG_URL)
                .header("User-Agent", "okhttp/3.12.1")
                .header("CF-Client-Version", "a-6.11-2223")
                .header("Content-Type", "application/json; charset=UTF-8")
                .post(payload.toRequestBody("application/json; charset=UTF-8".toMediaType()))
                .build()

            val bodyStr = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Cloudflare WARP API HTTP ${resp.code}")
                }
                resp.body?.string().orEmpty()
            }
            val root = JsonParser.parseString(bodyStr).asJsonObject
            val cfg = root.getAsJsonObject("config")
            val iface = cfg?.getAsJsonObject("interface")?.getAsJsonObject("addresses")
            val v4 = iface?.get("v4")?.asString?.takeIf { it.isNotBlank() } ?: "172.16.0.2"
            val v6 = iface?.get("v6")?.asString?.takeIf { it.isNotBlank() }.orEmpty()
            val localAddrs = if (v6.isNotBlank()) "$v4/32,$v6/128" else "$v4/32"

            val peer = cfg?.getAsJsonArray("peers")?.firstOrNull()?.asJsonObject
            val peerPub = peer?.get("public_key")?.asString?.takeIf { it.isNotBlank() } ?: CF_DEFAULT_PUBKEY
            val reserved = decodeReservedBytes(cfg?.get("client_id")?.asString)
            val (endpointHost, endpointPort) = scanBestEndpoint()

            val rawLink = buildString {
                append("warp://")
                append(java.net.URLEncoder.encode(privKey, "UTF-8"))
                append("@$endpointHost:$endpointPort")
                append("?publickey=${java.net.URLEncoder.encode(peerPub, "UTF-8")}")
                append("&address=${java.net.URLEncoder.encode(localAddrs, "UTF-8")}")
                if (reserved.isNotBlank()) append("&reserved=$reserved")
                append("&mtu=1280#Cloudflare%20WARP")
            }

            Result.success(
                ServerNode(
                    id = UUID.randomUUID().toString(),
                    name = "Cloudflare WARP ($endpointHost)",
                    protocol = "warp",
                    address = endpointHost,
                    port = endpointPort,
                    uuid = privKey,
                    publicKey = peerPub,
                    path = localAddrs,
                    shortId = reserved,
                    flow = "1280",
                    rawLink = rawLink,
                    subId = "custom",
                    subName = "Пользовательские"
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
