package com.danieldk.splatevpn.data

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class TorMoatResult(
    val bridges: List<String>,
    val country: String? = null,
    val transport: String? = null
)

/**
 * Built-in Tor Moat / Circumvention Settings API client (#19).
 * Fetches fresh official bridges and country-specific circumvention recommendations without
 * relying solely on third-party GitHub subscription lists.
 */
object TorMoatClient {
    const val DEFAULT_SETTINGS_URL = "https://bridges.torproject.org/moat/circumvention/settings"
    const val DEFAULT_DEFAULTS_URL = "https://bridges.torproject.org/moat/circumvention/defaults"
    private val JSON_MEDIA = "application/vnd.api+json; charset=utf-8".toMediaType()

    private val defaultClient: OkHttpClient by lazy {
        com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    suspend fun fetchBridges(
        countryCode: String? = null,
        transports: List<String> = listOf("webtunnel", "obfs4", "snowflake", "meek_lite"),
        frontHost: String? = null,
        client: OkHttpClient = defaultClient
    ): Result<TorMoatResult> = withContext(Dispatchers.IO) {
        val bodyJson = JsonObject().apply {
            val cleanCountry = countryCode?.trim()?.lowercase()?.takeIf { it.length == 2 && it.all(Char::isLetter) }
            if (cleanCountry != null) addProperty("country", cleanCountry)
            add("transports", JsonArray().apply { transports.forEach(::add) })
        }.toString()

        val endpoints = if (!countryCode.isNullOrBlank()) {
            listOf(DEFAULT_SETTINGS_URL, DEFAULT_DEFAULTS_URL)
        } else {
            listOf(DEFAULT_DEFAULTS_URL, DEFAULT_SETTINGS_URL)
        }

        var lastError: Throwable? = null
        for (url in endpoints) {
            val attempt = try {
                val targetUrl = if (!frontHost.isNullOrBlank()) {
                    url.replace("https://bridges.torproject.org", "https://${frontHost.trim()}")
                } else url
                val reqBuilder = Request.Builder()
                    .url(targetUrl)
                    .post(bodyJson.toRequestBody(JSON_MEDIA))
                    .header("Content-Type", "application/vnd.api+json")
                    .header("Accept", "application/vnd.api+json")
                if (!frontHost.isNullOrBlank()) {
                    reqBuilder.header("Host", "bridges.torproject.org")
                }
                Result.success(
                    client.newCall(reqBuilder.build()).execute().use { response ->
                        require(response.isSuccessful) { "Moat API returned HTTP ${response.code}" }
                        val payload = response.body?.string().orEmpty()
                        parseMoatResponse(payload)
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            val parsed = attempt.getOrNull()
            if (parsed != null && parsed.bridges.isNotEmpty()) {
                return@withContext Result.success(parsed)
            }
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("Moat API returned no valid Tor bridges"))
    }

    /**
     * Parses Tor Circumvention API JSON and validates every bridge line via TorConfigParser.validateBridge
     * so malformed or malicious entries are strictly rejected.
     */
    internal fun parseMoatResponse(json: String): TorMoatResult {
        val root = JsonParser.parseString(json).asJsonObject
        val country = root.get("country")?.takeIf { it.isJsonPrimitive }?.asString
        val settingsArray = root.getAsJsonArray("settings") ?: return TorMoatResult(emptyList(), country)
        val validated = linkedSetOf<String>()
        var primaryTransport: String? = null
        for (entry in settingsArray) {
            val obj = entry.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val bridgesObj = obj.getAsJsonObject("bridges") ?: continue
            val type = bridgesObj.get("type")?.takeIf { it.isJsonPrimitive }?.asString
            val lines = bridgesObj.getAsJsonArray("bridge_strings") ?: continue
            for (lineEl in lines) {
                if (!lineEl.isJsonPrimitive) continue
                val clean = runCatching { TorConfigParser.validateBridge(lineEl.asString) }.getOrNull() ?: continue
                if (validated.add(clean) && primaryTransport == null) {
                    primaryTransport = type ?: torBridgeTransport(clean)
                }
            }
        }
        return TorMoatResult(
            bridges = validated.toList(),
            country = country,
            transport = primaryTransport
        )
    }
}
