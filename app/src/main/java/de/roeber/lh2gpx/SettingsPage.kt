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

@Composable
fun AccountTab(
    section: Section?,
    onSection: (Section?) -> Unit,
    importFile: (android.net.Uri) -> String,
    mode: Int,
    onModeChange: (Int) -> Unit,
    ownSeconds: Int,
    onOwnSecondsChange: (Int) -> Unit,
    notices: List<Notice>,
    onNotice: (Notice) -> Unit,
    onNoticeGone: (Notice) -> Unit,
    revision: Int,
    webTracks: Int,
    id: String?,
    tracks: List<TrackInfo>,
    owner: String,
    fixes: List<Fix>,
    active: Boolean,
    linked: Boolean,
    zones: List<PrivacyZone>,
    photos: List<WebPhoto>,
    wlanOnly: Boolean,
    liveSend: Boolean,
    autoUpload: Boolean,
    waiting: Int,
    onAutoUploadChange: (Boolean) -> Unit,
    onLinkedChange: (Boolean) -> Unit,
    onSnapshotUpdated: (SyncSnapshot) -> Unit,
    onZonesUpdated: (List<PrivacyZone>) -> Unit,
    onPhotosUpdated: (List<WebPhoto>) -> Unit,
    onWlanOnlyChange: (Boolean) -> Unit,
    onLiveSendChange: (Boolean) -> Unit,
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit,
    onCleared: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var uploadProgress by remember { mutableFloatStateOf(0f) }
    var syncLive by remember { mutableStateOf<SyncLiveProgress?>(null) }
    var syncStartedMs by remember { mutableLongStateOf(0L) }
    var status by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var askUpload by remember { mutableStateOf(false) }
    var showImports by remember { mutableStateOf(false) }
    var importJobs by remember { mutableStateOf(emptyList<String>()) }
    var askDisconnect by remember { mutableStateOf(false) }
    var openPhoto by remember { mutableStateOf<WebPhoto?>(null) }
    var library by remember { mutableStateOf(false) }
    if (library) PhotoImport("Alle Fotos", 0, Long.MAX_VALUE, photos, zones, { library = false }) {
        scope.launch { withContext(Dispatchers.IO) { runCatching { Web(context).savedSnapshot() }.getOrNull() }?.let(onSnapshotUpdated) }
    }
    var askLiveConfirm by remember { mutableStateOf(false) }
    var zoneRadius by rememberSaveable { mutableIntStateOf(250) }

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        val parsed = pairingCode(raw)
        if (parsed != null) {
            input = raw
            isError = false
            status = "QR-Code erkannt ($parsed). Tippe auf „Gerät koppeln“ zum Bestätigen."
        } else {
            isError = true
            status = "Kein gültiger LH2GPX-Kopplungs-QR-Code."
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        isError = false
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) {
                    val w = Web(context)
                    if (w.wlanOnly() && !w.isWifiConnected()) throw IllegalStateException("Nur im WLAN aktiviert.")
                    val photo = PhotoHelper.prepare(context, uri)
                        ?: throw IllegalStateException("Foto konnte nicht gelesen werden.")
                    val place = photo.place ?: photo.taken?.let { Tracks.get(context, owner).near(it) }
                    w.uploadPhoto(photo.jpeg, Instant.ofEpochMilli(photo.taken ?: System.currentTimeMillis()).toString(),
                        place?.first, place?.second, "")
                    val snap = w.syncSnapshot()
                    withContext(Dispatchers.Main) { onSnapshotUpdated(snap) }
                    listOfNotNull("Foto hochgeladen.", if (photo.taken == null) "Ohne Aufnahmezeit, daher mit heutigem Datum." else null,
                        if (place == null) "Ohne Aufnahmeort." else null).joinToString(" ")
                }
            } catch (e: WebError) {
                isError = true
                formatApiError(e.status)
            } catch (e: Exception) {
                isError = true
                e.message ?: "Foto-Upload fehlgeschlagen."
            }
            busy = false
        }
    }

    fun runTask(block: suspend () -> String) {
        busy = true
        uploadProgress = 0f
        syncLive = null
        syncStartedMs = System.currentTimeMillis()
        isError = false
        scope.launch {
            status = try {
                withContext(Dispatchers.IO) { block() }
            } catch (error: WebError) {
                isError = true
                formatApiError(error.status)
            } catch (error: IllegalStateException) {
                isError = true
                error.message ?: "Das war nicht möglich. Bitte erneut versuchen."
            } catch (_: java.io.IOException) {
                isError = true
                "Keine Verbindung zu lh2gpx.devroeber.de."
            } catch (_: Exception) {
                isError = true
                "Unerwartete Antwort. Bitte erneut versuchen."
            }
            busy = false
            uploadProgress = 0f
            syncLive = null
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTask {
            importFile(uri)
        }
    }

    // What is going on belongs to every page.
    if (busy) {
        val live = syncLive
        if (live != null) {
            AnimatedSyncProgressCard(progress = live, startedAtMs = syncStartedMs)
        } else if (uploadProgress > 0f) {
            LinearProgressIndicator(
                progress = { uploadProgress },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }

    if (status.isNotEmpty()) {
        Surface(
            color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                status,
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }

    AnimatedContent(section, label = "section", transitionSpec = {
        val side = if (targetState != null) 1 else -1
        (fadeIn(tween(200)) + slideInHorizontally(tween(240)) { side * it / 10 }) togetherWith fadeOut(tween(90))
    }) { page -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { when (page) {
    null -> {
        val open = openChecks().size
        Section.entries.chunked(5).forEach { part ->
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) { Column {
                part.forEachIndexed { i, s ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 68.dp), color = MaterialTheme.colorScheme.outline)
                    SectionRow(s, when (s) {
                        Section.ACCOUNT -> if (linked) "Verbunden · ${if (webTracks == 1) "1 Strecke" else "$webTracks Strecken"}" else "Nicht verbunden. Die App geht auch ohne."
                        Section.RECORD -> "Profil ${Profile.entries[mode].title}"
                        Section.CHECK -> Check.summary(open)
                        Section.TRANSFER -> if (!linked) "Braucht das Webkonto" else if (waiting > 0) "$waiting noch nicht gesichert" else if (autoUpload) "Sichert automatisch" else "Von Hand"
                        Section.PRIVACY -> if (zones.size == 1) "1 Privatzone" else "${zones.size} Privatzonen"
                        Section.NOTICES -> notices.count { !it.read }.let { if (it == 0) "Nichts Neues" else "$it neu" }
                        Section.DATA -> "${if (tracks.size == 1) "1 Strecke" else "${tracks.size} Strecken"} auf diesem Gerät"
                        Section.LOOK -> "${themeMode.label} · ${if (Units.miles.value) "Meilen" else "Kilometer"}"
                        Section.HELP -> "Kurz erklärt, Version ${BuildConfig.VERSION_NAME}"
                    }, warn = s == Section.CHECK && open > 0) { onSection(s) }
                }
            } }
        }
    }
    Section.ACCOUNT -> {
        GelaendeCard(
            title = if (linked) "Webkonto verbunden" else "Webkonto verbinden",
            subtitle = if (linked) "Deine Strecken siehst du auch im Browser auf $ORIGIN." else "Im Browser: $ORIGIN → Mehr → Geräte verwalten → Code anzeigen."
        ) {
            if (!linked) {
            val valid = pairingCode(input) != null
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                onClick = {
                    val opts = ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        setPrompt("LH2GPX Kopplungs-QR-Code scannen")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                    }
                    qrLauncher.launch(opts)
                }
            ) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("QR-Code scannen")
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Kopplungscode oder Pair-Link") },
                supportingText = {
                    if (input.isNotBlank() && !valid) {
                        Text("Bitte gültigen 20-stelligen Code oder $ORIGIN/pair#… eingeben.")
                    }
                },
                isError = input.isNotBlank() && !valid
            )
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && valid,
                onClick = {
                    runTask {
                        Web(context).pair(input)
                        withContext(Dispatchers.Main) {
                            onLinkedChange(true)
                            input = ""
                        }
                        "Gerät gekoppelt. Bestätige es jetzt im Browser unter „Geräte verwalten“."
                    }
                }
            ) {
                Text("Gerät koppeln")
            }
            } else {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                onClick = {
                    runTask {
                        val w = Web(context)
                        if (w.wlanOnly() && !w.isWifiConnected()) {
                            throw IllegalStateException("Sync nur im WLAN aktiviert.")
                        }
                        val snap = w.syncSnapshot { prog ->
                            scope.launch(Dispatchers.Main) { syncLive = prog }
                        }
                        withContext(Dispatchers.Main) { onSnapshotUpdated(snap) }
                        "Abgleich erfolgreich · ${snap.webTracks.size} Strecken, ${snap.photos.size} Fotos, ${snap.zones.size} Zonen."
                    }
                }
            ) {
                Text("Jetzt abgleichen")
            }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { onOpenUrl("$ORIGIN/account.html") }) { Text("Im Browser verwalten") }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !active,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                onClick = { askDisconnect = true }
            ) {
                Text("Gerät vom Webkonto trennen")
            }
            }
        }
    }
    Section.RECORD -> {
        GelaendeCard(title = "Wie genau aufnehmen?", subtitle = if (active) "Gilt ab der nächsten Aufnahme." else null) { ProfileChoice(mode, ownSeconds, onModeChange, onOwnSecondsChange) }
        GelaendeCard(title = "Automatik") { AutomaticSwitches() }
    }
    Section.CHECK -> CheckList()
    Section.TRANSFER -> if (!linked) NeedsAccount { onSection(Section.ACCOUNT) } else {
        GelaendeCard(title = "Ins Webkonto") {
            SwitchRow("Automatisch sichern", if (waiting == 0) "Alle beendeten Strecken sind gesichert." else if (waiting == 1) "Eine Strecke fehlt noch im Webkonto." else "$waiting Strecken fehlen noch im Webkonto.", autoUpload, change = onAutoUploadChange)
            SwitchRow("Live senden", "Zeigt deinen Standort während der Aufnahme im Webkonto.", liveSend) { want -> if (want) askLiveConfirm = true else onLiveSendChange(false) }
            SwitchRow("Nur im WLAN", "Nutzt keine mobilen Daten.", wlanOnly, change = onWlanOnlyChange)
        }
        GelaendeCard(title = "Von Hand", subtitle = "Lädt die zuletzt gewählte Strecke hoch.") {
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !active && id != null && fixes.isNotEmpty(),
                onClick = { askUpload = true }
            ) {
                Text(
                    if (id == null || fixes.isEmpty()) "Keine lokale Strecke zum Hochladen"
                    else "Aktuelle Strecke hochladen (${fixes.size} Punkte)"
                )
            }
        }
    }
    Section.PRIVACY -> {
        if (linked) {
        GelaendeCard(
            title = "Privatzonen (${zones.size})",
            subtitle = "Punkte in diesen Bereichen werden ausgeblendet, auch beim Teilen."
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(100, 250, 500).forEach { r ->
                    FilterChip(
                        modifier = Modifier.weight(1f),
                        selected = zoneRadius == r,
                        onClick = { zoneRadius = r },
                        label = { Text("$r m") }
                    )
                }
            }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                onClick = {
                    runTask {
                        val pt = checkNotNull(currentFix(context)) { "Keine genaue Position gefunden. Bitte im Freien erneut versuchen." }
                        val w = Web(context)
                        val created = w.createZone(pt.lat, pt.lon, zoneRadius)
                        val updated = zones + created
                        withContext(Dispatchers.Main) { onZonesUpdated(updated) }
                        "Privatzone ($zoneRadius m) am aktuellen Ort angelegt."
                    }
                }
            ) {
                Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Privatzone hier anlegen ($zoneRadius m)")
            }
            zones.forEachIndexed { idx, z ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Zone #${idx + 1} · ${z.radiusMetres.toInt()} m",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            runTask {
                                val w = Web(context)
                                w.deleteZone(z.id)
                                val updated = zones.filterNot { it.id == z.id }
                                withContext(Dispatchers.Main) { onZonesUpdated(updated) }
                                "Privatzone gelöscht."
                            }
                        }
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "Löschen", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        } else NeedsAccount { onSection(Section.ACCOUNT) }
        GelaendeCard(title = "Datenschutz", subtitle = "Ohne Webkonto verlässt keine Strecke dein Handy.") {
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { onOpenUrl("$ORIGIN/datenschutz.html") }
        ) {
            Text("Datenschutzerklärung lesen")
        }
        }
    }
    Section.NOTICES -> {
        GelaendeCard(title = "Mitteilungen", subtitle = if (linked) "Gelesen oder entfernt gilt auf allen Geräten." else null) {
            if (notices.isEmpty()) small("Nichts Neues.") else NoticeList(notices, onNotice, onNoticeGone)
        }
        GelaendeCard(title = "Rückblick", subtitle = if (linked) "Gilt für dein ganzes Webkonto." else null) { NoticeSwitches(linked, revision) }
    }
    Section.DATA -> {
    GelaendeCard(title = "Dateien", subtitle = "GPX, GeoJSON, KML und Google Takeout. Dateien ohne Uhrzeit werden zu Touren, denen du folgen kannst.") {
        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { importer.launch(arrayOf("*/*")) }) {
            Text("Datei importieren")
        }
        if (tracks.isNotEmpty()) {
            Text("Alle Aufnahmen dieses Geräts exportieren (${tracks.size})", style = MaterialTheme.typography.bodySmall)
            Chips {
                ExportFormat.entries.forEach { format ->
                    OutlinedButton(enabled = !busy, onClick = {
                        runTask {
                            val db = Tracks.get(context, owner)
                            share(activity!!, tracks.map { ExportTrack(it.id, it.name ?: formatDate(it.started), db.read(it.id)) }, zones, format)
                        }
                    }) { Text(format.title) }
                }
            }
        }
    }
        if (linked) {
        GelaendeCard(
            title = "Fotos (${photos.size})",
            subtitle = "Zeit und Ort kommen aus dem Foto oder deiner Aufnahme."
        ) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                onClick = {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            ) {
                Icon(Icons.Filled.PhotoCamera, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Foto auswählen & hochladen")
            }
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { library = true }) { Text("Fotos aus Mediathek") }
            if (photos.isNotEmpty()) PhotoStrip(remember(photos) { photos.sortedByDescending { it.taken } }) { openPhoto = it }
        }
            GelaendeCard(title = "Importe im Webkonto", subtitle = "Große Dateien lädst du im Browser hoch.") {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                runTask {
                    val jobs = Web(context).importJobs()
                    withContext(Dispatchers.Main) { importJobs = jobs; showImports = true }
                    "${jobs.size} Importe geladen."
                }
            }) { Text("Stand der Importe") }
            }
        }
    }
    Section.LOOK -> {
    GelaendeCard(title = "Darstellung", subtitle = "System folgt deinem Handy.") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThemeMode.entries.forEach { m ->
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = themeMode == m,
                    onClick = { onThemeChange(m) },
                    label = { Text(m.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                )
            }
        }
    }

    if (linked) GelaendeCard(title = "Einheiten", subtitle = "Gilt für die Website und beide Apps.") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false to "Kilometer", true to "Meilen").forEach { (miles, label) ->
                FilterChip(selected = Units.miles.value == miles, enabled = !busy, label = { Text(label) }, onClick = {
                    runTask {
                        Web(context).setMiles(miles)
                        withContext(Dispatchers.Main) { Units.miles.value = miles }
                        "Einheit geändert."
                    }
                })
            }
        }
    }
        GelaendeCard(title = "Während der Aufnahme") {
            val options = remember { Options(context) }
            var laps by remember { mutableStateOf(options.laps) }
            SwitchRow(if (Units.miles.value) "Jede Meile melden" else "Jeden Kilometer melden", "Kurzer Ton mit deiner Zeit für den letzten Abschnitt.", laps) { laps = it; options.laps = it }
            var reminder by remember { mutableStateOf(options.reminder) }
            SwitchRow("An vergessene Aufnahme erinnern", "Fragt nach 60 Min. am selben Ort, ob sie noch laufen soll.", reminder) { reminder = it; options.reminder = it }
        }
        WidgetCard()
    }
    Section.HELP -> Help(onOpenUrl)
    } } }

    if (linked) openPhoto?.let { photo ->
            PhotoDialog(photo, onClose = { openPhoto = null }, onDelete = {
                openPhoto = null
                runTask {
                    Web(context).deletePhoto(photo.id)
                    withContext(Dispatchers.Main) { onPhotosUpdated(photos.filterNot { it.id == photo.id }) }
                    "Foto aus dem Webkonto gelöscht."
                }
            })
        }

    if (askLiveConfirm) {
        AlertDialog(
            onDismissRequest = { askLiveConfirm = false },
            title = { Text("Live-Standort aktivieren?") },
            text = { Text("Während einer aktiven Aufnahme werden Position, Genauigkeit und Akkustand verschlüsselt an dein Webkonto gesendet.") },
            confirmButton = {
                Button(onClick = { askLiveConfirm = false; onLiveSendChange(true) }) { Text("Live senden aktivieren") }
            },
            dismissButton = {
                TextButton(onClick = { askLiveConfirm = false }) { Text("Abbrechen") }
            }
        )
    }

    if (showImports && linked) {
        AlertDialog(onDismissRequest = { showImports = false; importJobs = emptyList() },
            title = { Text("Stand der Importe") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (importJobs.isEmpty()) Text("Keine Importaufträge.")
                importJobs.forEach { Text(it, modifier = Modifier.padding(vertical = 6.dp)) }
            } },
            confirmButton = { TextButton(onClick = { showImports = false; importJobs = emptyList() }) { Text("Schließen") } })
    }

    if (askDisconnect) {
        AlertDialog(
            onDismissRequest = { askDisconnect = false },
            title = { Text("Gerät trennen?") },
            text = { Text("Der lokale Geräteschlüssel wird entfernt und künftige Aufnahmen werden in einem getrennten Bereich gespeichert. Widerrufe das Gerät zusätzlich im Webkonto.") },
            confirmButton = {
                TextButton(onClick = {
                    askDisconnect = false
                    runTask {
                        Web(context).forget()
                        withContext(Dispatchers.Main) {
                            onLinkedChange(false)
                            onCleared()
                        }
                        Recorder.version.value++
                        "Gerät getrennt. Bitte zusätzlich im Webkonto widerrufen."
                    }
                }) { Text("Trennen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { askDisconnect = false }) { Text("Abbrechen") } }
        )
    }

    if (askUpload && id != null) {
        AlertDialog(
            onDismissRequest = { askUpload = false },
            title = { Text("Strecke ins Webkonto laden?") },
            text = { Text("${fixes.size} Punkte werden verschlüsselt an dein LH2GPX-Webkonto übertragen. Privatzonen werden serverseitig angewendet.") },
            confirmButton = {
                TextButton(onClick = {
                    askUpload = false
                    runTask {
                        val stored = Web(context).upload(id, fixes, owner) { batch, total ->
                            uploadProgress = batch.toFloat() / total.coerceAtLeast(1).toFloat()
                        }
                        Recorder.version.value++
                        if (stored == 0) "Alle Punkte waren schon im Webkonto." else "$stored GPS-Punkte im Webkonto gespeichert."
                    }
                }) { Text("Hochladen") }
            },
            dismissButton = { TextButton(onClick = { askUpload = false }) { Text("Abbrechen") } }
        )
    }
}

@Composable
private fun AnimatedSyncProgressCard(progress: SyncLiveProgress, startedAtMs: Long) {
    val paused = progress.pausedSeconds != null
    val accent = if (paused) Color(0xFFD97706) else MaterialTheme.colorScheme.primary
    val transition = rememberInfiniteTransition(label = "syncWave")
    val w1 by transition.animateFloat(
        initialValue = 4f, targetValue = 13f,
        animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "w1"
    )
    val w2 by transition.animateFloat(
        initialValue = 12f, targetValue = 5f,
        animationSpec = infiniteRepeatable(tween(640), RepeatMode.Reverse), label = "w2"
    )
    val w3 by transition.animateFloat(
        initialValue = 6f, targetValue = 12f,
        animationSpec = infiniteRepeatable(tween(580), RepeatMode.Reverse), label = "w3"
    )
    val animatedFrac by animateFloatAsState(
        targetValue = (progress.fraction ?: 0.25f).coerceIn(0.05f, 1f),
        animationSpec = tween(320), label = "syncFrac"
    )
    var elapsedSec by remember { mutableLongStateOf(0L) }
    LaunchedEffect(startedAtMs) {
        while (true) {
            elapsedSec = ((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)) / 1000L
            delay(1000L)
        }
    }
    val bytesLabel = when {
        progress.bytes >= 1_048_576L -> String.format(Locale.GERMANY, "%.1f MB", progress.bytes / 1_048_576.0)
        progress.bytes >= 1024L -> "${progress.bytes / 1024L} KB"
        else -> "${progress.bytes} B"
    }
    val rateLabel = if (elapsedSec >= 1L && progress.bytes > 0L) {
        val bps = progress.bytes / elapsedSec
        if (bps >= 1_048_576L) String.format(Locale.GERMANY, "%.1f MB/s", bps / 1_048_576.0)
        else "${(bps / 1024L).coerceAtLeast(1L)} KB/s"
    } else null
    val steps = listOf("Abgleich", "Strecken", "Fertig")

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Webkonto-Abgleich", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Text(progress.phaseTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (!paused) {
                        listOf(w1, w2, w3).forEach { h ->
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(h.dp)
                                    .background(accent, CircleShape)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = if (paused) "Pause ${progress.pausedSeconds} s"
                        else progress.fraction?.let { "${(it * 100).toInt()} %" } ?: "Läuft",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
            }
            if (progress.fraction != null && !paused) {
                LinearProgressIndicator(
                    progress = { animatedFrac },
                    color = accent,
                    modifier = Modifier.fillMaxWidth().height(7.dp)
                )
            } else {
                LinearProgressIndicator(
                    color = accent,
                    modifier = Modifier.fillMaxWidth().height(7.dp)
                )
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                steps.forEachIndexed { idx, label ->
                    val active = idx == progress.phaseIndex
                    val done = idx < progress.phaseIndex || progress.phaseIndex >= 2
                    val bg = when {
                        done -> MaterialTheme.colorScheme.primaryContainer
                        active -> accent.copy(alpha = 0.18f)
                        else -> MaterialTheme.colorScheme.surface
                    }
                    val fg = when {
                        done -> MaterialTheme.colorScheme.onPrimaryContainer
                        active -> accent
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(shape = CircleShape, color = bg) {
                        Text(
                            text = (if (done) "✓ " else if (active && paused) "⏸ " else if (active) "● " else "○ ") + label,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active || done) FontWeight.SemiBold else FontWeight.Normal,
                            color = fg
                        )
                    }
                }
            }
            Text(progress.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val metrics = buildList {
                    if (progress.pages > 0) add("Blöcke" to "${progress.pages}")
                    if (progress.bytes > 0) add("Daten" to bytesLabel)
                    if (rateLabel != null) add("Tempo" to rateLabel)
                    if (elapsedSec >= 1L) add("Dauer" to "${elapsedSec} s")
                }
                metrics.forEach { (k, v) ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)) {
                            Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(v, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}


/** The settings in the order of how often they are needed. */
enum class Section(val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    ACCOUNT("Webkonto", Icons.Filled.Cloud), RECORD("Aufnahme", Icons.Filled.RadioButtonChecked), CHECK("Hintergrund-Check", Icons.Filled.HealthAndSafety),
    TRANSFER("Übertragung", Icons.Filled.Sync), PRIVACY("Privatsphäre", Icons.Filled.Shield), NOTICES("Mitteilungen", Icons.Filled.Notifications),
    DATA("Daten", Icons.Filled.Folder), LOOK("Anzeige", Icons.Filled.Palette), HELP("Hilfe", Icons.AutoMirrored.Filled.Help)
}

@Composable
private fun SectionRow(section: Section, status: String, warn: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
) {
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Icon(section.icon, contentDescription = null, tint = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(21.dp))
    }
    Column(Modifier.weight(1f)) {
        Text(section.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(status, style = MaterialTheme.typography.bodySmall, color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NeedsAccount(onOpen: () -> Unit) = GelaendeCard(title = "Braucht das Webkonto", subtitle = "Es zeigt deine Strecken auch im Browser.") {
    Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text("Webkonto verbinden") }
}

@Composable
private fun Help(onOpenUrl: (String) -> Unit) {
    GelaendeCard(title = "Kurz erklärt") {
        listOf(
            "Aufnehmen" to "Starten, Handy einstecken, losgehen. Die App misst auch bei dunklem Bildschirm.",
            "Ansehen" to "Unter „Karte“ das Blatt hochziehen: Werte, Höhe, Tempo, Fotos.",
            "Abfliegen" to "Die Kamera fliegt deinen Weg in 3D nach.",
            "Ebenen" to "Kartenbild, Tempofarben, Heatmap und Fotos an einer Stelle.",
            "Webkonto" to "Freiwillig. Sichert deine Strecken und zeigt sie im Browser.",
            "Lücken?" to "Öffne den Hintergrund-Check und behebe die offenen Punkte."
        ).forEach { (title, text) -> Column { Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold); small(text) } }
    }
    GelaendeCard(title = "LH2GPX ${BuildConfig.VERSION_NAME}") {
        OutlinedButton(onClick = { onOpenUrl(ORIGIN.let { if (it.startsWith("http")) it else "https://$it" }) }, modifier = Modifier.fillMaxWidth()) { Text("Website öffnen") }
        // Required notice: the web account fills in missing altitudes from this elevation model.
        small("Karten: © OpenStreetMap, OpenFreeMap, OpenTopoMap (CC BY-SA), EOX mit Copernicus-Daten. Relief: Mapzen, SRTM. " +
            "Fehlende Höhen ergänzt das Webkonto: Produced using Copernicus WorldDEM-30 © DLR e.V. 2010–2014 and © Airbus Defence and Space GmbH 2014–2018 " +
            "provided under COPERNICUS by the European Union and ESA; all rights reserved.")
    }
}

/** Android places a widget on request, so nobody has to look for it in the launcher. */
@Composable
fun WidgetCard() {
    val context = LocalContext.current
    val manager = remember { android.appwidget.AppWidgetManager.getInstance(context) }
    if (manager?.isRequestPinAppWidgetSupported != true) return
    GelaendeCard(title = "Widgets", subtitle = "Lege sie mit einem Tipp auf den Startbildschirm.") {
        Chips {
            listOf("Aufnahme" to RecordingWidget::class.java, "Kilometer" to DistanceWidget::class.java, "Letzte Strecke" to LatestWidget::class.java,
                "Ziele" to GoalsWidget::class.java, "Aktive Tage" to DaysWidget::class.java, "Rückblick" to MemoryWidget::class.java).forEach { (title, kind) ->
                OutlinedButton(onClick = { runCatching {
                    manager.requestPinAppWidget(android.content.ComponentName(context, kind),
                        android.os.Bundle().apply { putParcelable(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, Widgets.views(context, kind)) }, null)
                } }) { Text(title) }
            }
        }
    }
}

