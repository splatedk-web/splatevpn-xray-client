package com.danieldk.splatevpn.vpn

import android.app.Service

/**
 * Coordinates foreground-service notification IDs across VPN, Anti-DPI, TGWS, and restoration services
 * so stealth mode collapses multiple concurrent foreground services into a single notification slot
 * without accidentally dismissing it when only one of the services stops.
 */
internal object ForegroundNotificationCoordinator {
    const val SHARED_STEALTH_NOTIFICATION_ID = VpnNotificationController.NOTIFICATION_ID
    const val OWNER_VPN = "vpn"
    const val OWNER_ANTI_DPI = "anti_dpi"
    const val OWNER_TGWS = "tgws"
    const val OWNER_RESTORATION = "restoration"

    private val activeOwners = LinkedHashMap<String, Int>()

    @Synchronized
    fun markActive(owner: String, notificationId: Int) {
        activeOwners[owner] = notificationId
    }

    @Synchronized
    fun release(owner: String): Int {
        val releasedId = activeOwners.remove(owner) ?: return Service.STOP_FOREGROUND_REMOVE
        val stillShared = activeOwners.values.any { it == releasedId }
        return if (stillShared) Service.STOP_FOREGROUND_DETACH else Service.STOP_FOREGROUND_REMOVE
    }

    @Synchronized
    fun hasOtherOwnerOn(owner: String, notificationId: Int): Boolean =
        activeOwners.any { (key, id) -> key != owner && id == notificationId }

    @Synchronized
    fun activeOwnerIds(): Map<String, Int> = activeOwners.toMap()

    @Synchronized
    internal fun resetForTest() {
        activeOwners.clear()
    }
}
