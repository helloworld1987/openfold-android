package dev.openfold.app.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.openfold.app.OpenFoldApp
import java.util.concurrent.TimeUnit

/**
 * WorkManager periodic fallback (every 15 min) that guarantees background convergence
 * even after Android Doze or aggressive OEM process kills.
 */
class PeriodicSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? OpenFoldApp ?: return Result.success()
        val results = app.container.syncCoordinator.syncAllEnabled(reason = "workmanager-periodic")
        val hadErrors = results.values.any { it.errors > 0 }
        return if (hadErrors) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "openfold_periodic_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<PeriodicSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
