package com.danieldk.splatevpn.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PhonelinkLock
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.SubscriptionDeviceDefaults
import com.danieldk.splatevpn.data.SubscriptionDeviceProfile
import com.danieldk.splatevpn.data.isValidCustomHwid
import com.danieldk.splatevpn.data.isValidDeviceHeaderValue
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors

internal data class SubscriptionDeviceProfileDraft(
    val hwid: String,
    val deviceOs: String,
    val osVersion: String,
    val deviceModel: String
) {
    val hwidError: Boolean
        get() = hwid.trim().isNotEmpty() && !isValidCustomHwid(hwid)
    val deviceOsError: Boolean
        get() = deviceOs.trim().isNotEmpty() && !isValidDeviceHeaderValue(deviceOs)
    val osVersionError: Boolean
        get() = osVersion.trim().isNotEmpty() && !isValidDeviceHeaderValue(osVersion)
    val deviceModelError: Boolean
        get() = deviceModel.trim().isNotEmpty() && !isValidDeviceHeaderValue(deviceModel)
    val isValid: Boolean
        get() = !hwidError && !deviceOsError && !osVersionError && !deviceModelError

    fun hasCustomValues(defaults: SubscriptionDeviceDefaults): Boolean =
        isValid && !toProfile(defaults).isEmpty

    fun toProfile(defaults: SubscriptionDeviceDefaults): SubscriptionDeviceProfile =
        SubscriptionDeviceProfile.fromInputs(
            hwidInput = hwid,
            deviceOsInput = deviceOs,
            osVersionInput = osVersion,
            deviceModelInput = deviceModel,
            defaults = defaults
        )

    override fun toString() =
        "SubscriptionDeviceProfileDraft(hwid=[redacted], deviceOs=$deviceOs, osVersion=$osVersion, deviceModel=$deviceModel)"

    companion object {
        fun from(
            defaults: SubscriptionDeviceDefaults,
            saved: SubscriptionDeviceProfile
        ): SubscriptionDeviceProfileDraft {
            val resolved = saved.resolve(defaults)
            return SubscriptionDeviceProfileDraft(
                hwid = resolved.hwid,
                deviceOs = resolved.deviceOs,
                osVersion = resolved.osVersion,
                deviceModel = resolved.deviceModel
            )
        }
    }
}

internal fun shortHwidPreview(hwid: String): String =
    if (hwid.length > 22) "${hwid.take(12)}…${hwid.takeLast(6)}" else hwid

@Composable
internal fun SubscriptionHwidSetting(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    deviceDefaults: SubscriptionDeviceDefaults? = null,
    deviceDraft: SubscriptionDeviceProfileDraft? = null,
    onDeviceDraftChange: ((SubscriptionDeviceProfileDraft) -> Unit)? = null
) {
    val resources = LocalAppResources.current
    val colors = LocalAppThemeColors.current
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Default.PhonelinkLock, null, tint = colors.accentAmber, modifier = Modifier.size(20.dp))
            Text(
                resources.getString(R.string.subscription_hwid_title),
                Modifier.weight(1f),
                color = colors.textPrimary,
                style = MaterialTheme.typography.bodyMedium
            )
            SplateSwitch(
                checked,
                onCheckedChange,
                enabled = enabled,
                modifier = Modifier.testTag("subscription_hwid_switch")
            )
        }
        Text(
            resources.getString(R.string.subscription_hwid_hint),
            color = colors.textSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        AnimatedVisibility(visible = checked && deviceDefaults != null && deviceDraft != null && onDeviceDraftChange != null) {
            if (deviceDefaults == null || deviceDraft == null || onDeviceDraftChange == null) return@AnimatedVisibility
            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accentAmber,
                unfocusedBorderColor = colors.borderSubtle,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary
            )
            val ltrTextStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
            val isCustomized = deviceDraft.hasCustomValues(deviceDefaults)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .testTag("subscription_hwid_profile_panel")
                    .liquidGlass(
                        cornerRadius = 14,
                        innerSheen = false,
                        accentBorder = colors.accentAmber.copy(alpha = 0.28f),
                        borderAlpha = 0.45f
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = resources.getString(R.string.subscription_hwid_profile_title),
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (isCustomized || !deviceDraft.isValid) {
                        SplateTextButton(
                            onClick = {
                                onDeviceDraftChange(
                                    SubscriptionDeviceProfileDraft.from(deviceDefaults, SubscriptionDeviceProfile())
                                )
                            },
                            enabled = enabled,
                            modifier = Modifier.testTag("subscription_hwid_reset")
                        ) {
                            Text(
                                text = resources.getString(R.string.subscription_hwid_profile_reset),
                                color = colors.accentAmber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = deviceDraft.hwid,
                    onValueChange = { onDeviceDraftChange(deviceDraft.copy(hwid = it)) },
                    label = {
                        Text(
                            resources.getString(R.string.subscription_hwid_field_id),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = ltrTextStyle.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    singleLine = true,
                    enabled = enabled,
                    isError = deviceDraft.hwidError,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subscription_hwid_input"),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SplateIconButton(
                                onClick = {
                                    val copyValue = deviceDraft.hwid.trim().ifEmpty { deviceDefaults.hwid }
                                    clipboardManager.setText(AnnotatedString(copyValue))
                                    Toast.makeText(
                                        context,
                                        resources.getString(R.string.subscription_hwid_copied),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                enabled = enabled,
                                modifier = Modifier
                                    .size(34.dp)
                                    .testTag("subscription_hwid_copy")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = resources.getString(R.string.subscription_hwid_copy),
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            SplateIconButton(
                                onClick = {
                                    onDeviceDraftChange(
                                        deviceDraft.copy(hwid = SubscriptionDeviceProfile.generateRandomHwid())
                                    )
                                },
                                enabled = enabled,
                                modifier = Modifier
                                    .size(34.dp)
                                    .testTag("subscription_hwid_random")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shuffle,
                                    contentDescription = resources.getString(R.string.subscription_hwid_randomize),
                                    tint = colors.accentAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    supportingText = {
                        val trimmed = deviceDraft.hwid.trim()
                        val text = when {
                            deviceDraft.hwidError -> resources.getString(R.string.subscription_hwid_invalid_id)
                            trimmed.isEmpty() || trimmed != deviceDefaults.hwid ->
                                resources.getString(R.string.subscription_hwid_original_hint, shortHwidPreview(deviceDefaults.hwid))
                            else -> resources.getString(R.string.subscription_hwid_default_note)
                        }
                        Text(
                            text = text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = if (deviceDraft.hwidError) colors.accentCrimson else colors.textTertiary,
                            fontSize = 11.sp
                        )
                    }
                )

                OutlinedTextField(
                    value = deviceDraft.deviceOs,
                    onValueChange = { onDeviceDraftChange(deviceDraft.copy(deviceOs = it)) },
                    label = {
                        Text(
                            resources.getString(R.string.subscription_hwid_field_os),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = ltrTextStyle,
                    singleLine = true,
                    enabled = enabled,
                    isError = deviceDraft.deviceOsError,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subscription_hwid_os_input"),
                    supportingText = if (deviceDraft.deviceOsError || deviceDraft.deviceOs.trim() != deviceDefaults.deviceOs) {
                        {
                            Text(
                                text = if (deviceDraft.deviceOsError) {
                                    resources.getString(R.string.subscription_hwid_invalid_header)
                                } else {
                                    resources.getString(R.string.subscription_hwid_original_hint, deviceDefaults.deviceOs)
                                },
                                color = if (deviceDraft.deviceOsError) colors.accentCrimson else colors.textTertiary,
                                fontSize = 11.sp
                            )
                        }
                    } else null
                )

                OutlinedTextField(
                    value = deviceDraft.osVersion,
                    onValueChange = { onDeviceDraftChange(deviceDraft.copy(osVersion = it)) },
                    label = {
                        Text(
                            resources.getString(R.string.subscription_hwid_field_os_ver),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = ltrTextStyle,
                    singleLine = true,
                    enabled = enabled,
                    isError = deviceDraft.osVersionError,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subscription_hwid_os_ver_input"),
                    supportingText = if (deviceDraft.osVersionError ||
                        (deviceDefaults.osVersion.isNotEmpty() && deviceDraft.osVersion.trim() != deviceDefaults.osVersion)
                    ) {
                        {
                            Text(
                                text = if (deviceDraft.osVersionError) {
                                    resources.getString(R.string.subscription_hwid_invalid_header)
                                } else {
                                    resources.getString(R.string.subscription_hwid_original_hint, deviceDefaults.osVersion)
                                },
                                color = if (deviceDraft.osVersionError) colors.accentCrimson else colors.textTertiary,
                                fontSize = 11.sp
                            )
                        }
                    } else null
                )

                OutlinedTextField(
                    value = deviceDraft.deviceModel,
                    onValueChange = { onDeviceDraftChange(deviceDraft.copy(deviceModel = it)) },
                    label = {
                        Text(
                            resources.getString(R.string.subscription_hwid_field_model),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    textStyle = ltrTextStyle,
                    singleLine = true,
                    enabled = enabled,
                    isError = deviceDraft.deviceModelError,
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("subscription_hwid_model_input"),
                    supportingText = if (deviceDraft.deviceModelError ||
                        (deviceDefaults.deviceModel.isNotEmpty() && deviceDraft.deviceModel.trim() != deviceDefaults.deviceModel)
                    ) {
                        {
                            Text(
                                text = if (deviceDraft.deviceModelError) {
                                    resources.getString(R.string.subscription_hwid_invalid_header)
                                } else {
                                    resources.getString(R.string.subscription_hwid_original_hint, deviceDefaults.deviceModel)
                                },
                                color = if (deviceDraft.deviceModelError) colors.accentCrimson else colors.textTertiary,
                                fontSize = 11.sp
                            )
                        }
                    } else null
                )
            }
        }
    }
}
