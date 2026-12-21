package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.data.SubscriptionDeviceDefaults
import com.danieldk.splatevpn.data.SubscriptionDeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionDeviceProfileDraftTest {
    private val defaults = SubscriptionDeviceDefaults(
        hwid = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        deviceOs = "Android",
        osVersion = "15",
        deviceModel = "Pixel 8 Pro"
    )

    @Test
    fun draftStartsWithOriginalValuesAndTracksOverrides() {
        val initial = SubscriptionDeviceProfileDraft.from(defaults, SubscriptionDeviceProfile())
        assertEquals(defaults.hwid, initial.hwid)
        assertEquals("Android", initial.deviceOs)
        assertEquals("15", initial.osVersion)
        assertEquals("Pixel 8 Pro", initial.deviceModel)
        assertTrue(initial.isValid)
        assertFalse(initial.hasCustomValues(defaults))
        assertTrue(initial.toProfile(defaults).isEmpty)
        assertFalse(initial.toString().contains(defaults.hwid))

        val edited = initial.copy(deviceOs = "iOS", osVersion = "18.2", deviceModel = "iPhone 15 Pro")
        assertTrue(edited.isValid)
        assertTrue(edited.hasCustomValues(defaults))
        assertEquals(
            SubscriptionDeviceProfile(
                hwid = null,
                deviceOs = "iOS",
                osVersion = "18.2",
                deviceModel = "iPhone 15 Pro"
            ),
            edited.toProfile(defaults)
        )
    }

    @Test
    fun draftFlagsInvalidHeadersAndShortensLongHwidPreview() {
        val initial = SubscriptionDeviceProfileDraft.from(defaults, SubscriptionDeviceProfile())
        val badHwid = initial.copy(hwid = "ab")
        assertTrue(badHwid.hwidError)
        assertFalse(badHwid.isValid)

        val badModel = initial.copy(deviceModel = "Модель")
        assertTrue(badModel.deviceModelError)
        assertFalse(badModel.isValid)

        val preview = shortHwidPreview(defaults.hwid)
        assertTrue(preview.startsWith("0123456789ab"))
        assertTrue(preview.endsWith("abcdef"))
        assertTrue(preview.length < defaults.hwid.length)
        assertEquals("short-id", shortHwidPreview("short-id"))
    }

    @Test
    fun subscriptionAgentDisplayAndAutoOrderMatchDeviceBindingMode() {
        assertEquals("Happ", formatSubscriptionAgentDisplay(com.danieldk.splatevpn.data.SubscriptionUserAgent.HAPP))
        assertEquals(
            "v2rayNG (v2rayNG/1.8.5)",
            formatSubscriptionAgentDisplay(com.danieldk.splatevpn.data.SubscriptionUserAgent.V2RAY)
        )
        assertEquals(
            listOf(com.danieldk.splatevpn.data.SubscriptionUserAgent.SPLATE),
            com.danieldk.splatevpn.data.SubscriptionUserAgent.autoFallbackOrder(deviceBound = true)
        )
        assertEquals(
            com.danieldk.splatevpn.data.SubscriptionUserAgent.V2RAY,
            com.danieldk.splatevpn.data.SubscriptionUserAgent.defaultAutoClient(deviceBound = false)
        )
        assertEquals(
            com.danieldk.splatevpn.data.SubscriptionUserAgent.SPLATE,
            com.danieldk.splatevpn.data.SubscriptionUserAgent.defaultAutoClient(deviceBound = true)
        )
    }
}
