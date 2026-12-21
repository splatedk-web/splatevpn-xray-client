package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class SmartDnsBootstrapTest {
    @Test fun physicalBootstrapCannotImportLocalFakeDnsOrCarrierNatAddresses() {
        val values = listOf("1.1.1.1", "127.0.0.1", "192.168.1.1", "10.0.0.1", "169.254.0.1", "198.18.0.1", "100.64.1.2", "0.0.0.0", "224.0.0.1", "::1", "1.1.1.1", "8.8.8.8")
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), SmartDnsBootstrap.publicIpv4(values.map(InetAddress::getByName)))
    }

    @Test fun bootstrapHardeningFixes32BitLocalhostAndAddsDirectFallbacks() {
        val gen = XrayConfigGenerator()
        val node = ServerNode(
            id = "dom-1",
            name = "Domain VLESS",
            protocol = "vless",
            address = "vpn.example.com",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = "tls"
        )

        // 32-bit Android: static libxray.so cannot read /etc/resolv.conf, so localhost must be replaced.
        val root32 = JsonParser.parseString(gen.generateConfig(node, mode = "smart_ru", bypassAi = true)).asJsonObject
        SmartDnsBootstrap.applyBootstrapHardening(
            root = root32,
            is64Bit = false,
            physicalDnsServers = listOf("192.168.1.1"),
            rescuedHosts = mapOf("vpn.example.com" to listOf("198.51.100.7"))
        )
        val dns32 = root32.getAsJsonObject("dns")
        assertEquals(
            listOf("198.51.100.7"),
            dns32.getAsJsonObject("hosts").getAsJsonArray("vpn.example.com").map { it.asString }
        )
        val servers32 = dns32.getAsJsonArray("servers")
        assertFalse(
            "32-bit config must not leave localhost resolver",
            servers32.any { (it.isJsonPrimitive && it.asString == "localhost") || (it.isJsonObject && it.asJsonObject["address"]?.asString == "localhost") }
        )
        val directBootstraps32 = servers32.filter { it.isJsonObject && it.asJsonObject["tag"]?.asString == "dns-bootstrap-direct" }
            .map { it.asJsonObject }
        assertTrue(directBootstraps32.any { it["address"].asString == "192.168.1.1" })
        assertTrue(directBootstraps32.any { it["address"].asString == "tcp://77.88.8.1:53" })

        // 64-bit Android: preserves localhost while still adding direct bootstrap + RU regional fallbacks.
        val root64 = JsonParser.parseString(gen.generateConfig(node, mode = "smart_ru", bypassAi = true)).asJsonObject
        SmartDnsBootstrap.applyBootstrapHardening(
            root = root64,
            is64Bit = true,
            physicalDnsServers = listOf("192.168.1.1"),
            rescuedHosts = emptyMap()
        )
        val servers64 = root64.getAsJsonObject("dns").getAsJsonArray("servers")
        assertTrue(servers64.any { it.isJsonObject && it.asJsonObject["address"]?.asString == "localhost" })
        val ruRegionalFallbacks = servers64.filter {
            it.isJsonObject && it.asJsonObject["address"]?.asString == "tcp://77.88.8.1:53" && !it.asJsonObject.has("tag")
        }
        assertEquals("RU regional DNS should gain secondary 77.88.8.1 fallback", 1, ruRegionalFallbacks.size)
        val smartBootstrapChain = servers64.filter {
            it.isJsonObject && it.asJsonObject["tag"]?.asString == "dns-bootstrap-direct"
        }.map { it.asJsonObject }
        assertTrue("Direct SmartDNS bootstrap must have fallback chain", smartBootstrapChain.size >= 3)
        assertFalse(smartBootstrapChain.first()["finalQuery"].asBoolean)
        assertTrue(smartBootstrapChain.last()["finalQuery"].asBoolean)
    }

    @Test fun socketDesyncFallsBackToDohWhenSystemDnsFails() {
        var dohCalledWith: String? = null
        val instance = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S1"),
            requestedPort = 0,
            networkSupplier = { null },
            dohFallbackResolver = { host, _, _ ->
                dohCalledWith = host
                listOf("203.0.113.42")
            }
        )
        try {
            val resolved = instance.resolveAddress("nonexistent-splate-test-domain-9f8e7d.invalid")
            assertEquals("nonexistent-splate-test-domain-9f8e7d.invalid", dohCalledWith)
            assertEquals("203.0.113.42", resolved?.hostAddress)
            // Numeric literals and localhost bypass DoH completely.
            dohCalledWith = null
            assertEquals("149.154.167.51", instance.resolveAddress("149.154.167.51")?.hostAddress)
            assertNull(dohCalledWith)
            assertEquals("127.0.0.1", instance.resolveAddress("localhost")?.hostAddress)
            assertNull(dohCalledWith)
        } finally {
            instance.close()
        }
    }
}
