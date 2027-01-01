package de.roeber.lh2gpx

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import com.google.android.gms.location.DetectedActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AutomaticTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.of("Europe/Berlin")
    private val manager get() = shadowOf(app.getSystemService(NotificationManager::class.java))

    @Before fun setUp() { Web.use(app.getSharedPreferences("plain-test", Context.MODE_PRIVATE).also { it.edit().putString("key", "x").commit() }) }
    @After fun tearDown() { Session.clear(app); Tracks.reset(); Mirror.forget("initial"); Web.use(null) }

    /** A way with one speed per step of ten seconds. */
    private fun way(vararg parts: Triple<Int, Double, Int?>): List<Fix> {
        var time = 1_766_000_000_000L
        var lat = 53.0
        val out = mutableListOf(Fix(time, lat, 8.0, 5f))
        parts.forEach { (count, speed, steps) -> repeat(count) { time += 10_000; lat += speed * 10 / 111_195; out += Fix(time, lat, 8.0, 5f, steps = steps) } }
        return out
    }

    @Test fun meansOfTransportAreToldApart() {
        assertEquals(listOf(Transport.CAR, Transport.WALK), transport(way(Triple(60, 1.4, 18), Triple(90, 14.0, 0))).map { it.mode })
        assertEquals(listOf(Transport.BIKE), transport(way(Triple(90, 5.0, 0))).map { it.mode })
        assertEquals(listOf(Transport.RUN), transport(way(Triple(90, 3.0, 27))).map { it.mode })
        // Stop and go in town, without a step counter: still one car.
        val town = transport(way(Triple(30, 13.0, null), Triple(12, 1.5, null), Triple(30, 13.0, null)))
        assertEquals(listOf(Transport.CAR), town.map { it.mode })
        assertEquals(7980.0, town.single().metres, 20.0)
        assertTrue(transport(way(Triple(90, 0.1, 0))).isEmpty())
    }

    @Test fun restNeedsTimeAndEndsWithMovement() {
        val rest = Rest().apply { begin(0) }
        fun at(s: Int, metres: Double, speed: Float = 0f) = rest.add(Fix(s * 1000L, 53.0 + metres / 111_195, 8.0, 8f, speed = speed), s * 1000L)
        for (s in 0..170 step 10) at(s, (s % 20).toDouble())
        assertFalse(rest.resting)
        at(190, 5.0)
        assertTrue(rest.resting)
        assertTrue(at(250, 60.0))
        assertFalse(rest.resting || rest.still)
        rest.silent(250_000L + Rest.SILENT_MS)
        assertTrue(rest.resting)
        rest.wake(600_000)
        assertFalse(rest.resting)
    }

    /** What a recording would store, in metres and seconds of movement. */
    private fun recorded(seconds: Int, every: Int, steps: Boolean, speed: Double, error: Double, place: (Int) -> Pair<Double, Double>): Pair<Double, Long> {
        val random = java.util.Random(7)
        val rest = Rest().apply { begin(0) }
        val filter = FixFilter(every, 10f)
        val out = mutableListOf<Fix>()
        var x = 0.0; var y = 0.0
        for (s in 0..seconds step every) {
            // Errors of GPS hang together. Two of three lie inside the reported accuracy.
            x = 0.8 * x + random.nextGaussian() * error * 0.4; y = 0.8 * y + random.nextGaussian() * error * 0.4
            val (east, north) = place(s)
            val fix = Fix(s * 1000L, 53.0 + (north + y) / 111_195, 8.0 + (east + x) / 66_900, error.toFloat(),
                speed = (speed + kotlin.math.abs(random.nextGaussian()) * error / 15).toFloat())
            val stood = rest.seen
            val left = rest.add(fix, s * 1000L, (error / 10).toFloat(), if (steps) (speed * every * 1.6).toInt() else null)
            val before = filter.last
            if (left && stood != null && before != null && stood.time > before.time) before.copy(time = stood.time).let { filter.last = it; out += it }
            val kept = rest.anchor?.takeIf { rest.still }?.let { fix.copy(lat = it.lat, lon = it.lon) } ?: fix
            if (filter.spaced(kept, rest.spacing(fix))) out += kept
        }
        return Summary.of(out).metres to movingSeconds(out)
    }

    @Test fun aPhoneLyingInARoomGoesNowhere() {
        for (error in listOf(8.0, 15.0, 30.0)) for (every in listOf(1, 3, 10)) for (steps in listOf(true, false)) {
            val (metres, moving) = recorded(660, every, steps, 0.0, error) { 0.0 to 0.0 }
            assertTrue("$error $every: $metres m", metres < 15)
            assertTrue(moving < 30)
        }
    }

    @Test fun aSlowWalkKeepsItsWay() {
        for (steps in listOf(true, false)) for (every in listOf(3, 10, 30)) {
            // 2 km/h for 20 minutes after two minutes of standing
            val (metres, _) = recorded(1320, every, steps, 0.56, 5.0) { s -> 0.0 to (s - 120).coerceAtLeast(0) * 0.56 }
            assertEquals(672.0, metres, 672 * 0.25)
        }
    }

    @Test fun anHourAtOnePlaceIsNoticedEvenWhenThePhoneIsPickedUp() {
        val rest = Rest().apply { begin(0) }
        for (s in 0..3600 step 60) { rest.add(Fix(s * 1000L, 53.0, 8.0, 8f), s * 1000L); if (s == 1800) rest.wake(s * 1000L) }
        assertTrue(rest.standing(3_600_000L) >= Rest.FORGOTTEN_MS)
        assertTrue(rest.idle(3_600_000L) < Rest.FORGOTTEN_MS)
    }

    @Test fun recordsAndCourse() {
        val days = listOf("2026-02-27" to 5000.0, "2026-02-28" to 9000.0, "2026-03-01" to 400.0, "2026-03-02" to 100.0, "2026-03-05" to 800.0).map { DaySum(it.first, it.second, 60, it.second / 100) }
        Records.of(days)!!.let { assertEquals("2026-02-28", it.longest.day); assertEquals(3, it.streak); assertEquals("2026-03-01", it.streakEnd) }
        assertEquals(null, Records.of(emptyList()))
        val east = (0..5).map { Fix(it * 1000L, 53.0, 8.0 + it * 0.0002, 5f) }
        assertEquals(90.0, courseOf(east)!!, 0.5)
        assertEquals(null, courseOf(east.take(2)))
        assertEquals(null, makerHint("Google"))
    }

    @Test fun gapsKeepTheirCauseAndOldHolesAreFound() {
        val fixes = listOf(0, 10, 900, 910, 2000).map { Fix(it * 1000L, 53.0, 8.0, 5f) }
        val tracks = Tracks.get(app, "initial")
        tracks.gap("t", Gap(10_000, 900_000, Gap.NO_GPS))
        assertEquals(listOf(Gap.NO_GPS, Gap.UNKNOWN), gapsOf(fixes, tracks.gaps("t")).map { it.cause })
        tracks.delete("t")
        assertTrue(tracks.gaps("t").isEmpty())
    }

    private fun notice(key: String, due: Long, read: Boolean = false, dismissed: Boolean = false) = Notice(key, "Titel", "Text", null, due, read, dismissed)

    @Test fun noticesAreSharedShownOnceAndDoneEverywhere() {
        val now = System.currentTimeMillis()
        val server = linkedMapOf<String, JSONObject>()
        fun serve(n: Notice) { server[n.key] = n.json() }
        serve(notice("memory:2026-12-31", now - 1000)); serve(notice("month:2027-01", now + 60_000)); serve(notice("future_kind:1", now - 1000))
        val sent = mutableListOf<String>()
        val exchange = { waiting: JSONArray ->
            for (i in 0 until waiting.length()) waiting.getJSONObject(i).let { o ->
                sent += o.getString("key")
                val known = server[o.getString("key")] ?: if (o.has("title")) o.also { server[o.getString("key")] = it } else null
                if (known != null) listOf("read", "dismissed").forEach { if (o.optBoolean(it)) known.put(it, true).put("read", true) }
            }
            JSONArray(server.values.map { JSONObject(it.toString()) })
        }
        Notices.sync(app, exchange)
        Notices.refresh(app, now)
        assertEquals(1, manager.size())
        assertEquals(setOf("memory:2026-12-31", "future_kind:1"), Notices.shown(app, now).map { it.key }.toSet())
        app.getSystemService(NotificationManager::class.java).cancelAll()
        Notices.refresh(app, now)
        assertEquals("only one signal per key", 0, manager.size())

        // Done here without a connection: waits, survives a failed attempt and arrives once.
        Notices.mark(app, listOf("memory:2026-12-31"), dismissed = true)
        Notices.add(app, notice("recording:abc", now))
        assertThrows(IOException::class.java) { Notices.sync(app) { throw IOException() } }
        assertTrue(Notices.all(app).first { it.key.startsWith("memory") }.dismissed)
        Notices.sync(app, exchange)
        assertEquals(listOf("memory:2026-12-31", "recording:abc"), sent.sorted())
        assertTrue(server.getValue("memory:2026-12-31").getBoolean("dismissed"))

        // Dismissed on the website.
        server.getValue("recording:abc").put("read", true).put("dismissed", true)
        Notices.sync(app, exchange)
        assertEquals(listOf("future_kind:1"), Notices.shown(app, now).map { it.key })
        assertEquals(2, sent.size)
        // A refused message must not block the others.
        Notices.add(app, notice("recording:bad", now))
        Notices.sync(app) { if (it.length() > 0) throw WebError(422) else exchange(it) }
        assertTrue(Notices.all(app).none { it.key == "recording:bad" })
    }

    @Test fun phoneWithoutAccountLooksBackByItself() {
        fun info(day: String, metres: Double) = LocalDate.parse(day).atTime(12, 0).atZone(zone).toInstant().toEpochMilli().let {
            TrackInfo(day, null, it, it + 1000, 2, metres, 0.0, true, 0)
        }
        val all = listOf(info("2025-01-03", 5000.0), info("2024-01-03", 9000.0), info("2026-12-24", 12000.0), info("2026-01-02", 100.0))
        val notes = Notices.localNotices(all, LocalDate.parse("2027-01-02"), zone)
        assertEquals(listOf("memory:2027-01-03", "month:2026-12"), notes.map { it.key })
        assertEquals("Heute vor zwei Jahren", notes[0].title)
        assertEquals("day=2025-01-03", notes[0].link)
        assertEquals("Dein Monatsbericht für Dezember", notes[1].title)
    }

    @Test fun settingOffIsOfferedOnlyWhenWanted() {
        fun offers() = manager.allNotifications.size
        AutoStart.changed(app, DetectedActivity.WALKING, 1000)
        assertEquals("off by default", 0, offers())
        Options(app).autoStart = AutoStart.Mode.ASK
        AutoStart.changed(app, DetectedActivity.WALKING, 3_600_000)
        assertEquals("an old message", 0, offers())
        Options(app).stopped = System.currentTimeMillis()
        AutoStart.changed(app, DetectedActivity.WALKING, 1000)
        assertEquals("just ended by hand", 0, offers())
        Options(app).stopped = 0
        AutoStart.changed(app, DetectedActivity.IN_VEHICLE, 1000)
        assertEquals(1, offers())
        AutoStart.changed(app, DetectedActivity.STILL, 1000)
        assertEquals("arrived", 0, offers())
        AutoStart.changed(app, DetectedActivity.WALKING, 1000)
        assertEquals("one question an hour", 0, offers())
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        Options(app).autoStart = AutoStart.Mode.START
        AutoStart.changed(app, DetectedActivity.WALKING, 1000)
        assertTrue(shadowOf(app).nextStartedService.getBooleanExtra("auto", false))
    }
}
