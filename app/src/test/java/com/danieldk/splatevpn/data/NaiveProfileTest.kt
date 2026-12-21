package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import org.junit.Assert.*
import org.junit.Test

class NaiveProfileTest {
    @Test fun importShareAndGenerateIsolatedProxy() {
        val link = "naive+https://user%40x:p%3Aa%2B%2F@example.org:8443?extra-headers=X-Test%3A%20yes#%D0%A2%D0%B5%D1%81%D1%82"
        val node = requireNotNull(LinkParser.parse(link, "sub", "Demo"))
        assertEquals("Тест", node.name)
        assertEquals("naive", node.protocol)
        assertEquals("sub", node.subId)
        assertFalse(node.usesUdpTransport)
        val shared = LinkParser.toShareLink(node.copy(name = "New name"))
        val copy = requireNotNull(LinkParser.parse(shared))
        assertEquals("New name", copy.name)
        assertTrue(SubscriptionNodeMerger.sameConnection(node, copy))
        val config = NaiveProfile.config(shared, 23345, "local", "token")
        assertEquals("socks://local:token@127.0.0.1:23345", config["listen"].asString)
        assertEquals("https://user%40x:p%3Aa%2B%2F@example.org:8443", config["proxy"].asString)
        assertEquals("X-Test: yes", config["extra-headers"].asString)
        assertFalse(DiagnosticRedactor.redact(link).contains("user"))
        assertTrue(XrayConfigGenerator().generateTestConfig(node, 10808).contains("splate-naive"))
        assertFalse(MultiEgressConfig.isXrayCompatible(node))
        assertFalse(ChainProxyConfig.supportsChainingAsTarget(node))
    }

    @Test fun allowsIpv6QuicAndSubscriptions() {
        val q = "naive+quic://u:p@[2001:db8::1]:9443#QUIC"
        val node = requireNotNull(LinkParser.parse(q))
        assertTrue(node.usesUdpTransport)
        assertEquals(q, LinkParser.toShareLink(node))
        val decoded = LinkParser.parseBatch("naive://u:p@example.org\n$q")
        assertEquals(2, decoded.size)
        assertEquals(443, decoded[0].port)
        assertEquals(2, ServerCleanupEngine.extractProxyLinksFromPost("test $q and naive+https://demo.example:443").size)
        assertEquals("naive", LinkParser.parseBatch("""{"outbounds":[{"type":"naive","tag":"Test","server":"example.org","server_port":443,"username":"u","password":"p"}]}""").single().protocol)
        val native = LinkParser.parseBatch("""{"listen":"socks://0.0.0.0:9999","proxy":"https://u:p@example.org","log":"/tmp/test"}""").single()
        val config = NaiveProfile.config(native.rawLink, 10808, "a", "b")
        assertFalse(config.has("log"))
        assertFalse(config.toString().contains("0.0.0.0"))
    }

    @Test fun nativeProxyOnlyAndExtraHeadersWithExistingQuery() {
        val single = LinkParser.parseBatch("""{"proxy":"quic://user:p@example.org"}""").single()
        assertTrue(single.usesUdpTransport)
        val node = LinkParser.parseBatch("""{"proxy":"https://example.org?foo=bar","extra-headers":"X-Test: yes"}""").single()
        assertEquals("X-Test: yes", NaiveProfile.config(node.rawLink, 10808, "user", "token")["extra-headers"].asString)
    }

    @Test fun invalidLinksDoNotBecomeDirectRoutes() {
        for (link in listOf("naive+http://u:p@example.org", "naive+quic://", "naive://x:0",
            "naive+https://u:%0A@example.org", "naive://example.org/path",
            "naive://example.org?extra-headers=Host%3A%20other", "naive://example.org?extra-headers=X%3A%201%0AInjected")) {
            assertNull(link, LinkParser.parse(link))
        }
    }
}
