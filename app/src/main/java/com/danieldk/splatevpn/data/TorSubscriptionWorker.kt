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
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.concurrent.TimeUnit

class TorSubscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Dependencies { fun torRepository(): TorRepository }

    override suspend fun doWork(): Result {
        try {
            if (!NetworkAccessPolicy.updatesAllowed(applicationContext)) return Result.retry()
            val repository = EntryPointAccessors.fromApplication(applicationContext, Dependencies::class.java).torRepository()
            val settings = repository.load()
            if (!settings.autoUpdate) return Result.success()
            val errors = settings.bridgeSubscriptions.mapNotNull { source ->
                repository.refreshSubscription(source.url).exceptionOrNull()
            }
            if (isConsensusStale(applicationContext)) {
                runCatching { prewarmConsensus(applicationContext, settings) }
            }
            return when {
                errors.isEmpty() -> Result.success()
                runAttemptCount < 3 && errors.any(::isRetryableSubscriptionFailure) -> Result.retry()
                else -> Result.failure()
            }
        } catch (error: CancellationException) { throw error
        } catch (_: Exception) { return if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }

    companion object {
        private const val NAME = "splate_tor_subscription_update"
        private const val CONSENSUS_STALE_MS = 3 * 60 * 60 * 1000L

        internal fun isConsensusStale(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
            val consensus = File(File(context.noBackupFilesDir, "tor/data"), "cached-microdesc-consensus")
            if (!consensus.isFile || consensus.length() < 4096L) return true
            return nowMs - consensus.lastModified() > CONSENSUS_STALE_MS
        }

        private suspend fun prewarmConsensus(context: Context, settings: TorSettings) {
            if (!settings.enabled || !NetworkAccessPolicy.checksAllowed(context)) return
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return
            if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return
            val warmupRuntime = com.danieldk.splatevpn.vpn.TorRuntime(context)
            try {
                kotlinx.coroutines.withTimeoutOrNull(25_000L) {
                    warmupRuntime.start(settings.forConnection(), initialHandshakeProbe = true)
                }
            } finally {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { warmupRuntime.stop() }
                }
            }
        }

        fun schedule(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) { manager.cancelUniqueWork(NAME); return }
            val work = PeriodicWorkRequestBuilder<TorSubscriptionWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, work)
        }
    }
}
