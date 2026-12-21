package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LocalProxyCredentials

enum class ChainProxyMode(val id: String) {
    OFF("off"),
    LOCAL_SOCKS("local_socks"),
    IGARECK("igareck"),
    VPN_OVER_TOR("vpn_over_tor");

    companion object {
        fun fromId(raw: String?): ChainProxyMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

enum class HybridBypassEngine(val id: String) {
    AUTO("auto"),
    ROOT_NFQWS2("root_nfqws2"),
    ADB_NFQWS2("adb_nfqws2"),
    SOCKET_ZERO_ROOT("socket");

    companion object {
        fun fromId(raw: String?): HybridBypassEngine =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * Global frontal / chained proxy configuration:
 * - [ChainProxyMode.IGARECK]: built-in 3-tier Anti-DPI (Root nfqws2 / ADB nfqws2 / Zero-Root Socket).
 * - [ChainProxyMode.LOCAL_SOCKS]: routes VPN/probes/Tor through an external local SOCKS5 proxy.
 * - [ChainProxyMode.VPN_OVER_TOR]: connects to the active VPN server (including auto-balancer) and layers Tor on top of it (`VPN -> Tor`).
 */
data class ChainProxyConfig(
    val mode: ChainProxyMode = ChainProxyMode.OFF,
    val socksHost: String = DEFAULT_SOCKS_HOST,
    val socksPort: Int = DEFAULT_SOCKS_PORT,
    val socksUsername: String = "",
    val socksPassword: String = "",
    val excludedPackage: String = "",
    val forceIpv4Targets: Boolean = false,
    val engine: HybridBypassEngine = HybridBypassEngine.AUTO
) {
    val isActive: Boolean
        get() = when (mode) {
            ChainProxyMode.OFF -> false
            ChainProxyMode.LOCAL_SOCKS, ChainProxyMode.IGARECK -> isLocalSocksActive
            ChainProxyMode.VPN_OVER_TOR -> true
        }

    val isLocalSocksActive: Boolean
        get() = mode == ChainProxyMode.IGARECK ||
            mode == ChainProxyMode.LOCAL_SOCKS && socksHost.isNotBlank() && socksPort in 1..65535

    val isVpnOverTorActive: Boolean
        get() = mode == ChainProxyMode.VPN_OVER_TOR

    fun normalized(): ChainProxyConfig = copy(
        socksHost = socksHost.trim().ifEmpty { DEFAULT_SOCKS_HOST },
        socksPort = socksPort.coerceIn(1, 65535),
        socksUsername = socksUsername.trim(),
        excludedPackage = excludedPackage.trim()
    )

    fun localSocksOrNull(): ChainFrontOutbound.LocalSocks? {
        if (!isLocalSocksActive) return null
        if (mode == ChainProxyMode.IGARECK) {
            return IgareckRuntime.activeSocksEndpoint()
                ?: ChainFrontOutbound.LocalSocks(DEFAULT_SOCKS_HOST, IGARECK_SOCKS_PORT, forceIpv4Targets = true)
        }
        val n = normalized()
        return ChainFrontOutbound.LocalSocks(
            host = n.socksHost,
            port = n.socksPort,
            username = n.socksUsername,
            password = n.socksPassword,
            forceIpv4Targets = forceIpv4Targets
        )
    }

    fun resolveFrontOutbound(
        targetNode: ServerNode?,
        @Suppress("UNUSED_PARAMETER") allAvailableServers: List<ServerNode> = emptyList()
    ): ChainFrontOutbound? {
        if (!isLocalSocksActive || !supportsChainingAsTarget(targetNode)) return null
        return localSocksOrNull()
    }

    override fun toString(): String =
        "ChainProxyConfig(mode=$mode, host=$socksHost, port=$socksPort, hasAuth=${socksUsername.isNotEmpty() || socksPassword.isNotEmpty()}, excludedPackage=$excludedPackage)"

    companion object {
        const val DEFAULT_SOCKS_HOST = "127.0.0.1"
        const val DEFAULT_SOCKS_PORT = 1080
        const val IGARECK_SOCKS_PORT = 10980
        const val CHAIN_OUTBOUND_TAG = "chain-front"
        const val TOR_UPSTREAM_INBOUND_TAG = "tor-upstream-in"
        const val TOR_EXIT_OUTBOUND_TAG = "tor-exit"

        fun supportsChainingAsTarget(node: ServerNode?): Boolean {
            if (node == null) return false
            if (node.id == "splate-tor" || node.id == "splate-antidpi") return false
            val protocol = node.protocol.lowercase()
            return protocol !in setOf("amneziawg", "hysteria2", "hy2", "ssr", "mieru", "naive")
        }
    }
}

/** Resolved frontal outbound ready for XrayConfigGenerator. */
sealed interface ChainFrontOutbound {
    data class LocalSocks(
        val host: String,
        val port: Int,
        val username: String = "",
        val password: String = "",
        val forceIpv4Targets: Boolean = false
    ) : ChainFrontOutbound {
        init {
            require(host.isNotBlank()) { "SOCKS5 host cannot be blank" }
            require(port in 1..65535) { "SOCKS5 port must be in 1..65535" }
        }
    }
}

/**
 * Runtime loopback bridge parameters for `VPN -> Tor` mode inside a single Xray core:
 * - Tor connects through [upstreamPort] (`tor-upstream-in`) -> main VPN outbound (`proxy`).
 * - User traffic exits through [exitPort] (`tor-exit`) -> Tor's authenticated local SOCKS5 relay.
 */
data class VpnOverTorConfig(
    val upstreamPort: Int,
    val upstreamCredentials: LocalProxyCredentials,
    val exitPort: Int,
    val exitCredentials: LocalProxyCredentials
) {
    init {
        require(upstreamPort in 1..65535) { "Invalid Tor upstream port" }
        require(exitPort in 1..65535) { "Invalid Tor exit port" }
        require(upstreamPort != exitPort) { "Tor upstream and exit ports must differ" }
    }
}
