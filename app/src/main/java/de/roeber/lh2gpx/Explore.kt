package de.roeber.lh2gpx

import android.content.Context
import android.location.Address
import android.location.Geocoder
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Ways shown together, as one number: 0 the newest, 1 all, 2024 a year, 202412 a month. */
object Period {
    enum class Kind(val title: String) { NEWEST("Neueste"), ALL("Alle Wege"), YEAR("Jahr"), MONTH("Monat"), DAY("Tag") }

    fun kind(code: Int) = when { code == 0 -> Kind.NEWEST; code == 1 -> Kind.ALL; code < 10_000 -> Kind.YEAR; else -> Kind.MONTH }
    fun title(code: Int) = when (kind(code)) {
        Kind.NEWEST -> "Neueste Wege"
        Kind.ALL -> "Alle Wege"
        Kind.YEAR -> "$code"
        else -> YearMonth.of(code / 100, code % 100).let { "${it.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.GERMANY)} ${it.year}" }
    }
    /** From and until in milliseconds. */
    fun range(code: Int, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long> {
        fun ms(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()
        return when (kind(code)) {
            Kind.YEAR -> ms(LocalDate.of(code, 1, 1)) to ms(LocalDate.of(code + 1, 1, 1))
            Kind.MONTH -> YearMonth.of(code / 100, code % 100).let { ms(it.atDay(1)) to ms(it.plusMonths(1).atDay(1)) }
            else -> 0L to Long.MAX_VALUE
        }
    }
    fun holds(code: Int, day: LocalDate) = when (kind(code)) { Kind.YEAR -> day.year == code; Kind.MONTH -> month(day) == code; else -> true }
    fun month(day: LocalDate) = day.year * 100 + day.monthValue
    /** Everything of a kind that has ways, newest first. */
    fun choices(kind: Kind, days: List<DaySum>): List<Int> = when (kind) {
        Kind.YEAR -> days.map { it.date.year }
        Kind.MONTH -> days.map { month(it.date) }
        else -> emptyList()
    }.distinct().sortedDescending()
}

/** A place on the map that the app points at. With [fly] the map goes there. */
data class Pin(val lat: Double, val lon: Double, val fly: Boolean)

/** Metres from a place to the straight line between two points. */
fun metresToLine(lat: Double, lon: Double, a: Fix, b: Fix): Double {
    val north = 111_195.0
    val east = north * kotlin.math.cos(Math.toRadians(lat))
    val ax = (a.lon - lon) * east; val ay = (a.lat - lat) * north
    val dx = (b.lon - a.lon) * east; val dy = (b.lat - a.lat) * north
    val length = dx * dx + dy * dy
    val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
    return kotlin.math.hypot(ax + t * dx, ay + t * dy)
}

/** The ways of a period draw themselves in the order of time. [at] counts ways, so 2.5 is the middle of the third. */
class PlayState(val ways: List<List<Fix>>, val still: Boolean) {
    val at = mutableDoubleStateOf(0.0)
    var playing by mutableStateOf(!still)
    var factor by mutableIntStateOf(1)
    val seconds = seconds(ways.size)
    private val sums = ways.runningFold(0.0) { sum, way -> sum + Summary.of(way).metres }
    fun metres(at: Double): Double { val i = at.toInt().coerceIn(0, ways.size); return if (i == ways.size) sums[i] else sums[i] + (sums[i + 1] - sums[i]) * (at - i) }
    /** What of the running way is already drawn. */
    fun part(at: Double): List<Fix> = ways.getOrNull(at.toInt())?.let { way -> way.take((way.size * (at - at.toInt())).toInt().coerceAtLeast(2)) }.orEmpty()

    companion object { fun seconds(count: Int) = (20 + 0.2 * count).coerceAtMost(60.0) }
}

/** Play button, speed and end, the same under flight and play. */
@Composable
fun PlayerRow(still: Boolean, playing: Boolean, onPlaying: (Boolean) -> Unit, factor: Int, onFactor: (Int) -> Unit, onEnd: () -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!still) {
            FilledIconButton(onClick = { onPlaying(!playing) }) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (playing) "Anhalten" else "Abspielen") }
            listOf(1, 2, 4).forEach { f -> FilterChip(selected = factor == f, onClick = { onFactor(f) }, label = { Text("$f×") }) }
        }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onEnd) { Text("Beenden") }
    }

@Composable
fun MapPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), shadowElevation = 6.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }

/** Drives the play, so it stops when the controls leave the screen. */
@Composable
fun PlayControls(state: PlayState, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val screen = LocalView.current
    val end = state.ways.size.toDouble()
    DisposableEffect(state.playing) { screen.keepScreenOn = state.playing; onDispose { screen.keepScreenOn = false } }
    LaunchedEffect(state, state.playing, state.factor) {
        if (!state.playing) return@LaunchedEffect
        if (state.at.doubleValue >= end) state.at.doubleValue = 0.0
        var before = withFrameNanos { it }
        while (state.at.doubleValue < end) withFrameNanos { t ->
            state.at.doubleValue = (state.at.doubleValue + end / state.seconds * state.factor * ((t - before) / 1e9).coerceAtMost(0.1)).coerceAtMost(end)
            before = t
        }
        state.playing = false
    }
    MapPanel(modifier) {
        val at = state.at.doubleValue
        val way = state.ways[at.toInt().coerceAtMost(state.ways.lastIndex)]
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Figure("Datum", formatDate(way.first().time))
            Figure("Strecke", formatDistance(state.metres(at)))
            Figure("Wege", "${at.toInt().coerceAtMost(state.ways.size)} von ${state.ways.size}")
        }
        Slider((at / end).toFloat(), { state.playing = false; state.at.doubleValue = it * end }, Modifier.semantics { contentDescription = "Stelle im Ablauf" })
        PlayerRow(state.still, state.playing, { state.playing = it }, state.factor, { state.factor = it }, onEnd)
    }
}

/** Distance between tapped points. */
@Composable
fun MeasurePanel(points: List<Fix>, onBack: () -> Unit, onClear: () -> Unit, onEnd: () -> Unit, modifier: Modifier = Modifier) = MapPanel(modifier) {
    Text(if (points.size < 2) "Messen" else formatDistance(points.zipWithNext { a, b -> haversineMetres(a.lat, a.lon, b.lat, b.lon) }.sum()), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
    small("Tippe auf die Karte. Gemessen wird die Luftlinie von Punkt zu Punkt.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onBack, enabled = points.isNotEmpty()) { Text("Zurück") }
        TextButton(onClear, enabled = points.isNotEmpty()) { Text("Löschen") }
        Spacer(Modifier.weight(1f))
        TextButton(onEnd) { Text("Beenden") }
    }
}

/** Title of a period with the one before and after it. */
@Composable
fun PeriodHead(title: String, text: String, older: (() -> Unit)?, newer: (() -> Unit)?, steps: Boolean, onPlay: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
) {
    if (steps) IconButton({ older?.invoke() }, enabled = older != null) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Davor") }
    Column(Modifier.weight(1f), horizontalAlignment = if (steps) Alignment.CenterHorizontally else Alignment.Start) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.Center)
    }
    if (steps) IconButton({ newer?.invoke() }, enabled = newer != null) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Danach") }
    if (onPlay != null) FilledIconButton(onPlay) { Icon(Icons.Filled.PlayArrow, contentDescription = "Abspielen") }
}

@Composable
fun PeriodChips(chosen: Period.Kind, modifier: Modifier = Modifier, onKind: (Period.Kind) -> Unit) = Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Period.Kind.entries.forEach { k -> FilterChip(k == chosen, { onKind(k) }, { Text(if (k == Period.Kind.ALL) "Alle" else k.title) }) }
}

/** Years, months or days that have ways. */
@Composable
fun PeriodPicker(start: Period.Kind, days: List<DaySum>, onCode: (Int) -> Unit, onDay: (String) -> Unit) {
    var kind by remember { mutableStateOf(start) }
    PeriodChips(kind, Modifier.padding(horizontal = 16.dp)) { k -> when (k) { Period.Kind.NEWEST -> onCode(0); Period.Kind.ALL -> onCode(1); else -> kind = k } }
    val rows = remember(kind, days) {
        if (kind == Period.Kind.DAY) days.sortedByDescending { it.day }.map { Triple(formatDay(it.day), it.metres) { onDay(it.day) } }
        else Period.choices(kind, days).map { c -> Triple(Period.title(c), days.filter { Period.holds(c, it.date) }.sumOf { it.metres }) { onCode(c) } }
    }
    LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.isEmpty()) item { small(if (kind <= Period.Kind.ALL) "Alle Wege zusammen, vom Gerät und aus dem Webkonto." else "Noch keine Wege.") }
        items(rows) { (title, metres, choose) ->
            Surface(onClick = choose, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp)) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(formatDistance(metres), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Looks for a place with the service of the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaceSearch(onClose: () -> Unit, onFound: (Double, Double) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Address>?>(null) }
    var note by remember { mutableStateOf(if (Geocoder.isPresent()) "Die Suche nutzt den Kartendienst deines Handys." else "Dieses Handy bietet keine Ortssuche an.") }
    fun search() {
        if (text.isBlank()) return
        scope.launch {
            note = "Sucht …"
            @Suppress("DEPRECATION")
            val answer = withContext(Dispatchers.IO) { runCatching { Geocoder(context, Locale.GERMANY).getFromLocationName(text.trim(), 8).orEmpty() } }
            found = answer.getOrNull()?.filter { it.hasLatitude() && it.hasLongitude() }
            note = if (answer.isFailure) "Keine Verbindung zur Ortssuche." else if (found.isNullOrEmpty()) "Nichts gefunden." else ""
        }
    }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().heightIn(min = 320.dp).imePadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ort suchen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            OutlinedTextField(text, { text = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(14.dp), placeholder = { Text("Ort oder Adresse") },
                trailingIcon = { IconButton(::search) { Icon(Icons.Filled.Search, contentDescription = "Suchen") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
            if (note.isNotEmpty()) small(note)
            found?.forEach { a ->
                Text(a.getAddressLine(0) ?: a.locality ?: a.featureName.orEmpty(), Modifier.fillMaxWidth().clickable { onFound(a.latitude, a.longitude) }.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** The days with a way within 150 metres of a place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HereSheet(pin: Pin, days: List<DaySum>, onClose: () -> Unit, onDay: (String) -> Unit) {
    val context: Context = LocalContext.current.applicationContext
    val hits by produceState<List<String>?>(null, pin) { value = withContext(Dispatchers.IO) { runCatching { DayBook.near(context, pin.lat, pin.lon) }.getOrDefault(emptyList()) } }
    ModalBottomSheet(onClose, containerColor = MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 200.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text("Wann war ich hier?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                small(hits.let { h -> if (h == null) "Sucht …" else if (h.isEmpty()) "Im Umkreis von 150 m war noch kein Weg." else if (h.size == 1) "An 1 Tag, im Umkreis von 150 m." else "An ${h.size} Tagen, im Umkreis von 150 m." })
            }
            items(hits.orEmpty()) { day ->
                Surface(onClick = { onDay(day) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp)) {
                        Text(formatDay(day), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        days.firstOrNull { it.day == day }?.let { Text(formatDistance(it.metres), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
}
