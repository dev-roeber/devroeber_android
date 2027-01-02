package de.roeber.lh2gpx

import kotlin.math.*

/**
 * One way, measured by its distance: where it is after so many metres, and how fast and how high.
 * Gaps and pauses take no distance, so a flight jumps over them. Same values as the iOS app.
 */
class Flight(fixes: List<Fix>) {
    class Spot(val lat: Double, val lon: Double, val time: Long, val metres: Double, val speed: Double, val height: Double?)

    private val points = fixes
    private val way = DoubleArray(fixes.size).also { w -> for (i in 1 until w.size) w[i] = w[i - 1] + fixes[i - 1].distance(fixes[i]) }
    val metres: Double = way.lastOrNull() ?: 0.0
    val possible: Boolean get() = metres >= 50

    /** 20 seconds plus 2 per kilometre, at most a minute. */
    val seconds: Double = (20 + 2 * metres / 1000).coerceAtMost(60.0)

    private val speeds: DoubleArray = DoubleArray(PARTS).also { out ->
        if (metres <= 0) return@also
        val length = DoubleArray(PARTS)
        val time = DoubleArray(PARTS)
        for (i in 1 until points.size) {
            val step = way[i] - way[i - 1]
            if (step <= 0) continue
            val part = ((way[i] + way[i - 1]) / 2 / metres * PARTS).toInt().coerceIn(0, PARTS - 1)
            length[part] += step
            time[part] += (points[i].time - points[i - 1].time) / 1000.0
        }
        var last = 0.0
        for (p in 0 until PARTS) { if (time[p] > 0) last = length[p] / time[p]; out[p] = last }
    }

    private fun index(at: Double): Int {
        val found = way.binarySearch(at)
        return (if (found >= 0) found else -found - 1).coerceIn(1, points.lastIndex)
    }

    fun at(metresFromStart: Double): Spot {
        val at = metresFromStart.coerceIn(0.0, metres)
        if (points.size < 2) return points.first().let { Spot(it.lat, it.lon, it.time, 0.0, 0.0, it.altitude) }
        val i = index(at)
        val a = points[i - 1]
        val b = points[i]
        val length = way[i] - way[i - 1]
        val t = if (length > 0) (at - way[i - 1]) / length else 1.0
        val low = a.altitude?.takeIf { it.isFinite() }
        val high = b.altitude?.takeIf { it.isFinite() }
        return Spot(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t, a.time + ((b.time - a.time) * t).toLong(), at,
            speeds[(at / metres.coerceAtLeast(1e-9) * PARTS).toInt().coerceIn(0, PARTS - 1)],
            if (low != null && high != null) low + (high - low) * t else high ?: low)
    }

    /** The camera looks at a point 3 % of the way ahead, at least 60 m and at most 2 km. */
    fun heading(at: Double): Double? {
        val ahead = (metres * 0.03).coerceIn(60.0, 2000.0)
        val from = at((at).coerceAtMost((metres - ahead).coerceAtLeast(0.0)))
        val to = at(from.metres + ahead)
        val east = (to.lon - from.lon) * cos(Math.toRadians(from.lat))
        val north = to.lat - from.lat
        return if (hypot(east, north) < 1e-7) null else (Math.toDegrees(atan2(east, north)) + 360) % 360
    }

    /** Distance of the camera in metres. */
    val camera: Double = (metres / 6).coerceIn(500.0, 12_000.0)

    /** The flown part, in pieces that belong together. */
    fun flown(at: Double): List<List<Fix>> {
        if (points.size < 2 || at <= 0) return emptyList()
        val spot = at(at)
        val last = points[index(at) - 1]
        return splitFixes(points.subList(0, index(at)) + last.copy(lat = spot.lat, lon = spot.lon, sequence = last.sequence?.plus(1))).filter { it.size > 1 }
    }

    companion object {
        const val PARTS = 120

        /** Map zoom for a camera that far away; the map measures it in heights of its window. */
        fun zoom(distance: Double, lat: Double, windowDp: Double): Double =
            (ln(78_271.517 * cos(Math.toRadians(lat)) * 1.5 * windowDp.coerceAtLeast(100.0) / distance) / ln(2.0)).coerceIn(3.0, 18.0)

        /** Turns towards [to] the short way round. */
        fun turn(from: Double, to: Double, share: Double): Double = (from + ((to - from + 540) % 360 - 180) * share + 360) % 360
    }
}

/** Where the newest part of a recording leads: the direction of its last 30 metres, null while that is unknown. */
fun courseOf(fixes: List<Fix>): Double? {
    val to = fixes.lastOrNull() ?: return null
    for (i in fixes.lastIndex - 1 downTo 0) {
        val from = fixes[i]
        if (!from.connectedTo(fixes[i + 1])) return null
        if (haversineMetres(from.lat, from.lon, to.lat, to.lon) < 30) continue
        return (Math.toDegrees(atan2((to.lon - from.lon) * cos(Math.toRadians(to.lat)), to.lat - from.lat)) + 360) % 360
    }
    return null
}

/** A way as a band standing on a plate: x and y in -0.5..0.5 of the longer side, z upwards. */
class Relief private constructor(val x: FloatArray, val y: FloatArray, val z: FloatArray, val joined: BooleanArray, val band: IntArray, val factor: Int,
                                 val wide: Float, val deep: Float) {
    companion object {
        /** Null without heights or on flat ground. */
        fun of(fixes: List<Fix>): Relief? {
            val high = fixes.filter { it.altitude?.isFinite() == true }
            if (high.size < 2) return null
            val low = high.minOf { it.altitude!! }
            val span = high.maxOf { it.altitude!! } - low
            if (span < 10) return null
            val colors = HashMap<Long, Int>()
            speedBands(high).forEach { (band, part) -> part.drop(1).forEach { colors[it.time] = band } }
            val step = (high.size - 1) / 399 + 1
            val pick = high.indices.filter { it % step == 0 || it == high.lastIndex }
            val east = cos(Math.toRadians(high.first().lat)) * 111_195
            val left = high.minOf { it.lon }; val right = high.maxOf { it.lon }
            val south = high.minOf { it.lat }; val north = high.maxOf { it.lat }
            val side = maxOf((right - left) * east, (north - south) * 111_195, 50.0)
            val factor = (0.25 * side / span).toInt().coerceAtLeast(1)
            fun each(f: (Fix) -> Double) = FloatArray(pick.size) { f(high[pick[it]]).toFloat() }
            return Relief(each { (it.lon - (left + right) / 2) * east / side }, each { (it.lat - (south + north) / 2) * 111_195 / side },
                each { (it.altitude!! - low) * factor / side },
                BooleanArray(pick.size) { n -> n > 0 && (pick[n - 1] until pick[n]).all { high[it].connectedTo(high[it + 1]) } },
                IntArray(pick.size) { colors[high[pick[it]].time] ?: 0 }, factor, ((right - left) * east / side).toFloat(), ((north - south) * 111_195 / side).toFloat())
        }
    }
}

/** Outline of a way for lists: at most 40 points in a square of 0..1. */
fun outline(fixes: List<Fix>): List<List<Pair<Float, Float>>> {
    if (fixes.size < 2) return emptyList()
    val east = cos(Math.toRadians(fixes.first().lat))
    val left = fixes.minOf { it.lon } * east
    val top = fixes.maxOf { it.lat }
    val wide = fixes.maxOf { it.lon } * east - left
    val high = top - fixes.minOf { it.lat }
    val side = maxOf(wide, high, 1e-5)
    val step = (fixes.size - 1) / 39 + 1
    val pick = fixes.indices.filter { it % step == 0 || it == fixes.lastIndex }.map { fixes[it] }
    val out = mutableListOf<MutableList<Pair<Float, Float>>>()
    pick.forEachIndexed { i, f ->
        if (i == 0 || pick[i - 1].part != f.part || pick[i - 1].segment != f.segment) out += mutableListOf<Pair<Float, Float>>()
        out.last() += ((f.lon * east - left + (side - wide) / 2) / side).toFloat() to ((top - f.lat + (side - high) / 2) / side).toFloat()
    }
    return out.filter { it.size > 1 }
}
