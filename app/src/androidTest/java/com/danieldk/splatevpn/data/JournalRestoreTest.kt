package com.danieldk.splatevpn.data

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class JournalRestoreTest {
    @Test fun restoresRotatedEventsAndStackTracesBeforeNewSession() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "journal-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(app) { override fun getFilesDir() = directory }
        try {
            File(directory, "splate_debug.log.1").writeText("[13:00:00.001] [INFO/Tor]: starting\n")
            File(directory, "splate_debug.log").writeText("[13:00:00.002] [ERROR/DNS]: timeout\n  at test.resolve\n")
            val manager = AppLogManager(isolated)
            val entries = withTimeout(5000) { manager.logsFlow.first { list -> list.any { it.tag == "DNS" } && list.any { it.tag == "Session" } } }
            assertEquals(listOf("Tor", "DNS", "Session"), entries.take(3).map { it.tag })
            assertEquals("timeout\n  at test.resolve", entries[1].message)
            val report = manager.generateDiagnosticReport()
            assertTrue(report.contains("at test.resolve"))
            assertTrue(report.contains("[INFO/Tor]: starting"))
            manager.clear()
            assertFalse(manager.generateDiagnosticReport().contains("at test.resolve"))
        } finally { directory.deleteRecursively() }
    }
}
