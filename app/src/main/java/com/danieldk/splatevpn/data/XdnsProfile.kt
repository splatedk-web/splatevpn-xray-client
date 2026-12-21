package com.danieldk.splatevpn.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** XDNS runs as a UDP final mask over Xray's mKCP transport. */
internal object XdnsProfile {
    const val NETWORK = "xdns"
    private const val MAX_MASK_LENGTH = 16_384

    fun linkMask(uri: LinkParser.ParsedUri, transport: String): JsonObject? {
        val explicit = transport == NETWORK
        val raw = uri.getQueryParameter("fm")
        if (raw == null) {
            require(!explicit) { "XDNS requires an fm configuration" }
            return null
        }
        require(raw.length <= MAX_MASK_LENGTH) { "Final mask configuration is too large" }
        val mask = parseMask(raw)
        val xdns = validate(mask, transport)
        require(!explicit || xdns) { "XDNS requires an XDNS UDP mask" }
        return mask.takeIf { xdns }
    }

    // Suppress syntax details from the JSON parser, which can contain profile fields.
    private fun parseMask(raw: String): JsonObject = runCatching { JsonParser.parseString(raw).asJsonObject }
        .getOrElse { throw IllegalArgumentException("Invalid final mask configuration") }

    fun isXdnsStream(stream: JsonObject?): Boolean {
        if (stream == null) return false
        val mask = stream.entrySet().firstOrNull { it.key.equals("finalmask", true) }?.value
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return false
        val transport = (stream["method"] ?: stream["network"])?.asString?.trim()?.lowercase().orEmpty()
        return validate(mask, transport, allowAlias = false)
    }

    private fun validate(mask: JsonObject, transport: String, allowAlias: Boolean = true): Boolean {
        val udpMasks = mask["udp"]?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        val xdnsMasks = udpMasks.filter {
            it.isJsonObject && it.asJsonObject["type"]?.asString.equals(NETWORK, ignoreCase = true)
        }
        if (xdnsMasks.isEmpty()) return false
        require(transport == "kcp" || transport == "mkcp" || (allowAlias && transport == NETWORK)) {
            "XDNS requires mKCP"
        }
        require(xdnsMasks.size == 1 && udpMasks.last() === xdnsMasks.single()) {
            "The XDNS mask must appear once and be the final UDP mask"
        }
        val settings = xdnsMasks.single().asJsonObject["settings"]?.takeIf { it.isJsonObject }?.asJsonObject
        require(settings != null && hasAddresses(settings, "domains", "names") &&
            hasAddresses(settings, "resolvers", "addrs")) {
            "XDNS requires domains and resolvers"
        }
        settings.getAsJsonArray("resolvers").forEach { resolver ->
            val tlsConfig = resolver.asJsonObject["tlsConfig"]?.takeIf { it.isJsonObject }?.asJsonObject
            val allowInsecure = tlsConfig?.get("allowInsecure")?.takeIf { it.isJsonPrimitive }?.asString
            require(!allowInsecure.equals("true", ignoreCase = true)) { "Insecure TLS is not allowed for XDNS resolvers" }
        }
        return true
    }

    private fun hasAddresses(settings: JsonObject, key: String, addressesKey: String): Boolean {
        val items = settings[key]?.takeIf { it.isJsonArray }?.asJsonArray ?: return false
        return !items.isEmpty && items.all { item ->
            val addresses = item.takeIf { it.isJsonObject }?.asJsonObject?.get(addressesKey)
                ?.takeIf { it.isJsonArray }?.asJsonArray
            addresses != null && !addresses.isEmpty && addresses.all {
                it.isJsonPrimitive && it.asJsonPrimitive.isString && it.asString.isNotBlank()
            }
        }
    }
}

internal val ServerNode.isXdns: Boolean get() = network == XdnsProfile.NETWORK
