package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class MultiServiceSelectionTest {
    private val both = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE)
    private val now = 2_000_000L
    private fun node(id: String) = ServerNode(id, "🇩🇪 $id", "vless", "192.0.2.1", 443)
    private fun measurement(node: ServerNode, country: String?, speed: Double = 50.0) = CandidateMeasurement(
        QuickServerSelection.profile(node), 1, emptyList(), now, both, true, speed, country)

    @Test fun addingYouTubeRequiresNewProofForBothServicesOnTheSameTunnel() {
        val node = node("one")
        val telegramOnly = measurement(node, "DE").copy(goals = setOf(BalancerGoal.TELEGRAM))
        assertFalse(telegramOnly.matches(node, 1, emptyList(), both, now))
        val verifiedBoth = measurement(node, "DE")
        assertTrue(verifiedBoth.matches(node, 1, emptyList(), both.reversed().toSet(), now))
        assertFalse(verifiedBoth.copy(qualified = false).matches(node, 1, emptyList(), both, now))
        assertFalse(verifiedBoth.matches(node.copy(uuid = "new credentials"), 1, emptyList(), both, now))
    }

    @Test fun legacySelectionAndGeneralMigrateWithoutAddingAnExtraService() {
        assertEquals(setOf(BalancerGoal.TELEGRAM), BalancerPreferences.parseGoals(listOf("TELEGRAM")))
        assertTrue(BalancerPreferences.parseGoals(listOf("GENERAL", "future" )).isEmpty())
        val prefs = BalancerPreferences().toggledGoal(BalancerGoal.TELEGRAM).toggledGoal(BalancerGoal.YOUTUBE)
        assertEquals(both, prefs.goals)
        assertEquals(setOf(BalancerGoal.YOUTUBE), prefs.toggledGoal(BalancerGoal.TELEGRAM).goals)
        assertTrue(prefs.toggledGoal(BalancerGoal.GENERAL).goals.isEmpty())
        assertEquals(setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE_RU), prefs.toggledGoal(BalancerGoal.YOUTUBE_RU).goals)
    }

    @Test fun preferredCountryRanksBeforeSpeedAndLatencyAndKeepsFallbacks() {
        val fast = node("fast")
        val preferred = node("preferred")
        val unknown = node("unknown")
        val candidates = listOf(QuickServerCandidate(fast, 10, now), QuickServerCandidate(preferred, 200, now),
            QuickServerCandidate(unknown, 20, now))
        val measured = mapOf(fast.id to measurement(fast, "US", 100.0), preferred.id to measurement(preferred, "DE", 5.0))
        for (metric in BalancerMetric.entries) {
            val ranked = QuickServerSelection.rank(candidates, measured, BalancerPreferences(metric = metric, preferredCountry = "DE"), now)
            assertEquals("preferred", ranked.first().server.id)
            assertEquals(candidates.map { it.server.id }.toSet(), ranked.map { it.server.id }.toSet())
        }
        assertEquals("fast", QuickServerSelection.rank(candidates, measured, BalancerPreferences(), now).first().server.id)
    }

    @Test fun countryComesFromTraceAndMeasuredExitOverridesTheServerFlag() {
        assertEquals("NL", ExitCountry.fromTrace("ip=203.0.113.1\nloc=NL\ntls=TLSv1.3\n"))
        assertNull(ExitCountry.fromTrace("loc=XX\n"))
        assertNull(ExitCountry.fromTrace("ip=203.0.113.1\n"))
        assertEquals(1, ExitCountry.priority("DE", "US", "DE"))
        assertEquals(0, ExitCountry.priority("DE", null, "DE"))
        assertEquals("🇩🇪", ExitCountry.flag("de"))
        assertEquals("", BalancerPreferences(preferredCountry = "XX").validated().preferredCountry)
        val n = node("one")
        val proof = measurement(n, "NL")
        assertFalse(proof.matchesContext(n, 2, emptyList(), now))
        assertFalse(proof.matchesContext(n, 1, emptyList(), now + QuickServerSelection.FRESH_FOR_MS + 1))
        // Metadata may outlive the minute-long service proof, without qualifying that service.
        assertTrue(proof.matchesContext(n, 1, emptyList(), now + 60_001))
        assertFalse(proof.matches(n, 1, emptyList(), both, now + 60_001))
    }
}
