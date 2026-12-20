package de.roeber.lh2gpx

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("ui_prefs", MODE_PRIVATE)
        val initialMode = ThemeMode.fromKey(prefs.getString("theme", ThemeMode.SYSTEM.key))
        setContent {
            var themeMode by rememberSaveable { mutableStateOf(initialMode) }
            val systemDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(isDark) {
                val style = if (isDark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            GelaendeTheme(mode = themeMode) {
                TrackerScreen(
                    themeMode = themeMode,
                    onThemeChange = { next ->
                        themeMode = next
                        prefs.edit().putString("theme", next.key).apply()
                    }
                )
            }
        }
    }

    private fun startRecording(profile: Profile) {
        if (checkSelfPermission(ACCESS_FINE_LOCATION) == PERMISSION_GRANTED) {
            startForegroundService(Intent(this, Recorder::class.java).putExtra("profile", profile.ordinal))
        } else {
            Recorder.message.value = "Bitte genauen Standort erlauben"
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    @Composable
    private fun TrackerScreen(themeMode: ThemeMode, onThemeChange: (ThemeMode) -> Unit) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var mode by rememberSaveable { mutableIntStateOf(1) }
        var selection by rememberSaveable { mutableStateOf<String?>(null) }
        val active by Recorder.active.collectAsState()
        val message by Recorder.message.collectAsState()
        val liveStatus by Recorder.liveStatus.collectAsState()
        val revision by Recorder.version.collectAsState()
        val scope = rememberCoroutineScope()
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startRecording(Profile.entries[mode])
        }

        var list by remember { mutableStateOf(emptyList<String>()) }
        var fixes by remember { mutableStateOf(emptyList<Fix>()) }
        var current by remember { mutableStateOf<String?>(null) }
        var owner by remember { mutableStateOf("") }
        var linked by remember { mutableStateOf(false) }
        var zones by remember { mutableStateOf(emptyList<PrivacyZone>()) }
        var wlanOnly by remember { mutableStateOf(false) }
        var liveSend by remember { mutableStateOf(false) }
        var statsYear by rememberSaveable { mutableIntStateOf(0) }
        var webStats by remember { mutableStateOf<WebStatsSummary?>(null) }
        var webStatsLoading by remember { mutableStateOf(false) }
        var webStatsError by remember { mutableStateOf<String?>(null) }

        fun loadWebStats(year: Int) {
            if (!linked) return
            webStatsLoading = true
            webStatsError = null
            scope.launch {
                try {
                    val data = withContext(Dispatchers.IO) {
                        val w = Web(applicationContext)
                        if (w.wlanOnly() && !w.isWifiConnected()) throw IllegalStateException("Nur im WLAN aktiviert.")
                        w.fetchStats(year)
                    }
                    webStats = data
                } catch (e: WebError) {
                    webStatsError = formatApiError(e.status)
                } catch (e: Exception) {
                    webStatsError = e.message ?: "Webkonto-Statistik konnte nicht geladen werden."
                }
                webStatsLoading = false
            }
        }

        LaunchedEffect(revision, selection, tab) {
            val result = withContext(Dispatchers.IO) {
                val web = runCatching { Web(applicationContext) }.getOrNull() ?: return@withContext null
                val namespace = web.workspace()
                val isLinked = web.linked()
                val savedZ = web.savedZones()
                val wOnly = web.wlanOnly()
                val lSend = web.liveSendEnabled()
                Tracks(applicationContext, namespace).use { db ->
                    val all = db.list()
                    val id = if (tab == 0) all.firstOrNull() else selection?.takeIf { it in all } ?: all.firstOrNull()
                    arrayOf(namespace, isLinked, all, id, id?.let { db.read(it) }.orEmpty(), savedZ, wOnly, lSend)
                }
            }
            if (result != null) {
                owner = result[0] as String
                linked = result[1] as Boolean
                @Suppress("UNCHECKED_CAST")
                list = result[2] as List<String>
                current = result[3] as String?
                @Suppress("UNCHECKED_CAST")
                fixes = result[4] as List<Fix>
                @Suppress("UNCHECKED_CAST")
                zones = result[5] as List<PrivacyZone>
                wlanOnly = result[6] as Boolean
                liveSend = result[7] as Boolean
            }
        }

        LaunchedEffect(tab, linked, statsYear) {
            if (tab == 2 && linked) loadWebStats(statsYear)
        }

        val distance = remember(fixes) { fixes.zipWithNext { a, b -> a.distance(b) }.sum() }
        val durationSec = remember(fixes) {
            if (fixes.size >= 2) (fixes.last().time - fixes.first().time) / 1000L else 0L
        }
        val labels = listOf("Aufnahme", "Karte", "Statistik", "Konto")
        val icons = listOf(
            Icons.Filled.LocationOn,
            Icons.Filled.Place,
            Icons.Filled.Info,
            Icons.Filled.AccountCircle
        )

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    labels.forEachIndexed { index, title ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { Icon(icons[index], contentDescription = title) },
                            label = { Text(title, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        ) { inset ->
            Column(
                modifier = Modifier
                    .padding(inset)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "LH2GPX",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            labels[tab],
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    StatusPill(
                        label = if (active) "Aktiv" else if (linked) "Webkonto" else "Lokal",
                        highlighted = active || linked
                    )
                }

                if (liveStatus.isNotEmpty() || webStatsLoading) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (webStatsLoading) "Synchronisiere Webkonto …" else liveStatus,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                when (tab) {
                    0 -> RecordingTab(
                        active = active,
                        message = message,
                        mode = mode,
                        onModeChange = { mode = it },
                        distance = distance,
                        durationSec = durationSec,
                        fixes = fixes,
                        onToggle = {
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
                        }
                    )

                    1 -> MapTab(
                        list = list,
                        current = current,
                        onSelect = { selection = it },
                        fixes = fixes,
                        distance = distance,
                        durationSec = durationSec
                    )

                    2 -> StatsTab(
                        list = list,
                        current = current,
                        onSelect = { selection = it },
                        fixes = fixes,
                        distance = distance,
                        durationSec = durationSec,
                        linked = linked,
                        statsYear = statsYear,
                        onStatsYearChange = { statsYear = it },
                        webStats = webStats,
                        webStatsLoading = webStatsLoading,
                        webStatsError = webStatsError,
                        onRetryWebStats = { loadWebStats(statsYear) }
                    )

                    3 -> AccountTab(
                        id = current,
                        owner = owner,
                        fixes = fixes,
                        active = active,
                        linked = linked,
                        zones = zones,
                        wlanOnly = wlanOnly,
                        liveSend = liveSend,
                        onLinkedChange = { linked = it },
                        onZonesUpdated = { zones = it },
                        onWlanOnlyChange = { v ->
                            wlanOnly = v
                            Web(applicationContext).setWlanOnly(v)
                        },
                        onLiveSendChange = { v ->
                            liveSend = v
                            Web(applicationContext).setLiveSendEnabled(v)
                        },
                        themeMode = themeMode,
                        onThemeChange = onThemeChange,
                        onCleared = { selection = null },
                        onOpenUrl = ::openExternalUrl
                    )
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }

    @Composable
    private fun StatusPill(label: String, highlighted: Boolean) {
        Surface(
            color = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    @Composable
    private fun RecordingTab(
        active: Boolean,
        message: String,
        mode: Int,
        onModeChange: (Int) -> Unit,
        distance: Double,
        durationSec: Long,
        fixes: List<Fix>,
        onToggle: () -> Unit
    ) {
        // Hero Banner im „Gelände“-Look
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(GelaendeColors.HeroStart, GelaendeColors.HeroEnd)))
                .padding(20.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (active) "AUFNAHME AKTIV" else "BEREIT FÜR DEINE STRECKE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFC3F4D0)
                )
                Text(
                    message,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    HeroMetric("Strecke", formatDistance(distance))
                    HeroMetric("Dauer", formatDuration(durationSec))
                    HeroMetric("Punkte", fixes.size.toString())
                }
            }
        }

        // Start / Stopp Steuerung
        Button(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = if (active) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            } else {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            },
            onClick = onToggle
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (active) "Aufnahme stoppen" else "Aufnahme starten",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        // Tracking-Profil Karte
        GelaendeCard(title = "Aufnahme-Profil", subtitle = "Takt und Mindestabstand pro GPS-Punkt") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Profile.entries.forEach { profile ->
                    FilterChip(
                        selected = mode == profile.ordinal,
                        enabled = !active,
                        onClick = { onModeChange(profile.ordinal) },
                        label = { Text("${profile.title} · ${profile.seconds}s") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
            Text(
                "GPS-Punkte werden zuerst lokal auf deinem Gerät gespeichert und erst nach deiner Freigabe ins Webkonto übertragen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (fixes.isNotEmpty()) {
            val avgAcc = remember(fixes) { fixes.map { it.accuracy }.average() }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Letzter Fix", formatTime(fixes.last().time))
                KpiTile(Modifier.weight(1f), "Ø Genauigkeit", "±${avgAcc.toInt()} m")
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

    @Composable
    private fun TrackSelectorRow(list: List<String>, current: String?, onSelect: (String) -> Unit) {
        if (list.isEmpty()) return
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            list.forEachIndexed { index, id ->
                FilterChip(
                    selected = id == current,
                    onClick = { onSelect(id) },
                    label = { Text("Strecke #${list.size - index}") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                )
            }
        }
    }

    @Composable
    private fun MapTab(
        list: List<String>,
        current: String?,
        onSelect: (String) -> Unit,
        fixes: List<Fix>,
        distance: Double,
        durationSec: Long
    ) {
        TrackSelectorRow(list, current, onSelect)
        if (fixes.isEmpty()) {
            EmptyStateCard(
                title = "Noch keine Strecke gespeichert",
                description = "Starte im Tab „Aufnahme“ eine GPS-Aufzeichnung. Deine Strecke erscheint hier sofort als Vorschau."
            )
            return
        }
        GelaendeCard(
            title = formatDate(fixes.first().time),
            subtitle = "${formatDistance(distance)} · ${formatDuration(durationSec)} · ${fixes.size} Punkte"
        ) {
            RouteCanvas(fixes)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Start: ${formatTime(fixes.first().time)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "Ziel: ${formatTime(fixes.last().time)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
        }
    }

    @Composable
    private fun StatsTab(
        list: List<String>,
        current: String?,
        onSelect: (String) -> Unit,
        fixes: List<Fix>,
        distance: Double,
        durationSec: Long,
        linked: Boolean,
        statsYear: Int,
        onStatsYearChange: (Int) -> Unit,
        webStats: WebStatsSummary?,
        webStatsLoading: Boolean,
        webStatsError: String?,
        onRetryWebStats: () -> Unit
    ) {
        var showWeb by rememberSaveable { mutableStateOf(false) }
        if (linked) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = !showWeb,
                    onClick = { showWeb = false },
                    label = { Text("Lokal") }
                )
                FilterChip(
                    modifier = Modifier.weight(1f),
                    selected = showWeb,
                    onClick = { showWeb = true },
                    label = { Text("Webkonto") }
                )
            }
        }
        if (linked && showWeb) {
            val years = listOf(0) + (webStats?.years.orEmpty())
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
                GelaendeCard(title = "Abruf fehlgeschlagen", subtitle = webStatsError) {
                    Button(onClick = onRetryWebStats) { Text("Erneut laden") }
                }
                return
            }
            val ws = webStats
            if (ws == null) {
                EmptyStateCard(
                    title = "Webkonto-Statistik",
                    description = "Tippe auf „Erneut laden“, um deine Statistik vom Webkonto abzurufen."
                )
                Button(modifier = Modifier.fillMaxWidth(), onClick = onRetryWebStats) { Text("Jetzt laden") }
                return
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Strecke", formatDistance(ws.metres.toDouble()))
                KpiTile(Modifier.weight(1f), "Aktive Tage", ws.activeDays.toString())
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Aufstieg", "${ws.climb} m")
                KpiTile(Modifier.weight(1f), "Strecken", ws.tracks.toString())
            }
            GelaendeCard(
                title = if (ws.year == 0) "Webkonto · Gesamt" else "Webkonto · ${ws.year}",
                subtitle = "Synchronisiert von $ORIGIN"
            ) {
                DetailRow("GPS-Punkte", ws.points.toString())
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                DetailRow("Dauer unterwegs", formatDuration(ws.seconds))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                DetailRow("Fotos", ws.photos.toString())
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                DetailRow("Längste Serie", "${ws.streak} Tage")
            }
            return
        }

        TrackSelectorRow(list, current, onSelect)
        if (fixes.isEmpty()) {
            EmptyStateCard(
                title = "Noch keine Statistik",
                description = "Sobald du eine Strecke aufgezeichnet hast, siehst du hier Distanz, Dauer, Tempo und GPS-Qualität."
            )
            return
        }
        val avgKmh = if (durationSec > 0L) (distance / durationSec) * 3.6 else 0.0
        val avgAcc = remember(fixes) { fixes.map { it.accuracy }.average() }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Strecke", formatDistance(distance))
            KpiTile(Modifier.weight(1f), "Dauer", formatDuration(durationSec))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Ø Tempo", String.format(Locale.GERMANY, "%.1f km/h", avgKmh))
            KpiTile(Modifier.weight(1f), "Ø Genauigkeit", "±${avgAcc.toInt()} m")
        }
        GelaendeCard(title = "Streckendetails", subtitle = "Lokale Übersicht (${list.size} gespeicherte Strecken)") {
            DetailRow("Aufgezeichnet am", formatDate(fixes.first().time))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            DetailRow("Zeitraum", "${formatTime(fixes.first().time)} – ${formatTime(fixes.last().time)}")
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            DetailRow("GPS-Punkte", fixes.size.toString())
        }
    }

    @Composable
    private fun DetailRow(label: String, value: String) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
    }

    @Composable
    private fun AccountTab(
        id: String?,
        owner: String,
        fixes: List<Fix>,
        active: Boolean,
        linked: Boolean,
        zones: List<PrivacyZone>,
        wlanOnly: Boolean,
        liveSend: Boolean,
        onLinkedChange: (Boolean) -> Unit,
        onZonesUpdated: (List<PrivacyZone>) -> Unit,
        onWlanOnlyChange: (Boolean) -> Unit,
        onLiveSendChange: (Boolean) -> Unit,
        themeMode: ThemeMode,
        onThemeChange: (ThemeMode) -> Unit,
        onCleared: () -> Unit,
        onOpenUrl: (String) -> Unit
    ) {
        val scope = rememberCoroutineScope()
        var input by rememberSaveable { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var uploadProgress by remember { mutableFloatStateOf(0f) }
        var status by remember { mutableStateOf("") }
        var isError by remember { mutableStateOf(false) }
        var askUpload by remember { mutableStateOf(false) }
        var askDisconnect by remember { mutableStateOf(false) }
        var askDelete by remember { mutableStateOf(false) }

        fun runTask(block: suspend () -> String) {
            busy = true
            uploadProgress = 0f
            isError = false
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) { block() }
                } catch (error: WebError) {
                    isError = true
                    formatApiError(error.status)
                } catch (_: Exception) {
                    isError = true
                    "Verbindung zu lh2gpx.devroeber.de fehlgeschlagen."
                }
                busy = false
                uploadProgress = 0f
            }
        }

        // Webkonto-Kopplung & Upload
        GelaendeCard(
            title = if (linked) "Webkonto gekoppelt" else "Webkonto verbinden",
            subtitle = if (linked) "Deine Strecken können verschlüsselt an $ORIGIN gesendet werden."
            else "Erstelle unter $ORIGIN → Mehr → Geräte verwalten einen 20-stelligen Kopplungscode."
        ) {
            if (!linked) {
                val valid = pairingCode(input) != null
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
                            Web(applicationContext).pair(input)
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
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    onClick = {
                        runTask {
                            val w = Web(applicationContext)
                            if (w.wlanOnly() && !w.isWifiConnected()) {
                                throw IllegalStateException("Sync nur im WLAN aktiviert.")
                            }
                            val syncedZones = w.syncZones()
                            withContext(Dispatchers.Main) { onZonesUpdated(syncedZones) }
                            "Abgleich erfolgreich · ${syncedZones.size} Privatzonen synchronisiert."
                        }
                    }
                ) {
                    Text("Privatzonen & Webkonto synchronisieren (${zones.size})")
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live-Standort senden", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text("Sendet Position, Genauigkeit & Akku während der Aufnahme.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = liveSend, onCheckedChange = onLiveSendChange)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Sync & Live nur im WLAN", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text("Kein Datenabgleich über Mobilfunk.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = wlanOnly, onCheckedChange = onWlanOnlyChange)
                }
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

            if (busy) {
                if (uploadProgress > 0f) {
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
        }

        // Darstellung (Theme-Umschalter wie Web & iOS)
        GelaendeCard(title = "Darstellung", subtitle = "Design-System „Gelände“") {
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

        // Webkonto & Rechtliches
        GelaendeCard(title = "Konto, Passkeys & Datenschutz", subtitle = "Verwaltung im Browser") {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onOpenUrl("$ORIGIN/account.html") }
            ) {
                Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Webkonto & Passkeys öffnen")
            }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onOpenUrl("$ORIGIN/datenschutz.html") }
            ) {
                Text("Datenschutzerklärung lesen")
            }
        }

        // Lokaler GPX-Export & Löschen
        if (id != null && fixes.isNotEmpty()) {
            GelaendeCard(
                title = "GPX-Export",
                subtitle = if (zones.isEmpty()) "Exportiert die ausgewählte Strecke als GPX 1.1."
                else "Privatzonen-Schutz aktiv (${zones.size} Zonen werden ausgeblendet)."
            ) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy && !active,
                    onClick = {
                        val ok = GpxExport.shareGpx(this@MainActivity, id, fixes, zones)
                        if (!ok) {
                            isError = true
                            status = "Alle Punkte liegen innerhalb deiner Privatzonen – nichts zu exportieren."
                        }
                    }
                ) {
                    Text("Aktuelle Strecke als GPX teilen")
                }
            }
        }
        if (id != null && !active) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                onClick = { askDelete = true }
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Aktuelle Strecke lokal löschen")
            }
        }

        if (askDelete && id != null) {
            AlertDialog(
                onDismissRequest = { askDelete = false },
                title = { Text("Strecke lokal löschen?") },
                text = { Text("Die gewählte Strecke wird nur von diesem Gerät gelöscht. Bereits hochgeladene Daten im Webkonto bleiben erhalten.") },
                confirmButton = {
                    TextButton(onClick = {
                        askDelete = false
                        runTask {
                            Tracks(applicationContext, owner).use { it.delete(id) }
                            withContext(Dispatchers.Main) { onCleared() }
                            Recorder.version.value++
                            "Strecke lokal gelöscht."
                        }
                    }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Abbrechen") } }
            )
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
                            Web(applicationContext).forget()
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
                            val stored = Web(applicationContext).upload(id, fixes, owner) { batch, total ->
                                uploadProgress = batch.toFloat() / total.coerceAtLeast(1).toFloat()
                            }
                            "$stored GPS-Punkte erfolgreich im Webkonto gespeichert."
                        }
                    }) { Text("Hochladen") }
                },
                dismissButton = { TextButton(onClick = { askUpload = false }) { Text("Abbrechen") } }
            )
        }
    }

    @Composable
    private fun GelaendeCard(
        title: String,
        subtitle: String? = null,
        content: @Composable () -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (!subtitle.isNullOrBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                content()
            }
        }
    }

    @Composable
    private fun KpiTile(modifier: Modifier, label: String, value: String) {
        Card(
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }

    @Composable
    private fun EmptyStateCard(title: String, description: String) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable
    private fun RouteCanvas(fixes: List<Fix>) {
        val lineColor = MaterialTheme.colorScheme.primary
        val endColor = MaterialTheme.colorScheme.tertiary
        val gridColor = MaterialTheme.colorScheme.outline
        val bgColor = MaterialTheme.colorScheme.surfaceVariant
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .semantics { contentDescription = "Streckenvorschau mit ${fixes.size} GPS-Punkten" }
        ) {
            val step = 36.dp.toPx()
            var gx = step
            while (gx < size.width) {
                drawLine(gridColor.copy(alpha = 0.45f), Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1.dp.toPx())
                gx += step
            }
            var gy = step
            while (gy < size.height) {
                drawLine(gridColor.copy(alpha = 0.45f), Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
                gy += step
            }

            if (fixes.size < 2) {
                if (fixes.size == 1) {
                    drawCircle(lineColor, radius = 6.dp.toPx(), center = Offset(size.width / 2f, size.height / 2f))
                }
                return@Canvas
            }

            val pad = 24.dp.toPx()
            val midLat = fixes.map { it.lat }.average()
            val cosLat = cos(Math.toRadians(midLat)).coerceAtLeast(0.1)
            val xs = fixes.map { it.lon * cosLat }
            val ys = fixes.map { it.lat }
            val minX = xs.min()
            val maxX = xs.max()
            val minY = ys.min()
            val maxY = ys.max()
            val spanX = max(1e-6, maxX - minX)
            val spanY = max(1e-6, maxY - minY)
            val availW = (size.width - pad * 2f).coerceAtLeast(1f)
            val availH = (size.height - pad * 2f).coerceAtLeast(1f)
            val scale = min(availW / spanX, availH / spanY)
            val offsetX = pad + ((availW - spanX * scale) / 2.0).toFloat()
            val offsetY = pad + ((availH - spanY * scale) / 2.0).toFloat()

            val points = fixes.indices.map { i ->
                Offset(
                    x = offsetX + ((xs[i] - minX) * scale).toFloat(),
                    y = offsetY + ((maxY - ys[i]) * scale).toFloat()
                )
            }
            val path = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
            }
            drawPath(
                path = path,
                color = lineColor,
                style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawCircle(Color.White, radius = 7.dp.toPx(), center = points.first())
            drawCircle(lineColor, radius = 5.dp.toPx(), center = points.first())
            drawCircle(Color.White, radius = 7.dp.toPx(), center = points.last())
            drawCircle(endColor, radius = 5.dp.toPx(), center = points.last())
        }
    }

    private fun formatDate(ms: Long): String =
        DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMANY)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(ms))

    private fun formatTime(ms: Long): String =
        DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(ms))
}
