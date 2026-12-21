package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.Base64

class ExtendedFeaturesTest {
    private val sub = SubscriptionEntity("id", "Demo", "https://a.example/sub", totalBytes = 1000)
    private fun b64(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())
    private fun response(body: String) = SubscriptionResponse(200, body, Headers.Builder().build())

    @Test fun thresholdsIncludeBothDirectionsAndNeverOverflow() {
        fun quota(up: Long, down: Long, total: Long = 1000) =
            subscriptionThresholds(sub.copy(uploadBytes = up, downloadBytes = down, totalBytes = total), 1).quota
        assertEquals(0, quota(49, 750))
        assertEquals(80, quota(50, 750))
        assertEquals(80, quota(250, 699))
        assertEquals(95, quota(250, 700))
        assertEquals(95, quota(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(0, quota(1, 1, 0))
        assertEquals(0, quota(3, 0, 4))
    }

    @Test fun onlyWarnInFinalThreeDays() {
        val exp = sub.copy(expireTimestamp = 500000)
        assertEquals(0, subscriptionThresholds(exp, 500000 - 259201).expiry)
        assertEquals(1, subscriptionThresholds(exp, 500000 - 259200).expiry)
        assertEquals(2, subscriptionThresholds(exp, 500000).expiry)
        assertEquals(0, subscriptionThresholds(sub, 500000).expiry)
    }

    @Test fun fallbacksFromHeadersBodyAndImportFragment() {
        val backup = "https://b.example/sub?q=a%2Bb"
        val header = response("#fallback-url: https://other.example/").copy(headers = Headers.Builder().add("fallback-url", backup).build())
        assertEquals(backup, SubscriptionMetadata.from(header).fallbackUrl)
        val meta = SubscriptionMetadata.from(response(b64("#fallback-url: $backup\nssr://test")))
        assertEquals(backup, SubscriptionMetadata.decode(meta.encode()).fallbackUrl)
        assertEquals(backup, SubscriptionMetadata.fragmentFallback("https://a.example/sub#Test?fallback-url=https%3A%2F%2Fb.example%2Fsub%3Fq%3Da%252Bb"))
        for (url in listOf("http://b.example/", "https://127.0.0.1/", "https://[::1]/", "https://u:p@b.example/", "file:///b", "https://192.168.1.1/")) {
            assertEquals("", SubscriptionMetadata.safeFallback(url))
        }
    }

    @Test fun fallbackUsesOriginalRouteAndHonorsTerminalFailures() = runBlocking {
        val backup = "https://b.example/sub"
        for (error in listOf(IOException(), SubscriptionDowngradeException(), javax.net.ssl.SSLPeerUnverifiedException("bad"), SubscriptionHttpException(403))) {
            val seen = mutableListOf<String>()
            val loader = SubscriptionSourceLoader(fetch = { url, _, vpn ->
                assertTrue(vpn)
                seen += url
                if (url == sub.url) throw error
                response("node")
            }, candidates = { listOf(it, backup) })
            val loaded = runCatching { loader.load(sub.url, true) { listOf(it.content) } }
            if (error.javaClass == IOException::class.java) {
                assertTrue(loaded.getOrThrow().usedFallback)
                assertEquals(listOf(sub.url, backup), seen)
            } else {
                assertTrue(loaded.isFailure)
                assertFalse(backup in seen)
            }
        }
    }

    @Test fun ssrAndMieruRoundTripIntoIsolatedOutbounds() {
        val ssr = "ssr://" + b64("example.org:1234:auth_sha1_v4:aes-256-cfb:tls1.2_ticket_auth:" +
            b64("secret") + "/?remarks=" + b64("Тест") + "&protoparam=" + b64("5:abc"))
        val simple = "mierus://hello:p%40ss@example.org?profile=QA&port=443-445&protocol=UDP&multiplexing=MULTIPLEXING_LOW"
        for (link in listOf(ssr, simple)) {
            val node = requireNotNull(LinkParser.parse(link))
            assertFalse(MultiEgressConfig.isXrayCompatible(node))
            val share = LinkParser.toShareLink(node)
            val next = requireNotNull(LinkParser.parse(share))
            assertEquals(node.name, next.name)
            assertEquals(node.uuid, next.uuid)
            val proxy = ExtendedProxy.proxy(share)
            if (link == ssr) {
                assertEquals("Тест", node.name)
                assertEquals("5:abc", proxy["protocol-param"].asString)
            } else {
                assertEquals("p@ss", node.uuid)
                assertEquals("443-445", proxy["port-range"].asString)
                assertFalse(proxy.has("port"))
            }
            val config = JsonParser.parseString(XrayConfigGenerator().generateTestConfig(node, 10808)).asJsonObject
            assertTrue(config.getAsJsonArray("outbounds").any { it.asJsonObject["protocol"].asString == "splate-mihomo" })
            assertFalse(DiagnosticRedactor.redact(share).contains("://"))
        }
        assertNull(LinkParser.parse("ssr://broken"))
        assertNull(LinkParser.parse("mierus://u:p@example.org?port=0&protocol=UDP"))
    }

    @Test fun changingMieruOrSsrSettingsInvalidatesEvidenceButRenamingDoesNot() {
        val link = "mierus://a:p@example.org?profile=A&port=1000-1010&protocol=UDP"
        fun parse(value: String) = requireNotNull(LinkParser.parse(value))
        val first = parse(link)
        assertTrue(first.usesUdpTransport)
        assertFalse(parse(link.replace("UDP", "TCP")).usesUdpTransport)
        assertTrue(SubscriptionNodeMerger.sameConnection(first, parse(link.replace("profile=A", "profile=B"))))
        fun checkDifferent(a: ServerNode, b: ServerNode) {
            assertFalse(SubscriptionNodeMerger.sameConnection(a, b))
            assertNotEquals(ServerCleanupEngine.canonicalEndpointKey(a), ServerCleanupEngine.canonicalEndpointKey(b))
            val fresh = SubscriptionNodeMerger.merge(listOf(a.copy(lastVerifiedAt = 100)), listOf(b)).single()
            assertEquals(0L, fresh.lastVerifiedAt)
        }
        checkDifferent(first, parse(link.replace("1010", "1020")))
        checkDifferent(first, parse(link.replace("a:p", "b:p")))
        fun ssr(param: String) = parse("ssr://" + b64("host.example:443:origin:aes-256-cfb:plain:" +
            b64("password") + "/?protoparam=" + b64(param)))
        checkDifferent(ssr("a"), ssr("b"))
    }

    @Test fun binaryMieruConfig() {
        fun bytes(id: Int, data: String) = (id * 8 + 2).toChar().toString() + data.length.toChar() + data
        val binding = "\u0008\u0050\u0010\u0002"
        val server = bytes(2, "example.org") + bytes(3, binding)
        val user = bytes(1, "test") + bytes(2, "secret")
        val profile = bytes(1, "demo") + bytes(2, user) + bytes(3, server)
        val parsed = requireNotNull(LinkParser.parse("mieru://" + b64(bytes(1, profile) + bytes(2, "demo"))))
        assertEquals(80, parsed.port)
        assertEquals("example.org", parsed.address)
        assertEquals("tcp", parsed.network)
    }
}
