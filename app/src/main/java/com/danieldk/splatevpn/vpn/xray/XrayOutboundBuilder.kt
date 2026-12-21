package com.danieldk.splatevpn.vpn.xray

import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ExtendedProxy
import com.danieldk.splatevpn.data.Hysteria2Profile
import com.danieldk.splatevpn.data.LinkParser
import com.danieldk.splatevpn.data.NaiveProfile
import com.danieldk.splatevpn.data.RealityVerificationKey
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.XdnsProfile
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * Builds Xray proxy and chain-front outbounds from [ServerNode] definitions.
 */
internal object XrayOutboundBuilder {

    private val gson = Gson()

    fun nodeHasTlsSecurity(node: ServerNode?): Boolean {
        val rawSec = node?.security?.lowercase()?.trim() ?: ""
        val security = when {
            rawSec == "reality"              -> "reality"
            rawSec == "tls"                  -> "tls"
            rawSec == "none"                 -> "none"
            !node?.publicKey.isNullOrEmpty() -> "reality"
            node?.port == 443                -> "tls"
            else                             -> "none"
        }
        return security == "tls" || security == "reality"
    }

    fun resolveActiveChainFront(node: ServerNode?, requested: ChainFrontOutbound?): ChainFrontOutbound? {
        if (requested == null || !ChainProxyConfig.supportsChainingAsTarget(node)) return null
        return requested
    }

    fun buildChainFrontSocksOutbound(socks: ChainFrontOutbound.LocalSocks): JsonObject =
        JsonObject().apply {
            addProperty("tag", ChainProxyConfig.CHAIN_OUTBOUND_TAG)
            addProperty("protocol", "socks")
            if (socks.forceIpv4Targets) {
                addProperty("targetStrategy", "ForceIPv4")
            }
            add("settings", JsonObject().apply {
                add("servers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("address", socks.host)
                        addProperty("port", socks.port)
                        if (socks.username.isNotEmpty() || socks.password.isNotEmpty()) {
                            add("users", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("user", socks.username)
                                    addProperty("pass", socks.password)
                                })
                            })
                        }
                    })
                })
            })
        }

    fun buildProxyOutbound(
        node: ServerNode?,
        xhttpModeOverride: String,
        enableTlsFragment: Boolean = false,
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        resolveTargets: Boolean = false,
        tag: String = "proxy",
        dialerProxyOverride: String? = null,
        forceIpv4Dialer: Boolean = false
    ): JsonObject {
        if (node?.protocol == "naive") {
            return JsonObject().apply {
                addProperty("tag", tag)
                addProperty("protocol", "splate-naive")
                addProperty("link", NaiveProfile.share(node))
            }
        }
        if (node != null && node.protocol in ExtendedProxy.schemes) {
            return JsonObject().apply {
                addProperty("tag", tag)
                addProperty("protocol", "splate-mihomo")
                addProperty("link", ExtendedProxy.share(node))
            }
        }
        if (node?.protocol.equals("amneziawg", true)) {
            return JsonObject().apply {
                addProperty("tag", tag); addProperty("protocol", "splate-amneziawg")
                add("awg", gson.toJsonTree(requireNotNull(node?.amneziaWg) { "AWG profile is missing" }.validated()))
            }
        }
        if (node?.protocol?.lowercase() in setOf("hysteria2", "hy2")) {
            return Hysteria2Profile.outbound(requireNotNull(node)).apply {
                addProperty("tag", tag)
            }
        }
        val proxy = JsonObject()
        proxy.addProperty("tag", tag)
        // Ordinary tunnels must work without a reachable DNS resolver on the
        // physical network. Only explicit custom/Smart DNS needs local answers.
        proxy.addProperty("targetStrategy", if (resolveTargets) "ForceIP" else "AsIs")

        val rawProtocol = node?.protocol?.lowercase() ?: "vless"
        val protocol = if (rawProtocol == "warp") "wireguard" else rawProtocol
        proxy.addProperty("protocol", protocol)

        val rawNet = node?.network?.lowercase()?.trim() ?: "tcp"
        val migratedFromH2 = rawNet == "h2" || rawNet == "http"
        val network: String = when (rawNet) {
            "splithttp", "xhttp", "h2", "http" -> "xhttp"
            "websocket", "ws"                  -> "ws"
            "httpupgrade"                      -> "httpupgrade"
            "grpc", "gun"                      -> "grpc"
            "kcp", "mkcp", XdnsProfile.NETWORK -> "kcp"
            // XDrive is a cloud-storage transport; the managed outbound is a placeholder
            // replaced wholesale by ImportedOutboundPolicy from fullConfigJson.
            "xdrive"                           -> "xdrive"
            else                               -> "tcp"
        }

        val rawSec = node?.security?.lowercase()?.trim() ?: "none"
        val security: String = when {
            rawSec == "reality"              -> "reality"
            rawSec == "tls"                  -> "tls"
            rawSec == "none"                 -> "none"
            !node?.publicKey.isNullOrEmpty() -> "reality"
            node?.port == 443                -> "tls"
            else                             -> "none"
        }

        val settings = JsonObject()
        when (protocol) {
            "vless" -> {
                val vnext = JsonArray()
                val serverItem = JsonObject().apply {
                    // Keep the actual peer so Xray can reject unsafe public VLESS transports.
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    val users = JsonArray()
                    val user = JsonObject().apply {
                        addProperty("id", node?.uuid ?: "00000000-0000-0000-0000-000000000000")
                        addProperty("encryption", if (node?.encryption.isNullOrEmpty()) "none" else node?.encryption)
                        // XTLS Vision flow only valid for TCP+Reality/TLS when explicitly configured on the node
                        if (!node?.flow.isNullOrEmpty()) {
                            if (network == "tcp" && (security == "reality" || security == "tls")) {
                                addProperty("flow", node?.flow)
                            }
                        }
                    }
                    users.add(user)
                    add("users", users)
                }
                vnext.add(serverItem)
                settings.add("vnext", vnext)
                settings.addProperty("packetEncoding", "xudp")
            }
            "trojan" -> {
                val servers = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    addProperty("password", node?.uuid ?: "")
                }
                servers.add(serverItem)
                settings.add("servers", servers)
                settings.addProperty("packetEncoding", "xudp")
            }
            "vmess" -> {
                val vnext = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    val users = JsonArray()
                    val user = JsonObject().apply {
                        addProperty("id", node?.uuid ?: "")
                        addProperty("alterId", 0)
                        addProperty("security", if (!node?.encryption.isNullOrEmpty()) node?.encryption else "auto")
                    }
                    users.add(user)
                    add("users", users)
                }
                vnext.add(serverItem)
                settings.add("vnext", vnext)
                settings.addProperty("packetEncoding", "xudp")
            }
            "shadowsocks" -> {
                val servers = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 8388)
                    addProperty("method", if (!node?.encryption.isNullOrEmpty()) node?.encryption else "aes-256-gcm")
                    addProperty("password", node?.uuid ?: "")
                    addProperty("uot", true) // UDP over TCP for better compatibility
                }
                servers.add(serverItem)
                settings.add("servers", servers)
            }
            "socks" -> {
                val servers = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 1080)
                    val hasSocksUser = !node?.encryption.isNullOrBlank() && node?.encryption != "none"
                    val hasSocksPass = !node?.uuid.isNullOrBlank()
                    if (hasSocksUser || hasSocksPass) {
                        val users = JsonArray()
                        val user = JsonObject().apply {
                            addProperty("user", if (hasSocksUser) node?.encryption else "")
                            addProperty("pass", node?.uuid ?: "")
                        }
                        users.add(user)
                        add("users", users)
                    }
                }
                servers.add(serverItem)
                settings.add("servers", servers)
                settings.addProperty("version", "5")
            }
            "wireguard" -> {
                settings.addProperty("secretKey", node?.uuid ?: "")
                val localAddrs = node?.path?.split(",")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() && it != "/" && it.any(Char::isDigit) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf("172.16.0.2/32")
                settings.add("address", JsonArray().apply { localAddrs.forEach { add(it) } })
                val reservedBytes = node?.shortId?.split(",")
                    ?.mapNotNull { it.trim().toIntOrNull()?.takeIf { b -> b in 0..255 } }
                    ?.takeIf { it.size == 3 }
                if (reservedBytes != null) {
                    settings.add("reserved", JsonArray().apply { reservedBytes.forEach { add(it) } })
                }
                val mtuValue = node?.flow?.trim()?.toIntOrNull()?.takeIf { it in 1200..1500 } ?: 1280
                settings.addProperty("mtu", mtuValue)
                val endpointHost = node?.address?.trim().orEmpty().ifEmpty { "engage.cloudflareclient.com" }
                val formattedEndpoint = if (":" in endpointHost && !endpointHost.startsWith("[")) {
                    "[$endpointHost]:${node?.port ?: 2408}"
                } else {
                    "$endpointHost:${node?.port ?: 2408}"
                }
                val peer = JsonObject().apply {
                    addProperty("publicKey", node?.publicKey ?: "")
                    addProperty("endpoint", formattedEndpoint)
                    add("allowedIPs", JsonArray().apply {
                        add("0.0.0.0/0")
                        add("::/0")
                    })
                    addProperty("keepAlive", 25)
                }
                settings.add("peers", JsonArray().apply { add(peer) })
            }
            "tuic" -> {
                val servers = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    addProperty("uuid", node?.uuid ?: "")
                    addProperty("password", node?.encryption ?: "")
                    addProperty("congestionControl", node?.flow?.ifBlank { "bbr" } ?: "bbr")
                }
                servers.add(serverItem)
                settings.add("servers", servers)
            }
            "anytls" -> {
                val servers = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    addProperty("password", node?.uuid ?: "")
                }
                servers.add(serverItem)
                settings.add("servers", servers)
            }
            else -> {
                val vnext = JsonArray()
                val serverItem = JsonObject().apply {
                    addProperty("address", node?.address ?: "127.0.0.1")
                    addProperty("port", node?.port ?: 443)
                    val users = JsonArray()
                    val user = JsonObject().apply {
                        addProperty("id", node?.uuid ?: "")
                    }
                    users.add(user)
                    add("users", users)
                }
                vnext.add(serverItem)
                settings.add("vnext", vnext)
            }
        }
        proxy.add("settings", settings)

        val streamSettings = JsonObject()
        streamSettings.addProperty("network", network)
        streamSettings.addProperty("security", security)

        if (security == "reality") {
            val reality = JsonObject().apply {
                addProperty("show", false)
                addProperty("fingerprint", if (node?.fingerprint.isNullOrEmpty()) "chrome" else node?.fingerprint)
                val sniVal = if (!node?.sni.isNullOrEmpty()) node?.sni else (node?.address ?: "")
                addProperty("serverName", sniVal)
                addProperty("publicKey", node?.publicKey ?: "")
                node?.rawLink?.let(LinkParser::extractRealityVerificationKey)?.let {
                    addProperty("mldsa65Verify", RealityVerificationKey.normalize(it))
                }
                addProperty("shortId", node?.shortId ?: "")
                addProperty("spiderX", node?.spiderX ?: "")
                if (network == "xhttp" || network == "h2") {
                    val alpnArr = JsonArray().apply {
                        add("h2")
                        add("http/1.1")
                    }
                    add("alpn", alpnArr)
                }
            }
            streamSettings.add("realitySettings", reality)
        } else if (security == "tls") {
            val tls = JsonObject().apply {
                val serverName = when {
                    !node?.sni.isNullOrEmpty()  -> node?.sni
                    !node?.host.isNullOrEmpty() -> node?.host
                    else                         -> node?.address ?: ""
                }
                addProperty("serverName", serverName)
                addProperty("fingerprint", if (node?.fingerprint.isNullOrEmpty()) "chrome" else node?.fingerprint)
                val explicitAlpn = LinkParser.extractAlpn(node?.rawLink.orEmpty())
                if (explicitAlpn.isNotEmpty()) {
                    add("alpn", JsonArray().apply { explicitAlpn.forEach { add(it) } })
                } else if (network == "xhttp") {
                    val alpnArr = JsonArray().apply {
                        add("h2")
                        add("http/1.1")
                    }
                    add("alpn", alpnArr)
                }
                // verifyPeerCertByName: when using camouflage SNI (e.g. dl.google.com),
                // verify TLS certificate against the real server host, not SNI.
                val realHost = if (!node?.host.isNullOrEmpty()) node.host else (node?.address ?: "")
                if (!node?.sni.isNullOrEmpty() && realHost.isNotBlank() && node?.sni != realHost && !XrayBootstrapHelper.isIpAddress(realHost)) {
                    addProperty("verifyPeerCertByName", realHost)
                }
            }
            streamSettings.add("tlsSettings", tls)
        }

        // Socket-level optimizations for Xray 26.x
        val canFragmentTransport = dialerProxyOverride == null && enableTlsFragment && (security == "tls" || security == "reality") && network != "kcp"
        val effectiveDialerProxy = dialerProxyOverride ?: if (canFragmentTransport) "fragment" else null
        val sockopt = JsonObject().apply {
            addProperty("domainStrategy", if (forceIpv4Dialer && effectiveDialerProxy == ChainProxyConfig.CHAIN_OUTBOUND_TAG) "ForceIPv4" else "AsIs")
            addProperty("tcpNoDelay", true)
            addProperty("tcpKeepAliveInterval", 15)
            if (!effectiveDialerProxy.isNullOrBlank()) {
                addProperty("dialerProxy", effectiveDialerProxy)
            }
        }
        streamSettings.add("sockopt", sockopt)

        // XDrive outbound is fully replaced by ImportedOutboundPolicy; skip transport block.
        if (network != "xdrive") when (network) {
            "xhttp" -> {
                val xhttp = JsonObject().apply {
                    val rawPath = if (node?.path.isNullOrEmpty()) "/" else node?.path!!
                    val normalizedPath = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
                    addProperty("path", normalizedPath)
                    if (!node?.host.isNullOrEmpty()) {
                        addProperty("host", node.host)
                    }
                    val effectiveMode = when {
                        xhttpModeOverride.isNotBlank() && xhttpModeOverride != "auto" -> xhttpModeOverride
                        migratedFromH2 -> "stream-one"
                        !node?.mode.isNullOrEmpty() -> node.mode!!
                        else -> "auto"
                    }
                    addProperty("mode", effectiveMode)

                    val extra = JsonObject().apply {
                        if (!node?.padding.isNullOrEmpty()) {
                            addProperty("xPaddingBytes", node?.padding)
                        }
                    }

                    // Merge extra xhttp parameters from rawLink (3x-ui panel format)
                    if (!node?.rawLink.isNullOrBlank()) {
                        try {
                            val parsedExtra = LinkParser.extractExtraJson(node.rawLink)
                            if (parsedExtra != null) {
                                for ((key, value) in parsedExtra.entrySet()) {
                                    if (!extra.has(key)) {
                                        extra.add(key, value)
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            // ignore parse errors silently
                        }
                    }

                    // Rename deprecated sessionPlacement → sessionIDPlacement (Xray 26.6.22+ #6258)
                    if (extra.has("sessionPlacement") && !extra.has("sessionIDPlacement")) {
                        extra.add("sessionIDPlacement", extra.get("sessionPlacement"))
                    }
                    if (extra.has("sessionKey") && !extra.has("sessionIDKey")) {
                        extra.add("sessionIDKey", extra.get("sessionKey"))
                    }

                    if (extra.size() > 0) {
                        add("extra", extra)
                        // Also set top-level keys for direct unmarshaling compatibility
                        for ((key, value) in extra.entrySet()) {
                            if (!has(key)) {
                                add(key, value)
                            }
                        }
                    }
                }
                streamSettings.add("xhttpSettings", xhttp)
            }
            "ws" -> {
                val ws = JsonObject().apply {
                    val rawPath = if (node?.path.isNullOrEmpty()) "/" else node?.path!!
                    val normalizedPath = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
                    addProperty("path", normalizedPath)
                    val hostVal = when {
                        !node?.host.isNullOrEmpty() -> node?.host
                        !node?.sni.isNullOrEmpty()  -> node?.sni
                        else                         -> node?.address
                    }
                    if (!hostVal.isNullOrEmpty()) {
                        addProperty("host", hostVal)
                    }
                }
                streamSettings.add("wsSettings", ws)
            }
            "httpupgrade" -> {
                val httpUpgrade = JsonObject().apply {
                    val rawPath = if (node?.path.isNullOrEmpty()) "/" else node?.path!!
                    val normalizedPath = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
                    addProperty("path", normalizedPath)
                    val hostVal = when {
                        !node?.host.isNullOrEmpty() -> node?.host
                        !node?.sni.isNullOrEmpty()  -> node?.sni
                        else                         -> node?.address
                    }
                    if (!hostVal.isNullOrEmpty()) {
                        addProperty("host", hostVal)
                    }
                }
                streamSettings.add("httpupgradeSettings", httpUpgrade)
            }
            "grpc" -> {
                val grpc = JsonObject().apply {
                    val serviceName = when {
                        node?.path.isNullOrBlank() -> "gun"
                        node?.path == "/" -> ""
                        else -> node.path
                    }
                    addProperty("serviceName", serviceName)
                    addProperty("multiMode", node?.mode.equals("multi", ignoreCase = true))
                    if (!node?.host.isNullOrBlank()) {
                        addProperty("authority", node.host)
                    }
                    addProperty("idle_timeout", 60)
                    addProperty("health_check_timeout", 20)
                }
                streamSettings.add("grpcSettings", grpc)
            }
            "kcp" -> if (rawNet == XdnsProfile.NETWORK) {
                // The full-profile policy restores any explicit mKCP and final mask settings.
                if (node != null && node.fullConfigJson.isNullOrBlank()) {
                    val mask = requireNotNull(XdnsProfile.linkMask(LinkParser.ParsedUri(node.rawLink), rawNet))
                    streamSettings.add("finalmask", mask)
                    streamSettings.add("kcpSettings", JsonObject().apply { addProperty("tti", 200) })
                }
            } else {
                val (headerType, seed) = LinkParser.extractKcpParams(node?.rawLink.orEmpty())
                val kcp = JsonObject().apply {
                    addProperty("mtu", 1350)
                    addProperty("tti", 20)
                    addProperty("uplinkCapacity", 5)
                    addProperty("downlinkCapacity", 20)
                    addProperty("congestion", false)
                    addProperty("readBufferSize", 2)
                    addProperty("writeBufferSize", 2)
                    add("header", JsonObject().apply {
                        addProperty("type", headerType.ifBlank { "none" })
                    })
                    if (seed.isNotEmpty()) {
                        addProperty("seed", seed)
                    }
                }
                streamSettings.add("kcpSettings", kcp)
            }
            "tcp" -> {
                // HTTP camouflage must agree with the peer's configured TCP header type.
                if (node != null && LinkParser.usesTcpHttpHeader(node)) {
                    val tcpSettings = JsonObject().apply {
                        val header = JsonObject().apply {
                            addProperty("type", "http")
                            val request = JsonObject().apply {
                                val version = "1.1"
                                addProperty("version", version)
                                addProperty("method", "GET")
                                val pathArr = JsonArray().apply {
                                    add(if (node?.path.isNullOrEmpty()) "/" else node?.path)
                                }
                                add("path", pathArr)
                                val headers = JsonObject().apply {
                                    if (!node?.host.isNullOrEmpty()) {
                                        val hostArr = JsonArray().apply { add(node.host) }
                                        add("Host", hostArr)
                                    }
                                    val ua = JsonArray().apply {
                                        add("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                                    }
                                    add("User-Agent", ua)
                                }
                                add("headers", headers)
                            }
                            add("request", request)
                        }
                        add("header", header)
                    }
                    streamSettings.add("tcpSettings", tcpSettings)
                }
            }
        }

        if (!effectiveDialerProxy.isNullOrBlank()) {
            val sockoptObj = streamSettings.getAsJsonObject("sockopt") ?: JsonObject().also {
                streamSettings.add("sockopt", it)
            }
            sockoptObj.addProperty("dialerProxy", effectiveDialerProxy)
        }

        // Mux settings (incompatible with xtls-rprx-vision flow)
        if (enableMux) {
            val hasVision = node?.flow?.contains("vision", ignoreCase = true) == true
            if (!hasVision) {
                val muxObj = JsonObject().apply {
                    addProperty("enabled", true)
                    addProperty("concurrency", muxConcurrency.coerceIn(1, 128))
                    addProperty("xudpConcurrency", muxConcurrency.coerceIn(1, 128))
                    addProperty("xudpProxyUDP443", "reject")
                }
                proxy.add("mux", muxObj)
            }
        }

        proxy.add("streamSettings", streamSettings)

        return proxy
    }
}
