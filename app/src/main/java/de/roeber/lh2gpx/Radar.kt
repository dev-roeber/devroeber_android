package de.roeber.lh2gpx

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs

/** Rain over Germany from the free service of the Deutscher Wetterdienst: one picture per quarter of an hour. */
class Radar(now: Long = System.currentTimeMillis()) {
    val times = (-4..8).map { now / STEP * STEP + it * STEP }
    val frames = mutableStateMapOf<Long, Bitmap>()
    var at by mutableIntStateOf(4)
    var playing by mutableStateOf(false)
    var failed by mutableStateOf(false)
    val shown: Bitmap? get() = frames[times[at]]

    /** Now first, then away from it. The service is slow at times, so a few at once. */
    suspend fun load() = coroutineScope {
        val gate = Semaphore(4)
        times.sortedBy { abs(it - times[4]) }.forEach { time ->
            launch {
                gate.withPermit {
                    val picture = withContext(Dispatchers.IO) { runCatching { fetch(time) }.recoverCatching { fetch(time) }.getOrNull() }
                    if (picture != null) frames[time] = picture else if (time == times[4]) failed = true
                }
            }
        }
    }

    companion object {
        const val STEP = 900_000L
        private const val WIDTH = 500
        private const val HEIGHT = 610
        /** 4.5 to 16 degrees east, 46.8 to 55.6 north, in the metres of the map. */
        private const val BOX = "500938,5909490,1781112,7479196"
        val QUAD: LatLngQuad get() = LatLngQuad(LatLng(55.6, 4.5), LatLng(55.6, 16.0), LatLng(46.8, 16.0), LatLng(46.8, 4.5))

        fun address(time: Long) = "https://maps.dwd.de/geoserver/dwd/wms?service=WMS&version=1.3.0&request=GetMap&layers=dwd:Niederschlagsradar&styles=" +
            "&format=image/png&transparent=true&crs=EPSG:3857&width=$WIDTH&height=$HEIGHT&bbox=$BOX&time=${Instant.ofEpochMilli(time)}"

        private fun fetch(time: Long): Bitmap {
            val conn = URL(address(time)).openConnection() as HttpsURLConnection
            try {
                conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                val raw = checkNotNull(conn.inputStream.use { BitmapFactory.decodeStream(it) })
                val pixels = IntArray(raw.width * raw.height)
                raw.getPixels(pixels, 0, raw.width, 0, 0, raw.width, raw.height)
                for (i in pixels.indices) pixels[i] = clean(pixels[i])
                return Bitmap.createBitmap(pixels, raw.width, raw.height, Bitmap.Config.ARGB_8888)
            } finally { conn.disconnect() }
        }

        /** Takes away the grey outside the radars and the pink line around them. */
        fun clean(pixel: Int): Int {
            val r = pixel shr 16 and 255; val g = pixel shr 8 and 255; val b = pixel and 255
            return if (r == g && g == b || g < 40 && r in 245..253 && b > 245) 0 else pixel
        }
    }
}

@Composable
fun RadarPanel(radar: Radar, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    LaunchedEffect(radar) { radar.load() }
    LaunchedEffect(radar.playing) {
        while (radar.playing) {
            delay(600)
            // Skips what has not arrived yet.
            (1..radar.times.size).map { (radar.at + it) % radar.times.size }.firstOrNull { radar.frames.containsKey(radar.times[it]) }?.let { radar.at = it }
        }
    }
    MapPanel(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledIconButton({ radar.playing = !radar.playing }, enabled = radar.frames.size > 1) { Icon(if (radar.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (radar.playing) "Regen anhalten" else "Regen abspielen") }
            Column(Modifier.weight(1f)) {
                Text("Regen um ${formatClock(radar.times[radar.at])}" + if (radar.at > 4) " (Vorhersage)" else "", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                small(if (radar.shown == null) { if (radar.failed && radar.at == 4) "Keine Verbindung zum Wetterdienst." else "Wird geladen …" } else "Deutscher Wetterdienst, nur Deutschland")
            }
            IconButton(onEnd) { Icon(Icons.Filled.Close, contentDescription = "Regenradar ausschalten") }
        }
        Slider(radar.at.toFloat(), { radar.playing = false; radar.at = Math.round(it) }, Modifier.semantics { contentDescription = "Zeitpunkt des Regens" }, valueRange = 0f..(radar.times.size - 1).toFloat(), steps = radar.times.size - 2)
    }
}
