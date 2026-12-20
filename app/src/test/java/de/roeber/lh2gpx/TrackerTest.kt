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
    @Test fun neverBridgeHiddenPointsOrSegments() {
        val a = point.copy(position = Position(0, 7))
        val b = a.copy(lon = 1.0, position = Position(0, 8))
        assertEquals(111195.0, trackDistance(listOf(a, b)), 1.0)
        assertEquals(0.0, trackDistance(listOf(a, b.copy(position = Position(0, 9)))), 0.0)
        assertEquals(0.0, trackDistance(listOf(a, b.copy(position = Position(1, 8)))), 0.0)
    }

    @Test fun feedMustAdvance() {
        val cursor = "123.zone.00000000-0000-0000-0000-000000000001"
        assertEquals(cursor, nextCursor("", cursor, true))
        assertEquals(cursor, nextCursor(cursor, cursor, false))
        assertTrue(runCatching { nextCursor(cursor, cursor, true) }.isFailure)
        assertTrue(runCatching { nextCursor(cursor, "", false) }.isFailure)
        assertTrue(runCatching { nextCursor("", "x&limit=1", true) }.isFailure)
    }
}
