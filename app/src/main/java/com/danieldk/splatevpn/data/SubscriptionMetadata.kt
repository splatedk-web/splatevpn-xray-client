package com.danieldk.splatevpn.data

import com.google.gson.Gson
import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Base64

data class SubscriptionMetadata(
    val title: String = "",
    val announcement: String = "",
    val website: String = "",
    val support: String = "",
    val updateHours: Int = 0,
    val fallbackUrl: String = "",
    val manualFallbackUrl: String = ""
) {
    fun encode(): String = Gson().toJson(this)

    fun displayName(current: SubscriptionEntity): String {
        val previous = decode(current.publisherMetadataJson)
        val host = runCatching { URI(LinkParser.normalizeSubscriptionUrl(current.url) ?: current.url).host }.getOrNull()
        val automatic = current.name == current.url || current.name == host ||
            current.name == previous.title || current.name == "Подписка"
        return if (title.isNotBlank() && automatic) title else current.name
    }

    private fun sanitized() = copy(title = clean(title, 160), announcement = clean(announcement, 4096),
        fallbackUrl = safeFallback(fallbackUrl), manualFallbackUrl = safeFallback(manualFallbackUrl),
        website = link(website), support = link(support), updateHours = updateHours.takeIf { it in 1..168 } ?: 0)

    companion object {
        fun safeFallback(value: String?): String {
            val raw = value.orEmpty().trim()
            if (raw.length !in 1..2048 || raw.any { it.isISOControl() || it == '\\' }) return ""
            val url = raw.toHttpUrlOrNull() ?: return ""
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return ""
            val host = url.host.trimEnd('.')
            if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || '.' !in host && ':' !in host) return ""
            if (':' in host || host.all { it.isDigit() || it == '.' }) {
                val ip = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return ""
                if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress ||
                    ip.isMulticastAddress || (ip.address.size == 16 && (ip.address[0].toInt() and 254) == 252)) return ""
            }
            return url.toString()
        }

        fun fragmentFallback(source: String): String {
            val fragment = source.substringAfter('#', "").substringAfter('?')
            return safeFallback("https://example.org/?$fragment".toHttpUrlOrNull()?.queryParameter("fallback-url"))
        }

        private fun clean(value: String?, limit: Int): String = value.orEmpty().filter {
            !it.isISOControl() || it == '\n' || it == '\t'
        }.trim().take(limit)

        private fun label(value: String?): String {
            val input = value.orEmpty().trim()
            if (!input.startsWith("base64:", true)) return input
            return runCatching {
                Base64.getDecoder().decode(input.substringAfter(':').filterNot(Char::isWhitespace)
                    .replace('-', '+').replace('_', '/')).toString(Charsets.UTF_8)
            }.getOrDefault("")
        }

        private fun link(value: String?): String {
            val input = clean(value, 2048)
            return runCatching {
                val uri = URI(input)
                input.takeIf { uri.scheme?.lowercase() in setOf("https", "http", "tg") && !uri.host.isNullOrBlank() }
            }.getOrNull().orEmpty()
        }

        fun from(response: SubscriptionResponse): SubscriptionMetadata {
            val directives = extractBodyDirectives(response.content)
            fun value(vararg names: String): String? =
                names.firstNotNullOfOrNull { response.header(it)?.takeIf(String::isNotBlank) }
                    ?: names.firstNotNullOfOrNull { directives[it.lowercase()]?.takeIf(String::isNotBlank) }
            return SubscriptionMetadata(
                title = label(value("profile-title", "subscription-name")).lineSequence().firstOrNull().orEmpty(),
                announcement = label(value("announce", "announcement", "profile-description")),
                website = value("profile-web-page-url").orEmpty(),
                support = value("support-url").orEmpty(),
                fallbackUrl = value("fallback-url").orEmpty(),
                updateHours = value("profile-update-interval")?.trim()?.toIntOrNull() ?: 0
            ).sanitized()
        }

        fun decode(json: String?): SubscriptionMetadata = if (json.isNullOrBlank() || json.length > 65536) SubscriptionMetadata()
            else runCatching { Gson().fromJson(json, SubscriptionMetadata::class.java).sanitized() }.getOrDefault(SubscriptionMetadata())

        internal fun extractBodyDirectives(content: String): Map<String, String> {
            if (content.isBlank()) return emptyMap()
            val direct = parseDirectiveLines(content)
            if (direct.isNotEmpty()) return direct
            // Many providers Base64-encode the entire subscription including #subscription-userinfo / #profile-title comments.
            val trimmed = content.trim()
            if ("://" in trimmed || trimmed.startsWith("#") || trimmed.startsWith("{") || trimmed.startsWith("proxies:")) {
                return emptyMap()
            }
            val decoded = decodeBase64Body(trimmed) ?: return emptyMap()
            return parseDirectiveLines(decoded)
        }

        private fun parseDirectiveLines(text: String): Map<String, String> {
            val result = linkedMapOf<String, String>()
            var checked = 0
            for (rawLine in text.lineSequence()) {
                if (checked >= 48) break
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                checked++
                if (!line.startsWith("#")) {
                    if ("://" in line) break
                    continue
                }
                val body = line.removePrefix("#").trim()
                val colon = body.indexOf(':')
                if (colon <= 0) continue
                val key = body.substring(0, colon).trim().lowercase()
                val value = body.substring(colon + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty() && key !in result) {
                    result[key] = value
                }
            }
            return result
        }

        private fun decodeBase64Body(input: String): String? {
            val compact = input.filterNot(Char::isWhitespace)
            if (compact.length < 16 || compact.length > 8 * 1024 * 1024) return null
            val normalized = compact.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            return runCatching {
                val bytes = Base64.getDecoder().decode(padded)
                val text = bytes.toString(Charsets.UTF_8)
                text.takeIf { "#" in it || "://" in it }
            }.getOrNull()
        }
    }
}

internal data class SubscriptionUserInfo(
    val upload: Long = 0L,
    val download: Long = 0L,
    val total: Long = 0L,
    val expire: Long = 0L,
    val present: Boolean = false
) {
    companion object {
        fun from(response: SubscriptionResponse): SubscriptionUserInfo {
            val header = response.header("Subscription-Userinfo")
                ?: response.header("X-Subscription-Userinfo")
            if (!header.isNullOrBlank()) return parse(header)
            val directives = SubscriptionMetadata.extractBodyDirectives(response.content)
            val bodyHeader = directives["subscription-userinfo"] ?: directives["x-subscription-userinfo"]
            return parse(bodyHeader)
        }

        fun parse(headerValue: String?): SubscriptionUserInfo {
            if (headerValue.isNullOrBlank()) return SubscriptionUserInfo()
            var upload = 0L
            var download = 0L
            var total = 0L
            var expire = 0L
            var foundAny = false

            headerValue.split(Regex("[;,\\s]+")).forEach { part ->
                val eqIdx = part.indexOf('=')
                if (eqIdx <= 0) return@forEach
                val key = part.substring(0, eqIdx).trim().lowercase()
                val rawValue = part.substring(eqIdx + 1).trim()
                val parsed = parseMetricLong(rawValue) ?: return@forEach
                when (key) {
                    "upload" -> { upload = parsed; foundAny = true }
                    "download" -> { download = parsed; foundAny = true }
                    "total" -> { total = parsed; foundAny = true }
                    "expire" -> {
                        expire = if (parsed > 10_000_000_000L) parsed / 1000L else parsed
                        foundAny = true
                    }
                }
            }
            return SubscriptionUserInfo(upload, download, total, expire, present = foundAny)
        }

        private fun parseMetricLong(raw: String): Long? {
            if (raw.isBlank()) return null
            raw.toLongOrNull()?.let { return it.coerceAtLeast(0L) }
            val asDouble = raw.toDoubleOrNull() ?: return null
            if (!asDouble.isFinite() || asDouble < 0.0) return null
            return if (asDouble >= Long.MAX_VALUE.toDouble()) Long.MAX_VALUE else asDouble.toLong()
        }
    }
}
