package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class PhysicalNetworkSelectionTest {
    private val mobile = PhysicalNetworkCandidate("mobile", true, true, true, true, false)
    private val wifi = PhysicalNetworkCandidate("wifi", true, true, true, false, true)

    @Test fun onlyDelayOptionalWifiPromotion() {
        val ready = wifi.copy(validated = true)
        assertTrue(shouldSettleWifi(mobile, ready))
        assertFalse(shouldSettleWifi(mobile.copy(blocked = true), ready))
        assertFalse(shouldSettleWifi(mobile.copy(validated = false), ready))
        assertFalse(shouldSettleWifi(null, ready))
        assertFalse(shouldSettleWifi(ready, mobile))
    }
    @Test fun captiveSecondaryWifiDoesNotWarnWhileMobileWorks() {
        val portal = wifi.copy(captivePortal = true)
        assertFalse(shouldReportPortal(portal, listOf(portal, mobile)))
        assertTrue(shouldReportPortal(portal, listOf(portal, mobile.copy(suspended = true))))
    }
    @Test fun captiveWifiCannotDisplaceValidatedMobile() {
        assertEquals("mobile", selectPhysicalNetwork(listOf(wifi, mobile), "wifi"))
    }
    @Test fun auxiliaryVpnAndBlockedNetworksAreNeverFallbacks() {
        assertNull(selectPhysicalNetwork(listOf(wifi.copy(internet = false), mobile.copy(unrestricted = false),
            mobile.copy(notVpn = false), mobile.copy(blocked = true)), "mobile"))
    }
    @Test fun unvalidatedInternetStillWorksWhenAndroidValidationIsBlocked() {
        assertEquals("wifi", selectPhysicalNetwork(listOf(wifi), null))
    }
    @Test fun unavailableMobileIsPickedOnlyAfterItCanCarryTraffic() {
        val standby = mobile.copy(validated = false, suspended = true)
        assertNull(selectPhysicalNetwork(listOf(standby, wifi.copy(captivePortal = true)), "wifi"))
        assertEquals("mobile", selectPhysicalNetwork(listOf(standby.copy(suspended = false)), "wifi"))
    }
    @Test fun sameQualityNetworkDoesNotCauseRepeatedHandovers() {
        assertEquals("mobile", selectPhysicalNetwork(listOf(mobile.copy(network = "mobile2"), mobile), "mobile"))
        assertEquals("wifi", selectPhysicalNetwork(listOf(wifi.copy(validated = true), mobile), "mobile"))
        assertEquals("wifi", selectPhysicalNetwork(listOf(wifi.copy(validated = true)), "mobile"))
        assertNull(selectPhysicalNetwork(emptyList(), "mobile"))
    }

    @Test fun handoverCancelsOldSearchAndReleasesItsResources() = runBlocking {
        withTimeout(5_000L) {
            val network = MutableStateFlow("wifi")
            val started = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val oldSearch = async {
                network.whileCurrentNetwork("wifi") {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        finished.complete(Unit)
                    }
                }
            }
            started.await()
            network.value = "mobile"
            assertNull(oldSearch.await())
            assertTrue(finished.isCompleted)
            assertEquals("server", network.whileCurrentNetwork("mobile") { "server" })
        }
    }

    @Test fun doesNotStartWorkOnAnAlreadyReplacedNetwork() = runBlocking {
        val network = MutableStateFlow("mobile")
        assertNull(network.whileCurrentNetwork("wifi") { error("Stale search must not start") })
    }

    @Test fun connectedNonTorHandoverDefersUnderlyingPublishUntilReload() {
        assertEquals(
            UnderlyingNetworkAction.DEFER_UNTIL_RELOAD,
            underlyingNetworkAction(vpnConnected = true, usingTor = false, hasSelectedNetwork = true)
        )
        assertEquals(
            UnderlyingNetworkAction.APPLY_IMMEDIATELY,
            underlyingNetworkAction(vpnConnected = true, usingTor = false, hasSelectedNetwork = false)
        )
        assertEquals(
            UnderlyingNetworkAction.APPLY_IMMEDIATELY,
            underlyingNetworkAction(vpnConnected = true, usingTor = true, hasSelectedNetwork = true)
        )
        assertEquals(
            UnderlyingNetworkAction.APPLY_IMMEDIATELY,
            underlyingNetworkAction(vpnConnected = false, usingTor = false, hasSelectedNetwork = true)
        )
    }

    @Test fun networkLostDebounceCoversTypicalCellularAttachDelay() {
        assertTrue(NETWORK_LOST_DEBOUNCE_MS >= 3_000L)
    }

    @Test fun tunAddressSlotAlternatesDistinctAddressesWithoutDnsCollision() {
        val slot0 = tunAddressPairForSlot(0)
        val slot1 = tunAddressPairForSlot(1)
        assertNotEquals(slot0.ipv4, slot1.ipv4)
        assertNotEquals(slot0.ipv6, slot1.ipv6)
        assertNotEquals("172.19.0.2", slot0.ipv4)
        assertNotEquals("172.19.0.2", slot1.ipv4)
        assertEquals(slot0, tunAddressPairForSlot(2))
    }
}
