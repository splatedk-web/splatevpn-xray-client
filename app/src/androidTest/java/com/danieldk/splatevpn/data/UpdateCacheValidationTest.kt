package com.danieldk.splatevpn.data

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Uses a real APK parser and an isolated update directory, without network or installation. */
class UpdateCacheValidationTest {
    @Test fun incompatibleReleaseAssetsAreSkipped() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = UpdateManager(app)
        fun asset(abi: String) = GithubAsset("splatevpn-$abi.apk", "https://example.invalid/splatevpn-$abi.apk")
        val arm = asset("arm64-v8a")
        val arm32 = asset("armeabi-v7a")
        val x86 = asset("x86")
        val x64 = asset("x64")
        val universal = asset("universal")

        assertNull(manager.selectBestApkAsset(listOf(arm), arrayOf("x86_64")))
        assertNull(manager.selectBestApkAsset(listOf(arm, x64), arrayOf("x86")))
        assertEquals(universal, manager.selectBestApkAsset(listOf(arm, universal), arrayOf("x86_64")))
        assertEquals(x64, manager.selectBestApkAsset(listOf(x86, x64, universal), arrayOf("x86_64", "x86")))
        assertEquals(arm32, manager.selectBestApkAsset(listOf(arm32), arrayOf("arm64-v8a", "armeabi-v7a")))
    }

    @Test fun cachedApkMustMatchTheRequestedVersionAndCorruptEntriesCanBeRetried() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(app.cacheDir, "update-cache-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(app) {
            override fun getExternalFilesDir(type: String?) = directory
            override fun getCacheDir() = directory
        }
        try {
            val version = requireNotNull(app.packageManager.getPackageInfo(app.packageName, 0).versionName)
            val manager = UpdateManager(isolated)
            val updates = File(directory, "updates").apply { mkdirs() }
            val current = UpdateFilePolicy.cachedApk(updates, version, "app.apk")
            val source = File(app.applicationInfo.sourceDir)
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            source.inputStream().use { input ->
                val buffer = ByteArray(65536)
                var count = input.read(buffer)
                while (count >= 0) {
                    digest.update(buffer, 0, count)
                    count = input.read(buffer)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val staged = UpdateFilePolicy.stagedApk(current)
            assertEquals("Keep the .apk suffix while validating the staged download", "apk", staged.extension)
            source.copyTo(staged)
            assertEquals(app.packageName, app.packageManager.getPackageArchiveInfo(staged.absolutePath, 0)?.packageName)
            assertNull(manager.inspectUpdateApk(staged, version))
            assertEquals(UpdateApkIssue.PACKAGE_OR_VERSION, manager.inspectUpdateApk(staged, "9000.0.0"))
            assertNull(manager.getDownloadedApkFile(version, "app.apk", sha))
            assertTrue(staged.renameTo(current))
            assertEquals(current, manager.getDownloadedApkFile(version, "app.apk", sha))
            assertEquals(current, manager.getDownloadedApkFile(version, "app.apk", sha))

            val otherVersion = "9000.0.0"
            val other = UpdateFilePolicy.cachedApk(updates, otherVersion, "app.apk")
            source.copyTo(other)
            assertNull(manager.getDownloadedApkFile(otherVersion, "app.apk", sha))
            assertFalse("Wrong-version APK must not trap the update button", other.exists())
            assertTrue("Other release rejection must retain the correct cache", current.isFile)

            assertNull(manager.getDownloadedApkFile(version, "app.apk", "0".repeat(64)))
            current.writeText("not an APK")
            assertNull(manager.getDownloadedApkFile(version, "app.apk", sha))
            assertFalse(current.exists())
            source.copyTo(current)
            assertEquals(current, manager.getDownloadedApkFile(version, "app.apk", sha))
        } finally {
            directory.deleteRecursively()
        }
    }
}
