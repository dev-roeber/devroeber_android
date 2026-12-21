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

    @Test fun acceptsOnlyValidAndSpacedFixes() {
        val now = 1_766_000_000_000L
        val first = Fix(now - 20_000, 53.14, 8.21, 12f, 18.5)
        assertTrue(first.accepted(now, null, Profile.NORMAL))
        assertFalse(Fix(now - 15_000, 53.14, 8.21, 12f).accepted(now, first, Profile.NORMAL))
        assertTrue(Fix(now - 5_000, 53.141, 8.211, 15f).accepted(now, first, Profile.NORMAL))
        assertFalse(Fix(now - 5_000, 91.0, 8.21, 12f).accepted(now, null, Profile.NORMAL))
        assertFalse(Fix(now - 5_000, 53.14, 8.21, 150f).accepted(now, null, Profile.NORMAL))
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
        val segs = GpxExport.filterPrivacyZones(fixes, listOf(zone))
        assertEquals(2, segs.size)
        assertEquals(1, segs[0].size)
        assertEquals(1, segs[1].size)
        val gpx = GpxExport.buildGpx("Test & Tour", fixes, listOf(zone))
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
