package com.danieldk.splatevpn.data

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

class IgareckBackgroundResilienceTest {
    @Test
    fun stoppingIdleAntiDpiBridgeAndRepeatedProxyStopsDoNotThrowForegroundExceptions() = runBlocking {
        assumeTrue(IgareckRuntime.isSupported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bridge = Class.forName("com.igareck.antidpi.SplateIgareckBridge")
        val proxyClass = Class.forName("com.igareck.antidpi.ProxyService")
        val stopAction = proxyClass.getField("STOP").get(null) as String

        // Must be a clean no-op when ProxyService is idle (including background workers).
        bridge.getMethod("stop", android.content.Context::class.java).invoke(null, context)

        // Repeated startForegroundService(STOP) intents must always promote cleanly and stop without
        // ForegroundServiceDidNotStartInTimeException.
        repeat(2) {
            context.startForegroundService(Intent(context, proxyClass).setAction(stopAction))
            delay(250)
        }
        delay(500)
        assertFalse(IgareckRuntime.status(context).running)
    }
}
