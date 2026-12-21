package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.TgWsProxyEngine
import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class WaveTwoFeaturesTest {

    private fun sampleNode(id: String) = ServerNode(
        id = id,
        name = id,
        protocol = "vless",
        address = "$id.example.com",
        port = 443,
        uuid = "11111111-1111-1111-1111-111111111111",
        network = "tcp",
        security = "tls",
        sni = "$id.example.com"
    )

    @Test
    fun tgWsMapsTelegramDcIpsAndBuildsUrls() {
        assertEquals(1, TgWsProxyEngine.dcFromIpv4("149.154.175.53"))
        assertEquals(2, TgWsProxyEngine.dcFromIpv4("149.154.167.51"))
        assertEquals(3, TgWsProxyEngine.dcFromIpv4("149.154.175.100"))
        assertEquals(4, TgWsProxyEngine.dcFromIpv4("91.108.4.12"))
        assertEquals(5, TgWsProxyEngine.dcFromIpv4("91.108.56.130"))
        assertNull(TgWsProxyEngine.dcFromIpv4("1.1.1.1"))
        assertEquals("wss://kws4.web.telegram.org/apiws", TgWsProxyEngine.wsUrlForDc(4))
        assertEquals("tg://socks?server=127.0.0.1&port=10820", TgWsProxyEngine.telegramSocksDeepLink())
    }

    @Test
    fun tgWsExtractsDcFromEncryptedObfuscated2InitFrame() {
        val plain = ByteArray(64) { (it + 7).toByte() }
        // Place valid MTProto obfuscated2 abridged tag (0xEFEFEFEF) at offset 56 and dc_id=4 at offset 60
        ByteBuffer.wrap(plain, 56, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(0xEFEFEFEF.toInt())
        ByteBuffer.wrap(plain, 60, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(4)

        val key = plain.copyOfRange(8, 40)
        val iv = plain.copyOfRange(40, 56)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.update(plain)
        // Bytes 0..55 stay plaintext (carrying key/iv), bytes 56..63 are encrypted
        val wireFrame = plain.copyOf()
        System.arraycopy(encrypted, 56, wireFrame, 56, 8)

        assertEquals(4, TgWsProxyEngine.extractDcFromObfuscated2Init(wireFrame))
        assertNull(TgWsProxyEngine.extractDcFromObfuscated2Init(ByteArray(32)))
    }

    @Test
    fun xrayGeneratorEmitsMultiEgress2OutboundsAndRules() {
        val generated = XrayConfigGenerator().generate(
            XrayConfigRequest(
                node = sampleNode("main"),
                mode = "smart_ru",
                adBlocker = false,
                discordEgressNode = sampleNode("dc"),
                telegramEgressNode = sampleNode("tg"),
                streamingEgressNode = sampleNode("stream")
            )
        )
        val tags = generated.root.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue(MultiEgressConfig.DISCORD_OUTBOUND_TAG in tags)
        assertTrue(MultiEgressConfig.TELEGRAM_OUTBOUND_TAG in tags)
        assertTrue(MultiEgressConfig.STREAMING_OUTBOUND_TAG in tags)

        val rules = generated.root.getAsJsonObject("routing").getAsJsonArray("rules")
        assertTrue(rules.any { it.asJsonObject.get("outboundTag")?.asString == MultiEgressConfig.DISCORD_OUTBOUND_TAG })
        assertTrue(rules.any { it.asJsonObject.get("outboundTag")?.asString == MultiEgressConfig.TELEGRAM_OUTBOUND_TAG })
        assertTrue(rules.any { it.asJsonObject.get("outboundTag")?.asString == MultiEgressConfig.STREAMING_OUTBOUND_TAG })
    }
}
