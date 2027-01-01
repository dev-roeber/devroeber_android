package de.roeber.lh2gpx

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Works out a figure away from the user interface thread. The last value stays until the new one is there. */
@Composable
fun <T> computed(first: T, vararg keys: Any?, work: () -> T): T {
    val state = remember { mutableStateOf(first) }
    LaunchedEffect(*keys) { state.value = withContext(Dispatchers.Default) { runCatching(work).getOrDefault(first) } }
    return state.value
}

/** Goals of the account, or of this phone without one. In metres, 0 means none. */
object Goals {
    const val WEEK = "goal_week"
    const val MONTH = "goal_month"
    private fun prefs(context: Context) = context.getSharedPreferences("options", Context.MODE_PRIVATE)
    fun read(context: Context, name: String): Double =
        if (Web(context).linked()) Web(context).goal(name) else prefs(context).getFloat(name, 0f).toDouble()
    fun write(context: Context, name: String, metres: Double) {
        if (Web(context).linked()) { Web(context).setGoal(name, metres); Background.syncSoon(context) }
        else prefs(context).edit().putFloat(name, metres.toFloat()).apply()
    }
}

private val MONTH_TITLE = DateTimeFormatter.ofPattern("LLLL yyyy", Locale.GERMANY)

@Composable
fun MonthCalendar(days: Map<String, DaySum>, month: YearMonth, onMonth: (YearMonth) -> Unit, onDay: (LocalDate) -> Unit) {
    val today = LocalDate.now()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onMonth(month.minusMonths(1)) }, modifier = Modifier.semantics { contentDescription = "Voriger Monat" }) { Text("‹", style = MaterialTheme.typography.titleLarge) }
        Text(month.format(MONTH_TITLE), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        TextButton(onClick = { onMonth(month.plusMonths(1)) }, enabled = month < YearMonth.from(today), modifier = Modifier.semantics { contentDescription = "Nächster Monat" }) { Text("›", style = MaterialTheme.typography.titleLarge) }
    }
    Row(Modifier.fillMaxWidth()) {
        WEEKDAYS.forEach { Text(it, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    val lead = month.atDay(1).dayOfWeek.value - 1
    val green = MaterialTheme.colorScheme.primary
    for (week in 0..(lead + month.lengthOfMonth() - 1) / 7) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (column in 0..6) {
            val number = week * 7 + column - lead + 1
            if (number !in 1..month.lengthOfMonth()) { Spacer(Modifier.weight(1f)); continue }
            val day = month.atDay(number)
            val sum = days[day.toString()]
            val shade = DayBook.shade(sum?.metres ?: 0.0)
            val fill = if (shade == 0) Color.Transparent else green.copy(alpha = listOf(0.18f, 0.38f, 0.62f, 0.95f)[shade - 1])
            Box(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(10.dp)).background(fill)
                    .then(if (day == today) Modifier.border(1.5.dp, green, RoundedCornerShape(10.dp)) else Modifier)
                    .clickable(enabled = sum != null) { onDay(day) }
                    .semantics { contentDescription = "${formatDay(day.toString())}: ${sum?.let { formatDistance(it.metres) } ?: "kein Weg"}" },
                contentAlignment = Alignment.Center
            ) {
                Text("$number", style = MaterialTheme.typography.bodyMedium, fontWeight = if (shade > 0) FontWeight.Bold else FontWeight.Normal,
                    color = if (shade >= 3) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
    Text("Je dunkler, desto weiter: bis 5, 15, 40 km und mehr.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun GoalCard(days: List<DaySum>, revision: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val goals = remember { mutableStateMapOf<String, Double>() }
    var editing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(revision) {
        val read = withContext(Dispatchers.IO) { listOf(Goals.WEEK, Goals.MONTH).associateWith { runCatching { Goals.read(context, it) }.getOrDefault(0.0) } }
        goals.putAll(read)
    }
    val today = LocalDate.now()
    listOf(Triple(Goals.WEEK, "Diese Woche", DayBook.weekStart(today)), Triple(Goals.MONTH, "Dieser Monat", today.withDayOfMonth(1))).forEach { (name, title, from) ->
        val done = DayBook.metres(days, from, today)
        val goal = goals[name] ?: 0.0
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(if (goal <= 0) formatDistance(done) else "${formatDistance(done)} von ${formatDistance(goal)}" + if (done >= goal) " · geschafft" else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { editing = name; error = "" }) { Text(if (goal > 0) "Ändern" else "Ziel setzen") }
        }
        if (goal > 0) LinearProgressIndicator(progress = { (done / goal).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp))
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    editing?.let { name ->
        val unit = if (Units.miles.value) 1609.344 else 1000.0
        var input by remember { mutableStateOf(goals[name]?.takeIf { it > 0 }?.let { "%.0f".format(Locale.ROOT, it / unit) }.orEmpty()) }
        fun save(metres: Double) {
            val before = goals[name] ?: 0.0
            editing = null
            goals[name] = metres
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { Goals.write(context, name, metres) } }
                    .onFailure { goals[name] = before; error = "Nicht gespeichert. Bitte mit Internet erneut versuchen." }
            }
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (name == Goals.WEEK) "Ziel je Woche" else "Ziel je Monat") },
            text = { OutlinedTextField(input, { input = it.filter(Char::isDigit).take(5) }, singleLine = true,
                label = { Text(if (Units.miles.value) "Meilen" else "Kilometer") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)) },
            confirmButton = { TextButton(onClick = { save((input.toDoubleOrNull() ?: 0.0) * unit) }) { Text("Speichern") } },
            dismissButton = { TextButton(onClick = { save(0.0) }) { Text("Kein Ziel") } }
        )
    }
}

@Composable
fun SplitList(all: List<Split>) {
    val unit = if (Units.miles.value) "mi" else "km"
    val best = all.filter { it.metres >= all.first().metres }.minOfOrNull { it.seconds / it.metres }
    var open by remember { mutableStateOf(false) }
    (if (open) all else all.take(10)).forEachIndexed { i, s ->
        val full = s.metres >= all.first().metres
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val weight = if (full && s.seconds / s.metres == best) FontWeight.Bold else FontWeight.Normal
            Text(if (full) "$unit ${i + 1}" else formatDistance(s.metres), Modifier.weight(0.8f), style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
            Text(formatDuration(s.seconds.toLong()), Modifier.weight(1.1f), style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
            Text(formatSpeed(s.metres / s.seconds.coerceAtLeast(0.1)), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
            Text("↑ ${formatHeight(s.climb)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (all.size > 10) TextButton(onClick = { open = !open }) { Text(if (open) "Weniger zeigen" else "Alle ${all.size} zeigen") }
}

/** Speed along the way, in the colours of the map. */
@Composable
fun SpeedProfile(fixes: List<Fix>) {
    val profile = computed(emptyList<Pair<Double, Double>>(), fixes) {
        val speeds = legSpeeds(fixes)
        var way = 0.0
        val all = speeds.mapIndexed { i, v -> way += fixes[i].distance(fixes[i + 1]); way to v }.filter { it.second > 0 }
        all.chunked(all.size / 300 + 1).map { part -> part.last().first to part.sumOf { it.second } / part.size }
    }
    if (profile.size < 3 || profile.last().first <= 0) return
    val top = profile.maxOf { it.second }.coerceAtLeast(0.1)
    val color = MaterialTheme.colorScheme.secondary
    Text("Spitze ${formatSpeed(top)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(100.dp).semantics { contentDescription = "Tempoprofil bis ${formatSpeed(top)}" }) {
        val line = Path()
        profile.forEachIndexed { i, (way, v) ->
            val x = (way / profile.last().first * size.width).toFloat()
            val y = (size.height - 2 - v / top * (size.height - 6)).toFloat()
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        drawPath(line, color, style = Stroke(2.dp.toPx()))
        drawLine(color.copy(alpha = 0.3f), androidx.compose.ui.geometry.Offset(0f, size.height), androidx.compose.ui.geometry.Offset(size.width, size.height))
    }
}

/** What the colours of the track mean. */
@Composable
fun SpeedLegend() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("langsam", style = MaterialTheme.typography.labelSmall)
    SPEED_COLORS.forEach { Box(Modifier.width(22.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(android.graphics.Color.parseColor(it)))) }
    Text("schnell", style = MaterialTheme.typography.labelSmall)
}
