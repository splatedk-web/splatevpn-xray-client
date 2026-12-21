package com.danieldk.splatevpn.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danieldk.splatevpn.data.AppDisguise
import com.danieldk.splatevpn.data.AppDisguiseManager
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized

@Composable
internal fun StealthSettingsCard(viewModel: MainViewModel) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val notifications by viewModel.notificationPreferences.collectAsState()
    val security by viewModel.securityPreferences.collectAsState()
    val isRussian = strings.localized("ru", "en") == "ru"
    var selected by remember { mutableStateOf(AppDisguiseManager.current(context)) }
    var codeInput by remember(security.stealthCalculatorCode) { mutableStateOf(security.stealthCalculatorCode) }
    var duressInput by remember(security.duressCalculatorCode) { mutableStateOf(security.duressCalculatorCode) }
    var stealthChannelHidden by remember {
        mutableStateOf(AppDisguiseManager.isStealthChannelHiddenInSystem(context))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                stealthChannelHidden = AppDisguiseManager.isStealthChannelHiddenInSystem(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val toast = LocalSplateToast.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SplateCardHeader(
            icon = Icons.Default.Shield,
            title = strings.localized("Маскировка и защита", "App disguise & stealth"),
            subtitle = strings.localized(
                "Смена иконки, скрытое уведомление, биометрия и тревожная кнопка",
                "Icon disguise, hidden notification, biometrics and panic button"
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (option in AppDisguise.entries) {
                val active = option == selected
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (active) colors.accentCyan.copy(alpha = 0.18f)
                            else colors.surfaceElevated.copy(alpha = 0.55f)
                        )
                        .border(
                            width = 1.dp,
                            color = if (active) colors.accentCyan else colors.borderSubtle,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            if (option != selected) {
                                if (viewModel.applyAppDisguise(option)) {
                                    selected = option
                                    context.findActivity()?.let { activity ->
                                        AppDisguiseManager.applyTaskDescription(
                                            activity = activity,
                                            languageSetting = viewModel.appLanguage.value,
                                            disguise = option
                                        )
                                    }
                                    Toast.makeText(
                                        context,
                                        strings.localized(
                                            "Маскировка изменена на «${option.displayTitle(true)}»",
                                            "Disguise changed to ${option.displayTitle(false)}"
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                        .padding(vertical = 10.dp, horizontal = 4.dp)
                        .testTag("stealth_icon:${option.id}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = disguiseIcon(option),
                        contentDescription = null,
                        tint = if (active) colors.accentCyan else colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = option.displayTitle(isRussian),
                        color = if (active) colors.textPrimary else colors.textSecondary,
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }
            }
        }

        HorizontalDivider(color = colors.borderSubtle)

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Скрывать уведомления", "Stealth notifications"),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = strings.localized(
                        "Скрывает иконку и текст уведомлений VPN, Anti-DPI и TGWS, отключает уведомления об обновлениях и диагностике и полностью прячет их на экране блокировки",
                        "Hides VPN, Anti-DPI and TGWS notification details, silences update & diagnostic alerts, and hides them completely on the lock screen"
                    ),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SplateSwitch(
                checked = notifications.stealthNotification,
                onCheckedChange = { enabled ->
                    viewModel.setNotificationPreferences(notifications.copy(stealthNotification = enabled))
                    stealthChannelHidden = AppDisguiseManager.isStealthChannelHiddenInSystem(context)
                },
                modifier = Modifier.testTag("stealth_notification_switch")
            )
        }

        if (notifications.stealthNotification) {
            if (stealthChannelHidden) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentEmerald.copy(alpha = 0.12f))
                        .border(1.dp, colors.accentEmerald.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .clickable {
                            AppDisguiseManager.openStealthChannelSettings(context, viewModel.appLanguage.value)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = colors.accentEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = strings.localized(
                            "Уведомления полностью скрыты системой — в шторке 0 карточек",
                            "Notifications are completely hidden by Android — 0 cards in the shade"
                        ),
                        color = colors.accentEmerald,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentAmber.copy(alpha = 0.11f))
                        .border(1.dp, colors.accentAmber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = colors.accentAmber,
                            modifier = Modifier.size(18.dp).padding(top = 2.dp)
                        )
                        Text(
                            text = strings.localized(
                                "Android сам подставляет имя и иконку SplateVPN к любым видимым фоновым уведомлениям. Чтобы полностью убрать их из шторки (0 уведомлений), отключите системный канал «Фоновая служба» — VPN и Anti-DPI продолжат работать.",
                                "Android always shows SplateVPN's app name and icon on visible foreground notifications. To remove them completely from the shade (0 notifications), disable the \"Background service\" channel in Android settings — VPN and Anti-DPI will keep running."
                            ),
                            color = colors.textSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    SplateButton(
                        onClick = {
                            AppDisguiseManager.openStealthChannelSettings(context, viewModel.appLanguage.value)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = strings.localized(
                                "Отключить канал «Фоновая служба» в Android",
                                "Disable \"Background service\" channel in Android"
                            ),
                            fontSize = 12.5.sp
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.borderSubtle)

        // #26 FLAG_SECURE
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Скрывать в «Недавних» (FLAG_SECURE)", "Hide in Recents (FLAG_SECURE)"),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = strings.localized(
                        "Запрещает скриншоты и скрывает содержимое окна в списке недавних приложений",
                        "Blocks screenshots and blanks the app preview in recent apps"
                    ),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SplateSwitch(
                checked = security.hideFromRecents,
                onCheckedChange = { viewModel.setSecurityPreferences(security.copy(hideFromRecents = it)) },
                modifier = Modifier.testTag("stealth_flag_secure_switch")
            )
        }

        HorizontalDivider(color = colors.borderSubtle)

        // #24 Working Calculator Cover Gate
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Рабочий Калькулятор на входе", "Working Calculator cover screen"),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = strings.localized(
                        "При запуске открывается настоящий калькулятор. Введите секретный код и «=» для входа",
                        "Launches a real calculator. Type your secret code and press '=' to unlock"
                    ),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SplateSwitch(
                checked = security.stealthCalculatorLock,
                onCheckedChange = { viewModel.setSecurityPreferences(security.copy(stealthCalculatorLock = it)) },
                modifier = Modifier.testTag("stealth_calculator_switch")
            )
        }

        if (security.stealthCalculatorLock) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = codeInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(12)
                        codeInput = digits
                        if (digits.isNotEmpty()) {
                            viewModel.setSecurityPreferences(security.copy(stealthCalculatorCode = digits))
                        }
                    },
                    singleLine = true,
                    shape = SplateDialogFieldShape,
                    colors = splateOutlinedTextFieldColors(),
                    label = { Text(strings.localized("Секретный код + «=»", "Secret code + '='")) },
                    modifier = Modifier.weight(1f).testTag("stealth_calculator_code")
                )
                OutlinedTextField(
                    value = duressInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(12)
                        duressInput = digits
                        viewModel.setSecurityPreferences(security.copy(duressCalculatorCode = digits))
                    },
                    singleLine = true,
                    shape = SplateDialogFieldShape,
                    colors = splateOutlinedTextFieldColors(),
                    label = { Text(strings.localized("Ложный код (Duress)", "Duress PIN")) },
                    modifier = Modifier.weight(1f).testTag("stealth_duress_code")
                )
            }
        }

        HorizontalDivider(color = colors.borderSubtle)

        // #31 Biometric / Device PIN Lock + Auto-lock timeout
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.localized("Биометрия / PIN устройства на вход", "Biometric / Device PIN lock"),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = strings.localized(
                        "Запрашивать отпечаток, лицо или PIN-код устройства при открытии",
                        "Require fingerprint, face or device PIN when opening the app"
                    ),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            SplateSwitch(
                checked = security.biometricAppLock,
                onCheckedChange = { viewModel.setSecurityPreferences(security.copy(biometricAppLock = it)) },
                modifier = Modifier.testTag("stealth_biometric_switch")
            )
        }

        if (security.stealthCalculatorLock || security.biometricAppLock) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.localized("Автоблокировка:", "Auto-lock:"),
                    color = colors.textSecondary,
                    fontSize = 11.5.sp
                )
                listOf(0, 1, 5, 15).forEach { mins ->
                    SplateChoiceChip(
                        label = if (mins == 0) strings.localized("Сразу", "Now") else "${mins}m",
                        selected = security.autoLockMinutes == mins,
                        onClick = { viewModel.setSecurityPreferences(security.copy(autoLockMinutes = mins)) }
                    )
                }
            }
        }

        HorizontalDivider(color = colors.borderSubtle)

        // #28 Panic Action (Glass danger button #3)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    cornerRadius = 14,
                    accentBorder = colors.accentCrimson.copy(alpha = 0.65f),
                    tint = colors.accentCrimson.copy(alpha = if (colors.isDark) 0.16f else 0.12f),
                    sampleBackdrop = false
                )
                .tvFocusOutline()
                .clickable {
                    viewModel.triggerPanicAction()
                    toast.show(
                        strings.localized("Туннель разорван, логи и подключения очищены", "Tunnel stopped, logs & connections wiped"),
                        SplateToastType.ERROR
                    )
                }
                .padding(vertical = 12.dp, horizontal = 14.dp)
                .testTag("panic_action_button")
        ) {
            Text(
                text = strings.localized("Тревожная кнопка (стоп всего + очистка логов)", "Panic button (stop all + wipe logs)"),
                color = colors.accentCrimson,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp
            )
        }
    }
}

private fun disguiseIcon(option: AppDisguise): ImageVector = when (option) {
    AppDisguise.DEFAULT -> Icons.Default.Shield
    AppDisguise.CALCULATOR -> Icons.Default.Calculate
    AppDisguise.NOTES -> Icons.Default.Description
    AppDisguise.WEATHER -> Icons.Default.Cloud
    AppDisguise.SYSTEM -> Icons.Default.Tune
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
