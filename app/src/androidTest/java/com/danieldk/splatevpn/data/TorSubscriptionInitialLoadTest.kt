package com.danieldk.splatevpn.data

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class TorSubscriptionInitialLoadTest {
    @Test fun initialLoadEnablesAutomaticBridgesAndExplicitDirectModePersists() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "tor-initial-load-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("${directory.name}-$name", mode)
        }
        try {
            val bridge = "192.0.2.1:9001 0123456789ABCDEF0123456789ABCDEF01234567"
            val requests = AtomicInteger()
            val repository = TorRepository(context) { url, _, _ ->
                assertEquals(TOR_TOP100_SUBSCRIPTION, url)
                requests.incrementAndGet()
                SubscriptionResponse(200, bridge, Headers.Builder().build())
            }

            val loaded = repository.ensureBridgesReady()
            assertEquals(listOf(bridge), loaded.bridges)
            assertTrue(loaded.useBridges)
            assertEquals(listOf(bridge), loaded.bridgeSubscriptions.single().bridges)
            assertEquals(loaded, repository.ensureBridgesReady())
            assertEquals(1, requests.get())
            val persisted = TorConfigParser.parseSavedSettings(directory.resolve("tor-settings.json").readText())
            assertTrue(persisted.useBridges)
            assertEquals(listOf(bridge), persisted.bridges)
            repository.save(loaded.copy(useBridges = false, directOnly = true))
            val reopened = TorRepository(context) { _, _, _ -> error("Cached bridges must not be fetched again") }
            assertFalse(reopened.load().useBridges)
            assertTrue(reopened.load().directOnly)
            assertEquals(listOf(bridge), reopened.load().bridges)

            directory.resolve("tor-settings.json").writeText(com.google.gson.Gson().toJson(loaded.copy(useBridges = false))
                .replace(",\"directOnly\":false", ""))
            val upgraded = TorRepository(context) { _, _, _ -> error("Migration must use cached bridges") }
            assertTrue(upgraded.load().useBridges)
            assertEquals(listOf(bridge), upgraded.load().bridges)
        } finally {
            context.deleteSharedPreferences("${directory.name}-splate_prefs")
            directory.deleteRecursively()
        }
    }

    @Test fun initialLoadPreservesBridgesWhenUserEnablesTorDuringDownload() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "tor-initial-race-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences("${directory.name}-$name", mode)
        }
        try {
            val bridge = "192.0.2.2:9001 0123456789ABCDEF0123456789ABCDEF01234567"
            val downloadStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val allowResponse = kotlinx.coroutines.CompletableDeferred<Unit>()
            val repository = TorRepository(context) { _, _, _ ->
                downloadStarted.complete(Unit)
                allowResponse.await()
                SubscriptionResponse(200, bridge, Headers.Builder().build())
            }
            downloadStarted.await()
            val current = repository.load()
            repository.save(current.copy(enabled = true))
            allowResponse.complete(Unit)
            val result = repository.ensureBridgesReady()
            assertTrue(result.enabled)
            assertTrue(result.useBridges)
            assertEquals(listOf(bridge), result.bridges)
        } finally {
            context.deleteSharedPreferences("${directory.name}-splate_prefs")
            directory.deleteRecursively()
        }
    }
}
