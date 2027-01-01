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
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import android.os.BatteryManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.delay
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

private class AccountState(val linked: Boolean, val snapshot: SyncSnapshot, val wlanOnly: Boolean, val liveSend: Boolean, val autoUpload: Boolean?)
private class LocalState(val owner: String, val tracks: List<TrackInfo>, val id: String?, val fixes: List<Fix>)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readStart(intent)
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

    private val openNotice = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private val openFile = kotlinx.coroutines.flow.MutableStateFlow<Uri?>(null)
    private val startNow = kotlinx.coroutines.flow.MutableStateFlow(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readStart(intent)
    }

    /** Only the tile of the app can reach this name, see the manifest. */
    private fun readStart(intent: Intent?) {
        if (intent?.component?.className == "$packageName.StartNow") {
            intent.component = null
            startNow.value = true
        }
        if (intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND) {
            val file = intent.data ?: androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            intent.action = null; intent.data = null; intent.removeExtra(Intent.EXTRA_STREAM)
            // Only files handed over by another app, never a path into our own storage.
            if (file?.scheme == "content" && file.authority != "$packageName.fileprovider") openFile.value = file
        }
        intent?.getStringExtra("notice")?.let { intent.removeExtra("notice"); openNotice.value = it }
    }

    /** Reads a track file and stores its tracks on this phone. Not for the main thread. */
    private fun importFile(uri: Uri): String {
        val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Import"
        val result = checkNotNull(contentResolver.openInputStream(uri)) { "Datei nicht lesbar." }.use {
            try { TrackImport.parse(it, name) }
            catch (e: IllegalStateException) { throw e }
            catch (_: Exception) { error("Die Datei ist beschädigt oder unvollständig.") }
        }
        check(result.tracks.isNotEmpty()) {
            if (result.undated > 0) "Die Punkte in dieser Datei haben keine Uhrzeit und lassen sich nicht einordnen."
            else "In der Datei wurden keine GPS-Punkte gefunden."
        }
        val db = Tracks.get(applicationContext, Web.workspace(applicationContext))
        result.tracks.forEach { db.import(it.name, it.fixes) }
        Recorder.version.value++
        Widgets.refresh(applicationContext)
        if (runCatching { Web(applicationContext).autoUpload() }.getOrDefault(false)) Background.syncSoon(applicationContext)
        return "${result.tracks.size} Strecken mit ${result.tracks.sumOf { it.fixes.size }} Punkten importiert." +
            if (result.undated > 0) " ${result.undated} Punkte ohne Uhrzeit ausgelassen." else ""
    }

    override fun onStart() {
        super.onStart()
        // The app is visible: Android allows a recording it interrupted to go on.
        Recorder.resume(this, visible = true)
        Widgets.refresh(this)
        kotlin.concurrent.thread { Background.schedule(applicationContext); Background.noticesRegular(applicationContext); Background.noticesSoon(applicationContext); AutoStart.apply(applicationContext) }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    @Composable
    private fun TrackerScreen(themeMode: ThemeMode, onThemeChange: (ThemeMode) -> Unit) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val prefs = remember { getSharedPreferences("ui_prefs", MODE_PRIVATE) }
        var mode by rememberSaveable { mutableIntStateOf(prefs.getInt("profile", 1).coerceIn(0, Profile.entries.lastIndex)) }
        var ownSeconds by rememberSaveable { mutableIntStateOf(prefs.getInt("own_seconds", 10)) }
        var selection by rememberSaveable { mutableStateOf<String?>(null) }
        val active by Recorder.active.collectAsState()
        val message by Recorder.message.collectAsState()
        val liveStatus by Recorder.liveStatus.collectAsState()
        val paused by Recorder.paused.collectAsState()
        val scope = rememberCoroutineScope()
        var shownDay by rememberSaveable { mutableStateOf<String?>(null) }
        val incoming by openFile.collectAsState()
        var importText by remember { mutableStateOf<String?>(null) }
        incoming?.let { uri ->
            AlertDialog(
                onDismissRequest = { openFile.value = null },
                title = { Text("Datei importieren?") },
                text = { Text("Die Strecken werden auf diesem Gerät gespeichert und erscheinen unter „Karte“.") },
                confirmButton = { Button(onClick = {
                    openFile.value = null
                    importText = "Datei wird gelesen …"
                    scope.launch {
                        importText = withContext(Dispatchers.IO) { runCatching { importFile(uri) }.getOrElse { it.message ?: "Die Datei konnte nicht gelesen werden." } }
                        shownDay = null; tab = 1
                    }
                }) { Text("Importieren") } },
                dismissButton = { TextButton(onClick = { openFile.value = null }) { Text("Abbrechen") } }
            )
        }
        importText?.let { AlertDialog(onDismissRequest = { importText = null }, title = { Text("Import") }, text = { Text(it) },
            confirmButton = { TextButton(onClick = { importText = null }) { Text("Schließen") } }) }
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val profile = Profile.entries[mode]
            Recorder.start(this@MainActivity, profile, if (profile == Profile.INDIVIDUAL) ownSeconds else profile.seconds)
        }

        fun begin() = permissions.launch(buildList {
            add(ACCESS_COARSE_LOCATION)
            add(ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(POST_NOTIFICATIONS)
        }.toTypedArray())
        LaunchedEffect(Unit) {
            startNow.collect { if (it) { startNow.value = false; tab = 0; selection = null; if (!Recorder.active.value) begin() } }
        }

        var list by remember { mutableStateOf(emptyList<TrackInfo>()) }
        var fixes by remember { mutableStateOf(emptyList<Fix>()) }
        var current by remember { mutableStateOf<String?>(null) }
        var owner by remember { mutableStateOf("") }
        var linked by remember { mutableStateOf(false) }
        var zones by remember { mutableStateOf(emptyList<PrivacyZone>()) }
        var photos by remember { mutableStateOf(emptyList<WebPhoto>()) }
        var webTracks by remember { mutableStateOf(emptyList<WebTrack>()) }
        var autoUpload by remember { mutableStateOf<Boolean?>(null) }
        var selectedWebTrack by rememberSaveable { mutableStateOf<String?>(null) }
        var webTrackFixes by remember { mutableStateOf(emptyList<Fix>()) }
        var webTrackLoading by remember { mutableStateOf(false) }
        var webTrackError by remember { mutableStateOf<String?>(null) }
        var webRequest by remember { mutableIntStateOf(0) }
        var wlanOnly by remember { mutableStateOf(false) }
        var liveSend by remember { mutableStateOf(false) }
        var statsYear by rememberSaveable { mutableIntStateOf(0) }
        var webStats by remember { mutableStateOf<YearStats?>(null) }
        var statYears by remember { mutableStateOf(emptyList<Int>()) }
        var webStatsLoading by remember { mutableStateOf(false) }
        var webStatsError by remember { mutableStateOf<String?>(null) }
        var singleSendStatus by remember { mutableStateOf("") }

        fun loadWebTrack(trackId: String) {
            selectedWebTrack = trackId
            webTrackLoading = true
            webTrackFixes = emptyList()
            webTrackError = null
            val epoch = ++webRequest
            val owner = Web(applicationContext).workspace()
            scope.launch {
                val result = runCatching {
                    withContext(Dispatchers.IO) { Web(applicationContext).fetchTrackPoints(trackId) }
                }
                if (epoch == webRequest && Web(applicationContext).workspace() == owner) {
                    webTrackFixes = result.getOrDefault(emptyList())
                    webTrackError = if (result.isFailure) "Strecke nicht vollständig geladen. Bitte erneut versuchen." else null
                    webTrackLoading = false
                }
            }
        }

        fun loadWebStats(year: Int) {
            if (!linked) return
            webStatsLoading = true
            webStatsError = null
            scope.launch {
                val web = Web(applicationContext)
                val saved = withContext(Dispatchers.IO) { runCatching { web.savedStats(year) to web.savedStats(0) }.getOrNull() }
                if (statsYear != year) return@launch
                webStats = saved?.first
                saved?.second?.let { all -> statYears = all.years.mapNotNull { it.first.toIntOrNull() }.reversed() }
                try {
                    val data = withContext(Dispatchers.IO) {
                        check(!web.wlanOnly() || web.isWifiConnected()) { "Nur im WLAN aktiviert." }
                        web.fetchStats(year)
                    }
                    if (statsYear == year) webStats = data
                    if (year == 0) statYears = data.years.mapNotNull { it.first.toIntOrNull() }.reversed()
                } catch (e: WebError) {
                    if (statsYear == year) webStatsError = formatApiError(e.status)
                } catch (e: IllegalStateException) {
                    if (statsYear == year) webStatsError = e.message
                } catch (_: Exception) {
                    if (statsYear == year) webStatsError = "Keine Verbindung zum Webkonto."
                }
                if (statsYear == year) webStatsLoading = false
            }
        }

        // Account data: only when something other than a new point has changed.
        var accountRevision by remember { mutableIntStateOf(0) }
        LaunchedEffect(tab, active, accountRevision) {
            val state = withContext(Dispatchers.IO) {
                runCatching {
                    val web = Web(applicationContext)
                    val snap = web.savedSnapshot()
                    AccountState(web.linked(), snap, web.wlanOnly(), web.liveSendEnabled(), web.autoUploadChoice())
                }.getOrNull()
            } ?: return@LaunchedEffect
            linked = state.linked
            zones = state.snapshot.zones
            photos = state.snapshot.photos
            Units.miles.value = state.snapshot.miles
            webTracks = state.snapshot.webTracks
            wlanOnly = state.wlanOnly
            liveSend = state.liveSend
            autoUpload = state.autoUpload
        }

        // Recordings: only new points are read. The whole track per point made long recordings stall.
        val shown = if (tab == 0) null else selection
        LaunchedEffect(shown, tab == 0, accountRevision) {
            Recorder.version.collect {
                val before = fixes
                val known = current
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val namespace = Web.workspace(applicationContext)
                        val db = Tracks.get(applicationContext, namespace)
                        if (Session.load(applicationContext) == null) db.finishAll(null)
                        val all = db.infos()
                        val id = all.firstOrNull { it.id == shown }?.id ?: all.firstOrNull()?.id
                        val keep = id != null && id == known && namespace == owner && before.isNotEmpty() &&
                            all.first { it.id == id }.points >= before.size
                        val points = when {
                            id == null -> emptyList()
                            keep -> db.read(id, before.last().time).let { if (it.isEmpty()) before else before + it }
                            else -> db.read(id)
                        }
                        LocalState(namespace, all, id, points)
                    }.getOrNull()
                } ?: return@collect
                owner = result.owner
                list = result.tracks
                current = result.id
                fixes = result.fixes
            }
        }

        var notices by remember { mutableStateOf(emptyList<Notice>()) }
        LaunchedEffect(accountRevision) {
            Notices.version.collect { notices = withContext(Dispatchers.IO) { runCatching { Notices.shown(applicationContext) }.getOrDefault(emptyList()) } }
        }
        fun open(notice: Notice) {
            scope.launch(Dispatchers.IO) { Notices.mark(applicationContext, listOf(notice.key)) }
            val target = notice.link.orEmpty().substringAfter('=')
            when (notice.link.orEmpty().substringBefore('=')) {
                "day" -> {
                    shownDay = target
                    tab = 1
                }
                "month" -> tab = 2
                "track" -> { list.firstOrNull { it.id == target }?.let { selection = it.id }; tab = 2 }
                else -> tab = 3
            }
        }
        val wanted by openNotice.collectAsState()
        LaunchedEffect(wanted, notices, list, webTracks) {
            notices.firstOrNull { it.key == wanted }?.let { open(it); if (list.isNotEmpty() || webTracks.isNotEmpty()) openNotice.value = null }
        }

        LaunchedEffect(tab, linked, statsYear) {
            if (tab == 2 && linked) loadWebStats(statsYear)
        }

        val currentInfo = list.firstOrNull { it.id == current }
        val distance = currentInfo?.metres ?: 0.0
        val durationSec = currentInfo?.seconds ?: 0L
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
                        label = if (paused) "Pause" else if (active) "Aktiv" else if (linked) "Webkonto" else "Lokal",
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

                val fresh = notices.filter { !it.read }
                if (tab == 0 && fresh.isNotEmpty()) GelaendeCard(title = if (fresh.size == 1) "Neue Mitteilung" else "${fresh.size} neue Mitteilungen") {
                    NoticeList(fresh.take(3), ::open) { n -> scope.launch(Dispatchers.IO) { Notices.mark(applicationContext, listOf(n.key), dismissed = true) } }
                }

                when (tab) {
                    0 -> RecordingTab(
                        active = active,
                        linked = linked,
                        message = message,
                        paused = paused,
                        singleSendStatus = singleSendStatus,
                        mode = mode,
                        onModeChange = { mode = it; prefs.edit().putInt("profile", it).apply() },
                        distance = distance,
                        durationSec = durationSec,
                        fixes = fixes,
                        ownSeconds = ownSeconds,
                        onOwnSecondsChange = { ownSeconds = it; prefs.edit().putInt("own_seconds", it).apply() },
                        liveSend = liveSend,
                        autoUpload = autoUpload,
                        onAutoUploadChange = { v ->
                            autoUpload = v
                            Web(applicationContext).setAutoUpload(v)
                            if (v) Background.syncSoon(applicationContext)
                        },
                        onSendSingle = {
                            singleSendStatus = "Ermittle aktuelle Position …"
                            scope.launch {
                                singleSendStatus = try {
                                    val fix = currentFix(applicationContext)
                                    if (fix == null) "Keine genaue Position gefunden. Bitte im Freien erneut versuchen."
                                    else {
                                        withContext(Dispatchers.IO) { Web(applicationContext).sendLive("single", listOf(fix)) }
                                        "Standort von ${formatClock(fix.time)} im Webkonto gespeichert (±${fix.accuracy.toInt()} m)."
                                    }
                                } catch (e: WebError) {
                                    formatApiError(e.status)
                                } catch (_: Exception) {
                                    "Standort konnte nicht gesendet werden."
                                }
                            }
                        },
                        onToggle = {
                            if (active) {
                                Recorder.stop(this@MainActivity)
                            } else {
                                selection = null
                                begin()
                            }
                        }
                    )

                    1 -> MapTab(
                        list = list,
                        current = current,
                        onSelect = { selection = it },
                        day = shownDay,
                        revision = accountRevision,
                        onDayClosed = { shownDay = null },
                        owner = owner,
                        active = active,
                        fixes = fixes,
                        linked = linked,
                        zones = zones,
                        photos = photos,
                        webTracks = webTracks,
                        selectedWebTrack = selectedWebTrack,
                        webTrackFixes = webTrackFixes,
                        webTrackLoading = webTrackLoading,
                        webTrackError = webTrackError,
                        onSelectWebTrack = ::loadWebTrack,
                        onChanged = { selection = null; selectedWebTrack = null; webTrackFixes = emptyList(); accountRevision++ },
                        onRenamed = { accountRevision++ },
                        darkTheme = when (themeMode) {
                            ThemeMode.DARK -> true
                            ThemeMode.LIGHT -> false
                            ThemeMode.SYSTEM -> isSystemInDarkTheme()
                        }
                    )

                    2 -> StatsTab(
                        list = list,
                        current = current,
                        onSelect = { selection = it },
                        fixes = fixes,
                        distance = distance,
                        durationSec = durationSec,
                        linked = linked,
                        revision = accountRevision,
                        onDay = { shownDay = it.toString(); tab = 1 },
                        statsYear = statsYear,
                        onStatsYearChange = { statsYear = it },
                        statYears = statYears,
                        webStats = webStats,
                        webStatsLoading = webStatsLoading,
                        webStatsError = webStatsError,
                        onRetryWebStats = { loadWebStats(statsYear) }
                    )

                    3 -> { if (notices.isNotEmpty()) GelaendeCard(title = "Mitteilungen", subtitle = if (linked) "Gelesen oder entfernt gilt auch auf der Website und deinen anderen Geräten." else null) {
                        NoticeList(notices, ::open) { n -> scope.launch(Dispatchers.IO) { Notices.mark(applicationContext, listOf(n.key), dismissed = true) } }
                    }
                    GelaendeCard(title = "Automatik") { AutomaticSwitches() }
                    GelaendeCard(title = "Rückblick", subtitle = if (linked) "Gilt für dein ganzes Webkonto." else null) { NoticeSwitches(linked, accountRevision) }
                    AccountTab(
                        id = current,
                        tracks = list,
                        owner = owner,
                        fixes = fixes,
                        active = active,
                        linked = linked,
                        zones = zones,
                        photos = photos,
                        wlanOnly = wlanOnly,
                        liveSend = liveSend,
                        autoUpload = autoUpload == true,
                        waiting = list.count { it.pendingUpload },
                        onAutoUploadChange = { v ->
                            autoUpload = v
                            Web(applicationContext).setAutoUpload(v)
                            if (v) Background.syncSoon(applicationContext)
                        },
                        onLinkedChange = {
                            webRequest++
                            webTrackFixes = emptyList()
                            selectedWebTrack = null
                            webTrackLoading = false
                            webTrackError = null
                            webStats = null
                            linked = it
                            accountRevision++
                            Background.schedule(applicationContext)
                        },
                        onSnapshotUpdated = { snap ->
                            webRequest++
                            webTrackFixes = emptyList()
                            selectedWebTrack = null
                            webTrackLoading = false
                            webTrackError = null
                            zones = snap.zones
                            photos = snap.photos
                            webTracks = snap.webTracks
                            accountRevision++
                        },
                        onZonesUpdated = { zones = it },
                        onPhotosUpdated = { photos = it },
                        onWlanOnlyChange = { v ->
                            wlanOnly = v
                            Web(applicationContext).setWlanOnly(v)
                            Background.schedule(applicationContext)
                        },
                        onLiveSendChange = { v ->
                            liveSend = v
                            Web(applicationContext).setLiveSendEnabled(v)
                            // Without a recording nobody else withdraws the waiting points.
                            if (active) Recorder.liveChanged(this@MainActivity)
                            else if (!v) scope.launch(Dispatchers.IO) { runCatching { Tracks.get(applicationContext, owner).liveOff() } }
                        },
                        themeMode = themeMode,
                        onThemeChange = onThemeChange,
                        onCleared = { selection = null },
                        onOpenUrl = ::openExternalUrl
                    ) }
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
        linked: Boolean,
        message: String,
        paused: Boolean,
        singleSendStatus: String,
        mode: Int,
        onModeChange: (Int) -> Unit,
        distance: Double,
        durationSec: Long,
        fixes: List<Fix>,
        ownSeconds: Int,
        onOwnSecondsChange: (Int) -> Unit,
        liveSend: Boolean,
        autoUpload: Boolean?,
        onAutoUploadChange: (Boolean) -> Unit,
        onSendSingle: () -> Unit,
        onToggle: () -> Unit
    ) {
        var askSingleSend by remember { mutableStateOf(false) }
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
                    if (paused) "AUFNAHME PAUSIERT" else if (active) "AUFNAHME AKTIV" else "BEREIT FÜR DEINE STRECKE",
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
            Icon(if (active) Icons.Filled.Stop else Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                if (active) "Aufnahme stoppen" else "Aufnahme starten",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (active) OutlinedButton(
            modifier = Modifier.fillMaxWidth().height(48.dp), shape = RoundedCornerShape(14.dp),
            onClick = { Recorder.pause(this, !paused) }
        ) { Text(if (paused) "Weiter" else "Pause", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }

        BackgroundCard(active)

        if (linked && autoUpload == null) {
            GelaendeCard(
                title = "Aufnahmen automatisch sichern?",
                subtitle = "Beendete Strecken werden dann von selbst ins Webkonto geladen, auch nach Funklöchern. Später unter „Konto“ änderbar."
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onAutoUploadChange(true) }) { Text("Automatisch sichern") }
                    TextButton(onClick = { onAutoUploadChange(false) }) { Text("Nein, von Hand") }
                }
            }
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
                        label = { Text("${profile.title} · ${if (profile == Profile.INDIVIDUAL) ownSeconds else profile.seconds} s") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    )
                }
            }
            if (Profile.entries[mode] == Profile.INDIVIDUAL) {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 5, 10, 15, 30, 60, 120, 300).forEach { s ->
                        FilterChip(selected = ownSeconds == s, enabled = !active, onClick = { onOwnSecondsChange(s) },
                            label = { Text(if (s < 60) "$s s" else "${s / 60} Min.") })
                    }
                }
            }
            Text(
                "Punkte werden zuerst auf dem Gerät gespeichert. " + when {
                    !linked -> "Es wird nichts übertragen."
                    liveSend -> "Live-Senden ist eingeschaltet."
                    autoUpload == true -> "Nach dem Ende wird die Strecke ins Webkonto geladen."
                    else -> "Ins Webkonto lädst du sie unter „Konto“."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (fixes.isNotEmpty()) {
            val avgAcc = computed(0.0, fixes) { fixes.filter { it.accuracy >= 0 }.map { it.accuracy }.average().takeIf { it.isFinite() } ?: 0.0 }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Letzter Fix", formatClock(fixes.last().time))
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
                    Text("Einzelnen Standort senden")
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
                title = { Text("Einzelnen Standort senden?") },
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

    /** What Android still needs so that a recording runs for hours with the screen off. */
    @Composable
    private fun BackgroundCard(active: Boolean) {
        var check by remember { mutableIntStateOf(0) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { check++ }
        val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { check++ }
        val missing = remember(check, active) {
            val power = getSystemService(android.os.PowerManager::class.java)
            Pair(Recorder.permitted(this) && !Recorder.backgroundPermitted(this),
                power?.isIgnoringBatteryOptimizations(packageName) == false)
        }
        if (!missing.first && !missing.second) return
        GelaendeCard(
            title = "Zuverlässig im Hintergrund",
            subtitle = "Damit lange Aufnahmen auch bei ausgeschaltetem Bildschirm und nach einem Neustart weiterlaufen."
        ) {
            if (missing.second) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                runCatching {
                    settings.launch(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                }.onFailure { openAppSettings() }
            }) { Text("Akku-Optimierung ausnehmen") }
            if (missing.first) OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                if (Build.VERSION.SDK_INT >= 29) launcher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }) { Text("Standort „Immer zulassen“") }
        }
    }

    private fun openAppSettings() {
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    @Composable
    private fun HeroMetric(label: String, value: String) {
        Column {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFD5EDE0))
        }
    }

    @Composable
    private fun TrackSelectorRow(list: List<TrackInfo>, current: String?, onSelect: (String) -> Unit) {
        if (list.isEmpty()) return
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            list.take(100).forEach { info ->
                FilterChip(
                    selected = info.id == current,
                    onClick = { onSelect(info.id) },
                    label = { Text((info.name ?: "${formatDate(info.started)}, ${formatClock(info.started)}") + " · " + formatDistance(info.metres)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                )
            }
        }
    }

    @Composable
    private fun Chips(content: @Composable () -> Unit) = Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }

    @Composable
    private fun MapTab(
        list: List<TrackInfo>,
        current: String?,
        day: String?,
        revision: Int,
        onDayClosed: () -> Unit,
        owner: String,
        active: Boolean,
        onSelect: (String) -> Unit,
        fixes: List<Fix>,
        linked: Boolean,
        zones: List<PrivacyZone>,
        photos: List<WebPhoto>,
        webTracks: List<WebTrack>,
        selectedWebTrack: String?,
        webTrackFixes: List<Fix>,
        webTrackLoading: Boolean,
        webTrackError: String?,
        onSelectWebTrack: (String) -> Unit,
        onChanged: () -> Unit,
        onRenamed: () -> Unit,
        darkTheme: Boolean
    ) {
        // 0 recordings of this phone, 1 one track of the account, 2 all tracks of the account, 3 one day
        var source by rememberSaveable(day) { mutableIntStateOf(if (day != null) 3 else if (selectedWebTrack != null) 1 else 0) }
        val prefs = remember { getSharedPreferences("ui_prefs", MODE_PRIVATE) }
        var tilted by remember { mutableStateOf(prefs.getBoolean("map_3d", false)) }
        var speed by remember { mutableStateOf(prefs.getBoolean("map_speed", false)) }
        var heat by remember { mutableStateOf(prefs.getBoolean("map_heat", false)) }
        var picture by remember { mutableStateOf(false) }
        var hideEnds by remember { mutableStateOf(true) }
        fun keep(name: String, on: Boolean) = prefs.edit().putBoolean(name, on).apply()
        var centerTrigger by remember { mutableIntStateOf(0) }
        var style by remember { mutableStateOf(MapStyle.entries.getOrElse(prefs.getInt("map_style", 0)) { MapStyle.STREETS }) }
        var showPhotos by rememberSaveable { mutableStateOf(true) }
        var showZones by rememberSaveable { mutableStateOf(true) }
        var openPhoto by remember { mutableStateOf<WebPhoto?>(null) }
        var status by remember { mutableStateOf("") }
        var renaming by remember { mutableStateOf<String?>(null) }
        var deleting by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val years = remember(webTracks) { webTracks.map { Instant.ofEpochMilli(it.first).atZone(ZoneId.systemDefault()).year }.distinct() }
        var year by rememberSaveable { mutableIntStateOf(0) }
        var overview by remember { mutableStateOf(emptyList<List<Fix>>()) }
        var overviewLoading by remember { mutableStateOf(false) }
        val place = if (linked || source == 3 && day != null) source else 0

        if (linked || place == 3) Chips {
            if (place == 3) FilterChip(selected = true, onClick = { source = 0; onDayClosed() }, label = { Text("${formatDay(day.orEmpty())} ✕") })
            FilterChip(selected = place == 0, onClick = { source = 0 }, label = { Text("Aufnahmen (${list.size})") })
            if (linked) FilterChip(selected = place == 1, onClick = {
                source = 1
                if (selectedWebTrack == null) webTracks.firstOrNull()?.let { onSelectWebTrack(it.id) }
            }, label = { Text("Webkonto (${webTracks.size})") })
            if (linked) FilterChip(selected = place == 2, onClick = { source = 2 }, label = { Text("Alle Wege") })
        }
        when (place) {
            0 -> TrackSelectorRow(list, current, onSelect)
            1 -> {
                Chips {
                    webTracks.take(200).forEach { track ->
                        FilterChip(selected = track.id == selectedWebTrack, onClick = { onSelectWebTrack(track.id) },
                            label = { Text(track.name ?: "${formatDate(track.first)}, ${formatClock(track.first)}") })
                    }
                }
                webTrackError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            2 -> {
                val chosen = if (year in years) year else 0
                Chips { FilterChip(selected = chosen == 0, onClick = { year = 0 }, label = { Text("Neueste") }); years.forEach { y -> FilterChip(selected = y == chosen, onClick = { year = y }, label = { Text(y.toString()) }) } }
                LaunchedEffect(chosen, webTracks) {
                    overviewLoading = true
                    overview = withContext(Dispatchers.IO) {
                        val zone = ZoneId.systemDefault()
                        fun start(y: Int) = java.time.LocalDate.of(y, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli()
                        runCatching { if (chosen == 0) Web(applicationContext).newest(webTracks.take(60)) else Web(applicationContext).overview(start(chosen), start(chosen + 1)) }.getOrDefault(emptyList())
                    }
                    overviewLoading = false
                }
            }
            3 -> LaunchedEffect(day, revision) {
                overview = withContext(Dispatchers.IO) { runCatching { DayBook.lines(applicationContext, java.time.LocalDate.parse(day)) }.getOrDefault(emptyList()) }
            }
        }
        if (place == 1 && webTrackLoading || place == 2 && overviewLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        val shownFixes = when (place) { 0 -> fixes; 1 -> webTrackFixes; else -> emptyList() }
        Box(
            modifier = Modifier.fillMaxWidth().height((resources.configuration.screenHeightDp * 0.5f).coerceAtLeast(300f).dp)
                .clip(RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
        ) {
            TrackMap(
                trackKey = when (place) { 0 -> current; 1 -> "web:$selectedWebTrack"; 3 -> "day:$day"; else -> "all:${overview.firstOrNull()?.firstOrNull()?.time}" },
                content = MapContent(
                    fixes = shownFixes,
                    others = if (place >= 2) overview else emptyList(),
                    zones = if (showZones) zones else emptyList(),
                    photos = if (showPhotos) photos else emptyList(),
                    speed = speed, heat = heat && place == 2
                ),
                style = style,
                darkTheme = darkTheme,
                tilted = tilted,
                follow = active && place == 0 && current == list.firstOrNull()?.id,
                centerTrigger = centerTrigger,
                onPhoto = { openPhoto = it },
                modifier = Modifier.fillMaxSize()
            )
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
            ) {
                TextButton(onClick = { centerTrigger++ }) {
                    Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ganz zeigen", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Chips {
            FilterChip(selected = tilted, onClick = { tilted = !tilted; keep("map_3d", tilted) }, label = { Text("3D") })
            if (place == 2) FilterChip(selected = heat, onClick = { heat = !heat; keep("map_heat", heat) }, label = { Text("Heatmap") })
            if (place < 2) FilterChip(selected = speed, onClick = { speed = !speed; keep("map_speed", speed) }, label = { Text("Tempo") })
            MapStyle.entries.forEach { m -> FilterChip(selected = style == m, onClick = { style = m; prefs.edit().putInt("map_style", m.ordinal).apply() }, label = { Text(m.title) }) }
            if (linked) {
                FilterChip(selected = showPhotos, onClick = { showPhotos = !showPhotos }, label = { Text("Fotos") })
                FilterChip(selected = showZones, onClick = { showZones = !showZones }, label = { Text("Privatzonen") })
            }
        }

        openPhoto?.let { photo -> PhotoDialog(photo, onDelete = null, onClose = { openPhoto = null }) }
        if (speed && place < 2 && shownFixes.size > 2) SpeedLegend()
        if (place == 3) {
            val sum = computed(0.0, overview) { overview.sumOf { Summary.of(it).metres } }
            val time = computed(0L, overview) { overview.sumOf { it.last().time - it.first().time } / 1000 }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Distanz", formatDistance(sum))
                KpiTile(Modifier.weight(1f), "Unterwegs", formatDuration(time))
            }
        }
        if (place >= 2) return
        if (shownFixes.isEmpty()) {
            EmptyStateCard(
                title = if (place == 1) "Keine Strecke ausgewählt" else "Noch keine Aufnahme",
                description = if (place == 1) "Tippe oben auf eine Strecke oder gleiche im Tab „Konto“ ab."
                else "Starte im Tab „Aufnahme“ oder importiere eine Datei im Tab „Konto“."
            )
            return
        }

        val info = if (place == 0) list.firstOrNull { it.id == current } else null
        val summary = computed(0.0 to 0.0, shownFixes, info) { info?.let { it.metres to it.climb } ?: Summary.of(shownFixes).let { it.metres to it.climb } }
        val seconds = info?.seconds ?: ((shownFixes.last().time - shownFixes.first().time) / 1000L)
        val moving = computed(0L, shownFixes) { movingSeconds(shownFixes) }
        val webName = if (place == 1) webTracks.firstOrNull { it.id == selectedWebTrack }?.name else null
        val title = info?.name ?: webName ?: formatDate(shownFixes.first().time)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Distanz", formatDistance(summary.first))
            KpiTile(Modifier.weight(1f), "Dauer", formatDuration(seconds))
        }
        GelaendeCard(
            title = title,
            subtitle = "${formatDate(shownFixes.first().time)}, ${formatClock(shownFixes.first().time)} bis ${formatClock(shownFixes.last().time)} · ${shownFixes.size} Punkte"
        ) {
            DetailRow("Aufstieg", formatHeight(summary.second))
            DetailRow("In Bewegung", formatDuration(moving))
            if (moving > 0) DetailRow("Ø Tempo in Bewegung", formatSpeed(summary.first / moving))
            HeightProfile(shownFixes)
            SpeedProfile(shownFixes)
        }
        SplitCard(shownFixes)
        val along = remember(photos, shownFixes) {
            val range = shownFixes.first().time - 60_000..shownFixes.last().time + 60_000
            photos.filter { (TrackImport.time(it.taken) ?: 0L) in range }
        }
        if (along.isNotEmpty()) GelaendeCard(title = "Fotos entlang der Strecke (${along.size})") { PhotoStrip(along) { openPhoto = it } }

        GelaendeCard(title = "Strecke teilen", subtitle = if (zones.isEmpty()) null else "Punkte in deinen Privatzonen werden weggelassen.") {
            Chips {
                ExportFormat.entries.forEach { format ->
                    OutlinedButton(onClick = {
                        val track = ExportTrack(if (place == 0) current.orEmpty() else selectedWebTrack.orEmpty(), title, shownFixes)
                        scope.launch { status = share(listOf(track), zones, format) }
                    }) { Text(format.title) }
                }
            }
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { picture = true }) { Text("Bild teilen") }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
            if (!active || place == 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { renaming = (info?.name ?: webName).orEmpty() }) { Text("Umbenennen") }
                TextButton(onClick = { deleting = true }) { Text(if (place == 0) "Vom Gerät löschen" else "Aus Webkonto löschen", color = MaterialTheme.colorScheme.error) }
            }
        }
        if (picture) AlertDialog(
            onDismissRequest = { picture = false },
            title = { Text("Bild teilen") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Karte und Werte als Bild, 1080 × 1350." + if (zones.isEmpty()) "" else " Privatzonen fehlen darauf.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Start und Ziel ausblenden (je 200 m)", Modifier.weight(1f))
                    Switch(checked = hideEnds, onCheckedChange = { hideEnds = it })
                }
            } },
            confirmButton = { Button(onClick = {
                picture = false
                status = "Bild wird erstellt …"
                scope.launch {
                    status = try {
                        val file = ShareImage.file(applicationContext, shownFixes, zones, hideEnds, title, summary.first, moving, summary.second)
                        if (file == null) "Die Strecke ist zu kurz oder liegt ganz in ausgeblendeten Bereichen."
                        else { ShareImage.share(this@MainActivity, file); "" }
                    } catch (_: Exception) { "Das Bild konnte nicht erstellt werden." }
                }
            }) { Text("Teilen") } },
            dismissButton = { TextButton(onClick = { picture = false }) { Text("Abbrechen") } }
        )
        renaming?.let { name ->
            AlertDialog(
                onDismissRequest = { renaming = null },
                title = { Text("Strecke benennen") },
                text = { OutlinedTextField(name, { renaming = it.take(80) }, singleLine = true, label = { Text("Name") }) },
                confirmButton = { TextButton(onClick = {
                    renaming = null
                    val web = selectedWebTrack
                    scope.launch {
                        status = try {
                            withContext(Dispatchers.IO) {
                                if (info != null) { Tracks.get(applicationContext, owner).rename(info.id, name); Background.syncSoon(applicationContext) }
                                else if (web != null) Web(applicationContext).renameWebTrack(web, name)
                            }
                            Recorder.version.value++
                            if (info == null) onRenamed()
                            ""
                        } catch (e: WebError) { formatApiError(e.status)
                        } catch (_: Exception) { "Umbenennen nicht möglich. Bitte Verbindung prüfen." }
                    }
                }) { Text("Speichern") } },
                dismissButton = { TextButton(onClick = { renaming = null }) { Text("Abbrechen") } }
            )
        }
        if (deleting) AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Strecke löschen?") },
            text = { Text(when {
                place == 1 -> "Die Strecke wird aus dem Webkonto und von allen verbundenen Geräten gelöscht."
                info?.pendingUpload == true -> "Diese Strecke ist noch nicht im Webkonto. Danach ist sie weg."
                else -> "Die Strecke wird nur von diesem Gerät gelöscht. Im Webkonto bleibt sie erhalten."
            }) },
            confirmButton = { TextButton(onClick = {
                deleting = false
                val web = selectedWebTrack
                scope.launch {
                    status = try {
                        withContext(Dispatchers.IO) {
                            if (info != null) Tracks.get(applicationContext, owner).delete(info.id)
                            else if (web != null) Web(applicationContext).deleteWebTrack(web)
                        }
                        Recorder.version.value++
                        onChanged()
                        "Gelöscht."
                    } catch (e: WebError) { formatApiError(e.status)
                    } catch (_: Exception) { "Löschen nicht möglich. Bitte Verbindung prüfen." }
                }
            }) { Text("Löschen", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Abbrechen") } }
        )
    }

    @Composable
    private fun SplitCard(fixes: List<Fix>) {
        val miles = Units.miles.value
        val all = computed(emptyList<Split>(), fixes, miles) { splits(fixes, if (miles) 1609.344 else 1000.0) }
        if (all.isNotEmpty()) GelaendeCard(title = "Abschnitte", subtitle = "Zeit in Bewegung, Tempo und Aufstieg je ${if (miles) "Meile" else "Kilometer"}") { SplitList(all) }
    }

    @Composable
    private fun PhotoStrip(photos: List<WebPhoto>, onOpen: (WebPhoto) -> Unit) {
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(photos.size, key = { photos[it].id }) { i ->
                AccountPhoto(photos[i].id, 300, Modifier.size(104.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = "Foto öffnen") { onOpen(photos[i]) }, label = photos[i].name.ifBlank { "Foto" })
            }
        }
    }

    private suspend fun share(tracks: List<ExportTrack>, zones: List<PrivacyZone>, format: ExportFormat): String = try {
        val file = withContext(Dispatchers.IO) { TrackExport.file(applicationContext, tracks, zones, format) }
        if (file == null) "Alle Punkte liegen in deinen Privatzonen."
        else { TrackExport.share(this, file, format); "" }
    } catch (_: Exception) { "Die Datei konnte nicht erstellt werden." }

    @Composable
    private fun StatsTab(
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
        var part by rememberSaveable { mutableIntStateOf(0) }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOfNotNull("Strecke", "Tage", if (linked) "Webkonto" else null).forEachIndexed { i, title ->
                FilterChip(modifier = Modifier.weight(1f), selected = part == i, onClick = { part = i }, label = { Text(title) })
            }
        }
        if (part == 1) {
            val days by androidx.compose.runtime.produceState<List<DaySum>?>(null, revision, list.size) {
                value = withContext(Dispatchers.IO) { runCatching { DayBook.days(applicationContext) }.getOrDefault(emptyList()) }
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

        TrackSelectorRow(list, current, onSelect)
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
        val split = computed(emptyList<TransportSum>(), fixes) { if (Options(this).transport) transport(fixes) else emptyList() }
        if (split.isNotEmpty()) GelaendeCard(title = "Verkehrsmittel", subtitle = "Erkannt aus Tempo und Schritten, ohne Pausen") {
            split.forEach { DetailRow(it.mode.title, "${formatDistance(it.metres)} · ${formatDuration(it.seconds)} · Ø ${formatSpeed(it.metres / it.seconds.coerceAtLeast(1))}") }
        }
        val gaps by androidx.compose.runtime.produceState(emptyList<Gap>(), current, fixes) {
            value = withContext(Dispatchers.IO) { runCatching { gapsOf(fixes, Tracks.get(applicationContext, Web.workspace(applicationContext)).gaps(current!!)) }.getOrDefault(emptyList()) }
        }
        SplitCard(fixes)
        GelaendeCard(title = "Aufnahme-Protokoll") { GapList(gaps, fixes) }
        GelaendeCard(title = "Höhe und Tempo") { HeightProfile(fixes); SpeedProfile(fixes) }
    }

    @Composable
    private fun AccountStats(ws: YearStats) {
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

    @Composable
    private fun DetailRow(label: String, value: String) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, modifier = Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
        }
    }

    @Composable
    private fun AccountTab(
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
                        val w = Web(applicationContext)
                        if (w.wlanOnly() && !w.isWifiConnected()) throw IllegalStateException("Nur im WLAN aktiviert.")
                        val photo = PhotoHelper.prepare(applicationContext, uri)
                            ?: throw IllegalStateException("Foto konnte nicht gelesen werden.")
                        val place = photo.place ?: photo.taken?.let { Tracks.get(applicationContext, owner).near(it) }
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

        // Webkonto-Kopplung & Upload
        GelaendeCard(
            title = if (linked) "Webkonto gekoppelt" else "Webkonto verbinden",
            subtitle = if (linked) "Deine Strecken können verschlüsselt an $ORIGIN gesendet werden."
            else "Erstelle unter $ORIGIN → Mehr → Geräte verwalten einen 20-stelligen Kopplungscode."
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
                            val snap = w.syncSnapshot { prog ->
                                scope.launch(Dispatchers.Main) { syncLive = prog }
                            }
                            withContext(Dispatchers.Main) { onSnapshotUpdated(snap) }
                            "Abgleich erfolgreich · ${snap.webTracks.size} Strecken, ${snap.photos.size} Fotos, ${snap.zones.size} Zonen."
                        }
                    }
                ) {
                    Text("Jetzt mit Webkonto abgleichen")
                }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                    runTask {
                        val jobs = Web(applicationContext).importJobs()
                        withContext(Dispatchers.Main) { importJobs = jobs; showImports = true }
                        "${jobs.size} Web-Importaufträge geladen."
                    }
                }) { Text("Web-Importaufträge") }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Aufnahmen automatisch sichern", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(if (waiting == 0) "Alle beendeten Strecken sind im Webkonto."
                            else if (waiting == 1) "Eine beendete Strecke fehlt noch im Webkonto." else "$waiting beendete Strecken fehlen noch im Webkonto.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = autoUpload, onCheckedChange = onAutoUploadChange)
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
                    Switch(
                        checked = liveSend,
                        onCheckedChange = { want ->
                            if (want) askLiveConfirm = true else onLiveSendChange(false)
                        }
                    )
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
        }

        // Fotos & Mediathek (wie iOS)
        if (linked) {
            GelaendeCard(
                title = "Fotos & Mediathek (${photos.size})",
                subtitle = "Verkleinert auf 1600 px. Zeit und Ort kommen aus dem Foto, sonst aus deiner Aufnahme zur selben Zeit."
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
                if (photos.isNotEmpty()) PhotoStrip(remember(photos) { photos.sortedByDescending { it.taken } }) { openPhoto = it }
            }
            openPhoto?.let { photo ->
                PhotoDialog(photo, onClose = { openPhoto = null }, onDelete = {
                    openPhoto = null
                    runTask {
                        Web(applicationContext).deletePhoto(photo.id)
                        withContext(Dispatchers.Main) { onPhotosUpdated(photos.filterNot { it.id == photo.id }) }
                        "Foto aus dem Webkonto gelöscht."
                    }
                })
            }

            // Privatzonen-Verwaltung (wie iOS)
            GelaendeCard(
                title = "Privatzonen (${zones.size})",
                subtitle = "Blenden Zuhause oder Arbeit auf der Karte, in Freigaben und im GPX-Export aus."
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
                            val pt = checkNotNull(currentFix(applicationContext)) { "Keine genaue Position gefunden. Bitte im Freien erneut versuchen." }
                            val w = Web(applicationContext)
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
                                    val w = Web(applicationContext)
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

        if (linked) GelaendeCard(title = "Einheiten", subtitle = "Gilt für die Website und beide Apps.") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to "Kilometer", true to "Meilen").forEach { (miles, label) ->
                    FilterChip(selected = Units.miles.value == miles, enabled = !busy, label = { Text(label) }, onClick = {
                        runTask {
                            Web(applicationContext).setMiles(miles)
                            withContext(Dispatchers.Main) { Units.miles.value = miles }
                            "Einheit geändert."
                        }
                    })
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
            // Required notice: the web account fills in missing altitudes from this elevation model.
            Text("Karten: © OpenStreetMap, OpenFreeMap, OpenTopoMap (CC BY-SA), EOX mit Copernicus-Daten. Relief: Mapzen, SRTM. " +
                "Fehlende Höhen ergänzt das Webkonto: Produced using Copernicus WorldDEM-30 © DLR e.V. 2010–2014 and © Airbus Defence and Space GmbH 2014–2018 " +
                "provided under COPERNICUS by the European Union and ESA; all rights reserved.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        GelaendeCard(title = "Dateien", subtitle = "Importierte Strecken erscheinen unter Karte → Aufnahmen und lassen sich ins Webkonto laden.") {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { importer.launch(arrayOf("*/*")) }) {
                Text("GPX, GeoJSON, KML oder Takeout importieren")
            }
            if (tracks.isNotEmpty()) {
                Text("Alle Aufnahmen dieses Geräts exportieren (${tracks.size})", style = MaterialTheme.typography.bodySmall)
                Chips {
                    ExportFormat.entries.forEach { format ->
                        OutlinedButton(enabled = !busy, onClick = {
                            runTask {
                                val db = Tracks.get(applicationContext, owner)
                                share(tracks.map { ExportTrack(it.id, it.name ?: formatDate(it.started), db.read(it.id)) }, zones, format)
                            }
                        }) { Text(format.title) }
                    }
                }
            }
        }

        if (showImports && linked) {
            AlertDialog(onDismissRequest = { showImports = false; importJobs = emptyList() },
                title = { Text("Web-Importaufträge") },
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
    private fun GelaendeCard(
        title: String,
        subtitle: String? = null,
        content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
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
}
