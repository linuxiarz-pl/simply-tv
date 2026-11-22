package io.simplytv.tif

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.simplytv.ServerConfig
import java.util.concurrent.TimeUnit

/** Background sync of channels, programme guide and recordings (hourly + on demand). */
class SyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        if (ServerConfig.all(applicationContext).none { it.configured && it.tvInput }) return Result.success()
        return try {
            EpgSync.run(applicationContext)
            Result.success()
        } catch (e: Exception) {
            Log.w("SyncWorker", "sync failed: ${e.message}")
            applicationContext.getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                .putString("error", e.message ?: e.toString()).apply()
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val PERIODIC = "simplytv-sync"
        private const val ONCE = "simplytv-sync-now"

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(ctx: Context) {
            val hours = io.simplytv.Prefs.syncHours(ctx).toLong()
            val req = PeriodicWorkRequestBuilder<SyncWorker>(hours, TimeUnit.HOURS)
                .setConstraints(network)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req) // UPDATE: applies a changed interval
        }

        fun now(ctx: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(network).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork(ONCE, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
