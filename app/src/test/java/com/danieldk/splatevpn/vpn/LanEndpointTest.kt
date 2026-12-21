package com.danieldk.splatevpn.vpn

import org.junit.Assert.*
import org.junit.Test

class LanEndpointTest {
    @Test fun windowsHttpsUsesHttpPortRatherThanSocksPort() {
        val endpoint = LanEndpoint("test", "Test", "192.0.2.1")
        assertEquals("http=192.0.2.1:10809;https=192.0.2.1:10809", endpoint.windowsHttpProxyString)
        assertEquals(endpoint.windowsHttpProxyString, endpoint.windowsDualProxyString)
    }

    @Test fun customEndpointPortsAreRetained() {
        val endpoint = LanEndpoint("test", "Test", "192.0.2.2", httpPort = 18080, socksPort = 11080)
        assertEquals("http=192.0.2.2:18080;https=192.0.2.2:18080", endpoint.windowsHttpProxyString)
        assertEquals("192.0.2.2:11080", endpoint.socksProxyString)
    }

    @Test fun swlanAndNonClientWlanHotspotAreDetectedAndPrioritizedBeforeRouterWifi() {
        val endpoints = LanShareManager.classifyLanEndpoints(
            candidates = listOf(
                "wlan0" to "192.168.0.105",
                "wlan1" to "10.123.45.1",
                "swlan0" to "192.168.215.1",
                "rmnet_data0" to "10.55.12.3"
            ),
            clientWifiInterfaces = setOf("wlan0")
        )
        assertEquals(3, endpoints.size)
        assertTrue(endpoints.none { it.interfaceName == "rmnet_data0" })
        val swlan = endpoints.first { it.interfaceName == "swlan0" }
        val wlan1 = endpoints.first { it.interfaceName == "wlan1" }
        val wlan0 = endpoints.first { it.interfaceName == "wlan0" }
        assertTrue(swlan.isHotspot)
        assertTrue(wlan1.isHotspot)
        assertFalse(wlan0.isHotspot)
        assertTrue(endpoints.indexOf(swlan) < endpoints.indexOf(wlan0))
        assertTrue(endpoints.indexOf(wlan1) < endpoints.indexOf(wlan0))
        assertTrue(LanShareManager.selectEndpoint(endpoints, "")!!.isHotspot)
        assertEquals("192.168.0.105", LanShareManager.selectEndpoint(endpoints, "wlan0")?.ipAddress)
    }

    @Test fun wlan0GatewayIsHotspotOnlyWhenClientWifiIsOff() {
        val hotspotOnly = LanShareManager.classifyLanEndpoints(
            candidates = listOf("wlan0" to "10.42.0.1"),
            clientWifiInterfaces = emptySet()
        )
        assertTrue(hotspotOnly.single().isHotspot)

        val routerClient = LanShareManager.classifyLanEndpoints(
            candidates = listOf("wlan0" to "10.0.0.15"),
            clientWifiInterfaces = emptySet()
        )
        assertFalse(routerClient.single().isHotspot)

        val explicitWifiClient = LanShareManager.classifyLanEndpoints(
            candidates = listOf("wlan0" to "10.42.0.1"),
            clientWifiInterfaces = setOf("wlan0")
        )
        assertFalse(explicitWifiClient.single().isHotspot)
    }

    @Test fun hotspotPrioritizedOverUsbAndWifiEvenWithHigherIpPrefix() {
        val endpoints = LanShareManager.classifyLanEndpoints(
            candidates = listOf(
                "wlan0" to "10.0.0.5",
                "rndis0" to "192.168.42.129",
                "ap0" to "192.168.180.1"
            ),
            clientWifiInterfaces = setOf("wlan0")
        )
        assertEquals(listOf("ap0", "rndis0", "wlan0"), endpoints.map { it.interfaceName })
    }
}
