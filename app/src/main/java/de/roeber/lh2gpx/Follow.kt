package de.roeber.lh2gpx

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hiking
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A way to follow: a recording or a planned tour. Only places count, no times. */
class Route(val id: String, val name: String, val points: List<Fix>) {
    /** Metres from the start to every point. */
    val along: DoubleArray = DoubleArray(points.size).also { a -> for (i in 1 until points.size) a[i] = a[i - 1] + haversineMetres(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon) }
    val metres get() = along.lastOrNull() ?: 0.0
    val usable get() = points.size > 1 && metres >= 100

    fun reversed() = of(id, name, points.asReversed())

    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("points", JSONArray().apply { points.forEach { put(JSONArray().put(it.lat).put(it.lon)) } })

    companion object {
        /** Thinned to what a walker can notice. The times only keep the order. */
        fun of(id: String, name: String, points: List<Fix>) = Route(id, name, simplify(points.mapIndexed { i, p -> Fix(i.toLong(), p.lat, p.lon, 0f) }, 4.0, 50).mapIndexed { i, p -> p.copy(time = i.toLong()) })
        fun of(o: JSONObject): Route = o.getJSONArray("points").let { a -> Route(o.getString("id"), o.getString("name"), (0 until a.length()).map { i -> a.getJSONArray(i).let { Fix(i.toLong(), it.getDouble(0), it.getDouble(1), 0f) } }) }
    }
}

/** Where on a route somebody is. Same limits as the iOS app. */
class Follower(val route: Route, done: Double = 0.0) {
    enum class Event { AWAY, BACK, ARRIVED }

    /** Metres of the route that lie behind. */
    var done = done; private set
    /** Metres beside the route, null while on it. */
    var away: Double? = null; private set
    var arrived = false; private set
    /** Newly reached metres; back and forth or jumps do not count. */
    private var covered = done
    private var far = done
    private var last: Pair<Double, Double>? = null
    private var outside = 0
    private var started = done > 0
    val left get() = (route.metres - done).coerceAtLeast(0.0)

    private class Hit(val metres: Double, val along: Double)

    private fun hit(i: Int, lat: Double, lon: Double): Hit {
        val a = route.points[i]; val b = route.points[i + 1]
        val east = 111_195.0 * kotlin.math.cos(Math.toRadians(lat))
        val ax = (a.lon - lon) * east; val ay = (a.lat - lat) * 111_195.0
        val dx = (b.lon - a.lon) * east; val dy = (b.lat - a.lat) * 111_195.0
        val length = dx * dx + dy * dy
        val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
        return Hit(kotlin.math.hypot(ax + t * dx, ay + t * dy), route.along[i] + t * (route.along[i + 1] - route.along[i]))
    }

    fun add(lat: Double, lon: Double, accuracy: Double): Event? {
        val limit = maxOf(OFF, 2 * accuracy)
        val all = (0 until route.points.lastIndex).map { hit(it, lat, lon) }
        // Close to the last place first: a way may cross itself or lead back the same way.
        // Positions far apart reach further.
        val reach = maxOf(500.0, 2 * (last?.let { haversineMetres(it.first, it.second, lat, lon) } ?: 0.0))
        last = lat to lon
        val near = all.filter { started && it.along in done - 200..done + reach }.minByOrNull { it.metres + 0.05 * kotlin.math.abs(it.along - done) }
        val found = near?.takeIf { it.metres <= limit } ?: run {
            val ahead = all.filter { it.metres <= limit && it.along >= done }
            // The first stretch in reach, at its closest: a round tour starts at its beginning, not at its end.
            ahead.firstOrNull()?.let { first -> ahead.filter { it.along <= first.along + 2 * limit }.minBy { it.metres } } ?: all.filter { it.metres <= limit }.minByOrNull { it.metres }
        }
        if (found == null) {
            outside++
            val beside = all.minOf { it.metres }
            if (away == null && outside < 2) return null
            val first = away == null
            away = beside
            return if (first && started) Event.AWAY else null // no alarm on the way to the start
        }
        outside = 0
        // Once away it takes a clear return, so that the edge does not flicker.
        if (away != null && found.metres > maxOf(BACK, accuracy)) { away = found.metres; return null }
        val returned = away != null && started
        away = null
        if (near === found && found.along > far) covered += found.along - maxOf(done, far)
        far = maxOf(far, found.along)
        done = found.along
        started = true
        if (!arrived && left <= 30 && covered >= route.metres * 0.9) { arrived = true; return Event.ARRIVED }
        return if (returned) Event.BACK else null
    }

    companion object { const val OFF = 50.0; const val BACK = 30.0 }
}

/** The route the owner follows right now, kept over the end of the process. */
object Guide {
    data class State(val route: Route, val left: Double, val away: Double? = null, val arrived: Boolean = false, /** A recording moves it. */ val moving: Boolean = false) {
        val text get() = when {
            arrived -> "Ziel erreicht"
            away != null -> "${formatDistance(away)} neben dem Weg"
            moving -> "Noch ${formatDistance(left)}"
            else -> formatDistance(route.metres)
        }
    }
    val state = MutableStateFlow<State?>(null)
    private var follower: Follower? = null
    private var loaded = false
    private var saved = 0.0

    private fun file(context: Context) = File(context.filesDir, "guide.json")
    private fun prefs(context: Context) = context.getSharedPreferences("guide", Context.MODE_PRIVATE)

    fun load(context: Context) = synchronized(this) {
        if (loaded) return@synchronized
        loaded = true
        runCatching { file(context).takeIf { it.exists() }?.let { Route.of(JSONObject(it.readText())) } }.getOrNull()?.let { take(Follower(it, prefs(context).getFloat("done", 0f).toDouble())) }
    }

    private fun take(next: Follower?) { follower = next; saved = next?.done ?: 0.0; state.value = next?.let { State(it.route, it.left) } }

    fun set(context: Context, route: Route?) = synchronized(this) {
        loaded = true
        if (route == null) file(context).delete() else file(context).writeText(route.json().toString())
        prefs(context).edit().clear().apply()
        take(route?.let { Follower(it) })
    }

    fun turn(context: Context) { state.value?.route?.let { set(context, it.reversed()) } }

    /** A new position of the recording. */
    fun moved(context: Context, fix: Fix): Follower.Event? = synchronized(this) {
        val now = follower ?: return null
        val event = now.add(fix.lat, fix.lon, fix.accuracy.toDouble())
        state.value = State(now.route, now.left, now.away, now.arrived, true)
        if (kotlin.math.abs(now.done - saved) > 50) { saved = now.done; prefs(context).edit().putFloat("done", now.done.toFloat()).apply() }
        event
    }

    /** The recording is over: a reached goal is done, everything else can be walked again. */
    fun ended(context: Context) = synchronized(this) { follower?.let { if (it.arrived) set(context, null) else { prefs(context).edit().clear().apply(); take(Follower(it.route)) } }; Unit }

    fun buzz(context: Context, event: Follower.Event) {
        runCatching {
            context.getSystemService(Vibrator::class.java)?.vibrate(
                if (event == Follower.Event.AWAY) VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1) else VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
}

/** Planned tours from files without times. */
object Tours {
    val version = MutableStateFlow(0)
    private fun folder(context: Context) = File(context.filesDir, "tours").apply { mkdirs() }
    fun all(context: Context): List<Route> = folder(context).listFiles().orEmpty().mapNotNull { runCatching { Route.of(JSONObject(it.readText())) }.getOrNull() }.sortedBy { it.name.lowercase() }
    /** The same tour again replaces the one before. */
    fun add(context: Context, name: String, points: List<Fix>): Route {
        val same = all(context).firstOrNull { it.name == name }
        val route = Route.of(same?.id ?: UUID.randomUUID().toString(), name, points)
        File(folder(context), "${route.id}.json").writeText(route.json().toString())
        version.value++
        return route
    }
    fun delete(context: Context, route: Route) { File(folder(context), "${route.id}.json").delete(); version.value++ }
}

/** What is followed, on top of the map. A tap shows the whole way. */
@Composable
fun GuideBar(state: Guide.State, active: Boolean, modifier: Modifier, onShow: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val off = state.away != null && active
    Surface(onShow, modifier, shape = RoundedCornerShape(16.dp), shadowElevation = 4.dp,
        color = if (off) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        contentColor = if (off) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (off) Icons.Filled.Warning else Icons.Filled.Hiking, contentDescription = null, Modifier.size(20.dp), tint = if (off) LocalContentColor.current else GUIDE_BLUE)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(if (active) state.text else "Folgen: ${formatDistance(state.route.metres)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(if (active) state.route.name else "Starte die Aufnahme. ${state.route.name}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ scope.launch(Dispatchers.IO) { Guide.turn(context) } }) { Icon(Icons.Filled.SwapHoriz, contentDescription = "Richtung umkehren") }
            IconButton({ scope.launch(Dispatchers.IO) { Guide.set(context, null) } }) { Icon(Icons.Filled.Close, contentDescription = "Folgen beenden") }
        }
    }
}

val GUIDE_BLUE = androidx.compose.ui.graphics.Color(0xFF2563EB)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToursSheet(onClose: () -> Unit, onImport: () -> Unit, onFollow: (Route) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val version by Tours.version.collectAsState()
    val tours by produceState<List<Route>?>(null, version) { value = withContext(Dispatchers.IO) { Tours.all(context) } }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Touren", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            small("Geplante Wege aus GPX-, KML- oder GeoJSON-Dateien. Folge ihnen während der Aufnahme. Eigene Strecken haben „Folgen“ in ihrem Blatt.")
            tours?.forEach { tour ->
                Surface(onClick = { onFollow(tour) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tour.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            small("${formatDistance(tour.metres)}. Tippen zum Folgen.")
                        }
                        IconButton({ scope.launch(Dispatchers.IO) { Tours.delete(context, tour) } }) { Icon(Icons.Filled.Delete, contentDescription = "Tour löschen") }
                    }
                }
            }
            OutlinedButton(onImport, Modifier.fillMaxWidth()) { Text("Datei öffnen") }
        }
    }
}
