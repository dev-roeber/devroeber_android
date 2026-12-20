package de.roeber.lh2gpx

import android.Manifest.permission.*
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import org.json.JSONObject
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import java.util.UUID
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlin.math.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            var theme by remember { mutableStateOf("system") }
            val dark = theme == "dark" || (theme != "light" && isSystemInDarkTheme())
            MaterialTheme(colorScheme = terrainColors(dark),
                shapes = Shapes(medium = RoundedCornerShape(16.dp), small = RoundedCornerShape(10.dp))) {
                TrackerScreen(theme) { theme = it }
            }
        }
    }

    private fun start(profile: Profile) {
        if (checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED) {
            startForegroundService(Intent(this, Recorder::class.java).putExtra("profile", profile.ordinal))
        } else Recorder.message.value = "Bitte genauen Standort erlauben"
    }

    @Composable
    private fun TrackerScreen(theme: String, onTheme: (String) -> Unit) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var mode by rememberSaveable { mutableIntStateOf(1) }
        var selection by rememberSaveable { mutableStateOf<String?>(null) }
        val busy by Web.working.collectAsState()
        val active by Recorder.active.collectAsState()
        val message by Recorder.message.collectAsState()
        val revision by Recorder.version.collectAsState()
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            start(Profile.entries[mode])
        }
        var list by remember { mutableStateOf(emptyList<String>()) }
        var fixes by remember { mutableStateOf(emptyList<Fix>()) }
        var current by remember { mutableStateOf<String?>(null) }
        var owner by remember { mutableStateOf("") }
        var miles by remember { mutableStateOf(false) }
        var updated by remember { mutableLongStateOf(0L) }
        var stats by remember { mutableStateOf<JSONObject?>(null) }
        var photos by remember { mutableStateOf(emptyList<JSONObject>()) }
        var zones by remember { mutableStateOf(emptyList<JSONObject>()) }
        var autoStatus by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            val client = withContext(Dispatchers.IO) { runCatching { Web(applicationContext) }.getOrNull() }
            if (client != null && client.linked() && client.autoPull && !Recorder.active.value &&
                Web.working.compareAndSet(false, true)) {
                try {
                    autoStatus = withContext(Dispatchers.IO + NonCancellable) { client.sync(client.workspace()) }
                } catch (e: CancellationException) { throw e }
                catch (_: WifiRequired) { autoStatus = "Webdaten warten auf WLAN" }
                catch (_: Exception) { autoStatus = "Abgleich fehlgeschlagen · Unter Konto erneut versuchen" }
                finally { Web.working.value = false; Recorder.version.value++ }
            }
        }
        LaunchedEffect(revision, selection, tab, busy) {
            if (busy) {
                if (current?.startsWith("web:") == true) { current = null; fixes = emptyList() }
                stats = null
                photos = emptyList()
                zones = emptyList()
                updated = 0
                return@LaunchedEffect
            }
            val result = withContext(Dispatchers.IO) {
                val namespace = runCatching { Web(applicationContext).workspace() }.getOrNull()
                    ?: return@withContext null
                Tracks(applicationContext, namespace).use { db ->
                    Mirror(applicationContext, namespace).use { mirror ->
                        val prefs = mirror.items("settings").firstOrNull()?.optJSONObject("data")
                        val all = db.list() + if (tab == 0) emptyList() else mirror.tracks()
                        val id = if (tab == 0) all.firstOrNull() else selection?.takeIf { it in all } ?: all.firstOrNull()
                        val points = id?.let { if (it.startsWith("web:")) mirror.read(it) else db.read(it) }.orEmpty()
                        ScreenData(namespace, all, id, points, mirror.updated(), if (tab == 3) mirror.items("zone") else emptyList(),
                            if (tab == 2) mirror.items("stats").firstOrNull() else null,
                            if (tab == 3) mirror.items("photo") else emptyList(),
                            prefs?.optString("units") == "mi", prefs?.optString("theme", "system") ?: "system")
                    }
                }
            }
            owner = result?.owner.orEmpty()
            list = result?.tracks.orEmpty()
            current = result?.id
            fixes = result?.points.orEmpty()
            updated = result?.updated ?: 0L
            stats = result?.stats
            photos = result?.photos.orEmpty()
            zones = result?.zones.orEmpty()
            miles = result?.miles == true
            onTheme(result?.theme ?: "system")
        }
        val distance = remember(fixes) { trackDistance(fixes) }
        val labels = listOf("Aufnahme", "Karte", "Statistik", "Konto")
        val scroll = rememberScrollState()
        LaunchedEffect(tab) { scroll.scrollTo(0); autoStatus = "" }
        Scaffold(bottomBar = {
            NavigationBar {
                labels.forEachIndexed { index, title ->
                    NavigationBarItem(enabled = !busy, selected = tab == index, onClick = { tab = index },
                        icon = { Text(listOf("●", "⌖", "▥", "◎")[index], Modifier.clearAndSetSemantics {}) }, label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                }
            }
        }) { inset ->
            Column(Modifier.padding(inset).fillMaxSize().verticalScroll(scroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("LH2GPX", color = MaterialTheme.colorScheme.primary)
                Text(labels[tab], Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
                if (busy) {
                    Text("Übertragung läuft …", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (autoStatus.isNotEmpty()) Text(autoStatus)
                if (tab == 0) {
                    Text(message)
                    Profile.entries.forEach { profile ->
                        FilterChip(selected = mode == profile.ordinal, enabled = !active,
                            onClick = { mode = profile.ordinal },
                            label = { Text("${profile.title} · ${profile.seconds} s") })
                    }
                    Button(enabled = !busy || active, modifier = Modifier.fillMaxWidth(), onClick = {
                        if (active) {
                            startService(Intent(this@MainActivity, Recorder::class.java).setAction("stop"))
                        } else {
                            selection = null
                            permissions.launch(buildList {
                                add(ACCESS_COARSE_LOCATION)
                                add(ACCESS_FINE_LOCATION)
                                if (Build.VERSION.SDK_INT >= 33) add(POST_NOTIFICATIONS)
                            }.toTypedArray())
                        }
                    }) { Text(if (active) "Aufnahme beenden" else "Aufnahme starten") }
                    Text("Speicherung auf diesem Gerät. Nur ein bestätigter Upload überträgt Punkte.")
                } else if (list.isNotEmpty()) {
                    LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(list, key = { _, id -> id }) { i,id ->
                            FilterChip(enabled = !busy, selected = current == id, onClick = { selection = id },
                                label = { Text((if (id.startsWith("web:")) "Webkonto" else "Lokal") + " · ${i + 1}") })
                        }
                    }
                }
                if (fixes.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (miles) "%.2f mi".format(distance / 1609.344) else "%.2f km".format(distance / 1000), style = MaterialTheme.typography.headlineMedium)
                            Text("${fixes.size} Punkte · ${(fixes.last().time - fixes.first().time) / 1000} s")
                            Text(Instant.ofEpochMilli(fixes.first().time).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")))
                            if (tab == 2) {
                                val seconds = (fixes.last().time - fixes.first().time) / 1000.0
                                if (seconds > 0) Text(if (miles) "Ø %.1f mph".format(distance / 1609.344 * 3600 / seconds) else "Ø %.1f km/h".format(distance * 3.6 / seconds))
                                if (fixes.first().position == null) Text("Ø Genauigkeit ±%.0f m".format(fixes.map { it.accuracy }.average()))
                            }
                        }
                    }
                    if (tab == 1) Route(fixes)
                } else if (tab != 3) Text(if (tab == 0) "Starte eine Aufnahme, um GPS-Punkte zu speichern." else "Starte eine Aufnahme oder lade unter Konto deine Webdaten.")
                if (tab == 2) stats?.let { total ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Webkonto · Alle Jahre", style = MaterialTheme.typography.titleMedium)
                            val meters = total.optDouble("metres", 0.0)
                            Text(if (miles) "%.2f mi".format(meters / 1609.344) else "%.2f km".format(meters / 1000),
                                style = MaterialTheme.typography.headlineMedium)
                            Text("${total.optInt("tracks")} Strecken · ${total.optInt("active_days")} aktive Tage")
                            Text("${total.optLong("points")} Punkte · ${total.optLong("climb")} m Anstieg")
                        }
                    }
                }
                if (tab == 3) Account(current, fixes, active, owner, busy, updated, zones, photos, miles, theme) {
                    selection = null
                    current = null
                    fixes = emptyList()
                    list = emptyList()
                    owner = ""
                    Recorder.version.value++
                }
            }
        }
    }

    @Composable
    private fun Account(id: String?, fixes: List<Fix>, active: Boolean, owner: String, busy: Boolean, updated: Long, zones: List<JSONObject>, photos: List<JSONObject>, miles: Boolean, theme: String, refresh: () -> Unit) {
        val scope = rememberCoroutineScope()
        var linked by remember { mutableStateOf(false) }
        val remote = id?.startsWith("web:") == true
        var pending by remember(owner, id) { mutableStateOf<Change?>(null) }
        var confirm by remember(id, owner) { mutableStateOf(false) }
        var unlink by remember { mutableStateOf(false) }
        var deleting by remember(id, owner) { mutableStateOf(false) }
        var code by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        val web = remember { runCatching { Web(applicationContext) }.getOrNull() }
        if (web == null) { Text("Geschützter Gerätespeicher nicht verfügbar"); return }
        LaunchedEffect(web) { linked = web.linked() }
        fun runRequest(action: () -> String) {
            if (!Web.working.compareAndSet(false, true)) return
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    status = withContext(Dispatchers.IO + NonCancellable) { action() }
                } catch (_: WifiRequired) {
                    status = "WLAN erforderlich. Netzwerk prüfen oder mobile Daten erlauben."
                } catch (e: WebError) {
                    status = when (e.status) {
                        401, 403 -> "Im Webkonto Gerät bestätigen und App-Abgleich erlauben."
                        413 -> "Speicherplatz oder Größe der Übertragung prüfen."
                        429 -> "Server ausgelastet. Später erneut abgleichen."
                        else -> "Anfrage fehlgeschlagen (HTTP ${e.status}). Abgleich erneut starten."
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { status = "Vorgang fehlgeschlagen. Lokale Strecken bleiben erhalten." }
                finally { Web.working.value = false
                    linked = web.linked()
                    if (!linked) refresh() else Recorder.version.value++ }
            }
        }
        var photo by remember(owner) { mutableStateOf<android.graphics.Bitmap?>(null) }
        var chosen by remember(owner) { mutableStateOf<android.net.Uri?>(null) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { chosen = it }
        if (!busy && status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (!linked) {
            Text("Unter Meine Daten auf lh2gpx.devroeber.de einen Kopplungscode erzeugen.")
            OutlinedTextField(code, { code = it.take(100) }, label = { Text("Kopplungscode") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            Button(enabled = !busy && pairingCode(code) != null, onClick = {
                val input = code
                code = ""
                runRequest { web.pair(input); "Jetzt auf der Webseite bestätigen und App-Abgleich erlauben." }
            }) { Text("Gerät koppeln") }
        } else {
            val available = !busy && !active && owner == web.workspace()
            var wifi by remember { mutableStateOf(web.wifiOnly) }
            Text("Webkonto & App-Abgleich", style = MaterialTheme.typography.titleLarge)
            Text(if (updated == 0L) "Kein vollständiger Abgleich verfügbar. Gerät im Webkonto bestätigen und App-Abgleich erlauben."
                else "Zuletzt abgeglichen · " + Instant.ofEpochMilli(updated).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Nur über WLAN", Modifier.weight(1f))
                Switch(checked = wifi, enabled = !busy, onCheckedChange = { web.wifiOnly = it; wifi = it })
            }
            var auto by remember { mutableStateOf(web.autoPull) }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Webdaten beim App-Start laden", Modifier.weight(1f))
                Switch(checked = auto, enabled = !busy, onCheckedChange = { web.autoPull = it; auto = it })
            }
            var background by remember { mutableStateOf(web.backgroundPull) }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Webdaten im Hintergrund laden")
                    Text("Etwa alle 6 Stunden, wenn Akku und Speicher ausreichen. Kein Upload.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = background, enabled = !busy, onCheckedChange = {
                    web.backgroundPull = it
                    background = it
                })
            }
            Button(modifier = Modifier.fillMaxWidth(), enabled = available, onClick = { runRequest { web.sync(owner) } }) { Text("Jetzt abgleichen") }
            OutlinedButton(enabled = available, onClick = { runRequest { web.sync(owner, full = true) } }) {
                Text("Webdaten neu laden")
            }
            if (updated > 0) {
                HorizontalDivider()
                Text("Darstellung", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, title) in listOf("system" to "Wie Gerät", "light" to "Hell", "dark" to "Dunkel")) {
                        FilterChip(selected = theme == key, enabled = available, onClick = {
                            runRequest { web.sync(owner, change = Change("PUT", "settings", JSONObject().put("theme", key))) }
                        }, label = { Text(title) })
                    }
                }
                Text("Einheiten im Webkonto")
                Row {
                    for (unit in listOf("km", "mi")) FilterChip(selected = miles == (unit == "mi"),
                        enabled = available, onClick = {
                            runRequest { web.sync(owner, change = Change("PUT", "settings", JSONObject().put("units", unit))) }
                        }, label = { Text(unit) })
                }
                Text("Privatzonen · ${zones.size}", style = MaterialTheme.typography.titleMedium)
                val endpoint = fixes.lastOrNull()
                if (endpoint != null) OutlinedButton(enabled = available, onClick = {
                    pending = Change("POST", "zones", JSONObject().put("lat", endpoint.lat)
                        .put("lon", endpoint.lon).put("radius", 100))
                }) { Text("Endpunkt schützen · 100 m") }
                zones.forEach { zone ->
                    TextButton(enabled = available, onClick = {
                        pending = Change("DELETE", "zones/" + UUID.fromString(zone.getString("id")))
                    }) { Text("Zone entfernen · %.4f, %.4f · %d m".format(zone.getDouble("lat"), zone.getDouble("lon"), zone.getInt("radius"))) }
                }
                Text("Fotos · ${photos.size}", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(enabled = available, onClick = { picker.launch("image/*") }) { Text("Foto auswählen") }
                LazyRow(Modifier.fillMaxWidth()) {
                    itemsIndexed(photos) { i, item ->
                        TextButton(enabled = available, onClick = {
                            runRequest {
                                val bitmap = web.image(owner, item.getString("id"))
                                scope.launch { photo = bitmap }
                                "Foto geladen"
                            }
                        }) { Text("Foto ${i+1} · " + item.optString("day")) }
                    }
                }
                if (remote) OutlinedButton(enabled = available, onClick = {
                    pending = Change("DELETE", "tracks/" + java.util.UUID.fromString(id.removePrefix("web:")))
                }) { Text("Strecke im Webkonto löschen") }
            }
            photo?.let { bitmap ->
                AlertDialog(onDismissRequest = { photo = null },
                    text = { Image(bitmap.asImageBitmap(), "Foto aus dem Webkonto", Modifier.fillMaxWidth()) },
                    confirmButton = { TextButton(onClick = { photo = null }) { Text("Schließen") } })
            }
            chosen?.let { uri ->
                val client = remember(uri) { UUID.randomUUID() }
                val time = remember(uri) { Instant.now() }
                AlertDialog(onDismissRequest = { chosen = null }, title = { Text("Foto ins Webkonto laden?") },
                    text = { Text("Das Bild wird als JPEG ohne Standortdaten übertragen. Als Datum gilt der Zeitpunkt der Auswahl.") },
                    confirmButton = { TextButton(enabled = available, onClick = {
                        chosen = null
                        runRequest { web.uploadPhoto(owner, uri, client, time); web.sync(owner) }
                    }) { Text("Hochladen") } },
                    dismissButton = { TextButton(onClick = { chosen = null }) { Text("Abbrechen") } })
            }
            pending?.let { change ->
                val zone = change.path.startsWith("zones")
                val adding = change.method == "POST"
                val action = if (adding) "Zone anlegen" else if (zone) "Zone entfernen" else "Im Webkonto löschen"
                val detail = when {
                    adding -> "Der Endpunkt wird als Mittelpunkt an das Webkonto gesendet. Punkte im Umkreis von 100 Metern werden dort ausgeblendet. Lokale Originale bleiben sichtbar."
                    zone -> "Standorte in dieser Zone können auf allen verbundenen Geräten wieder sichtbar werden."
                    else -> "Nach dem Abgleich verschwindet die Strecke auf allen verbundenen Geräten. Lokale Originalaufnahmen bleiben erhalten."
                }
                AlertDialog(onDismissRequest = { pending = null }, title = { Text("$action?") },
                    text = { Text(detail) },
                    confirmButton = { TextButton(enabled = available, onClick = {
                        pending = null
                        runRequest { web.sync(owner, change = change) }
                    }) { Text(action) } },
                    dismissButton = { TextButton(onClick = { pending = null }) { Text("Abbrechen") } })
            }
            if (!remote && id != null) {
                Button(enabled = available && fixes.isNotEmpty(), onClick = { confirm = true }) {
                    Text("Strecke hochladen")
                }
            }
            OutlinedButton(enabled = !busy && !active, onClick = { unlink = true }) {
                Text("Gerät trennen")
            }
        }
        if (!remote && id != null && !active && owner == web.workspace()) {
            OutlinedButton(enabled = !busy, onClick = { deleting = true }) { Text("Strecke lokal löschen") }
            if (deleting) AlertDialog(onDismissRequest = { deleting = false },
                title = { Text("Lokale Strecke endgültig löschen?") },
                text = { Text("Die ${fixes.size} Punkte werden nur auf diesem Gerät gelöscht. Das Webkonto bleibt unverändert.") },
                confirmButton = { TextButton(onClick = {
                    deleting = false
                    runRequest {
                        Tracks(applicationContext, owner).use { it.delete(id) }

                        "Lokale Strecke gelöscht"
                    }
                }) { Text("Löschen") } },
                dismissButton = { TextButton(onClick = { deleting = false }) { Text("Abbrechen") } })
        }
        if (unlink && !active) AlertDialog(onDismissRequest = { unlink = false },
            title = { Text("Gerät trennen?") },
            text = { Text("Die bisherigen lokalen Strecken bleiben auf dem Gerät, sind danach aber in der App nicht mehr zugänglich. Vorher sichern. Das Gerät auch auf der Website entfernen.") },
            confirmButton = { TextButton(onClick = {
                unlink = false
                runRequest {
                    web.forget()

                    "Geräteschlüssel entfernt"
                }
            }) { Text("Trennen") } },
            dismissButton = { TextButton(onClick = { unlink = false }) { Text("Abbrechen") } })

        if (confirm && id != null) AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Standorte übertragen?") },
            text = { Text("Alle ${fixes.size} Punkte der gewählten Strecke einschließlich privater Orte an $ORIGIN senden? Privatzonen werden erst auf dem Server angewandt.") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                runRequest {
                    web.upload(id, fixes, owner)
                    web.sync(owner)
                }
            }) { Text("Hochladen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } })
    }
}

@Composable
private fun Route(points: List<Fix>) {
    Text("Streckenskizze · Norden oben")
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.semantics {
        contentDescription = "Streckenskizze mit ${points.size} Punkten, Norden oben"
    }.fillMaxWidth().height(280.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val west = points.minOf { it.lon }
        val north = points.maxOf { it.lat }
        val ratio = cos(Math.toRadians(north))
        val scale = min((size.width - 40) / max(0.00001, (points.maxOf { it.lon } - west) * ratio),
            (size.height - 40) / max(0.00001, north - points.minOf { it.lat }))
        fun position(p: Fix) = Offset(20f + ((p.lon - west) * ratio * scale).toFloat(),
            20f + ((north - p.lat) * scale).toFloat())
        for (i in 1 until points.size) if (points[i].continues(points[i-1])) drawLine(color, position(points[i-1]), position(points[i]), 5f)
        drawCircle(color, 10f, position(points.last()))
    }
}

private data class ScreenData(val owner: String, val tracks: List<String>, val id: String?, val points: List<Fix>,
    val updated: Long, val zones: List<JSONObject>, val stats: JSONObject?, val photos: List<JSONObject>, val miles: Boolean, val theme: String)
