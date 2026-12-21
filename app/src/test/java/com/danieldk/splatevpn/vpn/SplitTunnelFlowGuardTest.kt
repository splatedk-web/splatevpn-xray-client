package com.danieldk.splatevpn.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitTunnelFlowGuardTest {

    @Test
    fun excludeModeBlocksInvalidUidAndExcludedAppBypass() {
        val plan = PerAppRoutingPlan(
            allowed = emptySet(),
            excluded = setOf("com.danieldk.splatevpn", "com.example.rknhardening")
        )

        // Android returns INVALID_UID (-1) for excluded apps bypassing Split Tunneling via
        // Network.bindSocket() or SO_BINDTODEVICE(tun0); non-DNS traffic must stay fail-closed.
        assertFalse(SplitTunnelFlowGuard.isFlowAllowed(-1, emptySet(), 443, plan))
        assertTrue(SplitTunnelFlowGuard.isFlowAllowed(-1, emptySet(), 53, plan))

        // Excluded app with resolved UID stays blocked.
        assertFalse(SplitTunnelFlowGuard.isFlowAllowed(10250, setOf("com.example.rknhardening"), 443, plan))
        // Non-excluded app is allowed.
        assertTrue(SplitTunnelFlowGuard.isFlowAllowed(10251, setOf("org.telegram.messenger"), 443, plan))
    }

    @Test
    fun allowListModeKeepsInvalidUidFailClosedExceptDns() {
        val plan = PerAppRoutingPlan(
            allowed = setOf("org.telegram.messenger"),
            excluded = emptySet()
        )

        assertFalse(SplitTunnelFlowGuard.isFlowAllowed(-1, emptySet(), 443, plan))
        assertTrue(SplitTunnelFlowGuard.isFlowAllowed(-1, emptySet(), 53, plan))
        assertTrue(SplitTunnelFlowGuard.isFlowAllowed(10251, setOf("org.telegram.messenger"), 443, plan))
        assertFalse(SplitTunnelFlowGuard.isFlowAllowed(10252, setOf("com.example.other"), 443, plan))
    }
}
