package de.roeber.lh2gpx

import org.junit.Assert.*
import org.junit.Test

class TrackerTest {
    private val point = Fix(100000, 0.0, 0.0, 10f)
    @Test fun filters() {
        assertTrue(point.accepted(100000, null, Profile.NORMAL))
        assertFalse(point.accepted(160001, null, Profile.NORMAL))
        assertFalse(point.copy(accuracy = 101f).accepted(100000, null, Profile.NORMAL))
        assertFalse(point.copy(lat = Double.NaN).accepted(100000, null, Profile.NORMAL))
        for (profile in Profile.entries) {
            val t = point.time + profile.seconds * 1000L
            assertTrue(point.copy(time = t).accepted(t, point, profile))
            assertFalse(point.copy(time = t - 1).accepted(t, point, profile))
        }
    }
    @Test fun accountSeparation() {
        assertEquals("tracks.db", databaseName("initial"))
        val next = java.util.UUID.randomUUID().toString()
        assertNotEquals(databaseName("initial"), databaseName(next))
        assertTrue(runCatching { databaseName("../tracks") }.isFailure)
    }
    @Test fun distance() {
        assertEquals(111195.0, point.distance(point.copy(lon = 1.0)), 1.0)
    }
    @Test fun pairing() {
        val code = "ABCDEFGHIJKLMNOP2345"
        assertEquals(code, pairingCode("$ORIGIN/pair#$code"))
        assertEquals(code, pairingCode(code.lowercase()))
        assertNull(pairingCode("https://example.org/pair#$code"))
        assertNull(pairingCode(code + "0"))
    }
    @Test fun formatting() {
        assertEquals("420 m", formatDistance(420.0))
        assertEquals("1,50 km", formatDistance(1500.0))
        assertEquals("45 s", formatDuration(45))
        assertEquals("2 Min. 5 s", formatDuration(125))
        assertEquals("2 Std.", formatDuration(7200))
        assertEquals("1 Std. 30 Min.", formatDuration(5400))
    }
}
