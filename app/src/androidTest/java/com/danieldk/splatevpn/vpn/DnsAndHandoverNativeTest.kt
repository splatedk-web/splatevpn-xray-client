package com.danieldk.splatevpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.AppLogManager
import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SmartDnsBootstrap
import com.danieldk.splatevpn.data.SocketDesyncCatalog
import com.danieldk.splatevpn.data.SocketDesyncInstance
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native runtime verification on Android against the bundled `libxray.so` binary and `SocketDesyncInstance`.
 */
class DnsAndHandoverNativeTest {

    private fun sampleNode(id: String, address: String) = ServerNode(
        id = id,
        name = "Node $id",
        protocol = "vless",
        address = address,
        port = 443,
        uuid = "11111111-2222-3333-4444-555555555555",
        security = "tls",
        sni = "example.com"
    )

    private fun assertXrayAcceptsConfig(xrayBin: File, assetDir: File, label: String, json: String) {
        val dir = File(assetDir.parentFile, "xray-validate-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val cfg = File(dir, "config.json").apply { writeText(json) }
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-test", "-c", cfg.absolutePath)
                .directory(assetDir)
                .redirectErrorStream(true)
            pb.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath
            val proc = pb.start()
            val output = proc.inputStream.bufferedReader().readText()
            assertTrue("Xray -test timed out for $label", proc.waitFor(15, TimeUnit.SECONDS))
            assertEquals("Xray rejected config '$label':\n$output", 0, proc.exitValue())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(timeout = 60_000)
    fun xrayBinaryAcceptsAllHardenedDnsHotStandbyAndAntiDpiConfigs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = VpnStatusManager(context)
        val core = XrayCoreManager(context, AppLogManager(context), status, LiveConnectionTracker(), testHealthAdvisor(context, status))
        core.ensureAssetsExtracted()
        val xrayBin = requireNotNull(core.getXrayBinary())
        val gen = XrayConfigGenerator()

        val primary = sampleNode("primary", "vpn.example.com")
        val standby1 = sampleNode("standby-1", "198.51.100.11")
        val standby2 = sampleNode("standby-2", "203.0.113.22")

        val serviceResolvers = gen.generate(XrayConfigRequest(
            node = primary, aiEgressNode = standby1, videoEgressNode = standby2,
            egressDns = mapOf("ai-egress" to "google", "video-egress" to "quad9")
        ))
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "serviceResolvers", serviceResolvers.json)

        // 1. Smart RU + Hot-Standby (proxy-pool) + Telegram before geoip:ru + 64-bit bootstrap hardening
        val hotStandby64 = gen.generate(
            XrayConfigRequest(
                node = primary,
                mode = "smart_ru",
                bypassAi = true,
                aiRoutingMode = "dns_ai",
                aiDnsProvider = "dns_ai",
                hotStandbyNodes = listOf(standby1, standby2),
                statsApiPort = 39111
            )
        ).root
        SmartDnsBootstrap.applyBootstrapHardening(hotStandby64, is64Bit = true, listOf("192.168.1.1"), emptyMap())
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "hotStandby64", hotStandby64.toString())

        // 2. Same config hardened for 32-bit Android (localhost replaced) + DoH rescued host
        val hotStandby32 = JsonParser.parseString(
            gen.generate(
                XrayConfigRequest(
                    node = primary,
                    mode = "smart_ru",
                    bypassAi = true,
                    hotStandbyNodes = listOf(standby1)
                )
            ).json
        ).asJsonObject
        SmartDnsBootstrap.applyBootstrapHardening(
            hotStandby32,
            is64Bit = false,
            physicalDnsServers = listOf("192.168.1.1"),
            rescuedHosts = mapOf("vpn.example.com" to listOf("198.51.100.99"))
        )
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "hotStandby32", hotStandby32.toString())

        // 3. SmartDNS + Anti-DPI with aiTlsFragment = false (production AutoSelector state)
        val antiDpiFront = ChainFrontOutbound.LocalSocks("127.0.0.1", 10980, forceIpv4Targets = true)
        val aiAntiDpi = gen.generateConfig(
            node = primary,
            mode = "smart_ru",
            bypassAi = true,
            aiRoutingMode = "dns_ai",
            aiDnsProvider = "malw_gateway",
            aiTlsFragment = false,
            chainFront = antiDpiFront
        )
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "aiSmartDnsAntiDpi", aiAntiDpi)

        // 4. General SmartDNS + Anti-DPI without AI bypass (smartdns-antidpi outbound)
        val generalAntiDpi = gen.generateConfig(
            node = primary,
            mode = "smart_ru",
            bypassAi = false,
            dnsProvider = "malw",
            chainFront = antiDpiFront
        )
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "generalSmartDnsAntiDpi", generalAntiDpi)

        // 5. Dual-stack IPv6 (blockIpv6 = false, queryStrategy = UseIP, dual FakeDNS)
        val dualStack = gen.generateConfig(
            node = primary,
            mode = "global",
            blockIpv6 = false,
            isFakeDns = true,
            bypassAi = false
        )
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "dualStackIpv6", dualStack)

        // 6. Tor policy with dns-out nonIPQuery=reject
        val torNode = ServerNode("tor", "Tor", "socks", "127.0.0.1", 9050, security = "none")
        val torConfig = TorRoutingPolicy.apply(gen.generateConfig(torNode, bypassAi = false))
        assertXrayAcceptsConfig(xrayBin, context.filesDir, "torNonIpReject", torConfig)
    }

    @Test(timeout = 45_000)
    fun dnsOutRejectsType65HttpsImmediatelyWhileReturningFakeIpForTypeA() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val status = VpnStatusManager(context)
        val core = XrayCoreManager(context, AppLogManager(context), status, LiveConnectionTracker(), testHealthAdvisor(context, status))
        core.ensureAssetsExtracted()
        val xrayBin = requireNotNull(core.getXrayBinary())
        val port = ServerSocket(0).use { it.localPort }
        val node = ServerNode("loop", "Loop", "socks", "127.0.0.1", 65000, security = "none")
        val config = XrayConfigGenerator().generateConfig(
            node = node,
            mode = "global",
            socksPort = port,
            isFakeDns = true,
            adBlocker = false,
            bypassAi = false
        )
        val dir = File(context.cacheDir, "dns-nonip-${UUID.randomUUID()}").apply { mkdirs() }
        val log = File(dir, "core.log")
        var process: Process? = null
        try {
            val cfgFile = File(dir, "core.json").apply { writeText(config) }
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", cfgFile.absolutePath)
                .directory(context.filesDir)
                .redirectErrorStream(true)
                .redirectOutput(log)
            pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
            process = pb.start()

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                assertTrue("Xray exited early:\n${log.readText()}", process.isAlive)
                if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) break
                check(System.nanoTime() < deadline) { "Xray did not bind SOCKS:\n${log.readText()}" }
                Thread.sleep(40)
            }

            fun buildQuery(id: Int, host: String, qtype: Int): ByteArray = ByteArrayOutputStream().apply {
                write(byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                host.split('.').forEach { label ->
                    write(label.length)
                    write(label.toByteArray(Charsets.US_ASCII))
                }
                write(byteArrayOf(0, (qtype shr 8).toByte(), (qtype and 0xFF).toByte(), 0, 1))
            }.toByteArray()

            // 1. Send TYPE 65 (HTTPS) query to virtual DNS 172.19.0.2:53 — must return quickly (< 1500ms), never hang.
            val httpsId = SecureRandom().nextInt(65536)
            val httpsQuery = buildQuery(httpsId, "example.com", 65)
            val startNs = System.nanoTime()
            val httpsResp = Socket().use { sock ->
                sock.soTimeout = 3000
                LocalProxyAccess.connectSocks(sock, port, null, SplateConstants.TUN_DNS_ADDRESS, 53, 2000, false)
                DataOutputStream(sock.getOutputStream()).apply { writeShort(httpsQuery.size); write(httpsQuery); flush() }
                val inp = DataInputStream(sock.getInputStream())
                ByteArray(inp.readUnsignedShort()).also(inp::readFully)
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertTrue("TYPE 65 HTTPS query took too long (${elapsedMs}ms)", elapsedMs < 1500L)
            assertEquals(((httpsId shr 8) and 0xFF), httpsResp[0].toInt() and 0xFF)
            assertEquals((httpsId and 0xFF), httpsResp[1].toInt() and 0xFF)
            val rcode = httpsResp[3].toInt() and 0x0F
            val ancount = ((httpsResp[6].toInt() and 0xFF) shl 8) or (httpsResp[7].toInt() and 0xFF)
            assertTrue("Expected rejected/empty response for TYPE 65 (rcode=$rcode, ancount=$ancount)", rcode != 0 || ancount == 0)

            // 2. Send TYPE 1 (A) query — FakeDNS must answer immediately with 198.18.0.0/15.
            val aId = SecureRandom().nextInt(65536)
            val aQuery = buildQuery(aId, "example.com", 1)
            val aResp = Socket().use { sock ->
                sock.soTimeout = 3000
                LocalProxyAccess.connectSocks(sock, port, null, SplateConstants.TUN_DNS_ADDRESS, 53, 2000, false)
                DataOutputStream(sock.getOutputStream()).apply { writeShort(aQuery.size); write(aQuery); flush() }
                val inp = DataInputStream(sock.getInputStream())
                ByteArray(inp.readUnsignedShort()).also(inp::readFully)
            }
            assertEquals(0, aResp[3].toInt() and 0x0F)
            val ip = aResp.takeLast(4).joinToString(".") { (it.toInt() and 255).toString() }
            assertTrue("Expected FakeIP 198.18/19, got $ip", ip.startsWith("198.18.") || ip.startsWith("198.19."))
        } finally {
            process?.let { it.destroy(); if (!it.waitFor(2, TimeUnit.SECONDS)) it.destroyForcibly() }
            dir.deleteRecursively()
        }
    }

    @Test(timeout = 20_000)
    fun socketDesyncInvokesDatagramProtectorOnUdpAssociate() {
        val udpProtected = AtomicBoolean(false)
        val echoServer = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val echoThread = Thread {
            val buf = ByteArray(1024)
            val pkt = DatagramPacket(buf, buf.size)
            runCatching {
                echoServer.soTimeout = 5000
                echoServer.receive(pkt)
                echoServer.send(DatagramPacket(pkt.data, pkt.length, pkt.address, pkt.port))
            }
        }.apply { isDaemon = true; start() }

        val instance = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S1"),
            requestedPort = 0,
            networkSupplier = { null },
            datagramSocketProtector = {
                udpProtected.set(true)
                true
            }
        )
        try {
            val socksPort = instance.start()
            Socket("127.0.0.1", socksPort).use { ctrl ->
                ctrl.soTimeout = 4000
                val out = ctrl.getOutputStream()
                val inp = DataInputStream(ctrl.getInputStream())
                // SOCKS5 greeting
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                assertEquals(0x05, inp.readUnsignedByte())
                assertEquals(0x00, inp.readUnsignedByte())
                // SOCKS5 UDP ASSOCIATE (CMD=0x03)
                out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                out.flush()
                val rep = ByteArray(10)
                inp.readFully(rep)
                assertEquals(0x00, rep[1].toInt() and 0xFF)
                val relayPort = ((rep[8].toInt() and 0xFF) shl 8) or (rep[9].toInt() and 0xFF)
                assertTrue("UDP ASSOCIATE must protect upstream DatagramSocket", udpProtected.get())

                // Send SOCKS5 UDP packet to echo server through relay
                val payload = "ping-udp".toByteArray()
                val echoPort = echoServer.localPort
                val wrapped = byteArrayOf(
                    0, 0, 0, 1,
                    127, 0, 0, 1,
                    ((echoPort ushr 8) and 0xFF).toByte(),
                    (echoPort and 0xFF).toByte()
                ) + payload
                DatagramSocket().use { clientUdp ->
                    clientUdp.soTimeout = 4000
                    clientUdp.send(DatagramPacket(wrapped, wrapped.size, InetAddress.getByName("127.0.0.1"), relayPort))
                    val recvBuf = ByteArray(1024)
                    val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                    clientUdp.receive(recvPkt)
                    assertTrue(recvPkt.length >= 10 + payload.size)
                    val echoed = String(recvPkt.data, 10, recvPkt.length - 10)
                    assertEquals("ping-udp", echoed)
                }
            }
        } finally {
            instance.close()
            runCatching { echoServer.close() }
            echoThread.join(1000)
        }
    }
}
