package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.ui.screens.SettingsCategory
import com.danieldk.splatevpn.vpn.AdBlockingPolicy
import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import com.danieldk.splatevpn.vpn.MtProtoProxyEngine
import com.danieldk.splatevpn.vpn.TgWsProxyEngine
import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import org.junit.Assert.*
import org.junit.Test

class WaveFourFeaturesTest {

    @Test
    fun tgWsMultiRelayFailoverParserHandlesMultipleUrls() {
        val urls = TgWsProxyEngine.parseCustomRelayUrls(
            "wss://relay1.example.com/tgws/{dc}, https://ignored.example.com\nwss://relay2.example.com/ws",
            dc = 4
        )
        assertEquals(
            listOf("wss://relay1.example.com/tgws/4", "wss://relay2.example.com/ws"),
            urls
        )
    }

    @Test
    fun mtProtoProxyDdSecretAndDeepLinkAreValid() {
        val secret = MtProtoProxyEngine.generateDdSecret()
        assertTrue(secret.startsWith("dd"))
        assertEquals(34, secret.length)
        val bytes = MtProtoProxyEngine.hexToSecretBytes(secret)
        assertNotNull(bytes)
        assertEquals(16, bytes!!.size)
        assertEquals(
            "tg://proxy?server=127.0.0.1&port=10821&secret=$secret",
            MtProtoProxyEngine.telegramProxyDeepLink("127.0.0.1", 10821, secret)
        )
    }

    @Test
    fun linkParserSupportsTuicAndAnyTls() {
        val tuic = LinkParser.parse("tuic://11111111-2222-3333-4444-555555555555:myPass@tuic.example.com:8443?sni=cdn.example.com&congestion_control=bbr#TUIC%20DE")
        assertNotNull(tuic)
        assertEquals("tuic", tuic!!.protocol)
        assertEquals("tuic.example.com", tuic.address)
        assertEquals(8443, tuic.port)
        assertEquals("11111111-2222-3333-4444-555555555555", tuic.uuid)
        assertEquals("myPass", tuic.encryption)
        assertEquals("TUIC DE", tuic.name)

        val anyTls = LinkParser.parse("anytls://secretPass@any.example.com:443?sni=any.example.com#AnyTLS%20NL")
        assertNotNull(anyTls)
        assertEquals("anytls", anyTls!!.protocol)
        assertEquals("secretPass", anyTls.uuid)
        assertEquals("AnyTLS NL", anyTls.name)
    }

    @Test
    fun xrayGeneratorBuildsWarpOutCascadeAndDualStackFakeDns() {
        val primary = ServerNode(
            id = "vless-1",
            name = "DE VLESS",
            protocol = "vless",
            address = "de.example.com",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = "tls"
        )
        val warp = ServerNode(
            id = "warp-1",
            name = "WARP Exit",
            protocol = "warp",
            address = "engage.cloudflareclient.com",
            port = 2408,
            uuid = "PRIV_KEY",
            publicKey = "PUB_KEY",
            flow = "1380"
        )
        val generated = XrayConfigGenerator().generate(
            XrayConfigRequest(
                node = primary,
                warpOutNode = warp,
                isFakeDns = true,
                blockIpv6 = false,
                adBlocker = false
            )
        )
        val outbounds = generated.root.getAsJsonArray("outbounds")
        val proxy = outbounds.first { it.asJsonObject.get("tag").asString == "proxy" }.asJsonObject
        val entry = outbounds.first { it.asJsonObject.get("tag").asString == "warp-entry" }.asJsonObject
        assertEquals("wireguard", proxy.get("protocol").asString)
        assertEquals(1380, proxy.getAsJsonObject("settings").get("mtu").asInt)
        assertEquals("warp-entry", proxy.getAsJsonObject("streamSettings").getAsJsonObject("sockopt").get("dialerProxy").asString)
        assertEquals("vless", entry.get("protocol").asString)

        val fakedns = generated.root.getAsJsonArray("fakedns")
        assertEquals(2, fakedns.size())
        assertEquals("198.18.0.0/15", fakedns[0].asJsonObject.get("ipPool").asString)
        assertEquals("fc00::/18", fakedns[1].asJsonObject.get("ipPool").asString)
    }

    @Test
    fun adTrackerCategoriesRespectTogglesAndAllowlist() {
        val onlyTelemetry = AdTrackerCategories(
            ads = false,
            oemTelemetry = true,
            socialTrackers = false,
            phishingMalware = false
        )
        val rule = AdBlockingPolicy.rule(
            outboundTag = "block",
            allow = listOf("samsungads.com"),
            categories = onlyTelemetry
        )
        val domains = rule.getAsJsonArray("domain").map { it.asString }
        assertTrue(domains.contains("domain:tracking.rus.miui.com"))
        assertFalse(domains.contains("domain:samsungads.com"))
        assertFalse(domains.contains("domain:pixel.facebook.com"))
    }

    @Test
    fun udpTimeoutDoesNotEstablishQuicBlocking() {
        val report = DpiInspector.buildReport(
            listOf(
                DpiProbeItem("http", "HTTP", "HTTP", DpiCheckStatus.PASS, 30),
                DpiProbeItem("clean_tls", "TLS", "TLS", DpiCheckStatus.PASS, 40),
                DpiProbeItem("sni_dpi", "SNI", "SNI", DpiCheckStatus.BLOCKED),
                DpiProbeItem("quic", "QUIC", "QUIC", DpiCheckStatus.TIMEOUT),
                DpiProbeItem("tgws", "TGWS", "TGWS", DpiCheckStatus.TIMEOUT),
                DpiProbeItem("ipv6", "IPv6", "IPv6", DpiCheckStatus.PASS, 50)
            )
        )
        assertTrue(report.recommendFragment)
        assertTrue(report.recommendAntiDpi)
        assertFalse(report.recommendBlockQuic)
        assertFalse(report.recommendForceIpv4)
        assertTrue(report.verdictRu.contains("SNI"))
        assertTrue(report.verdictEn.contains("SNI"))
    }

    @Test
    fun securityPreferencesRejectsDuressEqualToSecretAndClampsTimeout() {
        val prefs = SecurityPreferences(
            stealthCalculatorLock = true,
            stealthCalculatorCode = "1337",
            duressCalculatorCode = "1337",
            biometricAppLock = true,
            autoLockMinutes = 999
        ).validated()
        assertEquals("", prefs.duressCalculatorCode)
        assertEquals(60, prefs.autoLockMinutes)

        val distinct = SecurityPreferences(
            stealthCalculatorCode = "1337",
            duressCalculatorCode = "9110"
        ).validated()
        assertEquals("9110", distinct.duressCalculatorCode)
    }

    @Test
    fun pacScriptAndSettingsSearchWork() {
        val pac = LanRemoteControlServer.generatePacScript("192.168.1.50", 10809, 10808)
        assertTrue(pac.contains("PROXY 192.168.1.50:10809; SOCKS5 192.168.1.50:10808; DIRECT"))
        assertTrue(SettingsCategory.SHARING.matches("tgws"))
        assertTrue(SettingsCategory.DIAGNOSTICS.matches("dpi ttfb"))
        assertTrue(SettingsCategory.PRIVACY.matches("биометрия duress"))
    }

    @Test
    fun databaseMigrationsChainIsContinuousUpToCurrentVersion() {
        val migrations = listOf(
            DatabaseMigrations.MIGRATION_6_7,
            DatabaseMigrations.MIGRATION_7_8,
            DatabaseMigrations.MIGRATION_8_9,
            DatabaseMigrations.MIGRATION_9_10,
            DatabaseMigrations.MIGRATION_10_11,
            DatabaseMigrations.MIGRATION_11_12,
            DatabaseMigrations.MIGRATION_12_13
        )
        assertEquals(6, migrations.first().startVersion)
        assertEquals(13, migrations.last().endVersion)
        for (i in 1 until migrations.size) {
            assertEquals(migrations[i - 1].endVersion, migrations[i].startVersion)
        }
    }

    @Test
    fun warpAccountGeneratorCreatesValidX25519KeypairAndReservedBytes() {
        val (priv, pub) = WarpAccountGenerator.generateX25519KeyPair()
        val privBytes = java.util.Base64.getDecoder().decode(priv)
        val pubBytes = java.util.Base64.getDecoder().decode(pub)
        assertEquals(32, privBytes.size)
        assertEquals(32, pubBytes.size)
        assertNotEquals(priv, pub)
        // RFC 7748 clamping checks
        assertEquals(0, privBytes[0].toInt() and 7)
        assertEquals(64, privBytes[31].toInt() and 192)
        // Reserved bytes decoding
        val sampleClientId = java.util.Base64.getEncoder().encodeToString(byteArrayOf(12, 34, 56))
        assertEquals("12,34,56", WarpAccountGenerator.decodeReservedBytes(sampleClientId))
    }
}
