package com.danieldk.splatevpn.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ServerSelectionTest {
    @Test fun swedishLabelsGuideSearchWhenExitGeolocationIsUnavailable() {
        val node = ServerNode("se", "🇸🇪 Швеция", "vless", "192.0.2.10", 443)
        val label = ServerCountryHint.extractCountry(node)
        assertEquals(ExitCountry.Match.LABEL, ExitCountry.match("SE", null, null, false, label))
        assertEquals(ExitCountry.Match.ENDPOINT, ExitCountry.match("SE", null, null, true, label))
        assertEquals(ExitCountry.Match.DIFFERENT, ExitCountry.match("SE", "DE", "SE", true, label))
        assertEquals(ExitCountry.Match.UNKNOWN, ExitCountry.match("SE", null, "DE", true, label))
        assertEquals(ExitCountry.Match.MEASURED, ExitCountry.match("SE", "SE", "DE", false, null))
        assertEquals(ExitCountry.Match.UNKNOWN, ExitCountry.match("SE", null, null, false, null))
    }

    @Test fun searchKeepsVerifiedCandidateWhenBudgetExpiresDuringComparison() = runBlocking {
        val found = selectResponsiveCandidate(listOf("sweden", "slow"), alwaysCompare = true,
            settleMs = 5_000, budgetMs = 200, parallelism = 2, score = { _, ping -> ping }) {
            if (it == "slow") awaitCancellation()
            54L
        }
        assertEquals("sweden" to 54L, found)
    }

    @Test fun recoveredQuarantinedNodeGetsAProbeEvenWithUntriedCandidatesRemaining() {
        var now = 1000L
        val quality = ServerQualityTracker { now }
        val recovered = ServerNode("recovered", "Recovered", "vless", "recovered.example", 443)
        val untried = (1..100).map { ServerNode("$it", "Untried", "vless", "$it.example", 443) }
        repeat(5) { quality.recordFailure(recovered.id) }
        assertFalse(recovered in eligibleBalancerCandidates(untried + recovered, emptySet(), emptySet(), quality))
        now += 10_001L
        assertTrue(recovered in eligibleBalancerCandidates(untried + recovered, emptySet(), emptySet(), quality))
        assertTrue(quality.isQuarantined(recovered.id))
        assertTrue(quality.canProbe(recovered.id))
        val rotation = CandidateDiscoveryRotation()
        rotation.started(recovered.id)
        assertEquals(recovered, rotation.order(untried + recovered, 1L, emptySet(), setOf(recovered.id)).first())
        assertFalse(recovered in eligibleBalancerCandidates(untried + recovered, setOf(recovered.id), emptySet(), quality))
    }

    @Test fun speedComparisonDoesNotFinishAtTheLatencyFastEnoughThreshold() = runBlocking {
        val winner = selectResponsiveCandidate(listOf(20L, 1L), settleMs = 100, alwaysCompare = true,
            score = { _, result -> result }) { value -> if (value == 1L) delay(20); value }
        assertEquals(1L to 1L, winner)
    }
    @Test fun slowUdpPoolDoesNotOccupyEveryFirstWaveSlot() = runBlocking {
        val udp = (1..40).map { ServerNode("hy$it", "Hy", "hysteria2", "hy$it.example", 443) }
        val tcp = ServerNode("vless", "TCP", "vless", "tcp.example", 443)
        val candidates = protocolDiverseCandidates(udp + tcp)
        val shortlist = prefilterBalancerCandidates(candidates, 24, 350, bypass = { it.usesUdpTransport }, measure = { 1L })
        val ordered = protocolDiverseCandidates(completeDiscoveryQueue(shortlist, candidates))
        assertEquals(udp.first(), ordered.first())
        assertEquals(tcp, ordered[1])
        assertEquals((udp + tcp).toSet(), ordered.toSet())
    }
    @Test fun tcpResponsiveBlackholesDoNotHideTheWorkingProfileAfterTheShortlist() = runBlocking {
        val all = (1..40).toList()
        val tried = mutableListOf<Int>()
        val found = selectResponsiveCandidate(completeDiscoveryQueue(all.take(6), all), parallelism = 6,
            settleMs = 0, score = { _, ping -> ping }) {
            tried += it
            if (it == 37) 91L else -1L
        }
        assertEquals(37 to 91L, found)
        assertTrue(37 in tried)
    }

    @Test fun cancelledSearchesRotatePastSlowProfilesButStillPreferVerifiedReserves() {
        val rotation = CandidateDiscoveryRotation()
        val nodes = (1..30).map { ServerNode("$it", "Node $it", "hysteria2", "example.com", 443) }
        val first = rotation.order(nodes, 7, emptySet()).take(6)
        first.forEach { rotation.started(it.id) }
        assertEquals(nodes.drop(6).take(6), rotation.order(nodes, 7, emptySet()).take(6))
        assertEquals(first.first(), rotation.order(nodes, 7, setOf(first.first().id)).first())
        assertEquals(nodes, rotation.order(nodes, 8, emptySet()))
    }
    @Test fun verifiedReserveDoesNotWaitForAThousandDeadTcpChecks() = runBlocking {
        var tcpChecks = 0
        val selected = withTimeout(500) {
            prefilterBalancerCandidates((0..1000).toList(), 6, 1000,
                bypass = { it == 999 }, measure = { tcpChecks++; delay(10_000); -1 })
        }
        assertEquals(999, selected.first())
        assertEquals(6, selected.size)
        assertEquals(0, tcpChecks)
    }

    @Test fun tcpDiscoveryHasABoundedWorkerCountAndLeavesTimeForTunnelChecks() = runBlocking {
        var started = 0
        var finished = 0
        val selected = withTimeout(1000) {
            prefilterBalancerCandidates((1..1000).toList(), 6, 50, bypass = { false }) {
                started++
                try { delay(10_000); -1 } finally { finished++ }
            }
        }
        assertEquals((1..6).toList(), selected)
        assertEquals(32, started)
        assertEquals(started, finished)
    }

    @Test fun failedWorkerAdvancesWhileAnotherEndpointIsStillStalled() = runBlocking {
        var active = 0
        var maximum = 0
        val result = withTimeout(1500) {
            selectResponsiveCandidate(listOf("stalled", "failed", "working"), settleMs = 20, parallelism = 2,
                score = { _, ping -> ping }) { candidate ->
                active++; maximum = maxOf(maximum, active)
                try { when (candidate) {
                    "stalled" -> { awaitCancellation() }
                    "failed" -> -1L
                    else -> 45L
                } } finally { active-- }
            }
        }
        assertEquals("working" to 45L, result)
        assertTrue(maximum <= 2)
        assertEquals(0, active)
    }

    @Test fun preferredProbeStartsFirstButStallDoesNotBlockFallback() = runBlocking {
        val starts = mutableListOf<String>()
        val result = withTimeout(1_500) {
            selectResponsiveCandidate(
                listOf("preferred", "fallback"), parallelism = 2, settleMs = 0,
                headStartWorkers = 1, headStartMs = 20, score = { _, ping -> ping }
            ) { candidate ->
                starts += candidate
                if (candidate == "preferred") awaitCancellation() else 42L
            }
        }
        assertEquals(listOf("preferred", "fallback"), starts)
        assertEquals("fallback" to 42L, result)
    }

    @Test fun endpointDiversityPreservesProfilesWithoutBlockingOtherHosts() {
        val nodes = listOf(
            ServerNode("a1", "A1", "vless", "A.example.", 443),
            ServerNode("a2", "A2", "vless", "a.example", 443),
            ServerNode("a3", "A3", "trojan", "a.example", 443),
            ServerNode("b", "B", "vless", "b.example", 443),
            ServerNode("c", "C", "vless", "c.example", 443)
        )
        assertEquals(listOf("a1", "b", "c", "a2", "a3"), diverseBalancerCandidates(nodes).map { it.id })
    }

    @Test fun endpointDiversitySpreadsSameIpv4Slash16AndSubdomains() {
        val nodes = listOf(
            ServerNode("h1", "Hetzner 1", "vless", "135.181.10.1", 443),
            ServerNode("h2", "Hetzner 2", "vless", "135.181.20.2", 8443),
            ServerNode("h3", "Hetzner 3", "vless", "135.181.30.3", 443),
            ServerNode("o1", "OVH 1", "vless", "51.68.1.1", 443),
            ServerNode("d1", "Host A", "vless", "de1.provider.net", 443),
            ServerNode("d2", "Host B", "vless", "de2.provider.net", 443)
        )
        assertEquals(listOf("h1", "o1", "d1", "h2", "d2", "h3"), diverseBalancerCandidates(nodes).map { it.id })
    }

    @Test fun throughputRankingAlsoConsidersInstabilityAndHandlesMissingSamples() {
        assertTrue(downloadCandidateScore(60.0, 90, 90) < downloadCandidateScore(10.0, 30, 30))
        assertTrue(downloadCandidateScore(40.0, 80, 80) < downloadCandidateScore(45.0, 20, 600))
        assertTrue(downloadCandidateScore(1.0, 100, 100) < downloadCandidateScore(null, 30, 30))
        assertEquals(downloadCandidateScore(null, 30, 30), downloadCandidateScore(Double.NaN, 30, 30))
        assertEquals(Long.MAX_VALUE, downloadCandidateScore(100.0, 30, Long.MAX_VALUE))
    }

    @Test fun healthyResultDoesNotWaitForDeadCandidate() = runBlocking {
        var slowCancelled = false
        val result = withTimeout(1500) {
            selectResponsiveCandidate(listOf("dead", "healthy"), settleMs = 30, score = { _, ping -> ping }) {
                if (it == "dead") {
                    try { delay(10_000); -1L } finally { slowCancelled = true }
                } else { delay(20); 42L }
            }
        }
        assertEquals("healthy" to 42L, result)
        assertTrue(slowCancelled)
    }

    @Test fun comparesAvailableSuccessesWithinWindow() = runBlocking {
        val result = selectResponsiveCandidate(listOf(1, 2, 3), settleMs = 120, score = { _, ping -> ping }) {
            delay(it * 15L)
            when (it) { 1 -> 100L; 2 -> -1L; else -> 40L }
        }
        assertEquals(3 to 40L, result)
    }

    @Test fun allFailuresReturnNullAndExceptionDoesNotHideSuccess() = runBlocking {
        assertNull(selectResponsiveCandidate(listOf(1, 2), score = { _, ping -> ping }) { -1L })
        assertEquals(2 to 50L, selectResponsiveCandidate(listOf(1, 2), score = { _, ping -> ping }) {
            if (it == 1) error("unreachable") else 50L
        })
    }

    @Test fun parentCancellationCancelsAllCandidates() = runBlocking {
        var finished = 0
        val job = launch {
            selectResponsiveCandidate(listOf(1, 2), score = { _, ping -> ping }) {
                try { delay(10_000); 1L } finally { finished++ }
            }
        }
        delay(20)
        job.cancelAndJoin()
        assertEquals(2, finished)
    }

    @Test fun nestedAndConcurrentPingStatusSurvivesUntilLastProbeEnds() = runBlocking {
        val activity = PingActivity()
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val job = launch { activity.track("node") { started.complete(Unit); release.await() } }
        started.await()
        activity.track("node") { assertEquals(setOf("node"), activity.activeIds.value) }
        assertEquals(setOf("node"), activity.activeIds.value)
        release.complete(Unit)
        job.join()
        assertTrue(activity.activeIds.value.isEmpty())
        val cancelled = launch { activity.track("other") { delay(10_000) } }
        yield()
        cancelled.cancelAndJoin()
        assertTrue(activity.activeIds.value.isEmpty())
    }

    @Test fun hysteriaPriorityScoreDiscountAppliesOnlyWhenExplicitlyPrioritized() = runBlocking {
        val hysteriaNode = ServerNode("hy2_node", "Hy2 Node", "hysteria2", "192.0.2.1", 443)
        val vlessNode = ServerNode("vless_node", "VLESS Node", "vless", "192.0.2.2", 443)

        fun score(server: ServerNode, delay: Long, prioritizeHysteria: Boolean): Long {
            return if (prioritizeHysteria && server.isHysteria2) (delay * 0.35).toLong().coerceAtLeast(1L) else delay
        }

        // 1. Для подписки WTPN (prioritizeHysteria = true): Hysteria (120мс) побеждает VLESS (70мс), т.к. 42 < 70
        val wtpnWinner = selectResponsiveCandidate(
            candidates = listOf(hysteriaNode, vlessNode),
            settleMs = 50,
            score = { s, d -> score(s, d, prioritizeHysteria = true) }
        ) { s -> if (s.id == "hy2_node") 120L else 70L }
        assertEquals("Для WTPN должна побеждать рабочая Hysteria 2", hysteriaNode.id, wtpnWinner?.first?.id)

        // 2. Для сторонних подписок (prioritizeHysteria = false): побеждает VLESS (70мс), т.к. 70 < 120
        val otherWinner = selectResponsiveCandidate(
            candidates = listOf(hysteriaNode, vlessNode),
            settleMs = 50,
            score = { s, d -> score(s, d, prioritizeHysteria = false) }
        ) { s -> if (s.id == "hy2_node") 120L else 70L }
        assertEquals("Для сторонних подписок побеждает сервер с меньшим пингом без приоритета", vlessNode.id, otherWinner?.first?.id)
    }

    @Test fun workingHighLatencyNodesAlwaysOutrankUntestedAndFailedNodes() {
        val freshSlow = balancerLatencyRank(hasFreshSuccess = true, rawPing = 450L, effectivePing = 630L, geoTier = 2)
        val historicalSlow = balancerLatencyRank(hasFreshSuccess = false, rawPing = 420L, effectivePing = 420L, geoTier = 2)
        val untested = balancerLatencyRank(hasFreshSuccess = false, rawPing = 0L, effectivePing = Long.MAX_VALUE, geoTier = 0)
        val failed = balancerLatencyRank(hasFreshSuccess = false, rawPing = -1L, effectivePing = Long.MAX_VALUE, geoTier = 0)
        val freshWithInvalidScore = balancerLatencyRank(hasFreshSuccess = true, rawPing = -1L, effectivePing = Long.MAX_VALUE, geoTier = 0)

        assertTrue("Fresh 630ms server must outrank historical server", freshSlow < historicalSlow)
        assertTrue("Historical 420ms server must outrank untested server", historicalSlow < untested)
        assertTrue("Untested server must outrank failed server", untested < failed)
        assertTrue("Fresh server with invalid score must fall into failed tier", failed <= freshWithInvalidScore)
    }

    @Test fun untestedUdpNodeDoesNotDisableTcpPrefilterForTcpPool() = runBlocking {
        val udp = ServerNode("hy1", "Hy1", "hysteria2", "hy1.example", 443)
        val deadTcp = (1..20).map { ServerNode("dead$it", "Dead $it", "vless", "dead$it.example", 443) }
        val aliveTcp = ServerNode("alive", "Alive", "vless", "alive.example", 443)
        var tcpChecks = 0
        val shortlist = prefilterBalancerCandidates(
            candidates = listOf(udp) + deadTcp + listOf(aliveTcp),
            targetCount = 6,
            timeoutMs = 500L,
            bypass = { false },
            skipTcp = { it.usesUdpTransport },
            measure = { node ->
                tcpChecks++
                if (node.id == "alive") 25L else -1L
            }
        )
        assertTrue("TCP prefilter must still probe TCP pool when an untested UDP node is present", tcpChecks > 0)
        assertTrue("UDP node must remain in shortlist without TCP probing", udp in shortlist)
        assertTrue("Responsive TCP node must be promoted into shortlist", aliveTcp in shortlist)
    }

    @Test fun eligibleCandidatesWithoutRecoveryDoesNotConsumeRecoveryLeases() {
        var now = 1000L
        val quality = ServerQualityTracker { now }
        val quarantined = ServerNode("q1", "Quarantined", "vless", "q1.example", 443)
        val healthy = ServerNode("h1", "Healthy", "vless", "h1.example", 443)
        repeat(3) { quality.recordFailure(quarantined.id) }
        now += 10_001L

        val withoutRecovery = eligibleBalancerCandidates(
            listOf(quarantined, healthy), emptySet(), emptySet(), quality, includeRecovery = false
        )
        assertEquals(listOf(healthy), withoutRecovery)
        assertFalse("includeRecovery=false must not grant a recovery probe lease", quality.canProbe(quarantined.id))

        val withRecovery = eligibleBalancerCandidates(
            listOf(quarantined, healthy), emptySet(), emptySet(), quality, includeRecovery = true
        )
        assertTrue("Subsequent includeRecovery=true must still receive the recovery slot", quarantined in withRecovery)
    }

    @Test fun selectionHandoffDoesNotReuseOverlappedNullWhenNullIsInvalid() = runBlocking {
        val handoff = SelectionHandoff<String, String>(kotlinx.coroutines.sync.Mutex()) { 1000L }
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var networkValid = true
        var searches = 0

        val first = async {
            handoff.run("same-key", reuseRecent = false, isValid = { true }, isNullValid = { networkValid }) {
                searches++
                firstStarted.complete(Unit)
                releaseFirst.await()
                null
            }
        }
        firstStarted.await()
        val second = async {
            handoff.run("same-key", reuseRecent = false, isValid = { true }, isNullValid = { networkValid }) {
                searches++
                "new-network-node"
            }
        }
        delay(30)
        networkValid = false
        releaseFirst.complete(Unit)

        assertNull(first.await())
        assertEquals("new-network-node", second.await())
        assertEquals(2, searches)
    }

    @Test fun twoStageRealDelayTimeoutsKeepPrimaryScanFastAndReserveSlowFallback() {
        assertEquals(4000, UI_REAL_DELAY_TIMEOUT_MS)
        assertEquals(3800, balancerRealDelayTimeoutMs(urgent = true, allowSlowFallback = false))
        assertEquals(4500, balancerRealDelayTimeoutMs(urgent = false, allowSlowFallback = false))
        assertEquals(6500, balancerRealDelayTimeoutMs(urgent = true, allowSlowFallback = true))
        assertEquals(6500, balancerRealDelayTimeoutMs(urgent = false, allowSlowFallback = true))
    }

    @Test fun tenThousandCandidatesDiverseAndSelectResponsiveStayFastAndBounded() = runBlocking {
        val protocols = listOf("vless", "vmess", "trojan", "hysteria2", "ss")
        val nodes = List(10_000) { i ->
            ServerNode("n$i", "Node $i", protocols[i % protocols.size], "host${i % 500}.example.com", 443 + (i % 10))
        }
        val started = System.nanoTime()
        val diverse = protocolDiverseCandidates(nodes)
        val selected = selectResponsiveCandidate(
            candidates = diverse,
            settleMs = 20,
            parallelism = 6,
            score = { _, ping -> ping }
        ) { node ->
            if (node.id == diverse[150].id) 42L else -1L
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(10_000, diverse.size)
        assertEquals(diverse[150] to 42L, selected)
        assertTrue("10k candidate pipeline took ${elapsedMs}ms, expected < 2000ms", elapsedMs < 2_000L)
    }

    @Test fun tcpFailedCandidatesAreDemotedBehindLiveAndUntestedNodes() = runBlocking {
        val all = (1..12).map { "node-$it" }
        val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val shortlist = prefilterBalancerCandidates(
            candidates = all,
            targetCount = 4,
            timeoutMs = 500L,
            bypass = { false },
            onTcpFailed = { failed.add(it) }
        ) { id ->
            when (id) {
                "node-5" -> 30L
                "node-9" -> 50L
                "node-1", "node-2", "node-3" -> -1L
                else -> -1L
            }
        }
        val queue = completeDiscoveryQueue(shortlist, all, failed)
        assertEquals(all.toSet(), queue.toSet())
        assertEquals(listOf("node-5", "node-9"), queue.take(2))
        assertTrue("Dead TCP nodes must be placed after responsive nodes", queue.indexOf("node-1") > queue.indexOf("node-9"))
        assertTrue("Dead TCP nodes must be placed after responsive nodes", queue.indexOf("node-2") > queue.indexOf("node-9"))
    }

    @Test fun balancerEarlyExitScoreMatchesActiveMetricScale() {
        assertEquals(25_000L, balancerEarlyExitScore(BalancerMetric.DOWNLOAD, measureDownload = true, hasPreferredCountry = false))
        assertEquals(150L, balancerEarlyExitScore(BalancerMetric.VIDEO, measureDownload = true, hasPreferredCountry = false))
        assertEquals(0L, balancerEarlyExitScore(BalancerMetric.VIDEO, measureDownload = false, hasPreferredCountry = false))
        assertEquals(0L, balancerEarlyExitScore(BalancerMetric.VIDEO, measureDownload = true, hasPreferredCountry = true))
        assertEquals(0L, balancerEarlyExitScore(BalancerMetric.LATENCY, measureDownload = true, hasPreferredCountry = false))
    }

    @Test fun weightedMetricImprovesSwitchesOnProfileCostWithoutRequiringRawPingDrop() {
        // VIDEO: 2 Mbps (cost ~470, 100ms) -> 40 Mbps (cost ~130, 160ms) must switch
        assertTrue(
            weightedMetricImproves(
                BalancerMetric.VIDEO,
                currentPing = 100L, candidatePing = 160L,
                currentCost = 470L, candidateCost = 130L,
                minMsSaved = 40L, minRatio = 0.30f
            )
        )
        // VIDEO: excessive latency regression (> current + 150ms) must not switch
        assertFalse(
            weightedMetricImproves(
                BalancerMetric.VIDEO,
                currentPing = 100L, candidatePing = 300L,
                currentCost = 470L, candidateCost = 130L,
                minMsSaved = 40L, minRatio = 0.30f
            )
        )
        // GAMING: high-jitter node (cost 280, 60ms) -> low-jitter node (cost 90, 80ms) must switch
        assertTrue(
            weightedMetricImproves(
                BalancerMetric.GAMING,
                currentPing = 60L, candidatePing = 80L,
                currentCost = 280L, candidateCost = 90L,
                minMsSaved = 40L, minRatio = 0.30f
            )
        )
        // GAMING: tighter RTT regression guard rejects +80ms jump
        assertFalse(
            weightedMetricImproves(
                BalancerMetric.GAMING,
                currentPing = 60L, candidatePing = 140L,
                currentCost = 280L, candidateCost = 90L,
                minMsSaved = 40L, minRatio = 0.30f
            )
        )
        // ADAPTIVE: switches on strong composite improvement within bounded RTT
        assertTrue(
            weightedMetricImproves(
                BalancerMetric.ADAPTIVE,
                currentPing = 100L, candidatePing = 130L,
                currentCost = 350L, candidateCost = 180L,
                minMsSaved = 40L, minRatio = 0.30f
            )
        )
    }

    @Test fun runAdaptiveProbeSkipsTlsFragmentRetryWhenWorkerFailsToStart() = runBlocking {
        var adaptiveRetries = 0
        val outcome = runAdaptiveProbe(
            adaptive = true,
            primary = { VerifiedDelayOutcome(-1L, smallResponsePassed = false, workerStartFailed = true) },
            retryAdaptive = {
                adaptiveRetries++
                VerifiedDelayOutcome(100L, smallResponsePassed = true)
            }
        )
        assertEquals(0, adaptiveRetries)
        assertTrue(outcome.workerStartFailed)
        assertEquals(-1L, outcome.delayMs)
    }
}
