package de.roeber.lh2gpx

import kotlin.math.*

enum class Profile(val title: String, val seconds: Int, val metres: Float, val liveSeconds: Int, val text: String) {
    ECO("Energiesparend", 30, 25f, 45, "Alle 30 s. Für ganze Tage."),
    NORMAL("Alltag", 10, 10f, 15, "Alle 10 s. Passt fast immer."),
    LIVE("Sport", 5, 0f, 5, "Alle 5 s, sehr genau. Für Laufen und Rad."),
    WALKING("Spaziergang", 3, 3f, 5, "Alle 3 s. Zeigt auch kleine Wege."),
    VEHICLE("Fahrzeug", 2, 5f, 3, "Alle 2 s. Für Auto und Bahn."),
    PRECISION("Präzision", 1, 0f, 3, "Jede Sekunde. Braucht am meisten Akku."),
    INDIVIDUAL("Individuell", 10, 0f, 15, "Abstand selbst wählen.")
}

data class Fix(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val altitude: Double? = null,
    val segment: Int? = null,
    val sequence: Int? = null,
    val speed: Float? = null,
    /** Steps since the point before, null when nothing counted them. */
    val steps: Int? = null,
    /** Counts the pauses before this point. Nothing connects the points around a pause. */
    val part: Int = 0
) {
    val valid: Boolean
        get() = lat in -90.0..90.0 && lon in -180.0..180.0 && accuracy in 0f..100f

    fun connectedTo(other: Fix): Boolean = part == other.part && other.time >= time && other.time - time <= 300000L &&
        (segment == null && other.segment == null || segment != null && segment == other.segment && sequence != null && other.sequence == sequence + 1)

    fun distance(other: Fix): Double = if (connectedTo(other)) haversineMetres(lat, lon, other.lat, other.lon) else 0.0
}

/** Decides which measurements belong into the recording. */
class FixFilter(private val seconds: Int, private val metres: Float, var last: Fix? = null) {
    companion object {
        /** A resting phone still reports now and then: keeps long stays connected and measurable. */
        const val REST_MS = 120_000L
        const val MAX_AGE_MS = 60_000L
        const val FALLBACK_ACCURACY = 50f
    }

    /** GPS measurements arrive a few milliseconds early; a strict limit dropped every second one. */
    private val minimum = seconds * 1000L - minOf(500L, seconds * 200L)

    private var lastGps = Long.MIN_VALUE / 2

    /** How often GPS is asked at the moment, less often at rest. */
    var interval = seconds

    /** [ageMs] and [nowMs] come from the monotonic clock, so a wrong device clock loses no points. */
    fun take(fix: Fix, ageMs: Long, nowMs: Long, gps: Boolean = true) = usable(fix, ageMs, nowMs, gps) && spaced(fix)

    /** Fresh, precise enough and from the better source. */
    fun usable(fix: Fix, ageMs: Long, nowMs: Long, gps: Boolean): Boolean {
        if (!fix.valid || ageMs > MAX_AGE_MS) return false
        if (gps) lastGps = nowMs
        else if (fix.accuracy > FALLBACK_ACCURACY || nowMs - lastGps < maxOf(30_000L, interval * 3000L)) return false
        return true
    }

    /** Far enough from the point before, in time and place. A phone at a standstill only needs a sign now and then. */
    fun spaced(fix: Fix, least: Float = 0f): Boolean {
        val previous = last
        if (previous != null) {
            val waited = fix.time - previous.time
            if (waited < minimum) return false
            if (waited < REST_MS && haversineMetres(previous.lat, previous.lon, fix.lat, fix.lon) < maxOf(metres, least)) return false
        }
        last = fix
        return true
    }
}

/** Distance and ascent, point by point, so that a long recording never has to be read again. */
class Summary {
    var metres = 0.0; private set
    var climb = 0.0; private set
    var descent = 0.0; private set
    private var previous: Fix? = null
    private var level: Double? = null

    fun copy() = Summary().also {
        it.metres = metres; it.climb = climb; it.descent = descent; it.previous = previous; it.level = level
    }

    data class Step(val metres: Double, val climb: Double)

    fun add(fix: Fix): Step {
        val before = previous
        previous = fix
        val way = before?.distance(fix) ?: 0.0
        if (before != null && !before.connectedTo(fix)) level = null
        var up = 0.0
        val height = fix.altitude?.takeIf { it.isFinite() }
        if (height != null) {
            val from = level
            when {
                from == null -> level = height
                height - from >= CLIMB_STEP -> { up = height - from; level = height }
                from - height >= CLIMB_STEP -> { descent += from - height; level = height }
            }
        }
        metres += way
        climb += up
        return Step(way, up)
    }

    companion object {
        /** GPS heights wobble by several metres; smaller steps are noise, not ascent. */
        const val CLIMB_STEP = 5.0
        fun of(fixes: List<Fix>) = Summary().apply { fixes.forEach { add(it) } }
    }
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

/**
 * Fewer points for drawing (Douglas-Peucker). Tolerance in metres; the stored
 * recording and all figures keep every point.
 */
fun simplify(points: List<Fix>, tolerance: Double = 3.0, from: Int = 500): List<Fix> {
    if (points.size < from) return points
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    val open = ArrayDeque<Pair<Int, Int>>().apply { add(0 to points.lastIndex) }
    while (open.isNotEmpty()) {
        val (first, to) = open.removeLast()
        if (to - first < 2) continue
        val a = points[first]
        val scale = 111_195.0
        val east = scale * cos(Math.toRadians(a.lat))
        val bx = (points[to].lon - a.lon) * east
        val by = (points[to].lat - a.lat) * scale
        val length = bx * bx + by * by
        var far = tolerance
        var index = -1
        for (i in first + 1 until to) {
            val x = (points[i].lon - a.lon) * east
            val y = (points[i].lat - a.lat) * scale
            val t = if (length == 0.0) 0.0 else ((x * bx + y * by) / length).coerceIn(0.0, 1.0)
            val d = hypot(x - t * bx, y - t * by)
            if (d > far) { far = d; index = i }
        }
        if (index > 0) { keep[index] = true; open.add(first to index); open.add(index to to) }
    }
    return points.filterIndexed { i, _ -> keep[i] }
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
    val miles: Boolean,
    val webTracks: List<WebTrack>
)

data class WebTrack(val id: String, val first: Long, val last: Long, val points: Int, val name: String? = null, val client: String? = null)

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

/** Unit of all displayed distances. Observed by the user interface. */
object Units { val miles = androidx.compose.runtime.mutableStateOf(false) }

fun formatDistance(metres: Double, miles: Boolean = Units.miles.value): String {
    val german = java.util.Locale.GERMANY
    val unit = if (miles) "mi" else "km"
    val large = metres / if (miles) 1609.344 else 1000.0
    return when {
        miles && large < 0.1 -> "${(metres / 0.3048).roundToInt()} ft"
        !miles && metres < 1000.0 -> "${metres.roundToInt()} m"
        large < 100 -> String.format(german, "%.2f %s", large, unit)
        else -> String.format(german, "%,.0f %s", large, unit)
    }
}

fun formatHeight(metres: Double, miles: Boolean = Units.miles.value): String =
    if (miles) String.format(java.util.Locale.GERMANY, "%,.0f ft", metres / 0.3048)
    else String.format(java.util.Locale.GERMANY, "%,.0f m", metres)

fun formatSpeed(metresPerSecond: Double, miles: Boolean = Units.miles.value): String =
    if (miles) String.format(java.util.Locale.GERMANY, "%.1f mph", metresPerSecond * 2.236936)
    else String.format(java.util.Locale.GERMANY, "%.1f km/h", metresPerSecond * 3.6)

fun formatDate(ms: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy", java.util.Locale.GERMANY)
        .withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(ms))

fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    if (s < 60L) return "$s s"
    val mins = s / 60L
    val remSec = s % 60L
    if (mins < 60L) return if (remSec > 0L) "$mins Min. $remSec s" else "$mins Min."
    val hrs = mins / 60L
    val remMin = mins % 60L
    return if (remMin > 0L && hrs < 100) "$hrs Std. $remMin Min." else "$hrs Std."
}

/** 0:07, 12:45 or 1:02:03, for a clock that runs. */
fun stopwatch(seconds: Long): String = seconds.coerceAtLeast(0).let { s ->
    if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

fun formatClock(ms: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.GERMANY)
        .withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(ms))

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

/** Time in motion: legs faster than 0.5 m/s, gaps left out. */
fun movingSeconds(fixes: List<Fix>): Long = fixes.zipWithNext { a, b ->
    val ms = b.time - a.time
    if (ms > 0 && a.distance(b) / (ms / 1000.0) >= 0.5) ms else 0L
}.sum() / 1000
