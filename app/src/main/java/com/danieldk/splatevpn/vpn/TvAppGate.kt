package com.danieldk.splatevpn.vpn

/** A missing event means no change. Short visits to system dialogs do not end a session. */
internal class TvAppGate {
    enum class Action { START, EXIT }
    private var inside = false
    private var leftAt: Long? = null

    fun step(selected: Boolean?, idle: Boolean, now: Long): Action? {
        if (selected == true) {
            leftAt = null
            if (inside) return null
            inside = true
            return if (idle) Action.START else null
        }
        if (selected == false && inside && leftAt == null) leftAt = now
        val exit = leftAt ?: return null
        if (now - exit < 15000) return null
        inside = false
        leftAt = null
        return Action.EXIT
    }
}
