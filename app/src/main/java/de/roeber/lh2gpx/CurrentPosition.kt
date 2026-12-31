package de.roeber.lh2gpx

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One fresh measurement, at most 100 m inaccurate, or null after 30 seconds. */
@SuppressLint("MissingPermission")
suspend fun currentFix(context: Context): Fix? = coroutineScope {
    if (!Recorder.permitted(context)) return@coroutineScope null
    val manager = context.getSystemService(LocationManager::class.java) ?: return@coroutineScope null
    val second = if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else LocationManager.NETWORK_PROVIDER
    val found = listOf(LocationManager.GPS_PROVIDER, second).filter { it in manager.allProviders }.map { provider ->
        async {
            withTimeoutOrNull(30_000) {
                suspendCancellableCoroutine { waiting ->
                    val cancel = CancellationSignal()
                    waiting.invokeOnCancellation { cancel.cancel() }
                    LocationManagerCompat.getCurrentLocation(manager, provider, cancel, Runnable::run) { location ->
                        val fresh = location?.takeIf {
                            it.hasAccuracy() && SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 60_000_000_000L
                        }
                        if (waiting.isActive) waiting.resume(fresh)
                    }
                }
            }
        }
    }.mapNotNull { it.await() }
    found.map { Fix(it.time, it.latitude, it.longitude, it.accuracy) }.filter { it.valid }.minByOrNull { it.accuracy }
}
