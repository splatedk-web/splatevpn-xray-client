package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import org.junit.Assert.*
import org.junit.Test

class TvFeaturesTest {

    @Test
    fun tvSettingsStateClampsScaleOverscanAndGuestPin() {
        val state = TvSettingsState(
            uiScalePercent = 240,
            overscanPercent = -5,
            guestPinSequence = "u1dXr9L!"
        ).validated()

        assertEquals(150, state.uiScalePercent)
        assertEquals(1.5f, state.scaleFactor, 0.001f)
        assertEquals(0, state.overscanPercent)
        assertEquals(0, state.overscanHorizontalDp)
        assertEquals("UDRL", state.guestPinSequence)
        assertTrue(state.isGuestLockEnabled)

        val minState = TvSettingsState(uiScalePercent = 20, overscanPercent = 25, guestPinSequence = "UD").validated()
        assertEquals(70, minState.uiScalePercent)
        assertEquals(10, minState.overscanPercent)
        assertEquals(100, minState.overscanHorizontalDp)
        assertEquals(70, minState.overscanVerticalDp)
        assertFalse(minState.isGuestLockEnabled)
    }

    @Test
    fun tvUiModeOverrideParsesKnownAndUnknownValues() {
        assertEquals(TvUiModeOverride.AUTO, TvUiModeOverride.fromId("auto"))
        assertEquals(TvUiModeOverride.FORCE_TV, TvUiModeOverride.fromId("tv"))
        assertEquals(TvUiModeOverride.FORCE_STANDARD, TvUiModeOverride.fromId("standard"))
        assertEquals(TvUiModeOverride.AUTO, TvUiModeOverride.fromId("invalid"))
        assertEquals(TvUiModeOverride.AUTO, TvUiModeOverride.fromId(null))
    }

    @Test
    fun webRemoteHtmlIncludesPinHeaderAndImportEndpoints() {
        val html = LanRemoteControlServer.buildWebRemoteHtml()
        assertTrue(html.contains("X-Splate-Pin"))
        assertTrue(html.contains("/api/connect"))
        assertTrue(html.contains("/api/disconnect"))
        assertTrue(html.contains("/api/import"))
        assertTrue(html.contains("/api/servers"))
    }

    @Test
    fun streamingPresetsContainCoreTvApps() {
        assertTrue("com.google.android.youtube.tv" in TvPreferences.STREAMING_YOUTUBE_PACKAGES)
        assertTrue("com.liskovsoft.smarttubetv" in TvPreferences.STREAMING_YOUTUBE_PACKAGES)
        assertTrue("com.netflix.ninja" in TvPreferences.STREAMING_CINEMA_PACKAGES)
        assertTrue("org.xbmc.kodi" in TvPreferences.STREAMING_CINEMA_PACKAGES)
    }
}
