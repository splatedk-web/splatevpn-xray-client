package com.danieldk.splatevpn.data

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window

internal object AppPerformance {
    val stats = PerformanceStats()
    private var visible = 0
    private var coldCandidate = false
    private val metricsHandler: Handler by lazy {
        val thread = HandlerThread("splate-frame-metrics", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        Handler(thread.looper)
    }

    fun processCreated() {
        stats.background(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime())
        // A worker or service can start the process long before the first UI launch.
        coldCandidate = true
        Looper.myQueue().addIdleHandler { coldCandidate = false; false }
    }

    fun started() {
        if (++visible == 1) stats.foreground(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime())
    }

    fun stopped() {
        if (--visible == 0) stats.background(SystemClock.elapsedRealtime(), Process.getElapsedCpuTime())
    }

    fun observe(window: Window): Window.OnFrameMetricsAvailableListener {
        var first = coldCandidate
        coldCandidate = false
        var cachedHz = runCatching { window.decorView.display?.refreshRate?.takeIf { it in 1f..1000f } }.getOrNull() ?: 60f
        var lastHzReadAt = SystemClock.elapsedRealtime()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastHzReadAt >= 2000L) {
                lastHzReadAt = nowMs
                cachedHz = runCatching { window.decorView.display?.refreshRate?.takeIf { it in 1f..1000f } }.getOrNull() ?: cachedHz
            }
            val period = (1_000_000_000.0 / cachedHz).toLong()
            val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else period
            val startup = if (first && duration > 0) {
                first = false
                val vsync = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
                if (vsync > 0) (vsync + duration) / 1_000_000 - Process.getStartUptimeMillis() else null
            } else null
            stats.frame(duration, deadline.takeIf { it > 0 } ?: period, period, dropped, startup)
        }
        window.addOnFrameMetricsAvailableListener(listener, metricsHandler)
        return listener
    }
}
