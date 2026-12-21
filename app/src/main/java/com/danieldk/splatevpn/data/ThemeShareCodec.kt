package com.danieldk.splatevpn.data

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Base64

data class SharedThemePreset(
    val themeKey: String,
    val glassTransparency: Float,
    val glassBlurEnabled: Boolean,
    val customization: UiCustomizationPreferences
)

/**
 * Encodes and decodes shareable `splate-theme://...` links (#23).
 * Local wallpaper paths are intentionally excluded for privacy and portability.
 */
object ThemeShareCodec {
    const val SCHEME = "splate-theme://"
    private const val MAX_PAYLOAD_LEN = 4096

    fun encode(preset: SharedThemePreset): String {
        val c = preset.customization.validated()
        val obj = JsonObject().apply {
            addProperty("v", 1)
            addProperty("t", preset.themeKey.take(32))
            addProperty("gt", preset.glassTransparency.coerceIn(0f, 1f))
            addProperty("gb", preset.glassBlurEnabled)
            addProperty("ac", c.accentPreset.id)
            if (c.customAccentArgb != null) {
                addProperty("ca", UiCustomizationPreferences.formatCustomAccentHex(c.customAccentArgb))
            }
            addProperty("am", c.amoledPureBlack)
            addProperty("bt", c.connectButtonStyle.id)
            addProperty("ht", c.homeLayout.showSessionTimer)
            addProperty("hs", c.homeLayout.showSpeedCard)
            addProperty("he", c.homeLayout.showEgressLocation)
            addProperty("hst", c.homeLayout.showSpeedtest)
            addProperty("hq", c.homeLayout.showQuickServers)
            addProperty("hb", c.homeLayout.showServiceBadges)
            addProperty("hg", c.homeLayout.showBalancerGoal)
            addProperty("hm", c.homeLayout.showBalancerMetric)
            addProperty("hc", c.homeLayout.showBalancerCountry)
            addProperty("wo", c.widget.opacity)
            addProperty("wp", c.widget.showPing)
            addProperty("ws", c.widget.showSpeed)
            addProperty("wn", c.widget.showServerName)
            addProperty("wb", c.widget.useAccentBorder)
        }
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(obj.toString().toByteArray(Charsets.UTF_8))
        return SCHEME + encoded
    }

    fun decode(raw: String, existingWallpaperPath: String = ""): SharedThemePreset? {
        val trimmed = raw.trim()
        val idx = trimmed.indexOf(SCHEME, ignoreCase = true)
        if (idx < 0) return null
        val token = trimmed.substring(idx + SCHEME.length)
            .takeWhile { !it.isWhitespace() }
            .takeIf { it.isNotEmpty() && it.length <= MAX_PAYLOAD_LEN } ?: return null
        return runCatching {
            val json = String(Base64.getUrlDecoder().decode(token), Charsets.UTF_8)
            val obj = JsonParser.parseString(json).asJsonObject
            fun str(k: String, d: String) = obj.get(k)?.takeIf { it.isJsonPrimitive }?.asString ?: d
            fun bool(k: String, d: Boolean) = obj.get(k)?.takeIf { it.isJsonPrimitive }?.asBoolean ?: d
            fun flt(k: String, d: Float) = obj.get(k)?.takeIf { it.isJsonPrimitive }?.asFloat ?: d

            SharedThemePreset(
                themeKey = str("t", "dark").take(32).ifBlank { "dark" },
                glassTransparency = flt("gt", 0f).coerceIn(0f, 1f),
                glassBlurEnabled = bool("gb", true),
                customization = UiCustomizationPreferences(
                    accentPreset = AccentPreset.fromId(str("ac", AccentPreset.THEME_DEFAULT.id)),
                    customAccentArgb = str("ca", "").trim().removePrefix("#").takeIf { it.isNotEmpty() }?.toLongOrNull(16)?.toInt(),
                    amoledPureBlack = bool("am", false),
                    wallpaperPath = existingWallpaperPath,
                    connectButtonStyle = ConnectButtonStyle.fromId(str("bt", ConnectButtonStyle.CLASSIC.id)),
                    homeLayout = HomeLayoutPreferences(
                        showSessionTimer = bool("ht", true),
                        showSpeedCard = bool("hs", true),
                        showEgressLocation = bool("he", true),
                        showSpeedtest = bool("hst", true),
                        showQuickServers = bool("hq", true),
                        showServiceBadges = bool("hb", true),
                        showBalancerGoal = bool("hg", true),
                        showBalancerMetric = bool("hm", true),
                        showBalancerCountry = bool("hc", true)
                    ),
                    widget = WidgetCustomPreferences(
                        opacity = flt("wo", 0.92f),
                        showPing = bool("wp", true),
                        showSpeed = bool("ws", true),
                        showServerName = bool("wn", true),
                        useAccentBorder = bool("wb", false)
                    )
                ).validated()
            )
        }.getOrNull()
    }
}
