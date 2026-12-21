package com.danieldk.splatevpn.data

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.danieldk.splatevpn.SplateConstants
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class GeoDataValidationTest {
    @Test fun refreshRetriesTemporaryFailureBeforePublishingTheCompletePair() = withRepository { repository ->
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val files = listOf("geoip.dat", "geosite.dat").associateWith { name ->
            app.assets.open(name).use { it.readBytes() }
        }
        val checksums = files.mapValues { (_, bytes) ->
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
        val repo = "/Loyalsoldier/v2ray-rules-dat/releases"
        val revision = "209901010000"
        val brokenRevision = "209901020000"
        var offeredRevision = revision
        val attempts = ConcurrentHashMap<String, Int>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            val attempt = attempts.merge(path, 1, Int::plus)
            when {
                path == "$repo/latest" -> {
                    check(request.method == "HEAD")
                    response.code(302).message("Found").header("Location", "$repo/tag/$offeredRevision").body("".toResponseBody()).build()
                }
                path == "$repo/download/$revision/geosite.dat" && attempt == 1 ->
                    response.code(503).message("Unavailable").body("".toResponseBody()).build()
                else -> {
                    check(path.startsWith("$repo/download/$offeredRevision/"))
                    val asset = path.substringAfterLast('/')
                    val bytes = if (asset.endsWith(".sha256sum")) {
                        val name = asset.removeSuffix(".sha256sum")
                        val hash = if (offeredRevision == brokenRevision) "0".repeat(64) else checksums.getValue(name)
                        "$hash\t$name\n".toByteArray()
                    } else files.getValue(asset)
                    response.code(200).message("OK").body(bytes.toResponseBody()).build()
                }
            }
        }.build()

        assertTrue(repository.refresh(client))
        assertEquals(revision, repository.currentRevision())
        assertEquals(GeoDataResult.UPDATED, repository.status.value.result)
        assertEquals(2, attempts["$repo/download/$revision/geosite.dat"])
        assertTrue(repository.refresh(client))
        assertEquals(GeoDataResult.CURRENT, repository.status.value.result)
        assertEquals(2, attempts["$repo/download/$revision/geosite.dat"])

        offeredRevision = brokenRevision
        assertFalse(repository.refresh(client))
        assertEquals(GeoDataResult.FAILED, repository.status.value.result)
        assertEquals(revision, repository.currentRevision())
        repository.rollback()
        assertEquals(SplateConstants.GEO_DATA_REVISION, repository.currentRevision())
    }

    @Test fun sourceRouteRequirementExplainsWhyTheUpdateDidNotStart() = withRepository { repository, context ->
        assumeTrue(!com.danieldk.splatevpn.vpn.LocalProxyAccess.isAvailable)
        context.getSharedPreferences("splate_prefs", 0).edit().putBoolean("source_downloads_via_vpn", true).commit()
        assertFalse(repository.refresh())
        assertEquals(GeoDataFailure.VPN_REQUIRED, repository.status.value.failure)
        assertEquals(SplateConstants.GEO_DATA_REVISION, repository.currentRevision())
    }

    @Test fun publishedAssetsDownloadAndValidateOnTheDevice() = withRepository { repository ->
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGeodata") == "true")
        assertTrue("Geodata refresh should succeed: ${repository.status.value}", repository.refresh())
        assertTrue(repository.currentRevision() > SplateConstants.GEO_DATA_REVISION)
        assertEquals(GeoDataResult.UPDATED, repository.status.value.result)
        android.util.Log.i("GeoDataTest", "Verified release ${repository.currentRevision()}")
        assertTrue(repository.refresh())
        assertEquals(GeoDataResult.CURRENT, repository.status.value.result)
    }

    private fun withRepository(block: suspend (GeoDataRepository) -> Unit) =
        withRepository { repository, _ -> block(repository) }

    private fun withRepository(block: suspend (GeoDataRepository, ContextWrapper) -> Unit) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "geodata-${UUID.randomUUID()}"
        val directory = File(app.cacheDir, prefix).apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("$prefix-$name", mode)
        }
        try {
            block(GeoDataRepository(context), context)
        } finally {
            directory.deleteRecursively()
            listOf("splate_prefs", "geodata_updates").forEach { app.deleteSharedPreferences("$prefix-$it") }
        }
    }

    @Test fun rollbackWithoutPreviousVersionReportsAnExplicitResult() = kotlinx.coroutines.runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "geo-rollback-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val preferenceName = "geo-rollback-${java.util.UUID.randomUUID()}"
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(preferenceName, mode)
        }
        try {
            val repository = GeoDataRepository(context)
            repository.rollback()
            assertEquals(GeoDataResult.NO_PREVIOUS, repository.status.value.result)
            assertFalse(repository.status.value.busy)
            assertFalse(repository.status.value.error)
            assertEquals(SplateConstants.GEO_DATA_REVISION, repository.currentRevision())
        } finally {
            directory.deleteRecursively()
            app.deleteSharedPreferences(preferenceName)
        }
    }

    @Test fun bundledDatabasesValidateEverySupportedRegionAndRejectCorruption() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "geo-validation-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = directory }
        try {
            listOf("geoip.dat", "geosite.dat").forEach { name ->
                app.assets.open(name).use { input -> File(directory, name).outputStream().use { input.copyTo(it) } }
            }
            val repository = GeoDataRepository(context)
            repository.validate(directory)
            assertEquals(SplateConstants.GEO_DATA_REVISION, repository.currentRevision())
            File(directory, "geosite.dat").writeText("broken database")
            assertThrows(IllegalStateException::class.java) { repository.validate(directory) }
            assertEquals(SplateConstants.GEO_DATA_REVISION, repository.currentRevision())
        } finally { directory.deleteRecursively() }
    }
}
