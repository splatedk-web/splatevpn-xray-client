package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RegionalAppsBypassNotifierTest {

    @Test
    fun `finds unexcluded apps per region across routing modes`() {
        val installed = listOf(
            "ru.sberbankmobile",
            "ru.gosuslugi.main",
            "com.tencent.mm",
            "com.eg.android.alipaygphone",
            "ir.divar",
            "org.telegram.messenger"
        )

        val allSelection = AppRoutingSelection(mode = AppRoutingMode.ALL)
        assertEquals(
            setOf("ru.sberbankmobile", "ru.gosuslugi.main"),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.RUSSIA, installed, allSelection)
        )
        assertEquals(
            setOf("com.tencent.mm", "com.eg.android.alipaygphone"),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.CHINA, installed, allSelection)
        )
        assertEquals(
            setOf("ir.divar"),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.IRAN, installed, allSelection)
        )
        assertEquals(
            emptySet<String>(),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.INTERNATIONAL, installed, allSelection)
        )

        val partialExclude = AppRoutingSelection(
            mode = AppRoutingMode.EXCLUDE,
            excluded = setOf("ru.sberbankmobile")
        )
        assertEquals(
            setOf("ru.gosuslugi.main"),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.RUSSIA, installed, partialExclude)
        )

        val completeExclude = AppRoutingSelection(
            mode = AppRoutingMode.EXCLUDE,
            excluded = setOf("ru.sberbankmobile", "ru.gosuslugi.main")
        )
        assertEquals(
            emptySet<String>(),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.RUSSIA, installed, completeExclude)
        )

        val safeInclude = AppRoutingSelection(
            mode = AppRoutingMode.INCLUDE,
            included = setOf("org.telegram.messenger")
        )
        assertEquals(
            emptySet<String>(),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.RUSSIA, installed, safeInclude)
        )

        val leakyInclude = AppRoutingSelection(
            mode = AppRoutingMode.INCLUDE,
            included = setOf("org.telegram.messenger", "ru.sberbankmobile")
        )
        assertEquals(
            setOf("ru.sberbankmobile"),
            RegionalAppsBypassNotifier.findUnexcludedRegionalPackages(RoutingRegion.RUSSIA, installed, leakyInclude)
        )
    }

    @Test
    fun `buildSelectionWithRegionalBypass updates mode safely without dropping existing exclusions`() {
        val fromAll = RegionalAppsBypassNotifier.buildSelectionWithRegionalBypass(
            AppRoutingSelection(mode = AppRoutingMode.ALL, excluded = setOf("com.custom.local")),
            setOf("ru.sberbankmobile", "ru.gosuslugi.main")
        )
        assertEquals(AppRoutingMode.EXCLUDE, fromAll.mode)
        assertEquals(setOf("com.custom.local", "ru.sberbankmobile", "ru.gosuslugi.main"), fromAll.excluded)

        val fromIncludeWithForeignApps = RegionalAppsBypassNotifier.buildSelectionWithRegionalBypass(
            AppRoutingSelection(mode = AppRoutingMode.INCLUDE, included = setOf("org.telegram.messenger", "ru.sberbankmobile")),
            setOf("ru.sberbankmobile")
        )
        assertEquals(AppRoutingMode.INCLUDE, fromIncludeWithForeignApps.mode)
        assertEquals(setOf("org.telegram.messenger"), fromIncludeWithForeignApps.included)

        val fromIncludeWithOnlyRegional = RegionalAppsBypassNotifier.buildSelectionWithRegionalBypass(
            AppRoutingSelection(mode = AppRoutingMode.INCLUDE, included = setOf("ru.sberbankmobile")),
            setOf("ru.sberbankmobile")
        )
        assertEquals(AppRoutingMode.EXCLUDE, fromIncludeWithOnlyRegional.mode)
        assertEquals(setOf("ru.sberbankmobile"), fromIncludeWithOnlyRegional.excluded)
    }

    @Test
    fun `notification copy provides localized title body and both action buttons for every region`() {
        val locales = listOf(Locale("ru"), Locale.US, Locale("zh"), Locale("fa"))
        val regions = listOf(RoutingRegion.RUSSIA, RoutingRegion.CHINA, RoutingRegion.IRAN)

        for (locale in locales) {
            for (region in regions) {
                val copy = RegionalAppsBypassNotifier.copyFor(region, 5, locale)
                assertTrue("$locale / $region title blank", copy.title.isNotBlank())
                assertTrue("$locale / $region body missing count", copy.body.contains("5"))
                assertTrue("$locale / $region addAction blank", copy.addAction.isNotBlank())
                assertTrue("$locale / $region neverAction blank", copy.neverAction.isNotBlank())
                assertTrue("$locale / $region addedToast blank", copy.addedToast.isNotBlank())
            }
        }
    }
}
