package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.BalancerGoal

internal data class EgressRoute(
    val slot: String, val generation: Long, val targets: List<ServerNode>,
    val selected: ServerNode?, val app: Boolean, val preferred: ServerNode?,
    val goal: BalancerGoal? = null, val candidates: List<ServerNode> = emptyList()
) {
    val tag get() = if (app) "dedicated-server-" + selected?.id else slot
    val fallback get() = selected == null || selected.id != preferred?.id
    fun choose(tracker: MultiEgressFailoverTracker) =
        copy(selected = targets.firstOrNull { !tracker.pending(key(it)) })
    fun retry(tracker: MultiEgressFailoverTracker): ServerNode? =
        targets.takeWhile { it != selected }.firstOrNull { !tracker.isFailedOver(key(it)) }
    fun key(node: ServerNode) = "$generation:$slot:" + com.danieldk.splatevpn.data.QuickServerSelection.profile(node).hashCode()
}
