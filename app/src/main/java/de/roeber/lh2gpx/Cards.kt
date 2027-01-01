package de.roeber.lh2gpx

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun SwitchRow(title: String, text: String, on: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) = Row(
    modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
) {
    Column(modifier = Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        small(text)
    }
    // The outline of the theme is too pale to recognise a switch that is off.
    val edge = MaterialTheme.colorScheme.onSurfaceVariant
    Switch(checked = on, enabled = enabled, onCheckedChange = change, colors = SwitchDefaults.colors(uncheckedThumbColor = edge, uncheckedBorderColor = edge))
}

@Composable
fun NoticeList(notices: List<Notice>, onOpen: (Notice) -> Unit, onDrop: (Notice) -> Unit) = notices.take(20).forEach { n ->
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).clickable { onOpen(n) }.padding(vertical = 4.dp)) {
            Text(n.title, style = MaterialTheme.typography.bodyMedium, fontWeight = if (n.read) FontWeight.Normal else FontWeight.Bold)
            small(n.body)
            small("${formatDate(n.due)}, ${formatClock(n.due)}")
        }
        IconButton(onClick = { onDrop(n) }) { Icon(Icons.Filled.Close, contentDescription = "${n.title} entfernen") }
    }
}

/** What the app does by itself during and before a recording. */
@Composable
fun AutomaticSwitches() {
    val context = LocalContext.current
    val options = remember { Options(context) }
    var battery by remember { mutableStateOf(options.battery) }
    var transport by remember { mutableStateOf(options.transport) }
    var start by remember { mutableStateOf(options.autoStart) }
    var check by remember { mutableIntStateOf(0) }
    val possible = remember { AutoStart.available(context) }
    val feels = remember(check) { MotionSensors.permitted(context) }
    val everywhere = remember(check) { Recorder.backgroundPermitted(context) }
    val place = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { check++ }
    val motion = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { check++; AutoStart.apply(context) }
    fun askMotion() = motion.launch(buildList {
        if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray())

    SwitchRow("Akku-Automatik", "Misst seltener, solange du stehst. Nicht im Profil Präzision.", battery) {
        battery = it; options.battery = it
    }
    SwitchRow("Verkehrsmittel erkennen", "Unterscheidet Gehen, Laufen, Rad und Auto. Bleibt auf dem Gerät.", transport) {
        transport = it; options.transport = it
        if (it && !feels) askMotion()
    }
    Text("Automatischer Start", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    small(if (possible) "Merkt, wenn du losgehst oder losfährst. Endet nach 20 Min. an einem Ort."
        else "Braucht die Google-Play-Dienste. Auf diesem Gerät fehlen sie.")
    if (possible) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AutoStart.Mode.entries.forEach { m ->
            FilterChip(selected = start == m, onClick = {
                start = m; options.autoStart = m
                if (m != AutoStart.Mode.OFF && !feels) askMotion() else AutoStart.apply(context)
            }, label = { Text(m.title) })
        }
    }
    if ((transport || start != AutoStart.Mode.OFF) && !feels)
        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = ::askMotion) { Text("Bewegungssensoren erlauben") }
    if (start == AutoStart.Mode.START && !everywhere) {
        small("Für den Start ohne Nachfrage braucht Android den Standort „Immer“. Bis dahin fragt die App nach.")
        if (Build.VERSION.SDK_INT >= 29) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
            place.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }) { Text("Standort „Immer zulassen“") }
    }
}

/** Look back and report: one switch for the whole account, or for this phone without one. */
@Composable
fun NoticeSwitches(linked: Boolean, revision: Int) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var memory by remember { mutableStateOf(true) }
    var month by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(linked, revision) {
        val (a, b) = withContext(Dispatchers.IO) {
            if (linked) Web(context).run { noticeSwitch("notice_memory") to noticeSwitch("notice_month") } else Options(context).run { this.memory to this.month }
        }
        memory = a; month = b
    }
    fun change(name: String, on: Boolean, show: (Boolean) -> Unit) {
        show(on); error = ""
        if (!linked) { Options(context).run { if (name == "notice_memory") this.memory = on else this.month = on }; return }
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Web(context).setNoticeSwitch(name, on) } }
                .onSuccess { Background.syncSoon(context); Background.noticesSoon(context) }
                .onFailure { show(!on); error = "Nicht gespeichert. Bitte mit Internet erneut versuchen." }
            busy = false
        }
    }
    SwitchRow("Heute vor einem Jahr", "Meldet morgens um 9 Uhr einen Weg vom gleichen Tag.", memory, !busy) { change("notice_memory", it) { v -> memory = v } }
    SwitchRow("Monatsbericht", "Meldet am 1. den Bericht über den letzten Monat.", month, !busy) { change("notice_month", it) { v -> month = v } }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/** Which parts of a recording are missing, and why. */
@Composable
fun GapList(all: List<Gap>, fixes: List<Fix>) {
    val (pauses, gaps) = all.partition { it.paused }
    val end = fixes.last().time
    val whole = end - fixes.first().time - pauses.filter { it.end in 1..end }.sumOf { it.end - it.start }
    val lost = gaps.filter { it.end > 0 && it.start < fixes.last().time }.sumOf { it.end - it.start }
    if (whole > 0) Text(if (gaps.isEmpty()) "Ohne Lücken aufgezeichnet." else
        "${((whole - lost).coerceAtLeast(0) * 100 / whole)} % der Zeit erfasst, ${gaps.size} ${if (gaps.size == 1) "Lücke" else "Lücken"}.", style = MaterialTheme.typography.bodyMedium)
    all.takeLast(30).forEach { g ->
        Column {
            Text(if (g.end == 0L) "Ab ${formatClock(g.start)}" + if (g.paused) "" else " nicht fortgesetzt" else "${formatClock(g.start)} – ${formatClock(g.end)} · ${formatDuration((g.end - g.start) / 1000)}",
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            small(g.cause)
        }
    }
}
