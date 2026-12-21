package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SubscriptionEntity
import com.danieldk.splatevpn.ui.theme.AppStrings

internal fun buildServerGroups(
    servers: List<ServerNode>,
    subscriptions: List<SubscriptionEntity>,
    subscriptionsById: Map<String, SubscriptionEntity>,
    unfilteredServersBySubId: Map<String, List<ServerNode>>,
    strings: AppStrings
): List<ServerGroup> {
    val byGroup = servers.groupBy { server ->
        if (server.subId.isBlank() || server.subId == "custom" || server.subId == "builtin") "personal" else server.subId
    }.toMutableMap()
    for (subscription in subscriptions) byGroup.putIfAbsent(subscription.id, emptyList())
    val personalTotal = unfilteredPersonalServers(unfilteredServersBySubId).size
    return byGroup.map { (id, nodes) ->
        val isPersonal = id == "personal"
        val isPreset = id in SplateConstants.PRESET_SUB_IDS
        val total = if (isPersonal) personalTotal else unfilteredServersBySubId[id]?.size ?: 0
        val title = if (isPersonal) strings.uiPersonalServers
        else subscriptionsById[id]?.let { subscriptionDisplayName(it.id, it.name, strings) }
            ?: if (isPreset) strings.subscriptionBuiltIn else strings.subscriptionsLabel
        ServerGroup(id, title, isPreset, isPersonal, id.takeUnless { isPersonal }, nodes, maxOf(nodes.size, total))
    }.sortedWith(
        compareBy<ServerGroup>(
            { !it.isPersonal && subscriptionsById[it.subId]?.enabled == false },
            { it.id != SplateConstants.PRESET_SUB_SPONSOR_ID },
            { if (it.isPersonal) 0 else if (!it.isPreset) 1 else 2 }
        ).thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
    )
}

internal enum class SubscriptionFolderStatus {
    NONE,
    DISABLED,
    FILTERED_EMPTY,
    EMPTY
}

internal fun resolveSubscriptionFolderStatus(
    isEnabled: Boolean,
    visibleNodeCount: Int,
    totalNodeCount: Int
): SubscriptionFolderStatus = when {
    !isEnabled -> SubscriptionFolderStatus.DISABLED
    visibleNodeCount > 0 -> SubscriptionFolderStatus.NONE
    totalNodeCount > 0 -> SubscriptionFolderStatus.FILTERED_EMPTY
    else -> SubscriptionFolderStatus.EMPTY
}

internal fun formatGroupNodeCount(
    visibleNodeCount: Int,
    totalNodeCount: Int,
    strings: AppStrings
): String = if (totalNodeCount > visibleNodeCount) {
    "${strings.subscriptionNodesLabel} ($visibleNodeCount/$totalNodeCount)"
} else {
    String.format(strings.subscriptionNodes, visibleNodeCount)
}

internal fun shouldShowFolderRefreshAction(
    hasSubscription: Boolean,
    isEnabled: Boolean,
    totalNodeCount: Int,
    isPinging: Boolean
): Boolean = hasSubscription && isEnabled && totalNodeCount == 0 && !isPinging

internal fun resolveFolderPingTargets(
    group: ServerGroup,
    unfilteredServersBySubId: Map<String, List<ServerNode>>,
    disabledNodeIds: Set<String>
): List<ServerNode> {
    val source = when {
        group.subId != null -> unfilteredServersBySubId[group.subId] ?: group.servers
        group.isPersonal -> unfilteredPersonalServers(unfilteredServersBySubId).ifEmpty { group.servers }
        else -> group.servers
    }
    return source.filter { it.id !in disabledNodeIds }
}

internal fun unfilteredPersonalServers(
    unfilteredServersBySubId: Map<String, List<ServerNode>>
): List<ServerNode> {
    if (unfilteredServersBySubId.isEmpty()) return emptyList()
    val result = ArrayList<ServerNode>()
    unfilteredServersBySubId[""]?.let(result::addAll)
    unfilteredServersBySubId["custom"]?.let(result::addAll)
    unfilteredServersBySubId["builtin"]?.let(result::addAll)
    return result
}
