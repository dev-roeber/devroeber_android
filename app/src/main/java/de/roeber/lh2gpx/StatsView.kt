package de.roeber.lh2gpx

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val MONTHS = listOf("Jan", "Feb", "Mär", "Apr", "Mai", "Jun", "Jul", "Aug", "Sep", "Okt", "Nov", "Dez")
val WEEKDAYS = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

fun modeTitle(key: String) = when (key) {
    "WALKING" -> "Zu Fuß"
    "ON_FOOT" -> "Zu Fuß (allgemein)"
    "HIKING" -> "Wandern"
    "RUNNING" -> "Laufen"
    "CYCLING" -> "Fahrrad"
    "IN_PASSENGER_VEHICLE", "IN_VEHICLE", "DRIVING" -> "Auto"
    "MOTORCYCLING" -> "Motorrad"
    "IN_BUS" -> "Bus"
    "IN_TRAIN" -> "Zug"
    "IN_SUBWAY" -> "U-Bahn"
    "IN_TRAM" -> "Straßenbahn"
    "IN_FERRY", "SAILING", "BOATING" -> "Schiff"
    "FLYING" -> "Flugzeug"
    "UNKNOWN_ACTIVITY_TYPE", "UNKNOWN", "" -> "Unbekannt"
    else -> key.lowercase(Locale.GERMANY).replace('_', ' ').replaceFirstChar { it.titlecase(Locale.GERMANY) }
}

fun sourceTitle(key: String) = when (key) {
    "google" -> "Google"; "gpx" -> "App und Dateien"; "mixed" -> "Gemischt"
    else -> key.replaceFirstChar { it.titlecase(Locale.GERMANY) }
}

class Place(val name: String, val visits: Int, val hours: Double)

/** The answer of the web account, prepared for display. */
class YearStats(private val json: JSONObject) {
    val year = json.optInt("year")
    private fun list(key: String): List<Double> = json.optJSONArray(key)?.let { a -> List(a.length()) { a.optDouble(it, 0.0) } }.orEmpty()
    private fun map(key: String): List<Pair<String, Double>> = json.optJSONObject(key)?.let { o ->
        o.keys().asSequence().map { it to o.optDouble(it, 0.0) }.toList()
    }.orEmpty()
    val metres = json.optDouble("metres", 0.0)
    val seconds = json.optLong("seconds")
    val climb = json.optDouble("climb", 0.0)
    val descent = json.optDouble("down", 0.0)
    val points = json.optLong("points")
    val tracks = json.optInt("tracks")
    val activeDays = json.optInt("active_days")
    val perDay = json.optDouble("per_active_day", 0.0)
    val delta = if (year == 0 || json.isNull("delta_metres")) null else json.optDouble("delta_metres")
    val photos = json.optInt("photos")
    val streak = json.optInt("streak")
    val currentStreak = json.optInt("current_streak")
    val months = list("months")
    val weekdays = list("weekdays")
    val bestMonth = json.optInt("best_month")
    val years = map("years").sortedBy { it.first }
    val modes = map("modes").sortedByDescending { it.second }.filter { it.second > 0 }
    val sources = map("sources").sortedByDescending { it.second }.filter { it.second > 0 }
    private fun record(key: String, field: String) = json.optJSONObject(key)?.let { it.optString("day") to it.optDouble(field, 0.0) }
    val longest = record("longest_day", "metres")
    val steepest = record("steepest_day", "climb")
    val places: List<Place> = json.optJSONArray("places")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { p ->
            val name = if (p.isNull("name")) "" else p.optString("name").trim()
            Place(name.ifEmpty { "Ort ohne Namen" }, p.optInt("visits"), p.optDouble("hours", 0.0))
        }
    }.orEmpty()
}

fun formatDay(iso: String): String = runCatching {
    LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("d. MMMM yyyy", Locale.GERMANY))
}.getOrDefault(iso)

/** Upright bars. Each value is also spoken by the screen reader. */
@Composable
fun BarChart(items: List<Pair<String, Double>>) {
    val top = items.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    val spoken = items.joinToString { "${it.first}: ${formatDistance(it.second)}" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }) {
        Text("Höchster Wert ${formatDistance(items.maxOfOrNull { it.second } ?: 0.0)}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().height(120.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            items.forEach { (_, value) ->
                Box(Modifier.weight(1f).fillMaxHeight(((value / top).toFloat()).coerceIn(0.01f, 1f))
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                    .background(if (value == top) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            items.forEachIndexed { i, (label, _) ->
                val show = items.size <= 12 || i % (items.size / 8 + 1) == 0
                Text(if (show) label else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false,
                    overflow = TextOverflow.Visible, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Lying bars with the share of the whole. */
@Composable
fun ShareList(items: List<Pair<String, Double>>) {
    val sum = items.sumOf { it.second }.takeIf { it > 0 } ?: 1.0
    items.take(10).forEach { (label, value) ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text("${formatDistance(value)} · ${(value / sum * 100).toInt()} %", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxWidth((value / sum).toFloat().coerceIn(0.01f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            }
        }
    }
}

/** Heights along the way. */
@Composable
fun HeightProfile(fixes: List<Fix>) {
    val profile = remember(fixes) {
        var way = 0.0
        val all = fixes.mapIndexedNotNull { i, fix ->
            if (i > 0) way += fixes[i - 1].distance(fix)
            fix.altitude?.takeIf { it.isFinite() }?.let { way to it }
        }
        val step = all.size / 400 + 1
        all.filterIndexed { i, _ -> i % step == 0 || i == all.lastIndex }
    }
    if (profile.size < 2 || profile.last().first <= 0) return
    val low = profile.minOf { it.second }
    val high = profile.maxOf { it.second }
    val color = MaterialTheme.colorScheme.primary
    Text("Tiefster Punkt ${low.toInt()} m, höchster Punkt ${high.toInt()} m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(110.dp).semantics { contentDescription = "Höhenprofil von ${low.toInt()} bis ${high.toInt()} Meter" }) {
        val span = maxOf(high - low, 10.0)
        val line = Path()
        profile.forEachIndexed { i, (way, height) ->
            val x = (way / profile.last().first * size.width).toFloat()
            val y = (size.height - 4 - (height - low) / span * (size.height - 8)).toFloat()
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(area, color.copy(alpha = 0.18f))
        drawPath(line, color, style = Stroke(2.dp.toPx()))
        drawLine(color.copy(alpha = 0.3f), Offset(0f, size.height), Offset(size.width, size.height))
    }
}
