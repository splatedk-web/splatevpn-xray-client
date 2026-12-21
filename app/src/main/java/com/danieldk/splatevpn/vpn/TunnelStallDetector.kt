package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.MultiEgressConfig

/**
 * Real-time detector for silent blackhole stalls (TX flowing while RX stays zero) and
 * Xray socket error bursts (connection reset / EOF / i/o timeout) for both the primary tunnel
 * and dedicated Multi-Egress outbounds.
 */
internal class TunnelStallDetector(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    @Volatile var dedicatedTags: Set<String> = emptySet()
    private val lock = Any()
    private var lastRxBytes: Long = -1L
    private var lastTxBytes: Long = -1L
    private var stallAccumulatedTxBytes: Long = 0L
    private var stallStartedAtMs: Long = Long.MIN_VALUE
    private var primaryStallTriggered: Boolean = false
    private val primaryErrorTimestamps = ArrayDeque<Long>()
    private val multiEgressErrorTimestamps = HashMap<String, ArrayDeque<Long>>()

    fun recordTrafficSample(totalRxBytes: Long, totalTxBytes: Long, nowMs: Long = clockMs()): Boolean = synchronized(lock) {
        if (lastRxBytes < 0L || totalRxBytes < lastRxBytes || totalTxBytes < lastTxBytes) {
            lastRxBytes = totalRxBytes
            lastTxBytes = totalTxBytes
            stallAccumulatedTxBytes = 0L
            stallStartedAtMs = Long.MIN_VALUE
            return@synchronized false
        }
        val deltaRx = totalRxBytes - lastRxBytes
        val deltaTx = totalTxBytes - lastTxBytes
        lastRxBytes = totalRxBytes
        lastTxBytes = totalTxBytes

        if (deltaRx >= ACTIVE_RX_RESET_BYTES) {
            stallAccumulatedTxBytes = 0L
            stallStartedAtMs = Long.MIN_VALUE
            return@synchronized false
        }
        if (deltaTx > 0L && deltaRx == 0L) {
            if (stallStartedAtMs == Long.MIN_VALUE) stallStartedAtMs = nowMs
            stallAccumulatedTxBytes += deltaTx
            if (stallAccumulatedTxBytes >= BLACKHOLE_TX_THRESHOLD_BYTES &&
                nowMs - stallStartedAtMs >= BLACKHOLE_DURATION_MS
            ) {
                primaryStallTriggered = true
                stallAccumulatedTxBytes = 0L
                stallStartedAtMs = Long.MIN_VALUE
                return@synchronized true
            }
        }
        false
    }

    /**
     * Inspects an Xray log line for transport failure bursts.
     * Returns the Multi-Egress tag if a Multi-Egress outbound crossed its failure burst threshold, else null.
     */
    fun recordXrayLogLine(rawLine: String, nowMs: Long = clockMs()): String? {
        val lower = rawLine.lowercase()
        // Ignore harmless local loopback resets from Android apps closing their own sockets.
        if (lower.contains("read tcp 127.0.0.1:") && lower.contains("connection reset")) return null
        val isTransportError = lower.contains("connection reset by peer") ||
            lower.contains("i/o timeout") ||
            lower.contains("failed to process outbound traffic") ||
            lower.contains("failed to dial") ||
            lower.contains("tls: handshake failure") ||
            lower.contains("unexpected eof")
        if (!isTransportError) return null

        synchronized(lock) {
            // Errors explicitly attributed to an app or standby do not describe the primary tunnel.
            if (hasTag(lower, "proxy-standby-", prefix = true)) return null
            val matchedMultiTag = if (hasTag(lower, "dedicated-server-", prefix = true)) {
                dedicatedTags.firstOrNull { hasTag(lower, it.lowercase()) } ?: return null
            } else MULTI_EGRESS_TAGS.firstOrNull { hasTag(lower, it) }
            if (matchedMultiTag != null) {
                val deque = multiEgressErrorTimestamps.getOrPut(matchedMultiTag) { ArrayDeque() }
                deque.addLast(nowMs)
                pruneOld(deque, nowMs, MULTI_EGRESS_ERROR_WINDOW_MS)
                if (deque.size >= MULTI_EGRESS_ERROR_BURST_THRESHOLD) {
                    deque.clear()
                    return matchedMultiTag
                }
                return null
            }

            primaryErrorTimestamps.addLast(nowMs)
            pruneOld(primaryErrorTimestamps, nowMs, PRIMARY_ERROR_WINDOW_MS)
            if (primaryErrorTimestamps.size >= PRIMARY_ERROR_BURST_THRESHOLD) {
                primaryStallTriggered = true
                primaryErrorTimestamps.clear()
            }
            return null
        }
    }

    private fun hasTag(line: String, tag: String, prefix: Boolean = false): Boolean =
        if (prefix) line.contains("[$tag") || line.contains("outbound/$tag") || line.contains("tag: $tag")
        else line.contains("[$tag]") || listOf("outbound/", "tag: ").any { prefixText ->
            val index = line.indexOf(prefixText + tag)
            index >= 0 && line.getOrNull(index + prefixText.length + tag.length)?.let {
                !it.isLetterOrDigit() && it !in "-_."
            } != false
        }

    fun recentPrimaryErrorCount(nowMs: Long = clockMs()): Int = synchronized(lock) {
        pruneOld(primaryErrorTimestamps, nowMs, PRIMARY_ERROR_WINDOW_MS)
        primaryErrorTimestamps.size
    }

    fun consumePrimaryStallTrigger(): Boolean = synchronized(lock) {
        val was = primaryStallTriggered
        primaryStallTriggered = false
        was
    }

    fun reset() = synchronized(lock) {
        lastRxBytes = -1L
        lastTxBytes = -1L
        stallAccumulatedTxBytes = 0L
        stallStartedAtMs = Long.MIN_VALUE
        primaryStallTriggered = false
        primaryErrorTimestamps.clear()
        multiEgressErrorTimestamps.clear()
    }

    private fun pruneOld(deque: ArrayDeque<Long>, nowMs: Long, windowMs: Long) {
        while (deque.isNotEmpty() && (nowMs - deque.first() > windowMs || nowMs < deque.first())) {
            deque.removeFirst()
        }
    }

    companion object {
        const val BLACKHOLE_TX_THRESHOLD_BYTES = 8_192L
        const val BLACKHOLE_DURATION_MS = 4_500L
        const val ACTIVE_RX_RESET_BYTES = 512L
        const val PRIMARY_ERROR_WINDOW_MS = 6_000L
        const val PRIMARY_ERROR_BURST_THRESHOLD = 4
        const val MULTI_EGRESS_ERROR_WINDOW_MS = 12_000L
        const val MULTI_EGRESS_ERROR_BURST_THRESHOLD = 3

        val MULTI_EGRESS_TAGS = listOf(
            MultiEgressConfig.AI_OUTBOUND_TAG,
            MultiEgressConfig.VIDEO_OUTBOUND_TAG,
            MultiEgressConfig.DISCORD_OUTBOUND_TAG,
            MultiEgressConfig.TELEGRAM_OUTBOUND_TAG,
            MultiEgressConfig.STREAMING_OUTBOUND_TAG
        )
    }
}
