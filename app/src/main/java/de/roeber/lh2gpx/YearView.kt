package de.roeber.lh2gpx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** One year in figures. [sums] holds the metres from January 1st up to every day, 366 entries; a running year ends today. */
class YearBook(val year: Int, val metres: Double, val days: Int, val longest: DaySum, val months: List<Double>, val climb: Double, val sums: List<Double>, /** The year before up to the same day. */ val before: Double?, val beforeSums: List<Double>) {
    val best get() = months.indices.maxBy { months[it] }

    companion object {
        /** The running year has little to tell in January. */
        fun first(years: List<Int>, today: LocalDate): Int = years.firstOrNull { it != today.year || today.dayOfYear > 30 } ?: years.first()

        private fun sums(days: List<DaySum>, year: Int, until: Int): List<Double> {
            val per = DoubleArray(until)
            days.forEach { if (it.date.year == year && it.date.dayOfYear <= until) per[it.date.dayOfYear - 1] += it.metres }
            return per.runningReduce(Double::plus)
        }

        fun of(all: List<DaySum>, year: Int, today: LocalDate = LocalDate.now()): YearBook? {
            val own = all.filter { it.date.year == year && it.metres > 0 }
            if (own.isEmpty()) return null
            val until = if (year == today.year) today.dayOfYear else LocalDate.of(year, 12, 31).dayOfYear
            val earlier = all.filter { it.date.year == year - 1 && it.metres > 0 }
            val whole = if (earlier.isEmpty()) emptyList() else sums(earlier, year - 1, LocalDate.of(year - 1, 12, 31).dayOfYear)
            return YearBook(year, own.sumOf { it.metres }, own.count { it.metres >= 300 }, own.maxBy { it.metres }, (1..12).map { m -> own.filter { it.date.monthValue == m }.sumOf { it.metres } },
                own.sumOf { it.climb }, sums(own, year, until), if (whole.isEmpty()) null else if (year == today.year) whole[minOf(until, whole.size) - 1] else whole.last(), whole)
        }
    }
}

private fun against(book: YearBook): String? = book.before?.let {
    val more = book.metres - it
    "${formatDistance(kotlin.math.abs(more))} ${if (more >= 0) "mehr" else "weniger"} als ${book.year - 1}" + if (book.year == LocalDate.now().year) " bis zum selben Tag." else "."
}

@Composable
fun YearCard(all: List<DaySum>, years: List<Int>, year: Int, onYear: (Int) -> Unit, onDay: (LocalDate) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    val book = computed<YearBook?>(null, all, year) { YearBook.of(all, year) }
    GelaendeCard(title = "Dein Jahr") {
        if (years.size > 1) Chips { years.forEach { y -> FilterChip(selected = year == y, onClick = { onYear(y) }, label = { Text("$y") }) } }
        if (book == null) return@GelaendeCard
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            KpiTile(Modifier.weight(1f), "Strecke", formatDistance(book.metres))
            KpiTile(Modifier.weight(1f), "Aktive Tage", book.days.toString())
        }
        against(book)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        YearCurve(book)
        DetailRow("Stärkster Monat", "${MONTHS[book.best]}, ${formatDistance(book.months[book.best])}")
        DetailRow("Längster Tag", "${formatDay(book.longest.day)}, ${formatDistance(book.longest.metres)}")
        if (book.climb > 0) DetailRow("Aufstieg", formatHeight(book.climb))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({
                note = ""
                scope.launch {
                    runCatching { ShareImage.share(activity!!, withContext(Dispatchers.IO) { YearPicture.file(context, book) }) }.onFailure { note = "Das Bild konnte nicht erstellt werden." }
                }
            }) { Text("Bild teilen") }
            TextButton({ onDay(book.longest.date) }) { Text("Längster Tag") }
        }
        if (note.isNotEmpty()) small(note)
    }
}

/** Metres since January, with the year before as a dashed line. */
@Composable
private fun YearCurve(book: YearBook) {
    val color = MaterialTheme.colorScheme.primary
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    val top = maxOf(book.sums.last(), book.beforeSums.lastOrNull() ?: 0.0).coerceAtLeast(1.0)
    Canvas(Modifier.fillMaxWidth().height(130.dp).semantics { contentDescription = "Verlauf ${book.year}, ${formatDistance(book.metres)}" }) {
        fun path(sums: List<Double>) = Path().apply { sums.forEachIndexed { i, v -> val x = size.width * i / 365f; val y = size.height * (1 - (v / top).toFloat()); if (i == 0) moveTo(x, y) else lineTo(x, y) } }
        for (i in 0..3) drawLine(faint.copy(alpha = 0.2f), Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3))
        if (book.beforeSums.isNotEmpty()) drawPath(path(book.beforeSums), faint, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f))))
        drawPath(path(book.sums), color, style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { small("Januar"); if (book.beforeSums.isNotEmpty()) small("Gestrichelt: ${book.year - 1}"); small("Dezember") }
}

/** The year as a picture, 1080 by 1350. Names no places. */
object YearPicture {
    fun draw(book: YearBook): Bitmap {
        val picture = Bitmap.createBitmap(ShareImage.WIDTH, ShareImage.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(picture)
        canvas.drawColor(0xFF0B3D24.toInt())
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = 0x14FFFFFF }
        for (i in 1..9) canvas.drawCircle(980f, 120f, i * 130f, pen)
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        fun write(s: String, x: Float, y: Float, size: Float, tone: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) {
            text.color = tone; text.textSize = size; text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val room = ShareImage.WIDTH - x - 40
            if (text.measureText(s) > room) text.textSize = size * room / text.measureText(s)
            canvas.drawText(s, x, y, text)
        }
        val soft = 0xFFC3F4D0.toInt()
        write("Mein Jahr ${book.year}", 72f, 170f, 78f, bold = true)
        write(formatDistance(book.metres), 72f, 360f, 150f, 0xFF7BE3A1.toInt(), true)
        write("an ${book.days} aktiven Tagen", 72f, 425f, 44f, soft)
        val high = book.months.max().coerceAtLeast(1.0)
        book.months.forEachIndexed { i, v ->
            val x = 72f + i * 79f
            val h = (v / high * 330).toFloat().coerceAtLeast(6f)
            canvas.drawRoundRect(x, 880 - h, x + 56, 880f, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (i == book.best) 0xFFFBBF24.toInt() else 0xFF2FA866.toInt() })
            write(MONTHS[i].take(1), x + 18, 930f, 32f, soft)
        }
        listOf("Längster Tag" to formatDistance(book.longest.metres), "Stärkster Monat" to "${MONTHS[book.best]}, ${formatDistance(book.months[book.best])}", "Aufstieg" to formatHeight(book.climb))
            .forEachIndexed { i, (label, value) -> write(label, 72f, 1040f + i * 76, 38f, soft); write(value, 460f, 1040f + i * 76, 44f, bold = true) }
        write("LH2GPX", 72f, 1300f, 34f, soft, true)
        return picture
    }

    fun file(context: Context, book: YearBook): File = File(File(context.cacheDir, "exports").apply { mkdirs() }, "LH2GPX-${book.year}.png").also { f -> f.outputStream().use { draw(book).compress(Bitmap.CompressFormat.PNG, 100, it) } }
}
