package com.danieldk.splatevpn.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.UiPerformanceSettings
import com.danieldk.splatevpn.ui.screens.TelemetryHUD
import com.danieldk.splatevpn.ui.theme.LocalUiPerformanceSettings
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CounterMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyChangedDigitMovesAndExposesOneCurrentValue() {
        val value = mutableStateOf("00:58")
        val enabled = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalUiPerformanceSettings provides UiPerformanceSettings(animationsEnabled = enabled.value)) {
                RollingCounterText(value.value, Color.White, 32.sp, Modifier.background(Color.Black).testTag("counter"))
            }
        }
        val node = compose.onNodeWithTag("counter")
        fun frame() = node.captureToImage().asAndroidBitmap()
        val before = frame()
        compose.mainClock.autoAdvance = false
        value.value = "00:59"
        compose.mainClock.advanceTimeBy(144)
        node.assertTextEquals("00:59")
        val during = frame()
        compose.mainClock.advanceTimeBy(400)
        val after = frame()
        assertFalse(before.sameAs(during))
        assertFalse(after.sameAs(during))
        for (x in 0 until before.width * 4 / 5 - 1) {
            for (y in 0 until before.height) {
                assertEquals(before.getPixel(x, y), during.getPixel(x, y))
            }
        }
        enabled.value = false
        value.value = "01:00"
        compose.mainClock.advanceTimeByFrame()
        val instant = frame()
        compose.mainClock.advanceTimeBy(400)
        assertTrue(instant.sameAs(frame()))
        value.value = "01:00:00"
        compose.mainClock.advanceTimeByFrame()
        node.assertTextEquals("01:00:00")
    }

    @Test fun metricPreview() {
        val sample = mutableStateOf(0)
        val times = listOf("00:58", "00:59", "01:00", "01:01")
        val speeds = listOf("12.34", "12.39", "14.68", "13.51")
        compose.setContent {
            SplateVPNTheme(themeSetting = "dark", languageSetting = "ru") {
                CompositionLocalProvider(LocalDensity provides Density(2f)) {
                    Column(
                        Modifier.width(360.dp).background(Color(0xFF080D18)).testTag("preview").padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        val i = sample.value
                        RollingCounterText(times[i], Color(0xFF7EDDDF), 26.sp,
                            Modifier.liquidGlass(cornerRadius = 22).padding(horizontal = 24.dp, vertical = 10.dp),
                            letterSpacing = 1.sp)
                        TelemetryHUD(true, "${42+i} ms", 42L+i, "${speeds[i]} MB/s", "0.${53+i} MB/s")
                    }
                }
            }
        }
        val preview = compose.onNodeWithTag("preview").assertExists()
        if (InstrumentationRegistry.getArguments().getString("exportFrames") != "true") {
            sample.value = 2
            compose.onNodeWithText("01:00").assertExists()
            compose.onNodeWithText("14.68 MB/s").assertExists()
            return
        }
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "counter-preview").apply { mkdirs() }
        compose.mainClock.autoAdvance = false
        repeat(4) { i ->
            sample.value = i
            repeat(60) { frame ->
                compose.mainClock.advanceTimeByFrame()
                val bitmap = preview.captureToImage().asAndroidBitmap()
                File(dir, "${i * 60 + frame}.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
