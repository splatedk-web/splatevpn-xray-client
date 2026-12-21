package com.danieldk.splatevpn.ui

import com.danieldk.splatevpn.data.SecurityPreferences

/**
 * ViewModel-scoped session state for Stealth Calculator Lock, Duress Mode, and Biometric Lock.
 * Survives configuration changes (rotation, theme/locale switches) while resetting on cold process start.
 */
internal data class AppLockSession(
    val calculatorUnlocked: Boolean,
    val biometricUnlocked: Boolean,
    val decoyMode: Boolean = false,
    val backgroundedAtMs: Long = 0L
) {
    fun isLocked(prefs: SecurityPreferences): Boolean =
        decoyMode ||
            (prefs.stealthCalculatorLock && !calculatorUnlocked) ||
            (prefs.biometricAppLock && !biometricUnlocked)

    fun onCalculatorUnlocked(): AppLockSession = copy(calculatorUnlocked = true)

    fun onBiometricUnlocked(): AppLockSession = copy(biometricUnlocked = true)

    fun onDuressActivated(): AppLockSession = copy(decoyMode = true, calculatorUnlocked = true)

    fun syncWithPreferences(prefs: SecurityPreferences): AppLockSession = copy(
        calculatorUnlocked = if (!prefs.stealthCalculatorLock) true else calculatorUnlocked,
        biometricUnlocked = if (!prefs.biometricAppLock) true else biometricUnlocked
    )

    fun onAppStopped(
        prefs: SecurityPreferences,
        isChangingConfigurations: Boolean,
        nowMs: Long
    ): AppLockSession {
        if (isChangingConfigurations) return this
        val lockImmediately = prefs.autoLockMinutes == 0
        return copy(
            backgroundedAtMs = nowMs,
            calculatorUnlocked = if (lockImmediately && prefs.stealthCalculatorLock) false else calculatorUnlocked,
            biometricUnlocked = if (lockImmediately && prefs.biometricAppLock) false else biometricUnlocked
        )
    }

    fun onAppStarted(prefs: SecurityPreferences, nowMs: Long): AppLockSession {
        if (backgroundedAtMs <= 0L) return this
        val shouldLock = prefs.autoLockMinutes > 0 &&
            (nowMs - backgroundedAtMs) >= prefs.autoLockMinutes * 60_000L
        return copy(
            backgroundedAtMs = 0L,
            calculatorUnlocked = if (shouldLock && prefs.stealthCalculatorLock) false else calculatorUnlocked,
            biometricUnlocked = if (shouldLock && prefs.biometricAppLock) false else biometricUnlocked
        )
    }

    companion object {
        fun initial(prefs: SecurityPreferences): AppLockSession = AppLockSession(
            calculatorUnlocked = !prefs.stealthCalculatorLock,
            biometricUnlocked = !prefs.biometricAppLock
        )
    }
}
