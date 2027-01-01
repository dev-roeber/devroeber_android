package de.roeber.lh2gpx

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.*
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.snapshotter.MapSnapshot
import org.maplibre.android.snapshotter.MapSnapshotter
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.*

/** A picture of one track with its figures, 1080 by 1350 like in the iOS app. */
object ShareImage {
    const val WIDTH = 1080
    const val HEIGHT = 1350
    private const val MAP = 1010
    private const val EDGE = 90.0
    private const val HIDE = 200.0

    /** What may be seen: nothing inside privacy zones and, if wanted, nothing around start and end. */
    fun visible(fixes: List<Fix>, zones: List<PrivacyZone>, hideEnds: Boolean): List<List<Fix>> {
        val ends = if (!hideEnds || fixes.isEmpty()) emptyList() else
            listOf(fixes.first(), fixes.last()).map { PrivacyZone("", it.lat, it.lon, HIDE) }
        return TrackExport.sections(fixes, zones + ends).filter { it.size > 1 }
    }

    private fun y(lat: Double) = ln(tan(Math.PI / 4 + Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2))
    private fun lat(y: Double) = Math.toDegrees(2 * atan(exp(y)) - Math.PI / 2)

    /** The section of the world that the picture shows, in Mercator units: left, top, size of one pixel. */
    private fun frame(points: List<Fix>): DoubleArray {
        val left = Math.toRadians(points.minOf { it.lon })
        val right = Math.toRadians(points.maxOf { it.lon })
        val top = y(points.maxOf { it.lat })
        val bottom = y(points.minOf { it.lat })
        val pixel = maxOf((right - left) / (WIDTH - 2 * EDGE), (top - bottom) / (MAP - 2 * EDGE), 2e-7)
        return doubleArrayOf((left + right) / 2 - pixel * WIDTH / 2, (top + bottom) / 2 + pixel * MAP / 2, pixel)
    }

    private suspend fun ground(context: Context, frame: DoubleArray): Bitmap? = withTimeoutOrNull(12_000) {
        suspendCancellableCoroutine { go ->
            try {
                MapLibre.getInstance(context)
                val (left, top, pixel) = frame
                val options = MapSnapshotter.Options(WIDTH / 2, MAP / 2).withPixelRatio(2f).withLogo(false)
                    .withStyleBuilder(MapData.ground(MapStyle.STREETS, false))
                    .withRegion(LatLngBounds.from(lat(top), Math.toDegrees(left + pixel * WIDTH), lat(top - pixel * MAP), Math.toDegrees(left)))
                val shooter = MapSnapshotter(context, options)
                go.invokeOnCancellation { runCatching { shooter.cancel() } }
                shooter.start({ shot: MapSnapshot ->
                    // The map may show a little more than asked for; the own line follows the picture.
                    val a = shot.pixelForLatLng(LatLng(lat(top), Math.toDegrees(left)))
                    val b = shot.pixelForLatLng(LatLng(lat(top - pixel * MAP), Math.toDegrees(left + pixel * WIDTH)))
                    val scale = shot.bitmap.width / (WIDTH / 2f)
                    val src = Rect((a.x * scale).roundToInt(), (a.y * scale).roundToInt(), (b.x * scale).roundToInt(), (b.y * scale).roundToInt())
                    val out = Bitmap.createBitmap(WIDTH, MAP, Bitmap.Config.ARGB_8888)
                    Canvas(out).apply { drawColor(0xFFE8EEE9.toInt()); drawBitmap(shot.bitmap, src, Rect(0, 0, WIDTH, MAP), Paint(Paint.FILTER_BITMAP_FLAG)) }
                    if (go.isActive) go.resume(out)
                }, { if (go.isActive) go.resume(null) })
            } catch (_: Throwable) { if (go.isActive) go.resume(null) }
        }
    }

    fun draw(ground: Bitmap?, parts: List<List<Fix>>, title: String, date: String, figures: List<Pair<String, String>>): Bitmap {
        val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawColor(0xFFE8EEE9.toInt())
        ground?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val (left, top, pixel) = frame(parts.flatten())
        val path = Path()
        parts.forEach { part -> simplify(part).forEachIndexed { i, f ->
            val px = ((Math.toRadians(f.lon) - left) / pixel).toFloat()
            val py = ((top - y(f.lat)) / pixel).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        } }
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        canvas.save()
        canvas.clipRect(0, 0, WIDTH, MAP)
        canvas.drawPath(path, pen.apply { color = Color.WHITE; strokeWidth = 18f })
        canvas.drawPath(path, pen.apply { color = 0xFF0F763E.toInt(); strokeWidth = 11f })
        canvas.restore()

        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        fun write(s: String, x: Float, y: Float, size: Float, tone: Int, bold: Boolean = false, width: Float = WIDTH - 2 * x) {
            text.color = tone; text.textSize = size; text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val fits = text.breakText(s, true, width, null)
            canvas.drawText(if (fits < s.length) s.take((fits - 1).coerceAtLeast(0)) + "…" else s, x, y, text)
        }
        if (ground != null) write("© OpenStreetMap · OpenFreeMap", 16f, MAP - 14f, 20f, 0xCC33413A.toInt())
        canvas.drawRect(0f, MAP.toFloat(), WIDTH.toFloat(), HEIGHT.toFloat(), Paint().apply { color = 0xFF0B3D24.toInt() })
        write(title, 56f, MAP + 84f, 52f, Color.WHITE, true)
        write("$date · LH2GPX", 56f, MAP + 134f, 30f, 0xFFC3F4D0.toInt())
        val step = (WIDTH - 112f) / figures.size
        figures.forEachIndexed { i, (label, value) ->
            write(value, 56f + i * step, MAP + 232f, 46f, Color.WHITE, true, step - 12)
            write(label, 56f + i * step, MAP + 280f, 28f, 0xFFC3F4D0.toInt(), width = step - 12)
        }
        return picture
    }

    /** Returns null when nothing may be shown. */
    suspend fun file(context: Context, fixes: List<Fix>, zones: List<PrivacyZone>, hideEnds: Boolean, title: String,
                     metres: Double, seconds: Long, climb: Double): File? {
        val parts = withContext(Dispatchers.Default) { visible(fixes, zones, hideEnds) }
        if (parts.isEmpty()) return null
        val ground = withContext(Dispatchers.Main) { ground(context, frame(parts.flatten())) }
        return withContext(Dispatchers.IO) {
            val figures = listOf("Strecke" to formatDistance(metres), "In Bewegung" to formatDuration(seconds), "Aufstieg" to formatHeight(climb))
            val picture = draw(ground, parts, title, formatDate(fixes.first().time), figures)
            val folder = File(context.cacheDir, "exports").apply { mkdirs() }
            File(folder, "LH2GPX-Strecke.png").also { file -> file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }

    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", uri) }, "Bild teilen"))
    }
}
