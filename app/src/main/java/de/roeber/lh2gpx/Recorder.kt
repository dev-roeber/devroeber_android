package de.roeber.lh2gpx

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.database.sqlite.*
import android.location.*
import android.os.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID
import java.util.concurrent.Executors

class Tracks(context: Context, val owner: String) :
    SQLiteOpenHelper(context, databaseName(owner), null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE fixes (track TEXT, time INTEGER, lat REAL, lon REAL, accuracy REAL, altitude REAL, PRIMARY KEY(track,time))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE fixes ADD COLUMN altitude REAL")
        }
    }

    fun append(id: String, fix: Fix) {
        writableDatabase.execSQL(
            "INSERT INTO fixes(track,time,lat,lon,accuracy,altitude) VALUES(?,?,?,?,?,?)",
            arrayOf<Any?>(id, fix.time, fix.lat, fix.lon, fix.accuracy, fix.altitude)
        )
    }

    fun delete(id: String) = writableDatabase.delete("fixes", "track=?", arrayOf(id))

    fun list(): List<String> = readableDatabase.rawQuery(
        "SELECT track FROM fixes GROUP BY track ORDER BY MAX(time) DESC", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun read(id: String): List<Fix> = readableDatabase.rawQuery(
        "SELECT time,lat,lon,accuracy,altitude FROM fixes WHERE track=? ORDER BY time", arrayOf(id)
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val alt = if (rows.isNull(4)) null else rows.getDouble(4)
                add(Fix(rows.getLong(0), rows.getDouble(1), rows.getDouble(2), rows.getFloat(3), alt))
            }
        }
    }
}

class Recorder : Service(), LocationListener {
    companion object {
        val active = MutableStateFlow(false)
        val message = MutableStateFlow("Bereit zur Aufnahme")
        val liveStatus = MutableStateFlow("")
        val version = MutableStateFlow(0)
    }

    private val db = lazy { Tracks(this, Web(applicationContext).workspace()) }
    private val web by lazy { Web(applicationContext) }
    private val manager by lazy { requireNotNull(getSystemService(LocationManager::class.java)) }
    private val liveExecutor = Executors.newSingleThreadExecutor()
    private val pendingLive = mutableListOf<Fix>()
    private var lastLiveFlush = 0L
    private var profile = Profile.NORMAL
    private var last: Fix? = null
    private val track = UUID.randomUUID().toString()

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            message.value = "Aufnahme beendet"
            stopSelf()
            return START_NOT_STICKY
        }
        if (active.value) return START_NOT_STICKY
        profile = Profile.entries.getOrNull(intent?.getIntExtra("profile", 1) ?: 1) ?: Profile.NORMAL
        val channel = "tracking"
        requireNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(channel, "GPS-Aufnahme", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, Recorder::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE
        )
        try {
            check(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            val liveActive = web.linked() && web.liveSendEnabled()
            startForeground(
                1,
                Notification.Builder(this, channel)
                    .setContentTitle(if (liveActive) "LH2GPX · Live-Aufnahme läuft" else "LH2GPX · Aufnahme läuft")
                    .setContentText(profile.title)
                    .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setOngoing(true)
                    .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Beenden", stop).build())
                    .build()
            )
            check(manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, profile.seconds * 1000L, profile.metres, this
            )
            active.value = true
            message.value = "Warte auf GPS …"
            liveStatus.value = if (liveActive) "Live-Sendung aktiv" else ""
        } catch (_: RuntimeException) {
            message.value = "GPS und genaue Standortfreigabe prüfen"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun batteryPercent(): Int? {
        val bm = getSystemService(BatteryManager::class.java) ?: return null
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return pct.takeIf { it in 0..100 }
    }

    private fun enqueueLive(fix: Fix) {
        if (!web.linked() || !web.liveSendEnabled()) return
        if (web.wlanOnly() && !web.isWifiConnected()) {
            liveStatus.value = "Live pausiert (nur WLAN)"
            return
        }
        val toSend: List<Fix>
        synchronized(pendingLive) {
            pendingLive.add(fix)
            val now = System.currentTimeMillis()
            if (now - lastLiveFlush < 10_000L && pendingLive.size < 5) return
            lastLiveFlush = now
            toSend = pendingLive.toList()
            pendingLive.clear()
        }
        liveExecutor.execute {
            try {
                web.sendLive(toSend, batteryPercent())
                liveStatus.value = "Live gesendet (${toSend.size})"
            } catch (e: WebError) {
                liveStatus.value = formatApiError(e.status)
            } catch (_: Exception) {
                synchronized(pendingLive) { pendingLive.addAll(0, toSend.takeLast(64)) }
                liveStatus.value = "Live-Puffer (${toSend.size})"
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        if (!active.value || !location.hasAccuracy()) return
        val alt = if (location.hasAltitude()) location.altitude else null
        val fix = Fix(location.time, location.latitude, location.longitude, location.accuracy, alt)
        if (!fix.accepted(System.currentTimeMillis(), last, profile)) return
        try {
            db.value.append(track, fix)
            last = fix
            version.value++
            val altText = alt?.let { " · ${it.toInt()} m" } ?: ""
            message.value = "Gespeichert · ±${fix.accuracy.toInt()} m$altText"
            enqueueLive(fix)
        } catch (_: Exception) {
            message.value = "Speichern fehlgeschlagen · Aufnahme gestoppt"
            stopSelf()
        }
    }

    override fun onProviderDisabled(provider: String) { message.value = "GPS deaktiviert" }
    override fun onProviderEnabled(provider: String) { message.value = "Warte auf GPS …" }
    @Deprecated("Legacy Android callback")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    override fun onDestroy() {
        active.value = false
        liveStatus.value = ""
        manager.removeUpdates(this)
        liveExecutor.shutdownNow()
        if (db.isInitialized()) db.value.close()
        super.onDestroy()
    }
}
