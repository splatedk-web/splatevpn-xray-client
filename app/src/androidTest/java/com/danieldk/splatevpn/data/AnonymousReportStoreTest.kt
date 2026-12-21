package com.danieldk.splatevpn.data

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AnonymousReportStoreTest {
    @Test fun collectionRequiresConsentIsBoundedAndDisablingErasesReports() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "anonymous-test-${UUID.randomUUID()}"
        val directory = File(app.cacheDir, name).apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
        }
        val store = AnonymousReportStore(context)
        try {
            assertFalse(store.enabled.value)
            store.write(AnonymousErrorReports.create("1.0", "QR", IllegalStateException()))
            assertTrue(store.reports.value.isEmpty())
            store.setEnabled(true)
            val entries = File(directory, "anonymous-reports").apply { mkdirs() }
            File(entries, "${UUID.randomUUID()}.json").writeText(
                """{"schema":1,"category":"QR","appVersion":"1.3.3","exceptions":[]}"""
            )
            val reopened = AnonymousReportStore(context)
            val legacy = kotlinx.coroutines.withTimeout(5000) { reopened.reports.first { it.isNotEmpty() }.single() }
            assertEquals("QR", legacy.details.category)
            assertTrue(legacy.details.exceptions.isEmpty())
            repeat(7) { store.write(AnonymousErrorReports.create("1.0", "TOR", IllegalStateException())) }
            assertEquals(5, store.reports.value.size)
            store.reports.value.forEach { report ->
                assertFalse(AnonymousErrorReports.json(report.details).contains("device", true))
                assertFalse(AnonymousErrorReports.json(report.details).contains("timestamp", true))
                assertFalse(AnonymousErrorReports.json(report.details).contains("subscription", true))
                assertTrue(AnonymousErrorReports.json(report.details).contains("TOR"))
            }
            store.setEnabled(false)
            assertTrue(store.reports.value.isEmpty())
            assertTrue(File(directory, "anonymous-reports").listFiles().orEmpty().isEmpty())
            assertFalse(AnonymousReportStore(context).enabled.value)
        } finally {
            store.setEnabled(false)
            app.deleteSharedPreferences("$name-anonymous_reports")
            directory.deleteRecursively()
        }
    }
}
