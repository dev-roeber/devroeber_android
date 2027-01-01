package de.roeber.lh2gpx

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.*
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Everything that has to happen while the app is closed. */
object Background {
    private const val WATCH = "recording-watch"
    private const val SYNC = "sync"
    private const val SYNC_REGULAR = "sync-regular"

    /** Looks every 15 minutes whether an unfinished recording is still running. */
    fun watch(context: Context) = safely(context) {
        enqueueUniquePeriodicWork(WATCH, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES).setInitialDelay(15, TimeUnit.MINUTES).build())
    }

    fun recordingEnded(context: Context) {
        safely(context) { cancelUniqueWork(WATCH) }
        syncSoon(context)
    }

    private fun constraints(context: Context) = Constraints.Builder().setRequiredNetworkType(
        if (Web(context).wlanOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    fun syncSoon(context: Context) {
        if (!runCatching { Web(context).linked() }.getOrDefault(false)) return
        safely(context) {
            enqueueUniqueWork(SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints(context))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }

    /** Regular sync while the device is linked. Called again when the Wi-Fi rule changes. */
    fun schedule(context: Context) {
        if (!runCatching { Web(context).linked() }.getOrDefault(false)) {
            safely(context) { cancelUniqueWork(SYNC); cancelUniqueWork(SYNC_REGULAR) }
            return
        }
        safely(context) {
            enqueueUniquePeriodicWork(SYNC_REGULAR, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints(context))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build())
        }
    }

    private const val NOTICES = "notices"

    /** What was read or dismissed here reaches the other devices, and the other way round. */
    fun noticesSoon(context: Context) = safely(context) {
        enqueueUniqueWork("$NOTICES-soon", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<NoticeWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
    }

    fun noticesRegular(context: Context) = safely(context) {
        enqueueUniquePeriodicWork(NOTICES, ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<NoticeWorker>(1, TimeUnit.HOURS).addTag("due").build())
    }

    /** At nine in the morning also without a connection. */
    fun noticeDue(context: Context, inMs: Long) = safely(context) {
        enqueueUniqueWork("$NOTICES-due", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<NoticeWorker>()
            .addTag("due").setInitialDelay(inMs + 1000, TimeUnit.MILLISECONDS).build())
    }

    private fun safely(context: Context, block: WorkManager.() -> Unit) {
        runCatching { WorkManager.getInstance(context).block() }
    }
}

class WatchWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (Session.load(applicationContext) == null) WorkManager.getInstance(applicationContext).cancelWorkById(id)
        else Recorder.resume(applicationContext, visible = false)
        return Result.success()
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        val web = Web(applicationContext)
        if (web.linked()) {
            val live = if (Recorder.active.value) null
                else Live.send(applicationContext, Tracks.get(applicationContext, web.workspace()), web)
            if (web.autoUpload()) web.uploadFinished()
            web.syncSnapshot()
            Widgets.refresh(applicationContext)
            Recorder.version.value++
            if (live?.problem == Live.Problem.NETWORK || live?.problem == Live.Problem.LIMIT) again() else Result.success()
        } else Result.success()
    } catch (e: WebError) {
        // Refused by the account settings: trying again cannot help, the next regular run looks again.
        if (e.status == 429 || e.status >= 500) again() else Result.failure()
    } catch (_: IOException) { again()
    } catch (_: IllegalStateException) { Result.failure() // unlinked or no Wi-Fi in the meantime
    }

    private fun again() = if (runAttemptCount < 8) Result.retry() else Result.failure()
}

/** After a restart of the phone or an update of the app. */
class ResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Recorder.resume(context, visible = false)
            AutoStart.apply(context)
        }
    }
}
