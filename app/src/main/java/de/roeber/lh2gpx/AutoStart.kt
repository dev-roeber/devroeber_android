package de.roeber.lh2gpx

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.*

/**
 * Starts or offers a recording when the owner sets off. Google Play services watch the motion sensors at almost no
 * cost, and only their message allows a start while the app is closed. Nothing about it leaves the phone through us.
 */
object AutoStart {
    enum class Mode(val title: String) { OFF("Aus"), ASK("Nachfragen"), START("Starten") }

    const val QUIET_MS = 900_000L
    const val ASK_AGAIN_MS = 3_600_000L
    const val LEAST_METRES = 300.0
    private val MOVING = listOf(DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE)

    fun available(context: Context) = runCatching {
        GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    private fun receiver(context: Context) = PendingIntent.getBroadcast(context, 5, Intent(context, MotionReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    /** Hands the wish to Android again. Needed after a restart, an update and every change of the switch. */
    @android.annotation.SuppressLint("MissingPermission") // asked in the first line
    fun apply(context: Context) {
        if (!available(context) || !MotionSensors.permitted(context)) return
        runCatching {
            val client = ActivityRecognition.getClient(context)
            if (Options(context).autoStart == Mode.OFF) { client.removeActivityTransitionUpdates(receiver(context)); return }
            client.requestActivityTransitionUpdates(ActivityTransitionRequest((MOVING + DetectedActivity.STILL).map {
                ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
            }), receiver(context))
        }
    }

    fun title(type: Int) = when (type) {
        DetectedActivity.ON_BICYCLE -> "Du fährst Rad"
        DetectedActivity.IN_VEHICLE -> "Du bist losgefahren"
        else -> "Du bist unterwegs"
    }

    fun changed(context: Context, type: Int, ageMs: Long) {
        val options = Options(context)
        if (type == DetectedActivity.STILL) { Recorder.withdrawOffer(context); return }
        if (options.autoStart == Mode.OFF || type !in MOVING || ageMs > 300_000 || Recorder.active.value ||
            Session.load(context) != null || System.currentTimeMillis() - options.stopped < QUIET_MS) return
        if (options.autoStart == Mode.START && Recorder.backgroundPermitted(context) && Recorder.startChosen(context)) return
        if (System.currentTimeMillis() - options.asked < ASK_AGAIN_MS) return
        options.asked = System.currentTimeMillis()
        Recorder.offer(context, title(type))
    }
}

class MotionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = runCatching { ActivityTransitionResult.extractResult(intent) }.getOrNull()?.transitionEvents?.lastOrNull() ?: return
        AutoStart.changed(context.applicationContext, event.activityType, SystemClock.elapsedRealtime() - event.elapsedRealTimeNanos / 1_000_000)
    }
}
