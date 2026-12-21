package com.danieldk.splatevpn.data

/** Keeps local identity when a provider reorders or renames unchanged configurations. */
internal object SubscriptionNodeMerger {
    const val MAX_RETAINED_NODES = 100
    const val RETENTION_MILLIS = 30L * 24 * 60 * 60 * 1000

    data class Changes(val removedIds: List<String>, val writes: List<ServerNode>)

    // Compare complete persisted rows, including labels, selection and retention metadata.
    fun changes(previous: List<ServerNode>, merged: List<ServerNode>): Changes {
        val remaining = previous.associateByTo(HashMap()) { it.id }
        val writes = merged.filter { remaining.remove(it.id) != it }
        return Changes(remaining.keys.toList(), writes)
    }

    fun merge(previous: List<ServerNode>, incoming: List<ServerNode>, retainWorkingNodes: Boolean = false,
              now: Long = System.currentTimeMillis()): List<ServerNode> {
        // A queue per identity keeps a provider's duplicate entries distinct without quadratic scans.
        val remaining = linkedMapOf<ServerNode, ArrayDeque<ServerNode>>()
        previous.forEach { remaining.getOrPut(identity(it)) { ArrayDeque() }.addLast(it) }
        val presentIdentities = if (retainWorkingNodes) hashSetOf<ServerNode>() else null
        val refreshed = incoming.map { node ->
            val key = identity(node)
            presentIdentities?.add(key)
            val old = remaining[key]?.removeFirstOrNull()
            if (old == null) {
                node.copy(isSelected = false, lastVerifiedAt = 0, lastVerificationFailedAt = 0,
                    isRetained = false, retainedAt = 0)
            } else {
                node.copy(id = old.id, isSelected = old.isSelected, ping = old.ping,
                    lastVerifiedAt = old.lastVerifiedAt, lastVerificationFailedAt = old.lastVerificationFailedAt,
                    isRetained = false, retainedAt = 0)
            }
        }
        if (presentIdentities == null) return refreshed
        val retained = remaining.asSequence()
            .filter { (key, queue) -> queue.isNotEmpty() && key !in presentIdentities }
            .mapNotNull { (_, queue) -> queue.firstOrNull { it.subId.isNotEmpty() && canRetain(it, now) } }
            .sortedWith(compareByDescending<ServerNode> { it.isSelected }.thenByDescending { it.lastVerifiedAt }.thenBy { it.id })
            .take(MAX_RETAINED_NODES)
            .map { it.copy(isRetained = true, retainedAt = it.retainedAt.takeIf { value -> value > 0 } ?: now) }
            .toList()
        return refreshed + retained
    }

    fun canRetain(node: ServerNode, now: Long): Boolean = node.lastVerifiedAt > 0 &&
        node.lastVerifiedAt > node.lastVerificationFailedAt && node.lastVerifiedAt <= now &&
        now - node.lastVerifiedAt <= RETENTION_MILLIS &&
        (!node.isRetained || node.retainedAt > 0 && node.retainedAt <= now && now - node.retainedAt <= RETENTION_MILLIS)

    fun sameConnection(first: ServerNode, second: ServerNode): Boolean = identity(first) == identity(second)

    fun deletionKey(node: ServerNode): String {
        val profile = identity(node)
        val fields = listOf(node.name, profile.protocol, profile.address, profile.port.toString(), profile.uuid,
            profile.flow, profile.encryption, profile.network, profile.security, profile.sni, profile.fingerprint,
            profile.publicKey, profile.shortId, profile.spiderX, profile.path, profile.host, profile.mode,
            profile.padding, profile.fullConfigJson.orEmpty(), profile.rawLink, profile.amneziaWg?.let(AmneziaWg::conf).orEmpty())
        val bytes = fields.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun identity(node: ServerNode) = node.copy(
        id = "", name = "", ping = 0L,
        // HY2 keeps additional connection parameters in its share link. Compare the generated
        // transport so aliases and equivalent port lists do not invalidate measured quality.
        // An invalid old link must not prevent the provider from replacing it with a valid one.
        rawLink = when {
            node.isHysteria2 -> runCatching { Hysteria2Profile.outbound(node).toString() }.getOrElse { node.rawLink }
            node.protocol in ExtendedProxy.schemes -> ExtendedProxy.identity(node)
            node.protocol == "naive" || node.isXdns -> node.rawLink.substringBefore('#')
            else -> ""
        },
        isSelected = false,
        subId = "", subName = "", lastVerifiedAt = 0, lastVerificationFailedAt = 0,
        isRetained = false, retainedAt = 0
    )
}
