package de.roeber.lh2gpx

import kotlin.math.*

enum class Profile(val title: String, val seconds: Int, val metres: Float) {
    ECO("Akkuschonend", 30, 25f),
    NORMAL("Normal", 10, 10f),
    LIVE("Hochfrequenz", 5, 0f)
}

data class Fix(val time: Long, val lat: Double, val lon: Double, val accuracy: Float) {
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

fun formatDistance(metres: Double): String {
    if (metres < 1000.0) return "${metres.roundToInt()} m"
    return String.format(java.util.Locale.GERMANY, "%.2f km", metres / 1000.0)
}

fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    if (s < 60L) return "$s s"
    val mins = s / 60L
    val remSec = s % 60L
    if (mins < 60L) return if (remSec > 0L) "$mins Min. $remSec s" else "$mins Min."
    val hrs = mins / 60L
    val remMin = mins % 60L
    return if (remMin > 0L) "$hrs Std. $remMin Min." else "$hrs Std."
}
