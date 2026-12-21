package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.FailureReason
import com.danieldk.splatevpn.data.MultiEgressConfig
import com.danieldk.splatevpn.data.NetworkQualityStore
import com.danieldk.splatevpn.data.NodeHealthState
import com.danieldk.splatevpn.data.PersistedNodeQuality
import com.danieldk.splatevpn.data.ScoringPriority
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.ServerQualityTracker
import com.danieldk.splatevpn.data.diversityBucketKey
import com.danieldk.splatevpn.data.latencyImproves
import com.danieldk.splatevpn.data.selectDiverseStandbyPool
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class BalancerInternalsTest {
    @Test fun transientJitterCannotMoveTrafficToAnotherExit() {
        val window = StableLatencyWindow()
        assertNull(window.record(80))
        assertNull(window.record(82))
        assertEquals(82L, window.record(800))
        assertEquals(79L, window.record(79))
        assertEquals(300L, window.record(300))
        assertEquals(300L, window.record(320))
        assertEquals(70L, window.record(70))
        window.reset()
        assertNull(window.record(700))
        assertNull(window.record(-1))
        assertNull(window.record(300))
        assertNull(window.record(310))
        assertFalse(latencyImproves(90, 60, 40, 0.30f))
        assertFalse(latencyImproves(300, 250, 40, 0.30f))
        assertFalse(latencyImproves(300, -1, 40, 0.30f))
        assertTrue(latencyImproves(300, 210, 40, 0.30f))
    }


    private fun sampleNode(
        id: String,
        address: String,
        protocol: String = "vless",
        port: Int = 443,
        security: String = "tls"
    ) = ServerNode(
        id = id,
        name = "Node $id",
        protocol = protocol,
        address = address,
        port = port,
        uuid = "11111111-2222-3333-4444-555555555555",
        security = security,
        sni = "example.com"
    )

    @Test
    fun batchTestConfigMapsEachInboundToDedicatedOutboundAndFragment() {
        val gen = XrayConfigGenerator()
        val entries = listOf(
            XrayConfigGenerator.BatchProbeEntry(
                node = sampleNode("a", "198.51.100.10"),
                socksPort = 31001,
                localProxyAccess = LocalProxyCredentials("u1", "p1"),
                enableTlsFragment = true,
                tlsFragmentLength = "10-20",
                tlsFragmentInterval = "5-10"
            ),
            XrayConfigGenerator.BatchProbeEntry(
                node = sampleNode("b", "203.0.113.20"),
                socksPort = 31002,
                localProxyAccess = LocalProxyCredentials("u2", "p2"),
                enableTlsFragment = false
            )
        )
        val root = JsonParser.parseString(gen.generateBatchTestConfig(entries)).asJsonObject
        val inbounds = root.getAsJsonArray("inbounds")
        val outbounds = root.getAsJsonArray("outbounds")
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")

        assertEquals(2, inbounds.size())
        assertEquals(31001, inbounds[0].asJsonObject["port"].asInt)
        assertEquals(31002, inbounds[1].asJsonObject["port"].asInt)

        val tags = outbounds.map { it.asJsonObject["tag"].asString }
        assertTrue("proxy-batch-0" in tags)
        assertTrue("fragment-batch-0" in tags)
        assertTrue("proxy-batch-1" in tags)
        assertFalse("fragment-batch-1" in tags)

        val proxy0 = outbounds.first { it.asJsonObject["tag"].asString == "proxy-batch-0" }.asJsonObject
        assertEquals("fragment-batch-0", proxy0.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")["dialerProxy"].asString)

        val batchRules = rules.map { it.asJsonObject }.filter { it.has("inboundTag") && !it.has("port") }
        assertEquals(2, batchRules.size)
        assertEquals("proxy-batch-0", batchRules[0]["outboundTag"].asString)
        assertEquals("proxy-batch-1", batchRules[1]["outboundTag"].asString)
    }

    @Test
    fun hotStandbyPoolAndStatsApiAreWiredIntoGeneratedXrayConfig() {
        val gen = XrayConfigGenerator()
        val primary = sampleNode("primary", "198.51.100.1")
        val standby1 = sampleNode("s1", "203.0.113.1")
        val standby2 = sampleNode("s2", "192.0.2.1")

        val generated = gen.generate(
            XrayConfigRequest(
                node = primary,
                hotStandbyNodes = listOf(standby1, standby2),
                advancedRules = listOf(com.danieldk.splatevpn.data.AdvancedRouteRule(
                    "service", "Service", domains = listOf("example.org"), targetServerId = standby1.id
                )),
                allAvailableServers = listOf(standby1, standby2),
                statsApiPort = 39011
            )
        )
        val root = generated.root
        assertTrue(root.has("stats"))
        assertTrue(root.has("api"))
        assertEquals("splate-api", root.getAsJsonObject("api")["tag"].asString)

        assertTrue(root.has("burstObservatory"))
        val balancers = root.getAsJsonObject("routing").getAsJsonArray("balancers")
        assertEquals(1, balancers.size())
        assertEquals(XrayConfigGenerator.HOT_STANDBY_BALANCER_TAG, balancers[0].asJsonObject["tag"].asString)
        assertEquals("leastPing", balancers[0].asJsonObject.getAsJsonObject("strategy")["type"].asString)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals("splate-api", rules[0].asJsonObject["outboundTag"].asString)
        assertEquals(XrayConfigGenerator.HOT_STANDBY_BALANCER_TAG, rules.last().asJsonObject["balancerTag"].asString)

        val ruleList = rules.map { it.asJsonObject }
        val tgIpIdx = ruleList.indexOfFirst { it.getAsJsonArray("ip")?.any { ip -> ip.asString == "geoip:telegram" } == true }
        val tgDomainIdx = ruleList.indexOfFirst { it.getAsJsonArray("domain")?.any { d -> d.asString == "geosite:telegram" } == true }
        val ruIpIdx = ruleList.indexOfFirst { it.getAsJsonArray("ip")?.any { ip -> ip.asString == "geoip:ru" } == true }
        assertTrue("Telegram IP rule must exist", tgIpIdx >= 0)
        assertTrue("Telegram domain rule must exist", tgDomainIdx >= 0)
        assertTrue("Telegram rules must precede geoip:ru", tgIpIdx < ruIpIdx && tgDomainIdx < ruIpIdx)
        assertEquals(listOf("geoip:telegram"), ruleList[tgIpIdx].getAsJsonArray("ip").map { it.asString })
        assertEquals(XrayConfigGenerator.HOT_STANDBY_BALANCER_TAG, ruleList[tgIpIdx]["balancerTag"].asString)
        assertEquals(XrayConfigGenerator.HOT_STANDBY_BALANCER_TAG, ruleList[tgDomainIdx]["balancerTag"].asString)

        val remoteDnsRule = ruleList.first { it.getAsJsonArray("ip")?.any { ip -> ip.asString == "1.1.1.1" } == true }
        assertEquals(XrayConfigGenerator.HOT_STANDBY_BALANCER_TAG, remoteDnsRule["balancerTag"].asString)

        // Captive portal / health check probe targets must remain pinned to primary proxy outbound.
        val captiveRule = ruleList.first {
            it.getAsJsonArray("domain")?.any { d -> d.asString == "domain:connectivitycheck.gstatic.com" } == true
        }
        assertEquals("proxy", captiveRule["outboundTag"].asString)

        val outboundTags = root.getAsJsonArray("outbounds").map { it.asJsonObject["tag"].asString }
        assertTrue("proxy-standby-1" in outboundTags)
        assertTrue("proxy-standby-2" in outboundTags)
        val selectors = balancers[0].asJsonObject.getAsJsonArray("selector").map { it.asString }
        val observed = root.getAsJsonObject("burstObservatory").getAsJsonArray("subjectSelector").map { it.asString }
        assertEquals(selectors, observed)
        assertEquals(listOf("proxy", "proxy-standby-1", "proxy-standby-2"),
            outboundTags.filter { tag -> selectors.any { tag.startsWith(it) } })
        assertTrue("dedicated-server-s1" in outboundTags)
    }

    @Test
    fun networkTransitionMonitorPrefersValidatedUsableTransports() {
        val unvalidatedWifi = NetworkTransitionMonitor.TransportCandidate(
            transport = PhysicalTransport.WIFI,
            internet = true,
            unrestricted = true,
            notVpn = true,
            validated = false
        )
        val validatedCellular = NetworkTransitionMonitor.TransportCandidate(
            transport = PhysicalTransport.CELLULAR,
            internet = true,
            unrestricted = true,
            notVpn = true,
            validated = true
        )
        val captiveWifi = unvalidatedWifi.copy(validated = true, captivePortal = true)
        val suspendedWifi = unvalidatedWifi.copy(validated = true, suspended = true)

        assertEquals(
            PhysicalTransport.CELLULAR,
            NetworkTransitionMonitor.selectBestTransportCandidate(listOf(unvalidatedWifi, validatedCellular))
        )
        assertEquals(
            PhysicalTransport.CELLULAR,
            NetworkTransitionMonitor.selectBestTransportCandidate(listOf(captiveWifi, suspendedWifi, validatedCellular))
        )
        assertEquals(
            PhysicalTransport.NONE,
            NetworkTransitionMonitor.selectBestTransportCandidate(listOf(captiveWifi, suspendedWifi))
        )
    }

    @Test
    fun xrayStatsClientParsesOutboundTrafficJson() {
        val sampleJson = """
            {
              "stat": [
                {"name": "outbound>>>proxy>>>traffic>>>uplink", "value": "1024"},
                {"name": "outbound>>>proxy>>>traffic>>>downlink", "value": 8192},
                {"name": "outbound>>>ai-egress>>>traffic>>>downlink", "value": 4096},
                {"name": "outbound>>>block>>>traffic>>>uplink", "value": 512}
              ]
            }
        """.trimIndent()
        val parsed = XrayStatsClient.parseStatsQueryJson(sampleJson)
        assertEquals(1024L, parsed["proxy"]?.uplinkBytes)
        assertEquals(8192L, parsed["proxy"]?.downlinkBytes)
        assertEquals(9216L, parsed["proxy"]?.totalBytes)
        assertEquals(4096L, parsed["ai-egress"]?.downlinkBytes)
        assertEquals(512L, parsed["block"]?.uplinkBytes)
    }

    @Test
    fun balancerPowerPolicyStretchesIntervalsAndSkipsActiveProbesDuringLiveTraffic() {
        assertEquals(10_000L, BalancerPowerPolicy.effectiveHealthIntervalMs(10, isScreenInteractive = true, isPowerSaveMode = false, batteryPercent = 80))
        assertEquals(45_000L, BalancerPowerPolicy.effectiveHealthIntervalMs(10, isScreenInteractive = false, isPowerSaveMode = false, batteryPercent = 80))
        assertEquals(60_000L, BalancerPowerPolicy.effectiveHealthIntervalMs(10, isScreenInteractive = true, isPowerSaveMode = true, batteryPercent = 80))
        assertEquals(60_000L, BalancerPowerPolicy.effectiveHealthIntervalMs(10, isScreenInteractive = true, isPowerSaveMode = false, batteryPercent = 12))

        assertTrue(BalancerPowerPolicy.shouldSkipActiveHealthProbe(deltaRxBytes = 12_000L, deltaTxBytes = 2_000L, recentXrayErrors = 0, msSinceLastActiveProbe = 10_000L, failedSamples = 0))
        assertFalse(BalancerPowerPolicy.shouldSkipActiveHealthProbe(deltaRxBytes = 12_000L, deltaTxBytes = 2_000L, recentXrayErrors = 0, msSinceLastActiveProbe = 10_000L, failedSamples = 0, trustAggregateTraffic = false))
        assertFalse(BalancerPowerPolicy.shouldSkipActiveHealthProbe(deltaRxBytes = 12_000L, deltaTxBytes = 2_000L, recentXrayErrors = 1, msSinceLastActiveProbe = 10_000L, failedSamples = 0))
        assertFalse(BalancerPowerPolicy.shouldSkipActiveHealthProbe(deltaRxBytes = 12_000L, deltaTxBytes = 2_000L, recentXrayErrors = 0, msSinceLastActiveProbe = 50_000L, failedSamples = 0))

        assertTrue(BalancerPowerPolicy.shouldRunStandbyRefresh(isScreenInteractive = true, isPowerSaveMode = false, batteryPercent = 50))
        assertFalse(BalancerPowerPolicy.shouldRunStandbyRefresh(isScreenInteractive = false, isPowerSaveMode = false, batteryPercent = 50))
        assertFalse(BalancerPowerPolicy.shouldRunStandbyRefresh(isScreenInteractive = true, isPowerSaveMode = false, batteryPercent = 15))
    }

    @Test
    fun tunnelStallDetectorCatchesBlackholeAndMultiEgressErrorBursts() {
        var now = 1_000L
        val detector = TunnelStallDetector { now }

        assertFalse(detector.recordTrafficSample(totalRxBytes = 10_000L, totalTxBytes = 5_000L, nowMs = now))
        now += 2_000L
        assertFalse(detector.recordTrafficSample(totalRxBytes = 10_000L, totalTxBytes = 10_000L, nowMs = now))
        now += 5_000L
        assertTrue(detector.recordTrafficSample(totalRxBytes = 10_000L, totalTxBytes = 15_000L, nowMs = now))
        assertTrue(detector.consumePrimaryStallTrigger())
        assertFalse(detector.consumePrimaryStallTrigger())

        // Loopback resets must be ignored
        repeat(6) {
            assertNull(detector.recordXrayLogLine("read tcp 127.0.0.1:10808 -> connection reset by peer", now))
        }
        assertFalse(detector.consumePrimaryStallTrigger())

        repeat(6) {
            assertNull(detector.recordXrayLogLine("[dedicated-server-one] failed to dial: i/o timeout", now))
            assertNull(detector.recordXrayLogLine("[proxy-standby-1] failed to dial: i/o timeout", now))
        }
        assertFalse(detector.consumePrimaryStallTrigger())

        // Multi-Egress error burst isolates the failing tag instead of condemning primary proxy
        assertNull(detector.recordXrayLogLine("[Warning] [ai-egress] failed to dial: i/o timeout", now))
        assertNull(detector.recordXrayLogLine("[Warning] [ai-egress] failed to dial: connection reset by peer", now + 500L))
        assertEquals(
            MultiEgressConfig.AI_OUTBOUND_TAG,
            detector.recordXrayLogLine("[Warning] [ai-egress] failed to dial: unexpected eof", now + 1000L)
        )
        assertFalse(detector.consumePrimaryStallTrigger())
    }

    @Test
    fun unifiedQuarantineAndAdaptiveScoringSynchronizeStateMachine() {
        var now = 10_000L
        val quality = ServerQualityTracker { now }
        val quarantine = ServerQuarantineTracker(wallClock = { now }, deadServerClock = { now }, qualityTracker = quality)

        assertEquals(NodeHealthState.HEALTHY, quarantine.healthStateOf("n1"))
        quality.recordSuccess("n1", 45L)
        assertTrue(quality.adaptiveScore("n1", ScoringPriority.LATENCY) > quality.adaptiveScore("unknown", ScoringPriority.LATENCY))

        quarantine.markDeadServer("n1", FailureReason.TCP_UNREACHABLE)
        assertEquals(NodeHealthState.QUARANTINED, quarantine.healthStateOf("n1"))
        assertTrue(quality.isQuarantined("n1"))
        assertEquals(FailureReason.TCP_UNREACHABLE, quality.lastFailureReasonOf("n1"))

        quarantine.unmarkDeadServer("n1")
        assertFalse(quality.isQuarantined("n1"))
        assertEquals(NodeHealthState.HEALTHY, quarantine.healthStateOf("n1"))
    }

    @Test
    fun diverseStandbyPoolAvoidsActiveSubnetAndHosterOverlap() {
        val candidates = listOf(
            sampleNode("same1", "185.10.20.2", "vless"),
            sampleNode("same2", "185.10.20.3", "vless"),
            sampleNode("diff1", "203.0.113.5", "trojan"),
            sampleNode("diff2", "198.51.100.9", "vmess")
        )
        val selected = selectDiverseStandbyPool(
            candidates = candidates,
            coveredBuckets = setOf(diversityBucketKey("185.10.20.1")),
            coveredProtocols = setOf("vless"),
            limit = 2
        )
        assertEquals(listOf("diff1", "diff2"), selected.map { it.id })
    }

    @Test
    fun probeEndpointPoolQuarantinesFailingEndpointAndRotatesHealthyPeers() {
        var now = 1_000L
        val pool = ProbeEndpointPool(
            endpoints = listOf("https://a.test", "https://b.test", "https://c.test"),
            clockMs = { now },
            failureThreshold = 3,
            quarantineMs = 60_000L
        )
        repeat(3) { pool.recordFailure("https://a.test") }
        assertTrue(pool.isQuarantined("https://a.test"))
        val pair = pool.selectPair()
        assertFalse("https://a.test" in pair)
        assertEquals(setOf("https://b.test", "https://c.test"), pair.toSet())

        now += 60_001L
        assertFalse(pool.isQuarantined("https://a.test"))
    }

    @Test
    fun multiEgressFailoverTrackerAppliesBackoffAndExpiresCleanly() {
        var now = 5_000L
        val tracker = MultiEgressFailoverTracker { now }
        assertTrue(tracker.markFailed(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        assertTrue(tracker.isFailedOver(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        assertEquals(setOf(MultiEgressConfig.VIDEO_OUTBOUND_TAG), tracker.activeFailoverTags())

        now += MultiEgressFailoverTracker.BASE_COOLDOWN_MS + 1L
        assertFalse(tracker.isFailedOver(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        assertTrue(tracker.activeFailoverTags().isEmpty())
        assertTrue(tracker.markFailed(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        now += MultiEgressFailoverTracker.BASE_COOLDOWN_MS + 1L
        assertTrue(tracker.isFailedOver(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        assertFalse(tracker.markFailed(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        now += MultiEgressFailoverTracker.BASE_COOLDOWN_MS
        assertFalse(tracker.isFailedOver(MultiEgressConfig.VIDEO_OUTBOUND_TAG))
        assertTrue(tracker.activeFailoverTags().isEmpty())
    }
}
