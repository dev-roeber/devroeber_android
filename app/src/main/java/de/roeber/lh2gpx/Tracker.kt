package de.roeber.lh2gpx

import kotlin.math.*

enum class Profile(val title: String, val seconds: Int, val metres: Float) {
    ECO("Akkuschonend", 30, 25f),
    NORMAL("Normal", 10, 10f),
    LIVE("Sport", 5, 0f),
    WALKING("Spaziergang", 3, 3f),
    VEHICLE("Fahrzeug", 2, 5f),
    PRECISION("Präzision", 1, 0f)
}

data class Fix(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val altitude: Double? = null,
    val segment: Int? = null,
    val sequence: Int? = null
) {
    fun accepted(now: Long, previous: Fix?, profile: Profile) =
        lat in -90.0..90.0 && lon in -180.0..180.0 && accuracy in 0f..100f &&
            now - time in -5000L..60000L &&
            (previous == null || time - previous.time >= profile.seconds * 1000L)

    fun connectedTo(other: Fix): Boolean = other.time >= time && other.time - time <= 300000L &&
        (segment == null && other.segment == null || segment != null && segment == other.segment && sequence != null && other.sequence == sequence + 1)

    fun distance(other: Fix): Double = if (connectedTo(other)) haversineMetres(lat, lon, other.lat, other.lon) else 0.0
}

fun splitFixes(fixes: List<Fix>): List<List<Fix>> {
    val sections = mutableListOf<MutableList<Fix>>()
    for (fix in fixes) {
        val last = sections.lastOrNull()?.lastOrNull()
        if (last == null || !last.connectedTo(fix)) sections.add(mutableListOf(fix))
        else sections.last().add(fix)
    }
    return sections
}

fun haversineMetres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val a = sin(Math.toRadians(lat1 - lat2) / 2).pow(2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(Math.toRadians(lon1 - lon2) / 2).pow(2)
    return 12742000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

data class PrivacyZone(val id: String, val lat: Double, val lon: Double, val radiusMetres: Double) {
    fun contains(fix: Fix): Boolean = haversineMetres(lat, lon, fix.lat, fix.lon) <= radiusMetres
}

data class WebPhoto(
    val id: String,
    val name: String,
    val taken: String,
    val lat: Double?,
    val lon: Double?
)

data class SyncSnapshot(
    val zones: List<PrivacyZone>,
    val photos: List<WebPhoto>,
    val webTrackIds: List<String>
)

data class WebStatsSummary(
    val year: Int,
    val metres: Long,
    val seconds: Long,
    val climb: Long,
    val points: Long,
    val tracks: Int,
    val activeDays: Int,
    val photos: Int,
    val streak: Int,
    val years: List<Int>
)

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

fun formatApiError(status: Int): String = when (status) {
    409 -> "GPS-Sequenzkonflikt. Lokale Daten bleiben erhalten; bitte prüfen."
    401 -> "Gerät nicht mehr gekoppelt oder Sitzung abgelaufen (401)."
    403 -> "Freigabe im Webkonto deaktiviert (403). Bitte im Webkonto unter „Geräte verwalten“ prüfen."
    404 -> "Ressource nicht gefunden (404)."
    413 -> "Datenmenge zu groß (413)."
    429 -> "Zu viele Anfragen (429). Bitte kurz warten."
    503 -> "Server kurzzeitig nicht erreichbar (503)."
    else -> "Serverfehler (HTTP $status)."
}
