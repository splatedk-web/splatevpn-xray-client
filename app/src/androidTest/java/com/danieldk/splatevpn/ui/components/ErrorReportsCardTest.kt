package com.danieldk.splatevpn.ui.components

import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.data.AnonymousReportStore
import com.danieldk.splatevpn.ui.theme.SplateVPNTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

class ErrorReportsCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recordingAndOpeningAnExceptionShowsItsLocation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val name = "error-report-ui-${UUID.randomUUID()}"
        val directory = File(app.cacheDir, name)
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
        }
        val store = AnonymousReportStore(isolated)
        fun screenshot(fileName: String) {
            compose.waitForIdle()
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            File(app.externalCacheDir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        try {
            compose.setContent {
                SplateVPNTheme(languageSetting = "ru") {
                    Surface { Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(12.dp)) { AnonymousReportsCard(store) {} } }
                }
            }
            compose.onNodeWithText("Записывать ошибки").performClick()
            compose.onNodeWithText("Ошибок пока нет").assertIsDisplayed()
            screenshot("error-reports-empty.png")
            val failure = runCatching { error("private exception message") }.exceptionOrNull()!!
            store.recordError(failure, "CONNECTION")
            compose.waitUntil(5000) { store.reports.value.isNotEmpty() }
            compose.onNodeWithText("IllegalStateException").performClick()
            screenshot("error-report-detail.png")
            compose.onNodeWithText("Показать трассировку").performClick()
            compose.onNodeWithText("java.lang.IllegalStateException", substring = true).assertIsDisplayed()
            compose.onNodeWithText("private exception message", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Поделиться отчётом").assertIsDisplayed()
            screenshot("error-report-trace.png")
            compose.onNodeWithText("Удалить").performClick()
            compose.onNodeWithText("Ошибок пока нет").assertIsDisplayed()
        } finally {
            runBlocking { store.setEnabled(false) }
            app.deleteSharedPreferences("$name-anonymous_reports")
            directory.deleteRecursively()
        }
    }
}
