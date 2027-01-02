package de.roeber.lh2gpx

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One line in the list of ways. [metres] is null until it is known. */
data class Way(val id: String, val name: String?, val time: Long, val points: Int, val metres: Double?, val web: Boolean, val years: IntRange? = null) {
    val title: String get() = name ?: years?.let { if (it.first == it.last) "${it.first}" else "${it.first} bis ${it.last}" } ?: formatDay(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString())
    val month: String get() = MONTH.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    /** Every word has to appear in the name or the date, for example "märz 2026" or "14.03.". */
    fun matches(search: String): Boolean {
        val day = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val text = "${name.orEmpty()} ${formatDate(time)} ${formatDay(day)} ${years?.joinToString(" ").orEmpty()}".lowercase(Locale.GERMANY)
        return search.lowercase(Locale.GERMANY).split(' ').filter { it.isNotBlank() }.all { it in text }
    }

    companion object {
        private val MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.GERMANY)
        fun of(info: TrackInfo) = Way(info.id, info.name, info.started, info.points, info.metres, false)
        fun of(track: WebTrack) = Way(track.id, track.name, if (track.collection) track.last else track.first, track.points, null, true, if (!track.collection) null else
            Instant.ofEpochMilli(track.first).atZone(ZoneId.systemDefault()).year..Instant.ofEpochMilli(track.last).atZone(ZoneId.systemDefault()).year)
    }
}

/** Outline and length, read once per way. */
private class Shape(val lines: List<List<Pair<Float, Float>>>, val metres: Double)
private val shapes = LruCache<String, Shape>(300)

private fun shape(context: Context, way: Way): Shape {
    if (way.years != null) return Shape(emptyList(), 0.0) // many years have no outline
    val owner = Web.workspace(context)
    // A running recording grows with every point; its outline follows in larger steps.
    val key = "$owner/${way.id}/${if (way.points < 64) way.points else 64 + way.points / 64}"
    return shapes.get(key) ?: run {
        val fixes = if (way.web) Mirror.get(context, owner).read(way.id) else Tracks.get(context, owner).read(way.id)
        Shape(outline(fixes), way.metres ?: Summary.of(fixes).metres).also { if (fixes.isNotEmpty()) shapes.put(key, it) }
    }
}

@Composable
private fun shapeOf(way: Way): Shape? {
    val context = LocalContext.current
    return produceState<Shape?>(null, way.id, if (way.points < 64) way.points else 64 + way.points / 64) { value = withContext(Dispatchers.IO) { runCatching { shape(context, way) }.getOrNull() } }.value
}

@Composable
private fun Outline(shape: Shape?, size: Dp) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(size / 7)) {
        val path = Path()
        shape?.lines?.forEach { line -> line.forEachIndexed { i, (x, y) ->
            if (i == 0) path.moveTo(x * this.size.width, y * this.size.height) else path.lineTo(x * this.size.width, y * this.size.height)
        } }
        drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun WayText(way: Way, shape: Shape?, modifier: Modifier) = Column(modifier) {
    Text(way.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    val metres = way.metres ?: shape?.metres?.takeIf { it > 0 }
    Text(listOfNotNull(if (way.years != null) "Import, öffnet das letzte Jahr" else null, if (way.name != null && way.years == null) formatDate(way.time) else null, if (way.years != null) null else formatClock(way.time) + " Uhr", metres?.let { formatDistance(it) }).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Outline of a way for other pages. */
@Composable
fun WayOutline(way: Way, size: Dp) = Outline(shapeOf(way), size)

/** The chosen way. A tap opens the list. */
@Composable
fun WayPicker(ways: List<Way>, chosen: String?, onChoose: (String) -> Unit) {
    if (ways.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val way = ways.firstOrNull { it.id == chosen }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val shape = way?.let { shapeOf(it) }
            Outline(shape, 46.dp)
            if (way == null) Text("Strecke auswählen", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium) else WayText(way, shape, Modifier.weight(1f))
            Icon(Icons.Filled.ExpandMore, contentDescription = "Alle Strecken zeigen")
        }
    }
    if (open) WaySheet(ways, chosen, { open = false }) { open = false; onChoose(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaySheet(ways: List<Way>, chosen: String?, onClose: () -> Unit, above: @Composable () -> Unit = {}, instead: (@Composable () -> Unit)? = null, onChoose: (String) -> Unit) = ModalBottomSheet(
    onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background
) {
    above()
    if (instead != null) { instead(); return@ModalBottomSheet }
    var search by remember { mutableStateOf("") }
    val months = remember(ways, search) { ways.filter { it.matches(search) }.groupBy { it.month } }
    OutlinedTextField(search, { search = it.take(60) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) }, placeholder = { Text("Name oder Datum") }, shape = RoundedCornerShape(14.dp))
    LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.85f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (months.isEmpty()) item { Text("Nichts gefunden.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        months.forEach { (month, list) ->
            item(key = month) {
                Text("$month · ${if (list.size == 1) "1 Strecke" else "${list.size} Strecken"}", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(list, key = { it.id }) { way ->
                val shape = shapeOf(way)
                Row(Modifier.animateItem().fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .background(if (way.id == chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                    .clickable { onChoose(way.id) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.clearAndSetSemantics { }) { Outline(shape, 52.dp) }
                    WayText(way, shape, Modifier.weight(1f))
                }
            }
        }
    }
}
