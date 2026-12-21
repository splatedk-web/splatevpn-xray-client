package com.danieldk.splatevpn.vpn

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateApplication
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.widget.SplateAppWidgetProvider
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Real service, TUN, HEV and bundled Xray against local SOCKS/HTTP protocol fixtures. */
class BalancerServiceFailoverTest {
    @Suppress("DEPRECATION")
    private fun serviceRunning(context: Context) =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == SplateVpnService::class.java.name }

    @Test fun deadServerSwitchesToVerifiedBackupAndManualChoiceSurvivesRecovery() = verifyFailover(false)

    @Test fun hotStandbySkipsDiscoveryOnPayloadFailure() = verifyFailover(true)

    private fun verifyFailover(hotStandby: Boolean) = runBlocking {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val soakMillis = InstrumentationRegistry.getArguments().getString("failoverSoakMillis")?.let {
            requireNotNull(it.toLongOrNull()) { "failoverSoakMillis must be an integer" }
                .also { value -> require(value in 0L..600_000L) }
        } ?: 0L
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dependencies = EntryPointAccessors.fromApplication(app, SplateAppWidgetProvider.WidgetEntryPoint::class.java)
        val status = dependencies.vpnStatusManager()
        assumeTrue(status.state.value in setOf(VpnState.DISCONNECTED, VpnState.FAILED))
        assumeFalse(SplateVpnService.isServiceActive)
        assertNull("Grant ACTIVATE_VPN on the isolated QA emulator", VpnService.prepare(app))
        val settings = (app.applicationContext as SplateApplication).settingsManager
        val tor = EntryPointAccessors.fromApplication(app, TorSubscriptionWorker.Dependencies::class.java).torRepository()
        assumeFalse(tor.load().enabled)
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.get(repository) as AppDatabase
        val previousSettings = settings.preferenceSnapshot()
        val previousSelection = database.serverDao().getSelectedServerSync()?.id
        val previousState = status.state.value
        val previousError = status.errorMessage.value
        val neededOnboarding = settings.needsOnboarding.value
        val suffix = UUID.randomUUID().toString()
        val physical = requireNotNull(app.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork)
        val firstPeer = LocalSocksPeer(physical)
        val backupPeer = LocalSocksPeer(physical)
        val manualPeer = LocalSocksPeer(physical)
        val nodes = listOf(firstPeer, backupPeer, manualPeer).mapIndexed { index, peer ->
            requireNotNull(LinkParser.parse("socks5://127.0.0.1:${peer.port}"))
                .copy(id = "failover-$suffix-$index", name = "Local failover $index")
        }
        var host: ActivityScenario<ComponentActivity>? = null
        try {
            settings.completeOnboarding("en", "ru", "global", false)
            settings.setInitializedPresetSubscriptions(true)
            settings.setInitializedUniversalWhitelist()
            settings.setInitializedExpandedWhitelists()
            settings.setInitializedBlackLists()
            settings.setAutoUpdateInterval("off")
            settings.setAutoConnectOnBoot(false)
            settings.setChecksWifiOnly(false)
            settings.setAutoSelectServer(false)
            settings.setDnsRecoveryEnabled(true)
            settings.setMtu(1280)
            settings.setAdBlocker(false)
            settings.setBalancerPreferences(BalancerPreferences(mode = BalancerMode.FAILOVER,
                healthIntervalSeconds = if (soakMillis > 0) 10 else 2,
                failureConfirmations = if (soakMillis > 0) 3 else 2,
                metric = BalancerMetric.DOWNLOAD, warmStandby = hotStandby))
            database.withTransaction {
                database.serverDao().insertServers(nodes)
                settings.storeDisabledServerIds(database.serverDao().getAllServersSync().mapTo(hashSetOf()) { it.id } - nodes.take(2).map { it.id }.toSet())
                database.serverDao().setActiveServer(nodes.first().id)
            }
            SplateVpnService.clearDeadServers()
            host = ActivityScenario.launch(ComponentActivity::class.java)
            ContextCompat.startForegroundService(app, Intent(app, SplateVpnService::class.java).setAction("START"))
            awaitCondition(30_000, { "Initial VPN state: ${status.state.value}, local replies: ${firstPeer.responses.get()}" }) {
                status.state.value == VpnState.CONNECTED && firstPeer.responses.get() > 0
            }
            assertEquals(nodes.first().id, status.connectedServerId)
            val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
            awaitCondition(5_000, { "No VPN network with MTU 1280 appeared" }) {
                connectivity.allNetworks.any { network ->
                    connectivity.getNetworkCapabilities(network)?.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_VPN
                    ) == true && connectivity.getLinkProperties(network)?.interfaceName
                        ?.let { java.net.NetworkInterface.getByName(it)?.mtu } == 1280
                }
            }
            assertTrue(java.io.File(app.filesDir, "hev-socks5-tunnel.yaml").readLines().contains("  mtu: 1280"))
            if (soakMillis > 0) {
                settings.setAutoSelectServer(true)
                val until = android.os.SystemClock.elapsedRealtime() + soakMillis
                while (android.os.SystemClock.elapsedRealtime() < until) {
                    delay(minOf(30_000L, until - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                    assertEquals(VpnState.CONNECTED, status.state.value)
                    assertEquals(nodes.first().id, status.connectedServerId)
                    android.util.Log.i("BalancerSoak", "Healthy soak: ${soakMillis - (until - android.os.SystemClock.elapsedRealtime())} ms")
                }
            }
            val probes = ServerRepository::class.java.getDeclaredField("probes").apply { isAccessible = true }
                .get(repository) as ServerProbeRepository
            probes.currentNetworkKey()
            if (hotStandby) {
                settings.setAutoSelectServer(true)
                awaitCondition(30_000, { "No automatic payload check for standby" }) {
                    probes.verifiedDelays.value[nodes[1].id]?.payloadCheckedAt != null
                }
                val proof = requireNotNull(probes.verifiedDelays.value[nodes[1].id])
                assertNotNull(proof.payloadCheckedAt)
                val reserve = repository.autoSelectFastestServer(
                    excludeIds = setOf(nodes.first().id), urgent = true, commitSelection = false, allowSpeedProbe = false
                )
                assertEquals(nodes[1].id, reserve?.id)
                assertSame("Already verified reserve should skip discovery", proof, probes.verifiedDelays.value[nodes[1].id])
                assertEquals(nodes.first().id, status.connectedServerId)
            } else {
                repeat(5) { probes.qualityTracker.recordFailure(nodes[1].id) }
                assertTrue(probes.qualityTracker.isQuarantined(nodes[1].id))
                // The reserve has recovered while its old five-minute quarantine still exists.
                delay(10_100)
                assertTrue("A quarantined reserve must be probed while normal candidates still remain",
                    repository.getRankedCandidateServers().any { it.id == nodes[1].id })
                settings.setAutoSelectServer(true)
            }
            assertTrue(repository.testPingViaXray(timeoutMs = 8000) > 0)
            val failedAt = android.os.SystemClock.elapsedRealtime()
            val dnsBeforeCutoff = settings.getDnsProvider()
            android.util.Log.i("BalancerSoak", "Stop primary downloads after 16 KiB; small HTTPS health requests stay usable")
            firstPeer.cutoffLargeTransfers()
            Socket("127.0.0.1", firstPeer.port).use { assertTrue(it.isConnected) }
            assertTrue("The partial-data failure must keep HTTPS 204 working", repository.testPingViaXray(timeoutMs = 8000) > 0)
            awaitCondition(65_000, { "Emergency switch state: ${status.state.value}, backup replies: ${backupPeer.responses.get()}" }) {
                status.state.value == VpnState.CONNECTED && status.connectedServerId == nodes[1].id
            }
            assertTrue("The replacement must carry real HTTP through Xray", backupPeer.responses.get() > 0)
            assertTrue("The primary must have hit the 16 KiB data cutoff", firstPeer.truncations.get() > 0)
            assertFalse("Verified reserve success must close the half-open recovery probe",
                probes.qualityTracker.isQuarantined(nodes[1].id))
            assertEquals(nodes[1].id, database.serverDao().getSelectedServerSync()?.id)
            assertTrue("A failed server must remain quarantined after switching", nodes.first().id in SplateVpnService.deadServerIds)
            assertTrue("Main replacement tunnel must pass HTTPS", repository.testPingViaXray(timeoutMs = 8000) > 0)
            assertEquals("A payload cutoff must not change the DNS provider", dnsBeforeCutoff, settings.getDnsProvider())
            assertNull("A partial transfer is not a resolver outage", status.temporaryDnsProvider.value)
            android.util.Log.i("BalancerSoak", "Replacement CONNECTED and HTTPS verified after ${android.os.SystemClock.elapsedRealtime() - failedAt} ms")
            if (hotStandby) return@runBlocking

            android.util.Log.i("BalancerSoak", "Inject backup traffic blackhole; no enabled reserve remains")
            backupPeer.blackhole()
            awaitCondition(65_000, { "The service did not enter recovery: ${status.state.value}" }) {
                status.state.value == VpnState.RECONNECTING
            }
            settings.setServersEnabled(setOf(nodes[2].id), true)
            // The physical-network callback invalidates probes when the upstream changes.
            status.invalidateNetworkChecks()
            awaitCondition(45_000, { "Search stopped after network invalidation: ${status.state.value}" }) {
                status.state.value == VpnState.CONNECTED && status.connectedServerId == nodes[2].id
            }
            assertTrue("Recovered tunnel must pass HTTPS", repository.testPingViaXray(timeoutMs = 8000) > 0)
            manualPeer.blackhole()
            awaitCondition(65_000, { "Expected recovery before manual selection" }) {
                status.state.value == VpnState.RECONNECTING
            }
            firstPeer.restore()
            repository.setActiveServer(nodes.first().id)
            settings.setAutoSelectServer(false)
            app.startService(Intent(app, SplateVpnService::class.java).setAction("RELOAD"))
            awaitCondition(30_000, { "Manual reload state: ${status.state.value}" }) {
                status.state.value == VpnState.CONNECTED && status.connectedServerId == nodes.first().id
            }
            delay(4_000)
            assertEquals(nodes.first().id, database.serverDao().getSelectedServerSync()?.id)
            assertEquals(nodes.first().id, status.connectedServerId)
            assertFalse(settings.isAutoSelectServer())
            assertTrue(manualPeer.responses.get() > 0)
        } finally {
            withContext(NonCancellable) {
                app.startService(Intent(app, SplateVpnService::class.java).setAction("STOP"))
                withTimeout(25_000) { while (serviceRunning(app)) delay(50) }
                firstPeer.close(); backupPeer.close(); manualPeer.close()
                database.withTransaction {
                    nodes.forEach { database.serverDao().deleteServer(it.id) }
                    previousSelection?.let { database.serverDao().setActiveServer(it) }
                }
                settings.restorePreferenceSnapshot(previousSettings)
                if (neededOnboarding) settings.showOnboarding()
                status.setState(previousState, previousError)
                SplateVpnService.clearDeadServers()
                host?.close()
            }
        }
    }

    @Test fun activeVpnResumesOnMobileWhileWifiSearchIsStalled() = verifyNetworkHandoff(VpnState.CONNECTED)

    @Test fun backgroundRecoveryResumesOnMobileWhileWifiSearchIsStalled() = verifyNetworkHandoff(VpnState.RECONNECTING)

    @Test fun manualServerCarriesAppTrafficAcrossRepeatedHandovers() = verifyNetworkHandoff(null)

    private fun verifyNetworkHandoff(searchState: VpnState?): Unit = runBlocking {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        if (searchState == null) assumeTrue(Build.VERSION.SDK_INT >= 31)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        fun transport(network: Network?, kind: Int) =
            network?.let(connectivity::getNetworkCapabilities)?.hasTransport(kind) == true
        fun underlying() = NetworkAccessPolicy.underlyingVpnNetwork()
        fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

        val wifi = requireNotNull(connectivity.activeNetwork)
        assumeTrue(transport(wifi, NetworkCapabilities.TRANSPORT_WIFI))
        assumeTrue(connectivity.allNetworks.any { transport(it, NetworkCapabilities.TRANSPORT_CELLULAR) })
        val dependencies = EntryPointAccessors.fromApplication(app, SplateAppWidgetProvider.WidgetEntryPoint::class.java)
        val status = dependencies.vpnStatusManager()
        assumeTrue(status.state.value in setOf(VpnState.DISCONNECTED, VpnState.FAILED))
        assumeFalse(SplateVpnService.isServiceActive)
        assertNull("Grant ACTIVATE_VPN on the isolated QA emulator", VpnService.prepare(app))
        val application = app.applicationContext as SplateApplication
        val tor = EntryPointAccessors.fromApplication(app, TorSubscriptionWorker.Dependencies::class.java).torRepository()
        assumeFalse(tor.load().enabled)
        val settings = application.settingsManager
        val repository = EntryPointAccessors.fromApplication(app, SubscriptionUpdateWorker.WorkerDependencies::class.java).serverRepository()
        val database = ServerRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.get(repository) as AppDatabase
        val previousSettings = settings.preferenceSnapshot()
        val previousSelection = database.serverDao().getSelectedServerSync()?.id
        val previousState = status.state.value
        val previousError = status.errorMessage.value
        val neededOnboarding = settings.needsOnboarding.value
        val primary = LocalSocksPeer(::underlying)
        val backup = LocalSocksPeer(::underlying, holdBeforeConnect = { it == wifi })
        val nodes = listOf(primary, backup).mapIndexed { index, peer ->
            requireNotNull(LinkParser.parse("socks5://127.0.0.1:${peer.port}"))
                .copy(id = "handoff-${UUID.randomUUID()}", name = "Handoff fixture $index")
        }
        var host: ActivityScenario<ComponentActivity>? = null
        try {
            settings.completeOnboarding("en", "ru", "global", false)
            settings.setInitializedPresetSubscriptions(true)
            settings.setInitializedUniversalWhitelist()
            settings.setInitializedExpandedWhitelists()
            settings.setInitializedBlackLists()
            settings.setAutoUpdateInterval("off")
            settings.setAutoConnectOnBoot(false)
            settings.setChecksWifiOnly(false)
            settings.setAutoSelectServer(false)
            if (searchState == null) {
                settings.setMtu(1500)
                settings.setAutoMtu(true)
                settings.setMultiEgressConfig(com.danieldk.splatevpn.data.MultiEgressConfig(aiServerId = "removed"))
                settings.setReserves(mapOf("ai-egress" to nodes.last().id))
                settings.setRoutingMode("global")
                settings.setGlobalAppProxy(true)
                settings.storeAdvancedRouting(AdvancedRoutingRules.encode(listOf(
                    AdvancedRouteRule("handover", "Test peer", ips = listOf("192.0.2.17/32"), outbound = "proxy")
                )))
            }
            settings.setAdBlocker(false)
            settings.setBalancerPreferences(BalancerPreferences(mode = BalancerMode.FAILOVER,
                healthIntervalSeconds = 2, failureConfirmations = 2,
                metric = BalancerMetric.DOWNLOAD, warmStandby = false))
            database.withTransaction {
                database.serverDao().insertServers(nodes)
                val enabled = nodes.mapTo(hashSetOf()) { it.id }
                settings.storeDisabledServerIds(database.serverDao().getAllServersSync().mapTo(hashSetOf()) { it.id } - enabled)
                database.serverDao().setActiveServer(nodes.first().id)
            }
            SplateVpnService.clearDeadServers()
            host = ActivityScenario.launch(ComponentActivity::class.java)
            ContextCompat.startForegroundService(app, Intent(app, SplateVpnService::class.java).setAction("START"))
            awaitCondition(30_000, { "VPN never carried traffic on Wi-Fi: ${status.state.value}" }) {
                underlying() == wifi && status.state.value == VpnState.CONNECTED &&
                    status.connectedServerId == nodes.first().id && (searchState == null || primary.responsesOn(wifi) > 0)
            }

            if (searchState == null) {
                fun vpnInterface() = connectivity.allNetworks.firstOrNull {
                    transport(it, NetworkCapabilities.TRANSPORT_VPN)
                }?.let { connectivity.getLinkProperties(it)?.interfaceName }
                fun probe(): String {
                    val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("nc -q 5 -w 5 -W 5 192.0.2.17 443")
                    return ParcelFileDescriptor.AutoCloseInputStream(stdout).bufferedReader().use { reader ->
                        ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { writer ->
                            writer.write("*test".toByteArray())
                        }
                        reader.readLine().orEmpty()
                    }
                }
                // CONNECTED can precede publication of both LinkProperties and the shell UID's route.
                suspend fun awaitRoute(kind: Int, previous: String? = null): String {
                    var verified: String? = null
                    awaitCondition(20_000, { "VPN kept $previous or failed to carry traffic on ${underlying()}" }) {
                        val network = underlying()
                        val tun = vpnInterface()
                        if (network == null || tun == null || tun == previous || !transport(network, kind) ||
                            status.state.value != VpnState.CONNECTED || probe() != network.networkHandle.toString()
                        ) return@awaitCondition false
                        verified = tun
                        true
                    }
                    val name = requireNotNull(verified)
                    val effective = status.insights.link.value
                    assertTrue(effective.mtu in 1280..1400)
                    assertEquals(effective.mtu, java.net.NetworkInterface.getByName(name).mtu)
                    assertTrue(java.io.File(app.filesDir, "hev-socks5-tunnel.yaml").readLines()
                        .contains("  mtu: ${effective.mtu}"))
                    assertEquals(1500, settings.getMtu())
                    assertEquals(1, effective.failed)
                    assertTrue("ai-egress" in status.failedMultiEgressTags.value)
                    return name
                }
                var previousInterface = awaitRoute(NetworkCapabilities.TRANSPORT_WIFI)
                assertEquals(wifi, underlying())
                for (mobile in listOf(true, false, true)) {
                    shell(if (mobile) "svc wifi disable" else "svc wifi enable")
                    val kind = if (mobile) NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI
                    previousInterface = awaitRoute(kind, previousInterface)
                    assertEquals(nodes.first().id, status.connectedServerId)
                }
                return@runBlocking
            }
            settings.setAutoSelectServer(true)
            primary.blackhole()
            awaitCondition(40_000, { "No backup probe stalled on Wi-Fi during $searchState: ${status.state.value}" }) {
                status.state.value == searchState && backup.stalledConnections.get() > 0
            }
            val switchedAt = SystemClock.elapsedRealtime()
            shell("svc wifi disable")
            awaitCondition(15_000, { "VPN did not select cellular: ${underlying()}" }) {
                transport(underlying(), NetworkCapabilities.TRANSPORT_CELLULAR)
            }
            val mobile = requireNotNull(underlying())
            awaitCondition(20_000, { "VPN did not recover traffic on cellular: ${status.state.value}" }) {
                status.state.value == VpnState.CONNECTED && status.connectedServerId == nodes.last().id && backup.responsesOn(mobile) > 0
            }
            val cellularMs = SystemClock.elapsedRealtime() - switchedAt
            assertTrue("Recovered mobile VPN must pass HTTPS", repository.testPingViaXray(timeoutMs = 8_000) > 0)

            val restoredAt = SystemClock.elapsedRealtime()
            shell("svc wifi enable")
            awaitCondition(20_000, { "VPN did not return to Wi-Fi: ${underlying()}" }) {
                transport(underlying(), NetworkCapabilities.TRANSPORT_WIFI)
            }
            val restoredWifi = requireNotNull(underlying())
            awaitCondition(20_000, { "VPN did not recover traffic on restored Wi-Fi: ${status.state.value}" }) {
                status.state.value == VpnState.CONNECTED && status.connectedServerId == nodes.last().id && backup.responsesOn(restoredWifi) > 0
            }
            assertTrue("VPN must pass HTTPS on the restored Wi-Fi", repository.testPingViaXray(timeoutMs = 8_000) > 0)
            assertEquals(VpnState.CONNECTED, status.state.value)
            assertEquals(nodes.last().id, status.connectedServerId)
            android.util.Log.i("BalancerHandoff", "$searchState: mobile traffic restored in ${cellularMs} ms. " +
                "Wi-Fi HTTPS verified after ${SystemClock.elapsedRealtime() - restoredAt} ms")
        } finally {
            withContext(NonCancellable) {
                shell("svc wifi enable")
                primary.close()
                backup.close()
                app.startService(Intent(app, SplateVpnService::class.java).setAction("STOP"))
                withTimeout(25_000) { while (serviceRunning(app)) delay(50) }
                database.withTransaction {
                    nodes.forEach { database.serverDao().deleteServer(it.id) }
                    previousSelection?.let { database.serverDao().setActiveServer(it) }
                }
                settings.restorePreferenceSnapshot(previousSettings)
                if (neededOnboarding) settings.showOnboarding()
                status.setState(previousState, previousError)
                SplateVpnService.clearDeadServers()
                host?.close()
            }
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long, message: () -> String, reached: () -> Boolean) {
        val complete = withTimeoutOrNull(timeoutMs) {
            while (!reached()) delay(100)
            true
        }
        assertTrue(message(), complete == true)
    }

    internal class LocalSocksPeer(
        private val physicalNetwork: () -> Network?,
        private val allowDestination: (String) -> Boolean = { true },
        private val holdBeforeConnect: (Network) -> Boolean = { false }
    ) : Closeable {
        constructor(physical: Network, allowDestination: (String) -> Boolean = { true }) :
            this({ physical }, allowDestination)

        private val listener = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val clients = ConcurrentHashMap.newKeySet<Socket>()
        private val networkResponses = ConcurrentHashMap<Network, AtomicInteger>()
        val port = listener.localPort
        val responses = AtomicInteger()
        val truncations = AtomicInteger()
        val stalledConnections = AtomicInteger()
        fun responsesOn(network: Network): Int = networkResponses[network]?.get() ?: 0
        @Volatile private var blocked = false
        @Volatile private var limited = false
        fun blackhole() { blocked = true; clients.forEach { runCatching { it.close() } } }
        fun cutoffLargeTransfers() { limited = true }
        fun restore() { blocked = false; limited = false }

        init {
            Thread {
                while (!listener.isClosed) {
                    val socket = try { listener.accept() } catch (_: java.io.IOException) { break }
                    clients.add(socket)
                    Thread {
                        try { socket.use(::respond) } catch (_: java.io.IOException) { }
                        finally { clients.remove(socket) }
                    }.apply { isDaemon = true; start() }
                }
            }.apply { isDaemon = true; start() }
        }

        private fun respond(socket: Socket) {
            socket.soTimeout = 5_000
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            if (input.readUnsignedByte() != 5) return
            input.readFully(ByteArray(input.readUnsignedByte()))
            output.write(byteArrayOf(5, 0)); output.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 1) return
            input.readUnsignedByte()
            val host = when (input.readUnsignedByte()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress!!
                3 -> ByteArray(input.readUnsignedByte()).also(input::readFully).toString(Charsets.UTF_8)
                4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress!!
                else -> return
            }
            val port = input.readUnsignedShort()
            if (blocked || !allowDestination(host)) return
            val physical = physicalNetwork() ?: return
            // Reserved test destination, reachable only through this SOCKS fixture.
            if (host == "192.0.2.17" && port == 443) {
                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                output.flush()
                if (input.read() != 42) return
                output.write((physical.networkHandle.toString() + "\n").toByteArray())
                output.flush()
                return
            }
            if (holdBeforeConnect(physical)) {
                stalledConnections.incrementAndGet()
                try {
                    socket.soTimeout = 45_000
                    input.read()
                } finally {
                    stalledConnections.decrementAndGet()
                }
                return
            }
            Socket().use { upstream ->
                clients.add(upstream)
                try {
                    physical.bindSocket(upstream)
                    upstream.connect(java.net.InetSocketAddress(host, port), 5000)
                    upstream.soTimeout = 10_000
                    output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); output.flush()
                    val upload = Thread {
                        runCatching { input.copyTo(upstream.getOutputStream()); upstream.shutdownOutput() }
                    }.apply { isDaemon = true; start() }
                    try {
                        val buffer = ByteArray(16 * 1024)
                        val remote = upstream.getInputStream()
                        var received = 0
                        while (!blocked) {
                            val count = remote.read(buffer)
                            if (count < 0) break
                            val allowed = if (limited) minOf(count, (16_384 - received).coerceAtLeast(0)) else count
                            if (allowed > 0) { output.write(buffer, 0, allowed); output.flush() }
                            received += allowed
                            responses.incrementAndGet()
                            networkResponses.computeIfAbsent(physical) { AtomicInteger() }.incrementAndGet()
                            if (allowed < count || (limited && received >= 16_384)) {
                                truncations.incrementAndGet()
                                break
                            }
                        }
                    } finally { socket.close(); upstream.close(); upload.join(1000) }
                } finally { clients.remove(upstream) }
            }
        }

        override fun close() {
            listener.close()
            clients.forEach { runCatching { it.close() } }
        }
    }
}
