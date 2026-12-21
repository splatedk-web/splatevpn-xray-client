package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import com.danieldk.splatevpn.vpn.TgWsProxyEngine
import com.danieldk.splatevpn.vpn.TgWsTransportMode
import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import org.junit.Assert.*
import org.junit.Test

class WaveThreeFeaturesTest {

    @Test
    fun tgWsCustomRelayTemplateAndModesWork() {
        assertEquals(listOf("direct", "vpn"), TgWsTransportMode.entries.map { it.id })
        assertEquals(TgWsTransportMode.DIRECT, TgWsTransportMode.fromId("direct"))
        assertNull(TgWsTransportMode.fromId("antidpi"))
        assertEquals(TgWsTransportMode.VIA_VPN, TgWsTransportMode.fromId("vpn"))
        assertNull(TgWsTransportMode.fromId("unknown"))
        assertNull(TgWsTransportMode.fromId(null))

        assertEquals(
            "wss://spl-project.cyou/tgws/4",
            TgWsProxyEngine.wsUrlForDc(4, customTemplate = "wss://spl-project.cyou/tgws/{dc}")
        )
        assertEquals(
            "wss://my.server.com/ws",
            TgWsProxyEngine.wsUrlForDc(2, customTemplate = "wss://my.server.com/ws")
        )
        // Non-wss custom URL is ignored and falls back to official Telegram WS
        assertEquals(
            "wss://kws2.web.telegram.org/apiws",
            TgWsProxyEngine.wsUrlForDc(2, customTemplate = "http://insecure.example.com")
        )
        assertEquals(
            "wss://venus.web.telegram.org/apiws",
            TgWsProxyEngine.namedWsUrlForDc(2, media = false)
        )
        assertEquals(
            "wss://venus-1.web.telegram.org/apiws",
            TgWsProxyEngine.namedWsUrlForDc(2, media = true)
        )
    }

    @Test
    fun xrayGeneratorBuildsNativeWireGuardWarpOutbound() {
        val warpNode = ServerNode(
            id = "warp-1",
            name = "Cloudflare WARP",
            protocol = "warp",
            address = "engage.cloudflareclient.com",
            port = 2408,
            uuid = "PRIVATE_KEY_BASE64",
            publicKey = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
            path = "172.16.0.2/32,2606:4700:110:8a36::2/128",
            shortId = "12,34,56"
        )

        val generated = XrayConfigGenerator().generate(
            XrayConfigRequest(node = warpNode, mode = "smart_ru", adBlocker = false)
        )
        val proxy = generated.root.getAsJsonArray("outbounds")
            .first { it.asJsonObject.get("tag").asString == "proxy" }.asJsonObject
        assertEquals("wireguard", proxy.get("protocol").asString)

        val settings = proxy.getAsJsonObject("settings")
        assertEquals("PRIVATE_KEY_BASE64", settings.get("secretKey").asString)
        assertEquals(2, settings.getAsJsonArray("address").size())
        assertEquals(listOf(12, 34, 56), settings.getAsJsonArray("reserved").map { it.asInt })

        val peer = settings.getAsJsonArray("peers")[0].asJsonObject
        assertEquals("engage.cloudflareclient.com:2408", peer.get("endpoint").asString)
        assertEquals("bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=", peer.get("publicKey").asString)
    }

    @Test
    fun lanRemoteControlPinGenerationAndVerificationAreStrict() {
        val pin = LanRemoteControlServer.generatePin()
        assertEquals(6, pin.length)
        assertTrue(pin.all { it.isDigit() })
        assertTrue(LanRemoteControlServer.verifyPin(pin, pin))
        assertTrue(LanRemoteControlServer.verifyPin(pin, " $pin "))
        assertFalse(LanRemoteControlServer.verifyPin(pin, "000000".takeIf { it != pin } ?: "999999"))
        assertFalse(LanRemoteControlServer.verifyPin(pin, ""))
        assertFalse(LanRemoteControlServer.verifyPin(pin, null))
    }
}
