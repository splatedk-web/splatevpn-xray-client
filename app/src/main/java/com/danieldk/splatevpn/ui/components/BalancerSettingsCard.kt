package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.SplateOutlinedButton as OutlinedButton

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.BalancerMode
import com.danieldk.splatevpn.data.BalancerPreferences
import com.danieldk.splatevpn.ui.theme.*

@Composable
internal fun BalancerSettingsCard(value: BalancerPreferences, autoSelectEnabled: Boolean, onChange: (BalancerPreferences) -> Unit, embedded: Boolean = false) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current.connectionTools
    var expanded by remember { mutableStateOf(false) }
    val modes = listOf(
        Triple(BalancerMode.BALANCED, strings.balanced, strings.balancedHint),
        Triple(BalancerMode.FAILOVER, strings.failover, strings.failoverHint),
        Triple(BalancerMode.INITIAL_ONLY, strings.initial, strings.initialHint)
    )
    val frame = if (embedded) Modifier else Modifier.liquidGlass(cornerRadius = 20).padding(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .then(frame)
            .testTag("balancerSettings")
            .then(if (LocalUiPerformanceSettings.current.animationsEnabled) Modifier.animateContentSize() else Modifier)
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .testTag("balancerExpand")
                .tactileClickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accentCyan.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Tune, null, tint = colors.accentCyan, modifier = Modifier.size(21.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(strings.balancerSettings, color = colors.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(modes.first { it.first == value.mode }.second, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = colors.textSecondary)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                BalancerQuickControls(value = value, onChange = onChange)
                val resources = LocalAppResources.current
                InteractiveOptionTile(
                    icon = Icons.Default.Layers,
                    label = resources.getString(com.danieldk.splatevpn.R.string.balancer_warm_standby),
                    selected = value.warmStandby,
                    accentColor = colors.accentCyan,
                    tag = "balancerWarmStandby",
                    modifier = Modifier.fillMaxWidth()
                ) { onChange(value.copy(warmStandby = !value.warmStandby)) }
                if (value.metric == com.danieldk.splatevpn.data.BalancerMetric.DOWNLOAD) {
                    BalancerChipOption(
                        title = resources.getString(com.danieldk.splatevpn.R.string.balancer_speed_budget),
                        value = value.speedBudgetMiB,
                        options = listOf(16, 64, 128, 256),
                        label = { resources.getString(com.danieldk.splatevpn.R.string.balancer_speed_budget_value, it) }
                    ) { onChange(value.copy(speedBudgetMiB = it)) }
                }
                if (!autoSelectEnabled) {
                    Text(
                        text = strings.disabledHint,
                        color = colors.accentAmber,
                        fontSize = 11.5.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.accentAmber.copy(alpha = 0.10f))
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
                Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.forEach { (mode, title, hint) ->
                        val icon = when (mode) {
                            BalancerMode.BALANCED -> Icons.Default.AutoAwesome
                            BalancerMode.FAILOVER -> Icons.Default.Shield
                            BalancerMode.INITIAL_ONLY -> Icons.Default.Bolt
                        }
                        val accent = when (mode) {
                            BalancerMode.BALANCED -> colors.accentCyan
                            BalancerMode.FAILOVER -> colors.accentEmerald
                            BalancerMode.INITIAL_ONLY -> colors.accentViolet
                        }
                        BalancerModeTile(
                            icon = icon,
                            title = title,
                            hint = hint,
                            selected = value.mode == mode,
                            accent = accent,
                            tag = "balancerMode:$mode"
                        ) { onChange(value.copy(mode = mode)) }
                    }
                }
                HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.5f))
                if (value.monitorsConnection) {
                    BalancerChipOption(strings.healthInterval, value.healthIntervalSeconds, listOf(2, 5, 10, 15, 30), strings::seconds) {
                        onChange(value.copy(healthIntervalSeconds = it))
                    }
                    BalancerChipOption(strings.failureCount, value.failureConfirmations, listOf(2, 3, 4, 5), Int::toString) {
                        onChange(value.copy(failureConfirmations = it))
                    }
                }
                if (value.optimizesConnection) {
                    BalancerChipOption(strings.optimizationInterval, value.optimizationMinutes, listOf(5, 15, 30, 60), strings::minutes) {
                        onChange(value.copy(optimizationMinutes = it))
                    }
                    BalancerChipOption(strings.cooldown, value.cooldownSeconds, listOf(60, 180, 600, 1800), { strings.minutes(it / 60) }) {
                        onChange(value.copy(cooldownSeconds = it))
                    }
                    BalancerChipOption(strings.improvement, value.improvementPercent, listOf(30, 40, 50, 80), { "$it%" }) {
                        onChange(value.copy(improvementPercent = it))
                    }
                }
                OutlinedButton(
                    onClick = { onChange(BalancerPreferences()) },
                    modifier = Modifier.fillMaxWidth().tvFocusOutline()
                ) {
                    Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.reset, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun BalancerModeTile(
    icon: ImageVector,
    title: String,
    hint: String,
    selected: Boolean,
    accent: Color,
    tag: String,
    onSelect: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.13f) else colors.surfaceElevated.copy(alpha = 0.55f),
        animationSpec = tween(180),
        label = "balancerModeBg"
    )
    val border by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.8f) else colors.borderSubtle,
        animationSpec = tween(180),
        label = "balancerModeBorder"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .tvFocusOutline()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) accent.copy(alpha = 0.18f) else colors.surface.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = if (selected) accent else colors.textSecondary, modifier = Modifier.size(17.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(hint, color = colors.textSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (selected) accent else colors.borderSubtle.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(13.dp))
        }
    }
}

@Composable
private fun BalancerChipOption(
    title: String,
    value: Int,
    options: List<Int>,
    label: (Int) -> String,
    onSelect: (Int) -> Unit
) {
    val colors = LocalAppThemeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = colors.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { option ->
                val active = option == value
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) colors.accentCyan.copy(alpha = 0.18f) else colors.surfaceElevated.copy(alpha = 0.55f))
                        .border(1.dp, if (active) colors.accentCyan else colors.borderSubtle, RoundedCornerShape(10.dp))
                        .clickable { onSelect(option) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label(option),
                        color = if (active) colors.textPrimary else colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}
