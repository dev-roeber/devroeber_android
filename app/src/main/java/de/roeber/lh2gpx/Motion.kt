package de.roeber.lh2gpx

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.*
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** Switches of this phone. */
class Options(context: Context) {
    private val prefs = context.getSharedPreferences("options", Context.MODE_PRIVATE)
    var battery: Boolean
        get() = prefs.getBoolean("battery", true)
        set(value) = prefs.edit().putBoolean("battery", value).apply()
    var transport: Boolean
        get() = prefs.getBoolean("transport", true)
        set(value) = prefs.edit().putBoolean("transport", value).apply()
    var autoStart: AutoStart.Mode
        get() = AutoStart.Mode.entries.firstOrNull { it.name == prefs.getString("auto_start", null) } ?: AutoStart.Mode.OFF
        set(value) = prefs.edit().putString("auto_start", value.name).apply()
    /** Notices without a web account; with one the account decides for all devices. */
    var memory: Boolean
        get() = prefs.getBoolean("notice_memory", true)
        set(value) = prefs.edit().putBoolean("notice_memory", value).apply()
    var month: Boolean
        get() = prefs.getBoolean("notice_month", true)
        set(value) = prefs.edit().putBoolean("notice_month", value).apply()
    /** A short notice after every full kilometre of a recording. */
    var laps: Boolean
        get() = prefs.getBoolean("laps", false)
        set(value) = prefs.edit().putBoolean("laps", value).apply()
    /** After a recording was ended by hand the app stays quiet for a while. */
    var asked: Long
        get() = prefs.getLong("asked", 0L)
        set(value) = prefs.edit().putLong("asked", value).apply()
    var stopped: Long
        get() = prefs.getLong("stopped", 0L)
        set(value) = prefs.edit().putLong("stopped", value).apply()
}

/** Notices when the phone rests, so that GPS may pause, and since when. Times come from the monotonic clock. */
class Rest {
    companion object {
        const val AFTER_MS = 180_000L
        const val SILENT_MS = 300_000L
        const val SECONDS = 60
        const val SECONDS_WITHOUT_SENSOR = 30
        /** An automatically started recording ends after this time without movement. */
        const val END_MS = 1_200_000L
    }

    var resting = false; private set
    /** Where the phone rests. */
    var anchor: Fix? = null; private set
    private var since = 0L

    fun idle(now: Long) = now - since

    /** Movement felt by the motion sensor, or the start. */
    fun wake(now: Long) { resting = false; anchor = null; since = now }

    fun add(fix: Fix, now: Long) {
        val from = anchor
        val moved = from == null ||
            haversineMetres(from.lat, from.lon, fix.lat, fix.lon) > maxOf(25f, from.accuracy + fix.accuracy) ||
            (fix.speed ?: 0f) > 1.2f && fix.accuracy <= 20f
        if (from == null) anchor = fix
        else if (moved) { anchor = fix; since = now; resting = false }
        else if (now - since >= AFTER_MS) resting = true
    }

    /** No position at all, for example indoors: searching at full speed would only cost battery. */
    fun silent(now: Long) { if (now - since >= SILENT_MS) resting = true }
}

/** Step counter and motion alarm of the phone. Both stay silent where the hardware or the permission is missing. */
class MotionSensors(context: Context, private val handler: Handler, private val onMotion: () -> Unit) {
    companion object {
        fun permitted(context: Context) = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED
    }

    private val manager = context.getSystemService(SensorManager::class.java)
    private val motion = manager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
    private val counter = if (permitted(context)) manager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) else null
    private var armed = false
    private var total: Float? = null
    private var taken: Float? = null
    val wakes get() = motion != null

    private val steps = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) { total = event.values[0]; if (taken == null) taken = total }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    private val trigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) { handler.post { armed = false; onMotion() } }
    }

    fun countSteps(on: Boolean) {
        val sensor = counter ?: return
        runCatching { if (on) manager?.registerListener(steps, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler) else manager?.unregisterListener(steps) }
        if (!on) { total = null; taken = null }
    }

    /** Steps since the last call, null when nothing counts. */
    fun takeSteps(): Int? {
        val now = total ?: return null
        val before = taken ?: now
        taken = now
        return (now - before).toInt().coerceAtLeast(0)
    }

    /** The sensor reports once and works while the phone sleeps. */
    fun arm() {
        if (armed || motion == null) return
        armed = runCatching { manager?.requestTriggerSensor(trigger, motion) }.getOrNull() == true
    }

    fun stop() {
        runCatching { manager?.unregisterListener(steps) }
        if (motion != null) runCatching { manager?.cancelTriggerSensor(trigger, motion) }
        armed = false; total = null; taken = null
    }
}

/** A time without points inside a recording. [end] 0: the recording was never continued. */
data class Gap(val start: Long, val end: Long, val cause: String) {
    companion object {
        /** A resting phone still stores a point every two to three minutes. */
        const val FROM_MS = 300_000L
        const val NO_GPS = "Kein GPS-Empfang"
        const val UNKNOWN = "Ursache nicht aufgezeichnet"
        const val PAUSED = "Pausiert"
    }

    /** Wanted by the owner, so nothing is missing. */
    val paused get() = cause == PAUSED
}

/** Recorded gaps, and holes of older recordings whose cause nobody wrote down. */
fun gapsOf(fixes: List<Fix>, recorded: List<Gap>): List<Gap> =
    (recorded + fixes.zipWithNext().filter { (a, b) ->
        b.time - a.time > Gap.FROM_MS && recorded.none { it.start < b.time && (it.end == 0L || it.end > a.time) }
    }.map { (a, b) -> Gap(a.time, b.time, Gap.UNKNOWN) }).sortedBy { it.start }

/** Why Android ended the app during a recording. */
fun exitCause(context: Context, last: Long): String {
    if (System.currentTimeMillis() - SystemClock.elapsedRealtime() > last) return "Telefon war aus oder wurde neu gestartet"
    if (Build.VERSION.SDK_INT < 30) return "Vom System beendet"
    val reason = runCatching {
        context.getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(null, 0, 10)
            ?.firstOrNull { it.timestamp >= last - 60_000 }?.reason
    }.getOrNull()
    return when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Vom System beendet: zu wenig Arbeitsspeicher"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "App von Hand oder durch die Akku-Verwaltung beendet"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> "App abgestürzt"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Vom System beendet: zu hoher Verbrauch"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "Berechtigung geändert"
        else -> "Vom System beendet"
    }
}

enum class Transport(val title: String) { WALK("Gehen"), RUN("Laufen"), BIKE("Rad"), CAR("Auto oder Bahn"), PLANE("Flugzeug") }
data class TransportSum(val mode: Transport, val metres: Double, val seconds: Long)

/**
 * How the way was made. Steps tell walking from rolling; without a step counter speed alone decides.
 * A rolling stretch is judged as a whole, so a car at a red light stays a car.
 */
fun transport(fixes: List<Fix>): List<TransportSum> {
    class Window(var ms: Long = 0, var metres: Double = 0.0, var steps: Int = 0, var counted: Boolean = false) {
        val speed get() = metres / (ms / 1000.0)
        var rolls = false
        fun judge() { rolls = if (counted) !(steps * 60_000.0 / ms >= 50 && speed < 5) else speed >= 2.2 }
    }
    val windows = mutableListOf<Window>()
    var open = Window()
    fun close() { if (open.ms >= 10_000) windows += open.also { it.judge() }; open = Window() }
    fixes.zipWithNext { a, b ->
        val ms = b.time - a.time
        val metres = a.distance(b)
        if (ms <= 0 || metres / (ms / 1000.0) < 0.5) { if (b.time - a.time > 300_000L) close(); return@zipWithNext }
        open.ms += ms
        open.metres += metres
        b.steps?.let { open.steps += it; open.counted = true }
        if (open.ms >= 60_000) close()
    }
    close()
    fun runs() = buildList<MutableList<Window>> {
        windows.forEach { if (lastOrNull()?.last()?.rolls == it.rolls) last() += it else add(mutableListOf(it)) }
    }
    // Slow traffic between two rolling stretches is no walk, unless steps were counted.
    runs().let { all ->
        all.forEachIndexed { i, run ->
            if (i in 1 until all.lastIndex && !run[0].rolls && run.none { it.counted } && run.sumOf { it.ms } < 180_000) run.forEach { it.rolls = true }
        }
    }
    val sums = Transport.entries.associateWith { doubleArrayOf(0.0, 0.0) }
    fun add(mode: Transport, w: Window) { sums.getValue(mode).let { it[0] += w.metres; it[1] += w.ms / 1000.0 } }
    runs().forEach { run ->
        if (!run[0].rolls) run.forEach { add(if (it.speed >= 2.2) Transport.RUN else Transport.WALK, it) }
        else {
            val fast = run.map { it.speed }.sorted().let { it[(it.size * 9 / 10).coerceAtMost(it.lastIndex)] }
            val mean = run.sumOf { it.metres } / (run.sumOf { it.ms } / 1000.0)
            val mode = if (fast > 200 / 3.6) Transport.PLANE else if (fast >= 9.7 || mean >= 7) Transport.CAR else Transport.BIKE
            run.forEach { add(mode, it) }
        }
    }
    return sums.filter { it.value[0] >= 50 }.map { TransportSum(it.key, it.value[0], it.value[1].toLong()) }.sortedByDescending { it.metres }
}
