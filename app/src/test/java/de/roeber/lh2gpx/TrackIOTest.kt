package de.roeber.lh2gpx

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringWriter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class TrackIOTest {
    private fun read(text: String, name: String = "Datei.gpx") = TrackImport.parse(text.byteInputStream(), name)
    private val fixes = (0 until 5).map { Fix(1_766_000_000_123L + it * 10_000L, 53.1 + it * 0.001, 8.2, 5f, 10.0 + it) }

    @Test fun exportedFilesCanBeImportedAgain() {
        for (format in listOf(ExportFormat.GPX, ExportFormat.KML, ExportFormat.GEOJSON)) {
            val text = StringWriter().also { TrackExport.write(it, listOf(ExportTrack("a", "Tour & <Meer>", fixes)), emptyList(), format) }.toString()
            val track = read(text).tracks.single()
            assertEquals(format.title, "Tour & <Meer>", track.name)
            assertEquals(format.title, fixes.map { it.time }, track.fixes.map { it.time })
            assertEquals(format.title, fixes.map { it.altitude }, track.fixes.map { it.altitude })
            assertEquals(format.title, 53.104, track.fixes.last().lat, 1e-6)
        }
    }

    @Test fun readsGoogleTakeoutPerDay() {
        val records = """{"locations":[{"latitudeE7":531000000,"longitudeE7":82000000,"timestamp":"2024-05-01T10:00:00Z","altitude":12},
            {"latitudeE7":531010000,"longitudeE7":82000000,"timestampMs":"1714730400000"},{"accuracy":5}]}"""
        assertEquals(listOf(1, 1), read(records, "Records.json").tracks.map { it.fixes.size })
        val timeline = """{"semanticSegments":[{"startTime":"2024-05-01T10:00:00.000+02:00","timelinePath":[
            {"point":"53.1°, 8.2°","time":"2024-05-01T10:01:00.000+02:00"},{"point":"geo:53.2,8.2","durationMinutesOffsetFromStartTime":"5"}]}]}"""
        val track = read(timeline, "Timeline.json").tracks.single()
        assertEquals(240_000L, track.fixes[1].time - track.fixes[0].time)
    }

    @Test fun inventsNoTimeAndRefusesOtherFiles() {
        val result = read("""<gpx><trk><trkseg><trkpt lat="53" lon="8"/><trkpt lat="53.1" lon="8"/></trkseg></trk></gpx>""")
        assertTrue(result.tracks.isEmpty())
        assertEquals(2, result.undated)
        assertTrue(runCatching { read("PK zip") }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun readsAccountStatistics() {
        val stats = YearStats(JSONObject("""{"year":2026,"metres":1500,"delta_metres":-20,"months":[1,2,3,4,5,6,7,8,9,10,11,12],
            "longest_day":{"day":"2026-05-01","metres":900},"steepest_day":null,"modes":{"WALKING":5,"CYCLING":9},
            "places":[{"name":null,"visits":3,"hours":1.5}]}"""))
        assertEquals("CYCLING", stats.modes.first().first)
        assertEquals("2026-05-01" to 900.0, stats.longest)
        assertNull(stats.steepest)
        assertEquals("Ort ohne Namen", stats.places.single().name)
        assertEquals(-20.0, stats.delta!!, 0.0)
    }
}
