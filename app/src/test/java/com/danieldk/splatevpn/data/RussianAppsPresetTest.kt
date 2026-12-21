package com.danieldk.splatevpn.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RussianAppsPresetTest {
    @Test
    fun matchesRussianDboPlatformsAndRegionalBankHeuristics() {
        val russianBanks = listOf(
            "ru.sberbankmobile",
            "ru.ftc.faktura.bbr",
            "ru.faktura.norvik",
            "com.bssys.novicom",
            "ru.isimplelab.ionic.cmrbank",
            "com.bifit.mobile.citizen.kamkom",
            "ru.norvikbank.mobile",
            "ru.kamkombank.client",
            "ru.bbr.dbo",
            "ru.example.dbo.client",
            "ru.nspk.privet"
        )
        russianBanks.forEach { pkg ->
            assertTrue("Expected $pkg to match RUSSIA preset", RussianAppsPreset.isRegionalApp(pkg, RoutingRegion.RUSSIA))
        }
    }

    @Test
    fun doesNotMatchInternationalAppsOrForeignBanks() {
        val foreignApps = listOf(
            "org.telegram.messenger",
            "com.whatsapp",
            "com.bankofamerica.cashpro",
            "com.revolut.revolut",
            "com.chase.sig.android",
            "ru.example.weather"
        )
        foreignApps.forEach { pkg ->
            assertFalse("Did not expect $pkg to match RUSSIA preset", RussianAppsPreset.isRegionalApp(pkg, RoutingRegion.RUSSIA))
        }
    }
}
