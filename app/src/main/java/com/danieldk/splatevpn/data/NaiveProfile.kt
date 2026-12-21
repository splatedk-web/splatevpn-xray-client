package com.danieldk.splatevpn.data

import com.google.gson.JsonObject
import java.net.URLEncoder
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A remote Naive endpoint. Listener, logging, trust and file options are always owned by the app. */
internal object NaiveProfile {
    val schemes = setOf("naive", "naive+https", "naive+quic")
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private class Endpoint(val transport: String, val host: String, val port: Int,
                           val user: String, val password: String, val headers: String, val title: String) {
        val remote: String get() {
            val auth = if (user.isEmpty() && password.isEmpty()) "" else encode(user) + ":" + encode(password) + "@"
            val address = if (':' in host) "[$host]" else host
            return "$transport://$auth$address:$port"
        }
        fun share(name: String) = "naive+" + remote +
            (if (headers.isBlank()) "" else "?extra-headers=" + encode(headers)) + "#" + encode(name)
    }

    private fun endpoint(raw: String): Endpoint {
        require(raw.length in 1..16384 && raw.none(Char::isISOControl))
        val scheme = raw.substringBefore("://").lowercase()
        require(scheme in schemes && "://" in raw)
        val transport = if (scheme == "naive+quic") "quic" else "https"
        val url = requireNotNull(("https://" + raw.substringAfter("://")).toHttpUrlOrNull())
        require(url.encodedPath == "/" && url.host.isNotBlank())
        require(url.username.none(Char::isISOControl) && url.password.none(Char::isISOControl))
        require(url.username.isNotEmpty() || url.password.isEmpty())
        val headers = url.queryParameter("extra-headers").orEmpty().trimEnd('\r', '\n')
        require(headers.length <= 4096)
        if (headers.isNotBlank()) {
            for (line in headers.split("\r\n")) {
                require(':' in line && line.none(Char::isISOControl))
                val key = line.substringBefore(':').lowercase()
                require(key.matches(Regex("[a-z0-9-]+")) && key !in setOf("host", "connection", "content-length",
                    "transfer-encoding", "proxy-authorization", "authorization"))
            }
        }
        return Endpoint(transport, url.host, url.port, url.username, url.password, headers,
            url.fragment?.trim().orEmpty().ifBlank { "NaiveProxy · " + url.host })
    }

    fun parse(raw: String, subId: String, subName: String): ServerNode? = runCatching {
        val p = endpoint(raw)
        ServerNode(id = UUID.randomUUID().toString(), name = p.title, protocol = "naive",
            address = p.host, port = p.port, network = if (p.transport == "quic") "quic" else "tcp",
            security = "tls", sni = p.host, rawLink = p.share(p.title), subId = subId, subName = subName)
    }.getOrNull()

    fun fromMap(map: Map<String, String>, subId: String, subName: String): ServerNode? {
        val server = map["server"]?.removeSurrounding("[", "]") ?: return null
        if (server.isBlank() || server.any { it in "/@?#\\" || it.isWhitespace() }) return null
        val port = (map["server_port"] ?: map["port"] ?: "443").toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val transport = if (map["quic"].toBoolean() || map["network"].equals("quic", true)) "quic" else "https"
        val p = Endpoint(transport, server, port, map["username"].orEmpty(), map["password"].orEmpty(),
            map["extra-headers"].orEmpty(), map["name"] ?: map["tag"] ?: server)
        return parse(p.share(p.title), subId, subName)
    }

    fun share(node: ServerNode): String {
        val p = endpoint(node.rawLink)
        require(p.host == node.address && p.port == node.port)
        return p.share(node.name)
    }

    fun config(link: String, port: Int, user: String, password: String): JsonObject {
        val p = endpoint(link)
        return JsonObject().apply {
            addProperty("listen", "socks://$user:$password@127.0.0.1:$port")
            addProperty("proxy", p.remote)
            if (p.headers.isNotBlank()) addProperty("extra-headers", p.headers)
        }
    }
}

internal val ServerNode.transportSummary: String
    get() = when {
        protocol != "naive" -> protocol.uppercase() + " · " + network.uppercase()
        network == "quic" -> "NaiveProxy · QUIC"
        else -> "NaiveProxy · HTTPS"
    }
