package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ChainProxyMode
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.TorConfigParser
import com.danieldk.splatevpn.data.TorSettings
import com.danieldk.splatevpn.data.VpnOverTorConfig
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChainProxyConfigTest {
    private val generator = XrayConfigGenerator()

    private val vlessNode = ServerNode(
        id = "node-main",
        name = "Main VLESS",
        protocol = "vless",
        address = "vpn.example.com",
        port = 443,
        uuid = "00000000-0000-0000-0000-000000000001",
        network = "tcp",
        security = "reality",
        sni = "www.google.com",
        publicKey = "test-public-key"
    )

    @Test
    fun localSocksChainWiresDialerProxyAndDisablesXrayFragment() {
        val front = ChainFrontOutbound.LocalSocks(host = "127.0.0.1", port = 1080)
        val root = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode,
                enableTlsFragment = true,
                chainFront = front
            )
        ).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }

        val proxy = outbounds.first { it["tag"].asString == "proxy" }
        assertEquals(
            ChainProxyConfig.CHAIN_OUTBOUND_TAG,
            proxy.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )

        val chainFront = outbounds.first { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG }
        assertEquals("socks", chainFront["protocol"].asString)
        val server = chainFront.getAsJsonObject("settings").getAsJsonArray("servers")[0].asJsonObject
        assertEquals("127.0.0.1", server["address"].asString)
        assertEquals(1080, server["port"].asInt)
        assertFalse(server.has("users"))

        // Local AntiDPI SOCKS5 handles DPI bypass; Xray fragment outbound must not be emitted.
        assertFalse(outbounds.any { it["tag"].asString == "fragment" })
    }

    @Test
    fun localSocksChainIncludesOptionalCredentials() {
        val front = ChainFrontOutbound.LocalSocks(
            host = "127.0.0.1",
            port = 1080,
            username = "alice",
            password = "secret"
        )
        val root = JsonParser.parseString(
            generator.generateTestConfig(node = vlessNode, socksPort = 25001, chainFront = front)
        ).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        val chainFront = outbounds.first { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG }
        val server = chainFront.getAsJsonObject("settings").getAsJsonArray("servers")[0].asJsonObject
        val user = server.getAsJsonArray("users")[0].asJsonObject
        assertEquals("alice", user["user"].asString)
        assertEquals("secret", user["pass"].asString)
    }

    @Test
    fun vpnOverTorRoutesTorUpstreamToVpnAndUserTrafficToTorExit() {
        val upstreamCreds = LocalProxyCredentials("torup", "upsecret")
        val exitCreds = LocalProxyCredentials("torexit", "exitsecret")
        val vpnOverTor = VpnOverTorConfig(
            upstreamPort = 31001,
            upstreamCredentials = upstreamCreds,
            exitPort = 31002,
            exitCredentials = exitCreds
        )
        val root = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode,
                mode = "global",
                vpnOverTor = vpnOverTor
            )
        ).asJsonObject

        // 1. Dedicated authenticated inbound for Tor's upstream traffic
        val inbounds = root.getAsJsonArray("inbounds").map { it.asJsonObject }
        val torUpstreamIn = inbounds.first { it["tag"].asString == ChainProxyConfig.TOR_UPSTREAM_INBOUND_TAG }
        assertEquals(31001, torUpstreamIn["port"].asInt)
        assertEquals("socks", torUpstreamIn["protocol"].asString)
        val userInbound = inbounds.first { it["tag"].asString == "socks-in" }
        val overrides = userInbound.getAsJsonObject("sniffing").getAsJsonArray("destOverride").map { it.asString }
        assertTrue("fakedns" in overrides)

        // 2. Tor exit outbound with targetStrategy=AsIs and auth
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        val torExit = outbounds.first { it["tag"].asString == ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG }
        assertEquals("socks", torExit["protocol"].asString)
        assertEquals("AsIs", torExit["targetStrategy"].asString)
        val server = torExit.getAsJsonObject("settings").getAsJsonArray("servers")[0].asJsonObject
        assertEquals("127.0.0.1", server["address"].asString)
        assertEquals(31002, server["port"].asInt)
        assertEquals("torexit", server.getAsJsonArray("users")[0].asJsonObject["user"].asString)

        // 3. FakeDNS enabled for .onion resolution
        assertTrue(root.has("fakedns"))
        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        assertTrue(dnsServers.any { it.isJsonPrimitive && it.asString == "fakedns" })

        // 4. Routing: rule 0 sends tor-upstream-in strictly to VPN `proxy`; user traffic exits via `tor-exit` (UDP blocked)
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val firstRule = rules.first()
        assertEquals("proxy", firstRule["outboundTag"].asString)
        assertEquals(ChainProxyConfig.TOR_UPSTREAM_INBOUND_TAG, firstRule.getAsJsonArray("inboundTag")[0].asString)

        val lastRule = rules.last()
        assertEquals(ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG, lastRule["outboundTag"].asString)
        assertEquals("tcp", lastRule["network"].asString)
        assertTrue(rules.any { it["network"]?.asString == "udp" && it["outboundTag"]?.asString == "block" })
    }

    @Test
    fun importedJsonChainAttachesChainFrontToTerminalHop() {
        val raw = """
            {
              "outbounds": [
                {
                  "protocol": "trojan",
                  "tag": "main",
                  "settings": {"servers": [{"address": "vpn.example.com", "port": 443, "password": "pw"}]},
                  "streamSettings": {"network": "tcp", "security": "tls", "sockopt": {"dialerProxy": "mid"}}
                },
                {
                  "protocol": "trojan",
                  "tag": "mid",
                  "settings": {"servers": [{"address": "mid.example.com", "port": 443, "password": "pw2"}]},
                  "streamSettings": {"network": "tcp", "security": "tls"}
                }
              ]
            }
        """.trimIndent()
        val front = ChainFrontOutbound.LocalSocks("127.0.0.1", 1080)
        val root = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode.copy(fullConfigJson = raw),
                enableTlsFragment = true,
                chainFront = front
            )
        ).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }

        val proxy = outbounds.first { it["tag"].asString == "proxy" }
        assertEquals(
            "import-mid",
            proxy.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
        val mid = outbounds.first { it["tag"].asString == "import-mid" }
        assertEquals(
            ChainProxyConfig.CHAIN_OUTBOUND_TAG,
            mid.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
        assertNotNull(outbounds.firstOrNull { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG })
    }

    @Test
    fun skipsUnsupportedTargetsForLocalSocks() {
        val socksConfig = ChainProxyConfig(mode = ChainProxyMode.LOCAL_SOCKS)
        val hy2Node = vlessNode.copy(id = "hy2", protocol = "hysteria2")
        val awgNode = vlessNode.copy(id = "awg", protocol = "amneziawg")
        val torNode = vlessNode.copy(id = "splate-tor", protocol = "socks")
        assertNull(socksConfig.resolveFrontOutbound(hy2Node, emptyList()))
        assertNull(socksConfig.resolveFrontOutbound(awgNode, emptyList()))
        assertNull(socksConfig.resolveFrontOutbound(torNode, emptyList()))
    }

    @Test
    fun perAppRoutingExcludesChainAppEvenInGlobalMode() {
        val plan = PerAppRoutingPlan.resolve(
            global = false,
            mode = "exclude",
            packages = setOf("com.igareck.antidpi"),
            ownPackage = "com.danieldk.splatevpn",
            installed = { true }
        )
        assertTrue("com.igareck.antidpi" in plan.excluded)
        assertTrue("com.danieldk.splatevpn" in plan.excluded)
        assertTrue(plan.allowed.isEmpty())
    }

    @Test
    fun torConfigIncludesSocks5ProxyWhenAntiDpiLocalSocksActive() {
        val socks = ChainProxyConfig(
            mode = ChainProxyMode.LOCAL_SOCKS,
            socksHost = "127.0.0.1",
            socksPort = 1080,
            socksUsername = "u1",
            socksPassword = "p1"
        ).localSocksOrNull()
        assertNotNull(socks)
        val torrc = TorConfigParser.buildTorrc(
            settings = TorSettings(useBridges = false),
            transports = emptyMap(),
            upstreamSocks = socks
        )
        assertTrue(torrc.contains("Socks5Proxy 127.0.0.1:1080"))
        assertTrue(torrc.contains("Socks5ProxyUsername u1"))
        assertTrue(torrc.contains("Socks5ProxyPassword p1"))
    }

    @Test
    fun directSmartDnsAndProbeRouteThroughAntiDpiSocksWhenActive() {
        val front = ChainFrontOutbound.LocalSocks("127.0.0.1", 1080)
        val root = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode,
                bypassAi = true,
                aiRoutingMode = "dns_ai",
                aiTlsFragment = true,
                chainFront = front
            )
        ).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds").map { it.asJsonObject }
        val aiDirect = outbounds.first { it["tag"].asString == "ai-direct" }
        assertEquals(
            ChainProxyConfig.CHAIN_OUTBOUND_TAG,
            aiDirect.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
        assertFalse(aiDirect.getAsJsonObject("settings").has("fragment"))

        val probeRoot = JsonParser.parseString(
            generator.generateAiDnsProbeConfig(
                providerKey = "dns_ai",
                fragment = true,
                socksPort = 25100,
                chainFront = front
            )
        ).asJsonObject
        val probeOutbounds = probeRoot.getAsJsonArray("outbounds").map { it.asJsonObject }
        val aiProbe = probeOutbounds.first { it["tag"].asString == "ai-probe" }
        assertEquals(
            ChainProxyConfig.CHAIN_OUTBOUND_TAG,
            aiProbe.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
        assertNotNull(probeOutbounds.firstOrNull { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG })
    }

    @Test
    fun igareckChainFrontForcesIpv4ResolutionBeforeSocksConnect() {
        val igareckConfig = ChainProxyConfig(mode = ChainProxyMode.IGARECK)
        val front = igareckConfig.resolveFrontOutbound(vlessNode) as ChainFrontOutbound.LocalSocks
        assertTrue(front.forceIpv4Targets)

        val testRoot = JsonParser.parseString(
            generator.generateTestConfig(node = vlessNode, socksPort = 25002, chainFront = front)
        ).asJsonObject
        val testOutbounds = testRoot.getAsJsonArray("outbounds").map { it.asJsonObject }
        val testProxy = testOutbounds.first { it["tag"].asString == "proxy" }
        val testChain = testOutbounds.first { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG }
        assertEquals(
            "ForceIPv4",
            testProxy.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["domainStrategy"].asString
        )
        assertEquals("ForceIPv4", testChain["targetStrategy"].asString)

        val batchRoot = JsonParser.parseString(
            generator.generateBatchTestConfig(
                entries = listOf(
                    XrayConfigGenerator.BatchProbeEntry(
                        node = vlessNode,
                        socksPort = 25003,
                        localProxyAccess = LocalProxyCredentials("u", "p"),
                        chainFront = front
                    )
                )
            )
        ).asJsonObject
        val batchOutbounds = batchRoot.getAsJsonArray("outbounds").map { it.asJsonObject }
        val batchProxy = batchOutbounds.first { it["tag"].asString == "proxy-batch-0" }
        val batchChain = batchOutbounds.first { it["tag"].asString == ChainProxyConfig.CHAIN_OUTBOUND_TAG }
        assertEquals(
            "ForceIPv4",
            batchProxy.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["domainStrategy"].asString
        )
        assertEquals("ForceIPv4", batchChain["targetStrategy"].asString)
    }

    @Test
    fun smartDnsDohRoutesThroughAntiDpiEvenWhenAiFragmentIsDisabled() {
        val front = ChainFrontOutbound.LocalSocks("127.0.0.1", 1080)
        // Production Anti-DPI case: AiDnsAutoSelector sets aiTlsFragment = false when LocalSocks is active.
        val root = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode,
                bypassAi = true,
                aiRoutingMode = "dns_ai",
                aiDnsProvider = "malw_gateway",
                aiTlsFragment = false,
                chainFront = front
            )
        ).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val dohRule = rules.first {
            it.getAsJsonArray("domain")?.any { d -> d.asString == "full:5u35p8m9i7.cloudflare-gateway.com" } == true
        }
        assertEquals("ai-direct", dohRule["outboundTag"].asString)

        // General SmartDNS in smart_ru mode without AI bypass also routes DoH through Anti-DPI.
        val generalRoot = JsonParser.parseString(
            generator.generateConfig(
                node = vlessNode,
                mode = "smart_ru",
                bypassAi = false,
                dnsProvider = "malw",
                chainFront = front
            )
        ).asJsonObject
        val generalRules = generalRoot.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val generalDohRule = generalRules.first {
            it.getAsJsonArray("domain")?.any { d -> d.asString == "full:dns.malw.link" } == true
        }
        assertEquals("smartdns-antidpi", generalDohRule["outboundTag"].asString)
        val generalAntiDpiOutbound = generalRoot.getAsJsonArray("outbounds").map { it.asJsonObject }
            .first { it["tag"].asString == "smartdns-antidpi" }
        assertEquals(
            ChainProxyConfig.CHAIN_OUTBOUND_TAG,
            generalAntiDpiOutbound.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
    }
}
