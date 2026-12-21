package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.SubscriptionUserAgent
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors

internal fun formatSubscriptionAgentDisplay(agent: SubscriptionUserAgent): String {
    val header = agent.header ?: return agent.label
    return if (header.equals(agent.label, ignoreCase = true)) agent.label else "${agent.label} ($header)"
}

@Composable
internal fun SubscriptionUserAgentSetting(
    agent: SubscriptionUserAgent,
    onSelect: (SubscriptionUserAgent) -> Unit,
    enabled: Boolean,
    deviceBound: Boolean = false,
    resolvedAutoAgent: SubscriptionUserAgent? = null
) {
    val r = LocalAppResources.current
    val colors = LocalAppThemeColors.current
    var open by remember { mutableStateOf(false) }
    fun label(value: SubscriptionUserAgent) =
        if (value == SubscriptionUserAgent.AUTO) r.getString(R.string.subscription_agent_auto) else value.label
    val autoOrder = remember(deviceBound) { SubscriptionUserAgent.autoFallbackOrder(deviceBound) }
    val defaultAuto = autoOrder.first()
    val statusText = when {
        agent != SubscriptionUserAgent.AUTO ->
            r.getString(R.string.subscription_agent_header_preview, agent.header ?: agent.label)
        resolvedAutoAgent != null && (!deviceBound || resolvedAutoAgent == defaultAuto) ->
            r.getString(R.string.subscription_agent_auto_resolved, formatSubscriptionAgentDisplay(resolvedAutoAgent))
        autoOrder.size > 1 -> r.getString(
            R.string.subscription_agent_auto_default_fallback,
            formatSubscriptionAgentDisplay(defaultAuto),
            autoOrder.drop(1).joinToString(", ") { it.label }
        )
        else -> r.getString(
            R.string.subscription_agent_auto_default,
            formatSubscriptionAgentDisplay(defaultAuto)
        )
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box {
            SplateTextButton(
                onClick = { open = true },
                enabled = enabled,
                modifier = Modifier.testTag("subscription_user_agent")
            ) {
                Text(r.getString(R.string.subscription_agent_title, label(agent)))
            }
            SplateDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                SubscriptionUserAgent.entries.forEach { option ->
                    SplateDropdownMenuItem(text = { Text(label(option)) }, onClick = {
                        open = false
                        onSelect(option)
                    })
                }
            }
        }
        Text(
            text = statusText,
            color = colors.accentCyan,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("subscription_user_agent_resolved")
        )
        Text(
            text = r.getString(R.string.subscription_agent_hint),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
