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

class Tracks(context: Context, val owner: String) :
    SQLiteOpenHelper(context, databaseName(owner), null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE fixes (track TEXT, time INTEGER, lat REAL, lon REAL, accuracy REAL, PRIMARY KEY(track,time))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun append(id: String, fix: Fix) {
        writableDatabase.execSQL("INSERT INTO fixes VALUES(?,?,?,?,?)",
            arrayOf<Any>(id, fix.time, fix.lat, fix.lon, fix.accuracy))
    }

    fun delete(id: String) = writableDatabase.delete("fixes", "track=?", arrayOf(id))

    fun list(): List<String> = readableDatabase.rawQuery(
        "SELECT track FROM fixes GROUP BY track ORDER BY MAX(time) DESC", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun read(id: String): List<Fix> = readableDatabase.rawQuery(
        "SELECT time,lat,lon,accuracy FROM fixes WHERE track=? ORDER BY time", arrayOf(id)
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) add(Fix(rows.getLong(0), rows.getDouble(1), rows.getDouble(2), rows.getFloat(3)))
        }
    }
}

class Recorder : Service(), LocationListener {
    companion object {
        val active = MutableStateFlow(false)
        val message = MutableStateFlow("Bereit zur Aufnahme")
        val version = MutableStateFlow(0)
    }
    private val db = lazy { Tracks(this, Web(applicationContext).workspace()) }
    private val manager by lazy { requireNotNull(getSystemService(LocationManager::class.java)) }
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
            NotificationChannel(channel, "GPS-Aufnahme", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, Recorder::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        try {
            check(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            startForeground(1, Notification.Builder(this, channel)
                .setContentTitle("LH2GPX · Aufnahme läuft")
                .setContentText(profile.title)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Beenden", stop).build())
                .build())
            check(manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, profile.seconds * 1000L,
                profile.metres, this)
            active.value = true
            message.value = "Warte auf GPS …"
        } catch (_: RuntimeException) {
            message.value = "GPS und genaue Standortfreigabe prüfen"
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onLocationChanged(location: Location) {
        if (!active.value || !location.hasAccuracy()) return
        val fix = Fix(location.time, location.latitude, location.longitude, location.accuracy)
        if (!fix.accepted(System.currentTimeMillis(), last, profile)) return
        try {
            db.value.append(track, fix)
            last = fix
            version.value++
            message.value = "Gespeichert · Genauigkeit ±${fix.accuracy.toInt()} m"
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
        manager.removeUpdates(this)
        if (db.isInitialized()) db.value.close()
        super.onDestroy()
    }
}
