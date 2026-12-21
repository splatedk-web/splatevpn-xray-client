package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder

class XdnsProfileTest {
    private val mask = """{"udp":[{"type":"xdns","settings":{"domains":[{"names":["t.example.test"]}],"resolvers":[{"addrs":["udp://192.0.2.53:53"]}]}}]}"""
    private val base = "vless://11111111-1111-4111-8111-111111111111@192.0.2.2:443"
    private fun link(type: String = "kcp", fm: String = mask) = "$base?type=$type&fm=${URLEncoder.encode(fm, "UTF-8")}#Test"
    private val generator = XrayConfigGenerator()

    private fun stream(config: String) = JsonParser.parseString(config).asJsonObject.getAsJsonArray("outbounds")
        .first { it.asJsonObject["tag"].asString == "proxy" }.asJsonObject.getAsJsonObject("streamSettings")

    @Test fun linkConfigIsUsedInVpnAndRealDelay() {
        val node = requireNotNull(LinkParser.parse(link()))
        assertEquals("xdns", node.network)
        assertEquals("none", node.security)
        assertTrue(node.usesUdpTransport)
        for (config in listOf(generator.generateConfig(node), generator.generateTestConfig(node, 10808))) {
            val stream = stream(config)
            assertEquals("kcp", stream["network"].asString)
            assertEquals(JsonParser.parseString(mask), stream["finalmask"])
            assertEquals(200, stream.getAsJsonObject("kcpSettings")["tti"].asInt)
        }
    }

    @Test fun sharesLongLinksWithoutDroppingMask() {
        val names = (1..28).joinToString(",") { "\"$it-${"x".repeat(50)}.example.test\"" }
        val longMask = mask.replace("\"t.example.test\"", names)
        assertTrue(link(fm = longMask).length > 1500)
        val node = requireNotNull(LinkParser.parse(link(fm = longMask)))
        val shared = requireNotNull(LinkParser.parse(LinkParser.toShareLink(node.copy(name = "Renamed"))))
        assertEquals("Renamed", shared.name)
        assertTrue(SubscriptionNodeMerger.sameConnection(node, shared))
        val other = requireNotNull(LinkParser.parse(link(fm = mask.replace("192.0.2.53", "192.0.2.54"))))
        assertFalse(SubscriptionNodeMerger.sameConnection(node, other))
        assertNotEquals(ServerCleanupEngine.canonicalEndpointKey(node), ServerCleanupEngine.canonicalEndpointKey(other))
    }

    @Test fun importsFullJsonWithExplicitKcpSettings() {
        val config = """{"outbounds":[{"tag":"origin","protocol":"vless","settings":{"vnext":[{"address":"192.0.2.2","port":53,"users":[{"id":"11111111-1111-4111-8111-111111111111","encryption":"none"}]}]},"streamSettings":{"method":"mkcp","security":"none","kcpSettings":{"tti":100},"finalmask":$mask}}]}"""
        val node = LinkParser.parseBatch(config).single()
        assertEquals("xdns", node.network)
        val probe = stream(generator.generateTestConfig(node, 10808))
        assertEquals(JsonParser.parseString(mask), probe["finalmask"])
        assertEquals(100, probe.getAsJsonObject("kcpSettings")["tti"].asInt)
        val shared = LinkParser.parseBatch(LinkParser.toShareLink(node.copy(name = "Renamed"))).single()
        assertEquals("Renamed", shared.name)
        assertEquals("xdns", shared.network)
        val invalid = config.replace("mkcp", "xhttp")
        assertEquals("xdns", LinkParser.parseBatch("[$invalid,$config]").single().network)
    }

    @Test fun rejectsMissingOrMismatchedMask() {
        assertNull(LinkParser.parse("$base?type=xdns"))
        assertNull(LinkParser.parse(link(fm = "{}").replace("type=kcp", "type=xdns")))
        assertNull(LinkParser.parse(link(type = "xhttp")))
        assertNull(LinkParser.parse(link(fm = mask.replace("udp://192.0.2.53:53", ""))))
        assertNull(LinkParser.parse(link(fm = mask.replace("addrs", "tlsConfig\":{\"allowInsecure\":true},\"addrs"))))
        assertEquals("xhttp", LinkParser.parse("$base?type=xhttp")?.network)
        assertEquals("kcp", LinkParser.parse("$base?type=kcp")?.network)
    }
}
