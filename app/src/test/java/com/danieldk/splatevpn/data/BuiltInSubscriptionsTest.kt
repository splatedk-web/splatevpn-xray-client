package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.SplateConstants
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BuiltInSubscriptionsTest {
    @Test fun everyBundledSourceHasImportableProfilesAndStableDistinctIdentity() {
        assertEquals(SplateConstants.PRESET_SUB_IDS, builtInSubscriptions.map { it.id }.toSet())
        assertEquals(builtInSubscriptions.size, builtInSubscriptions.map { it.id }.distinct().size)
        assertEquals(4, builtInSubscriptions.count { it.asset.isNotBlank() && it.id != SplateConstants.PRESET_SUB_HARVESTER_ID })
        for (source in builtInSubscriptions) {
            assertTrue(source.url.startsWith("https://"))
            if (source.group in setOf(PresetGroup.RKP, PresetGroup.SPLATE)) {
                assertTrue("Remote-only source must not ship a cached profile list", source.asset.isBlank())
                continue
            }
            val asset = File("src/main/assets/${source.asset}").takeIf { it.isFile }
                ?: File("app/src/main/assets/${source.asset}")
            assertTrue("Missing snapshot for ${source.id}", asset.isFile)
            assertTrue(asset.length() <= SubscriptionTransport.MAX_BYTES)
            val nodes = parseUsableSubscription(asset.readText(Charsets.UTF_8), source.id, source.name)
            assertTrue("Not a VPN subscription: ${source.id}", nodes.isNotEmpty())
            assertTrue(nodes.size <= SubscriptionTransport.MAX_NODES)
            nodes.forEach {
                assertEquals(source.id, it.subId)
                assertEquals(source.name, it.subName)
                assertTrue(it.address.isNotBlank())
                assertTrue(it.port in 1..65535)
            }
        }
    }

    @Test fun wtpnIsRetiredIncludingItsLegacyUrlAndManualDuplicates() {
        val id = SplateConstants.PRESET_SUB_SPONSOR_ID
        assertFalse(builtInSubscriptions.any { it.id == id })
        for (url in SplateConstants.PRESET_SUB_SPONSOR_LEGACY_URLS + SplateConstants.PRESET_SUB_SPONSOR_URL) {
            val manual = SubscriptionEntity("manual", "Old WTPN", url)
            assertEquals(setOf(id, manual.id), retiredWtpnIds(listOf(manual)))
            assertNull(replacementPresetUrl(manual.id, url))
        }
    }

    @Test fun equivalentManualUrlCountsAsExistingWithoutRecreatingIt() {
        val subscriptions = builtInSubscriptions.map {
            SubscriptionEntity(it.id, it.name, it.url)
        }
        val original = subscriptions.last()
        val manual = original.copy(id = "manual", name = "Local name", url = " ${original.url} ", enabled = false)
        assertFalse(hasMissingBuiltInSubscriptions(subscriptions.dropLast(1) + manual))
        assertTrue(hasMissingBuiltInSubscriptions(subscriptions.dropLast(1)))
    }

    @Test fun igareckBlackPresetMigratesOnlyItsOldDefaultUrl() {
        val mobileUrl = "https://raw.githubusercontent.com/igareck/vpn-configs-for-russia/refs/heads/main/BLACK_VLESS_RUS_mobile.txt"
        val preset = builtInSubscriptions.single { it.id == SplateConstants.PRESET_SUB_BLACK_ID }
        val previousUrl = SplateConstants.PRESET_SUB_BLACK_LEGACY_URL
        assertEquals(mobileUrl, preset.url)
        assertEquals(mobileUrl, replacementPresetUrl(preset.id, previousUrl))
        assertNull(replacementPresetUrl(preset.id, mobileUrl))
        assertNull(replacementPresetUrl(preset.id, "https://example.net/custom"))
        assertNull(replacementPresetUrl("manual", previousUrl))
        assertEquals(
            listOf(
                mobileUrl,
                "https://gitlab.com/igareck/vpn-configs-for-russia/-/raw/main/BLACK_VLESS_RUS_mobile.txt",
                "https://cdn.jsdelivr.net/gh/igareck/vpn-configs-for-russia@main/BLACK_VLESS_RUS_mobile.txt",
                "https://fastly.jsdelivr.net/gh/igareck/vpn-configs-for-russia@main/BLACK_VLESS_RUS_mobile.txt",
                "https://gcore.jsdelivr.net/gh/igareck/vpn-configs-for-russia@main/BLACK_VLESS_RUS_mobile.txt",
                SplateConstants.PRESET_SUB_BLACK_FALLBACK_URL
            ),
            subscriptionSourceCandidates(mobileUrl)
        )
    }

    @Test fun everyBuiltInPublicSubscriptionAndTorTop100HasNonGithubFallbackOrCanonicalMirror() {
        for (source in builtInSubscriptions) {
            val candidates = subscriptionSourceCandidates(source.url)
            assertTrue("Expected fallback mirror for ${source.id}: $candidates", candidates.size >= 2)
            assertEquals("Primary must remain first for ${source.id}", source.url, candidates.first())
            assertEquals("Candidates must be distinct for ${source.id}", candidates.size, candidates.distinct().size)
            assertTrue("All candidates must be HTTPS for ${source.id}", candidates.all { it.startsWith("https://") })
        }

        val githubPresets = listOf(
            SplateConstants.PRESET_SUB_CIDR_URL,
            SplateConstants.PRESET_SUB_HARVESTER_URL,
            SplateConstants.PRESET_SUB_UNIVERSAL_URL,
            SplateConstants.PRESET_SUB_LTE_URL,
            SplateConstants.PRESET_SUB_BLACK_URL,
            SplateConstants.PRESET_SUB_SPLATE_VLESS_URL,
            SplateConstants.PRESET_SUB_SPLATE_AI_URL
        )
        for (url in githubPresets) {
            val candidates = subscriptionSourceCandidates(url)
            assertTrue("Missing cdn.jsdelivr.net mirror for $url", candidates.any { it.startsWith("https://cdn.jsdelivr.net/") })
            assertTrue("Missing fastly.jsdelivr.net mirror for $url", candidates.any { it.startsWith("https://fastly.jsdelivr.net/") })
            assertTrue("Missing gcore.jsdelivr.net mirror for $url", candidates.any { it.startsWith("https://gcore.jsdelivr.net/") })
        }
        assertTrue(subscriptionSourceCandidates(SplateConstants.PRESET_SUB_CIDR_URL).any { it.startsWith("https://gitlab.com/") })
        assertTrue(subscriptionSourceCandidates(SplateConstants.PRESET_SUB_BLACK_URL).any { it.startsWith("https://gitlab.com/") })

        val torCandidates = torBridgeSubscriptionCandidates(TOR_TOP100_SUBSCRIPTION)
        assertEquals(TOR_TOP100_SUBSCRIPTION, torCandidates.first())
        assertTrue(torCandidates.any { it.startsWith("https://gitlab.com/") })
        assertTrue(torCandidates.any { it.startsWith("https://cdn.jsdelivr.net/") })
        assertTrue(torCandidates.any { it.startsWith("https://fastly.jsdelivr.net/") })
        assertTrue(torCandidates.any { it.startsWith("https://gcore.jsdelivr.net/") })

        val privateUrl = "https://private.example/sub/token"
        assertEquals(listOf(privateUrl), subscriptionSourceCandidates(privateUrl))
        assertEquals(listOf(privateUrl), torBridgeSubscriptionCandidates(privateUrl))
    }
}
