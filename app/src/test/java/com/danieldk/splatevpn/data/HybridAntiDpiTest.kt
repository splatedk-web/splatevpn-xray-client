package com.danieldk.splatevpn.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HybridAntiDpiTest {

    private fun buildClientHello(sni: String): ByteArray {
        val hostBytes = sni.toByteArray(StandardCharsets.US_ASCII)
        // Server Name extension body: listLen(2) + type(1)=0 + nameLen(2) + hostBytes
        val sniEntryLen = 3 + hostBytes.size
        val sniExtBody = ByteArrayOutputStream().apply {
            write((sniEntryLen ushr 8) and 0xFF)
            write(sniEntryLen and 0xFF)
            write(0x00) // host_name
            write((hostBytes.size ushr 8) and 0xFF)
            write(hostBytes.size and 0xFF)
            write(hostBytes)
        }.toByteArray()

        // Extensions block: extType(2)=0x0000 + extLen(2) + sniExtBody
        val extensions = ByteArrayOutputStream().apply {
            write(0x00)
            write(0x00)
            write((sniExtBody.size ushr 8) and 0xFF)
            write(sniExtBody.size and 0xFF)
            write(sniExtBody)
        }.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write(0x03); write(0x03) // client_version TLS 1.2
            write(ByteArray(32) { it.toByte() }) // random
            write(0x00) // session_id_len
            write(0x00); write(0x02); write(0x13); write(0x01) // cipher_suites (TLS_AES_128_GCM_SHA256)
            write(0x01); write(0x00) // compression_methods
            write((extensions.size ushr 8) and 0xFF)
            write(extensions.size and 0xFF)
            write(extensions)
        }.toByteArray()

        val handshake = ByteArrayOutputStream().apply {
            write(0x01) // ClientHello
            write((body.size ushr 16) and 0xFF)
            write((body.size ushr 8) and 0xFF)
            write(body.size and 0xFF)
            write(body)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x16) // Handshake record
            write(0x03); write(0x01) // TLS 1.0 record layer version
            write((handshake.size ushr 8) and 0xFF)
            write(handshake.size and 0xFF)
            write(handshake)
        }.toByteArray()
    }

    @Test
    fun tlsParserFindsExactSniOffsetsAndMidSld() {
        val host = "rr3---sn-4g5ednsz.googlevideo.com"
        val hello = buildClientHello(host)
        val info = TlsClientHelloParser.parse(hello)
        assertNotNull(info)
        info!!
        assertNotNull(info.hostStart)
        assertNotNull(info.hostEnd)
        assertNotNull(info.midSld)
        val extracted = String(hello, info.hostStart!!, info.hostEnd!! - info.hostStart!!, StandardCharsets.US_ASCII)
        assertEquals(host, extracted)
        assertTrue("midSld must lie inside host", info.midSld!! in (info.hostStart!! + 1) until info.hostEnd!!)

        // Re-frame into 3 valid TLS records (1 byte, midSld, rest) and verify exact payload reassembly.
        val midPayload = info.midSld!! - info.payloadStart
        val records = TlsClientHelloParser.splitFirstRecord(hello, hello.size, info, listOf(1, midPayload))
        assertEquals(3, records.size)
        val reassembled = ByteArrayOutputStream()
        for (rec in records) {
            assertEquals(0x16.toByte(), rec[0])
            assertEquals(0x03.toByte(), rec[1])
            assertEquals(0x01.toByte(), rec[2])
            val len = ((rec[3].toInt() and 0xFF) shl 8) or (rec[4].toInt() and 0xFF)
            assertEquals(rec.size - 5, len)
            reassembled.write(rec, 5, len)
        }
        val originalPayload = hello.copyOfRange(5, hello.size)
        assertArrayEquals(originalPayload, reassembled.toByteArray())
    }

    @Test
    fun httpDesyncTransformsHostCaseWithoutCorruptingPortOrBody() {
        val req = "GET /ws HTTP/1.1\r\nHost: video.example.org:8443\r\nUpgrade: websocket\r\n\r\nhello"
            .toByteArray(StandardCharsets.ISO_8859_1)
        val info = HttpDesyncTransform.parse(req)
        assertNotNull(info)
        val transformed = String(HttpDesyncTransform.applyHostCase(req, req.size, info!!), StandardCharsets.ISO_8859_1)
        assertTrue(transformed.contains("HoSt: "))
        assertTrue(transformed.contains(":8443\r\n"))
        assertTrue(transformed.endsWith("\r\n\r\nhello"))
        assertTrue(transformed.contains("HoSt: ViDeO.ExAmPlE.OrG:8443"))
    }

    @Test
    fun socketDesyncProxyEndToEndSocks5SplitsTlsAndRelaysBidirectionally() {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newSingleThreadExecutor()
        val hello = buildClientHello("www.youtube.com")
        val received = ByteArrayOutputStream()
        val serverFuture = executor.submit<ByteArray> {
            server.accept().use { conn ->
                conn.soTimeout = 3000
                val inp = conn.getInputStream()
                val out = conn.getOutputStream()
                val buf = ByteArray(4096)
                // Reassemble valid TLS records sent by SocketDesyncInstance
                val expectedPayloadLen = hello.size - 5
                var payloadBytes = 0
                while (payloadBytes < expectedPayloadLen) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    received.write(buf, 0, n)
                    // Count payload bytes across all 5-byte TLS record headers received so far
                    val all = received.toByteArray()
                    var pos = 0
                    var sum = 0
                    while (pos + 5 <= all.size && all[pos] == 0x16.toByte()) {
                        val rLen = ((all[pos + 3].toInt() and 0xFF) shl 8) or (all[pos + 4].toInt() and 0xFF)
                        if (pos + 5 + rLen > all.size) break
                        sum += rLen
                        pos += 5 + rLen
                    }
                    payloadBytes = sum
                }
                out.write("OK_TLS_REASSEMBLED".toByteArray(StandardCharsets.US_ASCII))
                out.flush()
            }
            received.toByteArray()
        }

        // Pure JVM sender using the same TlsClientHelloParser.splitFirstRecord (avoids Android Os JNI in host JVM).
        val jvmSender = object : DesyncPayloadSender {
            override fun sendFirstPayload(socket: Socket, data: ByteArray, length: Int, strategy: SocketDesyncStrategy) {
                val out = socket.getOutputStream()
                val info = TlsClientHelloParser.parse(data, length)!!
                val mid = info.midSld!! - info.payloadStart
                val records = TlsClientHelloParser.splitFirstRecord(data, length, info, listOf(1, mid))
                for (rec in records) {
                    out.write(rec)
                    out.flush()
                }
            }
        }

        val proxy = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S3"),
            requestedPort = 0,
            networkSupplier = { null },
            socketProtector = null,
            payloadSender = jvmSender
        )
        try {
            val proxyPort = proxy.start()
            assertTrue(proxyPort in 1024..65535)

            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 3000
                val out = client.getOutputStream()
                val inp = client.getInputStream()

                // SOCKS5 Greeting: VER=5, NMETHODS=1, NO_AUTH=0
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greetReply = ByteArray(2)
                assertEquals(2, inp.read(greetReply))
                assertArrayEquals(byteArrayOf(0x05, 0x00), greetReply)

                // SOCKS5 CONNECT 127.0.0.1:<server.localPort>
                val dstPort = server.localPort
                out.write(
                    byteArrayOf(
                        0x05, 0x01, 0x00, 0x01,
                        127, 0, 0, 1,
                        ((dstPort ushr 8) and 0xFF).toByte(),
                        (dstPort and 0xFF).toByte()
                    )
                )
                out.flush()
                val connReply = ByteArray(10)
                assertEquals(10, inp.read(connReply))
                assertEquals(0x05.toByte(), connReply[0])
                assertEquals(0x00.toByte(), connReply[1])

                // Send real TLS ClientHello through the SOCKS5 proxy
                out.write(hello)
                out.flush()

                val respBuf = ByteArray(64)
                val respLen = inp.read(respBuf)
                assertEquals("OK_TLS_REASSEMBLED", String(respBuf, 0, respLen, StandardCharsets.US_ASCII))
            }

            val wireBytes = serverFuture.get(5, TimeUnit.SECONDS)
            // Wire stream must contain 3 valid TLS records (so 2 extra 5-byte TLS headers = +10 bytes)
            assertEquals(hello.size + 10, wireBytes.size)
        } finally {
            proxy.close()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun engineResolutionFollowsThreeTierHybridPriority() {
        val baseStatus = IgareckRuntime.Status(
            activated = false,
            running = false,
            profile = "",
            failure = "",
            paired = false,
            searching = false,
            activationBusy = false,
            activationFailed = false,
            awaitingUsb = false,
            pairingPort = 0,
            startRequest = 0L,
            startComplete = true,
            startFailure = ""
        )

        // Android 8-10 phone without root -> Zero-Root SocketDesync
        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus,
                isTv = false,
                rootSupported = true,
                adbSupported = false
            )
        )

        // Android 8-10 phone WITH activated root -> Root nfqws2
        assertEquals(
            HybridBypassEngine.ROOT_NFQWS2,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(rootSuPresent = true, rootActivated = true),
                isTv = false,
                rootSupported = true,
                adbSupported = false
            )
        )

        // Android 11-17 phone WITHOUT root and BEFORE ADB pairing -> stays on standard ADB nfqws2 (no silent socket fallback)
        assertEquals(
            HybridBypassEngine.ADB_NFQWS2,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(adbTapCompatible = true),
                isTv = false,
                rootSupported = true,
                adbSupported = true
            )
        )

        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                HybridBypassEngine.AUTO, baseStatus.copy(socketRunning = true, adbTapCompatible = true),
                isTv = false, rootSupported = true, adbSupported = true
            )
        )

        val missingEthernet = baseStatus.copy(activated = true, adbTapCompatible = true, adbEthernetUnavailable = true)
        assertEquals(HybridBypassEngine.SOCKET_ZERO_ROOT, IgareckRuntime.resolveEffectiveEngine(
            HybridBypassEngine.AUTO, missingEthernet, isTv = false, rootSupported = true, adbSupported = true))
        assertEquals(HybridBypassEngine.ADB_NFQWS2, IgareckRuntime.resolveEffectiveEngine(
            HybridBypassEngine.ADB_NFQWS2, missingEthernet, isTv = false, rootSupported = true, adbSupported = true))

        // A saved socket choice survives ADB pairing and root activation.
        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.SOCKET_ZERO_ROOT,
                status = baseStatus.copy(adbTapCompatible = true, activated = true, rootActivated = true),
                isTv = false,
                rootSupported = true,
                adbSupported = true
            )
        )

        // Android 11-17 phone WITH activated Root -> Root nfqws2 in AUTO, ADB nfqws2 when explicitly chosen
        assertEquals(
            HybridBypassEngine.ROOT_NFQWS2,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(activated = true, adbTapCompatible = true, rootActivated = true),
                isTv = false,
                rootSupported = true,
                adbSupported = true
            )
        )
        assertEquals(
            HybridBypassEngine.ADB_NFQWS2,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.ADB_NFQWS2,
                status = baseStatus.copy(activated = true, adbTapCompatible = true, rootActivated = true),
                isTv = false,
                rootSupported = true,
                adbSupported = true
            )
        )

        // Android TV 11+ on Wi-Fi without ADB/Root -> Zero-Root SocketDesync out of the box
        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(adbTapCompatible = true),
                isTv = true,
                rootSupported = true,
                adbSupported = true
            )
        )

        // Android TV 11+ on Wi-Fi WITH active ADB:5555 -> ADB nfqws2
        assertEquals(
            HybridBypassEngine.ADB_NFQWS2,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(activated = true, adbTapCompatible = true),
                isTv = true,
                rootSupported = true,
                adbSupported = true
            )
        )

        // Android TV 11+ with physical eth0 (incompatible with TapSession) without root -> Zero-Root SocketDesync
        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.AUTO,
                status = baseStatus.copy(paired = true, wifiConnected = true, adbTapCompatible = false, hasPhysicalEth = true),
                isTv = true,
                rootSupported = true,
                adbSupported = true
            )
        )

        // Explicit ADB requested on Android 8-10 gracefully falls back to Zero-Root SocketDesync
        assertEquals(
            HybridBypassEngine.SOCKET_ZERO_ROOT,
            IgareckRuntime.resolveEffectiveEngine(
                preferred = HybridBypassEngine.ADB_NFQWS2,
                status = baseStatus,
                isTv = false,
                rootSupported = true,
                adbSupported = false
            )
        )
    }

    @Test
    fun settingsRecoveryAndProfilesAcceptChainProxyEngine() {
        assertEquals("String", SettingsRecovery.expectedTypes["chain_proxy_engine"])
        for (engine in HybridBypassEngine.entries) {
            assertEquals(engine, HybridBypassEngine.fromId(engine.id))
        }
        assertFalse(SocketDesyncCatalog.ids.isEmpty())
        assertTrue(SocketDesyncCatalog.isSocketProfile("S1"))
        assertFalse(SocketDesyncCatalog.isSocketProfile("T1"))
    }

    @Test
    fun rootUplinkRouteParserPrefersPhysicalTableAndIgnoresVpnTun() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val method = clazz.getDeclaredMethod("parseUplinkFromRouteDump", String::class.java, String::class.java)
        method.isAccessible = true

        val dump = """
            default dev tun0 table 1025 proto static scope link
            default via 192.168.1.1 dev eth0 table eth0 proto static
            default via 192.168.1.1 dev wlan0 table wlan0 proto static
            default via 10.0.0.1 dev rmnet_data0 table 1018 proto static
        """.trimIndent()

        val ethRoute = method.invoke(null, dump, "eth0")
        assertNotNull(ethRoute)
        val ifaceField = ethRoute!!.javaClass.getDeclaredField("iface").apply { isAccessible = true }
        val tableField = ethRoute.javaClass.getDeclaredField("table").apply { isAccessible = true }
        assertEquals("eth0", ifaceField.get(ethRoute))
        assertEquals("eth0", tableField.get(ethRoute))

        val mobileRoute = method.invoke(null, dump, "rmnet_data0")
        assertNotNull(mobileRoute)
        assertEquals("rmnet_data0", ifaceField.get(mobileRoute))
        assertEquals("1018", tableField.get(mobileRoute))

        val tunOnlyDump = "default dev tun0 table 1025 proto static\n"
        assertNull(method.invoke(null, tunOnlyDump, ""))
    }

    @Test
    fun rootUplinkRouteParserSupports464XlatV4InterfacesAndPrefersNativeIpv4() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val isPhysical = clazz.getDeclaredMethod("isPhysicalUplinkDevice", String::class.java).apply { isAccessible = true }
        val parseUplink = clazz.getDeclaredMethod("parseUplinkFromRouteDump", String::class.java, String::class.java)
            .apply { isAccessible = true }

        assertTrue(isPhysical.invoke(null, "v4-rmnet_data0") as Boolean)
        assertTrue(isPhysical.invoke(null, "v4-ccmni0") as Boolean)
        assertFalse(isPhysical.invoke(null, "tun0") as Boolean)
        assertFalse(isPhysical.invoke(null, "spltap0") as Boolean)

        val clatOnlyDump = """
            default dev tun0 table 1025 proto static scope link
            default dev v4-rmnet_data0 table 1021 proto static scope link
        """.trimIndent()
        val clatRoute = parseUplink.invoke(null, clatOnlyDump, "")
        assertNotNull(clatRoute)
        val ifaceField = clatRoute!!.javaClass.getDeclaredField("iface").apply { isAccessible = true }
        val tableField = clatRoute.javaClass.getDeclaredField("table").apply { isAccessible = true }
        assertEquals("v4-rmnet_data0", ifaceField.get(clatRoute))
        assertEquals("1021", tableField.get(clatRoute))

        val mixedDump = """
            default dev v4-rmnet_data0 table 1021 proto static
            default via 10.0.0.1 dev rmnet_data0 table 1018 proto static
        """.trimIndent()
        val nativeRoute = parseUplink.invoke(null, mixedDump, "")
        assertNotNull(nativeRoute)
        assertEquals("rmnet_data0", ifaceField.get(nativeRoute))
        assertEquals("1018", tableField.get(nativeRoute))
    }

    @Test
    fun rootVethTapRunCmdEnforcesTimeoutWithoutBlockingOnReadLine() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val runCmd = clazz.getDeclaredMethod("runCmd", List::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        val sleepCmd = if (isWindows) {
            listOf("powershell", "-NoProfile", "-Command", "Start-Sleep -Seconds 10")
        } else {
            listOf("sh", "-c", "sleep 10")
        }
        val start = System.nanoTime()
        val res = runCmd.invoke(null, sleepCmd, 250L)!!
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        val codeField = res.javaClass.getDeclaredField("code").apply { isAccessible = true }
        val outputField = res.javaClass.getDeclaredField("output").apply { isAccessible = true }
        assertEquals(-1, codeField.getInt(res))
        assertEquals("timeout", outputField.get(res))
        assertTrue("Expected runCmd timeout to return promptly, took ${elapsedMs}ms", elapsedMs < 4000L)
    }

    @Test
    fun rootNfqwsControllerClassifiesExplicitSuDenialAndKeepsStateConsistent() {
        val clazz = Class.forName("com.igareck.antidpi.RootNfqwsController")
        val isDenial = clazz.getDeclaredMethod("isExplicitSuDenial", Throwable::class.java).apply { isAccessible = true }
        val isActive = clazz.getDeclaredMethod("isActive").apply { isAccessible = true }
        val isRunning = clazz.getDeclaredMethod("isRunning").apply { isAccessible = true }

        assertTrue(isDenial.invoke(null, java.io.IOException("Permission denied")) as Boolean)
        assertTrue(isDenial.invoke(null, java.io.IOException("NotRoot")) as Boolean)
        assertFalse(isDenial.invoke(null, java.io.IOException("su: invalid option -- 'm'")) as Boolean)

        // When no worker is active, isRunning must never report true.
        assertFalse(isActive.invoke(null) as Boolean)
        assertFalse(isRunning.invoke(null) as Boolean)

        val bridge = Class.forName("com.igareck.antidpi.SplateIgareckBridge")
        val activePort = bridge.getMethod("activePort")
        assertEquals(0, activePort.invoke(null) as Int)
    }

    @Test
    fun rootVethTapIsReusableRejectsDeadVethPumpThreads() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val ctor = clazz.getDeclaredConstructor(android.content.Context::class.java).apply { isAccessible = true }
        val tap = ctor.newInstance(null)
        clazz.getDeclaredField("open").apply { isAccessible = true }.setBoolean(tap, true)
        clazz.getDeclaredField("transportMode").apply { isAccessible = true }.set(tap, "root_veth_af_packet")
        clazz.getDeclaredField("bridgeRemoteFd").apply { isAccessible = true }.set(tap, java.io.FileDescriptor.out)
        clazz.getDeclaredField("bridgeLocalFd").apply { isAccessible = true }.set(tap, java.io.FileDescriptor.out)
        clazz.getDeclaredField("afPacketFd").apply { isAccessible = true }.set(tap, java.io.FileDescriptor.out)
        val isReusable = clazz.getDeclaredMethod("isReusable").apply { isAccessible = true }
        // txThread/rxThread are null (not alive) -> must NOT report reusable even when FDs look valid.
        assertFalse(isReusable.invoke(tap) as Boolean)
    }

    @Test
    fun socketDesyncCachesDnsFallbackAndUsesBoundedPoolAndBuffers() {
        var dohCalls = 0
        val proxy = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S1"),
            requestedPort = 0,
            networkSupplier = { null },
            dohFallbackResolver = { _, _, _ ->
                dohCalls++
                listOf("1.1.1.1")
            }
        )
        try {
            val host = "nonexistent-antidpi-cache-test.invalid"
            val first = proxy.resolveAddress(host)
            assertNotNull(first)
            assertEquals("1.1.1.1", first!!.hostAddress)
            assertEquals(1, dohCalls)

            // Repeated lookups (e.g., per UDP datagram or parallel TCP flows) must hit the TTL cache.
            repeat(5) {
                assertEquals("1.1.1.1", proxy.resolveAddress(host)?.hostAddress)
            }
            assertEquals("Expected DNS/DoH result to be served from TTL cache", 1, dohCalls)
            assertEquals(128, SocketDesyncInstance.MAX_WORKER_THREADS)
            assertEquals(32 * 1024, SocketDesyncInstance.RELAY_BUFFER_BYTES)
        } finally {
            proxy.close()
        }
    }

    @Test
    fun rootVethTapIptablesRestoreScriptIsValidAndBatchStdinWorks() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val buildScript = clazz.getDeclaredMethod("buildIptablesRestoreScript", String::class.java)
            .apply { isAccessible = true }
        val script = buildScript.invoke(null, "spltap0") as String
        assertTrue(script.contains("*filter\n"))
        assertTrue(script.contains(":SPLATE_ADPI_FWD - [0:0]\n"))
        assertTrue(script.contains("-A SPLATE_ADPI_FWD -i spltap0 -s 10.213.77.2/32 -j ACCEPT\n"))
        assertTrue(script.contains("*nat\n"))
        assertTrue(script.contains(":SPLATE_ADPI_NAT - [0:0]\n"))
        assertTrue(script.contains("-A SPLATE_ADPI_NAT -s 10.213.77.2/32 ! -o spltap0 -j MASQUERADE\n"))
        assertEquals(2, script.split("COMMIT").size - 1)
    }

    @Test
    fun bridgeVolatileWatchersProxySteadyMonitorAndXrayCapAreConfigured() {
        val bridge = Class.forName("com.igareck.antidpi.SplateIgareckBridge")
        val rootCheck = bridge.getMethod("isRootRunningProfile", String::class.java)
        val adbCheck = bridge.getMethod("isAdbRunningRequest", Long::class.javaPrimitiveType)
        assertFalse(rootCheck.invoke(null, "T1") as Boolean)
        assertFalse(adbCheck.invoke(null, 1L) as Boolean)

        val proxyService = Class.forName("com.igareck.antidpi.ProxyService")
        val steadyField = proxyService.getDeclaredField("STEADY_MONITOR_INTERVAL_MS").apply { isAccessible = true }
        assertEquals(8000L, steadyField.getLong(null))

        assertTrue(ServerProbeRepository.XRAY_PROBE_MAX_CONCURRENT_PROCESSES in 1..6)

        // Verify StopVerifier target classes reside in com.igareck.antidpi (never AppIdentity.PACKAGE_NAME).
        assertEquals("com.igareck.antidpi.PacketWorker", Class.forName("com.igareck.antidpi.PacketWorker").name)
        assertEquals("com.igareck.antidpi.WorkerBootstrapReceiver", Class.forName("com.igareck.antidpi.WorkerBootstrapReceiver").name)
        val stopVerifierBytes = Class.forName("com.igareck.antidpi.StopVerifier")
            .getResourceAsStream("StopVerifier.class")!!.use { it.readBytes() }
        val bytecodeText = String(stopVerifierBytes, StandardCharsets.ISO_8859_1)
        assertFalse("StopVerifier must not concatenate AppIdentity.PACKAGE_NAME with .PacketWorker", bytecodeText.contains(".PacketWorker"))
        assertFalse("StopVerifier must not concatenate AppIdentity.PACKAGE_NAME with .WorkerBootstrapReceiver", bytecodeText.contains(".WorkerBootstrapReceiver"))
    }

    @Test
    fun socketDesyncRelayUsesInfiniteReadTimeoutAndPreApi29FdAccessPreservesLiveSockets() {
        assertEquals(0, SocketDesyncInstance.RELAY_SO_TIMEOUT_MS)

        // Pre-API 29 path must never close the live Socket/DatagramSocket even when Android internal method is absent.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { srv ->
            Socket("127.0.0.1", srv.localPort).use { client ->
                AndroidOsDesyncSender.withSocketFd(client, sdkInt = 28) { it.valid() }
                assertFalse("Pre-API 29 FD access must not close live TCP socket", client.isClosed)
            }
        }
        java.net.DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { dgram ->
            AndroidOsDesyncSender.withDatagramSocketFd(dgram, sdkInt = 28) { it.valid() }
            assertFalse("Pre-API 29 FD access must not close live UDP socket", dgram.isClosed)
        }
    }

    @Test
    fun socketDesyncShutdownClosesRemainingClientsDuringConcurrentDisconnects() {
        val proxy = SocketDesyncInstance(SocketDesyncCatalog.resolve("S1"), 0, networkSupplier = { null })
        val executor = Executors.newSingleThreadExecutor()
        val clients = mutableListOf<Socket>()
        try {
            val port = proxy.start()
            repeat(16) {
                val client = Socket("127.0.0.1", port).also(clients::add)
                client.soTimeout = 3000
                client.getOutputStream().write(byteArrayOf(5, 1, 0))
                val input = client.getInputStream()
                assertEquals(5, input.read())
                assertEquals(0, input.read())
            }
            val disconnects = executor.submit { clients.take(8).forEach(Socket::close) }
            proxy.close()
            disconnects.get(3, TimeUnit.SECONDS)
            clients.drop(8).forEach { assertEquals(-1, it.getInputStream().read()) }
        } finally {
            proxy.close()
            clients.forEach(Socket::close)
            executor.shutdownNow()
        }
    }

    @Test
    fun socketDesyncInstanceCloseReleasesBoundPortForImmediateRebind() {
        val first = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S1"),
            requestedPort = 0,
            networkSupplier = { null }
        )
        val port = first.start()
        assertTrue(first.isRunning)
        assertTrue(port in 1024..65535)

        first.close()
        assertFalse(first.isRunning)
        assertEquals(0, first.boundPort)

        val second = SocketDesyncInstance(
            strategy = SocketDesyncCatalog.resolve("S2"),
            requestedPort = port,
            networkSupplier = { null }
        )
        try {
            assertEquals(port, second.start())
            assertTrue(second.isRunning)
        } finally {
            second.close()
            assertFalse(second.isRunning)
        }
    }

    @Test
    fun socketDesyncRuntimeUsesEphemeralPortAndEnforcesRfc1929Authentication() {
        try {
            val port = SocketDesyncRuntime.start("S1", restart = true)
            assertTrue("Expected ephemeral port, got $port", port in 1024..65535)
            assertNotEquals(ChainProxyConfig.IGARECK_SOCKS_PORT, port)
            val creds = SocketDesyncRuntime.activeCredentials
            assertNotNull("Expected generated SOCKS5 credentials", creds)

            // ChainProxyConfig must resolve to the live ephemeral port + credentials.
            val endpoint = ChainProxyConfig(mode = ChainProxyMode.IGARECK).localSocksOrNull()
            assertNotNull(endpoint)
            assertEquals(port, endpoint!!.port)
            assertEquals(creds!!.username, endpoint.username)
            assertEquals(creds.password, endpoint.password)

            // 1. Unauthenticated client (No-Auth only) must be rejected with 0xFF.
            Socket("127.0.0.1", port).use { noAuth ->
                noAuth.soTimeout = 3000
                noAuth.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                noAuth.getOutputStream().flush()
                assertEquals(0x05, noAuth.getInputStream().read())
                assertEquals(0xFF, noAuth.getInputStream().read())
            }

            // 2. Wrong RFC 1929 password must be rejected with status != 0.
            Socket("127.0.0.1", port).use { badPass ->
                badPass.soTimeout = 3000
                val out = badPass.getOutputStream()
                val inp = badPass.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x02))
                out.flush()
                assertEquals(0x05, inp.read())
                assertEquals(0x02, inp.read())
                val u = creds.username.toByteArray()
                val p = "wrong-password".toByteArray()
                out.write(byteArrayOf(0x01, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                assertEquals(0x01, inp.read())
                assertEquals(0x01, inp.read())
            }

            // 3. Valid RFC 1929 credentials succeed.
            Socket("127.0.0.1", port).use { good ->
                good.soTimeout = 3000
                val out = good.getOutputStream()
                val inp = good.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x02))
                out.flush()
                assertEquals(0x05, inp.read())
                assertEquals(0x02, inp.read())
                val u = creds.username.toByteArray()
                val p = creds.password.toByteArray()
                out.write(byteArrayOf(0x01, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                out.flush()
                assertEquals(0x01, inp.read())
                assertEquals(0x00, inp.read())
            }
        } finally {
            SocketDesyncRuntime.stop()
        }
    }

    @Test
    fun rootLoopbackGuardScriptAllowsRootAndAppUidAndRejectsOthers() {
        val clazz = Class.forName("com.igareck.antidpi.RootVethTap")
        val method = clazz.getDeclaredMethod("buildLoopbackGuardRestoreScript", Int::class.javaPrimitiveType, List::class.java)
            .apply { isAccessible = true }

        val script = method.invoke(null, 10552, listOf(43709, 43710)) as String
        assertTrue(script.contains(":SPLATE_ADPI_LO - [0:0]"))
        assertTrue(script.contains("-A SPLATE_ADPI_LO -d 127.0.0.1/32 -p tcp --dport 43709 -m owner --uid-owner 0 -j RETURN"))
        assertTrue(script.contains("-A SPLATE_ADPI_LO -d 127.0.0.1/32 -p tcp --dport 43709 -m owner --uid-owner 10552 -j RETURN"))
        assertTrue(script.contains("-A SPLATE_ADPI_LO -d 127.0.0.1/32 -p tcp --dport 43709 -j REJECT --reject-with tcp-reset"))
        assertTrue(script.contains("-A SPLATE_ADPI_LO -d 127.0.0.1/32 -p tcp --dport 43710 -m owner --uid-owner 10552 -j RETURN"))
        assertTrue(script.contains("-A SPLATE_ADPI_LO -d 127.0.0.1/32 -p tcp --dport 43710 -j REJECT --reject-with tcp-reset"))

        // Invalid appUid or out-of-range ports must never emit REJECT rules.
        val invalidUidScript = method.invoke(null, 0, listOf(43709)) as String
        assertFalse(invalidUidScript.contains("REJECT"))
        val invalidPortScript = method.invoke(null, 10552, listOf(0, -5, 70000)) as String
        assertFalse(invalidPortScript.contains("REJECT"))
    }
}
