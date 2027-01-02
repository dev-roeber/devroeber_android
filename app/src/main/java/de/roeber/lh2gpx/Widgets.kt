package de.roeber.lh2gpx

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.SystemClock
import android.os.Build
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.util.concurrent.Executors
import kotlin.math.cos

/** The three widgets of the iOS app. They show sums and a shape, never a place. */
object Widgets {
    private val worker = Executors.newSingleThreadExecutor()
    private val kinds = listOf(RecordingWidget::class.java, DistanceWidget::class.java, LatestWidget::class.java,
        GoalsWidget::class.java, DaysWidget::class.java, MemoryWidget::class.java)
    @Volatile private var lastRun = 0L

    private fun ids(context: Context, kind: Class<*>): IntArray = runCatching {
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, kind))
    }.getOrDefault(IntArray(0))

    /** Cheap when nobody placed a widget. While recording at most twice a minute. */
    fun refresh(context: Context, now: Boolean = true, done: () -> Unit = {}) {
        val app = context.applicationContext
        if (!now && SystemClock.elapsedRealtime() - lastRun < 30_000 || kinds.all { ids(app, it).isEmpty() }) { done(); return }
        lastRun = SystemClock.elapsedRealtime()
        worker.execute {
            runCatching {
                val manager = AppWidgetManager.getInstance(app)
                kinds.forEach { kind -> ids(app, kind).takeIf { it.isNotEmpty() }?.let { manager.updateAppWidget(it, sized(app, kind)) } }
            }
            done()
        }
    }

    private fun open(context: Context, start: Boolean = false) = PendingIntent.getActivity(context, if (start) 11 else 10,
        if (start) Intent().setComponent(ComponentName(context, "${context.packageName}.StartNow")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun act(context: Context, action: String, code: Int) = PendingIntent.getService(context, code,
        Intent(context, Recorder::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    /** From Android 12 on the launcher picks the version that fits the chosen size. */
    private fun sized(context: Context, kind: Class<*>): RemoteViews {
        if (Build.VERSION.SDK_INT < 31) return views(context, kind)
        val full = views(context, kind)
        fun less(vararg gone: Int) = RemoteViews(full).apply { gone.forEach { setViewVisibility(it, View.GONE) } }
        return RemoteViews(mapOf(
            SizeF(100f, 50f) to less(R.id.widget_detail, R.id.widget_image, R.id.widget_buttons),
            SizeF(100f, 104f) to if (kind == RecordingWidget::class.java) less(R.id.widget_detail) else less(R.id.widget_image),
            SizeF(100f, 134f) to less(*(if (kind == RecordingWidget::class.java) intArrayOf(R.id.widget_image) else intArrayOf())),
            SizeF(100f, 190f) to full))
    }

    fun views(context: Context, kind: Class<*>): RemoteViews {
        val out = RemoteViews(context.packageName, R.layout.widget)
        runCatching { Web(context).savedSnapshot() }.onSuccess { Units.miles.value = it.miles }
        out.setOnClickPendingIntent(R.id.widget, open(context))
        fun text(title: String, value: String, detail: String) {
            out.setTextViewText(R.id.widget_title, title)
            out.setTextViewText(R.id.widget_value, value)
            out.setTextViewText(R.id.widget_detail, detail)
        }
        val infos = Tracks.get(context, Web.workspace(context)).infos()
        when (kind) {
            RecordingWidget::class.java -> {
                val running = Session.load(context)
                val info = infos.firstOrNull { it.id == running?.track }
                val held = (running?.paused ?: 0) > 0
                text(if (running == null) "LH2GPX" else if (held) "PAUSIERT" else "AUFNAHME LÄUFT",
                    if (running == null) "Bereit" else formatDistance(info?.metres ?: 0.0),
                    if (running == null) "Tippen zum Starten" else formatDuration(info?.seconds ?: 0) + " · seit ${formatClock(running.started)}")
                out.setViewVisibility(R.id.widget_buttons, View.VISIBLE)
                if (running != null && info != null) Tracks.get(context, running.owner).read(info.id).takeIf { it.size > 1 }?.let { picture(out, shape(it)) }
                if (running == null || !Recorder.active.value) {
                    out.setTextViewText(R.id.widget_first, if (running == null) "Starten" else "Fortsetzen")
                    out.setOnClickPendingIntent(R.id.widget_first, if (running == null) open(context, true) else open(context))
                    out.setViewVisibility(R.id.widget_second, View.GONE)
                } else {
                    out.setTextViewText(R.id.widget_first, if (held) "Weiter" else "Pause")
                    out.setOnClickPendingIntent(R.id.widget_first, act(context, if (held) "continue" else "pause", if (held) 8 else 7))
                    out.setViewVisibility(R.id.widget_second, View.VISIBLE)
                    out.setTextViewText(R.id.widget_second, "Beenden")
                    out.setOnClickPendingIntent(R.id.widget_second, act(context, "stop", 0))
                }
            }
            DistanceWidget::class.java -> {
                val today = LocalDate.now()
                val days = DayBook.days(context)
                text("7 TAGE", formatDistance(DayBook.metres(days, today.minusDays(6), today)),
                    "30 Tage ${formatDistance(DayBook.metres(days, today.minusDays(29), today))}\n${today.year}: ${formatDistance(DayBook.metres(days, LocalDate.of(today.year, 1, 1), today))}")
                val each = days.associate { it.day to it.metres }
                picture(out, bars((6 downTo 0).map { each[today.minusDays(it.toLong()).toString()] ?: 0.0 }))
            }
            GoalsWidget::class.java -> {
                val today = LocalDate.now()
                val days = DayBook.days(context)
                val rows = listOf(Triple("Woche", Goals.WEEK, DayBook.weekStart(today)), Triple("Monat", Goals.MONTH, today.withDayOfMonth(1))).mapNotNull { (title, name, from) ->
                    Goals.read(context, name).takeIf { it > 0 }?.let { Triple(title, DayBook.metres(days, from, today), it) }
                }
                if (rows.isEmpty()) text("ZIELE", "Kein Ziel", "Setze eins unter Statistik, Tage.")
                else {
                    text("ZIELE", rows.joinToString(" · ") { "${(it.second / it.third * 100).toInt()} %" }, rows.joinToString("\n") { "${it.first} ${formatDistance(it.second)} von ${formatDistance(it.third)}" })
                    picture(out, rings(rows.map { it.second / it.third }))
                }
            }
            DaysWidget::class.java -> {
                val first = DayBook.weekStart(LocalDate.now()).minusWeeks(11)
                val each = DayBook.days(context).associate { it.day to it.metres }
                val metres = (0 until 84).map { each[first.plusDays(it.toLong()).toString()] ?: 0.0 }
                text("AKTIVE TAGE", "${metres.count { it > 0 }}", "in den letzten 12 Wochen")
                picture(out, fields(metres))
            }
            MemoryWidget::class.java -> {
                val today = LocalDate.now()
                val then = DayBook.days(context).filter { it.metres >= 300 }.map { LocalDate.parse(it.day) to it.metres }
                    .filter { (day, _) -> day.year < today.year && day.monthValue == today.monthValue && day.dayOfMonth == today.dayOfMonth }.maxByOrNull { it.first }
                if (then == null) text("RÜCKBLICK", "Noch leer", "Kein Weg an diesem Tag in früheren Jahren.")
                else {
                    val years = today.year - then.first.year
                    text("HEUTE VOR " + (Notices.AGO.getOrNull(years) ?: "$years Jahren").uppercase(), formatDistance(then.second), formatDay(then.first.toString()))
                    DayBook.lines(context, then.first).maxByOrNull { it.size }?.let { picture(out, shape(it)) }
                    out.setOnClickPendingIntent(R.id.widget, PendingIntent.getActivity(context, 12, Intent(context, MainActivity::class.java).putExtra("day", then.first.toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                }
            }
            else -> {
                val web = runCatching { Web(context).savedSnapshot().webTracks }.getOrDefault(emptyList())
                val own = infos.firstOrNull { it.finished && it.points > 1 }
                val far = web.firstOrNull { !it.collection }?.takeIf { own == null || it.last > own.last }
                val fixes = if (far != null) Mirror.get(context, Web.workspace(context)).read(far.id) else own?.let { Tracks.get(context, Web.workspace(context)).read(it.id) }.orEmpty()
                if (fixes.size < 2) text("LETZTE STRECKE", "Noch keine", "Starte deine erste Aufnahme.")
                else {
                    val metres = if (far == null) own!!.metres else Summary.of(fixes).metres
                    text((far?.name ?: own?.takeIf { far == null }?.name ?: "Letzte Strecke").uppercase(), formatDistance(metres),
                        "${formatDate(fixes.first().time)} · ${formatDuration(if (far == null) own!!.seconds else (fixes.last().time - fixes.first().time) / 1000)}")
                    picture(out, shape(fixes))
                }
            }
        }
        return out
    }

    private fun picture(out: RemoteViews, bitmap: Bitmap) {
        out.setImageViewBitmap(R.id.widget_image, bitmap)
        out.setViewVisibility(R.id.widget_image, View.VISIBLE)
    }

    private fun bars(values: List<Double>): Bitmap {
        val bitmap = Bitmap.createBitmap(420, 120, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val top = values.max().coerceAtLeast(1.0)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        values.forEachIndexed { i, v ->
            paint.color = if (i == values.lastIndex) 0xFF5CD686.toInt() else 0x99C3F4D0.toInt()
            canvas.drawRoundRect(i * 60f + 8, 120f - maxOf(6.0, v / top * 116).toFloat(), i * 60f + 52, 120f, 8f, 8f, paint)
        }
        return bitmap
    }

    private fun rings(shares: List<Double>): Bitmap {
        val bitmap = Bitmap.createBitmap(420, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 22f; strokeCap = Paint.Cap.ROUND }
        shares.forEachIndexed { i, share ->
            val x = if (shares.size == 1) 210f else 110f + i * 200f
            val box = RectF(x - 82, 18f, x + 82, 182f)
            paint.color = 0x33FFFFFF; canvas.drawArc(box, 0f, 360f, false, paint)
            paint.color = if (share >= 1) 0xFFFBBF24.toInt() else 0xFF5CD686.toInt()
            if (share > 0) canvas.drawArc(box, -90f, (share.coerceAtMost(1.0) * 360).toFloat(), false, paint)
        }
        return bitmap
    }

    /** One column per week, Monday on top, in the four steps of the calendar. */
    private fun fields(metres: List<Double>): Bitmap {
        val bitmap = Bitmap.createBitmap(12 * 36, 7 * 36, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        metres.forEachIndexed { i, m ->
            paint.color = when { m <= 0 -> 0x1FFFFFFF; m < 5_000 -> 0x555CD686; m < 15_000 -> 0x885CD686.toInt(); m < 40_000 -> 0xBB5CD686.toInt(); else -> 0xFF5CD686.toInt() }
            val x = i / 7 * 36f; val y = i % 7 * 36f
            canvas.drawRoundRect(x + 3, y + 3, x + 33, y + 33, 7f, 7f, paint)
        }
        return bitmap
    }

    fun shape(fixes: List<Fix>): Bitmap {
        val bitmap = Bitmap.createBitmap(420, 240, Bitmap.Config.ARGB_8888)
        val east = cos(Math.toRadians(fixes.first().lat))
        val left = fixes.minOf { it.lon } * east
        val top = fixes.maxOf { it.lat }
        val wide = (fixes.maxOf { it.lon } * east - left).coerceAtLeast(1e-5)
        val high = (top - fixes.minOf { it.lat }).coerceAtLeast(1e-5)
        val scale = minOf(396 / wide, 216 / high)
        val path = Path()
        splitFixes(fixes).forEach { part -> simplify(part, 15.0, 100).forEachIndexed { i, f ->
            val x = ((f.lon * east - left) * scale + (420 - wide * scale) / 2).toFloat()
            val y = ((top - f.lat) * scale + (240 - high * scale) / 2).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        } }
        Canvas(bitmap).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = 0xFF5CD686.toInt()
        })
        return bitmap
    }
}

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Widgets.refresh(context) { pending?.finish() }
    }
}
class RecordingWidget : BaseWidget()
class DistanceWidget : BaseWidget()
class LatestWidget : BaseWidget()
class GoalsWidget : BaseWidget()
class DaysWidget : BaseWidget()
class MemoryWidget : BaseWidget()
