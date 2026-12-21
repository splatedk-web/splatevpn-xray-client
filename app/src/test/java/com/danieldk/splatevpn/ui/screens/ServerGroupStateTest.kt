package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SubscriptionEntity
import com.danieldk.splatevpn.ui.theme.EnglishAppStrings
import com.danieldk.splatevpn.ui.theme.RussianAppStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerGroupStateTest {
    private fun node(id: String, subId: String) = ServerNode(
        id = id,
        name = "Node $id",
        protocol = "vless",
        address = "example.com",
        port = 443,
        subId = subId
    )

    @Test
    fun folderStatusDistinguishesFilteredEmptyFromTrulyEmptyAndDisabled() {
        assertEquals(
            SubscriptionFolderStatus.DISABLED,
            resolveSubscriptionFolderStatus(isEnabled = false, visibleNodeCount = 0, totalNodeCount = 1131)
        )
        assertEquals(
            SubscriptionFolderStatus.FILTERED_EMPTY,
            resolveSubscriptionFolderStatus(isEnabled = true, visibleNodeCount = 0, totalNodeCount = 1131)
        )
        assertEquals(
            SubscriptionFolderStatus.EMPTY,
            resolveSubscriptionFolderStatus(isEnabled = true, visibleNodeCount = 0, totalNodeCount = 0)
        )
        assertEquals(
            SubscriptionFolderStatus.NONE,
            resolveSubscriptionFolderStatus(isEnabled = true, visibleNodeCount = 10, totalNodeCount = 250)
        )
    }

    @Test
    fun groupNodeCountShowsVisibleAndTotalWhenFiltered() {
        val ru = RussianAppStrings()
        val en = EnglishAppStrings()

        assertEquals("Узлы (1131)", formatGroupNodeCount(1131, 1131, ru))
        assertEquals("Узлы (0/1131)", formatGroupNodeCount(0, 1131, ru))
        assertEquals("Узлы (10/250)", formatGroupNodeCount(10, 250, ru))
        assertEquals("Nodes (0/1131)", formatGroupNodeCount(0, 1131, en))
        assertEquals("Nodes (1131)", formatGroupNodeCount(1131, 1131, en))
    }

    @Test
    fun folderRefreshActionOnlyReplacesPingWhenSubscriptionHasZeroTotalNodes() {
        assertFalse(
            shouldShowFolderRefreshAction(
                hasSubscription = true,
                isEnabled = true,
                totalNodeCount = 1131,
                isPinging = false
            )
        )
        assertTrue(
            shouldShowFolderRefreshAction(
                hasSubscription = true,
                isEnabled = true,
                totalNodeCount = 0,
                isPinging = false
            )
        )
        assertFalse(
            shouldShowFolderRefreshAction(
                hasSubscription = true,
                isEnabled = false,
                totalNodeCount = 0,
                isPinging = false
            )
        )
        assertFalse(
            shouldShowFolderRefreshAction(
                hasSubscription = true,
                isEnabled = true,
                totalNodeCount = 0,
                isPinging = true
            )
        )
    }

    @Test
    fun folderPingTargetsUseUnfilteredEnabledSubscriptionNodesWhenFilteredOut() {
        val n1 = node("n1", "preset_black_vless")
        val n2 = node("n2", "preset_black_vless")
        val p1 = node("p1", "custom")
        val p2 = node("p2", "")
        val bySub = mapOf(
            "preset_black_vless" to listOf(n1, n2),
            "custom" to listOf(p1),
            "" to listOf(p2)
        )

        val filteredEmptySub = ServerGroup(
            id = "preset_black_vless",
            title = "Black VLESS",
            isPreset = true,
            isPersonal = false,
            subId = "preset_black_vless",
            servers = emptyList(),
            totalNodeCount = 2
        )
        assertEquals(
            listOf(n1),
            resolveFolderPingTargets(filteredEmptySub, bySub, disabledNodeIds = setOf("n2"))
        )

        val personalGroup = ServerGroup(
            id = "personal",
            title = "Personal",
            isPreset = false,
            isPersonal = true,
            subId = null,
            servers = listOf(p1),
            totalNodeCount = 2
        )
        assertEquals(
            listOf(p2, p1),
            resolveFolderPingTargets(personalGroup, bySub, disabledNodeIds = emptySet())
        )
    }

    @Test
    fun orderedGroupsKeepFoldersTogetherAndPreserveNodeOrder() {
        val alpha = SubscriptionEntity(id = "a", name = "Alpha", url = "https://example.com/a")
        val beta = SubscriptionEntity(id = "b", name = "Beta", url = "https://example.com/b")
        val servers = listOf(node("a3", "a"), node("b2", "b"), node("a1", "a"), node("b1", "b"), node("p1", ""))
        val subscriptions = listOf(beta, alpha)

        val groups = buildServerGroups(
            servers, subscriptions, subscriptions.associateBy { it.id }, servers.groupBy { it.subId }, EnglishAppStrings()
        )

        assertEquals(listOf("personal", "a", "b"), groups.map { it.id })
        assertEquals(listOf("p1", "a3", "a1", "b2", "b1"), groups.flatMap { group -> group.servers.map { it.id } })
    }

    @Test
    fun subscriptionUpdatedToastUsesConsistentRussianTerminology() {
        assertEquals("Обновлено узлов: 1131", String.format(RussianAppStrings().subUpdatedSuccess, 1131))
    }
}
