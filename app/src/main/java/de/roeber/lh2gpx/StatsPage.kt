package de.roeber.lh2gpx

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@Composable
fun StatsTab(
    list: List<TrackInfo>,
    current: String?,
    onSelect: (String) -> Unit,
    fixes: List<Fix>,
    distance: Double,
    durationSec: Long,
    linked: Boolean,
    revision: Int,
    onDay: (java.time.LocalDate) -> Unit,
    statsYear: Int,
    onStatsYearChange: (Int) -> Unit,
    statYears: List<Int>,
    webStats: YearStats?,
    webStatsLoading: Boolean,
    webStatsError: String?,
    onRetryWebStats: () -> Unit
) {
    val app = LocalContext.current.applicationContext
    var part by rememberSaveable { mutableIntStateOf(0) }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOfNotNull("Strecke", "Tage", if (linked) "Webkonto" else null).forEachIndexed { i, title ->
            FilterChip(modifier = Modifier.weight(1f), selected = part == i || i == 0 && part == 2 && !linked, onClick = { part = i }, label = { Text(title) })
        }
    }
    if (part == 1) {
        val days by androidx.compose.runtime.produceState<List<DaySum>?>(null, revision, list.size) {
            value = withContext(Dispatchers.IO) { runCatching { DayBook.days(app) }.getOrDefault(emptyList()) }
        }
        var month by rememberSaveable { mutableStateOf(java.time.YearMonth.now()) }
        val all = days
        if (all == null) { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()); return }
        GelaendeCard(title = "Ziele", subtitle = if (linked) "Gelten in beiden Apps." else null) { GoalCard(all, revision) }
        GelaendeCard(title = "Tage", subtitle = "Tippe auf einen Tag, um seine Wege zu sehen.") {
            MonthCalendar(remember(all) { all.associateBy { it.day } }, month, { month = it }, onDay)
            val first = month.atDay(1)
            val inMonth = all.filter { it.day >= first.toString() && it.day <= month.atEndOfMonth().toString() }
            DetailRow("Strecke im Monat", formatDistance(inMonth.sumOf { it.metres }))
            DetailRow("Aktive Tage", inMonth.size.toString())
            DetailRow("Aufstieg", formatHeight(inMonth.sumOf { it.climb }))
        }
        remember(all) { Records.of(all) }?.let { best ->
            GelaendeCard(title = "Rekorde", subtitle = "Tippe auf einen Tag, um ihn zu sehen.") {
                @Composable fun row(title: String, day: DaySum, value: String) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onDay(day.date) }.padding(vertical = 4.dp)) {
                    DetailRow("$title, ${formatDay(day.day)}", value)
                }
                row("Längster Tag", best.longest, formatDistance(best.longest.metres))
                best.highest?.let { row("Meiste Höhenmeter", it, formatHeight(it.climb)) }
                DetailRow("Längste Serie, bis ${formatDay(best.streakEnd)}", if (best.streak == 1) "1 Tag" else "${best.streak} Tage")
            }
        }
        val active = remember(all) { all.map { it.day.take(4).toInt() }.distinct().sortedDescending() }
        if (active.isNotEmpty()) {
            var picked by rememberSaveable { mutableIntStateOf(YearBook.first(active, java.time.LocalDate.now())) }
            val year = if (picked in active) picked else active.first()
            YearCard(all, active, year, { picked = it }, onDay)
            GelaendeCard(title = "Jahresgebirge $year", subtitle = "Jeder Tag ein Balken, Januar hinten. Ziehen dreht.") {
            YearMountains(remember(all) { all.associateBy { it.day } }, year, onDay)
            }
        }
        return
    }
    if (linked && part == 2) {
        val years = listOf(0) + statYears
        if (years.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                years.forEach { y ->
                    FilterChip(
                        selected = statsYear == y,
                        onClick = { onStatsYearChange(y) },
                        label = { Text(if (y == 0) "Gesamt" else y.toString()) }
                    )
                }
            }
        }
        if (webStatsLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (webStatsError != null) {
            GelaendeCard(title = if (webStats == null) "Abruf fehlgeschlagen" else "Letzter gespeicherter Stand", subtitle = webStatsError) {
                Button(onClick = onRetryWebStats) { Text("Erneut laden") }
            }
        }
        if (webStats != null) AccountStats(webStats)
        return
    }

    WayPicker(remember(list) { list.map(Way::of) }, current, onSelect)
    if (fixes.isEmpty()) {
        EmptyStateCard(
            title = "Noch keine Statistik",
            description = "Sobald du eine Strecke aufgezeichnet hast, siehst du hier Distanz, Dauer, Tempo und GPS-Qualität."
        )
        return
    }
    val info = list.firstOrNull { it.id == current }
    val avgSpeed = if (durationSec > 0L) distance / durationSec else 0.0
    val topSpeed = computed<Float?>(null, fixes) { fixes.maxOfOrNull { it.speed ?: 0f }?.takeIf { it > 0 } }
    val moving = computed(0L, fixes) { movingSeconds(fixes) }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        KpiTile(Modifier.weight(1f), "Strecke", formatDistance(distance))
        KpiTile(Modifier.weight(1f), "Dauer", formatDuration(durationSec))
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        KpiTile(Modifier.weight(1f), "Ø Tempo", formatSpeed(if (moving > 0) distance / moving else avgSpeed))
        KpiTile(Modifier.weight(1f), "Aufstieg", formatHeight(info?.climb ?: 0.0))
    }
    GelaendeCard(title = "Streckendetails", subtitle = "Lokale Übersicht (${if (list.size == 1) "1 gespeicherte Strecke" else "${list.size} gespeicherte Strecken"})") {
        DetailRow("Aufgezeichnet am", formatDate(fixes.first().time))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        DetailRow("Zeitraum", "${formatClock(fixes.first().time)} – ${formatClock(fixes.last().time)}")
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        DetailRow("In Bewegung", formatDuration(moving))
        topSpeed?.let { DetailRow("Höchsttempo", formatSpeed(it.toDouble())) }
        DetailRow("GPS-Punkte", fixes.size.toString())
        DetailRow("Webkonto", if (info?.pendingUpload == false && info.finished) "Gesichert" else "Noch nicht hochgeladen")
    }
    val split = computed(emptyList<TransportSum>(), fixes) { if (Options(app).transport) transport(fixes) else emptyList() }
    if (split.isNotEmpty()) GelaendeCard(title = "Verkehrsmittel", subtitle = "Erkannt aus Tempo und Schritten, ohne Pausen") {
        split.forEach { DetailRow(it.mode.title, "${formatDistance(it.metres)} · ${formatDuration(it.seconds)} · Ø ${formatSpeed(it.metres / it.seconds.coerceAtLeast(1))}") }
    }
    val gaps by androidx.compose.runtime.produceState(emptyList<Gap>(), current, fixes) {
        value = withContext(Dispatchers.IO) { runCatching { gapsOf(fixes, Tracks.get(app, Web.workspace(app)).gaps(current!!)) }.getOrDefault(emptyList()) }
    }
    SplitCard(fixes)
    GelaendeCard(title = "Aufnahme-Protokoll") { GapList(gaps, fixes) }
    GelaendeCard(title = "Höhe und Tempo") { HeightProfile(fixes); SpeedProfile(fixes) }
}

@Composable
fun AccountStats(ws: YearStats) {
    @Composable fun pair(a: Pair<String, String>, b: Pair<String, String>) =
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), a.first, a.second)
            KpiTile(Modifier.weight(1f), b.first, b.second)
        }
    pair("Strecke" to formatDistance(ws.metres), "Aktive Tage" to ws.activeDays.toString())
    pair("Unterwegs" to formatDuration(ws.seconds), "Je aktivem Tag" to formatDistance(ws.perDay))
    pair("Aufstieg" to formatHeight(ws.climb), "Abstieg" to formatHeight(ws.descent))
    GelaendeCard(title = if (ws.year == 0) "Alle Jahre" else ws.year.toString()) {
        ws.delta?.let { DetailRow("Gegenüber ${ws.year - 1}", (if (it < 0) "−" else "+") + formatDistance(kotlin.math.abs(it))) }
        DetailRow("Strecken", ws.tracks.toString())
        DetailRow("GPS-Punkte", String.format(Locale.GERMANY, "%,d", ws.points))
        DetailRow("Fotos", ws.photos.toString())
        DetailRow("Längste Serie", "${ws.streak} Tage")
        if (ws.currentStreak > 0) DetailRow("Laufende Serie", "${ws.currentStreak} Tage")
    }
    if (ws.year == 0 && ws.years.size > 1) GelaendeCard(title = "Jahresvergleich") { BarChart(ws.years) }
    if (ws.months.size == 12 && ws.metres > 0) GelaendeCard(title = "Monate") { BarChart(MONTHS.zip(ws.months)) }
    if (ws.weekdays.size == 7 && ws.metres > 0) GelaendeCard(title = "Wochentage") { BarChart(WEEKDAYS.zip(ws.weekdays)) }
    if (ws.longest != null || ws.steepest != null) GelaendeCard(title = "Rekorde") {
        ws.longest?.let { DetailRow("Längster Tag, ${formatDay(it.first)}", formatDistance(it.second)) }
        ws.steepest?.let { DetailRow("Meiste Höhenmeter, ${formatDay(it.first)}", formatHeight(it.second)) }
        ws.months.getOrNull(ws.bestMonth - 1)?.let { DetailRow("Stärkster Monat, ${MONTHS[ws.bestMonth - 1]}", formatDistance(it)) }
    }
    if (ws.modes.isNotEmpty()) GelaendeCard(title = "Fortbewegung") { ShareList(ws.modes.map { modeTitle(it.first) to it.second }) }
    if (ws.places.isNotEmpty()) GelaendeCard(title = "Häufige Orte") {
        ws.places.take(10).forEach { DetailRow(it.name, "${it.visits} Besuche · ${String.format(Locale.GERMANY, "%.0f", it.hours)} Std.") }
    }
    if (ws.sources.isNotEmpty()) GelaendeCard(title = "Datenquellen") { ShareList(ws.sources.map { sourceTitle(it.first) to it.second }) }
}

