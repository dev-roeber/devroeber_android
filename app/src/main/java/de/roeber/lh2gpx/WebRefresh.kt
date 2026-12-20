package de.roeber.lh2gpx

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Pull only. Never put access tokens, coordinates or outgoing records into WorkManager. */
class WebRefresh(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val owner = inputData.getString("owner") ?: return Result.failure()
        if (!Web.working.compareAndSet(false, true)) return Result.retry()
        try {
            val client = Web(applicationContext)
            if (!client.linked() || !client.backgroundPull || client.workspace() != owner) return Result.success()
            if (Recorder.active.value || isStopped) return Result.retry()
            client.sync(owner, stopped = { isStopped || !client.backgroundPull })
            return Result.success()
        } catch (_: WifiRequired) {
            return Result.retry()
        } catch (_: IOException) {
            return Result.retry()
        } catch (error: WebError) {
            return if (error.status == 429 || error.status >= 500) Result.retry() else Result.failure()
        } catch (_: Exception) {
            return Result.failure()
        } finally {
            Web.working.value = false
            Recorder.version.value++
        }
    }

    companion object {
        private const val JOB = "web-account-refresh"
        fun schedule(context: Context, owner: String, enabled: Boolean, wifiOnly: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) {
                manager.cancelUniqueWork(JOB)
                return
            }
            val limits = Constraints.Builder()
                .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build()
            val task = PeriodicWorkRequestBuilder<WebRefresh>(6, TimeUnit.HOURS)
                .setInputData(workDataOf("owner" to owner))
                .setConstraints(limits)
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
            manager.enqueueUniquePeriodicWork(JOB, ExistingPeriodicWorkPolicy.UPDATE, task)
        }
    }
}
