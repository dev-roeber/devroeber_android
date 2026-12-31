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
data class Session(val track: String, val owner: String, val profile: Profile, val seconds: Int, val started: Long) {
    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("session", Context.MODE_PRIVATE)

        fun load(context: Context): Session? = prefs(context).run {
            val track = getString("track", null) ?: return null
            Session(track, getString("owner", null) ?: return null,
                Profile.entries.firstOrNull { it.name == getString("profile", null) } ?: Profile.NORMAL,
                getInt("seconds", 10), getLong("started", 0L))
        }

        fun save(context: Context, session: Session) = prefs(context).edit()
            .putString("track", session.track).putString("owner", session.owner)
            .putString("profile", session.profile.name).putInt("seconds", session.seconds)
            .putLong("started", session.started).commit()

        fun clear(context: Context) = prefs(context).edit().clear().commit()
    }
}

class Recorder : Service(), LocationListener {
    companion object {
        val active = MutableStateFlow(false)
        val message = MutableStateFlow("Bereit zur Aufnahme")
        val liveStatus = MutableStateFlow("")
        val version = MutableStateFlow(0)

        private const val CHANNEL = "tracking"
        private const val ALERTS = "alerts"
        private const val RUNNING_ID = 1
        private const val ALERT_ID = 2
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
            launch(context, Intent(context, Recorder::class.java).setAction("start")
                .putExtra("profile", profile.name).putExtra("seconds", seconds))
        }

        fun stop(context: Context) {
            if (active.value) context.startService(Intent(context, Recorder::class.java).setAction("stop"))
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
            val last = runCatching { tracks.latest(waiting.track)?.time }.getOrNull() ?: waiting.started
            if (System.currentTimeMillis() - last > RESUME_MS) { // forgotten rather than interrupted
                runCatching { tracks.finish(waiting.track) }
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
        }

        private fun openApp(context: Context) = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private fun interrupted(context: Context) {
            channels(context)
            message.value = "Aufnahme unterbrochen. Zum Fortsetzen App öffnen."
            notify(context, ALERT_ID, NotificationCompat.Builder(context, ALERTS)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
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
    private var points = 0
    private val unsaved = ArrayDeque<Fix>()
    private var lastSignal = 0L
    private var lastNotified = 0L

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        manager = requireNotNull(getSystemService(LocationManager::class.java))
        thread = HandlerThread("recorder").apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "stop" -> { finish("Aufnahme beendet"); return START_NOT_STICKY }
            "live" -> { handler.post { applyLive() }; return START_STICKY }
        }
        // Android expects the notification right after every start, even when nothing else is possible.
        val waiting = Session.load(this)
        if (!foreground(notification("Warte auf GPS …", waiting?.started ?: System.currentTimeMillis()))) {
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
                intent.getIntExtra("seconds", profile.seconds).coerceIn(1, 300), System.currentTimeMillis())
        } else waiting
        if (next == null) { stopSelf(); return START_NOT_STICKY }
        Session.save(this, next)
        active.value = true
        message.value = "Warte auf GPS …"
        getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID)
        // The processor may otherwise sleep between a measurement and its storage or sending.
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lh2gpx:recording")
            ?.apply { setReferenceCounted(false); acquire() }
        Background.watch(this)
        handler.post { begin(next) }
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
        points = earlier.size
        filter = FixFilter(next.seconds, next.profile.metres, earlier.lastOrNull())
        runCatching { tracks.finishAll(except = next.track) }
        lastSignal = SystemClock.elapsedRealtime()
        sender = LiveSender(this, tracks, next.profile.liveSeconds) { text -> handler.post { if (session != null) { liveStatus.value = text; show(true) } } }.also { it.start() }
        applyLive()
        request()
        handler.postDelayed(check, CHECK_MS)
    }

    private fun request() {
        val seconds = session?.seconds ?: return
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
            val seconds = session?.seconds ?: return
            val silent = SystemClock.elapsedRealtime() - lastSignal
            if (silent > maxOf(90_000L, seconds * 4000L)) {
                request()
                val saving = Build.VERSION.SDK_INT >= 28 && getSystemService(PowerManager::class.java)
                    ?.let { it.isPowerSaveMode && it.locationPowerSaveMode != PowerManager.LOCATION_MODE_NO_CHANGE } == true
                val enabled = runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
                message.value = when {
                    !permitted(this@Recorder) -> "Standortfreigabe fehlt. Aufnahme wartet."
                    !enabled -> "Standort ist ausgeschaltet. Aufnahme wartet."
                    saving -> "Energiesparmodus bremst GPS. Bitte ausschalten."
                    else -> "Kein GPS-Empfang seit ${silent / 60_000} Min."
                }
                show(true)
            }
            store()
            handler.postDelayed(this, CHECK_MS)
        }
    }

    private fun applyLive() {
        val current = session ?: return
        val tracks = db ?: return
        val on = runCatching { Web(this).run { linked() && liveSendEnabled() } }.getOrDefault(false)
        runCatching { if (on) tracks.liveFromNow(current.track) else tracks.liveOff() }
        sender?.enabled(on)
        show(true)
    }

    override fun onLocationChanged(location: Location) {
        if (session == null || !location.hasAccuracy()) return
        lastSignal = SystemClock.elapsedRealtime()
        val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        val fix = Fix(location.time, location.latitude, location.longitude, location.accuracy,
            speed = if (location.hasSpeed()) location.speed.takeIf { it.isFinite() && it >= 0 } else null)
        if (!filter.take(fix, age, lastSignal, location.provider == LocationManager.GPS_PROVIDER)) return
        unsaved.addLast(fix.copy(altitude = seaLevel(location)))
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
            try { tracks.append(current.track, fix, step.metres, step.climb, live) }
            catch (_: Exception) {
                message.value = "Speicher voll oder gesperrt · ${unsaved.size} Punkte warten"
                show(true)
                return
            }
            summary = probe
            points++
            unsaved.removeFirst()
            message.value = "Gespeichert · ±${fix.accuracy.toInt()} m" + (fix.altitude?.let { " · ${it.toInt()} m" } ?: "")
            version.value++
        }
        sender?.wake()
        show(false)
    }

    private fun show(force: Boolean) {
        val current = session ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotified < 5000) return
        lastNotified = now
        val text = buildString {
            if (points > 0) append(formatDistance(summary.metres)).append(" · ").append(points).append(" Punkte") else append(message.value)
            liveStatus.value.takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
        }
        notify(this, RUNNING_ID, notification(text, current.started))
    }

    private fun notification(text: String, started: Long): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, Recorder::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("LH2GPX · Aufnahme läuft")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(openApp(this))
            .setWhen(started).setUsesChronometer(true).setShowWhen(true)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(android.R.drawable.ic_media_pause, "Beenden", stop)
            .build()
    }

    /** Ends the recording on purpose. Everything else that ends the service counts as an interruption. */
    private fun finish(text: String) {
        handler.post {
            store()
            val current = session ?: Session.load(this)
            session = null
            handler.removeCallbacks(check)
            manager.removeUpdates(this)
            Session.clear(this)
            if (current != null) runCatching { Tracks.get(this, current.owner).finish(current.track) }
            message.value = if (unsaved.isEmpty()) text else "$text · ${unsaved.size} Punkte nicht gespeichert"
            Background.recordingEnded(this)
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
        liveStatus.value = ""
        manager.removeUpdates(this)
        handler.removeCallbacksAndMessages(null)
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
