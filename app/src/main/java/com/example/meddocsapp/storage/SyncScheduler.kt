package com.example.meddocsapp.storage

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.meddocsapp.AppLogger
import com.example.meddocsapp.MedDocsApplication
import java.util.concurrent.TimeUnit

/** Schedules background syncs. An interface so tests can observe requests. */
interface SyncScheduler {
    fun requestSync(wifiOnly: Boolean, immediate: Boolean)
    fun schedulePeriodic(wifiOnly: Boolean)
    fun cancelAll()
}

class WorkManagerSyncScheduler(private val context: Context) : SyncScheduler {

    private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    /**
     * Debounced: every change pushes the sync back by [DEBOUNCE_SECONDS], so a burst of
     * edits (e.g. several photos) becomes one upload run.
     */
    override fun requestSync(wifiOnly: Boolean, immediate: Boolean) {
        val request = OneTimeWorkRequestBuilder<CloudSyncWorker>()
            .setConstraints(constraints(wifiOnly))
            .setInitialDelay(if (immediate) 0 else DEBOUNCE_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_ONE_SHOT, ExistingWorkPolicy.REPLACE, request)
    }

    override fun schedulePeriodic(wifiOnly: Boolean) {
        val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints(wifiOnly))
            .addTag(TAG)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    override fun cancelAll() {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
    }

    companion object {
        const val TAG = "meddocs_cloud_sync"
        const val UNIQUE_ONE_SHOT = "meddocs_cloud_sync_now"
        const val UNIQUE_PERIODIC = "meddocs_cloud_sync_periodic"
        const val DEBOUNCE_SECONDS = 15L
    }
}

/** Runs one sync in the background. */
class CloudSyncWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val manager = (applicationContext as MedDocsApplication).cloudSync
        return when (val outcome = manager.syncNow()) {
            is CloudSyncManager.Outcome.Synced -> Result.success()
            is CloudSyncManager.Outcome.Transient -> if (runAttemptCount < 5) Result.retry() else Result.failure()
            else -> {
                AppLogger.w("CloudSyncWorker", "Sync stopped: $outcome")
                Result.failure()
            }
        }
    }
}
