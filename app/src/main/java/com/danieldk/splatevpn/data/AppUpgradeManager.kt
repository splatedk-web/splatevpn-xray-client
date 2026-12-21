package com.danieldk.splatevpn.data

import android.content.Context
import android.util.Log
import com.danieldk.splatevpn.BuildConfig
import java.io.File

/**
 * Safely clears stale disposable caches when the app upgrades to a new versionCode,
 * preventing cross-version cache/config conflicts while never touching user databases,
 * SharedPreferences, or local backup vaults.
 */
object AppUpgradeManager {
    private const val TAG = "AppUpgradeManager"
    private const val PREFS_NAME = "app_upgrade_state"
    private const val KEY_LAST_VERSION_CODE = "last_version_code"
    private const val KEY_LAST_VERSION_NAME = "last_version_name"
    private const val KEY_LAST_UPGRADE_AT = "last_upgrade_at"

    fun runIfNeeded(context: Context): Boolean {
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val previousCode = prefs.getInt(KEY_LAST_VERSION_CODE, 0)
            val currentCode = BuildConfig.VERSION_CODE
            if (previousCode == currentCode) return false

            var cleanedEntries = 0
            if (previousCode > 0) {
                cleanedEntries += clearDirectoryContents(context.cacheDir)
                cleanedEntries += clearDirectoryContents(context.codeCacheDir)
                cleanedEntries += clearStaleTransientFiles(context.filesDir)
                Log.i(
                    TAG,
                    "Upgraded app v$previousCode -> v$currentCode (${BuildConfig.VERSION_NAME}); " +
                        "cleared $cleanedEntries stale cache entries"
                )
            }

            prefs.edit()
                .putInt(KEY_LAST_VERSION_CODE, currentCode)
                .putString(KEY_LAST_VERSION_NAME, BuildConfig.VERSION_NAME)
                .putLong(KEY_LAST_UPGRADE_AT, System.currentTimeMillis())
                .commit()

            previousCode > 0
        } catch (e: Exception) {
            Log.w(TAG, "App upgrade cache cleanup failed: ${e.message}")
            false
        }
    }

    internal fun clearDirectoryContents(dir: File?): Int {
        if (dir == null || !dir.exists() || !dir.isDirectory) return 0
        var removed = 0
        dir.listFiles()?.forEach { child ->
            if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
                removed++
            }
        }
        return removed
    }

    internal fun clearStaleTransientFiles(filesDir: File?): Int {
        if (filesDir == null || !filesDir.exists() || !filesDir.isDirectory) return 0
        var removed = 0
        filesDir.listFiles()?.forEach { file ->
            val name = file.name
            val isTransient = name.startsWith("xray_probe_") ||
                name.endsWith(".tmp") ||
                name.startsWith("speedtest_tmp_")
            if (isTransient && runCatching { file.deleteRecursively() }.getOrDefault(false)) {
                removed++
            }
        }
        return removed
    }
}
