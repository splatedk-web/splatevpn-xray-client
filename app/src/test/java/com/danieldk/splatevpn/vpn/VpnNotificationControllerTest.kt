package com.danieldk.splatevpn.vpn

import android.app.Service
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.AppDisguise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnNotificationControllerTest {

    @Test
    fun hidesPingAndSpeedWhenShowSpeedIsDisabled() {
        val details = VpnNotificationController.formatConnectedDetails(
            showSpeed = false,
            pingMs = 634L,
            trafficBody = "↓ 12 KB/s • ↑ 4 KB/s",
            pingText = { "Пинг: $it мс" },
            unknownPingText = { "Пинг: —" },
            activeText = { "VPN подключён" }
        )

        assertEquals("VPN подключён", details)
    }

    @Test
    fun showsPingAndSpeedWhenShowSpeedIsEnabled() {
        val details = VpnNotificationController.formatConnectedDetails(
            showSpeed = true,
            pingMs = 634L,
            trafficBody = "↓ 12 KB/s • ↑ 4 KB/s",
            pingText = { "Пинг: $it мс" },
            unknownPingText = { "Пинг: —" },
            activeText = { "VPN подключён" }
        )

        assertEquals("Пинг: 634 мс • ↓ 12 KB/s • ↑ 4 KB/s", details)
    }

    @Test
    fun showsUnknownPingWhenLatencyUnavailableAndShowSpeedEnabled() {
        val details = VpnNotificationController.formatConnectedDetails(
            showSpeed = true,
            pingMs = 0L,
            trafficBody = null,
            pingText = { "Пинг: $it мс" },
            unknownPingText = { "Пинг: —" },
            activeText = { "VPN подключён" }
        )

        assertEquals("Пинг: —", details)
    }

    @Test
    fun stealthPresentationUsesNeutralServiceTitleWithoutDisguiseOrSyncLeak() {
        val calcRu = VpnNotificationController.resolvePresentation(
            rawTitle = "SplateVPN • FI-1",
            showServer = true,
            stealth = true,
            disguise = AppDisguise.CALCULATOR,
            isRussian = true
        )
        assertEquals("Фоновая служба", calcRu.title)
        assertEquals(R.drawable.ic_stealth_notification, calcRu.smallIconRes)
        assertTrue(calcRu.stealth)
        assertTrue(calcRu.disguised)

        for (disguise in AppDisguise.entries) {
            val ru = VpnNotificationController.resolvePresentation("SplateVPN", true, true, disguise, true)
            val en = VpnNotificationController.resolvePresentation("SplateVPN", true, true, disguise, false)
            assertFalse("Stealth RU title must not mention Sync: ${ru.title}", ru.title.contains("синхрон", ignoreCase = true))
            assertFalse("Stealth EN title must not mention Sync: ${en.title}", en.title.contains("sync", ignoreCase = true))
            assertFalse("Stealth RU title must not mention SplateVPN: ${ru.title}", ru.title.contains("splate", ignoreCase = true))
            assertFalse("Stealth EN title must not mention SplateVPN: ${en.title}", en.title.contains("splate", ignoreCase = true))
            assertFalse("Stealth RU title must not pretend to be Calculator under SplateVPN header: ${ru.title}", ru.title.contains("калькулятор", ignoreCase = true))
            assertFalse("Stealth EN title must not pretend to be Calculator under SplateVPN header: ${en.title}", en.title.contains("calculator", ignoreCase = true))
            assertEquals(R.drawable.ic_stealth_notification, ru.smallIconRes)
        }
    }

    @Test
    fun disguisedNonStealthPresentationAvoidsAbsurdDisguiseNameInNotificationBody() {
        val notes = VpnNotificationController.resolvePresentation(
            rawTitle = "SplateVPN",
            showServer = true,
            stealth = false,
            disguise = AppDisguise.NOTES,
            isRussian = true
        )
        assertEquals("Служба", notes.title)
        assertEquals("Служба", notes.substName)
        assertEquals(R.drawable.ic_notif_disguise_notes, notes.smallIconRes)
        assertFalse(notes.stealth)
        assertTrue(notes.disguised)

        val weatherWithHiddenServer = VpnNotificationController.resolvePresentation(
            rawTitle = "Подключено: NL-1",
            showServer = false,
            stealth = false,
            disguise = AppDisguise.WEATHER,
            isRussian = false
        )
        assertEquals("Service", weatherWithHiddenServer.title)
        assertEquals("Service", weatherWithHiddenServer.substName)
        assertEquals(R.drawable.ic_notif_disguise_weather, weatherWithHiddenServer.smallIconRes)
    }

    @Test
    fun foregroundNotificationCoordinatorDetachesSharedStealthSlotUntilLastServiceStops() {
        ForegroundNotificationCoordinator.resetForTest()
        val sharedId = ForegroundNotificationCoordinator.SHARED_STEALTH_NOTIFICATION_ID

        ForegroundNotificationCoordinator.markActive(ForegroundNotificationCoordinator.OWNER_VPN, sharedId)
        ForegroundNotificationCoordinator.markActive(ForegroundNotificationCoordinator.OWNER_ANTI_DPI, sharedId)
        assertTrue(ForegroundNotificationCoordinator.hasOtherOwnerOn(ForegroundNotificationCoordinator.OWNER_ANTI_DPI, sharedId))

        val antiDpiStopFlag = ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_ANTI_DPI)
        assertEquals(Service.STOP_FOREGROUND_DETACH, antiDpiStopFlag)
        assertFalse(ForegroundNotificationCoordinator.hasOtherOwnerOn(ForegroundNotificationCoordinator.OWNER_VPN, sharedId))

        val vpnStopFlag = ForegroundNotificationCoordinator.release(ForegroundNotificationCoordinator.OWNER_VPN)
        assertEquals(Service.STOP_FOREGROUND_REMOVE, vpnStopFlag)
    }

    @Test
    fun defaultNonStealthPresentationKeepsSplateVpnBranding() {
        val defaultSpec = VpnNotificationController.resolvePresentation(
            rawTitle = "Подключено: FI-1",
            showServer = true,
            stealth = false,
            disguise = AppDisguise.DEFAULT,
            isRussian = true
        )
        assertEquals("Подключено: FI-1", defaultSpec.title)
        assertEquals("SplateVPN", defaultSpec.substName)
        assertEquals(R.drawable.ic_qs_vpn, defaultSpec.smallIconRes)
        assertFalse(defaultSpec.stealth)
        assertFalse(defaultSpec.disguised)
    }
}
