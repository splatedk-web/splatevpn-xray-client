package com.danieldk.splatevpn.ui

import android.net.Uri
import com.danieldk.splatevpn.data.AutoBackupManager
import com.danieldk.splatevpn.data.BackupManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Coordinates manual and daily backup export/import workflows for [MainViewModel].
 */
internal class BackupUseCase(
    private val backupManager: BackupManager,
    private val autoBackupManager: AutoBackupManager,
    private val scope: CoroutineScope,
    private val onBeforeImport: () -> Unit,
    private val onImportSucceeded: suspend () -> Unit
) {
    suspend fun listDailyBackups(): List<AutoBackupManager.DailyBackupEntry> =
        autoBackupManager.listDailyBackups()

    fun restoreFromDailyBackup(dateKey: String, onComplete: (Result<Int>) -> Unit) {
        scope.launch {
            val res = autoBackupManager.restoreFromDailyBackup(dateKey)
            onComplete(res)
        }
    }

    fun hasAutoVaultBackup(): Boolean = autoBackupManager.hasVaultBackup()

    suspend fun isBackupEncrypted(uri: Uri): Result<Boolean> =
        backupManager.isBackupEncrypted(uri)

    suspend fun exportBackup(uri: Uri, password: CharArray? = null): Result<Int> =
        backupManager.exportBackup(uri, password)

    suspend fun importBackup(
        uri: Uri,
        mode: BackupManager.ImportMode = BackupManager.ImportMode.MERGE,
        password: CharArray? = null
    ): Result<Int> {
        onBeforeImport()
        val result = backupManager.importBackup(uri, mode, password)
        if (result.isSuccess) {
            onImportSucceeded()
        }
        return result
    }
}
