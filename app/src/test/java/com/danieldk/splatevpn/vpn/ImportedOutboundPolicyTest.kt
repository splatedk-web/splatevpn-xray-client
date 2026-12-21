package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.ServerNode
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class ImportedOutboundPolicyTest {
    private val node = ServerNode("id", "test", "trojan", "example.com", 443, uuid = "test-password", security = "tls")
    private val generator = XrayConfigGenerator()
    private val proxy = """{"protocol":"trojan","tag":"original","settings":{"servers":[{"address":"example.com","port":443,"password":"test-password"}]},"streamSettings":{"network":"tcp","security":"tls","sockopt":{"dialerProxy":"hop"}}} """.trim()

    @Test fun importsOnlyReachableChainAndRenamesItsReferences() {
        val raw = """{"outbounds":[$proxy,{"protocol":"freedom","tag":"hop"},{"protocol":"freedom","tag":"unused"}]}"""
        val config = JsonParser.parseString(generator.generateConfig(node.copy(fullConfigJson = raw), enableTlsFragment = true)).asJsonObject
        val outbounds = config.getAsJsonArray("outbounds").map { it.asJsonObject }
        assertEquals("import-hop", outbounds.first()["streamSettings"].asJsonObject["sockopt"].asJsonObject["dialerProxy"].asString)
        assertEquals("fragment", outbounds.first { it["tag"].asString == "import-hop" }["streamSettings"].asJsonObject["sockopt"].asJsonObject["dialerProxy"].asString)
        assertFalse(outbounds.any { it["tag"].asString == "unused" })
    }

    @Test fun rejectsCyclesAndMalformedProfilesInsteadOfSilentlyChangingProxy() {
        val raw = """{"outbounds":[$proxy,{"protocol":"freedom","tag":"hop","proxySettings":{"tag":"original"}}]}"""
        assertThrows(IllegalArgumentException::class.java) { generator.generateConfig(node.copy(fullConfigJson = raw)) }
        assertThrows(IllegalStateException::class.java) { generator.generateConfig(node.copy(fullConfigJson = "{}")) }
    }

    @Test fun lanSharingCanDisableAuthenticationWithoutExposingTheTunnelListener() {
        val config = JsonParser.parseString(generator.generateConfig(node, shareLan = true,
            lanAccess = LanAccess("192.168.43.1", "", "", authentication = false))).asJsonObject
        val inbounds = config.getAsJsonArray("inbounds").map { it.asJsonObject }
        assertEquals("127.0.0.1", inbounds.first()["listen"].asString)
        inbounds.drop(1).forEach {
            assertEquals("192.168.43.1", it["listen"].asString)
            assertFalse(it.getAsJsonObject("settings").has("accounts"))
            if (it["protocol"].asString == "socks") assertEquals("noauth", it.getAsJsonObject("settings")["auth"].asString)
        }
    }

    @Test fun lanSharingRequiresCredentialsAndLeavesTunnelOnLoopback() {
        assertThrows(IllegalArgumentException::class.java) { generator.generateConfig(node, shareLan = true) }
        val config = JsonParser.parseString(generator.generateConfig(node, shareLan = true,
            lanAccess = LanAccess("192.168.43.1", "splate", "test-password"))).asJsonObject
        val inbounds = config.getAsJsonArray("inbounds").map { it.asJsonObject }
        assertEquals("127.0.0.1", inbounds.first()["listen"].asString)
        assertEquals("noauth", inbounds.first()["settings"].asJsonObject["auth"].asString)
        assertEquals(2, inbounds.drop(1).size)
        inbounds.drop(1).forEach {
            assertEquals("192.168.43.1", it["listen"].asString)
            assertEquals("test-password", it["settings"].asJsonObject["accounts"].asJsonArray[0].asJsonObject["pass"].asString)
        }
        assertThrows(IllegalArgumentException::class.java) { LanAccess("0.0.0.0", "splate", "test-password") }
    }

    @Test fun rejectsAllowInsecureTlsInPrimaryAndSecondaryImportedProfiles() {
        val insecureBool = """{"outbounds":[{"protocol":"trojan","tag":"p","settings":{"servers":[{"address":"example.com","port":443,"password":"pw"}]},"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"allowInsecure":true}}}]}"""
        val insecureString = """{"outbounds":[{"protocol":"trojan","tag":"p","settings":{"servers":[{"address":"example.com","port":443,"password":"pw"}]},"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"allowInsecure":"true"}}}]}"""
        val insecureXhttpDownload = """{"outbounds":[{"protocol":"vless","tag":"p","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"none"}]}]},"streamSettings":{"network":"xhttp","security":"tls","xhttpSettings":{"extra":{"downloadSettings":{"tlsSettings":{"allowInsecure":true}}}}}}]}"""
        assertThrows(IllegalArgumentException::class.java) {
            generator.generateConfig(node.copy(fullConfigJson = insecureBool))
        }
        assertThrows(IllegalArgumentException::class.java) {
            generator.generateConfig(node.copy(fullConfigJson = insecureString))
        }
        assertThrows(IllegalArgumentException::class.java) {
            generator.generateConfig(node.copy(fullConfigJson = insecureXhttpDownload))
        }
        val secondary = node.copy(id = "sec-1", fullConfigJson = insecureBool)
        val rule = com.danieldk.splatevpn.data.AdvancedRouteRule(
            id = "r1",
            name = "Secondary insecure",
            domains = listOf("example.org"),
            outbound = "proxy",
            targetServerId = "sec-1"
        )
        assertThrows(IllegalArgumentException::class.java) {
            generator.generateConfig(node, advancedRules = listOf(rule), allAvailableServers = listOf(node, secondary))
        }
    }

    @Test fun secondaryImportedServerEnforcesXDriveLocalPolicyAndIsolatesChainTags() {
        val localXDrive = """{"outbounds":[{"protocol":"vless","tag":"proxy","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"00000000-0000-0000-0000-000000000000","encryption":"mlkem768x25519plus.native.0rtt.key"}]}]},"streamSettings":{"network":"xdrive","xdriveSettings":{"service":"local"}}}]}"""
        val secondaryBad = node.copy(id = "sec-local", fullConfigJson = localXDrive)
        val ruleBad = com.danieldk.splatevpn.data.AdvancedRouteRule(
            id = "r2",
            name = "Secondary xdrive local",
            domains = listOf("example.org"),
            outbound = "proxy",
            targetServerId = "sec-local"
        )
        assertThrows(IllegalArgumentException::class.java) {
            generator.generateConfig(node, advancedRules = listOf(ruleBad), allAvailableServers = listOf(node, secondaryBad))
        }

        val chainedRaw = """{"outbounds":[$proxy,{"protocol":"freedom","tag":"hop"}]}"""
        val secondaryGood = node.copy(id = "sec-chain", fullConfigJson = chainedRaw)
        val ruleGood = com.danieldk.splatevpn.data.AdvancedRouteRule(
            id = "r3",
            name = "Secondary chain",
            domains = listOf("example.org"),
            outbound = "proxy",
            targetServerId = "sec-chain"
        )
        val config = JsonParser.parseString(
            generator.generateConfig(node, advancedRules = listOf(ruleGood), allAvailableServers = listOf(node, secondaryGood))
        ).asJsonObject
        val outbounds = config.getAsJsonArray("outbounds").map { it.asJsonObject }
        val secondaryOutbound = outbounds.first { it["tag"].asString == "dedicated-server-sec-chain" }
        assertEquals(
            "import-dedicated-server-sec-chain-hop",
            secondaryOutbound.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString
        )
        assertTrue(outbounds.any { it["tag"].asString == "import-dedicated-server-sec-chain-hop" })
    }

    @Test fun lanSocksDnsIsInterceptedAndPublicResolversNeverBypassTunnelOnPort53() {
        val config = JsonParser.parseString(
            generator.generateConfig(
                node = node,
                mode = "global",
                routingRegion = "ru",
                shareLan = true,
                lanAccess = LanAccess("192.168.43.1", "splate", "test-password")
            )
        ).asJsonObject
        val rules = config.getAsJsonObject("routing").getAsJsonArray("rules").map { it.asJsonObject }
        val dnsIntercept = rules.first { it["outboundTag"]?.asString == "dns-out" && it["port"]?.asString == "53" }
        val inboundTags = dnsIntercept.getAsJsonArray("inboundTag").map { it.asString }
        assertTrue(inboundTags.contains("socks-in"))
        assertTrue(inboundTags.contains("socks-lan"))

        val directPort53Ips = rules
            .filter { it["outboundTag"]?.asString == "direct" && it["port"]?.asString == "53" }
            .flatMap { it.getAsJsonArray("ip")?.map { ip -> ip.asString }.orEmpty() }
        assertFalse(directPort53Ips.contains("8.8.8.8"))
        assertFalse(directPort53Ips.contains("1.1.1.1"))
        assertFalse(directPort53Ips.contains("172.65.9.208"))
        assertFalse(directPort53Ips.contains("77.88.8.8"))
    }
}
