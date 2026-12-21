package com.danieldk.splatevpn.vpn

/** Escalating self-healing action derived from consecutive HTTPS health probe failures. */
internal enum class TorRecoveryAction {
    NONE,
    /** Level 1: Exit relay may be slow or blocking; rotate circuits via NEWNYM without blaming the bridge. */
    ROTATE_CIRCUIT,
    /** Level 2: Hot-swap bridge pool via ControlPort SETCONF without restarting libtor.so. */
    HOT_ROTATE_BRIDGE,
    /** Level 3: Full tunnel failure — restart Tor and rotate transport. */
    RESTART_TUNNEL
}

/** Consecutive traffic failures belong to one physical network, never to a handover. */
internal class TorTrafficHealthCounter<N : Any> {
    private var network: N? = null
    private var failures = 0
    fun reset() { network = null; failures = 0 }

    fun record(before: N?, after: N?, healthy: Boolean): Boolean {
        if (before == null || before != after) { reset(); return false }
        if (before != network) { network = before; failures = 0 }
        failures = if (healthy) 0 else failures + 1
        return failures >= 3
    }

    /**
     * Escalating decision that separates Exit-node issues from Bridge/ORCONN failures:
     * - 1st failure with healthy ORCONN -> NONE (allow fresh/slow circuits to settle).
     * - 2nd failure with healthy ORCONN -> ROTATE_CIRCUIT (NEWNYM), do not blame the bridge.
     * - 3rd failure with healthy ORCONN -> HOT_ROTATE_BRIDGE (SETCONF).
     * - 4th+ failure (or 2nd failure with dead ORCONN) -> RESTART_TUNNEL.
     */
    fun evaluateEscalation(before: N?, after: N?, healthy: Boolean, orConnHealthy: Boolean): TorRecoveryAction {
        if (before == null || before != after) {
            reset()
            return TorRecoveryAction.NONE
        }
        if (before != network) {
            network = before
            failures = 0
        }
        if (healthy) {
            failures = 0
            return TorRecoveryAction.NONE
        }
        failures++
        return when {
            failures == 1 -> TorRecoveryAction.NONE
            failures == 2 && orConnHealthy -> TorRecoveryAction.ROTATE_CIRCUIT
            failures == 3 && orConnHealthy -> TorRecoveryAction.HOT_ROTATE_BRIDGE
            failures >= 2 && !orConnHealthy -> TorRecoveryAction.RESTART_TUNNEL
            failures >= 4 -> TorRecoveryAction.RESTART_TUNNEL
            else -> TorRecoveryAction.NONE
        }
    }
}

