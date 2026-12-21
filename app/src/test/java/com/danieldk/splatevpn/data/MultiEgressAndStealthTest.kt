package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.xray.XrayConfigRequest
import org.junit.Assert.*
import org.junit.Test

class MultiEgressAndStealthTest {
    @Test fun appGroupsRespectMembershipAndUnknownCountries() {
        val a = sampleNode("a", "FR").copy(subId = "sub1")
        val b = a.copy(id = "b", subId = "sub2")
        val sub = MultiEgressConfig.subscription(a.subId)
        assertTrue(MultiEgressConfig.group(sub, a, emptySet(), null))
        assertFalse(MultiEgressConfig.group(sub, b, emptySet(), null))
        assertTrue(MultiEgressConfig.group("@favorites", a, setOf(a.id), null))
        assertFalse(MultiEgressConfig.group("@country:FR", a, emptySet(), null))
        assertTrue(MultiEgressConfig.group("@country:FR", a, emptySet(), "FR"))
        val assigned = listOf("org.app.first", "org.app.second").map { MultiEgressConfig.appRule(it, it, sub) }
        val stored = AdvancedRoutingRules.decode(AdvancedRoutingRules.encode(assigned))
        assertEquals(listOf(sub, sub), stored.map { it.targetServerId })
    }

    @Test fun scopedDnsTravelsThroughTheServiceExit() {
        val config = XrayConfigGenerator().generate(XrayConfigRequest(
            node = sampleNode("primary", "Main"), aiEgressNode = sampleNode("ai", "AI"),
            videoEgressNode = sampleNode("video", "Video"),
            egressDns = mapOf("ai-egress" to "quad9", "video-egress" to "google")
        )).root
        val resolvers = config["dns"].asJsonObject["servers"].asJsonArray.filter { it.isJsonObject }.map { it.asJsonObject }
        val rules = config["routing"].asJsonObject["rules"].asJsonArray.map { it.asJsonObject }
        for ((tag, address) in mapOf("ai-egress" to "9.9.9.9", "video-egress" to "8.8.8.8")) {
            val server = resolvers.single { it["tag"]?.asString == "dns-$tag" }
            assertTrue(server["address"].asString.contains(address))
            val outbounds = config["outbounds"].asJsonArray.map { it.asJsonObject }
            assertEquals(outbounds.single { it["tag"].asString == tag }["settings"],
                outbounds.single { it["tag"].asString == "resolver-$tag" }["settings"])
            assertTrue(rules.any { it["outboundTag"]?.asString == "resolver-$tag" &&
                it["inboundTag"]?.asJsonArray?.any { entry -> entry.asString == "dns-$tag" } == true })
        }
    }

    @Test fun appAssignmentSurvivesStorageAndReplacesSamePackage() {
        val pkg = "org.example." + "longpackage".repeat(8)
        val first = MultiEgressConfig.appRule(pkg, "Browser".repeat(20), "one")
        val updated = MultiEgressConfig.appRule(pkg, "Browser", "two")
        assertEquals(first.id, updated.id)
        assertNotEquals(first.id, MultiEgressConfig.appRule("org.example.other", "Browser", "one").id)
        val stored = AdvancedRoutingRules.decode(AdvancedRoutingRules.encode(listOf(updated))).single()
        assertTrue(MultiEgressConfig.isAppRule(stored))
        assertEquals(listOf(pkg), stored.packages)
        assertEquals("two", stored.targetServerId)
        assertTrue(AdvancedRoutingRules.compile(listOf(stored)).single().has("user"))
    }

    @Test fun routeFailoverKeepsOtherAssignmentsAndWaitsForConfirmation() {
        val main = sampleNode("first", "First")
        val spare = sampleNode("spare", "Spare")
        var clock = 0L
        val failures = com.danieldk.splatevpn.vpn.MultiEgressFailoverTracker { clock }
        val rule = com.danieldk.splatevpn.vpn.EgressRoute("app", 9, listOf(main, spare), null, true, main)
        assertEquals(main, rule.choose(failures).selected)
        failures.markFailed(rule.key(main))
        assertEquals(spare, rule.choose(failures).selected)
        assertEquals(main, rule.copy(slot = "video").choose(failures).selected)
        assertEquals(main, rule.copy(generation = 10).choose(failures).selected)
        failures.markFailed(rule.key(spare))
        assertNull(rule.choose(failures).selected)
        assertNull(rule.choose(failures).retry(failures))
        clock = 180000L
        assertNull(rule.choose(failures).selected)
        assertEquals(main, rule.choose(failures).retry(failures))
        failures.clearTag(rule.key(main))
        assertEquals(main, rule.choose(failures).selected)
    }

    @Test fun failedServiceUsesPrimaryEvenWhenDirectAiIsEnabled() {
        val primary = sampleNode("primary", "VPN")
        val config = XrayConfigGenerator().generate(XrayConfigRequest(
            node = primary, mode = "smart_ru", bypassAi = true, aiEgressNode = primary
        )).root
        val out = config.getAsJsonArray("outbounds").map { it.asJsonObject }
        val ai = out.single { it["tag"].asString == MultiEgressConfig.AI_OUTBOUND_TAG }
        assertEquals(out.single { it["tag"].asString == "proxy" }["settings"], ai["settings"])
        assertTrue(config.getAsJsonObject("routing").getAsJsonArray("rules").any {
            it.asJsonObject["outboundTag"]?.asString == MultiEgressConfig.AI_OUTBOUND_TAG
        })
    }

    @Test fun unrelatedRefreshNeverExtendsGoalProof() {
        val server = sampleNode("id", "example")
        val ai = CandidateMeasurement(server, 1, emptyList(), 1000, setOf(BalancerGoal.AI), true)
        val country = CandidateMeasurement(server, 1, emptyList(), 51000, emptySet(), true)
        val merged = country.retainPassedGoals(ai)
        assertTrue(merged.passedRecently(BalancerGoal.AI, 60000))
        assertFalse(merged.passedRecently(BalancerGoal.AI, 62000))
        assertFalse(country.copy(checkedAt = 63000).retainPassedGoals(merged).passedGoals.contains(BalancerGoal.AI))
        assertFalse(country.copy(network = 2).retainPassedGoals(ai).passedGoals.contains(BalancerGoal.AI))
    }


    private fun sampleNode(id: String, name: String, protocol: String = "vless", ping: Long = 50L) = ServerNode(
        id = id,
        name = name,
        protocol = protocol,
        address = "$id.example.com",
        port = 443,
        uuid = "11111111-1111-1111-1111-111111111111",
        network = "tcp",
        security = "tls",
        sni = "$id.example.com",
        ping = ping
    )

    @Test
    fun appDisguiseHasUniqueAliasesAndSafeFallback() {
        assertEquals(AppDisguise.entries.size, AppDisguise.entries.map { it.aliasClassName }.toSet().size)
        assertEquals(AppDisguise.CALCULATOR, AppDisguise.fromId("calculator"))
        assertEquals(AppDisguise.DEFAULT, AppDisguise.fromId("unknown"))
        assertEquals(AppDisguise.DEFAULT, AppDisguise.fromId(null))
        assertEquals("Сервис", AppDisguise.SYSTEM.displayTitle(true))
        assertEquals("System Service", AppDisguise.SYSTEM.displayTitle(false))
        assertEquals("Калькулятор", AppDisguise.CALCULATOR.tileLabel(russian = true, defaultLabel = "SplateVPN", stealth = false))
        assertEquals("Служба", AppDisguise.DEFAULT.tileLabel(russian = true, defaultLabel = "SplateVPN", stealth = true))
        assertEquals("SplateVPN", AppDisguise.DEFAULT.tileLabel(russian = true, defaultLabel = "SplateVPN", stealth = false))
    }

    @Test
    fun notificationPreferencesRoundTripIncludesStealthFlag() {
        val original = NotificationPreferences(showSpeed = false, stealthNotification = true)
        val stored = original.values()
        assertEquals(true, stored["notification_stealth"])
        val restored = NotificationPreferences.read { key, default -> stored[key] ?: default }
        assertEquals(original, restored)
    }

    @Test
    fun aiProbeAcceptsCleanJsonAndRejectsGeoBlocksAndChallenges() {
        assertTrue(ServiceWebProbe.isAiResponseClean(401, "application/json; charset=utf-8", """{"error":{"code":"invalid_api_key"}}"""))
        assertTrue(ServiceWebProbe.isAiResponseClean(200, "application/json", """{"data":[]}"""))
        assertFalse(ServiceWebProbe.isAiResponseClean(403, "application/json", """{"error":{"code":"unsupported_country_region_territory"}}"""))
        assertFalse(ServiceWebProbe.isAiResponseClean(401, "application/json", """{"error":"unsupported_country_region_territory"}"""))
        assertFalse(ServiceWebProbe.isAiResponseClean(200, "text/html", """<html><title>Just a moment...</title><form id="challenge-form"></form></html>"""))
        assertFalse(ServiceWebProbe.isAiResponseClean(429, "application/json", """{"error":"rate_limited"}"""))
    }

    @Test
    fun multiEgressResolvesAutoAndExplicitXrayNodes() {
        val primary = sampleNode("primary", "FI Main", ping = 25L)
        val aiFast = sampleNode("ai-us", "US Clean", ping = 60L)
        val aiSlow = sampleNode("ai-de", "DE Clean", ping = 110L)
        val awgNode = sampleNode("awg-1", "AWG Fast", protocol = "amneziawg", ping = 15L)
        val ytNode = sampleNode("yt-nl", "NL Video", ping = 40L)

        val now = System.currentTimeMillis()
        val measurements = mapOf(
            aiFast.id to CandidateMeasurement(aiFast, 1L, emptyList(), now, setOf(BalancerGoal.AI), qualified = true),
            aiSlow.id to CandidateMeasurement(aiSlow, 1L, emptyList(), now, setOf(BalancerGoal.AI), qualified = true),
            awgNode.id to CandidateMeasurement(awgNode, 1L, emptyList(), now, setOf(BalancerGoal.AI), qualified = true),
            ytNode.id to CandidateMeasurement(ytNode, 1L, emptyList(), now, setOf(BalancerGoal.YOUTUBE), qualified = true)
        )
        val all = listOf(primary, aiSlow, aiFast, awgNode, ytNode)

        assertEquals(
            aiFast,
            MultiEgressConfig.resolveNode(MultiEgressConfig.AUTO_SERVER_ID, BalancerGoal.AI, primary, all, measurements)
        )
        assertEquals(
            ytNode,
            MultiEgressConfig.resolveNode(MultiEgressConfig.AUTO_SERVER_ID, BalancerGoal.YOUTUBE, primary, all, measurements)
        )
        assertNull(
            MultiEgressConfig.resolveNode(primary.id, BalancerGoal.AI, primary, all, measurements)
        )
        assertNull(
            MultiEgressConfig.resolveNode(awgNode.id, BalancerGoal.AI, primary, all, measurements)
        )
        assertEquals(
            aiSlow,
            MultiEgressConfig.resolveNode(aiSlow.id, BalancerGoal.AI, primary, all, measurements)
        )
    }

    @Test
    fun xrayGeneratorEmitsDedicatedOutboundsAndRulesForMultiEgress() {
        val primary = sampleNode("primary", "FI Main")
        val aiNode = sampleNode("ai-us", "US Clean")
        val videoNode = sampleNode("yt-nl", "NL Video")

        val generated = XrayConfigGenerator().generate(
            XrayConfigRequest(
                node = primary,
                mode = "smart_ru",
                adBlocker = false,
                aiEgressNode = aiNode,
                videoEgressNode = videoNode
            )
        )

        val outbounds = generated.root.getAsJsonArray("outbounds")
        val outboundTags = outbounds.map { it.asJsonObject.get("tag").asString }
        assertTrue(MultiEgressConfig.AI_OUTBOUND_TAG in outboundTags)
        assertTrue(MultiEgressConfig.VIDEO_OUTBOUND_TAG in outboundTags)

        val rules = generated.root.getAsJsonObject("routing").getAsJsonArray("rules")
        val aiRule = rules.firstOrNull { it.asJsonObject.get("outboundTag")?.asString == MultiEgressConfig.AI_OUTBOUND_TAG }?.asJsonObject
        val videoRule = rules.firstOrNull { it.asJsonObject.get("outboundTag")?.asString == MultiEgressConfig.VIDEO_OUTBOUND_TAG }?.asJsonObject
        assertNotNull(aiRule)
        assertNotNull(videoRule)
        assertTrue(aiRule!!.getAsJsonArray("domain").any { it.asString == "full:chatgpt.com" })
        assertTrue(videoRule!!.getAsJsonArray("domain").any { it.asString == "domain:googlevideo.com" })
    }

    @Test
    fun uiCustomizationPreferencesClampAndRoundTrip() {
        val raw = UiCustomizationPreferences(
            accentPreset = AccentPreset.EMERALD,
            amoledPureBlack = true,
            wallpaperPath = "/tmp/wall.jpg?t=123",
            wallpaperDim = 5.0f,
            wallpaperBlurDp = -4.0f,
            connectButtonStyle = ConnectButtonStyle.CAPSULE,
            homeLayout = HomeLayoutPreferences(
                showSpeedCard = false,
                showEgressLocation = true,
                showSpeedtest = false,
                showQuickServers = true,
                showServiceBadges = false
            ),
            widget = WidgetCustomPreferences(
                opacity = 0.1f,
                showPing = false,
                showSpeed = true,
                showServerName = false,
                useAccentBorder = true
            )
        ).validated()

        assertEquals(0.85f, raw.wallpaperDim, 0.001f)
        assertEquals(0f, raw.wallpaperBlurDp, 0.001f)
        assertEquals(0.35f, raw.widget.opacity, 0.001f)
        assertEquals(AccentPreset.MATERIAL_YOU, AccentPreset.fromId("material_you"))
        assertEquals(AccentPreset.THEME_DEFAULT, AccentPreset.fromId("unknown"))
        assertEquals(ConnectButtonStyle.RADAR, ConnectButtonStyle.fromId("radar"))
        assertEquals(ConnectButtonStyle.CLASSIC, ConnectButtonStyle.fromId(null))

        val base = com.danieldk.splatevpn.ui.theme.resolveThemeColors("dark", isSystemDark = true)
        val themed = com.danieldk.splatevpn.ui.theme.applyUiCustomization(base, raw)
        assertEquals(androidx.compose.ui.graphics.Color.Black, themed.background)
        assertEquals(androidx.compose.ui.graphics.Color(AccentPreset.EMERALD.colorArgb!!), themed.accentCyan)
    }
}
