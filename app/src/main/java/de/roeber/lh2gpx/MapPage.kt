package de.roeber.lh2gpx

import android.Manifest
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

/** What the map page shows: 0 a recording of this phone, 1 a track of the account, 2 all ways, 3 one day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapPage(
    list: List<TrackInfo>,
    current: String?,
    day: String?,
    revision: Int,
    onDayClosed: () -> Unit,
    onDay: (String) -> Unit,
    owner: String,
    active: Boolean,
    paused: Boolean,
    onSelect: (String) -> Unit,
    onImport: () -> Unit,
    fixes: List<Fix>,
    linked: Boolean,
    zones: List<PrivacyZone>,
    photos: List<WebPhoto>,
    webTracks: List<WebTrack>,
    statYears: List<Int>,
    selectedWebTrack: String?,
    webTrackFixes: List<Fix>,
    webTrackLoading: Boolean,
    webTrackError: String?,
    onSelectWebTrack: (String) -> Unit,
    onChanged: () -> Unit,
    onRenamed: () -> Unit,
    onFlying: (Boolean) -> Unit,
    darkTheme: Boolean
) {
    val context = LocalContext.current
    val screen = LocalView.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("ui_prefs", android.content.Context.MODE_PRIVATE) }
    fun keep(name: String, on: Boolean) = prefs.edit().putBoolean(name, on).apply()

    var source by rememberSaveable { mutableIntStateOf(if (day != null) 3 else if (selectedWebTrack != null) 1 else 0) }
    LaunchedEffect(day) { if (day != null) source = 3 else if (source == 3) source = 0 }
    fun show(next: Int) { source = next; if (day != null) onDayClosed() }
    val place = if (source == 3 && day == null || source == 1 && !linked) 0 else source

    var tilted by remember { mutableStateOf(prefs.getBoolean("map_3d", false)) }
    var speed by remember { mutableStateOf(prefs.getBoolean("map_speed", false)) }
    /** How all ways are drawn: 0 lines, 1 a colour for every year, 2 heat. */
    var drawing by remember { mutableIntStateOf(prefs.getInt("map_ways", if (prefs.getBoolean("map_heat", false)) 2 else 0)) }
    var radar by remember { mutableStateOf<Radar?>(null) }
    var play by remember { mutableStateOf<PlayState?>(null) }
    var measure by remember { mutableStateOf<List<Fix>?>(null) }
    var pin by remember { mutableStateOf<Pin?>(null) }
    var finding by remember { mutableStateOf(false) }
    var library by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    var tours by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf<org.maplibre.android.geometry.LatLngBounds?>(null) }
    val guide by Guide.state.collectAsState()
    var look by remember { mutableStateOf<List<Fix>?>(null) }
    fun follow(route: Route) {
        scope.launch { withContext(Dispatchers.IO) { Guide.set(context, route) }; look = route.points.toList() }
    }
    /** The part of a way that is kept while cutting, as positions in its list. */
    var cut by remember { mutableStateOf<IntRange?>(null) }
    var showPhotos by remember { mutableStateOf(prefs.getBoolean("map_photos", true)) }
    var showZones by remember { mutableStateOf(prefs.getBoolean("map_zones", true)) }
    var style by remember { mutableStateOf(MapStyle.entries.getOrElse(prefs.getInt("map_style", 0)) { MapStyle.STREETS }) }
    var year by rememberSaveable { mutableIntStateOf(0) }
    val years = remember(webTracks, list.size, statYears) { yearsOf(webTracks, list, statYears) }
    val chosenYear = if (year !in 2..9_999 || year in years) year else 0
    val days by produceState(emptyList<DaySum>(), revision, webTracks, list.size, source >= 2) { value = withContext(Dispatchers.IO) { runCatching { DayBook.days(context).filter { it.metres > 0 } }.getOrDefault(emptyList()) } }
    fun openDay(iso: String) { pin = null; onDay(iso) }
    fun choose(code: Int) { year = code; show(2) }

    var overview by remember { mutableStateOf(emptyList<List<Fix>>()) }
    var overviewLoading by remember { mutableStateOf(false) }
    LaunchedEffect(place, chosenYear, day, revision, webTracks, list.size) {
        if (place < 2) { overview = emptyList(); return@LaunchedEffect }
        overviewLoading = true
        overview = withContext(Dispatchers.IO) { runCatching {
            if (place == 3) DayBook.lines(context, java.time.LocalDate.parse(day)).sortedBy { it.first().time } else DayBook.ways(context, chosenYear)
        }.getOrDefault(emptyList()) }
        overviewLoading = false
    }

    val shownFixes = when (place) { 0 -> fixes; 1 -> webTrackFixes; else -> emptyList() }
    val live = active && place == 0 && current == list.firstOrNull()?.id
    val key = when (place) { 0 -> current; 1 -> "web:$selectedWebTrack"; 3 -> "day:$day"; else -> "all:$chosenYear" }
    LaunchedEffect(key) { cut = null }
    val kept = remember(cut, shownFixes) { cut?.let { shownFixes.subList(it.first.coerceIn(0, shownFixes.size), (it.last + 1).coerceIn(0, shownFixes.size)) } }
    val uncut = remember(shownFixes) { listOf(shownFixes) }
    val content = MapContent(
        fixes = kept ?: shownFixes, others = if (kept != null) uncut else if (place >= 2) overview else emptyList(), zones = if (showZones) zones else emptyList(),
        photos = if (showPhotos) photos else emptyList(), speed = speed, heat = drawing == 2 && place == 2, byYear = drawing == 1 && place == 2
    )
    val along = computed<Flight?>(null, shownFixes.takeIf { !live }) { if (live) null else Flight(shownFixes).takeIf { it.metres > 0 } }
    var finger by remember(key) { mutableStateOf<Double?>(null) }
    var flying by remember(key) { mutableStateOf<FlightState?>(null) }
    var center by remember { mutableIntStateOf(0) }
    /** The map turns with the owner while recording. */
    var course by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(live) { if (!live) course = false }
    var me by remember { mutableStateOf<Fix?>(null) }
    var searching by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var openPhoto by remember { mutableStateOf<WebPhoto?>(null) }
    var picking by remember { mutableStateOf(false) }
    var layers by remember { mutableStateOf(false) }

    // Flight, play and measuring need the whole map.
    val busy = flying != null || play != null || measure != null || cut != null
    LaunchedEffect(key, overview) { play = null }
    DisposableEffect(busy) { onFlying(busy); onDispose { onFlying(false) } }
    var missing by remember { mutableIntStateOf(0) }
    var fetching by remember { mutableStateOf(false) }
    LaunchedEffect(linked, revision, webTracks) { missing = if (linked) withContext(Dispatchers.IO) { runCatching { Web(context).missing() }.getOrDefault(0) } else 0 }
    fun fetch() {
        if (fetching) return
        fetching = true
        scope.launch {
            val error = withContext(Dispatchers.IO) {
                try { Web(context).syncSnapshot(anyNetwork = true); null }
                catch (e: WebError) { formatApiError(e.status) }
                catch (e: IllegalStateException) { e.message }
                catch (_: Exception) { "Keine Verbindung zum Webkonto." }
            }
            fetching = false
            if (error != null) hint = error
            onRenamed()
        }
    }
    LaunchedEffect(hint) { if (hint.isNotEmpty()) { delay(5000); hint = "" } }

    fun locate() {
        // While recording the newest point is the own place; the map follows it again.
        if (live) { fixes.lastOrNull()?.let { me = it.copy(time = System.currentTimeMillis()) }; return }
        if (searching) return
        searching = true
        scope.launch {
            val found = runCatching { currentFix(context) }.getOrNull()
            searching = false
            if (found != null) me = found else hint = "Kein Standort gefunden. Ist er eingeschaltet?"
        }
    }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Recorder.permitted(context)) locate() else hint = "Bitte erlaube der App den genauen Standort."
    }

    val info = if (place == 0) list.firstOrNull { it.id == current } else null
    val webTrack = if (place == 1) webTracks.firstOrNull { it.id == selectedWebTrack } else null
    val summary = computed(0.0 to 0.0, shownFixes, info) { info?.let { it.metres to it.climb } ?: Summary.of(shownFixes).let { it.metres to it.climb } }
    val title = when (place) {
        3 -> formatDay(day.orEmpty())
        2 -> Period.title(chosenYear)
        1 -> webTrack?.let { Way.of(it).title } ?: "Strecke wählen"
        else -> info?.let { Way.of(it).title } ?: "Noch keine Strecke"
    }
    val loading = place == 1 && webTrackLoading || place >= 2 && overviewLoading

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Tablets, unfolded phones and landscape have room for a column beside the map.
        val wide = maxWidth >= 640.dp
        val peek = 112.dp
        val tall = (maxHeight * 0.6f).coerceAtLeast(260.dp)
        val sheet = rememberBottomSheetScaffoldState(rememberStandardBottomSheetState(SheetValue.PartiallyExpanded))
        val open = sheet.bottomSheetState.targetValue == SheetValue.Expanded
        val topInset = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
        val fly = { along?.takeIf { it.possible }?.let { tick(screen); flying = FlightState(it, still(context)) } }
        LaunchedEffect(busy) { if (busy) sheet.bottomSheetState.partialExpand() }
        BackHandler(open && !wide && !busy) { scope.launch { sheet.bottomSheetState.partialExpand() } }
        BackHandler(busy) { flying = null; play = null; measure = null; cut = null }
        val sum = computed(0.0, overview, days, chosenYear, day, place) {
            if (place == 2 && chosenYear != 0 && days.isNotEmpty()) days.filter { Period.holds(chosenYear, it.date) }.sumOf { it.metres } else overview.sumOf { Summary.of(it).metres }
        }
        // The neighbours that have ways: days, months or years.
        val steps: List<() -> Unit> = remember(days, place, chosenYear) {
            if (place == 3) days.sortedByDescending { it.day }.map { d -> { openDay(d.day) } } else Period.choices(Period.kind(chosenYear), days).map { c -> { choose(c) } }
        }
        val step = if (place == 3) days.sortedByDescending { it.day }.indexOfFirst { it.day == day } else Period.choices(Period.kind(chosenYear), days).indexOf(chosenYear)

        val head: @Composable () -> Unit = {
            if (live) LiveBar(summary.first, paused, fixes)
            else if (place >= 2) PeriodHead(
                title, if (loading) "Wird geladen …" else if (overview.isEmpty()) "Keine Wege gefunden" else (if (overview.size == 1) "1 Weg" else "${overview.size} Wege") + " · " + formatDistance(sum),
                older = steps.getOrNull(step + 1)?.takeIf { step >= 0 }, newer = steps.getOrNull(step - 1)?.takeIf { step >= 0 }, steps = place == 3 || chosenYear > 1,
                onPlay = if (overview.size > 1 && !loading) ({ tick(screen); play = PlayState(overview, still(context)); center++ }) else null
            ) else SheetHead(
                title = title,
                text = when {
                    loading -> "Wird geladen …"
                    place == 1 && webTrackError != null -> webTrackError
                    shownFixes.isEmpty() -> if (place == 1) "Tippe oben auf „Strecken“." else "Starte unter „Aufnahme“ oder importiere eine Datei."
                    else -> "${formatDistance(summary.first)} · ${formatDuration(info?.seconds ?: ((shownFixes.last().time - shownFixes.first().time) / 1000L))} · ↑ ${formatHeight(summary.second)}"
                },
                error = place == 1 && webTrackError != null && !loading,
                action = if (along?.possible == true) "Abfliegen" to { fly() } else null,
                icon = Icons.Filled.FlightTakeoff
            )
        }
        val details: @Composable () -> Unit = {
            if (place == 3 && overview.isNotEmpty()) DaySums(overview)
            if (place >= 2) {
                PeriodChips(if (place == 3) Period.Kind.DAY else Period.kind(chosenYear)) { k ->
                    val newest = days.maxByOrNull { it.day }
                    when (k) {
                        Period.Kind.NEWEST -> choose(0)
                        Period.Kind.ALL -> choose(1)
                        Period.Kind.YEAR -> newest?.let { choose(if (chosenYear > 9_999) chosenYear / 100 else it.date.year) }
                        // Stays in the year on screen.
                        Period.Kind.MONTH -> days.filter { place != 2 || Period.holds(chosenYear, it.date) }.maxByOrNull { it.day }?.let { choose(Period.month(it.date)) }
                        Period.Kind.DAY -> days.filter { Period.holds(chosenYear, it.date) }.maxByOrNull { it.day }?.let { openDay(it.day) }
                    }
                }
                if (place == 2 && drawing == 1) YearLegend(overview)
                small("Halte einen Punkt auf der Karte gedrückt: Die App zeigt, wann du dort warst.")
            }
            if (place < 2 && shownFixes.isNotEmpty()) TrackDetails(
                scope, place, info, webTrack, owner, active, live, title, shownFixes, summary, speed, zones, photos, revision,
                onFollow = { scope.launch { sheet.bottomSheetState.partialExpand() }; follow(Route.of(info?.id ?: webTrack?.id.orEmpty(), title, shownFixes)) }, onCut = { cut = shownFixes.indices },
                onOpen = { way -> if (way.web) { show(1); onSelectWebTrack(way.id) } else { show(0); onSelect(way.id) } },
                onFinger = { finger = it }, onPhoto = { openPhoto = it }, onChanged = onChanged, onRenamed = onRenamed
            )
        }
        val map: @Composable (PaddingValues) -> Unit = { edges ->
            Box(Modifier.fillMaxSize()) {
                TrackMap(
                    trackKey = key, content = content, style = style, darkTheme = darkTheme, tilted = tilted, follow = live, course = course && live, onCourseEnd = { course = false }, centerTrigger = center,
                    edges = edges, me = me, marker = finger?.let { m -> along?.at(m) }, flight = flying?.flight, flightAt = { flying?.at?.doubleValue ?: 0.0 },
                    play = play, radar = radar?.shown, pin = pin, measure = measure.orEmpty(), guide = guide?.route?.points.orEmpty(), look = look, onSeen = { box = it },
                    onTap = { lat, lon -> measure?.let { measure = it + Fix(0, lat, lon, 0f); true } ?: false },
                    onHold = { lat, lon -> if (!busy) { tick(screen); pin = Pin(lat, lon, false) } },
                    onPhoto = { openPhoto = it }, modifier = Modifier.fillMaxSize()
                )
                // Keeps clock and battery legible on every ground map.
                Box(Modifier.fillMaxWidth().height(topInset).background(MaterialTheme.colorScheme.background.copy(alpha = 0.55f)))
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = topInset))
                AnimatedVisibility(!busy, Modifier.align(Alignment.TopStart), enter = fadeIn(), exit = fadeOut()) {
                    Row(Modifier.fillMaxWidth().padding(top = topInset + 10.dp, start = 12.dp, end = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f).widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            WayBar(title, place, Modifier.fillMaxWidth(), onClose = if (place == 3) ({ show(0) }) else null) { picking = true }
                            guide?.let { g -> GuideBar(g, live, Modifier.fillMaxWidth()) { course = false; look = g.route.points.toList() } }
                            if (missing > 0 && place >= 1) MissingBar(missing, fetching, ::fetch)
                        }
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            MapButton(Icons.Filled.Layers, "Ebenen") { layers = true }
                            MapButton(Icons.Filled.ViewInAr, if (tilted) "3D ausschalten" else "3D einschalten", tilted) { tilted = !tilted; keep("map_3d", tilted) }
                            Box {
                                MapButton(Icons.Filled.Handyman, "Werkzeuge", tools) { tools = true }
                                DropdownMenu(tools, { tools = false }) {
                                    DropdownMenuItem({ Text("Messen") }, { tools = false; measure = emptyList() }, leadingIcon = { Icon(Icons.Filled.Straighten, null) })
                                    DropdownMenuItem({ Text("Touren") }, { tools = false; tours = true }, leadingIcon = { Icon(Icons.Filled.Hiking, null) })
                                    DropdownMenuItem({ Text("Karten offline") }, { tools = false; offline = true }, leadingIcon = { Icon(Icons.Filled.DownloadForOffline, null) })
                                    DropdownMenuItem({ Text("Ort suchen") }, { tools = false; finding = true }, leadingIcon = { Icon(Icons.Filled.Search, null) })
                                    if (linked) DropdownMenuItem({ Text("Fotos aus Mediathek") }, { tools = false; library = true }, leadingIcon = { Icon(Icons.Filled.PhotoLibrary, null) })
                                }
                            }
                            MapButton(Icons.Filled.MyLocation, "Mein Standort", searching) {
                                if (Recorder.permitted(context)) locate() else allow.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                            }
                            if (live) MapButton(Icons.Filled.Navigation, if (course) "Mitdrehen beenden" else "Mitdrehen", course) { course = !course; if (!course) center++ }
                            MapButton(Icons.Filled.ZoomOutMap, "Ganz zeigen") { course = false; center++ }
                        }
                    }
                }
                if (hint.isNotEmpty()) Surface(Modifier.align(Alignment.Center).padding(24.dp), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.inverseSurface) {
                    Text(hint, Modifier.padding(14.dp), color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.bodyMedium)
                }
                flying?.let { state ->
                    FlightControls(state, onEnd = { flying = null; center++ }, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 30.dp).widthIn(max = 560.dp))
                }
                val bottom = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = if (busy) 30.dp else edges.calculateBottomPadding() + 30.dp).widthIn(max = 560.dp)
                play?.let { PlayControls(it, onEnd = { play = null }, modifier = bottom.navigationBarsPadding()) }
                measure?.let { MeasurePanel(it, { measure = it.dropLast(1) }, { measure = emptyList() }, { measure = null }, bottom.navigationBarsPadding()) }
                cut?.takeIf { it.last <= shownFixes.lastIndex }?.let { range ->
                    CutPanel(shownFixes, range, { cut = it }, { cut = null }, bottom.navigationBarsPadding()) {
                        val id = info?.id ?: return@CutPanel
                        val from = shownFixes[range.first].time
                        val until = shownFixes[range.last].time
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { Tracks.get(context, owner).run { if (infos().any { it.id == id && trimmable(it) }) trim(id, from, until) else error("sent") } } }
                                .onFailure { hint = "Die Strecke wurde inzwischen gesichert und bleibt unverändert." }
                            cut = null
                            onChanged(); onSelect(id)
                        }
                    }
                }
                radar?.takeIf { !busy && !open }?.let { RadarPanel(it, { radar = null }, bottom) }
            }
        }

        val buttons = 72.dp
        if (wide) Row(Modifier.fillMaxSize()) {
            if (!busy) Column(Modifier.width(360.dp).fillMaxHeight().background(MaterialTheme.colorScheme.background).statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) { head(); details() }
            Box(Modifier.weight(1f)) { map(PaddingValues(top = topInset + 64.dp, end = buttons)) }
        } else BottomSheetScaffold(
            scaffoldState = sheet,
            sheetPeekHeight = if (!busy) peek else 0.dp,
            sheetContainerColor = MaterialTheme.colorScheme.background,
            sheetShadowElevation = 10.dp,
            sheetShape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            sheetDragHandle = { BottomSheetDefaults.DragHandle(Modifier.height(24.dp)) },
            sheetContent = {
                Column(Modifier.fillMaxWidth().heightIn(max = tall)) {
                    Box(Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "Schließen" else "Mehr zeigen") { scope.launch { sheet.bottomSheetState.run { if (open) partialExpand() else expand() } } }
                        .padding(horizontal = 16.dp).height(peek - 30.dp)) { head() }
                    // Charts, relief and photos are only built once the sheet is wanted.
                    if (open || sheet.bottomSheetState.currentValue == SheetValue.Expanded) Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) { details() }
                    else Spacer(Modifier.height(tall))
                }
            }
        ) {
            val bottom = if (busy) 0.dp else if (open) tall else peek
            map(remember(bottom, topInset) { PaddingValues(top = topInset + 64.dp, end = buttons, bottom = bottom) })
        }
    }

    if (picking) {
        val web = place == 1
        var part by remember { mutableIntStateOf(if (place == 3) 0 else place) }
        WaySheet(
            ways = remember(part, list, webTracks) { if (part == 1) webTracks.map(Way::of) else list.map(Way::of) },
            chosen = if (part == 1) selectedWebTrack.takeIf { web } else current.takeIf { place == 0 },
            onClose = { picking = false },
            above = {
                val parts = listOfNotNull(0 to "Gerät", if (linked) 1 to "Webkonto" else null, 2 to "Alle Wege")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                    parts.forEachIndexed { i, (id, name) -> SegmentedButton(selected = part == id, onClick = { part = id }, shape = SegmentedButtonDefaults.itemShape(i, parts.size)) { Text(name, maxLines = 1) } }
                }
            },
            instead = if (part != 2) null else ({
                PeriodPicker(if (place == 3) Period.Kind.DAY else if (chosenYear > 1) Period.kind(chosenYear) else Period.Kind.YEAR, days,
                    { picking = false; choose(it) }) { picking = false; openDay(it) }
            })
        ) { id ->
            picking = false
            val import = webTracks.firstOrNull { part == 1 && it.id == id && it.collection }
            if (import != null) { year = Instant.ofEpochMilli(import.last).atZone(ZoneId.systemDefault()).year; show(2) }
            else if (part == 1) { show(1); onSelectWebTrack(id) } else { show(0); onSelect(id) }
        }
    }
    if (layers) LayerSheet(
        style, { style = it; prefs.edit().putInt("map_style", it.ordinal).apply() }, darkTheme,
        speed, { speed = it; keep("map_speed", it) },
        drawing, { drawing = it; prefs.edit().putInt("map_ways", it).apply(); if (it != 0 && place != 2) show(2) },
        radar != null, { radar = if (it) Radar() else null; if (it) layers = false },
        linked, showPhotos, { showPhotos = it; keep("map_photos", it) }, showZones, { showZones = it; keep("map_zones", it) }
    ) { layers = false }
    openPhoto?.let { photo -> PhotoDialog(photo, onDelete = null, onClose = { openPhoto = null }) }
    if (tours) ToursSheet({ tours = false }, { tours = false; onImport() }) { tours = false; follow(it) }
    if (offline) OfflineSheet(box) { offline = false }
    if (finding) PlaceSearch({ finding = false }) { lat, lon -> finding = false; pin = Pin(lat, lon, true) }
    pin?.takeIf { !it.fly }?.let { at -> HereSheet(at, days, { pin = null }, ::openDay) }
    if (library) {
        val (from, until) = if (place == 3) java.time.LocalDate.parse(day).let { d -> d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() to d.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() } else if (place == 2) Period.range(chosenYear) else 0L to Long.MAX_VALUE
        PhotoImport(if (place == 3 || place == 2 && chosenYear > 1) title else "Alle Fotos", from, until, photos, zones, { library = false }, onRenamed)
    }
}

@Composable
private fun MissingBar(missing: Int, fetching: Boolean, onFetch: () -> Unit) = Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f), shadowElevation = 4.dp) {
    Row(Modifier.padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (fetching) "Wird geladen …" else if (missing == 1) "1 Strecke noch nicht geladen" else "$missing Strecken noch nicht geladen", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onFetch, enabled = !fetching) { Text("Jetzt laden") }
    }
}

/** Cuts the beginning and the end off a way; the map shows what stays. */
@Composable
private fun CutPanel(fixes: List<Fix>, kept: IntRange, onKept: (IntRange) -> Unit, onEnd: () -> Unit, modifier: Modifier, onCut: () -> Unit) = MapPanel(modifier) {
    var sure by remember { mutableStateOf(false) }
    val last = fixes.lastIndex
    val metres = computed(0.0, fixes, kept) { Summary.of(fixes.subList(kept.first, kept.last + 1)).metres }
    Text("${formatClock(fixes[kept.first].time)} bis ${formatClock(fixes[kept.last].time)} · ${formatDistance(metres)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    RangeSlider(kept.first.toFloat()..kept.last.toFloat(), { r ->
        val a = r.start.toInt().coerceIn(0, last - 1)
        onKept(a..r.endInclusive.toInt().coerceIn(a + 1, last))
    }, valueRange = 0f..last.toFloat())
    small("Zieh an beiden Enden. Kräftig bleibt, blass fällt weg.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onEnd) { Text("Abbrechen") }
        Spacer(Modifier.weight(1f))
        Button({ sure = true }, enabled = kept != fixes.indices) { Text("Kürzen") }
    }
    if (sure) AlertDialog({ sure = false }, title = { Text("Strecke kürzen?") }, text = { Text("Die Punkte davor und danach werden endgültig vom Gerät gelöscht.") },
        confirmButton = { TextButton({ sure = false; onCut() }) { Text("Kürzen", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ sure = false }) { Text("Abbrechen") } })
}

@Composable
fun MapButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, on: Boolean = false, onClick: () -> Unit) = Surface(
    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
    contentColor = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
    shape = CircleShape, shadowElevation = 4.dp, onClick = onClick, modifier = Modifier.size(50.dp)
) { Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = text, modifier = Modifier.size(22.dp)) } }

/** Says what the map shows and opens the list of ways. */
@Composable
private fun WayBar(title: String, place: Int, modifier: Modifier, onClose: (() -> Unit)?, onOpen: () -> Unit) = Surface(
    modifier = modifier.height(50.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f), shadowElevation = 4.dp, onClick = onOpen
) {
    Row(Modifier.padding(start = 16.dp, end = if (onClose == null) 14.dp else 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Filled.Route, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text("Strecken · " + listOf("Gerät", "Webkonto", "Alle Wege", "Tag")[place], style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Tag schließen") }
        else Icon(Icons.Filled.ExpandMore, contentDescription = "Strecken auswählen")
    }
}

@Composable
private fun SheetHead(title: String, text: String?, error: Boolean, action: Pair<String, () -> Any?>?, icon: androidx.compose.ui.graphics.vector.ImageVector) = Row(
    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text.orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    action?.let { (name, run) -> Button(onClick = { run() }, contentPadding = PaddingValues(horizontal = 16.dp)) {
        Icon(icon, contentDescription = null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(name)
    } }
}

/** The running recording at a glance. */
@Composable
private fun LiveBar(metres: Double, paused: Boolean, fixes: List<Fix>) {
    val context = LocalContext.current
    val screen = LocalView.current
    val running by Recorder.running.collectAsState()
    val now = clock(running != null)
    val standing by Recorder.standing.collectAsState()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text(running?.let { stopwatch(it.elapsed(now)) } ?: "–", style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"), fontWeight = FontWeight.Bold)
            Text(if (paused) "Pausiert" else if (standing) "Du stehst" else "Aufnahme läuft", style = MaterialTheme.typography.bodySmall, color = if (paused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
        }
        Figure("Strecke", formatDistance(counted(metres)))
        Figure("Tempo", if (standing && !paused) formatSpeed(0.0) else fixes.lastOrNull()?.takeIf { now - it.time < 60_000 && !paused }?.speed?.let { formatSpeed(it.toDouble()) } ?: "–")
        FilledIconButton(onClick = { tick(screen); Recorder.pause(context, !paused) }, Modifier.size(48.dp)) {
            Icon(if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = if (paused) "Weiter" else "Pause")
        }
    }
}

@Composable
private fun DaySums(ways: List<List<Fix>>) {
    val sum = computed(0.0, ways) { ways.sumOf { Summary.of(it).metres } }
    val time = computed(0L, ways) { ways.sumOf { it.last().time - it.first().time } / 1000 }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        KpiTile(Modifier.weight(1f), "Strecke", formatDistance(sum))
        KpiTile(Modifier.weight(1f), "Unterwegs", formatDuration(time))
    }
}

/** How the map looks, in three groups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LayerSheet(
    style: MapStyle, onStyle: (MapStyle) -> Unit, dark: Boolean, speed: Boolean, onSpeed: (Boolean) -> Unit, drawing: Int, onDrawing: (Int) -> Unit, radar: Boolean, onRadar: (Boolean) -> Unit,
    linked: Boolean, photos: Boolean, onPhotos: (Boolean) -> Unit, zones: Boolean, onZones: (Boolean) -> Unit, onClose: () -> Unit
) = ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Ebenen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        GelaendeCard(title = "Kartenbild") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MapStyle.entries.forEach { m ->
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).selectable(style == m, role = Role.RadioButton) { onStyle(m) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Preview(m, dark, Modifier.fillMaxWidth().height(68.dp).clip(RoundedCornerShape(14.dp))
                            .border(if (style == m) 3.dp else 1.dp, if (style == m) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp)))
                        Text(m.title, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.labelLarge, fontWeight = if (style == m) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
        GelaendeCard(title = "Meine Wege") {
            SwitchRow("Tempofarben", "Blau ist langsam, Rot ist schnell.", speed, change = onSpeed)
            if (speed) SpeedLegend()
            Text("Alle Wege", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            val kinds = listOf("Linien", "Farbe je Jahr", "Heatmap")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                kinds.forEachIndexed { i, name -> SegmentedButton(drawing == i, { onDrawing(i) }, SegmentedButtonDefaults.itemShape(i, kinds.size), icon = {}) { Text(name, maxLines = 1) } }
            }
            if (drawing == 2) small("Je öfter du dort warst, desto heller.")
        }
        GelaendeCard(title = "Auf der Karte zeigen") {
            SwitchRow("Regenradar", "Regen über Deutschland, 1 Std. zurück, fast 2 Std. voraus.", radar, change = onRadar)
            if (linked) SwitchRow("Fotos", "Wo du sie aufgenommen hast.", photos, change = onPhotos)
            if (linked) SwitchRow("Privatzonen", "Punkte in diesen Bereichen werden ausgeblendet.", zones, change = onZones)
        }
    }
}

@Composable
private fun YearLegend(ways: List<List<Fix>>) {
    val years = remember(ways) { ways.map { MapData.year(it.first().time) }.distinct().sortedDescending() }
    Chips { years.forEach { y -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(12.dp).background(Color(android.graphics.Color.parseColor(MapData.yearColor(y))), CircleShape)); Text("$y", style = MaterialTheme.typography.bodySmall)
    } } }
}

/** A small drawn picture of each ground map, without loading anything. */
@Composable
private fun Preview(style: MapStyle, dark: Boolean, modifier: Modifier) = Canvas(modifier) {
    val (ground, water, line) = when (style) {
        MapStyle.STREETS -> if (dark) Triple(Color(0xFF22282C), Color(0xFF12262F), Color(0xFF4A555B)) else Triple(Color(0xFFEFEDE4), Color(0xFFA9D3E3), Color(0xFFFFFFFF))
        MapStyle.TERRAIN -> Triple(Color(0xFFD9E5BE), Color(0xFF9CC7DB), Color(0xFFB58A5A))
        MapStyle.SATELLITE -> Triple(Color(0xFF3F5A3A), Color(0xFF17364B), Color(0xFF6E7F55))
    }
    drawRect(ground)
    val w = size.width; val h = size.height
    drawPath(Path().apply { moveTo(0f, h * 0.75f); cubicTo(w * 0.3f, h * 0.55f, w * 0.5f, h * 1.05f, w, h * 0.7f); lineTo(w, h); lineTo(0f, h); close() }, water)
    if (style == MapStyle.STREETS) {
        drawLine(line, Offset(0f, h * 0.35f), Offset(w, h * 0.2f), 5.dp.toPx()); drawLine(line, Offset(w * 0.35f, 0f), Offset(w * 0.5f, h * 0.7f), 4.dp.toPx())
    } else for (i in 1..4) drawCircle(line.copy(alpha = 0.7f), h * 0.16f * i, Offset(w * 0.62f, h * 0.3f), style = Stroke(1.3.dp.toPx()))
}

/** Everything about one way: values, charts, relief, splits, photos, sharing and managing. */
@Composable
private fun TrackDetails(
    scope: kotlinx.coroutines.CoroutineScope, place: Int, info: TrackInfo?, webTrack: WebTrack?, owner: String, active: Boolean, live: Boolean, title: String,
    fixes: List<Fix>, summary: Pair<Double, Double>, speed: Boolean, zones: List<PrivacyZone>, photos: List<WebPhoto>, revision: Int,
    onFollow: () -> Unit, onCut: () -> Unit, onOpen: (WayPrint) -> Unit,
    onFinger: (Double?) -> Unit, onPhoto: (WebPhoto) -> Unit, onChanged: () -> Unit, onRenamed: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    var status by remember(webTrack?.id, info?.id) { mutableStateOf("") }
    var picture by remember { mutableStateOf(false) }
    var hideEnds by remember { mutableStateOf(true) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val moving = computed(0L, fixes) { movingSeconds(fixes) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        KpiTile(Modifier.weight(1f), "In Bewegung", formatDuration(moving))
        KpiTile(Modifier.weight(1f), "Ø Tempo", if (moving > 0) formatSpeed(summary.first / moving) else "–")
    }
    if (!live && summary.first >= 100) OutlinedButton(onFollow, Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Hiking, contentDescription = null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Diesem Weg folgen")
    }
    if (speed && fixes.size > 2) SpeedLegend()
    GelaendeCard(title = "Höhe und Tempo", subtitle = if (live) null else "Zieh mit dem Finger, die Karte zeigt die Stelle.") {
        HeightProfile(fixes, onFinger)
        SpeedProfile(fixes, onFinger)
        small("${formatDate(fixes.first().time)}, ${formatClock(fixes.first().time)} bis ${formatClock(fixes.last().time)} · ${fixes.size} Punkte")
    }
    val relief = computed<Relief?>(null, fixes.takeIf { !live }) { if (live) null else Relief.of(fixes) }
    relief?.let { GelaendeCard(title = "Höhenrelief", subtitle = "Ziehen dreht es.") { ReliefView(it) } }
    SplitCard(fixes)
    if (!live) (info?.id ?: webTrack?.takeIf { !it.collection }?.id)?.let { SameWayCard(it, info == null, fixes, revision, onOpen) }
    val near = remember(photos, fixes) {
        val range = fixes.first().time - 60_000..fixes.last().time + 60_000
        photos.filter { (TrackImport.time(it.taken) ?: 0L) in range }
    }
    if (near.isNotEmpty()) GelaendeCard(title = "Fotos (${near.size})") { PhotoStrip(near, onPhoto) }

    GelaendeCard(title = "Teilen", subtitle = if (zones.isEmpty()) null else "Punkte in deinen Privatzonen werden weggelassen.") {
        Button(modifier = Modifier.fillMaxWidth(), onClick = { picture = true }) { Text("Bild teilen") }
        Chips {
            ExportFormat.entries.forEach { format ->
                OutlinedButton(onClick = {
                    val track = ExportTrack(info?.id ?: webTrack?.id.orEmpty(), title, fixes)
                    if (activity != null) scope.launch { status = share(activity, listOf(track), zones, format) }
                }) { Text(format.title) }
            }
        }
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
    }
    val cuttable by produceState(false, info) { value = info != null && withContext(Dispatchers.IO) { runCatching { Tracks.get(context, owner).trimmable(info) }.getOrDefault(false) } }
    if (!active || place == 1) Chips {
        if (cuttable && fixes.size > 2) TextButton(onClick = onCut) { Text("Kürzen") }
        TextButton(onClick = { renaming = (info?.name ?: webTrack?.name).orEmpty() }) { Text("Umbenennen") }
        TextButton(onClick = { deleting = true }) { Text(if (place == 0) "Vom Gerät löschen" else "Aus Webkonto löschen", color = MaterialTheme.colorScheme.error) }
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
                    val file = ShareImage.file(context, fixes, zones, hideEnds, title, summary.first, moving, summary.second)
                    if (file == null) "Die Strecke ist zu kurz oder liegt ganz in ausgeblendeten Bereichen."
                    else { ShareImage.share(activity!!, file); "" }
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
                val web = webTrack?.id
                scope.launch {
                    status = try {
                        withContext(Dispatchers.IO) {
                            if (info != null) { Tracks.get(context, owner).rename(info.id, name); Background.syncSoon(context) }
                            else if (web != null) Web(context).renameWebTrack(web, name)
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
            val web = webTrack?.id
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) {
                        if (info != null) Tracks.get(context, owner).delete(info.id)
                        else if (web != null) Web(context).deleteWebTrack(web)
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
