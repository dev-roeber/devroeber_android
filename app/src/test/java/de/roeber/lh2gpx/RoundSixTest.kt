package de.roeber.lh2gpx

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], manifest = org.robolectric.annotation.Config.NONE)
class RoundSixTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val metre = 1 / 111_195.0
    /** North by [y], east by [x] metres. */
    private fun at(x: Double, y: Double, time: Long = 0) = Fix(time, 53 + y * metre, 8 + x * metre / cos(Math.toRadians(53.0)), 5f)
    private fun straight(length: Int, step: Int = 50, start: Long = 1_700_000_000_000, pace: Long = 20_000, side: Double = 0.0) =
        (0..length / step).map { at(side, it * step.toDouble(), start + it * pace) }

    @Before fun before() { Tracks.reset(); Web.use(app.getSharedPreferences("plain-test", Context.MODE_PRIVATE)) }
    @After fun after() { Guide.set(app, null); Tracks.reset(); Web.use(null) }

    private fun Follower.go(x: Double, y: Double, accuracy: Double = 5.0) = at(x, y).let { add(it.lat, it.lon, accuracy) }

    @Test fun followsLeavesAndArrives() {
        val f = Follower(Route.of("a", "A", straight(3000)))
        assertNull("no alarm on the way to the start", f.go(500.0, 0.0) ?: f.go(450.0, 0.0))
        assertNotNull(f.away)
        assertNull(f.go(0.0, 0.0))
        for (y in 0..1000 step 50) assertNull(f.go(10.0, y.toDouble()))
        assertEquals(2000.0, f.left, 5.0)
        assertNull("one stray position is no alarm", f.go(80.0, 1050.0))
        assertEquals(Follower.Event.AWAY, f.go(90.0, 1060.0))
        assertEquals(90.0, f.away!!, 1.0)
        assertNull("the edge does not flicker", f.go(45.0, 1080.0))
        assertEquals(Follower.Event.BACK, f.go(10.0, 1100.0))
        for (y in 1150..2950 step 50) assertNull(f.go(0.0, y.toDouble()))
        assertEquals(Follower.Event.ARRIVED, f.go(0.0, 2990.0))
        assertNull(f.go(0.0, 2995.0))
    }

    @Test fun roundTourStartsAtItsBeginningAndReturnsTheSameWay() {
        val ring = Follower(Route.of("r", "R", (0..72).map { a -> Math.toRadians(a * 5.0).let { at(1000 * sin(it), 1000 * cos(it)) } }))
        assertNull(ring.go(0.0, 1000.0))
        assertTrue(ring.done < 100)
        var end: Follower.Event? = null
        for (a in 1..360) Math.toRadians(a.toDouble()).let { ring.go(1000 * sin(it), 1000 * cos(it)) }?.let { end = it }
        assertEquals(Follower.Event.ARRIVED, end)

        val there = straight(1000)
        val back = Follower(Route.of("b", "B", there + there.asReversed().drop(1)))
        for (y in 0..1000 step 20) { back.go(0.0, y.toDouble()); assertFalse(back.arrived); assertEquals(2000.0 - y, back.left, 80.0) }
        for (y in 980 downTo 100 step 20) { back.go(0.0, y.toDouble()); assertFalse(back.arrived) }
        assertEquals(100.0, back.left, 30.0)
    }

    @Test fun guideSurvivesTheEndOfTheProcess() {
        Guide.set(app, Route.of("a", "Runde", straight(2000)))
        for (y in 0..1000 step 50) Guide.moved(app, at(0.0, y.toDouble()))
        assertEquals("Noch 1000 m", Guide.state.value!!.text)
        Guide.ended(app)
        assertEquals(0.0, Guide.state.value!!.route.metres - Guide.state.value!!.left, 0.1)
        Guide.turn(app)
        assertTrue(Guide.state.value!!.route.points.first().lat > 53.01)
    }

    @Test fun recognisesTheSameWay() {
        val day = 86_400_000L
        val t = Tracks.get(app, "initial")
        val a = t.import("A", straight(2000))
        t.import("schneller", straight(2000, 40, 1_700_000_000_000 + day, 10_000, 25.0))
        t.import("zurück", straight(2000, 50, 0).asReversed().mapIndexed { i, f -> f.copy(time = 1_700_000_000_000 + 2 * day + i * 20_000) })
        t.import("parallel", straight(2000, 50, 1_700_000_000_000 + 3 * day, side = 120.0))
        t.import("länger", straight(2600, 50, 1_700_000_000_000 + 4 * day))
        val found = SameWays.find(app, a, false, t.read(a))
        assertEquals(2, found.size)
        assertEquals(500, found.first().seconds)
        assertEquals(a, found.last().id)
    }

    @Test fun cutsOnlyWhatIsNowhereElse() {
        val t = Tracks.get(app, "initial")
        val fixes = straight(2000)
        val id = t.import("A", fixes)
        t.gap(id, Gap(fixes[1].time, fixes[2].time, Gap.PAUSED))
        assertTrue(t.known(fixes)); assertFalse(t.known(fixes.drop(3)))
        assertTrue(t.trimmable(t.infos().single()))
        t.trim(id, fixes[10].time, fixes[30].time)
        val info = t.infos().single()
        assertEquals(21, info.points); assertEquals(1000.0, info.metres, 3.0); assertEquals("A", info.name); assertEquals(0, t.gaps(id).size)
        assertEquals(fixes[20].lat, t.near(fixes[20].time)!!.first, 1e-9)
        assertNull(t.near(fixes[0].time - 3_600_000))
        t.uploaded(id, 21)
        assertFalse(t.trimmable(t.infos().single()))
    }

    @Test fun plannedToursComeWithoutTimes() {
        fun read(text: String) = TrackImport.parse(text.byteInputStream(), "harz.gpx")
        val points = (0..5).joinToString("") { """<trkpt lat="53.0$it" lon="8.1"><ele>5</ele></trkpt>""" }
        val plain = read("""<gpx><wpt lat="1" lon="1"><name>Hütte</name></wpt><trk><name>Brocken</name><trkseg>$points</trkseg></trk></gpx>""")
        assertEquals(0, plain.tracks.size); assertEquals("Brocken", plain.routes.single().name); assertEquals(6, plain.routes.single().fixes.size)
        val kml = read("""<kml><Placemark><name>K</name><LineString><coordinates>8.1,53.0,0 8.2,53.1,0</coordinates></LineString></Placemark></kml>""")
        assertEquals(53.1, kml.routes.single().fixes.last().lat, 1e-9)
        val mixed = read("""<gpx><trk><trkseg>$points<trkpt lat="53" lon="8"><time>2026-01-01T10:00:00Z</time></trkpt></trkseg></trk></gpx>""")
        assertEquals(0, mixed.routes.size); assertEquals(6, mixed.undated)
        Tours.add(app, "Brocken", plain.routes.single().fixes); Tours.add(app, "Brocken", plain.routes.single().fixes)
        assertEquals(1, Tours.all(app).size)
    }

    @Test fun yearAgainstTheYearBefore() {
        fun day(iso: String, km: Int) = DaySum(iso, km * 1000.0, 60, 10.0)
        val all = listOf(day("2025-03-01", 10), day("2025-12-31", 5), day("2026-02-01", 20), day("2026-07-01", 7))
        val done = YearBook.of(all, 2026, LocalDate.of(2027, 1, 2))!!
        assertEquals(27_000.0, done.sums.last(), 0.1); assertEquals(365, done.sums.size); assertEquals(15_000.0, done.before!!, 0.1); assertEquals(1, done.best)
        assertEquals(10_000.0, YearBook.of(all, 2026, LocalDate.of(2026, 8, 1))!!.before!!, 0.1)
        assertNull(YearBook.of(all, 2024)); assertNull(YearBook.of(all, 2025)!!.before)
        assertEquals(2026, YearBook.first(listOf(2027, 2026), LocalDate.of(2027, 1, 2))); assertEquals(2027, YearBook.first(listOf(2027), LocalDate.of(2027, 1, 2)))
        assertEquals(1350, YearPicture.draw(done).height)
    }
}
