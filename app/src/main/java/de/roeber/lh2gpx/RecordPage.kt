package de.roeber.lh2gpx

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.ui.semantics.Role
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingTab(
    active: Boolean,
    linked: Boolean,
    message: String,
    paused: Boolean,
    singleSendStatus: String,
    mode: Int,
    onModeChange: (Int) -> Unit,
    distance: Double,
    durationSec: Long,
    track: String?,
    darkTheme: Boolean,
    fixes: List<Fix>,
    ownSeconds: Int,
    onOwnSecondsChange: (Int) -> Unit,
    liveSend: Boolean,
    autoUpload: Boolean?,
    onAutoUploadChange: (Boolean) -> Unit,
    onSendSingle: () -> Unit,
    onToggle: () -> Unit,
    onChecks: () -> Unit,
    onMap: () -> Unit
) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    var askSingleSend by remember { mutableStateOf(false) }
    val screen = LocalView.current
    val running by Recorder.running.collectAsState()
    RecordingHero(running, active, paused, message, distance, durationSec, fixes)

    val color by animateColorAsState(if (active) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, tween(300), label = "start")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (active) OutlinedButton(
            modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(18.dp),
            onClick = { tick(screen); Recorder.pause(context, !paused) }
        ) {
            Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (paused) "Weiter" else "Pause", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        Button(
            modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = if (active) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary),
            onClick = { tick(screen); onToggle() }
        ) {
            Icon(if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (active) "Beenden" else "Aufnahme starten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
    }

    if (active && track == running?.track && fixes.isNotEmpty()) Box(
        Modifier.fillMaxWidth().height(240.dp).clip(RoundedCornerShape(18.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
    ) {
        TrackMap(track, MapContent(fixes), darkTheme, Modifier.fillMaxSize(), follow = true, guide = Guide.state.collectAsState().value?.route?.points.orEmpty())
        Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) { MapButton(Icons.Filled.ZoomOutMap, "Große Karte", onClick = onMap) }
    }

    val open = openChecks(active)
    if (open.any { it != Check.MOTION }) Surface(onClick = onChecks, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.Warning, contentDescription = null)
            Column(Modifier.weight(1f)) {
                Text("Hintergrund-Check: ${Check.summary(open.size)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text("Damit lange Aufnahmen nicht abbrechen.", style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = "Öffnen")
        }
    }


    if (linked && autoUpload == null) {
        GelaendeCard(
            title = "Aufnahmen automatisch sichern?",
            subtitle = "Beendete Strecken kommen dann von selbst ins Webkonto. Jederzeit unter „Konto“ änderbar."
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onAutoUploadChange(true) }) { Text("Automatisch sichern") }
                TextButton(onClick = { onAutoUploadChange(false) }) { Text("Nein, von Hand") }
            }
        }
    }

    // Nothing to choose while it runs.
    if (active) running?.let { Text("Profil ${it.profile.title}, ein Punkt etwa alle ${it.seconds} s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    else {
        val profile = Profile.entries[mode]
        Surface(onClick = { choosing = true }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("Profil: ${profile.title}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    small(if (profile == Profile.INDIVIDUAL) "Ein Punkt alle $ownSeconds s." else profile.text)
                }
                Icon(Icons.Filled.ExpandMore, contentDescription = "Profil ändern")
            }
        }
        small("Alles wird zuerst auf dem Gerät gespeichert. " + when {
            !linked -> "Es wird nichts übertragen."
            liveSend -> "Dein Standort wird live gesendet."
            autoUpload == true -> "Danach wird es ins Webkonto geladen."
            else -> "Ins Webkonto lädst du es unter „Konto“."
        })
    }
    if (choosing) ModalBottomSheet(onDismissRequest = { choosing = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Wie genau aufnehmen?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            ProfileChoice(mode, ownSeconds, onModeChange, onOwnSecondsChange)
        }
    }

    if (active && fixes.isNotEmpty()) {
        val avgAcc = computed(0.0, fixes) { fixes.filter { it.accuracy >= 0 }.map { it.accuracy }.average().takeIf { it.isFinite() } ?: 0.0 }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Letzter Punkt", formatClock(fixes.last().time))
            KpiTile(Modifier.weight(1f), "Ø Genauigkeit", "±${avgAcc.toInt()} m")
        }
    }
    if (linked && !active) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { askSingleSend = true }
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Standort einmal senden")
            }
            if (singleSendStatus.isNotEmpty()) {
                Text(
                    singleSendStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
    if (askSingleSend) {
        AlertDialog(
            onDismissRequest = { askSingleSend = false },
            title = { Text("Standort einmal senden?") },
            text = { Text("Die App misst deine aktuelle Position und überträgt sie verschlüsselt an dein Webkonto.") },
            confirmButton = {
                Button(onClick = { askSingleSend = false; onSendSingle() }) { Text("Standort senden") }
            },
            dismissButton = {
                TextButton(onClick = { askSingleSend = false }) { Text("Abbrechen") }
            }
        )
    }
}

/** Clock, distance and what is measured right now. */
@Composable
private fun RecordingHero(running: Session?, active: Boolean, paused: Boolean, message: String, distance: Double, durationSec: Long, fixes: List<Fix>) {
    val now = clock(running != null)
    val standing by Recorder.standing.collectAsState()
    val pulse = if (active && !paused) rememberInfiniteTransition(label = "pulse").animateFloat(0.25f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dot").value else 1f
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Brush.linearGradient(listOf(GelaendeColors.HeroStart, GelaendeColors.HeroEnd)))) {
        // Contour lines, like on a hiking map.
        Canvas(Modifier.matchParentSize()) {
            for (i in 1..7) drawCircle(Color.White.copy(alpha = 0.05f), size.height * 0.22f * i, Offset(size.width * 0.94f, size.height * 0.1f), style = Stroke(1.5.dp.toPx()))
        }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (active) Box(Modifier.size(10.dp).clip(CircleShape).background((if (paused) Color(0xFFFBBF24) else Color(0xFFFF6B5E)).copy(alpha = pulse)))
                Text(if (paused) "AUFNAHME PAUSIERT" else if (active) "AUFNAHME LÄUFT" else if (fixes.isEmpty()) "BEREIT FÜR DEINE STRECKE" else "LETZTE AUFNAHME",
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFFC3F4D0))
            }
            Text(running?.let { stopwatch(it.elapsed(now)) } ?: formatDistance(counted(distance)),
                style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
            val guide by Guide.state.collectAsState()
            guide?.takeIf { active && !paused && it.moving }?.let { Text("${it.route.name}: ${it.text}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = if (it.away != null) Color(0xFFFFC9BF) else Color(0xFFC3F4D0), maxLines = 2, overflow = TextOverflow.Ellipsis) }
            Text(if (active && !paused && standing) "Du stehst. Weiter geht es, sobald du losgehst." else message, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD5EDE0))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (active) {
                    val last = fixes.lastOrNull()?.takeIf { now - it.time < (if (standing) 180_000 else 60_000) && !paused }
                    HeroMetric("Strecke", formatDistance(counted(distance)))
                    HeroMetric("Tempo", if (active && !paused && standing) formatSpeed(0.0) else last?.speed?.let { formatSpeed(it.toDouble()) } ?: "–")
                    HeroMetric("Höhe", last?.altitude?.let { formatHeight(it) } ?: "–")
                } else if (fixes.isNotEmpty()) {
                    HeroMetric("Dauer", formatDuration(durationSec))
                    HeroMetric("Beginn", formatClock(fixes.first().time))
                    HeroMetric("Datum", formatDate(fixes.first().time))
                }
            }
        }
    }
}

@Composable
private fun HeroMetric(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFD5EDE0))
    }
}


/** All profiles with one sentence each. */
@Composable
fun ProfileChoice(mode: Int, ownSeconds: Int, onMode: (Int) -> Unit, onOwnSeconds: (Int) -> Unit) {
    Profile.entries.sortedByDescending { if (it == Profile.INDIVIDUAL) 0 else it.seconds }.forEach { profile ->
        val on = mode == profile.ordinal
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .selectable(on, role = Role.RadioButton) { onMode(profile.ordinal) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RadioButton(selected = on, onClick = null)
            Column(Modifier.weight(1f)) {
                Text(profile.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                small(profile.text)
            }
        }
    }
    if (Profile.entries[mode] == Profile.INDIVIDUAL) Chips {
        listOf(1, 2, 5, 10, 15, 30, 60, 120, 300).forEach { s ->
            FilterChip(selected = ownSeconds == s, onClick = { onOwnSeconds(s) }, label = { Text(if (s < 60) "$s s" else "${s / 60} Min.") })
        }
    }
}
