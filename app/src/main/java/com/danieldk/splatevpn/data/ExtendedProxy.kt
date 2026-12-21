package com.danieldk.splatevpn.data

import com.google.gson.JsonObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID

/** Only allow transport fields. Never forward arbitrary subscription config to a local process. */
internal object ExtendedProxy {
    val schemes = setOf("ssr", "mieru", "mierus")
    private val options = listOf("multiplexing", "handshake-mode", "traffic-pattern")
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun dec(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
    private fun decode(s: String) = Base64.getDecoder().decode(s.replace('-', '+').replace('_', '/'))
    private fun unpack(s: String) = decode(s).toString(Charsets.UTF_8)
    private fun query(s: String) = s.split('&').filter { '=' in it }.groupBy(
        { it.substringBefore('=') }, { dec(it.substringAfter('=')) })
    private fun fields(raw: String): Map<String, String> {
        require(raw.length <= 65536)
        val body = raw.substringAfter("://").substringBefore('#')
        if (raw.startsWith("ssr://", true)) {
            val value = unpack(body)
            val parts = value.substringBefore("/?").trimEnd('/').split(':')
            require(parts.size >= 6)
            val (port, protocol, cipher, obfs, password) = parts.takeLast(5)
            val q = query(value.substringAfter("/?", ""))
            fun param(k: String) = unpack(q[k]?.firstOrNull().orEmpty())
            return mapOf("type" to "ssr", "server" to parts.dropLast(5).joinToString(":").removeSurrounding("[", "]"),
                "port" to port, "protocol" to protocol, "cipher" to cipher, "obfs" to obfs,
                "password" to unpack(password), "obfs-param" to param("obfsparam"),
                "protocol-param" to param("protoparam"), "name" to param("remarks"))
        }
        if (raw.startsWith("mieru://", true) && '@' !in body) return MieruConfig.decodeProfile(decode(body))
        val uri = URI("mierus://$body")
        val auth = requireNotNull(uri.rawUserInfo)
        val params = query(uri.rawQuery.orEmpty())
        val port = params["port"]?.firstOrNull() ?: uri.port.toString()
        return buildMap {
            put("type", "mieru")
            put("server", requireNotNull(uri.host).removeSurrounding("[", "]"))
            put("username", dec(auth.substringBefore(':')))
            put("password", dec(auth.substringAfter(':', "")))
            put(if ('-' in port) "port-range" else "port", port)
            put("name", params["profile"]?.firstOrNull() ?: dec(raw.substringAfter('#', "")))
            put("transport", params["protocol"]?.firstOrNull() ?: params["transport"]?.firstOrNull() ?: "TCP")
            for (key in options) params[key]?.firstOrNull()?.let { put(key, it) }
        }
    }

    private fun endpoint(p: Map<String, String>): Pair<String, Int> {
        val host = p.getValue("server").removeSurrounding("[", "]")
        require(host.isNotBlank() && host.length <= 253 && host.none { it.isWhitespace() || it.isISOControl() || it in "/@?#\\" })
        require(p["type"] != "ssr" || "port-range" !in p)
        val ports = (p["port-range"] ?: p.getValue("port")).split('-')
        val port = ports.first().toInt()
        require(port in 1..65535 && ports.size <= 2 && ports.last().toInt() in port..65535)
        require(p.getValue("password").isNotEmpty())
        if (p["type"] == "ssr") {
            require(listOf("cipher", "protocol", "obfs").all { p.getValue(it).matches(Regex("[a-zA-Z0-9_.-]+")) })
        } else {
            require(p.getValue("username").isNotBlank() && p.getValue("transport").uppercase() in setOf("TCP", "UDP"))
        }
        return host to port
    }

    fun parse(raw: String, subId: String, subName: String) = runCatching { fromMap(fields(raw), subId, subName) }.getOrNull()

    fun fromMap(p: Map<String, String>, subId: String, subName: String): ServerNode {
        val (host, port) = endpoint(p)
        val type = p.getValue("type")
        require(type == "ssr" || type == "mieru")
        val node = ServerNode(id = UUID.randomUUID().toString(), name = p["name"].orEmpty().ifBlank { host },
            protocol = type, address = host, port = port, uuid = p.getValue("password"),
            network = p["transport"]?.lowercase() ?: "tcp", encryption = p["cipher"] ?: "none",
            subId = subId, subName = subName)
        return node.copy(rawLink = share(node, p))
    }

    fun share(node: ServerNode, p: Map<String, String> = fields(node.rawLink)): String {
        val host = if (':' in node.address) "[" + node.address + "]" else node.address
        if (node.protocol == "ssr") {
            val prefix = listOf(host, node.port, p.getValue("protocol"), node.encryption, p.getValue("obfs"), b64(node.uuid)).joinToString(":")
            return "ssr://" + b64(prefix + "/?remarks=" + b64(node.name) + "&obfsparam=" + b64(p["obfs-param"].orEmpty()) +
                "&protoparam=" + b64(p["protocol-param"].orEmpty()))
        }
        val ports = p["port-range"] ?: node.port.toString()
        return "mierus://" + enc(p.getValue("username")) + ":" + enc(node.uuid) + "@" + host +
            "?profile=" + enc(node.name) + "&port=" + ports + "&protocol=" + node.network.uppercase() +
            options.mapNotNull { k -> p[k]?.let { "&" + k + "=" + enc(it) } }.joinToString("")
    }

    // Only the label is cosmetic. The username, port range and protocol options live in rawLink.
    fun identity(node: ServerNode): String = runCatching {
        proxy(share(node)).toString()
    }.getOrElse { node.rawLink }

    fun proxy(link: String): JsonObject {
        val p = fields(link)
        val (host, port) = endpoint(p)
        return JsonObject().apply {
            addProperty("name", "upstream")
            addProperty("type", p.getValue("type"))
            addProperty("server", host)
            if ("port-range" in p) addProperty("port-range", p.getValue("port-range")) else addProperty("port", port)
            addProperty("password", p.getValue("password"))
            addProperty("udp", true)
            val keys = if (p["type"] == "ssr") listOf("cipher", "protocol", "obfs", "obfs-param", "protocol-param")
                else options + listOf("username", "transport")
            keys.forEach { key -> p[key]?.let { addProperty(key, it) } }
        }
    }
}
