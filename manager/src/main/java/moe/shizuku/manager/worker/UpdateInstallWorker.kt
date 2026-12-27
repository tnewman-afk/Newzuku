package moe.shizuku.manager.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.UpdateHelper

/**
 * Fetches and installs a release that [UpdateCheckWorker] has found.
 *
 * Apart from the check, because the two want different things of the phone: a check is a few bytes
 * and may go over any network, and the app itself waits for one that costs nothing.
 */
class UpdateInstallWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        when (UpdateHelper.updateByItself()) {
            UpdateHelper.Unattended.SETTLED -> Result.success()
            UpdateHelper.Unattended.LATER -> Result.retry()
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Diag.warn("UpdateInstallWorker", "The update could not be installed", e)
        Result.success()
    }

    companion object {
        private const val NAME = "update_install"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<UpdateInstallWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.UNMETERED)
                        .setRequiresBatteryNotLow(true)
                        .setRequiresStorageNotLow(true)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.MINUTES)
                .build()
            runCatching { WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request) }
                .onFailure { Diag.warn("UpdateInstallWorker", "Could not schedule the update", it) }
        }
    }
}
