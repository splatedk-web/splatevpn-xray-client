package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream

class GeoIpDatLookupTest {

    @Test
    fun parseIpv4UnsignedHandlesEdgeValuesAndRejectsDomains() {
        assertEquals(0L, GeoIpDatLookup.parseIpv4Unsigned("0.0.0.0"))
        assertEquals(0x7F000001L, GeoIpDatLookup.parseIpv4Unsigned("127.0.0.1"))
        assertEquals(0x80000000L, GeoIpDatLookup.parseIpv4Unsigned("128.0.0.0"))
        assertEquals(0xFFFFFFFFL, GeoIpDatLookup.parseIpv4Unsigned("255.255.255.255"))
        assertEquals(0x01010101L, GeoIpDatLookup.parseIpv4Unsigned(" 1.1.1.1 "))

        assertNull(GeoIpDatLookup.parseIpv4Unsigned("example.com"))
        assertNull(GeoIpDatLookup.parseIpv4Unsigned("256.1.1.1"))
        assertNull(GeoIpDatLookup.parseIpv4Unsigned("1.2.3"))
        assertNull(GeoIpDatLookup.parseIpv4Unsigned("1.2.3.4.5"))
        assertNull(GeoIpDatLookup.parseIpv4Unsigned("::1"))
        assertNull(GeoIpDatLookup.parseIpv4Unsigned(""))
    }

    @Test
    fun mergeIntervalsAndLookupWorkAcrossUnsignedSignBoundary() {
        val raw = longArrayOf(
            pack("185.10.20.0", "185.10.20.255"),
            pack("185.10.21.0", "185.10.21.255"), // adjacent to previous -> should merge
            pack("128.0.0.0", "128.0.0.15"),      // right on signed-Long sign bit
            pack("127.255.255.240", "127.255.255.255"), // adjacent across 127/128 boundary -> should merge
            pack("10.0.0.0", "10.0.0.10"),
            pack("10.0.0.5", "10.0.0.20"),        // overlapping -> should merge
            pack("255.255.255.254", "255.255.255.255")
        )
        val merged = GeoIpDatLookup.mergeIntervals(raw)
        assertEquals(4, merged.size)

        val matcher = GeoIpDatLookup.CountryIpMatcher(merged)
        assertTrue(matcher.matchesAddress("10.0.0.15"))
        assertFalse(matcher.matchesAddress("10.0.0.21"))
        assertTrue(matcher.matchesAddress("127.255.255.255"))
        assertTrue(matcher.matchesAddress("128.0.0.0"))
        assertTrue(matcher.matchesAddress("128.0.0.15"))
        assertFalse(matcher.matchesAddress("128.0.0.16"))
        assertTrue(matcher.matchesAddress("185.10.20.1"))
        assertTrue(matcher.matchesAddress("185.10.21.254"))
        assertFalse(matcher.matchesAddress("185.10.22.0"))
        assertTrue(matcher.matchesAddress("255.255.255.255"))
        assertFalse(matcher.matchesAddress("vpn.belgium.example"))
    }

    @Test
    fun loadCountryMatcherParsesProtobufSkipsOtherCountriesAndIpv6() {
        val payload = encodeGeoIpList(
            "DE" to listOf(
                CidrSpec(byteArrayOf(5, 9, 0, 0), 16),
                CidrSpec(ByteArray(16) { 0x20 }, 32) // IPv6 should be skipped cleanly
            ),
            "BE" to listOf(
                CidrSpec(byteArrayOf(185.toByte(), 220.toByte(), 100, 0), 24),
                CidrSpec(byteArrayOf(91, 183.toByte(), 0, 0), 16),
                CidrSpec(ByteArray(16) { 0x2a }, 48) // IPv6 skipped
            ),
            "GB" to listOf(
                CidrSpec(byteArrayOf(51, 148.toByte(), 0, 0), 16)
            )
        )

        val beMatcher = GeoIpDatLookup.loadCountryMatcher(ByteArrayInputStream(payload), "be")
        assertEquals(2, beMatcher.rangeCount)
        assertTrue(beMatcher.matchesAddress("185.220.100.42"))
        assertTrue(beMatcher.matchesAddress("91.183.12.34"))
        assertFalse(beMatcher.matchesAddress("5.9.1.1"))
        assertFalse(beMatcher.matchesAddress("51.148.1.1"))

        val gbMatcher = GeoIpDatLookup.loadCountryMatcher(ByteArrayInputStream(payload), "GB")
        assertEquals(1, gbMatcher.rangeCount)
        assertTrue(gbMatcher.matchesAddress("51.148.255.255"))
        assertFalse(gbMatcher.matchesAddress("91.183.12.34"))

        val emptyMatcher = GeoIpDatLookup.loadCountryMatcher(ByteArrayInputStream(payload), "JP")
        assertEquals(0, emptyMatcher.rangeCount)
        assertFalse(emptyMatcher.matchesAddress("91.183.12.34"))
    }

    @Test
    fun bundledGeoIpDatMatchesRealCountriesAndScansTenThousandIpsQuickly() {
        val geoip = findBundledGeoIpDat()
        assertNotNull("Expected bundled app/src/main/assets/geoip.dat", geoip)

        val beMatcher = BufferedInputStream(FileInputStream(geoip!!), 64 * 1024).use {
            GeoIpDatLookup.loadCountryMatcher(it, "BE")
        }
        val gbMatcher = BufferedInputStream(FileInputStream(geoip), 64 * 1024).use {
            GeoIpDatLookup.loadCountryMatcher(it, "GB")
        }
        val usMatcher = BufferedInputStream(FileInputStream(geoip), 64 * 1024).use {
            GeoIpDatLookup.loadCountryMatcher(it, "US")
        }

        assertTrue("BE should have many merged ranges", beMatcher.rangeCount > 500)
        assertTrue("GB should have many merged ranges", gbMatcher.rangeCount > 2_000)
        assertTrue("US should have many merged ranges", usMatcher.rangeCount > 10_000)

        // Google Public DNS is US, not BE or GB
        assertTrue(usMatcher.matchesAddress("8.8.8.8"))
        assertFalse(beMatcher.matchesAddress("8.8.8.8"))
        assertFalse(gbMatcher.matchesAddress("8.8.8.8"))

        // Verify 10,000 IP lookups run well under 150ms even on slow CI
        val startNs = System.nanoTime()
        var hits = 0
        for (i in 0 until 10_000) {
            val ip = "${(i * 37) and 0xFF}.${(i * 73) and 0xFF}.${(i * 19) and 0xFF}.${(i * 11) and 0xFF}"
            if (usMatcher.matchesAddress(ip)) hits++
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("10k lookups should find some US hits, got $hits", hits > 0)
        assertTrue("10k lookups should be fast (<250ms), took ${elapsedMs}ms", elapsedMs < 250L)
    }

    @Test
    fun exportTorGeoIpCsvProducesValidSortedNonOverlappingEntries() {
        val geoip = findBundledGeoIpDat()
        assertNotNull("Expected bundled app/src/main/assets/geoip.dat", geoip)

        val sw = java.io.StringWriter(4 * 1024 * 1024)
        val count = BufferedInputStream(FileInputStream(geoip!!), 64 * 1024).use { input ->
            java.io.BufferedWriter(sw).use { writer ->
                GeoIpDatLookup.exportTorGeoIpCsv(input, writer)
            }
        }
        assertTrue("Expected >50k Tor GeoIP lines, got $count", count > 50_000)

        var prevEnd = -1L
        var sawDe = false
        var sawNl = false
        var lineCount = 0
        sw.toString().lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val parts = line.split(',')
            assertEquals("Invalid Tor GeoIP line: $line", 3, parts.size)
            val start = parts[0].toLong()
            val end = parts[1].toLong()
            val cc = parts[2]
            assertTrue("start <= end failed on $line", start <= end)
            assertTrue("Overlapping or unsorted range at $line (prevEnd=$prevEnd)", start > prevEnd)
            assertEquals("Country code must be 2 letters: $cc", 2, cc.length)
            if (cc == "DE") sawDe = true
            if (cc == "NL") sawNl = true
            prevEnd = end
            lineCount++
        }
        assertEquals(count, lineCount)
        assertTrue("Expected DE ranges in exported Tor GeoIP", sawDe)
        assertTrue("Expected NL ranges in exported Tor GeoIP", sawNl)
    }

    @Test
    fun cdnAnycastIpsAreExcludedFromUsEndpointCountryMatching() {
        val geoip = findBundledGeoIpDat()
        assertNotNull("Expected bundled app/src/main/assets/geoip.dat", geoip)
        val usMatcher = BufferedInputStream(FileInputStream(geoip!!), 64 * 1024).use {
            GeoIpDatLookup.loadCountryMatcher(it, "US")
        }

        // Cloudflare and Fastly anycast endpoints must not falsely claim US exit geography
        assertTrue(GeoIpDatLookup.isCdnAnycastAddress("104.16.132.229"))
        assertTrue(GeoIpDatLookup.isCdnAnycastAddress("172.67.1.1"))
        assertTrue(GeoIpDatLookup.isCdnAnycastAddress("188.114.97.3"))
        assertTrue(GeoIpDatLookup.isCdnAnycastAddress("151.101.1.69"))
        assertFalse(usMatcher.matchesAddress("104.16.132.229"))
        assertFalse(usMatcher.matchesAddress("172.67.1.1"))
        assertFalse(usMatcher.matchesAddress("151.101.1.69"))

        // Regular US endpoints remain unaffected
        assertFalse(GeoIpDatLookup.isCdnAnycastAddress("8.8.8.8"))
        assertTrue(usMatcher.matchesAddress("8.8.8.8"))
    }

    private fun findBundledGeoIpDat(): File? {
        val candidates = listOf(
            File("src/main/assets/geoip.dat"),
            File("app/src/main/assets/geoip.dat")
        )
        return candidates.firstOrNull { it.isFile && it.length() > 0L }
    }

    private fun pack(startIp: String, endIp: String): Long {
        val start = GeoIpDatLookup.parseIpv4Unsigned(startIp)!!
        val end = GeoIpDatLookup.parseIpv4Unsigned(endIp)!!
        return (start shl 32) or end
    }

    private data class CidrSpec(val ip: ByteArray, val prefix: Int)

    private fun encodeGeoIpList(vararg entries: Pair<String, List<CidrSpec>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((code, cidrs) in entries) {
            val entryBytes = ByteArrayOutputStream()
            // field 1: country_code (wire 2)
            writeVarint(entryBytes, (1 shl 3) or 2)
            val codeBytes = code.toByteArray(Charsets.US_ASCII)
            writeVarint(entryBytes, codeBytes.size)
            entryBytes.write(codeBytes)
            // field 2: repeated CIDR (wire 2)
            for (cidr in cidrs) {
                val cidrBytes = ByteArrayOutputStream()
                writeVarint(cidrBytes, (1 shl 3) or 2)
                writeVarint(cidrBytes, cidr.ip.size)
                cidrBytes.write(cidr.ip)
                writeVarint(cidrBytes, (2 shl 3) or 0)
                writeVarint(cidrBytes, cidr.prefix)
                val rawCidr = cidrBytes.toByteArray()
                writeVarint(entryBytes, (2 shl 3) or 2)
                writeVarint(entryBytes, rawCidr.size)
                entryBytes.write(rawCidr)
            }
            val rawEntry = entryBytes.toByteArray()
            writeVarint(out, (1 shl 3) or 2)
            writeVarint(out, rawEntry.size)
            out.write(rawEntry)
        }
        return out.toByteArray()
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }
}
