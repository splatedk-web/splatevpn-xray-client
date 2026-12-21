package com.danieldk.splatevpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppUpgradeManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun clearDirectoryContentsRemovesAllCacheFilesWithoutDeletingRoot() {
        val cacheDir = tempFolder.newFolder("cache")
        File(cacheDir, "http_cache").apply { mkdirs(); File(this, "entry.0").writeText("old") }
        File(cacheDir, "stale.png").writeText("img")

        val removed = AppUpgradeManager.clearDirectoryContents(cacheDir)
        assertEquals(2, removed)
        assertTrue(cacheDir.exists())
        assertTrue(cacheDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun clearStaleTransientFilesPreservesUserVaultAndConfigs() {
        val filesDir = tempFolder.newFolder("files")
        val vault = File(filesDir, "auto_backup_vault.json").apply { writeText("{\"version\":1}") }
        val xrayConfig = File(filesDir, "xray_config.json").apply { writeText("{}") }
        val probe = File(filesDir, "xray_probe_12345.json").apply { writeText("{}") }
        val tmp = File(filesDir, "download.tmp").apply { writeText("partial") }

        val removed = AppUpgradeManager.clearStaleTransientFiles(filesDir)
        assertEquals(2, removed)
        assertTrue(vault.exists())
        assertTrue(xrayConfig.exists())
        assertFalse(probe.exists())
        assertFalse(tmp.exists())
    }
}
