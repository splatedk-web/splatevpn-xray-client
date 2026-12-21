package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.FailureReason
import com.danieldk.splatevpn.data.NodeHealthState
import com.danieldk.splatevpn.data.ServerQualityTracker
import java.util.concurrent.ConcurrentHashMap

/** Compare against at least two of the last three real RTTs, including the latest. */
internal class StableLatencyWindow {
    private var older = 0L
    private var previous = 0L

    fun reset() {
        older = 0L
        previous = 0L
    }

    fun record(current: Long): Long? {
        if (current <= 0L) {
            reset()
            return null
        }
        val confirmed = if (older > 0) minOf(current, maxOf(older, previous)) else null
        older = previous
        previous = current
        return confirmed
    }
}

/**
 * Tracks dead-server quarantine windows and sliding-window auto-switch rate limits on monotonic clocks,
 * synchronized with [ServerQualityTracker] so failover quarantine and probe quarantine never split-brain.
 */
internal class ServerQuarantineTracker(
    private val wallClock: (() -> Long)? = null,
    @Volatile var deadServerClock: () -> Long = { System.nanoTime() / 1_000_000L },
    @Volatile private var qualityTracker: ServerQualityTracker? = null
) {
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private val switchLock = Any()
    private val switchTimestamps = ArrayDeque<Long>()

    private fun currentWallMs(): Long = wallClock?.invoke() ?: System.currentTimeMillis()
    private fun currentMonotonicMs(): Long = wallClock?.invoke() ?: (System.nanoTime() / 1_000_000L)

    @Volatile
    private var lastSwitchMonotonicMs: Long = Long.MIN_VALUE

    @Volatile
    var lastAutoSwitchTimestamp: Long = 0L
        set(value) = synchronized(switchLock) {
            field = value
            lastSwitchMonotonicMs = if (value <= 0L) {
                Long.MIN_VALUE
            } else {
                val deltaFromWall = currentWallMs() - value
                currentMonotonicMs() - deltaFromWall
            }
        }

    fun attachQualityTracker(tracker: ServerQualityTracker) {
        qualityTracker = tracker
    }

    val deadServerIds: Set<String>
        get() {
            val now = deadServerClock()
            return failedUntil.entries.mapNotNullTo(hashSetOf()) { (id, until) ->
                if (now < until) id else {
                    failedUntil.remove(id, until)
                    null
                }
            }
        }

    val consecutiveAutoSwitchCount: Int
        get() = synchronized(switchLock) { cleanAndGetWindowCountLocked() }

    fun markDeadServer(serverId: String, reason: FailureReason = FailureReason.UNKNOWN) {
        val duration = (QUARANTINE_MS * reason.quarantineMultiplier).coerceAtMost(MAX_QUARANTINE_MS)
        failedUntil[serverId] = deadServerClock() + duration
        qualityTracker?.recordFailure(serverId, reason)
    }

    fun unmarkDeadServer(serverId: String) {
        failedUntil.remove(serverId)
        qualityTracker?.unmarkQuarantine(serverId)
    }

    fun healthStateOf(serverId: String): NodeHealthState {
        val now = deadServerClock()
        val until = failedUntil[serverId]
        if (until != null && now < until) return NodeHealthState.QUARANTINED
        return qualityTracker?.healthStateOf(serverId) ?: NodeHealthState.HEALTHY
    }

    private fun cleanAndGetWindowCountLocked(): Int {
        val now = currentMonotonicMs()
        while (switchTimestamps.isNotEmpty()) {
            val age = now - switchTimestamps.first()
            if (age > SLIDING_WINDOW_MS || age < 0L) {
                switchTimestamps.removeFirst()
            } else {
                break
            }
        }
        return switchTimestamps.size
    }

    fun canAutoSwitch(isDeadNode: Boolean, optimizeCooldownMs: Long = OPTIMIZE_COOLDOWN_MS): Boolean =
        synchronized(switchLock) {
            val now = currentMonotonicMs()
            val minCooldown = if (isDeadNode) DEAD_NODE_COOLDOWN_MS else optimizeCooldownMs
            val lastMono = lastSwitchMonotonicMs
            if (lastMono != Long.MIN_VALUE) {
                val elapsed = now - lastMono
                if (elapsed in 0L until minCooldown) {
                    return@synchronized false
                }
            }
            if (!isDeadNode && cleanAndGetWindowCountLocked() >= MAX_OPTIMIZE_SWITCHES_IN_WINDOW) {
                return@synchronized false
            }
            true
        }

    fun recordAutoSwitch() = synchronized(switchLock) {
        val monoNow = currentMonotonicMs()
        val wallNow = currentWallMs()
        lastAutoSwitchTimestamp = wallNow
        lastSwitchMonotonicMs = monoNow
        switchTimestamps.addLast(monoNow)
    }

    fun resetAutoSwitchLimits() = synchronized(switchLock) {
        switchTimestamps.clear()
        lastAutoSwitchTimestamp = 0L
        lastSwitchMonotonicMs = Long.MIN_VALUE
    }

    fun clearDeadServers() {
        failedUntil.clear()
        resetAutoSwitchLimits()
    }

    companion object {
        const val QUARANTINE_MS = 60_000L
        const val MAX_QUARANTINE_MS = 300_000L
        const val SLIDING_WINDOW_MS = 300_000L
        const val MAX_OPTIMIZE_SWITCHES_IN_WINDOW = 4
        const val DEAD_NODE_COOLDOWN_MS = 1_000L
        const val OPTIMIZE_COOLDOWN_MS = 60_000L
    }
}
