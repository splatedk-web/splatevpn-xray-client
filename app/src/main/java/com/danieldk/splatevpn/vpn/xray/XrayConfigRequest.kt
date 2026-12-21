package com.danieldk.splatevpn.vpn.xray

import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.AdvancedRouteRule
import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.VpnOverTorConfig
import com.danieldk.splatevpn.vpn.AppIdentityAccess
import com.danieldk.splatevpn.vpn.LanAccess
import com.danieldk.splatevpn.vpn.LocalProxyCredentials
import com.google.gson.JsonObject

data class XrayConfigRequest(
    val node: ServerNode?,
    val mode: String = "smart_ru",
    val enableSniffing: Boolean = true,
    val routeOnlySniffing: Boolean = false,
    val blockQuic: Boolean = true,
    val blockIpv6: Boolean = true,
    val adBlocker: Boolean = true,
    val dnsProvider: String = "cloudflare",
    val customDohUrl: String = "",
    val isFakeDns: Boolean = false,
    val xhttpModeOverride: String = "auto",
    val bypassAi: Boolean = true,
    val aiRoutingMode: String = "dns_ai",
    val customRoutes: List<Pair<String, String>> = emptyList(),
    val enableTlsFragment: Boolean = false,
    val tlsFragmentLength: String = "100-200",
    val tlsFragmentInterval: String = "10-20",
    val tlsFragmentPackets: String = "tlshello",
    val enableMux: Boolean = false,
    val muxConcurrency: Int = 8,
    val shareLan: Boolean = false,
    val lanHttpPort: Int = SplateConstants.XRAY_LAN_HTTP_PORT,
    val aiDnsProvider: String = "dns_ai",
    val aiTlsFragment: Boolean = false,
    val adBlockMatcher: String? = null,
    val adBlockAllowlist: List<String> = emptyList(),
    val adTrackerCategories: com.danieldk.splatevpn.data.AdTrackerCategories = com.danieldk.splatevpn.data.AdTrackerCategories(),
    val lanAccess: LanAccess? = null,
    val routingRegion: String = "ru",
    val diagnosticLogging: Boolean = node?.security.equals("reality", ignoreCase = true) || !node?.publicKey.isNullOrBlank(),
    val dnsProbePort: Int? = null,
    val dnsCheckCredentials: LocalProxyCredentials? = null,
    val localProxyAccess: LocalProxyCredentials? = null,
    val subscriptionRules: List<JsonObject> = emptyList(),
    val advancedRules: List<AdvancedRouteRule> = emptyList(),
    val appIdentityAccess: AppIdentityAccess? = null,
    val allAvailableServers: List<ServerNode> = emptyList(),
    val tlsMixedSni: Boolean = false,
    val socksPort: Int = SplateConstants.XRAY_SOCKS_PORT,
    val chainFront: ChainFrontOutbound? = null,
    val vpnOverTor: VpnOverTorConfig? = null,
    val aiEgressNode: ServerNode? = null,
    val videoEgressNode: ServerNode? = null,
    val discordEgressNode: ServerNode? = null,
    val telegramEgressNode: ServerNode? = null,
    val streamingEgressNode: ServerNode? = null,
    val warpOutNode: ServerNode? = null,
    val hotStandbyNodes: List<ServerNode> = emptyList(),
    val statsApiPort: Int? = null,
    val egressDns: Map<String, String> = emptyMap()
)

data class GeneratedXrayConfig(
    val json: String,
    val root: JsonObject,
    val socksPort: Int,
    val dnsProbePort: Int?
) {
    fun routingRulesJson(): String =
        root.getAsJsonObject("routing")?.getAsJsonArray("rules")?.toString() ?: "[]"

    fun proxySummary(isJsonSource: Boolean): String {
        fun JsonObject.str(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
        val proxy = root.getAsJsonArray("outbounds")
            ?.firstOrNull { it.isJsonObject && it.asJsonObject.str("tag") == "proxy" }
            ?.asJsonObject
        val stream = proxy?.get("streamSettings")?.takeIf { it.isJsonObject }?.asJsonObject
        val reality = stream?.get("realitySettings")?.takeIf { it.isJsonObject }?.asJsonObject
        val muxEnabled = proxy?.get("mux")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        val dialer = stream?.get("sockopt")?.takeIf { it.isJsonObject }?.asJsonObject?.str("dialerProxy")
        val chainPart = if (!dialer.isNullOrBlank()) ", Dialer=$dialer" else ""
        return "Источник=${if (isJsonSource) "JSON" else "параметры узла"}, " +
            "Протокол=${proxy?.str("protocol")}, " +
            "Транспорт=${stream?.str("network") ?: "tcp"}, " +
            "Безопасность=${stream?.str("security") ?: "none"}, " +
            "Fingerprint=${reality?.str("fingerprint") ?: "default"}, " +
            "REALITY-key=${reality?.has("publicKey") == true || reality?.has("password") == true}, " +
            "Mux=$muxEnabled$chainPart"
    }
}
