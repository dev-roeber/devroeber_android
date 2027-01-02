package de.roeber.lh2gpx

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.*
import android.net.ConnectivityManager
import android.net.Network
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import androidx.core.location.altitude.AltitudeConverterCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/** The running recording. Survives the end of the process, so that it can be continued. */
data class Session(val track: String, val owner: String, val profile: Profile, val seconds: Int, val started: Long, val auto: Boolean = false,
                   /** When the owner paused it, 0 while it runs. */ val paused: Long = 0, /** Milliseconds of earlier pauses. */ val rested: Long = 0) {
    /** Seconds without the pauses. */
    fun elapsed(now: Long): Long = ((if (paused > 0) paused else now) - started - rested).coerceAtLeast(0) / 1000

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("session", Context.MODE_PRIVATE)

        fun load(context: Context): Session? = prefs(context).run {
            val track = getString("track", null) ?: return null
            Session(track, getString("owner", null) ?: return null,
                Profile.entries.firstOrNull { it.name == getString("profile", null) } ?: Profile.NORMAL,
                getInt("seconds", 10), getLong("started", 0L), getBoolean("auto", false), getLong("paused", 0L), getLong("rested", 0L))
        }

        fun save(context: Context, session: Session) = prefs(context).edit()
            .putString("track", session.track).putString("owner", session.owner)
            .putString("profile", session.profile.name).putInt("seconds", session.seconds)
            .putLong("started", session.started).putBoolean("auto", session.auto)
            .putLong("paused", session.paused).putLong("rested", session.rested).commit()

        fun clear(context: Context) = prefs(context).edit().clear().commit()
    }
}

class Recorder : Service(), LocationListener {
    companion object {
        val active = MutableStateFlow(false)
        val paused = MutableStateFlow(false)
        val message = MutableStateFlow("Bereit zur Aufnahme")
        val liveStatus = MutableStateFlow("")
        val version = MutableStateFlow(0)
        /** The recording that runs or rests at the moment, for the clock on the screen. */
        val running = MutableStateFlow<Session?>(null)

        /** The phone stands at one place. */
        val standing = MutableStateFlow(false)
        /** A recording its owner has just ended, until the app has shown it. */
        val ended = MutableStateFlow<String?>(null)

        private const val CHANNEL = "tracking"
        private const val ALERTS = "alerts"
        private const val OFFERS = "offers"
        private const val RUNNING_ID = 1
        private const val ALERT_ID = 2
        private const val OFFER_ID = 3
        private const val LAP_ID = 4
        private const val LAPS = "laps"
        private const val REMINDER_ID = 5
        private const val REMINDERS = "reminders"
        private const val CHECK_MS = 60_000L
        /** Same limit as the iOS app. */
        const val RESUME_MS = 12 * 3_600_000L

        fun permitted(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        /** Without this permission Android refuses GPS to a recording that starts without the app being open. */
        fun backgroundPermitted(context: Context) = permitted(context) && (Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED)

        fun start(context: Context, profile: Profile, seconds: Int) {
            if (!permitted(context)) { message.value = "Bitte genauen Standort erlauben"; return }
            launch(context, starter(context, profile, seconds))
        }

        private fun starter(context: Context, profile: Profile, seconds: Int) = Intent(context, Recorder::class.java).setAction("start")
            .putExtra("profile", profile.name).putExtra("seconds", seconds)

        /** The profile chosen in the app; ends by itself when the owner has arrived. */
        private fun chosen(context: Context): Intent {
            val prefs = context.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)
            val profile = Profile.entries.getOrElse(prefs.getInt("profile", 1)) { Profile.NORMAL }
            return starter(context, profile, if (profile == Profile.INDIVIDUAL) prefs.getInt("own_seconds", 10) else profile.seconds).putExtra("auto", true)
        }

        fun startChosen(context: Context) = launch(context, chosen(context))

        fun offer(context: Context, title: String) {
            channels(context)
            val go = PendingIntent.getForegroundService(context, 6, chosen(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            notify(context, OFFER_ID, NotificationCompat.Builder(context, OFFERS)
                .setSmallIcon(R.drawable.ic_stat_route)
                .setContentTitle(title).setContentText("Weg aufzeichnen? Endet nach 20 Min. an einem Ort von selbst.")
                .setPriority(NotificationCompat.PRIORITY_HIGH).setTimeoutAfter(900_000)
                .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(openApp(context))
                .addAction(android.R.drawable.ic_media_play, "Aufnahme starten", go).build())
        }

        fun withdrawOffer(context: Context) { context.getSystemService(NotificationManager::class.java)?.cancel(OFFER_ID) }

        fun stop(context: Context) {
            if (active.value) context.startService(Intent(context, Recorder::class.java).setAction("stop"))
        }

        fun pause(context: Context, on: Boolean) {
            if (active.value) context.startService(Intent(context, Recorder::class.java).setAction(if (on) "pause" else "continue"))
        }

        /** Tells a running recording that live sending was switched on or off. */
        fun liveChanged(context: Context) {
            if (active.value) context.startService(Intent(context, Recorder::class.java).setAction("live"))
        }

        /** Continues a recording that Android ended. Asks by notification where Android does not allow it. */
        fun resume(context: Context, visible: Boolean) {
            val waiting = Session.load(context)
            if (active.value || waiting == null) return
            val tracks = Tracks.get(context, waiting.owner)
            val last = waiting.paused.takeIf { it > 0 } ?: runCatching { tracks.latest(waiting.track)?.time }.getOrNull() ?: waiting.started
            if (System.currentTimeMillis() - last > RESUME_MS) { // forgotten rather than interrupted
                runCatching { if (waiting.paused == 0L) tracks.gap(waiting.track, Gap(last, 0L, exitCause(context, last))); tracks.finish(waiting.track) }
                Session.clear(context)
                Background.recordingEnded(context)
                return
            }
            val allowed = if (visible) permitted(context) else backgroundPermitted(context)
            if (!allowed || !launch(context, Intent(context, Recorder::class.java).setAction("resume"))) interrupted(context)
        }

        private fun launch(context: Context, intent: Intent): Boolean = try {
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (_: RuntimeException) { // background start refused by Android 12 and later
            message.value = "Android hat den Start verhindert. Bitte App öffnen."
            false
        }

        private fun channels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "GPS-Aufnahme", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(ALERTS, "Unterbrochene Aufnahme", NotificationManager.IMPORTANCE_HIGH))
            manager.createNotificationChannel(NotificationChannel(LAPS, "Jeder Kilometer", NotificationManager.IMPORTANCE_DEFAULT))
            manager.createNotificationChannel(NotificationChannel(REMINDERS, "Vergessene Aufnahme", NotificationManager.IMPORTANCE_DEFAULT))
            manager.createNotificationChannel(NotificationChannel(OFFERS, "Aufnahme vorschlagen", NotificationManager.IMPORTANCE_HIGH))
        }

        private fun openApp(context: Context) = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun interrupted(context: Context) {
            channels(context)
            message.value = "Aufnahme unterbrochen. Zum Fortsetzen App öffnen."
            Session.load(context)?.let { Notices.add(context, Notice("recording:${it.track}", "Aufnahme unterbrochen",
                "Begonnen um ${formatClock(it.started)}. Zum Fortsetzen die App öffnen.", "track=${it.track}", System.currentTimeMillis())) }
            notify(context, ALERT_ID, NotificationCompat.Builder(context, ALERTS)
                .setSmallIcon(R.drawable.ic_stat_route)
                .setContentTitle("Aufnahme unterbrochen")
                .setContentText("Tippe hier, um die Aufnahme fortzusetzen.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true).setAutoCancel(true).setContentIntent(openApp(context)).build())
        }

        private fun notify(context: Context, id: Int, notification: Notification) {
            try { context.getSystemService(NotificationManager::class.java)?.notify(id, notification) }
            catch (_: SecurityException) { /* notifications switched off */ }
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var manager: LocationManager
    private var sender: LiveSender? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // Used on the recording thread only.
    private var session: Session? = null
    private var db: Tracks? = null
    private lateinit var filter: FixFilter
    private var summary = Summary()
    private var laps = Laps(1000.0)
    private var points = 0
    /** Number of pauses so far, see [Fix.part]. */
    private var part = 0
    private val unsaved = ArrayDeque<Fix>()
    private val rest = Rest()
    /** Steps since the last stored point. */
    private var walked: Int? = null
    /** A position away from the kept place that the next one has to confirm. */
    private var outside: Fix? = null
    private lateinit var sensors: MotionSensors
    private var saving = false
    private var stored = 0L
    private var cause: String? = null
    private var reminded = false
    private var lastSignal = 0L
    private var lastNotified = 0L

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        manager = requireNotNull(getSystemService(LocationManager::class.java))
        thread = HandlerThread("recorder").apply { start() }
        handler = Handler(thread.looper)
        sensors = MotionSensors(this, handler) { awake() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "stop" -> { finish("Aufnahme beendet", byHand = true); return START_NOT_STICKY }
            // A late tap after Android ended the process falls through: the recording goes on first.
            "live" -> if (active.value) { handler.post { applyLive() }; return START_STICKY }
            "pause" -> if (active.value) { handler.post { hold(true) }; return START_STICKY }
            "continue" -> if (active.value) { handler.post { hold(false) }; return START_STICKY }
        }
        // Android expects the notification right after every start, even when nothing else is possible.
        val waiting = Session.load(this)
        if (!foreground(notification("Warte auf GPS …", waiting))) {
            if (waiting != null) interrupted(this) else message.value = "Aufnahme konnte nicht starten. Standortfreigabe prüfen."
            stopSelf()
            return START_NOT_STICKY
        }
        if (active.value) return START_STICKY
        if (!permitted(this)) {
            message.value = "Bitte genauen Standort erlauben"
            stopSelf()
            return START_NOT_STICKY
        }
        val next = if (intent?.action == "start") {
            val profile = Profile.entries.firstOrNull { it.name == intent.getStringExtra("profile") } ?: Profile.NORMAL
            Session(UUID.randomUUID().toString(), Web.workspace(this), profile,
                intent.getIntExtra("seconds", profile.seconds).coerceIn(1, 300), System.currentTimeMillis(), intent.getBooleanExtra("auto", false))
        } else waiting
        if (next == null) { stopSelf(); return START_NOT_STICKY }
        Session.save(this, next)
        active.value = true
        running.value = next
        paused.value = next.paused > 0
        message.value = if (next.paused > 0) "Pausiert" else "Warte auf GPS …"
        getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID)
        withdrawOffer(this)
        // The processor may otherwise sleep between a measurement and its storage or sending.
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lh2gpx:recording")
            ?.apply { setReferenceCounted(false); if (next.paused == 0L) acquire() }
        Background.watch(this)
        handler.post { begin(next); Widgets.refresh(this) }
        return START_STICKY
    }

    private fun foreground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(this, RUNNING_ID, notification,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        true
    } catch (_: RuntimeException) { false }

    private fun begin(next: Session) {
        session = next
        val tracks = Tracks.get(this, next.owner)
        db = tracks
        val earlier = runCatching { tracks.read(next.track) }.getOrDefault(emptyList())
        summary = Summary.of(earlier)
        laps = Laps.of(earlier)
        points = earlier.size
        filter = FixFilter(next.seconds, next.profile.metres, earlier.lastOrNull())
        part = runCatching { tracks.gaps(next.track).count { it.paused } }.getOrDefault(0)
        runCatching { tracks.finishAll(except = next.track) }
        lastSignal = SystemClock.elapsedRealtime()
        rest.begin(lastSignal)
        saving = next.profile != Profile.PRECISION && Options(this).battery
        stored = earlier.lastOrNull()?.time ?: 0L
        cause = if (stored > 0) exitCause(this, stored) else null
        Guide.load(this)
        sensors.countSteps(Options(this).transport)
        if (next.auto && stored == 0L) Notices.add(this, Notice("autostart:${next.track}", "Aufnahme automatisch gestartet",
            "Um ${formatClock(next.started)}. Endet nach 20 Min. an einem Ort von selbst.", "track=${next.track}", next.started))
        else Notices.mark(this, listOf("recording:${next.track}"))
        sender = LiveSender(this, tracks, next.profile.liveSeconds) { text -> handler.post { if (session != null) { liveStatus.value = text; show(true) } } }.also { it.start() }
        applyLive()
        request()
        handler.postDelayed(check, CHECK_MS)
    }

    /** At rest GPS pauses for up to a minute. The motion sensor, or the next position, brings back the full rate. */
    private fun interval(): Int {
        val seconds = session?.seconds ?: 10
        return if (rest.resting && saving) maxOf(seconds, if (sensors.wakes) Rest.SECONDS else Rest.SECONDS_WITHOUT_SENSOR) else seconds
    }

    private fun pace() {
        if (rest.resting) sensors.arm()
        if (filter.interval != interval()) request()
    }

    private fun awake() {
        if (session == null) return
        rest.wake(SystemClock.elapsedRealtime())
        pace()
    }

    /** The owner takes a break: no positions, no time, no distance, and next to no battery. */
    private fun hold(on: Boolean) {
        val current = session ?: return
        val tracks = db ?: return
        val now = System.currentTimeMillis()
        if (on == current.paused > 0) return
        if (on) {
            store()
            manager.removeUpdates(this)
            sensors.stop()
            part++
            runCatching { tracks.gap(current.track, Gap(now, 0L, Gap.PAUSED)) }
            change(current.copy(paused = now))
            message.value = "Pausiert"
            wakeLock?.let { if (it.isHeld) it.release() }
        } else {
            runCatching { tracks.gap(current.track, Gap(current.paused, now, Gap.PAUSED)) }
            change(current.copy(paused = 0, rested = current.rested + (now - current.paused).coerceAtLeast(0)))
            message.value = "Warte auf GPS …"
            wakeLock?.acquire()
            lastSignal = SystemClock.elapsedRealtime()
            rest.begin(lastSignal)
            outside = null
            filter.last = null
            stored = now // the pause itself is no gap
            cause = null
            sensors.countSteps(Options(this).transport)
            request()
        }
        paused.value = on
        standing.value = false
        version.value++
        Widgets.refresh(this)
        show(true)
    }

    private fun change(next: Session) { session = next; running.value = next; Session.save(this, next) }

    private fun request() {
        if (session?.paused != 0L) return
        val seconds = interval()
        filter.interval = seconds
        try {
            manager.removeUpdates(this)
            val providers = manager.allProviders
            if (LocationManager.GPS_PROVIDER in providers)
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, seconds * 1000L, 0f, this, thread.looper)
            // Indoors or in a tunnel: accepted only while GPS is silent and only when precise enough.
            val fallback = if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else LocationManager.NETWORK_PROVIDER
            if (fallback in providers)
                manager.requestLocationUpdates(fallback, maxOf(10, seconds) * 1000L, 0f, this, thread.looper)
            if (LocationManager.GPS_PROVIDER !in providers || !manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
                message.value = "Standort ist ausgeschaltet. Aufnahme wartet."
        } catch (_: SecurityException) {
            message.value = "Standortfreigabe fehlt. Aufnahme wartet."
        } catch (_: RuntimeException) {
            message.value = "GPS nicht verfügbar. Aufnahme wartet."
        }
    }

    /** Some devices silently stop delivering positions; asking again brings them back. */
    private val check = object : Runnable {
        override fun run() {
            val current = session ?: return
            val now = SystemClock.elapsedRealtime()
            if (current.paused > 0) {
                if (System.currentTimeMillis() - current.paused > RESUME_MS) finish("Nach 12 Stunden Pause beendet")
                else handler.postDelayed(this, CHECK_MS * 5)
                return
            }
            val silent = now - lastSignal
            if (silent > maxOf(90_000L, interval() * 4000L)) {
                rest.silent(now)
                sensors.arm()
                request()
                val slowed = Build.VERSION.SDK_INT >= 28 && getSystemService(PowerManager::class.java)
                    ?.let { it.isPowerSaveMode && it.locationPowerSaveMode != PowerManager.LOCATION_MODE_NO_CHANGE } == true
                val enabled = runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
                val (why, text) = when {
                    !permitted(this@Recorder) -> "Standortfreigabe fehlte" to "Standortfreigabe fehlt. Aufnahme wartet."
                    !enabled -> "Standort war ausgeschaltet" to "Standort ist ausgeschaltet. Aufnahme wartet."
                    slowed -> "Energiesparmodus bremste GPS" to "Energiesparmodus bremst GPS. Bitte ausschalten."
                    else -> Gap.NO_GPS to "Kein GPS-Empfang seit ${silent / 60_000} Min."
                }
                if (cause == null || cause == Gap.NO_GPS) cause = why
                message.value = text
                show(true)
            }
            store()
            if (current.auto && rest.idle(now) >= Rest.END_MS) { finish("Automatisch beendet nach 20 Min. an einem Ort"); return }
            if (current.auto && rest.idle(now) >= Rest.AFTER_MS) sensors.arm()
            if (!current.auto && !reminded && rest.standing(now) >= Rest.FORGOTTEN_MS && Options(this@Recorder).reminder) { reminded = true; remind() }
            handler.postDelayed(this, CHECK_MS)
        }
    }

    private fun stopIntent() = PendingIntent.getService(this, 0, Intent(this, Recorder::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)

    private fun remind() = notify(this, REMINDER_ID, NotificationCompat.Builder(this, REMINDERS).setSmallIcon(R.drawable.ic_stat_route)
        .setContentTitle("Läuft die Aufnahme noch?").setContentText("Seit 60 Min. am selben Ort.")
        .setAutoCancel(true).setContentIntent(openApp(this)).addAction(android.R.drawable.ic_delete, "Beenden", stopIntent()).build())

    private fun applyLive() {
        val current = session ?: return
        val tracks = db ?: return
        val on = !current.auto && runCatching { Web(this).run { linked() && liveSendEnabled() } }.getOrDefault(false)
        runCatching { if (on) tracks.liveFromNow(current.track) else tracks.liveOff() }
        sender?.enabled(on)
        show(true)
    }

    override fun onLocationChanged(location: Location) {
        if (session?.paused != 0L || !location.hasAccuracy()) return
        lastSignal = SystemClock.elapsedRealtime()
        val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        val fix = Fix(location.time, location.latitude, location.longitude, location.accuracy,
            speed = if (location.hasSpeed()) location.speed.takeIf { it.isFinite() && it >= 0 } else null)
        if (!filter.usable(fix, age, lastSignal, location.provider == LocationManager.GPS_PROVIDER)) return
        val guided = Guide.moved(this, fix)
        guided?.let { Guide.buzz(this, it); show(true) }
        val steps = sensors.takeSteps()
        if (steps != null) walked = (walked ?: 0) + steps
        val stood = rest.seen
        val left = rest.add(fix, lastSignal, if (Build.VERSION.SDK_INT >= 26 && location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null, steps)
        pace()
        standing.value = rest.still
        if (left && reminded) { reminded = false; getSystemService(NotificationManager::class.java)?.cancel(REMINDER_ID) }
        val before = filter.last
        // The standstill ends where and when it was last seen; otherwise its minutes would count as part of the way.
        // The position before was already on the way, it only waited for this one to confirm it.
        val first = outside.takeIf { left }
        outside = fix.takeIf { rest.still && rest.leaving }?.let { it.copy(altitude = seaLevel(location), part = part) }
        if (left && stood != null && before != null && stood.time > before.time) {
            val end = before.copy(time = stood.time, accuracy = stood.accuracy, speed = 0f, steps = null, part = part)
            filter.last = end
            unsaved.addLast(end)
        }
        if (first != null && filter.spaced(first, rest.spacing(first))) unsaved.addLast(first)
        val place = rest.anchor?.takeIf { rest.still }
        val kept = if (place == null) fix else fix.copy(lat = place.lat, lon = place.lon, speed = 0f)
        if (!filter.spaced(kept, rest.spacing(fix))) return
        unsaved.addLast(kept.copy(altitude = seaLevel(location), steps = walked, part = part))
        walked = null
        store()
    }

    override fun onLocationChanged(locations: MutableList<Location>) = locations.forEach(::onLocationChanged)

    /** Android measures heights above the ellipsoid, about 45 m too high in Germany. */
    private fun seaLevel(location: Location): Double? {
        if (!location.hasAltitude()) return null
        return try {
            if (!LocationCompat.hasMslAltitude(location)) AltitudeConverterCompat.addMslAltitudeToLocation(this, location)
            LocationCompat.getMslAltitudeMeters(location).takeIf { it.isFinite() }
        } catch (_: Exception) { null } // the website then fills in the terrain height
    }

    /** A full or busy storage pauses the saving, never the recording. */
    private fun store() {
        val current = session ?: return
        val tracks = db ?: return
        val live = sender?.on == true
        while (unsaved.isNotEmpty()) {
            val fix = unsaved.first()
            val probe = summary.copy()
            val step = probe.add(fix)
            try {
                tracks.append(current.track, fix, step.metres, step.climb, live)
                if (stored > 0 && fix.time - stored > Gap.FROM_MS) tracks.gap(current.track, Gap(stored, fix.time, cause ?: Gap.NO_GPS))
            }
            catch (_: Exception) {
                message.value = "Speicher voll oder gesperrt · ${unsaved.size} Punkte warten"
                show(true)
                return
            }
            summary = probe
            if (laps.add(step.metres, (fix.time - stored) / 1000.0) && Options(this).laps) lap(current)
            stored = fix.time
            cause = null
            points++
            unsaved.removeFirst()
            message.value = "Gespeichert · ±${fix.accuracy.toInt()} m" + (fix.altitude?.let { " · ${it.toInt()} m" } ?: "")
            version.value++
        }
        sender?.wake()
        Widgets.refresh(this, now = false)
        show(false)
    }

    private fun lap(current: Session) {
        val unit = if (laps.length > 1000) "mi" else "km"
        notify(this, LAP_ID, NotificationCompat.Builder(this, LAPS).setSmallIcon(R.drawable.ic_stat_route)
            .setContentTitle("${laps.count} $unit geschafft")
            .setContentText("Letzter $unit ${stopwatch(laps.last ?: 0)} · ${stopwatch(current.elapsed(System.currentTimeMillis()))} unterwegs")
            .setAutoCancel(true).setTimeoutAfter(60_000).setContentIntent(openApp(this)).build())
    }

    private fun show(force: Boolean) {
        val current = session ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotified < 5000) return
        lastNotified = now
        val text = buildString {
            if (current.paused > 0) append("Pausiert seit ${formatClock(current.paused)} · ")
            Guide.state.value?.takeIf { it.moving }?.let { append(it.text).append(" · ") }
            if (points > 0) append(formatDistance(summary.metres)).append(" · ").append(laps.last?.let { "Letzter ${if (laps.length > 1000) "mi" else "km"} ${stopwatch(it)}" } ?: "$points Punkte") else append(message.value)
            liveStatus.value.takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
        }
        notify(this, RUNNING_ID, notification(text, current))
    }

    private fun notification(text: String, current: Session?): Notification {
        val held = (current?.paused ?: 0) > 0
        val toggle = PendingIntent.getService(this, if (held) 8 else 7, Intent(this, Recorder::class.java).setAction(if (held) "continue" else "pause"), PendingIntent.FLAG_IMMUTABLE)
        val stop = stopIntent()
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(if (held) "LH2GPX · Aufnahme pausiert" else "LH2GPX · Aufnahme läuft")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_route)
            .setContentIntent(openApp(this))
            .setWhen((current?.started ?: System.currentTimeMillis()) + (current?.rested ?: 0)).setUsesChronometer(!held).setShowWhen(!held)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(true).setShortCriticalText(if (held) "Pause" else formatDistance(summary.metres))
            .apply {
                // The bar fills up to the next full kilometre.
                val share = (laps.share * 1000).toInt().coerceIn(0, 1000)
                if (Build.VERSION.SDK_INT >= 36) setStyle(NotificationCompat.ProgressStyle().setProgressSegments(listOf(NotificationCompat.ProgressStyle.Segment(1000).setColor(0xFF1F7A45.toInt()))).setProgress(share))
                else if (points > 1) setProgress(1000, share, false)
            }
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(if (held) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause, if (held) "Weiter" else "Pause", toggle)
            .addAction(android.R.drawable.ic_delete, "Beenden", stop)
            .build()
    }

    /** Ends the recording on purpose. Everything else that ends the service counts as an interruption. */
    private fun finish(text: String, byHand: Boolean = false) {
        handler.post {
            store()
            val current = session ?: Session.load(this)
            session = null
            handler.removeCallbacks(check)
            manager.removeUpdates(this)
            Session.clear(this)
            if (current != null) runCatching {
                val tracks = Tracks.get(this, current.owner)
                val now = System.currentTimeMillis()
                if (current.auto && !byHand && summary.metres < AutoStart.LEAST_METRES) { // a few steps at home are no recording
                    tracks.delete(current.track)
                    Notices.mark(this, listOf("autostart:${current.track}"), dismissed = true)
                } else {
                    if (!current.auto && current.paused == 0L && stored > 0 && now - stored > Gap.FROM_MS) tracks.gap(current.track, Gap(stored, now, cause ?: Gap.NO_GPS))
                    tracks.finish(current.track)
                }
                // Ended during a pause: it lasts until now, but after the last point it takes no time away.
                if (current.paused > 0) tracks.gap(current.track, Gap(current.paused, now, Gap.PAUSED))
                Notices.mark(this, listOf("recording:${current.track}"))
            }
            Guide.ended(this)
            if (byHand && points > 1) ended.value = current?.track
            getSystemService(NotificationManager::class.java)?.cancel(REMINDER_ID)
            if (byHand) Options(this).stopped = System.currentTimeMillis()
            message.value = if (unsaved.isEmpty()) text else "$text · ${unsaved.size} Punkte nicht gespeichert"
            Background.recordingEnded(this)
            Widgets.refresh(this)
            stopSelf()
        }
    }

    override fun onProviderDisabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) { message.value = "Standort ist ausgeschaltet. Aufnahme wartet."; show(true) }
    }
    override fun onProviderEnabled(provider: String) {
        if (provider == LocationManager.GPS_PROVIDER) { message.value = "Warte auf GPS …"; show(true) }
    }
    @Deprecated("Legacy Android callback")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        active.value = false
        running.value = null
        paused.value = false
        standing.value = false
        liveStatus.value = ""
        manager.removeUpdates(this)
        handler.removeCallbacksAndMessages(null)
        sensors.stop()
        thread.quitSafely()
        sender?.stop()
        wakeLock?.let { if (it.isHeld) it.release() }
        version.value++
        super.onDestroy()
    }
}

/** Sends waiting points of the local recording to the web account, with pauses that grow while it fails. */
class LiveSender(
    private val context: Context,
    private val tracks: Tracks,
    private val seconds: Int,
    private val report: (String) -> Unit
) {
    @Volatile var on = false; private set
    private val thread = HandlerThread("live").apply { start() }
    private val handler = Handler(thread.looper)
    private var pause = 0L
    private var next = 0L
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { handler.post { pause = 0; next = 0; run() } }
    }

    fun start() { runCatching { connectivity?.registerDefaultNetworkCallback(network) } }

    fun enabled(value: Boolean) {
        on = value
        report(if (value) "Live aktiv" else "")
        if (value) wake()
    }

    fun wake() { if (on) handler.post { run() } }

    private fun run() {
        handler.removeCallbacks(again)
        if (!on) return
        val now = SystemClock.elapsedRealtime()
        if (now < next) { handler.postDelayed(again, next - now); return }
        val result = Live.send(context, tracks)
        pause = result.pause(pause)
        val wait = if (pause > 0) pause else seconds * 1000L
        next = SystemClock.elapsedRealtime() + wait
        if (!on) return
        report(result.text)
        if (result.waiting > 0) handler.postDelayed(again, wait)
    }

    private val again = Runnable { run() }

    fun stop() {
        on = false
        runCatching { connectivity?.unregisterNetworkCallback(network) }
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
    }
}

object Live {
    data class Result(val text: String, val waiting: Int, val problem: Problem? = null, val retryAfter: Int? = null) {
        fun pause(before: Long): Long = when (problem) {
            null -> 0L
            Problem.NETWORK -> (before * 2).coerceIn(10_000L, 120_000L)
            Problem.LIMIT -> maxOf((retryAfter ?: 30) * 1000L, (before * 2).coerceIn(15_000L, 120_000L))
            Problem.REFUSED -> 300_000L // the owner may allow it on the website in the meantime
        }
    }
    enum class Problem { NETWORK, LIMIT, REFUSED }

    private val lock = Any()

    /** Sends everything that is waiting. A failure keeps all unconfirmed points. */
    fun send(context: Context, tracks: Tracks, web: Web = Web(context)): Result = synchronized(lock) {
        try {
            if (!web.linked() || !web.liveSendEnabled()) return Result("", 0)
            if (web.wlanOnly() && !web.isWifiConnected()) {
                val waiting = tracks.liveWaiting()
                return Result(if (waiting > 0) "$waiting Punkte warten auf WLAN" else "Live wartet auf WLAN", waiting, Problem.NETWORK)
            }
            while (true) {
                val (track, fixes) = tracks.nextLive() ?: break
                try { web.sendLive(track, fixes) }
                catch (e: WebError) {
                    // One unusable package must not block everything behind it. It stays in the recording.
                    if (e.status != 422) throw e
                }
                tracks.liveSent(track, fixes.last().time)
            }
            Result("Live bestätigt ${formatClock(System.currentTimeMillis())}", 0)
        } catch (e: WebError) {
            val waiting = tracks.liveWaiting()
            when (e.status) {
                429 -> Result("Server-Limit · $waiting Punkte warten", waiting, Problem.LIMIT, e.retryAfterSeconds)
                401, 403 -> Result("Live auf der Website unter „Geräte verwalten“ erlauben", waiting, Problem.REFUSED)
                413 -> Result("Webkonto-Speicher voll · $waiting Punkte warten", waiting, Problem.REFUSED)
                404 -> Result(formatApiError(e.status), waiting, Problem.REFUSED)
                else -> Result("Server nicht erreichbar · $waiting Punkte warten", waiting, Problem.NETWORK)
            }
        } catch (_: Exception) {
            val waiting = runCatching { tracks.liveWaiting() }.getOrDefault(1)
            Result("Offline · $waiting Punkte warten", waiting.coerceAtLeast(1), Problem.NETWORK)
        }
    }
}
