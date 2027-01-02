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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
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
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import androidx.lifecycle.repeatOnLifecycle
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

private class AccountState(val linked: Boolean, val snapshot: SyncSnapshot, val wlanOnly: Boolean, val liveSend: Boolean, val autoUpload: Boolean?, val years: List<Int>)
private class LocalState(val owner: String, val tracks: List<TrackInfo>, val id: String?, val fixes: List<Fix>)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) readStart(intent)
        val prefs = getSharedPreferences("ui_prefs", MODE_PRIVATE)
        val initialMode = ThemeMode.fromKey(prefs.getString("theme", ThemeMode.SYSTEM.key))
        enableEdgeToEdge()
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
    private val openDay = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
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
        // From the look-back widget; anything that is no date is dropped.
        intent?.getStringExtra("day")?.let { day -> intent.removeExtra("day"); openDay.value = day.takeIf { runCatching { java.time.LocalDate.parse(it) }.isSuccess } }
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
        val tours = result.routes.mapIndexed { i, r -> ((r.name ?: "Tour") + if (result.routes.count { it.name == r.name } > 1) " ${i + 1}" else "") to r.fixes }.filter { (name, fixes) -> Route.of("", name, fixes).usable }
        if (tours.isNotEmpty()) {
            val saved = tours.take(50).map { (name, fixes) -> Tours.add(applicationContext, name, fixes) }
            if (!Recorder.active.value) Guide.set(applicationContext, saved.first())
            return (if (saved.size == 1) "Geplante Tour „${saved.first().name}“ gespeichert, ${formatDistance(saved.first().metres)}." else "${saved.size} geplante Touren gespeichert.") +
                " Folge ihr auf der Karte unter „Werkzeuge“, „Touren“."
        }
        check(result.tracks.isNotEmpty()) {
            if (result.undated > 0) "Die Punkte in dieser Datei haben keine Uhrzeit und ergeben keinen Weg."
            else "In der Datei wurden keine GPS-Punkte gefunden."
        }
        val db = Tracks.get(applicationContext, Web.workspace(applicationContext))
        val fresh = result.tracks.filterNot { db.known(it.fixes) }
        val twice = result.tracks.size - fresh.size
        if (fresh.isEmpty()) return if (twice == 1) "Diese Strecke ist schon auf dem Gerät." else "Alle $twice Strecken sind schon auf dem Gerät."
        fresh.forEach { db.import(it.name, it.fixes) }
        Recorder.version.value++
        Widgets.refresh(applicationContext)
        if (runCatching { Web(applicationContext).autoUpload() }.getOrDefault(false)) Background.syncSoon(applicationContext)
        return (if (fresh.size == 1) "1 Strecke" else "${fresh.size} Strecken") + " mit ${fresh.sumOf { it.fixes.size }} Punkten importiert." +
            (if (twice > 0) " $twice schon vorhanden." else "") +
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
        val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) openFile.value = it }
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Guide.load(applicationContext) }; OfflineMaps.widen(applicationContext) }
        incoming?.let { uri ->
            AlertDialog(
                onDismissRequest = { openFile.value = null },
                title = { Text("Datei importieren?") },
                text = { Text("Strecken und geplante Touren werden auf diesem Gerät gespeichert und erscheinen unter „Karte“.") },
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

        var section by rememberSaveable { mutableStateOf<Section?>(null) }
        var flying by remember { mutableStateOf(false) }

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
                    AccountState(web.linked(), snap, web.wlanOnly(), web.liveSendEnabled(), web.autoUploadChoice(), web.savedStats(0)?.years.orEmpty().mapNotNull { it.first.toIntOrNull() }.reversed())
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
            if (state.years.isNotEmpty() || !linked) statYears = state.years
        }

        // Recordings: only new points are read. The whole track per point made long recordings stall.
        val shown = if (tab == 0) null else selection
        LaunchedEffect(shown, tab == 0, accountRevision) {
            // Nothing is read while the screen is off; coming back reads what was added meanwhile.
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { Recorder.version.collect {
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
            } }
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
                else -> { section = Section.NOTICES; tab = 3 }
            }
        }
        val endedId by Recorder.ended.collectAsState()
        list.firstOrNull { it.id == endedId && it.finished }?.let { info ->
            fun done(name: String) {
                Recorder.ended.value = null
                if (name.trim() != info.name.orEmpty()) scope.launch(Dispatchers.IO) {
                    runCatching { Tracks.get(applicationContext, owner).rename(info.id, name); Background.syncSoon(applicationContext) }
                    Recorder.version.value++
                }
            }
            FinishSheet(info, owner, onClose = ::done, onMap = { done(it); selection = info.id; shownDay = null; tab = 1 }, onDelete = {
                Recorder.ended.value = null
                scope.launch(Dispatchers.IO) { runCatching { Tracks.get(applicationContext, owner).delete(info.id) }; Recorder.version.value++ }
            })
        }
        val wantedDay by openDay.collectAsState()
        LaunchedEffect(wantedDay) { wantedDay?.let { shownDay = it; tab = 1; openDay.value = null } }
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
            Icons.Filled.RadioButtonChecked,
            Icons.Filled.Map,
            Icons.Filled.BarChart,
            Icons.Filled.AccountCircle
        )

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                if (!flying) NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp
                ) {
                    labels.forEachIndexed { index, title ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { if (tab == index) section = null; tab = index },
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
            val pages = rememberSaveableStateHolder()
            AnimatedContent(
                targetState = tab, modifier = Modifier.padding(bottom = inset.calculateBottomPadding()).fillMaxSize(), label = "page", contentAlignment = Alignment.TopCenter,
                transitionSpec = {
                    val side = if (targetState > initialState) 1 else -1
                    (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { side * it / 12 }) togetherWith fadeOut(tween(110))
                }
            // Every page keeps its own place and its own choices.
            ) { page -> pages.SaveableStateProvider(page) { if (page == 1) MapPage(
                        list = list,
                        current = current,
                        onSelect = { selection = it },
                        day = shownDay,
                        revision = accountRevision,
                        onDayClosed = { shownDay = null },
                        onDay = { shownDay = it },
                        onImport = { opener.launch(arrayOf("*/*")) },
                        owner = owner,
                        active = active,
                        paused = paused,
                        onFlying = { flying = it },
                        fixes = fixes,
                        linked = linked,
                        zones = zones,
                        photos = photos,
                        webTracks = webTracks,
                        statYears = statYears,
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
                    ) else {
            val scroll = rememberScrollState()
            if (page == 3) {
                LaunchedEffect(section) { scroll.scrollTo(0) }
                BackHandler(section != null) { section = null }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // Outside the scrolling part: nothing slides behind the clock.
                    .padding(top = inset.calculateTopPadding())
                    .verticalScroll(scroll)
                    .widthIn(max = 720.dp)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val inside = section.takeIf { page == 3 }
                    if (inside != null) IconButton(onClick = { section = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Zurück") }
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (inside != null) "Konto" else "LH2GPX",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            inside?.title ?: labels[page],
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    if (inside == null) StatusPill(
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
                if (page == 0 && fresh.isNotEmpty()) GelaendeCard(title = if (fresh.size == 1) "Neue Mitteilung" else "${fresh.size} neue Mitteilungen") {
                    NoticeList(fresh.take(3), ::open) { n -> scope.launch(Dispatchers.IO) { Notices.mark(applicationContext, listOf(n.key), dismissed = true) } }
                }

                when (page) {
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
                        track = current,
                        darkTheme = when (themeMode) {
                            ThemeMode.DARK -> true
                            ThemeMode.LIGHT -> false
                            ThemeMode.SYSTEM -> isSystemInDarkTheme()
                        },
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
                        },
                        onChecks = { section = Section.CHECK; tab = 3 },
                        onMap = { selection = null; shownDay = null; tab = 1 }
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

                    3 -> AccountTab(
                        section = section,
                        onSection = { section = it },
                        importFile = ::importFile,
                        mode = mode,
                        onModeChange = { mode = it; prefs.edit().putInt("profile", it).apply() },
                        ownSeconds = ownSeconds,
                        onOwnSecondsChange = { ownSeconds = it; prefs.edit().putInt("own_seconds", it).apply() },
                        notices = notices,
                        onNotice = ::open,
                        onNoticeGone = { n -> scope.launch(Dispatchers.IO) { Notices.mark(applicationContext, listOf(n.key), dismissed = true) } },
                        revision = accountRevision,
                        webTracks = webTracks.size,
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
                    )
                }

                Spacer(Modifier.height(8.dp))
            } } } }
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
}
