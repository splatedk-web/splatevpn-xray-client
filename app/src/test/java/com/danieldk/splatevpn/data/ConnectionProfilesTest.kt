package com.danieldk.splatevpn.data

import org.junit.Assert.*
import org.junit.Test

class ConnectionProfilesTest {
    @Test fun weightedProfilesAndPowerPolicy() {
        val steady = CandidateObservation(recentRttsMs = listOf(30,31,32), speedEwmaMbps = 2.0)
        val fast = CandidateObservation(recentRttsMs = listOf(30,31,130), speedEwmaMbps = 80.0)
        fun cost(metric: BalancerMetric, obs: CandidateObservation) = profileCost(metric, 30, 40, obs)
        assertTrue(cost(BalancerMetric.GAMING, steady) < cost(BalancerMetric.GAMING, fast))
        assertTrue(cost(BalancerMetric.VIDEO, steady) > cost(BalancerMetric.VIDEO, fast))
        val economy = BalancerPreferences(metric = BalancerMetric.ECONOMY)
        assertFalse(economy.maintainsStandby)
        assertFalse(economy.optimizesConnection)
        assertTrue(economy.checkSeconds >= 45)
        assertTrue(economy.monitorsConnection)
    }

    @Test fun selectionPolicyBelongsToSavedProfilesAndDoesNotDirtyActiveRouting() {
        val current = mapOf("vpn_mtu" to 1500, "balancer_goals" to setOf("TELEGRAM"), "balancer_preferred_country" to "DE")
        assertEquals(mapOf("vpn_mtu" to 1500), NetworkPreferences.capture(current))
        val profile = NetworkPreferences.captureProfile(current)
        assertEquals("DE", profile["balancer_preferred_country"])
        assertEquals(setOf("TELEGRAM"), profile["balancer_goals"])
        val applied = NetworkPreferences.apply(current, mapOf("vpn_mtu" to 1500))
        assertEquals(NetworkPreferences.captureProfile(current), NetworkPreferences.captureProfile(applied))
    }
    @Test fun newProfilesRestoreMtuMixedSniChainAndAllBalancerFields() {
        val saved = mapOf("vpn_mtu" to 1500, "tls_mixed_sni" to true,
            "chain_proxy_mode" to "local_socks", "chain_proxy_socks_port" to 1081,
            "balancer_goals" to setOf("TELEGRAM", "YOUTUBE"), "balancer_preferred_country" to "DE")
        val profile = PreferenceValues.decode(PreferenceValues.encode(NetworkPreferences.captureProfile(saved)))
        val changed = saved + mapOf("vpn_mtu" to 1280, "tls_mixed_sni" to false,
            "chain_proxy_mode" to "off", "balancer_preferred_country" to "US", "balancer_health_seconds" to 30)
        val restored = NetworkPreferences.apply(changed, profile)
        saved.forEach { (key, value) -> assertEquals(key, value, restored[key]) }
        assertEquals(10, restored["balancer_health_seconds"])
    }

    @Test fun oldProfilesPreserveFieldsTheyCouldNotHaveCaptured() {
        val current = mapOf("vpn_mtu" to 1500, "balancer_goals" to setOf("TELEGRAM"),
            "balancer_preferred_country" to "DE", "chain_proxy_mode" to "igareck", "tls_mixed_sni" to true)
        val restored = NetworkPreferences.apply(current, mapOf("routing_mode" to "global"))
        current.forEach { (key, value) -> assertEquals(key, value, restored[key]) }
    }

    @Test fun newProfileCapturesLegacyGoalAndCanRestoreDefaults() {
        val captured = NetworkPreferences.captureProfile(mapOf("balancer_goal" to "TELEGRAM"))
        assertEquals(setOf("TELEGRAM"), captured["balancer_goals"])
        assertFalse(captured.containsKey("balancer_goal"))
        val restored = NetworkPreferences.apply(mapOf("vpn_mtu" to 1280, "tls_mixed_sni" to true),
            NetworkPreferences.captureProfile(emptyMap<String, Any>()))
        assertEquals(1500, restored["vpn_mtu"])
        assertEquals(false, restored["tls_mixed_sni"])
    }
    @Test fun tunneledSmartDnsSurvivesProfileRoundTrip() {
        val snapshot = mapOf("ai_routing_mode" to "dns_vpn", "ai_dns_provider" to "geohide", "bypass_ai" to true, "ai_dns_auto_switch" to false)
        val decoded = PreferenceValues.decode(PreferenceValues.encode(snapshot))
        assertEquals(snapshot, NetworkPreferences.apply(emptyMap<String, Any>(), decoded))
    }
    @Test fun snapshotRoundTripPreservesTypesAndLargeLongValues() {
        val source = mapOf("long" to Long.MAX_VALUE, "int" to 7, "float" to 0.42f,
            "bool" to false, "string" to "Привет", "set" to setOf("a", "b"))
        assertEquals(source, PreferenceValues.decode(PreferenceValues.encode(source)))
    }

    @Test fun applyingNetworkProfilePreservesAppearanceServersAndSubscriptions() {
        val source = mapOf("app_theme" to "dark", "selected_server_name" to "private", "sub_url" to "secret",
            "routing_mode" to "smart_ru", "is_global_app_proxy" to false, "per_app_mode" to "include",
            "per_app_packages" to setOf("browser"), "custom_routes_json" to "[[\"bank.ru\",\"direct\"]]")
        val target = NetworkPreferences.builtIn("all", source)
        val result = NetworkPreferences.apply(source, target)
        assertEquals("global", result["routing_mode"])
        assertEquals(true, result["is_global_app_proxy"])
        assertEquals("dark", result["app_theme"])
        assertEquals("private", result["selected_server_name"])
        assertEquals("secret", result["sub_url"])
        assertEquals(source["custom_routes_json"], result["custom_routes_json"])
        assertFalse(target.containsKey("sub_url"))
    }

    @Test fun malformedTypesAndEmptyIncludeFailBeforeChangesAreApplied() {
        listOf(mapOf("block_ipv6" to "false"), mapOf("mux_concurrency" to "8"),
            mapOf("per_app_packages" to setOf(42)), mapOf("unrecognized" to true),
            mapOf("is_global_app_proxy" to false, "per_app_mode" to "include", "per_app_packages" to emptySet<String>()))
            .forEach { bad ->
                try { NetworkPreferences.apply(mapOf("app_theme" to "dark"), bad); fail("Invalid profile accepted: $bad") }
                catch (_: IllegalArgumentException) { }
            }
    }

    @Test fun aiProfileUsesVpnAndRetainsApplicationScope() {
        val current = mapOf("is_global_app_proxy" to false, "per_app_mode" to "exclude", "per_app_packages" to setOf("bank"))
        val ai = NetworkPreferences.builtIn("ai", current)
        assertEquals("vpn", ai["ai_routing_mode"])
        assertEquals("smart", ai["routing_mode"])
        assertEquals(false, ai["is_global_app_proxy"])
        assertEquals(setOf("bank"), ai["per_app_packages"])
    }
}
