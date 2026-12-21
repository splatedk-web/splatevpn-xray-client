package com.danieldk.splatevpn.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

class AppUpdateCheckWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies {
        fun updateManager(): UpdateManager
        fun settingsManager(): SettingsManager
    }

    override suspend fun doWork(): Result {
        if (!NetworkAccessPolicy.updatesAllowed(applicationContext)) return Result.success()
        val deps = EntryPointAccessors.fromApplication(
            applicationContext,
            Dependencies::class.java
        )
        val stealth = deps.settingsManager().getNotificationPreferences().stealthNotification
        return when (val check = deps.updateManager().checkUpdate()) {
            is UpdateCheckResult.Available -> {
                AppUpdateNotifier.notifyIfNew(applicationContext, check.info, stealthNotification = stealth)
                Result.success()
            }
            UpdateCheckResult.UpToDate, UpdateCheckResult.WifiRequired -> Result.success()
            UpdateCheckResult.Failed -> if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "splate_app_update_check"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
