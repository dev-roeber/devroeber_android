package de.roeber.lh2gpx

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class DaysTest {
    private val app = RuntimeEnvironment.getApplication()
    private val berlin = ZoneId.of("Europe/Berlin")
    private val midnight = LocalDate.parse("2026-12-31").atStartOfDay(berlin).toInstant().toEpochMilli()

    /** One point every 10 s, 0.0001 degrees (11.12 m) further north. */
    private fun way(n: Int, from: Long = midnight, part: Int = 0, step: Double = 0.0001) =
        (0 until n).map { Fix(from + it * 10_000L, 53.0 + it * step, 8.2, 5f, part = part) }

    @After fun tearDown() { Tracks.reset(); Web.use(null) }

    @Test fun trackAcrossMidnightCountsOnBothDays() {
        val fixes = way(13, midnight - 60_000)
        val sums = daySums(fixes, berlin)
        assertEquals(listOf("2026-12-30", "2026-12-31"), sums.map { it.day })
        assertEquals(50L, sums[0].seconds)
        assertEquals(60L, sums[1].seconds)
        assertEquals(Summary.of(fixes).metres * 11 / 12, sums.sumOf { it.metres }, 0.5)
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(0.0, 4999.0, 5000.0, 15000.0, 40000.0).map(DayBook::shade))
        assertEquals(LocalDate.parse("2026-12-28"), DayBook.weekStart(LocalDate.parse("2027-01-01")))
    }

    @Test fun anImportOfManyYearsIsACollection() {
        fun at(day: String) = LocalDate.parse(day).atStartOfDay(berlin).toInstant().toEpochMilli()
        val import = WebTrack("a", at("2014-05-01"), at("2022-08-01"), 300_000)
        val walk = WebTrack("b", at("2026-03-01"), at("2026-03-02"), 100)
        assertEquals(listOf(2026) + (2022 downTo 2014), yearsOf(listOf(import, walk), emptyList(), emptyList(), berlin))
        assertEquals(listOf(2026, 2022, 2014), yearsOf(listOf(import, walk), emptyList(), listOf(2022, 2014), berlin))
        // A recording of this phone from that time is not part of the import.
        val own = TrackInfo("c", null, at("2020-01-01"), at("2020-01-02"), 10, 1.0, 0.0, true, 0)
        assertEquals(null, listOf(import).covering(own))
        assertEquals("2014 bis 2022", Way.of(import).title)
    }

    @Test fun splitsCountOnlyMotion() {
        val first = way(91) // 1000.8 m in 900 s
        val rest = (1..12).map { first.last().copy(time = first.last().time + it * 60_000L) }
        val more = (1..20).map { i -> first.last().copy(time = rest.last().time + i * 10_000L, lat = first.last().lat + i * 0.0001) }
        val out = splits(first + rest + more, 1000.0)
        assertEquals(2, out.size)
        assertEquals(1000.0, out[0].metres, 0.01)
        assertEquals(900.0, out[0].seconds, 2.0)
        assertEquals(223.0, out[1].metres, 2.0)
        assertEquals(200.0, out[1].seconds, 2.0)
        assertTrue("short rest is left out", splits(way(5), 1000.0).isEmpty())
    }

    @Test fun speedColoursGoFromSlowToFast() {
        var lat = 53.0
        val fixes = (0 until 200).map { i -> lat += 0.00002 * (1 + i / 20); Fix(midnight + i * 10_000L, lat, 8.2, 5f, part = i / 150) }
        val bands = speedBands(fixes)
        assertEquals(0, bands.first().first)
        assertEquals(4, bands.last().first)
        assertTrue(bands.zipWithNext().all { (a, b) -> a.first <= b.first })
        assertTrue("nothing connects a pause", bands.none { (_, p) -> p.map { it.part }.distinct().size > 1 })
    }

    @Test fun uploadLeavesOneNumberOutPerPause() {
        val starts = uploadBatches(way(1500) + way(10, midnight + 20_000_000, 1)).map { it.first to it.second.size }
        assertEquals(listOf(0 to 1000, 1000 to 500, 1501 to 10), starts)
    }

    @Test fun pictureHidesStartEndAndZones() {
        val fixes = way(200) // 2.2 km north
        val all = ShareImage.visible(fixes, emptyList(), false).single()
        assertEquals(200, all.size)
        val cut = ShareImage.visible(fixes, emptyList(), true).single()
        assertTrue(haversineMetres(fixes.first().lat, 8.2, cut.first().lat, 8.2) >= 200)
        assertTrue(haversineMetres(fixes.last().lat, 8.2, cut.last().lat, 8.2) >= 200)
        assertEquals(2, ShareImage.visible(fixes, listOf(PrivacyZone("z", 53.01, 8.2, 300.0)), true).size)
        assertTrue(ShareImage.visible(way(20), emptyList(), true).isEmpty())
    }

    @Test fun namesWaitHereAndArriveFromOutside() {
        val tracks = Tracks.get(app, "initial")
        val id = tracks.import("Alt", way(5))
        assertTrue("not uploaded yet", tracks.renamed().isEmpty())
        tracks.uploaded(id, 5)
        tracks.nameReceived(id, "Von außen")
        assertEquals("the own name still waits", "Alt", tracks.infos().single().name)
        assertEquals(mapOf(id to "Alt"), tracks.renamed())
        tracks.nameSent(id, "Alt")
        tracks.nameReceived(id, "Von außen")
        assertEquals("Von außen", tracks.infos().single().name)
        assertTrue(tracks.renamed().isEmpty())
    }

    @Test fun version120DatabaseIsTakenOver() {
        val file = app.getDatabasePath("tracks.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE fixes (track TEXT, time INTEGER, lat REAL, lon REAL, accuracy REAL, altitude REAL, speed REAL, steps INTEGER, PRIMARY KEY(track,time))")
            db.execSQL("CREATE TABLE gaps (track TEXT, start INTEGER, until INTEGER, cause TEXT NOT NULL, PRIMARY KEY(track,start))")
            db.execSQL("CREATE TABLE tracks (id TEXT PRIMARY KEY, name TEXT, started INTEGER NOT NULL, last INTEGER NOT NULL, points INTEGER NOT NULL, metres REAL NOT NULL, climb REAL NOT NULL, finished INTEGER NOT NULL, uploaded INTEGER NOT NULL DEFAULT 0, live INTEGER)")
            way(5).forEach { db.execSQL("INSERT INTO fixes VALUES('a',?,?,?,5,NULL,NULL,NULL)", arrayOf<Any>(it.time, it.lat, it.lon)) }
            db.execSQL("INSERT INTO tracks VALUES('a','Runde',$midnight,${midnight + 40_000},5,44,0,1,5,NULL)")
            db.version = 4
        }
        val tracks = Tracks.get(app, "initial")
        assertEquals(40L, tracks.infos().single().seconds)
        assertEquals(1, splitFixes(tracks.read("a")).size)
        assertEquals(mapOf("a" to "Runde"), tracks.renamed())
    }

    @Test fun accountDaysFollowEveryChange() {
        val id = UUID.randomUUID().toString()
        val owner = UUID.randomUUID().toString()
        // As version 1.2.0 left it: no table of days yet.
        val file = app.getDatabasePath("web-" + databaseName(owner)).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE state(cursor TEXT, ready INTEGER, updated INTEGER)")
            db.execSQL("INSERT INTO state VALUES('',0,0)")
            db.execSQL("CREATE TABLE items(kind TEXT, id TEXT, body TEXT, dirty INTEGER, PRIMARY KEY(kind,id))")
            db.execSQL("CREATE TABLE samples(track TEXT, seg INTEGER, seq INTEGER, time INTEGER, lat REAL, lon REAL, alt REAL, PRIMARY KEY(track,seg,seq))")
            db.version = 1
        }
        Mirror(app, owner).use { mirror ->
            fun sync(tx: Int, points: Int) = mirror.refresh(false, {
                JSONObject().put("cursor", "$tx.track.$id").put("more", false).put("changes", JSONArray().put(
                    JSONObject().put("kind", "track").put("id", id).put("deleted", points == 0).put("points", points)))
            }, { JSONArray(way(points).mapIndexed { i, f -> JSONArray(listOf(0, i, f.time, f.lat, f.lon, 5)) }) })
            sync(1, 11)
            mirror.countDays(berlin)
            assertEquals(111.2, mirror.days().single().metres, 0.5)
            sync(2, 21)
            assertTrue(mirror.days().isEmpty())
            mirror.countDays(berlin)
            assertEquals(222.4, mirror.days().single().metres, 0.5)
            mirror.countDays(ZoneId.of("America/New_York"))
            assertEquals("2026-12-30", mirror.days().single().day)
            sync(3, 0)
            assertTrue(mirror.days().isEmpty())
        }
    }

    @Test fun periodsAndPlaces() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val days = listOf("2025-12-31", "2026-01-01", "2026-03-05", "2026-03-07").map { DaySum(it, 1000.0, 60, 0.0) }
        assertEquals(listOf(2026, 2025), Period.choices(Period.Kind.YEAR, days))
        assertEquals(listOf(202603, 202601, 202512), Period.choices(Period.Kind.MONTH, days))
        assertEquals("März 2026", Period.title(202603))
        assertEquals(31 * 86_400_000L - 3_600_000, Period.range(202603, zone).let { it.second - it.first })
        // A fast way passes between two far points.
        val a = Fix(0, 53.0, 8.0, 5f); val b = Fix(60_000, 53.0, 8.02, 5f)
        assertEquals(111.0, metresToLine(53.001, 8.01, a, b), 2.0)
        assertTrue(metresToLine(53.0, 8.03, a, b) > 600)
        assertEquals(60.0, PlayState.seconds(500), 0.0)
        assertEquals(0, Radar.clean(0x4D7E7E7E)); assertEquals(0, Radar.clean(0xFFFB00FF.toInt())); assertEquals(0xFF01FF01.toInt(), Radar.clean(0xFF01FF01.toInt()))
        val photo = LibraryPhoto(1, 1_000_000, 53.001, 8.01)
        assertTrue(Library.along(photo, listOf(listOf(a, b))))
        assertTrue(Library.known(photo, listOf(WebPhoto("x", "", "1970-01-01T00:16:41Z", 53.001, 8.01))))
        assertFalse(Library.known(photo, listOf(WebPhoto("x", "", "1970-01-01T00:17:41Z", 53.001, 8.01))))
    }
}
