package com.danieldk.splatevpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.ExtendedProxy
import com.danieldk.splatevpn.data.usesUdpTransport
import com.danieldk.splatevpn.data.LinkParser
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ExtendedTransportTest {
    @Test fun naiveHttpsHandshake() = checkHandshake("naive+https")
    @Test fun naiveQuicHandshake() = checkHandshake("naive+quic")
    @Test fun mieruUdpHandshake() = checkHandshake("mieru", "UDP")
    @Test fun mieruHandshake() = checkHandshake("mieru")
    @Test fun shadowsocksRHandshake() = checkHandshake("ssr")

    private fun checkHandshake(type: String, transport: String = "TCP") = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, loopback).use { origin ->
            origin.soTimeout = 6000
            val profile = if (type.startsWith("naive+")) {
                requireNotNull(LinkParser.parse("$type://test:synthetic-secret@127.0.0.1:" + origin.localPort + "#Test"))
            } else ExtendedProxy.fromMap(mapOf("type" to type, "server" to "127.0.0.1",
                "username" to "synthetic", "password" to "synthetic-secret", "port" to origin.localPort.toString(),
                "transport" to transport, "cipher" to "aes-256-cfb", "protocol" to "origin", "obfs" to "plain"), "", "")
            val node = requireNotNull(LinkParser.parse(LinkParser.toShareLink(profile)))
            val port = ServerSocket(0, 1, loopback).use { it.localPort }
            val generated = XrayConfigGenerator().generateTestConfig(node, port)
            val udp = if (type == "naive+quic" || transport == "UDP") java.net.DatagramSocket(origin.localPort, loopback) else null
            val prepared = PreparedTransports.prepare(app, generated)
            val file = File.createTempFile("extra-transport", ".json", app.cacheDir)
            try {
                assertFalse(prepared.json.contains("synthetic-secret"))
                assertFalse(prepared.json.contains("splate-mihomo"))
                assertFalse(prepared.json.contains("splate-naive"))
                file.writeText(prepared.json)
                val xray = ProcessBuilder(File(app.applicationInfo.nativeLibraryDir, "libxray.so").absolutePath,
                    "run", "-c", file.absolutePath).redirectErrorStream(true).start()
                try {
                    var client: Socket? = null
                    for (i in 0 until 80) {
                        check(xray.isAlive) { "Xray rejected the generated test configuration" }
                        client = runCatching { Socket(loopback, port) }.getOrNull()
                        if (client != null) break
                        delay(50)
                    }
                    requireNotNull(client).use { socket ->
                        socket.soTimeout = 3000
                        val output = socket.getOutputStream()
                        output.write(byteArrayOf(5, 1, 0))
                        assertEquals(5, socket.getInputStream().read())
                        assertEquals(0, socket.getInputStream().read())
                        // Documentation IP inside the encrypted request. Only the local origin is contacted.
                        output.write(byteArrayOf(5, 1, 0, 1, 192.toByte(), 0, 2, 3, 1, 187.toByte()))
                        output.write("synthetic-payload".toByteArray())
                        output.flush()
                        if (udp != null) {
                            udp.soTimeout = 5000
                            val packet = java.net.DatagramPacket(ByteArray(2048), 2048)
                            udp.receive(packet)
                            assertTrue(node.usesUdpTransport)
                            assertTrue(packet.length >= if (type == "naive+quic") 1200 else 1)
                            assertFalse(String(packet.data, 0, packet.length).contains("synthetic-payload"))
                        } else origin.accept().use { remote ->
                            remote.soTimeout = 4000
                            val bytes = ByteArray(1024)
                            val size = remote.getInputStream().read(bytes)
                            assertTrue(size > 0)
                            if (type == "naive+https") assertEquals(22, bytes[0].toInt())
                            assertFalse(String(bytes, 0, size).contains("synthetic-payload"))
                        }
                    }
                } finally {
                    xray.destroyForcibly()
                    xray.waitFor(2, TimeUnit.SECONDS)
                }
            } finally {
                file.delete()
                udp?.close()
                prepared.close()
            }
            assertFalse(prepared.alive)
        }
    }
}
