package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.ui.components.CalculatorEngine
import org.junit.Assert.*
import org.junit.Test

class WaveOneFeaturesTest {

    private fun node(id: String, addr: String, ping: Long = 40L, subId: String = "custom") = ServerNode(
        id = id,
        name = id,
        protocol = "vless",
        address = addr,
        port = 443,
        uuid = "11111111-1111-1111-1111-111111111111",
        network = "tcp",
        security = "reality",
        sni = "example.com",
        ping = ping,
        subId = subId
    )

    @Test
    fun securityPreferencesSanitizesCalculatorSecretCode() {
        assertEquals("9876", SecurityPreferences(stealthCalculatorCode = "98a7b6!").validated().stealthCalculatorCode)
        assertEquals("1337", SecurityPreferences(stealthCalculatorCode = "abc").validated().stealthCalculatorCode)
        assertEquals("123456789012", SecurityPreferences(stealthCalculatorCode = "123456789012345").validated().stealthCalculatorCode)
    }

    @Test
    fun calculatorEnginePerformsRealArithmeticAndHandlesDivByZero() {
        assertEquals("46", CalculatorEngine.evaluate("12", "+", "34"))
        assertEquals("56", CalculatorEngine.evaluate("7", "×", "8"))
        assertEquals("2.5", CalculatorEngine.evaluate("5", "÷", "2"))
        assertEquals("Error", CalculatorEngine.evaluate("10", "÷", "0"))
    }

    @Test
    fun serverCleanupDeduplicatesWithFavoriteAndSelectionPriority() {
        val dupSlow = node("n1", "de.example.com", ping = 120L)
        val dupFast = node("n2", "de.example.com", ping = 35L)
        val dupFav = node("n3", "de.example.com", ping = 90L)
        val all = listOf(dupSlow, dupFast, dupFav)

        // Favorite wins over faster non-favorite duplicate
        val dups = ServerCleanupEngine.findDuplicateIds(all, selectedId = null, favoriteIds = setOf("n3"))
        assertEquals(setOf("n1", "n2"), dups.toSet())

        // Selected wins over favorite duplicate
        val dupsWithSelected = ServerCleanupEngine.findDuplicateIds(all, selectedId = "n1", favoriteIds = setOf("n3"))
        assertEquals(setOf("n2", "n3"), dupsWithSelected.toSet())

    }

    @Test
    fun telegramPostParserExtractsCleanUniqueProxyLinks() {
        val post = """
            🔥 Новые ключи на сегодня!
            1) `vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality#DE`,
            2) (быстрый) hy2://pass@fi.example.com:443#FI.
            Дубль: `vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality#DE`
            Подпишись на @channel!
        """.trimIndent()

        val links = ServerCleanupEngine.extractProxyLinksFromPost(post)
        assertEquals(
            listOf(
                "vless://11111111-1111-1111-1111-111111111111@de.example.com:443?security=reality#DE",
                "hy2://pass@fi.example.com:443#FI"
            ),
            links
        )
    }

    @Test
    fun themeShareCodecRoundTripsAndExcludesLocalWallpaper() {
        val preset = SharedThemePreset(
            themeKey = "snow_leopard",
            glassTransparency = 0.65f,
            glassBlurEnabled = true,
            customization = UiCustomizationPreferences(
                accentPreset = AccentPreset.VIOLET,
                amoledPureBlack = true,
                wallpaperPath = "/data/user/0/secret.jpg",
                connectButtonStyle = ConnectButtonStyle.RADAR,
                homeLayout = HomeLayoutPreferences(
                    showSessionTimer = false, showSpeedCard = true,
                    showBalancerGoal = false, showBalancerMetric = false, showBalancerCountry = false
                ),
                widget = WidgetCustomPreferences(opacity = 0.75f, showPing = false, useAccentBorder = true)
            )
        )

        val link = ThemeShareCodec.encode(preset)
        assertTrue(link.startsWith(ThemeShareCodec.SCHEME))
        assertFalse(link.contains("secret.jpg"))

        val decoded = ThemeShareCodec.decode("Вот моя тема: $link круто!", existingWallpaperPath = "/local/keep.jpg")
        assertNotNull(decoded)
        assertEquals("snow_leopard", decoded!!.themeKey)
        assertEquals(0.65f, decoded.glassTransparency, 0.001f)
        assertEquals(AccentPreset.VIOLET, decoded.customization.accentPreset)
        assertEquals(ConnectButtonStyle.RADAR, decoded.customization.connectButtonStyle)
        assertFalse(decoded.customization.homeLayout.showSessionTimer)
        assertFalse(decoded.customization.homeLayout.showBalancerGoal)
        assertFalse(decoded.customization.homeLayout.showBalancerMetric)
        assertFalse(decoded.customization.homeLayout.showBalancerCountry)
        assertEquals("/local/keep.jpg", decoded.customization.wallpaperPath)
        assertEquals(0.75f, decoded.customization.widget.opacity, 0.001f)
        assertTrue(decoded.customization.widget.useAccentBorder)

        val oldPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("""{"v":1}""".toByteArray())
        val oldLayout = requireNotNull(ThemeShareCodec.decode(ThemeShareCodec.SCHEME + oldPayload)).customization.homeLayout
        assertTrue(oldLayout.showBalancerGoal)
        assertTrue(oldLayout.showBalancerMetric)
        assertTrue(oldLayout.showBalancerCountry)
        assertNull(ThemeShareCodec.decode("not a theme link"))
    }

    @Test
    fun customAccentPreservesExactHexAndHarmonizesSecondaryAndGlass() {
        val customArgb = 0xFF2EC4B6.toInt()
        val customPrefs = UiCustomizationPreferences(
            accentPreset = AccentPreset.CUSTOM,
            customAccentArgb = customArgb
        )
        val encoded = ThemeShareCodec.encode(
            SharedThemePreset(
                themeKey = "winter_auto",
                glassTransparency = 0.5f,
                glassBlurEnabled = true,
                customization = customPrefs
            )
        )
        val decoded = ThemeShareCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(AccentPreset.CUSTOM, decoded!!.customization.accentPreset)
        assertEquals(customArgb, decoded.customization.customAccentArgb)

        val base = com.danieldk.splatevpn.ui.theme.DarkThemeColors
        val customized = com.danieldk.splatevpn.ui.theme.applyUiCustomization(base, customPrefs)
        assertEquals(androidx.compose.ui.graphics.Color(customArgb), customized.accentCyan)
        assertNotEquals(customized.accentCyan, customized.accentSecondary)
        assertNotEquals(base.glassBorderLight, customized.glassBorderLight)
        assertNotEquals(base.glassSpecular, customized.glassSpecular)
    }
}
