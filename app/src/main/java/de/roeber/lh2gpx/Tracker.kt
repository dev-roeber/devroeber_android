package de.roeber.lh2gpx

import kotlin.math.*

enum class Profile(val title: String, val seconds: Int, val metres: Float) {
    ECO("Akkuschonend", 30, 25f),
    NORMAL("Normal", 10, 10f),
    LIVE("Hochfrequenz", 5, 0f)
}

data class Fix(val time: Long, val lat: Double, val lon: Double, val accuracy: Float, val position: Position? = null, val altitude: Double? = null) {
    fun accepted(now: Long, previous: Fix?, profile: Profile) =
        lat in -90.0..90.0 && lon in -180.0..180.0 && accuracy in 0f..100f &&
            now - time in -5000L..60000L &&
            (previous == null || time - previous.time >= profile.seconds * 1000L)

    fun distance(other: Fix): Double {
        val a = sin(Math.toRadians(lat - other.lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) *
            sin(Math.toRadians(lon - other.lon) / 2).pow(2)
        return 12742000 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

const val ORIGIN = "https://lh2gpx.devroeber.de"
fun pairingCode(raw: String): String? {
    if (raw.length > 100 || raw.any { it.code > 127 }) return null
    return raw.trim().removePrefix("$ORIGIN/pair#").uppercase()
        .takeIf { it.matches(Regex("[A-Z2-7]{20}")) }
}

fun databaseName(owner: String): String {
    if (owner == "initial") return "tracks.db"
    return "tracks-${java.util.UUID.fromString(owner)}.db"
}

data class Position(val segment: Long, val sequence: Long) : Comparable<Position> {
    override fun compareTo(other: Position) = compareValuesBy(this, other, Position::segment, Position::sequence)
    fun follows(previous: Position) = segment == previous.segment && sequence == previous.sequence + 1
}

fun Fix.continues(previous: Fix) = if (position == null) previous.position == null
    else previous.position?.let { position.follows(it) } == true

fun trackDistance(points: List<Fix>): Double {
    var total = 0.0
    for (i in 1 until points.size) {
        if (points[i].continues(points[i - 1])) total += points[i - 1].distance(points[i])
    }
    return total
}

fun nextCursor(previous: String, cursor: String, more: Boolean): String {
    require(cursor.isEmpty() || cursor.matches(Regex("[0-9]+[.](track|photo|settings|zone)[.][a-f0-9-]{36}")))
    require(!more || previous != cursor)
    require(previous.isEmpty() || cursor.isNotEmpty())
    return cursor
}
