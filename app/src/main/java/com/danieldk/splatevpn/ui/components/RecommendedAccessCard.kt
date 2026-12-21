package com.danieldk.splatevpn.ui.components

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.ui.theme.*

internal data class RecommendedAccessState(val notifications: Boolean, val batteryExempt: Boolean, val backgroundRestricted: Boolean)
internal fun readRecommendedAccess(context: Context) = RecommendedAccessState(
    NotificationManagerCompat.from(context).areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
    context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true,
    Build.VERSION.SDK_INT >= 28 && context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
)
internal fun openNotificationSettings(context: Context) {
    openAccessSettings(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
}
private fun openAccessSettings(context: Context, intent: Intent) {
    try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: Exception) {
        try { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { Toast.makeText(context, context.getString(R.string.recommended_open_failed), Toast.LENGTH_LONG).show() }
    }
}

@Composable
internal fun RecommendedAccessCard() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(readRecommendedAccess(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { state = readRecommendedAccess(context) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) state = readRecommendedAccess(context) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    RecommendedAccessContent(state,
        onNotifications = {
            if (Build.VERSION.SDK_INT >= 33 && !asked && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                asked = true; request.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else openNotificationSettings(context)
        },
        onBattery = { openAccessSettings(context, if (state.batteryExempt) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) },
        onBackground = { openAccessSettings(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) },
        onVpn = { openAccessSettings(context, Intent(Settings.ACTION_VPN_SETTINGS)) })
}

@Composable
internal fun RecommendedAccessContent(
    state: RecommendedAccessState,
    onNotifications: () -> Unit,
    onBattery: () -> Unit,
    onBackground: () -> Unit,
    onVpn: () -> Unit
) {
    val r = LocalAppResources.current
    val colors = LocalAppThemeColors.current
    val common = LocalAppStrings.current
    val completedCount = listOf(state.notifications, state.batteryExempt).count { it }
    val allReady = completedCount == 2 && !state.backgroundRestricted
    val badgeColor = when {
        state.backgroundRestricted -> colors.accentAmber
        allReady -> colors.accentEmerald
        else -> colors.accentCyan
    }

    Column(
        Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 20, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.weight(1f)) {
                SplateCardHeader(
                    icon = Icons.Default.VerifiedUser,
                    title = r.getString(R.string.recommended_title),
                    subtitle = r.getString(R.string.recommended_optional)
                )
            }
            Text(
                text = if (allReady) common.localized("Готово", "Ready") else "$completedCount/2",
                color = badgeColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.14f))
                    .border(1.dp, badgeColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        AccessActionCard(
            tag = "notifications",
            icon = Icons.Default.Notifications,
            accentColor = colors.accentCyan,
            title = r.getString(R.string.recommended_notifications),
            hint = r.getString(if (state.notifications) R.string.recommended_enabled else R.string.recommended_notifications_hint),
            granted = state.notifications,
            warning = false,
            onClick = onNotifications
        )
        AccessActionCard(
            tag = "battery",
            icon = Icons.Default.BatteryChargingFull,
            accentColor = colors.accentEmerald,
            title = r.getString(R.string.recommended_battery),
            hint = r.getString(if (state.batteryExempt) R.string.recommended_battery_enabled else R.string.recommended_battery_hint),
            granted = state.batteryExempt,
            warning = false,
            onClick = onBattery
        )
        AccessActionCard(
            tag = "background",
            icon = Icons.Default.Autorenew,
            accentColor = colors.accentAmber,
            title = r.getString(R.string.recommended_background),
            hint = r.getString(if (state.backgroundRestricted) R.string.recommended_background_restricted else R.string.recommended_background_hint),
            granted = false,
            warning = state.backgroundRestricted,
            onClick = onBackground
        )
        AccessActionCard(
            tag = "vpn",
            icon = Icons.Default.VpnKey,
            accentColor = colors.accentViolet,
            title = r.getString(R.string.recommended_vpn),
            hint = r.getString(R.string.recommended_vpn_hint),
            granted = false,
            warning = false,
            onClick = onVpn
        )
    }
}

@Composable
private fun AccessActionCard(
    tag: String,
    icon: ImageVector,
    accentColor: Color,
    title: String,
    hint: String,
    granted: Boolean,
    warning: Boolean,
    onClick: () -> Unit
) {
    val colors = LocalAppThemeColors.current
    val r = LocalAppResources.current
    val common = LocalAppStrings.current
    val effectiveAccent = when {
        granted -> colors.accentEmerald
        warning -> colors.accentAmber
        else -> accentColor
    }
    val cardBg = when {
        granted -> colors.accentEmerald.copy(alpha = 0.09f)
        warning -> colors.accentAmber.copy(alpha = 0.11f)
        else -> colors.surfaceElevated.copy(alpha = 0.58f)
    }
    val cardBorder = when {
        granted -> colors.accentEmerald.copy(alpha = 0.45f)
        warning -> colors.accentAmber.copy(alpha = 0.55f)
        else -> colors.borderSubtle
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cardBg)
            .border(1.dp, cardBorder, RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp)
            .testTag("recommended:$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(effectiveAccent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (warning) Icons.Default.WarningAmber else icon,
                contentDescription = null,
                tint = effectiveAccent,
                modifier = Modifier.size(19.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = colors.textPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = hint,
                color = if (granted) colors.accentEmerald else if (warning) colors.accentAmber else colors.textSecondary,
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 16.sp
            )
        }

        if (granted) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.accentEmerald),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = r.getString(R.string.recommended_manage),
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(effectiveAccent.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (warning) common.localized("Исправить", "Fix")
                    else common.localized("Открыть", "Open"),
                    color = effectiveAccent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = r.getString(R.string.recommended_open),
                    tint = effectiveAccent,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}
