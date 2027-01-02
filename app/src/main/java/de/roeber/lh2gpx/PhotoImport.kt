package de.roeber.lh2gpx

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A picture in the library of the phone that knows its place. */
data class LibraryPhoto(val id: Long, val taken: Long, val lat: Double, val lon: Double) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
}

/** Finds photos with a place. Nothing leaves the phone before the owner confirms. */
object Library {
    const val MOST = 200

    val permissions: Array<String> get() = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.ACCESS_MEDIA_LOCATION)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION)
        Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Access to some chosen pictures is enough; without the location permission Android hides the place. */
    fun permitted(context: Context): Boolean {
        fun has(name: String) = ContextCompat.checkSelfPermission(context, name) == PackageManager.PERMISSION_GRANTED
        return permissions.filter { it != Manifest.permission.ACCESS_MEDIA_LOCATION }.any(::has) && (Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_MEDIA_LOCATION))
    }

    private fun prefs(context: Context) = context.getSharedPreferences("library-" + Web.workspace(context), Context.MODE_PRIVATE)
    fun taken(context: Context): Set<String> = prefs(context).getStringSet("done", emptySet()).orEmpty()
    fun done(context: Context, id: Long) { prefs(context).edit().putStringSet("done", taken(context) + "$id").apply() }

    /** Already in the account: same moment within two seconds, same place. */
    fun known(photo: LibraryPhoto, account: List<WebPhoto>) = account.any { w ->
        w.lat != null && w.lon != null && TrackImport.time(w.taken)?.let { kotlin.math.abs(it - photo.taken) <= 2_000 } == true && haversineMetres(w.lat, w.lon, photo.lat, photo.lon) <= 50
    }

    /** Within 500 metres of a way of the same day. */
    fun along(photo: LibraryPhoto, ways: List<List<Fix>>) = ways.any { way -> way.zipWithNext().any { (a, b) -> metresToLine(photo.lat, photo.lon, a, b) <= 500 } }

    /** Newest first. Each one is opened for its place, so they come one by one. */
    suspend fun find(context: Context, from: Long, until: Long, each: suspend (LibraryPhoto) -> Unit) = withContext(Dispatchers.IO) {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val rows = context.contentResolver.query(images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN),
            "${MediaStore.Images.Media.DATE_TAKEN}>=? AND ${MediaStore.Images.Media.DATE_TAKEN}<?", arrayOf("${maxOf(from, 1)}", "$until"), "${MediaStore.Images.Media.DATE_TAKEN} DESC")
            ?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to c.getLong(1)) } }.orEmpty()
        for ((id, taken) in rows) {
            ensureActive()
            var uri = ContentUris.withAppendedId(images, id)
            if (Build.VERSION.SDK_INT >= 29) uri = MediaStore.setRequireOriginal(uri)
            val place = runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it).latLong } }.getOrNull() ?: continue
            if (place[0] != 0.0 || place[1] != 0.0) each(LibraryPhoto(id, taken, place[0], place[1]))
        }
    }

    @Suppress("DEPRECATION")
    fun thumb(context: Context, photo: LibraryPhoto): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(photo.uri, Size(320, 320), null)
        else MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, photo.id, MediaStore.Images.Thumbnails.MINI_KIND, null)
    }.getOrNull()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoImport(title: String, from: Long, until: Long, account: List<WebPhoto>, zones: List<PrivacyZone>, onClose: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(Library.permitted(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = Library.permitted(context) }
    var nearby by remember { mutableStateOf(true) }
    val all = remember { mutableStateListOf<Pair<LibraryPhoto, Boolean>>() }
    var hidden by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(true) }
    val chosen = remember { mutableStateListOf<Long>() }
    var confirm by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf<Int?>(null) }
    var note by remember { mutableStateOf("") }
    val shown = all.filter { !nearby || it.second }.map { it.first }

    LaunchedEffect(allowed) {
        if (!allowed) { ask.launch(Library.permissions); return@LaunchedEffect }
        all.clear(); hidden = 0; searching = true
        val done = Library.taken(context)
        var day: LocalDate? = null
        var ways = emptyList<List<Fix>>()
        runCatching { Library.find(context, from, until) { photo ->
            if ("${photo.id}" in done || Library.known(photo, account)) return@find
            val zone = zones.any { haversineMetres(it.lat, it.lon, photo.lat, photo.lon) <= it.radiusMetres }
            val date = Instant.ofEpochMilli(photo.taken).atZone(ZoneId.systemDefault()).toLocalDate()
            if (date != day) { day = date; ways = DayBook.lines(context, date) }
            val near = Library.along(photo, ways)
            withContext(Dispatchers.Main) { if (zone) hidden++ else all.add(photo to near) }
        } }
        searching = false
    }
    fun send() {
        val photos = shown.filter { it.id in chosen }
        sent = 0
        scope.launch {
            val web = Web(context)
            var broken = 0
            try {
                withContext(Dispatchers.IO) {
                    check(!web.wlanOnly() || web.isWifiConnected()) { "Nur im WLAN aktiviert." }
                    photos.forEach { photo ->
                        val ready = PhotoHelper.prepare(context, photo.uri)
                        if (ready == null) { broken++; withContext(Dispatchers.Main) { chosen.remove(photo.id) }; return@forEach }
                        web.uploadPhoto(ready.jpeg, Instant.ofEpochMilli(photo.taken).toString(), photo.lat, photo.lon, "")
                        Library.done(context, photo.id)
                        withContext(Dispatchers.Main) { chosen.remove(photo.id); all.removeAll { it.first.id == photo.id }; sent = (sent ?: 0) + 1 }
                    }
                    web.syncSnapshot()
                }
                val good = photos.size - broken
                note = (if (good == 1) "1 Foto übernommen." else "$good Fotos übernommen.") + if (broken > 0) " $broken nicht lesbar." else ""
            } catch (e: WebError) { note = formatApiError(e.status)
            } catch (e: IllegalStateException) { note = e.message.orEmpty()
            } catch (_: java.io.IOException) { note = "Keine Verbindung. Der Rest bleibt ausgewählt." }
            sent = null
            onDone()
        }
    }
    ModalBottomSheet({ if (sent == null) onClose() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { sent == null }), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Fotos aus Mediathek", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (!allowed) {
                small("Dafür braucht die App Zugriff auf Fotos und ihren Aufnahmeort. Eine Auswahl reicht.")
                Button({ ask.launch(Library.permissions) }, Modifier.fillMaxWidth()) { Text("Zugriff erlauben") }
                return@Column
            }
            small("$title. Gezeigt werden nur Fotos mit Aufnahmeort, die noch nicht im Webkonto sind.")
            SwitchRow("Nur an meinen Wegen", "Vom selben Tag, höchstens 500 m entfernt.", nearby, sent == null) { nearby = it; chosen.clear() }
            if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (shown.isEmpty()) small("Keine passenden Fotos gefunden.")
            if (hidden > 0) small(if (hidden == 1) "1 Foto in Privatzonen ausgelassen" else "$hidden Fotos in Privatzonen ausgelassen")
            LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(shown, key = { it.id }) { photo ->
                    val on = photo.id in chosen
                    val picture by produceState<Bitmap?>(null, photo.id) { value = withContext(Dispatchers.IO) { Library.thumb(context, photo) } }
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(enabled = sent == null) { if (on) chosen.remove(photo.id) else if (chosen.size < Library.MOST) chosen.add(photo.id) }) {
                        picture?.let { Image(it.asImageBitmap(), contentDescription = "Foto vom ${formatDate(photo.taken)}", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        Text(formatDate(photo.taken), Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
                        if (on) Icon(Icons.Filled.CheckCircle, contentDescription = "Ausgewählt", Modifier.align(Alignment.TopEnd).padding(4.dp).background(Color.White, RoundedCornerShape(50)), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodyMedium)
            sent?.let { n -> LinearProgressIndicator({ n.toFloat() / (n + chosen.size).coerceAtLeast(1) }, Modifier.fillMaxWidth()); small("Wird übertragen, bitte geöffnet lassen.") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ chosen.clear(); chosen.addAll(shown.take(Library.MOST).map { it.id }) }, enabled = sent == null && shown.isNotEmpty()) { Text(if (shown.size > Library.MOST) "Neueste ${Library.MOST}" else "Alle auswählen") }
                Spacer(Modifier.weight(1f))
                Button({ confirm = true }, enabled = sent == null && chosen.isNotEmpty()) { Text(if (chosen.size == 1) "1 Foto übernehmen" else "${chosen.size} Fotos übernehmen") }
            }
        }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("In dein Webkonto übernehmen?") },
        text = { Text("Diese Fotos gehen verkleinert, mit Zeit und Ort, in dein Webkonto. Die Originale bleiben unverändert.") },
        confirmButton = { Button({ confirm = false; send() }) { Text("Übernehmen") } }, dismissButton = { TextButton({ confirm = false }) { Text("Abbrechen") } })
}
