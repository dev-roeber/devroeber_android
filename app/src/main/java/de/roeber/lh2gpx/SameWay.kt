package de.roeber.lh2gpx

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What is needed to recognise a way again: twenty places at even distances, its length and the time in motion. */
class WayPrint(val id: String, val web: Boolean, val time: Long, val metres: Double, val seconds: Long, val places: List<Pair<Double, Double>>) {
    companion object {
        const val PLACES = 20
        const val LEAST = 500.0
        private const val REACH = 60.0

        /** Metres so far at every point. Gaps count in a straight line, so both ways measure alike. */
        private fun sums(fixes: List<Fix>) = DoubleArray(fixes.size).also { a -> for (i in 1 until fixes.size) a[i] = a[i - 1] + haversineMetres(fixes[i - 1].lat, fixes[i - 1].lon, fixes[i].lat, fixes[i].lon) }

        fun of(id: String, web: Boolean, fixes: List<Fix>): WayPrint? {
            if (fixes.size < 2) return null
            val sums = sums(fixes)
            val metres = sums.last()
            if (metres < LEAST) return null
            var i = 1
            val places = (0 until PLACES).map { n ->
                val at = metres * n / (PLACES - 1)
                while (i < fixes.lastIndex && sums[i] < at) i++
                val t = if (sums[i] > sums[i - 1]) ((at - sums[i - 1]) / (sums[i] - sums[i - 1])).coerceIn(0.0, 1.0) else 0.0
                fixes[i - 1].lat + (fixes[i].lat - fixes[i - 1].lat) * t to fixes[i - 1].lon + (fixes[i].lon - fixes[i - 1].lon) * t
            }
            return WayPrint(id, web, fixes.first().time, metres, movingSeconds(fixes), places)
        }

        /** Same way, same direction: 18 of 20 places lie within 60 metres of the matching stretch. */
        fun same(fixes: List<Fix>, other: WayPrint): Boolean {
            if (fixes.size < 2) return false
            val first = other.places.first()
            // Cheap first look, before every point is measured.
            if (haversineMetres(fixes.first().lat, fixes.first().lon, first.first, first.second) > maxOf(500.0, other.metres * 0.1)) return false
            val sums = sums(fixes)
            val metres = sums.last()
            if (metres < LEAST || other.metres < metres * 0.9 || other.metres > metres * 1.1) return false
            var start = 1
            return other.places.withIndex().count { (n, place) ->
                val at = metres * n / (PLACES - 1)
                while (start < fixes.lastIndex && sums[start] < at - metres * 0.05) start++
                var i = start
                var hit = false
                while (!hit && i < fixes.size && sums[i - 1] <= at + metres * 0.05) { hit = metresToLine(place.first, place.second, fixes[i - 1], fixes[i]) <= REACH; i++ }
                hit
            } >= 18
        }
    }
}

object SameWays {
    private val cache = LruCache<String, Any>(4000)

    /** Every time this way was taken, newest first, itself included. */
    fun find(context: Context, id: String, web: Boolean, fixes: List<Fix>): List<WayPrint> {
        val own = WayPrint.of(id, web, fixes) ?: return emptyList()
        val owner = Web.workspace(context)
        val account = if (Web(context).linked()) Web(context).savedSnapshot().webTracks else emptyList()
        val tracks = Tracks.get(context, owner)
        fun print(key: String, load: () -> WayPrint?): WayPrint? = (cache.get(key) ?: (load() ?: Unit).also { cache.put(key, it) }) as? WayPrint
        val here = tracks.infos()
        val self = here.firstOrNull { it.id == id }?.let { account.covering(it)?.id }
        val mine = here.filter { it.finished && it.id != id && it.metres >= WayPrint.LEAST && account.covering(it) == null }
            .mapNotNull { info -> print("$owner/${info.id}/${info.points}") { WayPrint.of(info.id, false, tracks.read(info.id)) } }
        val theirs = account.filter { !it.collection && it.id != id && it.id != self }
            .mapNotNull { t -> print("$owner/${t.id}/${t.points}") { runCatching { WayPrint.of(t.id, true, Mirror.get(context, owner).read(t.id)) }.getOrNull() } }
        return ((mine + theirs).filter { WayPrint.same(fixes, it) } + own).sortedByDescending { it.time }
    }
}

/** How this time compares with the other times on the same way. */
@Composable
fun SameWayCard(id: String, web: Boolean, fixes: List<Fix>, revision: Int, onOpen: (WayPrint) -> Unit) {
    val context = LocalContext.current.applicationContext
    val all by produceState(emptyList<WayPrint>(), id, fixes, revision) { value = emptyList(); value = withContext(Dispatchers.IO) { runCatching { SameWays.find(context, id, web, fixes) }.getOrDefault(emptyList()) } }
    if (all.size < 2) return
    val best = all.minBy { it.seconds }
    val now = all.first { it.id == id }
    var whole by remember(id) { mutableStateOf(false) }
    GelaendeCard(title = "Gleicher Weg", subtitle = "${all.size}-mal in dieser Richtung. Zeiten ohne Pausen.") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Bestzeit", stopwatch(best.seconds))
            KpiTile(Modifier.weight(1f), "Schnitt", stopwatch(all.map { it.seconds }.average().toLong()))
        }
        Text(if (now === best) "Das ist deine Bestzeit." else "${stopwatch(now.seconds - best.seconds)} langsamer als deine Bestzeit.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        (if (whole) all else all.take(5)).forEach { way ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = way !== now) { onOpen(way) }.padding(vertical = 6.dp)) {
                Text(formatDate(way.time) + if (way === now) ", diese" else "", Modifier.weight(1f), fontWeight = if (way === now) FontWeight.Bold else FontWeight.Normal)
                Text(stopwatch(way.seconds) + if (way === best) " ★" else "", fontWeight = if (way === best) FontWeight.Bold else FontWeight.Normal)
            }
        }
        if (all.size > 5 && !whole) TextButton({ whole = true }) { Text("Alle ${all.size} zeigen") }
    }
}
