package com.danieldk.splatevpn.data

data class SecurityPreferences(
    val hideFromRecents: Boolean = false,
    val stealthCalculatorLock: Boolean = false,
    val stealthCalculatorCode: String = "1337",
    val duressCalculatorCode: String = "",
    val biometricAppLock: Boolean = false,
    val autoLockMinutes: Int = 0
) {
    fun validated(): SecurityPreferences {
        val cleanSecret = stealthCalculatorCode.filter { it.isDigit() }.take(12).ifEmpty { "1337" }
        val cleanDuress = duressCalculatorCode.filter { it.isDigit() }.take(12)
            .takeIf { it.isNotEmpty() && it != cleanSecret }.orEmpty()
        return copy(
            stealthCalculatorCode = cleanSecret,
            duressCalculatorCode = cleanDuress,
            autoLockMinutes = autoLockMinutes.coerceIn(0, 60)
        )
    }

    companion object {
        const val KEY_HIDE_RECENTS = "security_hide_recents"
        const val KEY_CALC_LOCK = "security_calc_lock"
        const val KEY_CALC_CODE = "security_calc_code"
        const val KEY_DURESS_CODE = "security_duress_code"
        const val KEY_BIOMETRIC_LOCK = "security_biometric_lock"
        const val KEY_AUTO_LOCK_MINUTES = "security_auto_lock_minutes"
    }
}
