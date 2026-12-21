package com.danieldk.splatevpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.LinkParser
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Routes an HTTP response through the bundled Xray on loopback. */
class XdnsTransportTest {
    @Test fun vlessLinkRelaysHttpThroughXdns() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val binary = File(app.applicationInfo.nativeLibraryDir, "libxray.so")
        val keygen = ProcessBuilder(binary.absolutePath, "vlessenc").redirectErrorStream(true).start()
        val keys = try {
            assertTrue("Xray key generation timed out", keygen.waitFor(5, TimeUnit.SECONDS))
            assertEquals(0, keygen.exitValue())
            val lines = keygen.inputStream.bufferedReader().use { it.readLines() }
            // The command prints two authentication variants as JSON fields. Use the first pair.
            val fields = lines.filter { it.startsWith("\"decryption\"") || it.startsWith("\"encryption\"") }.take(2)
            JsonParser.parseString(fields.joinToString(",", "{", "}")).asJsonObject
        } finally {
            keygen.destroyForcibly()
        }
        val encryption = URLEncoder.encode(keys["encryption"].asString, "UTF-8")
        val decryption = keys["decryption"]
        val directory = File(app.cacheDir, "xdns-test-${UUID.randomUUID()}").apply { mkdirs() }
        val processes = mutableListOf<Process>()
        val local = InetAddress.getByName("127.0.0.1")
        val target = ServerSocket(0, 1, InetAddress.getByName("127.0.0.2")).apply { soTimeout = 25_000 }
        val user = "11111111-1111-4111-8111-111111111111"
        val dnsPort = DatagramSocket(0, local).use { it.localPort }
        val socksPort = ServerSocket(0, 1, local).use { it.localPort }
        val domain = """{"names":["t.example.test"],"edns0":1232}"""
        val mask = """{"udp":[{"type":"xdns","settings":{"domains":[$domain],"resolvers":[{"addrs":["udp://127.0.0.1:$dnsPort"],"worker":2}]}}]}"""
        val link = "vless://$user@127.0.0.1:$dnsPort?type=kcp&security=none&encryption=$encryption&fm=${URLEncoder.encode(mask, "UTF-8")}#Local"
        val server = """
            {
              "log":{"loglevel":"warning"},
              "inbounds":[{
                "listen":"127.0.0.1","port":$dnsPort,"protocol":"vless",
                "settings":{"clients":[{"id":"$user"}],"decryption":$decryption},
                "streamSettings":{
                  "network":"kcp","security":"none","kcpSettings":{"tti":200,"mtu":900},
                  "finalmask":{"udp":[{"type":"xdns","settings":{"domains":[$domain]}}]}
                }
              }],
              "outbounds":[{"protocol":"freedom","settings":{"finalRules":[
                {"action":"allow","network":"tcp","port":${target.localPort},"ip":["127.0.0.2/32"]}
              ]}}]
            }
        """.trimIndent()
        fun start(name: String, config: String): Process {
            val file = File(directory, "$name.json").apply { writeText(config) }
            return ProcessBuilder(binary.absolutePath, "run", "-c", file.absolutePath)
                .redirectErrorStream(true).redirectOutput(File(directory, "$name.log"))
                .start().also { processes.add(it) }
        }
        fun logs() = listOf("client", "server").joinToString("\n") { name ->
            "$name: ${File(directory, "$name.log").takeIf { it.isFile }?.readText()?.takeLast(3000)}"
        }
        try {
            val node = requireNotNull(LinkParser.parse(link))
            assertEquals("xdns", node.network)
            val receiver = thread(isDaemon = true) {
                runCatching {
                    target.accept().use { socket ->
                        socket.soTimeout = 15_000
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        socket.getOutputStream().write(
                            "HTTP/1.0 200 OK\r\nContent-Length: 7\r\n\r\nxdns-ok".toByteArray()
                        )
                    }
                }
            }
            val serverProcess = start("server", server)
            val clientProcess = start("client", XrayConfigGenerator().generateTestConfig(node, socksPort))
            val socks = InetSocketAddress(local, socksPort)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                assertTrue(logs(), clientProcess.isAlive && serverProcess.isAlive)
                try {
                    Socket().use { it.connect(socks, 100) }
                    break
                } catch (e: IOException) {
                    if (System.nanoTime() >= deadline) throw e
                    Thread.sleep(50)
                }
            }
            Socket(Proxy(Proxy.Type.SOCKS, socks)).use { socket ->
                socket.soTimeout = 15_000
                socket.connect(InetSocketAddress(target.inetAddress, target.localPort), 15_000)
                socket.getOutputStream().write("GET / HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray())
                val reader = socket.getInputStream().bufferedReader()
                assertEquals("HTTP/1.0 200 OK", reader.readLine())
                while (!reader.readLine().isNullOrEmpty()) Unit
                assertEquals("xdns-ok", reader.readText())
            }
            receiver.join(1000)
        } catch (e: Throwable) {
            throw AssertionError(logs(), e)
        } finally {
            target.close()
            processes.forEach { it.destroyForcibly() }
            processes.forEach { it.waitFor(3, TimeUnit.SECONDS) }
            directory.deleteRecursively()
        }
    }
}
