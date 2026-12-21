package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class QuickServerSelectionTest {
    @Test fun refreshRechecksWorkingNodesEvenAtTheEndOfALargeCatalog() {
        val unknown = (1..836).map { node("unknown$it") }
        val working = (1..71).map { node("live$it").copy(ping = 80, lastVerifiedAt = now - 700_000) }
        val catalog = unknown + node("tcp").copy(ping = 1) + working
        val first = QuickServerSelection.recheckFirst(catalog, 18)
        assertEquals(working.take(10), first)
        assertTrue(QuickServerSelection.candidates(catalog, emptyMap(), QuickServerSource.ALL,
            now, 1, emptyList()) { true }.isEmpty())
        val results = first.associate { it.id to proof(it) }
        assertEquals(10, QuickServerSelection.candidates(catalog, results, QuickServerSource.ALL,
            now, 1, emptyList()) { true }.size)
    }

    @Test fun refreshRespectsBudgetAndSkipsFailedPings() {
        val tcp = node("tcp").copy(ping = 45)
        val failed = node("failed").copy(ping = -1, lastVerifiedAt = now)
        val online = node("online").copy(ping = 70, lastVerifiedAt = now)
        val catalog = listOf(tcp, failed, online, online)
        assertEquals(listOf(online), QuickServerSelection.recheckFirst(catalog, 1))
        assertEquals(listOf(online, tcp), QuickServerSelection.recheckFirst(catalog, 18))
    }

    @Test fun changingTunnelSettingsRejectsOtherwiseFreshProof() {
        val node = ServerNode("config", "Config", "socks", "127.0.0.1", 1080)
        val checked = listOf<Any>(false, "auto", 8, ChainProxyConfig())
        val proof = VerifiedServerDelay(QuickServerSelection.profile(node), 20, 1000, 1, checked)
        assertEquals(1, QuickServerSelection.candidates(listOf(node), mapOf(node.id to proof),
            QuickServerSource.ALL, 1001, 1, checked) { true }.size)
        assertTrue(QuickServerSelection.candidates(listOf(node), mapOf(node.id to proof),
            QuickServerSource.ALL, 1001, 1, listOf(true, "auto", 8, ChainProxyConfig())) { true }.isEmpty())
    }
    private val now = 1_000_000L
    private fun node(id: String, personal: Boolean = false) = ServerNode(id, id, "vless", "192.0.2.1", 443,
        subId = if (personal) "" else "subscription")
    private fun proof(node: ServerNode, delay: Long = 50) = VerifiedServerDelay(QuickServerSelection.profile(node), delay, now, 1, emptyList())
    @Test fun stabilityCostsChangeOnlyTheRequestedOrdering() {
        val nodes = listOf(node("fast"), node("steady"))
        val proofs = mapOf("fast" to proof(nodes[0], 35), "steady" to proof(nodes[1], 90))
        val candidates = QuickServerSelection.candidates(nodes, proofs, QuickServerSource.ALL, now, 1, emptyList()) { true }
        val stability = BalancerPreferences(metric = BalancerMetric.STABILITY)
        val costs = mapOf("fast" to 300L, "steady" to 96L)
        assertEquals("steady", QuickServerSelection.rank(candidates, emptyMap(), stability, now, costs).first().server.id)
        assertEquals("fast", QuickServerSelection.rank(candidates, emptyMap(), BalancerPreferences(), now).first().server.id)
    }

    @Test fun standbyNeedsPayloadOnTheCurrentNetworkAndProfile() {
        val server = node("backup")
        val smallResponse = proof(server)
        assertFalse(smallResponse.readyForFailover(server, 1, emptyList(), now))
        val ready = smallResponse.copy(payloadCheckedAt = now)
        assertTrue(ready.readyForFailover(server, 1, emptyList(), now))
        assertFalse(ready.readyForFailover(server, 2, emptyList(), now))
        assertFalse(ready.readyForFailover(server.copy(port = 8888), 1, emptyList(), now))
        assertFalse(ready.readyForFailover(server, 1, listOf("changed"), now))
        assertFalse(ready.readyForFailover(server, 1, emptyList(), now - 1))
        assertFalse(ready.copy(checkedAt = now + 121_000).readyForFailover(server, 1, emptyList(), now + 121_000))
    }

    @Test fun allSourcesIncludePersonalAndSubscriptionsAndReturnTenFastest() {
        val nodes = (1..20).map { node(it.toString(), it % 2 == 0) }
        val proofs = nodes.associate { it.id to proof(it, it.id.toLong()) }
        val result = QuickServerSelection.candidates(nodes.reversed(), proofs, QuickServerSource.ALL, now, 1, emptyList()) { true }
        assertEquals((1..10).map(Int::toString), result.map { it.server.id })
        assertTrue(result.any { it.server.subId.isBlank() })
        for (source in listOf(QuickServerSource.PERSONAL, QuickServerSource.SUBSCRIPTIONS)) {
            assertTrue(QuickServerSelection.candidates(nodes, proofs, source, now, 1, emptyList()) { true }
                .all { it.server.subId.isBlank() == (source == QuickServerSource.PERSONAL) })
        }
    }
    @Test fun rejectsWrongNetworkExpiredFutureAndDisabledResults() {
        val n = node("one")
        for (p in listOf(proof(n).copy(network = 2), proof(n).copy(checkedAt = now - 600001),
                proof(n).copy(checkedAt = now + 1), proof(n).copy(delayMs = -1))) {
            assertTrue(QuickServerSelection.candidates(listOf(n), mapOf(n.id to p), QuickServerSource.ALL, now, 1, emptyList()) { true }.isEmpty())
        }
        assertTrue(QuickServerSelection.candidates(listOf(n), mapOf(n.id to proof(n)), QuickServerSource.ALL, now, null, emptyList()) { true }.isEmpty())
        assertTrue(QuickServerSelection.candidates(listOf(n), mapOf(n.id to proof(n)), QuickServerSource.ALL, now, 1, emptyList()) { false }.isEmpty())
    }
    @Test fun tcpPingAndHistoricalDatabaseVerificationAreNotEnough() {
        val n = node("one").copy(ping = 5, lastVerifiedAt = now)
        assertTrue(QuickServerSelection.candidates(listOf(n), emptyMap(), QuickServerSource.ALL, now, 1, emptyList()) { true }.isEmpty())
    }
    @Test fun legacyPersonalFoldersAreNotMistakenForSubscriptions() {
        val nodes = listOf(node("one").copy(subId = "custom"), node("two").copy(subId = "builtin"))
        val proofs = nodes.associate { it.id to proof(it) }
        assertEquals(2, QuickServerSelection.candidates(nodes, proofs, QuickServerSource.PERSONAL, now, 1, emptyList()) { true }.size)
        assertTrue(QuickServerSelection.candidates(nodes, proofs, QuickServerSource.SUBSCRIPTIONS, now, 1, emptyList()) { true }.isEmpty())
    }
    @Test fun changedConnectionInvalidatesButRenameAndSelectionDoNot() {
        val n = node("one")
        val proofs = mapOf(n.id to proof(n))
        assertTrue(QuickServerSelection.candidates(listOf(n.copy(port = 8443)), proofs, QuickServerSource.ALL, now, 1, emptyList()) { true }.isEmpty())
        assertEquals(1, QuickServerSelection.candidates(listOf(n.copy(name = "Renamed", isSelected = true, ping = 1)),
            proofs, QuickServerSource.ALL, now, 1, emptyList()) { true }.size)
    }
}
