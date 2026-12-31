package de.roeber.lh2gpx

import org.junit.Assert.*
import org.junit.Test

class TrackerTest {
    @Test fun splitsPrivacyGapsEvenWhenTimestampsAreClose() {
        val a = Fix(1000L, 53.0, 8.0, 10f, segment=0, sequence=0)
        val b = a.copy(time=2000L, lat=53.001, sequence=1)
        val c = b.copy(time=3000L, lat=53.002, sequence=3)
        assertEquals(listOf(2, 1), splitFixes(listOf(a,b,c)).map { it.size })
        assertEquals(0.0, b.distance(c), 0.0)
    }

    private val now = 1_766_000_000_000L
    private fun at(seconds: Double, lat: Double = 53.14, accuracy: Float = 12f, height: Double? = null) =
        Fix(now + (seconds * 1000).toLong(), lat, 8.21, accuracy, height)

    @Test fun acceptsOnlyValidAndSpacedFixes() {
        val filter = FixFilter(10, 0f)
        assertTrue(filter.take(at(0.0), 0, 0))
        assertFalse(filter.take(at(5.0), 0, 5_000))
        assertTrue(filter.take(at(10.0), 0, 10_000))
        assertFalse(filter.take(at(20.0, lat = 91.0), 0, 20_000))
        assertFalse(filter.take(at(20.0, accuracy = 150f), 0, 20_000))
        assertFalse("old measurement", filter.take(at(20.0), 61_000, 20_000))
    }

    @Test fun keepsEveryMeasurementDespiteJitter() {
        val filter = FixFilter(1, 0f)
        val taken = (0 until 60).count { filter.take(at(it + if (it % 2 == 0) 0.0 else -0.02), 0, it * 1000L) }
        assertEquals(60, taken)
    }

    @Test fun restingPhoneStaysConnected() {
        val filter = FixFilter(10, 10f)
        val taken = (0..60).map { at(it * 10.0) }.filter { filter.take(it, 0, it.time - now) }
        assertEquals("one point every two minutes", 6, taken.size)
        assertEquals(1, splitFixes(taken).size)
        assertTrue("movement counts at once", filter.take(at(610.0, lat = 53.141), 0, 610_000))
    }

    @Test fun otherSourcesOnlyWhileGpsIsSilent() {
        val filter = FixFilter(5, 0f)
        assertTrue(filter.take(at(0.0), 0, 0))
        assertFalse(filter.take(at(10.0), 0, 10_000, gps = false))
        assertFalse("too coarse", filter.take(at(40.0, accuracy = 80f), 0, 40_000, gps = false))
        assertTrue(filter.take(at(45.0), 0, 45_000, gps = false))
    }

    @Test fun countsDistanceAndRealAscentOnly() {
        val noise = Summary.of((0..20).map { at(it * 10.0, height = 10.0 + it % 2 * 3) })
        assertEquals(0.0, noise.climb, 0.0)
        val hill = Summary.of(listOf(0.0, 4.0, 9.0, 21.0, 10.0).mapIndexed { i, h -> at(i * 10.0, 53.14 + i * 0.001, height = h) })
        assertEquals(21.0, hill.climb, 0.01)
        assertEquals(11.0, hill.descent, 0.01)
        assertEquals(444.8, hill.metres, 1.0)
    }

    @Test fun drawsFewerPointsButTheSameLine() {
        val line = (0 until 5000).map { at(it * 1.0, 53.0 + it * 0.00001) } + at(5001.0, 53.02).copy(lon = 8.3)
        val drawn = simplify(line)
        assertTrue(drawn.size in 3..10)
        assertEquals(line.first(), drawn.first())
        assertTrue(line[4999] in drawn)
    }

    @Test fun readsPhotoTimeWithZone() {
        assertEquals(1_782_907_200_000L, PhotoHelper.parseTaken("2026:07:01 14:00:00", "+02:00"))
        assertNull(PhotoHelper.parseTaken("0000:00:00 00:00:00", null))
        assertNull(PhotoHelper.parseTaken(null, null))
    }

    @Test fun parsesPairingCodesAndRejectsMalformedInput() {
        val code = "ABCDEFGHJKLMNPQRST23"
        assertEquals(code, pairingCode("$ORIGIN/pair#$code"))
        assertEquals(code, pairingCode("  ${code.lowercase()}  "))
        assertNull(pairingCode("SHORT"))
        assertNull(pairingCode("https://evil.example/pair#$code"))
    }

    @Test fun separatesDatabaseNamesPerWorkspace() {
        assertEquals("tracks.db", databaseName("initial"))
        val id = "11111111-2222-3333-4444-555555555555"
        assertEquals("tracks-$id.db", databaseName(id))
    }

    @Test fun formatsDistancesAndDurationsInGerman() {
        assertEquals("450 m", formatDistance(450.0))
        assertEquals("1,25 km", formatDistance(1250.0))
        assertEquals("1,00 mi", formatDistance(1609.344, miles = true))
        assertEquals("1.234 km", formatDistance(1_234_000.0))
        assertEquals("45 s", formatDuration(45))
        assertEquals("5 Min.", formatDuration(300))
        assertEquals("1 Std. 15 Min.", formatDuration(4500))
    }

    @Test fun filtersPrivacyZonesAndBuildsValidGpx() {
        val zone = PrivacyZone("z1", 53.1400, 8.2100, 200.0)
        val fixes = listOf(
            Fix(1_766_000_000_000L, 53.1300, 8.2100, 8f, 12.0), // outside
            Fix(1_766_000_010_000L, 53.1401, 8.2101, 8f, 14.0), // inside zone
            Fix(1_766_000_020_000L, 53.1500, 8.2100, 8f, 16.5)  // outside
        )
        val segs = TrackExport.sections(fixes, listOf(zone))
        assertEquals(2, segs.size)
        assertEquals(1, segs[0].size)
        assertEquals(1, segs[1].size)
        val gpx = java.io.StringWriter().also { TrackExport.write(it, listOf(ExportTrack("x", "Test & Tour", fixes)), listOf(zone), ExportFormat.GPX) }.toString()
        assertTrue(gpx.contains("<name>Test &amp; Tour</name>"))
        assertTrue(gpx.contains("<ele>12.0</ele>"))
        assertTrue(gpx.contains("<ele>16.5</ele>"))
        assertFalse(gpx.contains("53.1401"))
    }

    @Test fun formatsGermanApiErrors() {
        assertTrue(formatApiError(401).contains("401"))
        assertTrue(formatApiError(403).contains("Freigabe"))
        assertTrue(formatApiError(429).contains("Anfragen"))
    }
}
