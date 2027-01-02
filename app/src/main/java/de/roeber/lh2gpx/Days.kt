package de.roeber.lh2gpx

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

data class DaySum(val day: String, val metres: Double, val seconds: Long, val climb: Double, val tracks: Int = 1) {
    val date: LocalDate get() = LocalDate.parse(day)
    operator fun plus(o: DaySum) = DaySum(day, metres + o.metres, seconds + o.seconds, climb + o.climb, tracks + o.tracks)
}

/** The best of all days, without any account. */
data class Records(val longest: DaySum, val highest: DaySum?, val streak: Int, val streakEnd: String) {
    companion object {
        /** A day counts from 300 metres, as in the look-back. */
        fun of(days: List<DaySum>): Records? {
            val active = days.filter { it.metres >= 300 }.sortedBy { it.day }
            if (active.isEmpty()) return null
            var run = 0
            var best = 0
            var end = active.first().day
            active.forEachIndexed { i, day ->
                run = if (i > 0 && active[i - 1].date.plusDays(1) == day.date) run + 1 else 1
                if (run > best) { best = run; end = day.day }
            }
            return Records(active.maxBy { it.metres }, active.maxBy { it.climb }.takeIf { it.climb > 0 }, best, end)
        }
    }
}

/** Sums per local day, point by point, so an import of many years never has to fit into memory. */
class DayCounter(private val zone: ZoneId) {
    private val sums = LinkedHashMap<String, DaySum>()
    private var day = ""
    private var from = 0L
    private var until = 0L
    private var sum = Summary()
    private var ms = 0L
    private var before: Fix? = null

    fun add(fix: Fix) {
        if (before == null || fix.time < from || fix.time >= until) {
            close()
            val date = Instant.ofEpochMilli(fix.time).atZone(zone).toLocalDate()
            day = date.toString()
            from = date.atStartOfDay(zone).toInstant().toEpochMilli()
            until = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
        before?.let { if (it.connectedTo(fix)) ms += fix.time - it.time }
        sum.add(fix)
        before = fix
    }

    private fun close() {
        if (before != null) DaySum(day, sum.metres, ms / 1000, sum.climb).let { now -> sums[day] = sums[day]?.plus(now)?.copy(tracks = 1) ?: now }
        before = null; sum = Summary(); ms = 0
    }

    fun result(): List<DaySum> { close(); return sums.values.toList() }
}

/** One track, cut at every local midnight. */
fun daySums(fixes: List<Fix>, zone: ZoneId): List<DaySum> = DayCounter(zone).apply { fixes.forEach(::add) }.result()

/** An import puts many years into one track of the account. Such a track is a collection, not a way. */
const val COLLECTION_MS = 31 * 86_400_000L
val WebTrack.collection get() = last - first > COLLECTION_MS

/** Years with ways, newest first. [counted] comes from the statistics of the account; without it every year an import spans. */
fun yearsOf(web: List<WebTrack>, own: List<TrackInfo>, counted: List<Int>, zone: ZoneId = ZoneId.systemDefault()): List<Int> {
    fun year(time: Long) = Instant.ofEpochMilli(time).atZone(zone).year
    return (own.flatMap { year(it.started)..year(it.last) } + web.filter { !it.collection || counted.isEmpty() }.flatMap { year(it.first)..year(it.last) } + counted)
        .distinct().sortedDescending()
}

/** The track of the account that already contains a recording of this phone. */
fun List<WebTrack>.covering(info: TrackInfo): WebTrack? {
    val middle = info.started + (info.last - info.started) / 2
    return firstOrNull { it.client == info.id } ?: firstOrNull { !it.collection && middle in it.first..it.last }
}

/** Ways per day: the account plus what only this phone has. */
object DayBook {
    private val cached = HashMap<String, Pair<Int, List<DaySum>>>()

    private fun local(context: Context, known: List<WebTrack>) =
        Tracks.get(context, Web.workspace(context)).infos().filter { it.points > 1 && known.covering(it) == null }

    private fun account(context: Context): List<WebTrack> = runCatching { Web(context).savedSnapshot().webTracks }.getOrDefault(emptyList())

    fun days(context: Context, zone: ZoneId = ZoneId.systemDefault()): List<DaySum> {
        val known = account(context)
        val owner = Web.workspace(context)
        val web = if (known.isEmpty()) emptyList() else Mirror.get(context, owner).run { countDays(zone); days() }
        val own = local(context, known).flatMap { info ->
            val day = Instant.ofEpochMilli(info.started).atZone(zone).toLocalDate()
            if (Instant.ofEpochMilli(info.last).atZone(zone).toLocalDate() == day) listOf(DaySum(day.toString(), info.metres, info.seconds, info.climb))
            else synchronized(cached) {
                cached["$zone${info.id}"]?.takeIf { it.first == info.points }?.second
                    ?: daySums(Tracks.get(context, owner).read(info.id), zone).also { cached["$zone${info.id}"] = info.points to it }
            }
        }
        return (web + own).groupBy { it.day }.values.map { it.reduce(DaySum::plus) }.sortedBy { it.day }
    }

    fun lines(context: Context, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<List<Fix>> {
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val tracks = Tracks.get(context, Web.workspace(context))
        return Web(context).run { if (linked()) overview(from, until) else emptyList() } +
            local(context, account(context)).filter { it.started < until && it.last >= from }
                .flatMap { info -> splitFixes(tracks.read(info.id, from - 1).takeWhile { it.time < until }) }.filter { it.size > 1 }
    }

    /** Every way of a [Period], or the newest 60: the account plus what only this phone has, thinned for drawing and in the order of time. */
    fun ways(context: Context, code: Int, zone: ZoneId = ZoneId.systemDefault()): List<List<Fix>> {
        val (start, end) = Period.range(code, zone)
        val known = account(context)
        val tracks = Tracks.get(context, Web.workspace(context))
        val own = local(context, known).filter { it.started < end && it.last >= start }
        val (web, mine) = if (code != 0) Web(context).overview(start, end, if (code == 1) 25.0 else 12.0) to own else {
            val from = (known.filterNot { it.collection }.map { it.first } + own.map { it.started }).sortedDescending().getOrElse(59) { Long.MIN_VALUE }
            val single = known.filterNot { it.collection }
            // With nothing but an import, its last month is what is new.
            (if (single.isEmpty() && own.isEmpty()) known.maxOfOrNull { it.last }?.let { Web(context).overview(it - COLLECTION_MS, it + 1) }.orEmpty()
            else single.filter { it.first >= from }.let { if (it.isEmpty()) emptyList() else Web(context).newest(it) }) to own.filter { it.started >= from }
        }
        return (web + mine.flatMap { info -> splitFixes(tracks.read(info.id, start - 1).takeWhile { it.time < end }).filter { it.size > 1 }.map { simplify(it, 6.0, 20) } }).sortedBy { it.first().time }
    }

    /** The days with a way within [metres] of a place, newest first. */
    fun near(context: Context, lat: Double, lon: Double, metres: Double = 150.0, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        // Wider than asked for, so that a fast way whose points lie far apart is not missed.
        val high = 3_000 / 111_195.0
        val wide = high / kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.05)
        val box = doubleArrayOf(lat - high, lat + high, lon - wide, lon + wide)
        val hits = HashSet<String>()
        var track = ""
        var last: Fix? = null
        val look = { id: String, fix: Fix ->
            val before = last?.takeIf { id == track && it.connectedTo(fix) } ?: fix
            if (metresToLine(lat, lon, before, fix) <= metres) hits += Instant.ofEpochMilli(fix.time).atZone(zone).toLocalDate().toString()
            track = id; last = fix
        }
        val owner = Web.workspace(context)
        val known = account(context)
        if (known.isNotEmpty()) Mirror.get(context, owner).around(box, look)
        val mine = local(context, known).map { it.id }.toSet()
        last = null
        Tracks.get(context, owner).around(box) { id, fix -> if (id in mine) look(id, fix) }
        return hits.sortedDescending()
    }

    fun metres(days: List<DaySum>, from: LocalDate, to: LocalDate) =
        days.sumOf { if (it.day >= from.toString() && it.day <= to.toString()) it.metres else 0.0 }

    fun weekStart(day: LocalDate): LocalDate = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Shade in the calendar: same steps as the iOS app. */
    fun shade(metres: Double) = when {
        metres <= 0 -> 0
        metres < 5_000 -> 1
        metres < 15_000 -> 2
        metres < 40_000 -> 3
        else -> 4
    }
}

/** One kilometre or mile of a track. */
data class Split(val metres: Double, val seconds: Double, val climb: Double)

/** Splits with the time in motion. A rest below 100 m is left out. */
/** Counts full kilometres, or miles, while a recording runs. Time counts from 0.5 m/s, like [splits]. */
class Laps(val length: Double) {
    var count = 0; private set
    /** Seconds in motion of the last full one. */
    var last: Long? = null; private set
    private var metres = 0.0
    private var seconds = 0.0
    val share: Double get() = metres / length

    /** True when this step completed one. */
    fun add(way: Double, time: Double): Boolean {
        if (way <= 0 || time <= 0 || way / time < 0.5) return false
        var left = way
        var full = false
        while (metres + left >= length) {
            val part = length - metres
            last = (seconds + time * part / way).toLong()
            count++; full = true
            left -= part; metres = 0.0; seconds = 0.0
        }
        metres += left
        seconds += time * left / way
        return full
    }

    companion object {
        val unit: Double get() = if (Units.miles.value) 1609.344 else 1000.0
        fun of(fixes: List<Fix>, length: Double = unit) = Laps(length).also { laps ->
            for (i in 1 until fixes.size) laps.add(fixes[i - 1].distance(fixes[i]), (fixes[i].time - fixes[i - 1].time) / 1000.0)
        }
    }
}

fun splits(fixes: List<Fix>, length: Double): List<Split> {
    val out = mutableListOf<Split>()
    var metres = 0.0
    var seconds = 0.0
    var climb = 0.0
    val sum = Summary()
    fixes.forEachIndexed { i, fix ->
        val step = sum.add(fix)
        climb += step.climb
        if (i == 0) return@forEachIndexed
        val time = (fix.time - fixes[i - 1].time) / 1000.0
        if (step.metres <= 0 || time <= 0 || step.metres / time < 0.5) return@forEachIndexed
        var left = step.metres
        while (metres + left >= length) {
            val share = length - metres
            out += Split(length, seconds + time * share / step.metres, climb)
            left -= share
            metres = 0.0; seconds = 0.0; climb = 0.0
        }
        metres += left
        seconds += time * left / step.metres
    }
    if (metres >= 100) out += Split(metres, seconds, climb)
    return out
}

/** Speed per leg in metres per second, smoothed over neighbours; 0 where nothing connects two points. */
fun legSpeeds(fixes: List<Fix>): DoubleArray {
    val n = (fixes.size - 1).coerceAtLeast(0)
    val way = DoubleArray(n + 1)
    val time = DoubleArray(n + 1)
    for (i in 0 until n) {
        val on = fixes[i].connectedTo(fixes[i + 1])
        way[i + 1] = way[i] + if (on) fixes[i].distance(fixes[i + 1]) else 0.0
        time[i + 1] = time[i] + if (on) (fixes[i + 1].time - fixes[i].time) / 1000.0 else 0.0
    }
    return DoubleArray(n) { i ->
        if (!fixes[i].connectedTo(fixes[i + 1])) return@DoubleArray 0.0
        var a = i
        var b = i
        while (a > 0 && i - a < 2 && fixes[a - 1].connectedTo(fixes[a])) a--
        while (b < n - 1 && b - i < 2 && fixes[b + 1].connectedTo(fixes[b + 2])) b++
        (way[b + 1] - way[a]) / (time[b + 1] - time[a]).coerceAtLeast(0.001)
    }
}

/** Slow to fast, same colours as the iOS app. */
val SPEED_COLORS = listOf("#2563EB", "#0891B2", "#16A34A", "#F59E0B", "#DC2626")

/** Pieces of a track with their speed step. The limits come from the track itself. */
fun speedBands(fixes: List<Fix>): List<Pair<Int, List<Fix>>> {
    val speeds = legSpeeds(fixes)
    val moving = speeds.filter { it >= 0.5 }.sorted()
    val limits = if (moving.isEmpty()) emptyList() else listOf(0.2, 0.4, 0.6, 0.8).map { moving[(it * (moving.size - 1)).toInt()] }
    val out = mutableListOf<Pair<Int, MutableList<Fix>>>()
    speeds.forEachIndexed { i, v ->
        if (!fixes[i].connectedTo(fixes[i + 1])) return@forEachIndexed
        val band = limits.count { v > it }
        val last = out.lastOrNull()
        if (last != null && last.first == band && last.second.last() === fixes[i]) last.second += fixes[i + 1]
        else out += band to mutableListOf(fixes[i], fixes[i + 1])
    }
    return out
}
