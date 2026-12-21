package com.danieldk.splatevpn.data

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.danieldk.splatevpn.MainActivity
import org.junit.Assert.*
import org.junit.Test

class PerformanceLifecycleTest {
    @Test fun framesAndBackgroundSamplingFollowActivityVisibility() {
        val stats = AppPerformance.stats
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            val start = SystemClock.elapsedRealtime()
            while (stats.snapshot().frames == 0L && SystemClock.elapsedRealtime() - start < 15000) {
                Thread.sleep(100)
            }
            assertTrue(stats.snapshot().frames > 0)
            val foreground = stats.snapshot().backgroundCalls
            stats.request()
            assertEquals(foreground, stats.snapshot().backgroundCalls)
            activity.moveToState(Lifecycle.State.CREATED)
            stats.request()
            assertTrue(stats.snapshot().backgroundCalls > foreground)
            Thread.sleep(5100)
            activity.moveToState(Lifecycle.State.RESUMED)
            assertTrue(stats.snapshot().backgroundMs >= 5000)
            assertNotNull(stats.snapshot().cpuPercent)
            activity.recreate()
        }
    }
}
