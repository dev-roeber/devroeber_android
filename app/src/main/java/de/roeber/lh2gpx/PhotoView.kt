package de.roeber.lh2gpx

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private val pictures = object : LruCache<String, ImageBitmap>(48 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
}
private val loading = Semaphore(3)

/** A picture of the web account, small in lists and large on request. */
@Composable
fun AccountPhoto(id: String, edge: Int, modifier: Modifier, scale: ContentScale = ContentScale.Crop, label: String = "Foto") {
    val context = LocalContext.current.applicationContext
    var failed by remember(id) { mutableStateOf(false) }
    val picture by produceState(pictures.get("$id:$edge"), id, edge) {
        if (value != null) return@produceState
        value = loading.withPermit {
            withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = Web(context).photo(id)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= edge) sample *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
                }.getOrNull()
            }
        }?.also { pictures.put("$id:$edge", it) }
        failed = value == null
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val shown = picture
        when {
            shown != null -> Image(shown, contentDescription = label, Modifier.fillMaxSize(), contentScale = scale)
            failed -> Text("Nicht geladen", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
fun PhotoDialog(photo: WebPhoto, onDelete: (() -> Unit)?, onClose: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(photo.name.ifBlank { "Foto" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AccountPhoto(photo.id, 1600, Modifier.fillMaxWidth().height(320.dp), ContentScale.Fit)
                Text(TrackImport.time(photo.taken)?.let { "Aufgenommen am ${formatDate(it)}, ${formatClock(it)}" } ?: photo.taken,
                    style = MaterialTheme.typography.bodySmall)
                if (photo.lat == null) Text("Ohne Ort auf der Karte.", style = MaterialTheme.typography.bodySmall)
                if (sure) Text("Das Foto wird auf dem Server und allen Geräten gelöscht.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Schließen") } },
        dismissButton = onDelete?.let { delete -> {
            TextButton(onClick = { if (sure) delete() else sure = true }) {
                Text(if (sure) "Endgültig löschen" else "Löschen", color = MaterialTheme.colorScheme.error)
            }
        } }
    )
}
