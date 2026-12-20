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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF81DBB9))
                else lightColorScheme(primary = Color(0xFF08684F))) {
                TrackerScreen()
            }
        }
    }

    private fun start(profile: Profile) {
        if (checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED) {
            startForegroundService(Intent(this, Recorder::class.java).putExtra("profile", profile.ordinal))
        } else Recorder.message.value = "Bitte genauen Standort erlauben"
    }

    @Composable
    private fun TrackerScreen() {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var mode by rememberSaveable { mutableIntStateOf(1) }
        var selection by rememberSaveable { mutableStateOf<String?>(null) }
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
        LaunchedEffect(revision, selection, tab) {
            val result = withContext(Dispatchers.IO) {
                val namespace = runCatching { Web(applicationContext).workspace() }.getOrNull()
                    ?: return@withContext null
                Tracks(applicationContext, namespace).use { db ->
                    val all = db.list()
                    val id = if (tab == 0) all.firstOrNull() else selection?.takeIf { it in all } ?: all.firstOrNull()
                    namespace to Triple(all, id, id?.let { db.read(it) }.orEmpty())
                }
            }
            owner = result?.first.orEmpty()
            list = result?.second?.first.orEmpty()
            current = result?.second?.second
            fixes = result?.second?.third.orEmpty()
        }
        val distance = remember(fixes) { fixes.zipWithNext { a,b -> a.distance(b) }.sum() }
        val labels = listOf("Aufnahme", "Karte", "Statistik", "Konto")
        Scaffold(bottomBar = {
            NavigationBar {
                labels.forEachIndexed { index, title ->
                    NavigationBarItem(selected = tab == index, onClick = { tab = index },
                        icon = { Text(listOf("●", "⌖", "▥", "◎")[index]) }, label = { Text(title) })
                }
            }
        }) { inset ->
            Column(Modifier.padding(inset).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("LH2GPX", color = MaterialTheme.colorScheme.primary)
                Text(labels[tab], style = MaterialTheme.typography.headlineLarge)
                if (tab == 0) {
                    Text(message)
                    Profile.entries.forEach { profile ->
                        FilterChip(selected = mode == profile.ordinal, enabled = !active,
                            onClick = { mode = profile.ordinal },
                            label = { Text("${profile.title} · ${profile.seconds} s") })
                    }
                    Button(modifier = Modifier.fillMaxWidth(), onClick = {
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
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        list.forEachIndexed { i,id ->
                            FilterChip(selected = current == id, onClick = { selection = id },
                                label = { Text("Strecke ${list.size - i}") })
                        }
                    }
                }
                if (fixes.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("%.2f km".format(distance / 1000), style = MaterialTheme.typography.headlineMedium)
                            Text("${fixes.size} Punkte · ${(fixes.last().time - fixes.first().time) / 1000} s")
                            Text(Instant.ofEpochMilli(fixes.first().time).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")))
                            if (tab == 2) {
                                val seconds = (fixes.last().time - fixes.first().time) / 1000.0
                                if (seconds > 0) Text("Ø %.1f km/h".format(distance * 3.6 / seconds))
                                Text("Ø Genauigkeit ±%.0f m".format(fixes.map { it.accuracy }.average()))
                            }
                        }
                    }
                    if (tab == 1) Route(fixes)
                } else if (tab != 3) Text("Noch keine lokalen Punkte vorhanden")
                if (tab == 3) Account(current, fixes, active, owner) {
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
    private fun Account(id: String?, fixes: List<Fix>, active: Boolean, owner: String, refresh: () -> Unit) {
        val scope = rememberCoroutineScope()
        var linked by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var confirm by remember(id, owner) { mutableStateOf(false) }
        var unlink by remember { mutableStateOf(false) }
        var deleting by remember(id, owner) { mutableStateOf(false) }
        var code by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        val web = remember { runCatching { Web(applicationContext) }.getOrNull() }
        if (web == null) { Text("Geschützter Gerätespeicher nicht verfügbar"); return }
        LaunchedEffect(web) { linked = web.linked() }
        fun runRequest(action: suspend () -> String) {
            busy = true
            scope.launch {
                try {
                    status = withContext(Dispatchers.IO + NonCancellable) { action() }
                } catch (e: WebError) {
                    status = "HTTP ${e.status} · Code und Gerätefreigabe prüfen"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { status = "Vorgang fehlgeschlagen. Lokale Strecken bleiben erhalten." }
                finally { linked = web.linked(); busy = false }
            }
        }
        if (!linked) {
            Text("Unter Meine Daten auf lh2gpx.devroeber.de einen Kopplungscode erzeugen.")
            OutlinedTextField(code, { code = it.take(100) }, label = { Text("Kopplungscode") }, singleLine = true)
            Button(enabled = !busy && pairingCode(code) != null, onClick = {
                val input = code
                code = ""
                runRequest { web.pair(input); "Jetzt auf der Webseite bestätigen und App-Abgleich erlauben." }
            }) { Text("Gerät koppeln") }
        } else {
            Text("Geräteschlüssel gespeichert · Abgleich im Webkonto freigeben")
            Button(enabled = !busy && !active && owner == web.workspace() && id != null && fixes.isNotEmpty(),
                onClick = { confirm = true }) { Text("Strecke hochladen") }
            OutlinedButton(enabled = !busy && !active, onClick = { unlink = true }) {
                Text("Gerät trennen")
            }
        }
        if (id != null && !active && owner == web.workspace()) {
            OutlinedButton(enabled = !busy, onClick = { deleting = true }) { Text("Strecke lokal löschen") }
            if (deleting) AlertDialog(onDismissRequest = { deleting = false },
                title = { Text("Lokale Strecke endgültig löschen?") },
                text = { Text("Die ${fixes.size} Punkte werden nur auf diesem Gerät gelöscht. Das Webkonto bleibt unverändert.") },
                confirmButton = { TextButton(onClick = {
                    deleting = false
                    runRequest {
                        Tracks(applicationContext, owner).use { it.delete(id) }
                        withContext(Dispatchers.Main) { refresh() }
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
                    withContext(Dispatchers.Main) { refresh() }
                    "Geräteschlüssel entfernt"
                }
            }) { Text("Trennen") } },
            dismissButton = { TextButton(onClick = { unlink = false }) { Text("Abbrechen") } })
        if (busy) LinearProgressIndicator()
        Text(status)
        if (confirm && id != null) AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Standorte übertragen?") },
            text = { Text("Alle ${fixes.size} Punkte der gewählten Strecke einschließlich privater Orte an $ORIGIN senden? Privatzonen werden erst auf dem Server angewandt.") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                runRequest { "${web.upload(id, fixes, owner)} neue Punkte gespeichert" }
            }) { Text("Hochladen") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } })
    }
}

@Composable
private fun Route(points: List<Fix>) {
    Text("Lokale Streckenskizze · Norden oben")
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(280.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        val west = points.minOf { it.lon }
        val north = points.maxOf { it.lat }
        val ratio = cos(Math.toRadians(north))
        val scale = min((size.width - 40) / max(0.00001, (points.maxOf { it.lon } - west) * ratio),
            (size.height - 40) / max(0.00001, north - points.minOf { it.lat }))
        fun position(p: Fix) = Offset(20f + ((p.lon - west) * ratio * scale).toFloat(),
            20f + ((north - p.lat) * scale).toFloat())
        for (i in 1 until points.size) drawLine(color, position(points[i-1]), position(points[i]), 5f)
        drawCircle(color, 10f, position(points.last()))
    }
}
