package com.danieldk.splatevpn.data

/**
 * Smart Multi-Egress 2.0: routes dedicated service categories (AI, YouTube/Video,
 * Discord/Gaming, Telegram, Streaming) through separate Xray outbounds while keeping
 * the main server for general traffic.
 */
data class MultiEgressConfig(
    val aiServerId: String = "",
    val videoServerId: String = "",
    val discordServerId: String = "",
    val telegramServerId: String = "",
    val streamingServerId: String = ""
) {
    val isEnabled: Boolean
        get() = aiServerId.isNotBlank() ||
            videoServerId.isNotBlank() ||
            discordServerId.isNotBlank() ||
            telegramServerId.isNotBlank() ||
            streamingServerId.isNotBlank()

    companion object {
        private const val APP_PREFIX = "per_app_egress_"

        fun appRule(pkg: String, label: String, serverId: String): AdvancedRouteRule {
            require(pkg.isNotBlank() && serverId.isNotBlank())
            val key = java.util.UUID.nameUUIDFromBytes(pkg.toByteArray())
            val title = label.filterNot(Char::isISOControl).trim().ifBlank { pkg }
            return AdvancedRoutingRules.validate(AdvancedRouteRule(
                id = "$APP_PREFIX$key",
                name = "Egress: $title".take(80),
                enabled = true,
                outbound = "proxy",
                packages = listOf(pkg),
                targetServerId = serverId
            ))
        }

        fun isAppRule(rule: AdvancedRouteRule) = rule.id.startsWith(APP_PREFIX) &&
            rule.packages.size == 1 && !rule.targetServerId.isNullOrBlank()

        const val APP_AUTO = "@auto"
        const val FAVORITES = "@favorites"
        fun subscription(id: String) = "@sub:" + java.util.UUID.nameUUIDFromBytes(id.toByteArray())
        fun group(target: String, server: ServerNode, favorites: Set<String>, country: String?): Boolean = when {
            target == APP_AUTO -> true
            target == FAVORITES -> server.id in favorites
            target.startsWith("@country:") -> country != null && target == "@country:$country"
            target.startsWith("@sub:") -> target == subscription(server.subId)
            else -> server.id == target
        }

        const val AUTO_SERVER_ID = "__auto__"
        const val AI_OUTBOUND_TAG = "ai-egress"
        const val VIDEO_OUTBOUND_TAG = "video-egress"
        const val DISCORD_OUTBOUND_TAG = "discord-egress"
        const val TELEGRAM_OUTBOUND_TAG = "telegram-egress"
        const val STREAMING_OUTBOUND_TAG = "streaming-egress"

        val VIDEO_DOMAINS = listOf(
            "domain:youtube.com",
            "domain:youtu.be",
            "domain:googlevideo.com",
            "domain:ytimg.com",
            "domain:ggpht.com",
            "domain:youtube-nocookie.com"
        )

        val DISCORD_DOMAINS = listOf(
            "domain:discord.com",
            "domain:discord.gg",
            "domain:discordapp.com",
            "domain:discordapp.net",
            "domain:discord.media",
            "domain:discordcdn.com"
        )

        val TELEGRAM_DOMAINS = listOf(
            "domain:telegram.org",
            "domain:t.me",
            "domain:tdesktop.com",
            "domain:telesco.pe",
            "domain:telegra.ph",
            "domain:tg.dev"
        )

        val TELEGRAM_CIDRS = listOf(
            "geoip:telegram"
        )

        val STREAMING_DOMAINS = listOf(
            "domain:netflix.com",
            "domain:nflxvideo.net",
            "domain:nflximg.net",
            "domain:twitch.tv",
            "domain:ttvnw.net",
            "domain:jtvnw.net",
            "domain:spotify.com",
            "domain:scdn.co"
        )

        private val NON_XRAY_PROTOCOLS = setOf("amneziawg", "awg", "hysteria2", "hy2", "ssr", "mieru", "naive")

        fun isXrayCompatible(server: ServerNode): Boolean =
            server.protocol.trim().lowercase() !in NON_XRAY_PROTOCOLS

        /**
         * Resolves either an explicit server ID or [AUTO_SERVER_ID] (lowest-ping server
         * verified for [goal] in [measurements]). Returns null if disabled or if the
         * resolved node is already the [primaryNode].
         */
        fun resolveNode(
            selectedId: String,
            goal: BalancerGoal,
            primaryNode: ServerNode?,
            allServers: List<ServerNode>,
            measurements: Map<String, CandidateMeasurement>
        ): ServerNode? {
            if (selectedId.isBlank()) return null
            val candidates = allServers.filter {
                it.id != primaryNode?.id && isXrayCompatible(it)
            }
            if (selectedId == AUTO_SERVER_ID) {
                return candidates
                    .filter { measurements[it.id]?.passedRecently(goal) == true }
                    .minByOrNull { if (it.ping > 0L) it.ping else Long.MAX_VALUE }
            }
            return candidates.firstOrNull { it.id == selectedId }
        }
    }
}
