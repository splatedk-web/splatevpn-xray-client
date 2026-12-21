package com.danieldk.splatevpn.ui.components

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized

/**
 * Native Biometric / Device Credential lock screen (#31, #9) wrapped in LiquidAmbientBackground
 * and a centered Liquid-Glass card matching the rest of SplateVPN.
 */
@Composable
fun BiometricAppLockGate(
    onUnlocked: () -> Unit
) {
    val context = LocalContext.current
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    var errorText by remember { mutableStateOf<String?>(null) }

    fun triggerPrompt() {
        errorText = null
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (keyguard?.isDeviceSecure != true) {
            onUnlocked()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val builder = BiometricPrompt.Builder(context)
                .setTitle(strings.localized("Вход в SplateVPN", "Unlock SplateVPN"))
                .setSubtitle(strings.localized("Подтвердите отпечаток, лицо или PIN устройства", "Authenticate with biometrics or device PIN"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL
                )
            } else {
                @Suppress("DEPRECATION")
                builder.setDeviceCredentialAllowed(true)
            }
            val prompt = builder.build()
            val cancel = CancellationSignal()
            runCatching {
                prompt.authenticate(
                    cancel,
                    ContextCompat.getMainExecutor(context),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onUnlocked()
                        }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            errorText = errString?.toString()
                        }
                        override fun onAuthenticationFailed() {
                            errorText = strings.localized("Попробуйте ещё раз", "Try again")
                        }
                    }
                )
            }.onFailure { err ->
                errorText = err.localizedMessage ?: strings.localized("Биометрия недоступна", "Biometrics unavailable")
            }
        } else {
            onUnlocked()
        }
    }

    LaunchedEffect(Unit) { triggerPrompt() }

    LiquidAmbientBackground(isConnected = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .liquidGlass(
                        cornerRadius = 24,
                        accentBorder = colors.accentCyan.copy(alpha = 0.45f),
                        elevated = true,
                        innerSheen = true
                    )
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(colors.accentCyan.copy(alpha = if (colors.isDark) 0.16f else 0.12f))
                        .border(1.dp, colors.accentCyan.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = colors.accentCyan,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Text(
                    text = strings.localized("SplateVPN защищён", "SplateVPN is locked"),
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = errorText ?: strings.localized(
                        "Подтвердите личность для доступа к серверам и настройкам",
                        "Verify your identity to access servers and settings"
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (errorText != null) colors.accentCrimson else colors.textSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                SplateButton(
                    onClick = { triggerPrompt() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Fingerprint, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.localized("Разблокировать", "Unlock"), fontSize = 14.sp)
                }
            }
        }
    }
}

/**
 * Clean decoy/empty screen shown when the user enters the Duress PIN in Calculator Gate (#32).
 */
@Composable
fun StealthDecoyScreen() {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    LiquidAmbientBackground(isConnected = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .liquidGlass(cornerRadius = 24, elevated = true)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Default.Shield, null, tint = colors.textSecondary, modifier = Modifier.size(36.dp))
                Text(
                    text = "SplateVPN",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = strings.localized(
                        "Нет активных серверов и подписок.\nДобавьте конфигурацию для начала работы.",
                        "No active servers or subscriptions.\nAdd a configuration to get started."
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
