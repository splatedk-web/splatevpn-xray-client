package com.danieldk.splatevpn.vpn.xray

import com.google.gson.JsonArray
import com.google.gson.JsonObject

internal object XrayBootstrapHelper {
    private val ipv4Regex = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
    private val dnsLabelRegex = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")

    fun isIpAddress(address: String): Boolean {
        val trimmed = address.trim().removeSurrounding("[", "]")
        return trimmed.matches(ipv4Regex) || trimmed.contains(':')
    }

    fun applyMixedSni(config: JsonObject) {
        config.getAsJsonArray("outbounds").forEach { outbound ->
            val stream = outbound.asJsonObject.getAsJsonObject("streamSettings") ?: return@forEach
            if (stream["security"]?.asString != "tls" || stream["network"]?.asString == "xdrive") return@forEach
            val tls = stream.getAsJsonObject("tlsSettings") ?: return@forEach
            val host = tls["serverName"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
                ?: return@forEach
            val name = host.removeSuffix(".")
            if (name.length !in 1..253 || isIpAddress(name) || !name.split('.').all(dnsLabelRegex::matches)) return@forEach
            var upper = true
            val mixed = buildString(host.length) {
                host.forEach { char ->
                    if (char in 'a'..'z' || char in 'A'..'Z') {
                        append(if (upper) char.uppercaseChar() else char.lowercaseChar())
                        upper = !upper
                    } else append(char)
                }
            }
            tls.addProperty("serverName", mixed)
        }
    }

    fun addProxyBootstrapDns(config: JsonObject) {
        val initial = config.getAsJsonArray("outbounds").flatMap { raw ->
            val ob = raw.asJsonObject
            val settings = ob.getAsJsonObject("settings") ?: return@flatMap emptyList<String>()
            val directAddresses = listOfNotNull(settings["address"]?.takeIf { it.isJsonPrimitive }?.asString) +
                listOf("vnext", "servers").flatMap { key ->
                    settings.getAsJsonArray(key)?.mapNotNull {
                        it.asJsonObject["address"]?.takeIf { a -> a.isJsonPrimitive }?.asString
                    }.orEmpty()
                } +
                settings.getAsJsonArray("peers")?.mapNotNull { peer ->
                    val ep = peer.asJsonObject["endpoint"]?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                    if (ep.startsWith("[")) ep.substringAfter("[").substringBefore("]") else ep.substringBeforeLast(":")
                }.orEmpty()
            // XDrive transport connects to cloud-storage API endpoints defined in the template.
            // Extract hostnames from template URL fields so they can be resolved before the
            // first dial without depending on the VPN tunnel that is not yet established.
            val xdriveHosts = ob.getAsJsonObject("streamSettings")
                ?.takeIf { it["network"]?.asString.equals("xdrive", ignoreCase = true) }
                ?.getAsJsonObject("xdriveSettings")
                ?.getAsJsonObject("template")
                ?.entrySet()
                ?.flatMap { (_, v) ->
                    if (!v.isJsonObject) return@flatMap emptyList()
                    listOfNotNull(v.asJsonObject["url"]?.asString)
                }
                ?.mapNotNull { url ->
                    runCatching { java.net.URI(url.substringBefore("{")).host?.takeIf { it.isNotBlank() && !isIpAddress(it) } }.getOrNull()
                }
                .orEmpty()
            directAddresses + xdriveHosts
        }
        val endpoints = linkedSetOf<String>()
        val hosts = config.getAsJsonObject("dns").getAsJsonObject("hosts")
        fun follow(address: String) {
            if (address.isBlank() || isIpAddress(address) || !endpoints.add(address)) return
            hosts?.get(address)?.let { mapped ->
                if (mapped.isJsonArray) mapped.asJsonArray.forEach { follow(it.asString) }
                else if (mapped.isJsonPrimitive) follow(mapped.asString)
            }
        }
        initial.forEach(::follow)
        if (endpoints.isEmpty()) return
        val servers = config.getAsJsonObject("dns").getAsJsonArray("servers")
        val domainArray = JsonArray().apply { endpoints.forEach { add("full:$it") } }
        val bootstrapServer = JsonObject().apply {
            addProperty("address", "localhost")
            addProperty("skipFallback", true)
            add("domains", domainArray)
        }
        // Bootstrap must work before the VPN server can be contacted. It cannot resolve other domains.
        val ordered = JsonArray().apply {
            add(bootstrapServer)
            servers.forEach { add(it) }
        }
        config.getAsJsonObject("dns").add("servers", ordered)
    }
}
