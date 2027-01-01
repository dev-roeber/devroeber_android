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
    /** Asks after an hour at one place whether the recording should go on. */
    var reminder: Boolean
        get() = prefs.getBoolean("reminder", true)
        set(value) = prefs.edit().putBoolean("reminder", value).apply()
    /** After a recording was ended by hand the app stays quiet for a while. */
    var asked: Long
        get() = prefs.getLong("asked", 0L)
        set(value) = prefs.edit().putLong("asked", value).apply()
    var stopped: Long
        get() = prefs.getLong("stopped", 0L)
        set(value) = prefs.edit().putLong("stopped", value).apply()
}

/**
 * Tells standing still from moving. GPS wanders by many metres in a room; none of that is a way.
 * Same rule as the iOS app. While [still] the place in [anchor] is stored, so a slow walk loses nothing:
 * its way is measured from there. After three minutes GPS may pause ([resting]). Times come from the monotonic clock.
 */
class Rest {
    companion object {
        const val AFTER_MS = 180_000L
        const val SILENT_MS = 300_000L
        const val SECONDS = 60
        const val SECONDS_WITHOUT_SENSOR = 30
        /** An automatically started recording ends after this time without movement. */
        const val END_MS = 1_200_000L
        /** After this time at one place the app asks whether a recording was forgotten. */
        const val FORGOTTEN_MS = 3_600_000L
        const val STILL_MS = 60_000L
        const val WALK = 0.35
        const val FAST = 3.0
        const val VAGUE = 25f
        /** Assumed error of a speed that comes without one. */
        const val SPEED_ERROR = 1f
        /** So many steps since the kept place mean walking, fewer may be a phone that was picked up. */
        const val STEPS = 8
    }

    var resting = false; private set
    /** A recording begins at a standstill. */
    var still = true; private set
    /** Where the phone stands, or the last place from which it clearly got away. */
    var anchor: Fix? = null; private set
    /** When the phone was last seen at the kept place. */
    var seen: Fix? = null; private set
    private var since = 0L
    /** Since when it stands, not reset by a phone that is only picked up. */
    private var stood = 0L
    private var at = 0L
    private var outside = 0
    private var sure = 0.0
    private var walked = 0

    /** The last position was away from the kept place, the next one decides. */
    val leaving get() = outside > 0

    fun idle(now: Long) = now - since

    fun standing(now: Long) = now - if (still) stood else since

    /** A speed measured indoors, where the place is vague too, proves nothing. */
    private fun goes(fix: Fix) = sure >= WALK && fix.accuracy <= VAGUE

    /** Least distance to the point before. Without a sure speed a step inside the error of GPS is no way. */
    fun spacing(fix: Fix): Float = if (still) 1f else if (goes(fix)) 0f else fix.accuracy

    /** Movement felt by the motion sensor: GPS runs at full speed again, the kept place stays until the phone has left it. */
    fun wake(now: Long) { resting = false; since = now }

    /** The start, or the end of a pause. */
    fun begin(now: Long) { wake(now); stood = now; still = true; anchor = null; seen = null; outside = 0; sure = 0.0; walked = 0; at = now }

    /** [speedError] as GPS reports it, [steps] since the position before. True when the phone has just left its place. */
    fun add(fix: Fix, now: Long, speedError: Float? = null, steps: Int? = null): Boolean {
        val late = now - at > 20_000L
        // Smoothed over ten seconds, however often GPS reports.
        val share = 1 - kotlin.math.exp(-(now - at).coerceAtLeast(0) / 10_000.0)
        at = now
        sure += share * (((fix.speed ?: 0f) - (speedError ?: SPEED_ERROR)).coerceAtLeast(0f) - sure)
        walked += steps ?: 0
        val from = anchor ?: run { anchor = fix; seen = fix; return false }
        val away = haversineMetres(from.lat, from.lon, fix.lat, fix.lon)
        val both = from.accuracy + fix.accuracy
        val beyond = away > maxOf(10f, both)
        val goes = goes(fix)
        if (!still) {
            // A place that only wanders does not keep the recording in motion: that takes steps, or twice the distance where none are counted.
            val onward = beyond && walked >= STEPS || steps == null && away > 2 * maxOf(10f, both) || away > maxOf(50f, 2 * both)
            if (onward || goes) { since = now; if (beyond) { anchor = fix; walked = 0 } }
            else if (now - since >= STILL_MS) { still = true; stood = since; outside = 0; walked = 0; anchor = fix; seen = fix }
            return false
        }
        val left = beyond && (goes || walked >= STEPS) || away > maxOf(50f, 2 * both)
        val fast = sure >= FAST && away > maxOf(5f, fix.accuracy)
        outside = if (left || fast) outside + 1 else 0
        if (fast || outside >= 2 || outside == 1 && late) {
            still = false; resting = false; since = now; outside = 0; walked = 0; anchor = fix
            return true
        }
        // Perhaps on the way: the next position should come soon.
        if (outside == 1) wake(now) else { seen = fix; if (!beyond) walked = 0 }
        if (now - since >= AFTER_MS) resting = true
        return false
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
