package com.danieldk.splatevpn.data

internal data class Timing(val lastMs: Long, val totalMs: Long, val count: Long) {
    val averageMs get() = totalMs / count
}

internal data class PerformanceSnapshot(
    val coldMs: Long?, val connect: Timing?, val recovery: Timing?,
    val cpuPercent: Double?, val backgroundMs: Long, val backgroundCalls: Long,
    val frames: Long, val missed: Long, val missingReports: Long
)

/** Process-local aggregates. All times are monotonic milliseconds, except frame measurements. */
internal class PerformanceStats {
    private var coldMs: Long? = null
    private var connect: Timing? = null
    private var recovery: Timing? = null
    private var starting: Long? = null
    private var offline: Long? = null
    private var backgroundSince: Long? = null
    private var cpuStart = 0L
    private var cpuPercent: Double? = null
    private var backgroundMs = 0L
    private var backgroundCalls = 0L
    private var frames = 0L
    private var missed = 0L
    private var missingReports = 0L

    @Synchronized fun start(now: Long) {
        starting = now
        offline = null
    }

    @Synchronized fun stop() {
        starting = null
        offline = null
    }

    @Synchronized fun lost(now: Long) {
        if (offline == null) offline = now
    }

    private fun Timing?.add(ms: Long) = Timing(ms, (this?.totalMs ?: 0L) + ms, (this?.count ?: 0L) + 1)

    @Synchronized fun success(now: Long) {
        starting?.let { if (now >= it) { connect = connect.add(now - it); starting = null } }
        offline?.let { if (now >= it) { recovery = recovery.add(now - it); offline = null } }
    }

    @Synchronized fun background(now: Long, cpu: Long) {
        backgroundSince = now
        cpuStart = cpu
    }

    @Synchronized fun foreground(now: Long, cpu: Long) {
        val duration = now - (backgroundSince ?: return)
        backgroundSince = null
        if (duration >= 5000 && cpu >= cpuStart) {
            backgroundMs = duration
            cpuPercent = (cpu - cpuStart) * 100.0 / duration
        }
    }

    @Synchronized fun request() {
        if (backgroundSince != null) backgroundCalls++
    }

    @Synchronized fun frame(durationNs: Long, deadlineNs: Long, periodNs: Long, dropped: Int, startupMs: Long?) {
        missingReports += dropped.coerceAtLeast(0)
        if (startupMs != null && startupMs >= 0 && coldMs == null) coldMs = startupMs
        if (durationNs <= 0 || periodNs <= 0 || deadlineNs <= 0) return
        frames++
        // A dropped callback means missing telemetry, not a missed display refresh.
        if (durationNs > deadlineNs) missed += 1 + (durationNs - deadlineNs - 1) / periodNs
    }

    @Synchronized fun snapshot() = PerformanceSnapshot(coldMs, connect, recovery,
        cpuPercent, backgroundMs, backgroundCalls, frames, missed, missingReports)

    @Synchronized fun reset() {
        connect = null
        recovery = null
        cpuPercent = null
        backgroundMs = 0
        backgroundCalls = 0
        frames = 0
        missed = 0
        missingReports = 0
    }
}
