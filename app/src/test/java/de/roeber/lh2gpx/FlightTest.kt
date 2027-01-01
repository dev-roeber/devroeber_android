package de.roeber.lh2gpx

import org.junit.Assert.*
import org.junit.Test

class FlightTest {
    /** 10 km to the north, 10 m/s, climbing 200 m. */
    private val north = (0..1000).map { Fix(1_766_300_400_000L + it * 1000L, 53.0 + it * 10 / 111_195.0, 8.0, 5f, it * 0.2, speed = 10f, sequence = it) }

    @Test fun aFlightGoesByDistance() {
        val flight = Flight(north)
        assertEquals(10_000.0, flight.metres, 20.0)
        assertEquals(40.0, flight.seconds, 0.1)
        assertEquals(60.0, Flight((0..1000).map { north[it].copy(lat = 53.0 + it * 50 / 111_195.0) }).seconds, 0.0)
        val middle = flight.at(flight.metres / 2)
        assertEquals(10.0, middle.speed, 0.1)
        assertEquals(100.0, middle.height!!, 0.5)
        assertEquals(0.0, flight.heading(0.0)!!, 0.01)
        assertEquals(0.0, flight.heading(flight.metres)!!, 0.01)
        assertEquals(flight.metres / 6, flight.camera, 0.1)
        assertEquals(1, flight.flown(5000.0).size)
        assertTrue(flight.flown(0.0).isEmpty())
    }

    @Test fun aPauseTakesNoDistance() {
        val two = north.take(100) + north.drop(600).map { it.copy(part = 1) }
        val flight = Flight(two)
        assertEquals(990.0 + 4000.0, flight.metres, 20.0)
        assertEquals(2, flight.flown(3000.0).size)
    }

    @Test fun shortAndEmptyWaysDoNotFly() {
        assertFalse(Flight(emptyList()).possible)
        assertFalse(Flight(north.take(2)).possible)
    }

    @Test fun turnsTheShortWay() {
        assertEquals(0.0, Flight.turn(350.0, 10.0, 0.5), 1e-9)
        assertEquals(350.0, Flight.turn(10.0, 330.0, 0.5), 1e-9)
    }

    @Test fun reliefNeedsHeights() {
        val relief = Relief.of(north)!!
        assertEquals(12, relief.factor)
        assertTrue(relief.x.size <= 400)
        assertEquals(0.24f, relief.z.max(), 0.02f)
        assertNull(Relief.of(north.map { it.copy(altitude = 5.0) }))
        assertNull(Relief.of(north.map { it.copy(altitude = null) }))
    }

    @Test fun outlineStaysSmall() {
        val lines = outline(north)
        assertTrue(lines.sumOf { it.size } <= 41)
        assertTrue(lines.flatten().all { it.first in 0f..1f && it.second in 0f..1f })
    }

    @Test fun findsWaysByNameAndDate() {
        val way = Way("a", "Runde ums Meer", 1_766_300_400_000L, 5, 1000.0, false)
        assertTrue(way.matches("meer 2025"))
        assertTrue(way.matches(""))
        assertFalse(way.matches("meer 2024"))
    }

    @Test fun lapsMatchTheSplits() {
        val laps = Laps.of(north, 1000.0)
        val all = splits(north, 1000.0).filter { it.metres >= 1000 }
        assertEquals(all.size, laps.count)
        assertEquals(all.last().seconds, laps.last!!.toDouble(), 1.5)
        assertFalse(Laps(1000.0).add(10.0, 100.0))
    }

    @Test fun clock() {
        assertEquals("0:05", stopwatch(5)); assertEquals("59:59", stopwatch(3599)); assertEquals("1:00:01", stopwatch(3601))
    }
}
