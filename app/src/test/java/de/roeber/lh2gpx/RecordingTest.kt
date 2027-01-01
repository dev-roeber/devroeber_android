package de.roeber.lh2gpx

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class RecordingTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val tracks get() = Tracks.get(app, "initial")
    private fun fix(second: Int) = Fix(1_766_000_000_000L + second * 1000L, 53.0 + second * 0.0001, 8.2, 5f)

    @Before fun setUp() {
        Web.use(app.getSharedPreferences("plain-test", Context.MODE_PRIVATE))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After fun tearDown() {
        Recorder.active.value = false
        Session.clear(app)
        Tracks.reset()
        Web.use(null)
    }

    private class FakeWeb(context: Context, var failure: Exception? = null) : Web(context) {
        val sent = mutableListOf<Fix>()
        override fun linked() = true
        override fun liveSendEnabled() = true
        override fun wlanOnly() = false
        override fun isWifiConnected() = true
        override fun sendLive(track: String, fixes: List<Fix>) { failure?.let { throw it }; sent += fixes }
    }

    @Test fun livePointsSurviveOutageAndArriveOnce() {
        repeat(600) { tracks.append("t", fix(it), live = it == 0) }
        val web = FakeWeb(app, IOException())
        val offline = Live.send(app, tracks, web)
        assertEquals(Live.Problem.NETWORK, offline.problem)
        assertEquals(600, offline.waiting)
        web.failure = WebError(429, 7)
        assertEquals(15_000L, Live.send(app, tracks, web).pause(0))
        web.failure = null
        assertEquals(0, Live.send(app, tracks, web).waiting)
        assertEquals((0 until 600).map { fix(it).time }, web.sent.map { it.time })
        Live.send(app, tracks, web)
        assertEquals(600, web.sent.size)
    }

    @Test fun liveSendsNothingFromBeforeConsentOrAfterWithdrawal() {
        repeat(3) { tracks.append("t", fix(it)) }
        assertNull(tracks.nextLive())
        tracks.liveFromNow("t")
        tracks.append("t", fix(3))
        assertEquals(listOf(fix(3).time), tracks.nextLive()!!.second.map { it.time })
        tracks.liveOff()
        assertNull(tracks.nextLive())
    }

    @Test fun oldRecordingsKeepTheirPoints() {
        val file = app.getDatabasePath("tracks.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE fixes (track TEXT, time INTEGER, lat REAL, lon REAL, accuracy REAL, altitude REAL, PRIMARY KEY(track,time))")
            repeat(5) { i -> fix(i * 10).let { db.execSQL("INSERT INTO fixes VALUES('old',?,?,?,5,NULL)", arrayOf<Any>(it.time, it.lat, it.lon)) } }
            db.version = 2
        }
        val info = tracks.infos().single()
        assertEquals(5, info.points)
        assertTrue(info.metres > 40 && info.pendingUpload)
        assertEquals(5, tracks.read("old").size)
    }

    @Test fun forgottenRecordingEndsInsteadOfContinuing() {
        tracks.append("t", fix(0).copy(time = System.currentTimeMillis() - Recorder.RESUME_MS - 1000))
        Session.save(app, Session("t", "initial", Profile.NORMAL, 10, 0))
        Recorder.resume(app, visible = true)
        assertNull(Session.load(app))
        assertTrue(tracks.infos().single().finished)
    }

    private val location get() = app.getSystemService(LocationManager::class.java)

    private fun idle() {
        // Recording thread, then notifications and state on the main thread.
        repeat(3) {
            ShadowLooper.getAllLoopers().filter { it.thread.isAlive }.forEach {
                try { shadowOf(it).idle() } catch (e: IllegalStateException) {
                    // The thread of a service that was just ended may quit between the check and the call.
                    it.thread.join(2000)
                    if (it.thread.isAlive) throw e
                }
            }
        }
    }

    private fun measure(step: Int) {
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 10_000)
        shadowOf(location).simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 53.0 + step * 0.001; longitude = 8.2; accuracy = 5f
            time = 1_766_000_000_000L + step * 10_000L
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        idle()
    }

    @Test fun recordingContinuesInSameTrackAfterAndroidEndedIt() {
        shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val start = Intent(app, Recorder::class.java).setAction("start").putExtra("profile", "NORMAL").putExtra("seconds", 10)
        val first = Robolectric.buildService(Recorder::class.java, start).create()
        assertEquals(android.app.Service.START_STICKY, first.get().onStartCommand(start, 0, 1))
        idle()
        repeat(3) { measure(it) }
        first.destroy() // the system ends the service, nobody pressed stop
        assertNotNull(Session.load(app))

        val second = Robolectric.buildService(Recorder::class.java).create()
        second.get().onStartCommand(null, 0, 1)
        idle()
        // Leaving the first place needs two positions, the first of them is kept as well.
        repeat(3) { measure(3 + it) }
        val info = tracks.infos().single()
        assertEquals(6, info.points)
        assertFalse(info.finished)

        second.get().onStartCommand(Intent(app, Recorder::class.java).setAction("stop"), 0, 2)
        idle()
        assertNull(Session.load(app))
        assertTrue(tracks.infos().single().finished)
        second.destroy()
        assertFalse(Recorder.active.value)
    }

    /** Fourteen minutes without a position, then an automatic recording that arrives. */
    @Test fun gapIsRecordedAndAutomaticRecordingEndsByItself() {
        shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val start = Intent(app, Recorder::class.java).setAction("start").putExtra("profile", "NORMAL").putExtra("seconds", 10).putExtra("auto", true)
        val service = Robolectric.buildService(Recorder::class.java, start).create()
        service.get().onStartCommand(start, 0, 1)
        idle()
        repeat(6) { measure(it) }
        fun minute() { SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 60_000); idle() }
        repeat(14) { minute() }
        assertNotNull(Session.load(app))
        measure(90)
        assertEquals(Gap.NO_GPS, tracks.gaps(tracks.infos().single().id).single().cause)
        repeat(25) { minute() }
        assertNull(Session.load(app))
        assertTrue(tracks.infos().single().finished)
        service.destroy()
    }

    @Test fun pauseKeepsDistanceAndTimeOut() {
        shadowOf(location).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val start = Intent(app, Recorder::class.java).setAction("start").putExtra("profile", "NORMAL").putExtra("seconds", 10)
        val service = Robolectric.buildService(Recorder::class.java, start).create()
        service.get().onStartCommand(start, 0, 1)
        idle()
        repeat(3) { measure(it) }
        fun send(action: String) { service.get().onStartCommand(Intent(app, Recorder::class.java).setAction(action), 0, 2); idle() }
        send("pause")
        assertTrue(Recorder.paused.value)
        repeat(5) { measure(3 + it) }
        assertEquals(3, tracks.infos().single().points)
        send("continue")
        assertFalse(Recorder.paused.value)
        repeat(3) { measure(8 + it) }
        send("stop")
        val info = tracks.infos().single()
        val fixes = tracks.read(info.id)
        assertEquals(listOf(0, 0, 0, 1, 1, 1), fixes.map { it.part })
        assertEquals(2, splitFixes(fixes).size)
        assertEquals(4 * 111.2, info.metres, 1.0)
        assertEquals(1, tracks.gaps(info.id).count { it.cause == Gap.PAUSED })
        assertTrue("finished by hand", info.finished)
        service.destroy()
    }
}
