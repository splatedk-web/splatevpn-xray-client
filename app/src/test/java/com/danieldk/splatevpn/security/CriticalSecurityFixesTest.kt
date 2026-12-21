package com.danieldk.splatevpn.security

import com.danieldk.splatevpn.InternalActivityEntry
import com.danieldk.splatevpn.data.SecurityPreferences
import com.danieldk.splatevpn.ui.AppLockSession
import com.danieldk.splatevpn.vpn.LanRemoteControlServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CriticalSecurityFixesTest {

    @Test
    fun webRemoteHtmlDoesNotUseUnsafeInnerHtmlOrInlineServerClick() {
        val html = LanRemoteControlServer.buildWebRemoteHtml()
        assertFalse("Web remote HTML must not assign innerHTML for server list", html.contains("innerHTML"))
        assertFalse("Web remote HTML must not interpolate server id into onclick", html.contains("onclick=\"sel("))
        assertTrue(html.contains("createElement('div')"))
        assertTrue(html.contains("textContent"))
        assertTrue(html.contains("addEventListener('click'"))
    }

    @Test
    fun internalIntentTokenVerificationRejectsMissingAndMismatchedTokens() {
        assertTrue(InternalActivityEntry.verifyToken("secret-token-123", "secret-token-123"))
        assertFalse(InternalActivityEntry.verifyToken("secret-token-123", "secret-token-124"))
        assertFalse(InternalActivityEntry.verifyToken("secret-token-123", null))
        assertFalse(InternalActivityEntry.verifyToken("secret-token-123", ""))
        assertFalse(InternalActivityEntry.verifyToken("secret-token-123", "   "))
        assertFalse(InternalActivityEntry.verifyToken(null, "secret-token-123"))
        assertFalse(InternalActivityEntry.verifyToken("", "secret-token-123"))
    }

    @Test
    fun appLockSessionSurvivesConfigurationChangeWithoutRelockingOrDroppingDuress() {
        val prefs = SecurityPreferences(
            stealthCalculatorLock = true,
            biometricAppLock = true,
            autoLockMinutes = 0
        )
        var session = AppLockSession.initial(prefs)
        assertTrue(session.isLocked(prefs))

        session = session.onCalculatorUnlocked().onBiometricUnlocked()
        assertFalse(session.isLocked(prefs))

        // Configuration change (rotation) must not re-lock even with autoLockMinutes == 0.
        session = session.onAppStopped(prefs, isChangingConfigurations = true, nowMs = 1_000L)
        assertFalse(session.isLocked(prefs))

        // Real backgrounding with autoLockMinutes == 0 locks immediately.
        session = session.onAppStopped(prefs, isChangingConfigurations = false, nowMs = 2_000L)
        assertTrue(session.isLocked(prefs))

        // Duress mode stays active across configuration changes.
        session = session.onDuressActivated()
        assertTrue(session.decoyMode)
        assertTrue(session.isLocked(prefs))
        session = session.onAppStopped(prefs, isChangingConfigurations = true, nowMs = 3_000L)
        assertTrue(session.decoyMode)
        assertTrue(session.isLocked(prefs))
    }

    @Test
    fun appLockSessionHonorsAutoLockTimeout() {
        val prefs = SecurityPreferences(
            stealthCalculatorLock = true,
            biometricAppLock = false,
            autoLockMinutes = 5
        )
        var session = AppLockSession.initial(prefs).onCalculatorUnlocked()
        assertFalse(session.isLocked(prefs))

        session = session.onAppStopped(prefs, isChangingConfigurations = false, nowMs = 10_000L)
        assertFalse(session.isLocked(prefs))

        // Returning after 2 minutes should stay unlocked.
        session = session.onAppStarted(prefs, nowMs = 10_000L + 120_000L)
        assertFalse(session.isLocked(prefs))

        // Returning after 5 minutes should re-lock.
        session = session.onAppStopped(prefs, isChangingConfigurations = false, nowMs = 200_000L)
        session = session.onAppStarted(prefs, nowMs = 200_000L + 300_000L)
        assertTrue(session.isLocked(prefs))
    }
}
