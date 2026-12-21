package com.danieldk.splatevpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Android rejects other applications at the non-exported activity alias. */
internal object InternalActivityEntry {
    private const val PREFS_NAME = "splate_internal_tokens"
    private const val KEY_SHORTCUT_TOKEN = "shortcut_token"
    private const val KEY_TV_CHANNEL_TOKEN = "tv_channel_token"
    const val EXTRA_SHORTCUT_TOKEN = "com.danieldk.splatevpn.EXTRA_SHORTCUT_TOKEN"
    const val EXTRA_TV_CHANNEL_TOKEN = "com.danieldk.splatevpn.EXTRA_TV_CHANNEL_TOKEN"

    private fun name(context: Context) = "${context.packageName}.InternalMainActivity"
    fun intent(context: Context) = Intent().setComponent(ComponentName(context, name(context)))
    fun isInternal(context: Context, intent: Intent) = intent.component == ComponentName(context, name(context))

    fun shortcutToken(context: Context): String = getOrCreateToken(context, KEY_SHORTCUT_TOKEN)
    fun tvChannelToken(context: Context): String = getOrCreateToken(context, KEY_TV_CHANNEL_TOKEN)

    fun isValidShortcutIntent(context: Context, intent: Intent): Boolean =
        isInternal(context, intent) || verifyToken(
            expected = readToken(context, KEY_SHORTCUT_TOKEN),
            provided = intent.getStringExtra(EXTRA_SHORTCUT_TOKEN)
        )

    fun isValidTvChannelIntent(context: Context, intent: Intent): Boolean =
        isInternal(context, intent) || verifyToken(
            expected = readToken(context, KEY_TV_CHANNEL_TOKEN),
            provided = intent.getStringExtra(EXTRA_TV_CHANNEL_TOKEN)
        )

    fun publishDynamicShortcuts(context: Context) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        if (com.danieldk.splatevpn.data.AppDisguiseManager.current(context).isDisguised) {
            runCatching { manager.removeAllDynamicShortcuts() }
            return
        }
        val token = shortcutToken(context)
        val icon = Icon.createWithResource(context, R.drawable.ic_qs_vpn)
        fun shortcutIntent(actionValue: String) = Intent(context, MainActivity::class.java).apply {
            action = "com.danieldk.splatevpn.ACTION_SHORTCUT"
            putExtra("SHORTCUT_ACTION", actionValue)
            putExtra(EXTRA_SHORTCUT_TOKEN, token)
        }
        val shortcuts = listOf(
            ShortcutInfo.Builder(context, "shortcut_toggle_vpn")
                .setShortLabel(context.getString(R.string.shortcut_toggle_vpn_short))
                .setLongLabel(context.getString(R.string.shortcut_toggle_vpn_long))
                .setIcon(icon)
                .setIntent(shortcutIntent("toggle_vpn"))
                .build(),
            ShortcutInfo.Builder(context, "shortcut_toggle_tgws")
                .setShortLabel(context.getString(R.string.shortcut_toggle_tgws_short))
                .setLongLabel(context.getString(R.string.shortcut_toggle_tgws_long))
                .setIcon(icon)
                .setIntent(shortcutIntent("toggle_tgws"))
                .build(),
            ShortcutInfo.Builder(context, "shortcut_scan_qr")
                .setShortLabel(context.getString(R.string.shortcut_scan_qr_short))
                .setLongLabel(context.getString(R.string.shortcut_scan_qr_long))
                .setIcon(icon)
                .setIntent(shortcutIntent("scan_qr"))
                .build(),
            ShortcutInfo.Builder(context, "shortcut_panic")
                .setShortLabel(context.getString(R.string.shortcut_panic_short))
                .setLongLabel(context.getString(R.string.shortcut_panic_long))
                .setIcon(icon)
                .setIntent(shortcutIntent("panic"))
                .build()
        )
        runCatching { manager.dynamicShortcuts = shortcuts }
    }

    internal fun verifyToken(expected: String?, provided: String?): Boolean {
        if (expected.isNullOrBlank() || provided.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8)
        )
    }

    private fun readToken(context: Context, key: String): String? =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, null)

    @Synchronized
    private fun getOrCreateToken(context: Context, key: String): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        prefs.edit().putString(key, token).apply()
        return token
    }
}
