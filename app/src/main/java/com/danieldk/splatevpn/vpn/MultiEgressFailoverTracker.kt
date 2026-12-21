package com.danieldk.splatevpn.vpn

import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks temporarily unhealthy Multi-Egress outbounds (`ai-egress`, `video-egress`, `discord-egress`,
 * `telegram-egress`, `streaming-egress`) so traffic automatically fails over to the healthy primary
 * `proxy` outbound instead of silently breaking while the main VPN remains connected.
 */
internal class MultiEgressFailoverTracker(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private data class FailureEntry(
        val failedUntilMs: Long,
        val failureCount: Int
    )

    private val failedTags = ConcurrentHashMap<String, FailureEntry>()

    @Synchronized
    fun markFailed(tag: String): Boolean {
        val now = clockMs()
        val prev = failedTags[tag]
        if (prev != null && now < prev.failedUntilMs) return false
        val recent = prev?.takeIf { now - it.failedUntilMs < MAX_COOLDOWN_MS }
        val nextCount = ((recent?.failureCount ?: 0) + 1).coerceAtMost(4)
        val cooldown = (BASE_COOLDOWN_MS shl (nextCount - 1)).coerceAtMost(MAX_COOLDOWN_MS)
        failedTags[tag] = FailureEntry(failedUntilMs = now + cooldown, failureCount = nextCount)
        return true
    }

    // Expiry permits a new probe, never an unverified return.
    fun pending(key: String) = failedTags.containsKey(key)
    fun retain(keys: Set<String>) { failedTags.keys.retainAll(keys) }

    fun isFailedOver(tag: String): Boolean {
        val entry = failedTags[tag] ?: return false
        return clockMs() < entry.failedUntilMs
    }

    fun activeFailoverTags(): Set<String> {
        val now = clockMs()
        return failedTags.entries.mapNotNullTo(hashSetOf()) { (tag, entry) ->
            tag.takeIf { now < entry.failedUntilMs }
        }
    }

    fun clearTag(tag: String) {
        failedTags.remove(tag)
    }

    fun clearAll() {
        failedTags.clear()
    }

    companion object {
        const val BASE_COOLDOWN_MS = 3 * 60_000L
        const val MAX_COOLDOWN_MS = 10 * 60_000L
    }
}
