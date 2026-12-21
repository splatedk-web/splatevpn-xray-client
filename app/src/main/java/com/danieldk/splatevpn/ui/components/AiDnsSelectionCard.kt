package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateTonalButton as FilledTonalButton

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.*
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.aiDnsTools
import com.danieldk.splatevpn.ui.theme.connectionTools
import com.danieldk.splatevpn.ui.theme.localized

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiDnsSelectionCard(
    state: AiDnsSelectionState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    startEnabled: Boolean = true,
    activeChoice: AiDnsChoice? = null,
    onApplyChoice: ((AiDnsChoice) -> Unit)? = null
) {
    val appStrings = LocalAppStrings.current
    val strings = appStrings.aiDnsTools
    val colors = LocalAppThemeColors.current
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().liquidGlass(cornerRadius = 14).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Text(strings.hint, fontSize = 11.sp, lineHeight = 16.sp, color = colors.textSecondary)
        Text(strings.scope, fontSize = 10.sp, lineHeight = 14.sp, color = colors.textSecondary)
        if (state.running) {
            LinearProgressIndicator(progress = { state.completed.toFloat() / state.total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth(), color = colors.accentCyan, trackColor = colors.borderSubtle)
            Text(if (state.phase == AiDnsSelectionPhase.VERIFYING) strings.verifying else strings.checking(state.completed, state.total),
                fontSize = 11.sp, color = colors.textPrimary)
            state.current?.let { choice ->
                Text("${SmartDnsProviders.forAi(choice.providerKey).label} · ${strings.fragment(choice.tlsFragment)}", fontSize = 11.sp, color = colors.textSecondary)
            }
        } else {
            val message = when (state.phase) {
                AiDnsSelectionPhase.APPLIED -> state.winner?.let {
                    strings.applied(
                        SmartDnsProviders.forAi(it.choice.providerKey).label,
                        it.accessible,
                        it.targets.size.coerceAtLeast(1)
                    ) + " · " + strings.fragment(it.choice.tlsFragment)
                }
                AiDnsSelectionPhase.NO_MATCH -> strings.noMatch
                AiDnsSelectionPhase.CANCELLED -> strings.cancelled
                AiDnsSelectionPhase.ERROR -> strings.error(state.error)
                else -> null
            }
            message?.let { Text(it, fontSize = 11.sp, lineHeight = 16.sp, color = colors.textPrimary) }
        }
        if (!startEnabled && !state.running) Text(appStrings.connectionTools.vpnRequired,
            color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        FilledTonalButton(onClick = if (state.running) onStop else onStart, enabled = state.running || startEnabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
            Text(if (state.running) strings.stop else strings.start, fontSize = 12.sp)
        }
        if (state.results.isNotEmpty()) {
            TextButton(onClick = { expanded = !expanded }) { Text(strings.details(state.results.size), fontSize = 11.sp) }
            if (expanded) state.results.sortedWith(aiDnsRanking).forEach { result ->
                val isWinner = state.winner?.choice == result.choice
                val isActive = activeChoice == result.choice
                val latencyLabel = result.medianMs.takeIf { it in 1L..59_999L }?.let { " · ${it}ms" }.orEmpty()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(
                            cornerRadius = 12,
                            innerSheen = isWinner || isActive,
                            accentBorder = if (isActive || isWinner) colors.accentEmerald.copy(alpha = 0.55f) else null,
                            borderAlpha = 0.4f
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "${if (isWinner) "★ " else ""}${SmartDnsProviders.forAi(result.choice.providerKey).label}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isWinner || isActive) colors.accentEmerald else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${strings.fragment(result.choice.tlsFragment)} · ${result.accessible}/${result.targets.size}$latencyLabel",
                                fontSize = 10.sp,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isActive) {
                            Text(
                                text = appStrings.localized("Активен", "Active"),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accentEmerald,
                                modifier = Modifier
                                    .background(colors.accentEmerald.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        } else if (onApplyChoice != null && !state.running) {
                            TextButton(
                                onClick = { onApplyChoice(result.choice) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 30.dp)
                            ) {
                                Text(appStrings.localized("Применить", "Apply"), fontSize = 11.sp)
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        result.targets.forEach { target ->
                            val (symbol, pillColor) = when (target.outcome) {
                                AiDnsOutcome.ACCESSIBLE -> "✓" to colors.accentEmerald
                                AiDnsOutcome.LIMITED -> "~" to colors.accentAmber
                                AiDnsOutcome.GEO_BLOCKED, AiDnsOutcome.FAILED -> "✕" to colors.accentCrimson
                            }
                            val msPart = if (target.outcome == AiDnsOutcome.ACCESSIBLE && target.elapsedMs > 0L) " ${target.elapsedMs}ms" else ""
                            Text(
                                text = "$symbol ${target.service}$msPart",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = pillColor,
                                modifier = Modifier
                                    .background(pillColor.copy(alpha = 0.13f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
