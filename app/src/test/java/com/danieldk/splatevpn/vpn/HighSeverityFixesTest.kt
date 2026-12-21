package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.LinkParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import kotlin.concurrent.thread

class HighSeverityFixesTest {

    @Test
    fun extractExtraJsonPreservesPlusAndPercentWithoutDoubleDecoding() {
        val rawJson = """{"headers":{"X-Token":"abc+def/ghi=","X-Ratio":"50%"},"mode":"auto"}"""
        val encodedOnce = URLEncoder.encode(rawJson, "UTF-8")
        val link = "vless://11111111-1111-1111-1111-111111111111@example.com:443?type=xhttp&extra=$encodedOnce#Test"

        val parsed = LinkParser.extractExtraJson(link)
        assertNotNull("extractExtraJson must not fail on literal '%' or '+'", parsed)
        val headers = parsed!!.getAsJsonObject("headers")
        assertEquals("abc+def/ghi=", headers.get("X-Token").asString)
        assertEquals("50%", headers.get("X-Ratio").asString)
        assertEquals("auto", parsed.get("mode").asString)
    }

    @Test
    fun lanRemoteClientAllowsPrivateLanAndRejectsPublicHosts() {
        assertTrue(LanRemoteClient.isAllowedLanHost("127.0.0.1"))
        assertTrue(LanRemoteClient.isAllowedLanHost("localhost"))
        assertTrue(LanRemoteClient.isAllowedLanHost("192.168.1.42"))
        assertTrue(LanRemoteClient.isAllowedLanHost("10.0.0.5"))
        assertTrue(LanRemoteClient.isAllowedLanHost("172.16.5.10"))

        assertFalse(LanRemoteClient.isAllowedLanHost("8.8.8.8"))
        assertFalse(LanRemoteClient.isAllowedLanHost("example.com"))
        assertFalse(LanRemoteClient.isAllowedLanHost("172.32.0.1"))
    }

    @Test
    fun lanRemoteClientFetchesUtf8StatusOverRawSocket() = runBlocking {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val pin = "654321"
        val worker = thread(isDaemon = true) {
            server.use { ss ->
                ss.accept().use { client ->
                    val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val reqLine = reader.readLine()
                    var seenPin = ""
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("${LanRemoteControlServer.PIN_HEADER}:", ignoreCase = true)) {
                            seenPin = line.substringAfter(':').trim()
                        }
                    }
                    val body = if (reqLine?.startsWith("GET /api/status") == true && seenPin == pin) {
                        """{"state":"CONNECTED","serverId":"srv-1","serverName":"Нидерланды 🇳🇱","down":"12 MB/s","up":"3 MB/s"}"""
                    } else {
                        """{"error":"invalid_pin"}"""
                    }.toByteArray(Charsets.UTF_8)
                    val code = if (seenPin == pin) "200 OK" else "401 Unauthorized"
                    val header = "HTTP/1.1 $code\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    client.getOutputStream().apply {
                        write(header.toByteArray(Charsets.US_ASCII))
                        write(body)
                        flush()
                    }
                }
            }
        }

        val result = LanRemoteClient.fetchStatus("127.0.0.1", port, pin)
        worker.join(3000)

        assertTrue("Expected success, got: ${result.exceptionOrNull()}", result.isSuccess)
        val status = result.getOrThrow()
        assertEquals("CONNECTED", status.state)
        assertEquals("Нидерланды 🇳🇱", status.serverName)
        assertEquals("12 MB/s", status.downloadSpeed)
    }

    @Test
    fun mtProtoObfuscated2InitRejectsForbiddenPrefixes() {
        fun packetWith(b0: Int, b1: Int, b2: Int, b3: Int, b4: Int = 1): ByteArray =
            ByteArray(64) { 1 }.apply {
                this[0] = b0.toByte()
                this[1] = b1.toByte()
                this[2] = b2.toByte()
                this[3] = b3.toByte()
                this[4] = b4.toByte()
            }

        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith(0xEF, 1, 2, 3)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith('H'.code, 'E'.code, 'A'.code, 'D'.code)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith('P'.code, 'O'.code, 'S'.code, 'T'.code)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith('G'.code, 'E'.code, 'T'.code, ' '.code)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith('O'.code, 'P'.code, 'T'.code, 'I'.code)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith(0xEE, 0xEE, 0xEE, 0xEE)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith(0xDD, 0xDD, 0xDD, 0xDD)))
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(packetWith(0x16, 0x03, 0x01, 0x02)))

        val zeroBytes4To7 = ByteArray(64) { 1 }.apply {
            this[4] = 0; this[5] = 0; this[6] = 0; this[7] = 0
        }
        assertFalse(MtProtoProxyEngine.isValidObfuscated2Init(zeroBytes4To7))

        repeat(200) {
            val generated = MtProtoProxyEngine.generateValidObfuscated2Init()
            assertEquals(64, generated.size)
            assertTrue(MtProtoProxyEngine.isValidObfuscated2Init(generated))
        }
    }
}
