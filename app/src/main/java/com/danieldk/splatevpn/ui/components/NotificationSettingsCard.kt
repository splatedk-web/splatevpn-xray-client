package com.danieldk.splatevpn.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.NotificationPreferences
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.*

@Composable
internal fun NotificationSettingsCard(viewModel: MainViewModel) {
    val preferences by viewModel.notificationPreferences.collectAsState()
    val regionalPromptDismissed by viewModel.regionalAppBypassPromptDismissed.collectAsState()
    val context = LocalContext.current
    NotificationSettingsContent(
        p = preferences,
        onChange = viewModel::setNotificationPreferences,
        onSystemSettings = { openNotificationSettings(context) },
        regionalAppsPrompt = !regionalPromptDismissed,
        onRegionalAppsPromptChange = viewModel::setRegionalAppBypassPromptEnabled
    )
}

@Composable
internal fun NotificationSettingsContent(
    p: NotificationPreferences,
    onChange: (NotificationPreferences) -> Unit,
    onSystemSettings: () -> Unit,
    regionalAppsPrompt: Boolean? = null,
    onRegionalAppsPromptChange: ((Boolean) -> Unit)? = null
) {
    val r = LocalAppResources.current
    val colors = LocalAppThemeColors.current
    val common = LocalAppStrings.current

    val activeAlertsCount = listOf(p.connectionIssues, p.dnsIssues, p.accessIssues, p.deviceIssues).count { it }

    Column(
        Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 20, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SplateCardHeader(
            icon = Icons.Default.Notifications,
            title = r.getString(R.string.notice_title),
            subtitle = common.localized(
                "Нажмите на элементы ниже, чтобы настроить шторку и сигналы",
                "Tap tiles below to customize the shade preview and alerts"
            )
        )

        // 1. Live Interactive Android Notification Shade Preview
        LiveNotificationPreview(p = p)

        // Interactive status-bar pills directly controlling the live preview
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = r.getString(R.string.notice_status),
                color = colors.textSecondary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Public,
                    label = common.localized("Сервер", "Server"),
                    selected = p.showServer && !p.stealthNotification,
                    enabled = !p.stealthNotification,
                    accentColor = colors.accentCyan,
                    tag = "notification:server",
                    modifier = Modifier.weight(1f)
                ) { onChange(p.copy(showServer = !p.showServer)) }
                InteractiveOptionTile(
                    icon = Icons.Default.Speed,
                    label = common.localized("Скорость", "Speed"),
                    selected = p.showSpeed && !p.stealthNotification,
                    enabled = !p.stealthNotification,
                    accentColor = colors.accentEmerald,
                    tag = "notification:speed",
                    modifier = Modifier.weight(1f)
                ) { onChange(p.copy(showSpeed = !p.showSpeed)) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Timer,
                    label = common.localized("Время", "Duration"),
                    selected = p.showDuration && !p.stealthNotification,
                    enabled = !p.stealthNotification,
                    accentColor = colors.accentViolet,
                    tag = "notification:duration",
                    modifier = Modifier.weight(1f)
                ) { onChange(p.copy(showDuration = !p.showDuration)) }
                InteractiveOptionTile(
                    icon = Icons.Default.VisibilityOff,
                    label = common.localized("Скрытный", "Stealth"),
                    selected = p.stealthNotification,
                    enabled = true,
                    accentColor = colors.accentAmber,
                    tag = "notification:stealth",
                    modifier = Modifier.weight(1f)
                ) { onChange(p.copy(stealthNotification = !p.stealthNotification)) }
            }
            Text(
                text = r.getString(R.string.notice_required),
                color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall
            )
        }

        HorizontalDivider(color = colors.borderSubtle)

        // 2. Smart Alert Categories (Master switch + interactive 2x2 grid)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = r.getString(R.string.notice_health),
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (p.healthAlerts) {
                        Text(
                            text = "$activeAlertsCount/4",
                            color = colors.accentCyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.accentCyan.copy(alpha = 0.14f))
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
                Text(
                    text = r.getString(R.string.notice_banner_hint),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SplateSwitch(
                checked = p.healthAlerts,
                onCheckedChange = { onChange(p.copy(healthAlerts = it)) },
                modifier = Modifier.testTag("notification:health")
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Wifi,
                    label = r.getString(R.string.notice_connection),
                    selected = p.connectionIssues,
                    enabled = p.healthAlerts,
                    accentColor = colors.accentCyan,
                    tag = "notification:connection",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onChange(p.copy(connectionIssues = !p.connectionIssues)) }
                InteractiveOptionTile(
                    icon = Icons.Default.Dns,
                    label = r.getString(R.string.notice_dns),
                    selected = p.dnsIssues,
                    enabled = p.healthAlerts,
                    accentColor = colors.accentViolet,
                    tag = "notification:dns",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onChange(p.copy(dnsIssues = !p.dnsIssues)) }
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Shield,
                    label = r.getString(R.string.notice_access),
                    selected = p.accessIssues,
                    enabled = p.healthAlerts,
                    accentColor = colors.accentEmerald,
                    tag = "notification:access",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onChange(p.copy(accessIssues = !p.accessIssues)) }
                InteractiveOptionTile(
                    icon = Icons.Default.PhoneAndroid,
                    label = r.getString(R.string.notice_device),
                    selected = p.deviceIssues,
                    enabled = p.healthAlerts,
                    accentColor = colors.accentAmber,
                    tag = "notification:device",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onChange(p.copy(deviceIssues = !p.deviceIssues)) }
            }
        }

        if (regionalAppsPrompt != null && onRegionalAppsPromptChange != null) {
            InteractiveOptionTile(
                icon = Icons.Default.Apps,
                label = common.localized(
                    "Напоминать об исключении местных приложений",
                    "Remind to exclude local apps"
                ),
                selected = regionalAppsPrompt,
                enabled = true,
                accentColor = colors.accentCyan,
                tag = "notification:regional_apps",
                modifier = Modifier.fillMaxWidth()
            ) { onRegionalAppsPromptChange(!regionalAppsPrompt) }
        }

        SplateOutlinedButton(
            onClick = onSystemSettings,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("notificationSystemSettings")
        ) {
            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(r.getString(R.string.notice_android), fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun LiveNotificationPreview(p: NotificationPreferences) {
    val colors = LocalAppThemeColors.current
    val common = LocalAppStrings.current
    val stealth = p.stealthNotification
    val accent by animateColorAsState(
        targetValue = if (stealth) colors.textSecondary else colors.accentConnected,
        animationSpec = tween(220),
        label = "notifPreviewAccent"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceElevated.copy(alpha = 0.82f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (stealth) Icons.Default.Sync else Icons.Default.Shield,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (stealth) common.localized("Системная служба", "System service") else "Splate VPN",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "• ${common.localized("сейчас", "now")}",
                        color = colors.textTertiary,
                        fontSize = 10.sp
                    )
                }
                AnimatedContent(targetState = stealth, label = "notifTitleAnim") { isStealth ->
                    val title = if (isStealth) {
                        common.localized("Синхронизация активна", "Sync active")
                    } else if (p.showServer) {
                        common.localized("Подключено · 🇩🇪 Германия", "Connected · 🇩🇪 Germany")
                    } else {
                        common.localized("VPN подключён", "VPN connected")
                    }
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = common.localized("ПРЕВЬЮ", "LIVE"),
                color = accent,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(accent.copy(alpha = 0.14f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        if (!stealth) {
            val details = buildList {
                if (p.showSpeed) add("↓ 42.8 MB/s  ↑ 11.4 MB/s")
                if (p.showDuration) add("⏱ 00:14:32")
            }
            Text(
                text = if (details.isNotEmpty()) details.joinToString("  ·  ")
                else common.localized("Защищённое соединение активно", "Protected connection active"),
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Text(
                text = common.localized(
                    "Фоновая служба работает (без упоминания VPN)",
                    "Background service running (VPN hidden)"
                ),
                color = colors.textSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun InteractiveOptionTile(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    accentColor: Color,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val bg by animateColorAsState(
        targetValue = if (selected && enabled) accentColor.copy(alpha = 0.16f)
        else colors.surfaceElevated.copy(alpha = 0.55f),
        animationSpec = tween(180),
        label = "tileBg"
    )
    val border by animateColorAsState(
        targetValue = if (selected && enabled) accentColor.copy(alpha = 0.85f)
        else colors.borderSubtle,
        animationSpec = tween(180),
        label = "tileBorder"
    )

    Row(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(13.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(13.dp))
            .clickable(enabled = enabled, role = Role.Switch, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected && enabled) accentColor else colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            color = if (selected && enabled) colors.textPrimary else colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected && enabled) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(if (selected && enabled) accentColor else colors.borderSubtle.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center
        ) {
            if (selected && enabled) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}
