package com.danieldk.splatevpn.vpn

/**
 * Adaptive power & passive-health policy for the auto-balancer:
 * - Skips redundant active HTTP health probes when live bidirectional TUN traffic proves tunnel health.
 * - Stretches check intervals and pauses background warm-standby probes when the screen is off,
 *   Battery Saver (PowerSaveMode) is active, or battery level is critically low.
 */
internal object BalancerPowerPolicy {

    const val LOW_BATTERY_THRESHOLD_PERCENT = 15
    const val PASSIVE_RX_MIN_BYTES = 4_096L
    const val PASSIVE_TX_MIN_BYTES = 1_024L
    const val MAX_PASSIVE_SKIP_WINDOW_MS = 45_000L

    fun effectiveHealthIntervalMs(
        baseIntervalSeconds: Int,
        isScreenInteractive: Boolean,
        isPowerSaveMode: Boolean,
        batteryPercent: Int
    ): Long {
        val base = baseIntervalSeconds.coerceIn(2, 60).toLong()
        val lowBattery = batteryPercent in 1..LOW_BATTERY_THRESHOLD_PERCENT
        val effectiveSec = when {
            isPowerSaveMode || lowBattery -> (base * 5L).coerceAtLeast(60L).coerceAtMost(180L)
            !isScreenInteractive -> (base * 4L).coerceAtLeast(45L).coerceAtMost(120L)
            else -> base
        }
        return effectiveSec * 1_000L
    }

    fun shouldSkipActiveHealthProbe(
        deltaRxBytes: Long,
        deltaTxBytes: Long,
        recentXrayErrors: Int,
        msSinceLastActiveProbe: Long,
        failedSamples: Int,
        trustAggregateTraffic: Boolean = true
    ): Boolean {
        if (!trustAggregateTraffic) return false
        if (failedSamples > 0 || recentXrayErrors > 0) return false
        if (msSinceLastActiveProbe >= MAX_PASSIVE_SKIP_WINDOW_MS || msSinceLastActiveProbe < 0L) return false
        return deltaRxBytes >= PASSIVE_RX_MIN_BYTES && deltaTxBytes >= PASSIVE_TX_MIN_BYTES
    }

    fun shouldRunStandbyRefresh(
        isScreenInteractive: Boolean,
        isPowerSaveMode: Boolean,
        batteryPercent: Int
    ): Boolean {
        val lowBattery = batteryPercent in 1..LOW_BATTERY_THRESHOLD_PERCENT
        return isScreenInteractive && !isPowerSaveMode && !lowBattery
    }
}
