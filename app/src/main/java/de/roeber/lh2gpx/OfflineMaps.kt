package de.roeber.lh2gpx

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.*
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.tan

/** Street maps for places without a signal. Only OpenFreeMap allows whole areas to be stored. */
object OfflineMaps {
    const val MOST = 4_000
    private const val MAX_ZOOM = 14
    /** Map data of one tile on average, measured over town and country. */
    private const val TILE_BYTES = 45_000L
    private val STYLES = listOf("liberty", "dark")

    /** One stored area: the same place in the light and in the dark map, which share their data. */
    class Area(val group: String, val name: String, val regions: List<OfflineRegion>, val bytes: Long, val share: Float, val complete: Boolean)

    fun tiles(box: LatLngBounds): Long = (0..MAX_ZOOM).sumOf { z ->
        val n = 1L shl z
        fun x(lon: Double) = ((lon + 180) / 360 * n).toLong().coerceIn(0, n - 1)
        fun y(lat: Double) = ((1 - ln(tan(PI / 4 + Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2)) / PI) / 2 * n).toLong().coerceIn(0, n - 1)
        (x(box.longitudeEast) - x(box.longitudeWest) + 1) * (y(box.latitudeSouth) - y(box.latitudeNorth) + 1)
    }
    fun bytes(box: LatLngBounds) = tiles(box) * TILE_BYTES

    fun size(bytes: Long) = if (bytes < 1_000_000) "unter 1 MB" else "${bytes / 1_000_000} MB"

    private fun manager(context: Context): OfflineManager { MapLibre.getInstance(context); return OfflineManager.getInstance(context) }

    /** Keeps more of what was looked at anyway. */
    fun widen(context: Context) = runCatching { manager(context).setMaximumAmbientCacheSize(150L * 1024 * 1024, null) }

    fun list(context: Context, done: (List<Area>) -> Unit) = runCatching {
        manager(context).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onError(error: String) = done(emptyList())
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val regions = offlineRegions.orEmpty()
                if (regions.isEmpty()) return done(emptyList())
                val states = HashMap<OfflineRegion, OfflineRegionStatus?>()
                fun ready() {
                    if (states.size < regions.size) return
                    done(regions.groupBy { data(it).optString("group") }.map { (group, all) ->
                        val known = all.mapNotNull { states[it] }
                        Area(group, data(all.first()).optString("name"), all, known.maxOfOrNull { it.completedResourceSize } ?: 0,
                            if (known.isEmpty()) 0f else known.map { if (it.requiredResourceCount > 0) it.completedResourceCount.toFloat() / it.requiredResourceCount else 0f }.average().toFloat(),
                            known.size == all.size && known.all { it.isComplete })
                    }.sortedBy { it.name })
                }
                regions.forEach { region -> region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                    override fun onStatus(status: OfflineRegionStatus?) { states[region] = status; ready() }
                    override fun onError(error: String?) { states[region] = null; ready() }
                }) }
            }
        })
    }.onFailure { done(emptyList()) }

    private fun data(region: OfflineRegion) = runCatching { JSONObject(String(region.metadata)) }.getOrDefault(JSONObject())

    fun save(context: Context, name: String, box: LatLngBounds, failed: () -> Unit, changed: () -> Unit) {
        val data = JSONObject().put("group", java.util.UUID.randomUUID().toString()).put("name", name).toString().toByteArray()
        STYLES.forEach { style ->
            runCatching {
                manager(context).createOfflineRegion(OfflineTilePyramidRegionDefinition(MapData.FREE + style, box, 0.0, MAX_ZOOM.toDouble(), context.resources.displayMetrics.density), data,
                    object : OfflineManager.CreateOfflineRegionCallback {
                        override fun onCreate(offlineRegion: OfflineRegion) { resume(offlineRegion); changed() }
                        override fun onError(error: String) = failed()
                    })
            }.onFailure { failed() }
        }
    }

    fun resume(region: OfflineRegion) = region.setDownloadState(OfflineRegion.STATE_ACTIVE)

    fun delete(area: Area, changed: () -> Unit) = area.regions.forEach { region ->
        region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        region.delete(object : OfflineRegion.OfflineRegionDeleteCallback { override fun onDelete() = changed(); override fun onError(error: String) = changed() })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineSheet(box: LatLngBounds?, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var areas by remember { mutableStateOf<List<OfflineMaps.Area>?>(null) }
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    // Fresh numbers every second while something loads. Closing the app interrupts a download; it goes on here.
    LaunchedEffect(tick) {
        val resumed = HashSet<String>()
        while (true) {
            OfflineMaps.list(context) { all -> areas = all; all.filter { !it.complete && resumed.add(it.group) }.forEach { a -> a.regions.forEach(OfflineMaps::resume) } }
            kotlinx.coroutines.delay(if (areas?.all { it.complete } == true) 10_000 else 1_000)
        }
    }
    val count = remember(box) { box?.let(OfflineMaps::tiles) ?: 0 }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Karten offline", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            small("Speichert die Straßenkarte des sichtbaren Ausschnitts. Sie funktioniert dann ohne Netz.")
            if (box == null) small("Öffne zuerst die Karte.")
            else if (count > OfflineMaps.MOST) small("Der Ausschnitt ist zu groß. Zoome näher heran.")
            else {
                OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name, zum Beispiel Harz") }, shape = RoundedCornerShape(14.dp))
                Button({
                    OfflineMaps.save(context, name.trim().ifEmpty { "Karte vom ${formatDate(System.currentTimeMillis())}" }, box, { note = "Speichern hat nicht geklappt." }) { tick++ }
                    name = ""; note = "Lädt im Hintergrund, solange die App offen ist."
                }, Modifier.fillMaxWidth()) { Text("Ausschnitt speichern, etwa ${OfflineMaps.size(OfflineMaps.bytes(box))}") }
            }
            if (note.isNotEmpty()) small(note)
            areas?.forEach { area ->
                Surface(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(area.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            small(if (area.complete) "Gespeichert, ${OfflineMaps.size(area.bytes)}" else "Lädt, ${(area.share * 100).toInt()} %")
                            if (!area.complete) LinearProgressIndicator({ area.share }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        }
                        IconButton({ OfflineMaps.delete(area) { tick++ } }) { Icon(Icons.Filled.Delete, contentDescription = "Karte löschen") }
                    }
                }
            }
        }
    }
}
