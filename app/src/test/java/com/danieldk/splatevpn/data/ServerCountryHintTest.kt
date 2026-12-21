package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerCountryHintTest {

    private fun createNode(id: String, name: String, address: String = "1.2.3.4"): ServerNode =
        ServerNode(id = id, name = name, protocol = "vless", address = address, port = 443)

    @Test
    fun testExtractCountry_fromFlagEmoji() {
        val nodeRu = createNode("1", "🇷🇺 Russia Fast-01")
        val nodeDe = createNode("2", "🇩🇪 Frankfurt 10G")
        val nodeNl = createNode("3", "Amsterdam 🇳🇱")
        val nodeFi = createNode("4", "Helsinki [🇫🇮]")

        assertEquals("RU", ServerCountryHint.extractCountry(nodeRu))
        assertEquals("DE", ServerCountryHint.extractCountry(nodeDe))
        assertEquals("NL", ServerCountryHint.extractCountry(nodeNl))
        assertEquals("FI", ServerCountryHint.extractCountry(nodeFi))
    }

    @Test
    fun testExtractCountry_fromTagOrBracket() {
        val nodeKz = createNode("1", "Almaty [KZ] #12")
        val nodeUs = createNode("2", "US_Ashburn-02")
        val nodeSe = createNode("3", "Stockholm (SE)")

        assertEquals("KZ", ServerCountryHint.extractCountry(nodeKz))
        assertEquals("US", ServerCountryHint.extractCountry(nodeUs))
        assertEquals("SE", ServerCountryHint.extractCountry(nodeSe))
    }

    @Test
    fun testExtractCountry_fromAddressTld() {
        val nodeTld = createNode("1", "Fast Server", address = "node1.example.ru")
        val nodeDe = createNode("2", "Secure Node", address = "de-01.tunnel.de")

        assertEquals("RU", ServerCountryHint.extractCountry(nodeTld))
        assertEquals("DE", ServerCountryHint.extractCountry(nodeDe))
    }

    @Test
    fun testGeoTier_regionRu() {
        val nodeRu = createNode("1", "🇷🇺 Moscow")
        val nodeFi = createNode("2", "🇫🇮 Helsinki")
        val nodeDe = createNode("3", "🇩🇪 Germany")
        val nodeUs = createNode("4", "🇺🇸 United States")

        assertEquals(0, ServerCountryHint.geoTier(nodeRu, preferredRegion = "ru"))
        assertEquals(0, ServerCountryHint.geoTier(nodeFi, preferredRegion = "ru"))
        assertEquals(1, ServerCountryHint.geoTier(nodeDe, preferredRegion = "ru"))
        assertEquals(2, ServerCountryHint.geoTier(nodeUs, preferredRegion = "ru"))
    }

    @Test
    fun testGeoTier_clientCountryOverride() {
        val nodeUs = createNode("1", "🇺🇸 United States")
        // If the client device is located in the US, US node becomes tier 0
        assertEquals(0, ServerCountryHint.geoTier(nodeUs, preferredRegion = "international", clientCountry = "US"))
    }

    @Test
    fun testExtractCountry_fromCountryAndCityNamesEnAndRu() {
        assertEquals("DE", ServerCountryHint.extractCountry(createNode("1", "Frankfurt-VLESS-01")))
        assertEquals("NL", ServerCountryHint.extractCountry(createNode("2", "Нидерланды Премиум 02")))
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("3", "Helsinki Reality")))
        assertEquals("US", ServerCountryHint.extractCountry(createNode("4", "New York Fast")))
        assertEquals("US", ServerCountryHint.extractCountry(createNode("5", "United States #4")))
        assertEquals("GB", ServerCountryHint.extractCountry(createNode("6", "London UK 10G")))
        assertEquals("CZ", ServerCountryHint.extractCountry(createNode("7", "Prague [CZ]")))
        assertEquals("ES", ServerCountryHint.extractCountry(createNode("8", "Madrid-01")))
        assertEquals("JP", ServerCountryHint.extractCountry(createNode("9", "Токио-Быстрый")))
        assertEquals("SG", ServerCountryHint.extractCountry(createNode("10", "Singapore-05")))
        assertNull(ServerCountryHint.extractCountry(createNode("11", "fast-in-proxy-01")))
        assertNull(ServerCountryHint.extractCountry(createNode("12", "node-by-user-02")))
    }

    @Test
    fun testExtractCountry_cascadePrefersExitCountryOverEntryRelay() {
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("1", "🇷🇺 РФ -> 🇫🇮 Финляндия")))
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("2", "NL -> FI #1")))
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("3", "Москва → Хельсинки")))
        assertEquals("DE", ServerCountryHint.extractCountry(createNode("4", "RU >> DE")))
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("5", "🇫🇮 FI via 🇷🇺 RU")))
        assertEquals("FI", ServerCountryHint.extractCountry(createNode("6", "Cloudflare -> FI")))
    }

    @Test
    fun testExtractCountry_tenThousandNodesCompletesFast() {
        val sampleNames = listOf(
            "🇩🇪 Frankfurt-01", "Нидерланды-02", "US_Ashburn-03", "Prague [CZ]",
            "Singapore-Fast", "fast-node-no-country", "London Reality", "🇯🇵 Tokyo-10G"
        )
        val nodes = List(10_000) { i ->
            createNode("n$i", sampleNames[i % sampleNames.size], "node$i.example.com")
        }
        val started = System.nanoTime()
        var matched = 0
        for (node in nodes) {
            if (ServerCountryHint.extractCountry(node) != null) matched++
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(8_750, matched)
        assertTrue("10k country extractions took ${elapsedMs}ms, expected < 1000ms", elapsedMs < 1_000L)
    }
}
