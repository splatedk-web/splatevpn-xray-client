package com.danieldk.splatevpn.data

/**
 * #17 Server deduplication & dead-node cleanup, plus #18 Telegram post link extractor.
 */
object ServerCleanupEngine {
    private val TELEGRAM_LINK_REGEX =
        Regex("""(?i)(?:vless|vmess|trojan|ss|ssr|mierus?|naive(?:\+(?:https|quic))?|socks5?|wireguard|wg|awg|warp|vpn|hy2|hysteria2)://[^\s"'<>`]+""")

    private val TRAILING_NOISE = charArrayOf('`', ',', '.', ';', ')', ']', '}', '!', '?')

    fun canonicalEndpointKey(server: ServerNode): String = listOf(
        server.protocol.trim().lowercase(),
        server.address.trim().lowercase(),
        server.port.toString(),
        if (server.protocol == "naive") server.rawLink.substringBefore('#') else server.uuid.trim(),
        server.network.trim().lowercase(),
        server.security.trim().lowercase(),
        server.sni.trim().lowercase(),
        server.path.trim()
    ).joinToString("|").let { key ->
        when {
            server.protocol in ExtendedProxy.schemes || server.isAmneziaWg ->
                SubscriptionNodeMerger.deletionKey(server.copy(name = ""))
            server.isXdns -> key + "|" + server.fullConfigJson.orEmpty().ifBlank { server.rawLink.substringBefore('#') }
            else -> key
        }
    }

    /**
     * Returns IDs of duplicate servers (same endpoint/protocol/credentials), always keeping
     * the best representative (selected > favorite > lowest positive ping > first seen).
     */
    fun findDuplicateIds(
        servers: List<ServerNode>,
        selectedId: String? = null,
        favoriteIds: Set<String> = emptySet()
    ): List<String> {
        val grouped = servers.groupBy(::canonicalEndpointKey)
        val duplicates = mutableListOf<String>()
        for ((_, group) in grouped) {
            if (group.size <= 1) continue
            val keeper = group.minWith(
                compareBy<ServerNode> { it.id != selectedId }
                    .thenBy { it.id !in favoriteIds }
                    .thenBy { if (it.ping > 0L) 0 else 1 }
                    .thenBy { if (it.ping > 0L) it.ping else Long.MAX_VALUE }
            )
            for (node in group) {
                if (node.id != keeper.id) duplicates.add(node.id)
            }
        }
        return duplicates
    }

    /**
     * Extracts all proxy URIs embedded inside arbitrary Telegram post text,
     * stripping Markdown backticks and trailing punctuation, and deduplicating.
     */
    fun extractProxyLinksFromPost(rawPost: String): List<String> {
        if (rawPost.isBlank()) return emptyList()
        return TELEGRAM_LINK_REGEX.findAll(rawPost)
            .map { it.value.trim().trimEnd(*TRAILING_NOISE) }
            .filter { it.length > 10 }
            .distinct()
            .toList()
    }
}
