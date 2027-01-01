package de.roeber.lh2gpx

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlin.math.*

/** Turns points of a small world around its upright axis and looks at it from above. */
private class Eye(yaw: Float, pitch: Float, val scale: Float, val middle: Offset) {
    private val c = cos(yaw); private val s = sin(yaw)
    private val up = cos(pitch); private val down = sin(pitch)
    /** How far away a place is: greater is further back. */
    fun depth(x: Float, y: Float) = x * s + y * c
    /** Whether a side that looks in this direction can be seen. */
    fun front(x: Float, y: Float) = depth(x, y) < 0
    fun see(x: Float, y: Float, z: Float) = Offset(middle.x + (x * c - y * s) * scale, middle.y - (depth(x, y) * down + z * up) * scale)
}

private fun DrawScope.face(color: Color, a: Offset, b: Offset, c: Offset, d: Offset) {
    val path = Path()
    path.moveTo(a.x, a.y); path.lineTo(b.x, b.y); path.lineTo(c.x, c.y); path.lineTo(d.x, d.y); path.close()
    drawPath(path, color)
}

fun still(context: Context) = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** Turns slowly until somebody touches it, for one round at most. Returns the angle and what a drag does. */
@Composable
private fun turning(key: Any): MutableFloatState {
    val context = LocalContext.current
    val yaw = remember(key) { mutableFloatStateOf(0f) }
    LaunchedEffect(key) {
        if (still(context)) return@LaunchedEffect
        var before = withInfiniteAnimationFrameNanos { it }
        var own = 0f
        while (own < 6.2f) withInfiniteAnimationFrameNanos { t ->
            if (yaw.floatValue != own) own = 9f // turned by hand
            else { own += ((t - before) / 1e9f).coerceAtMost(0.1f) * 0.12f; yaw.floatValue = own }
            before = t
        }
    }
    return yaw
}

/** The way as a band in space. Drag sideways to turn it. */
@Composable
fun ReliefView(relief: Relief) {
    var yaw by turning(relief)
    val intro = remember(relief) { Animatable(0f) }
    LaunchedEffect(relief) { intro.animateTo(1f, tween(1100, easing = FastOutSlowInEasing)) }
    val colors = remember { SPEED_COLORS.map { Color(android.graphics.Color.parseColor(it)) } }
    val plate = MaterialTheme.colorScheme.surfaceVariant
    val lines = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    Canvas(Modifier.fillMaxWidth().height(240.dp)
        .pointerInput(relief) { detectHorizontalDragGestures { change, by -> change.consume(); yaw -= by / size.width * 3.6f } }
        .semantics { contentDescription = "Höhenrelief des Weges, Höhe ${relief.factor}-fach" }) {
        val turn = yaw + 0.5f - (1 - intro.value) * 0.9f
        val eye = Eye(turn, 0.6f, min(size.width * 0.72f, size.height * 1.25f), Offset(size.width / 2, size.height * 0.58f))
        val a = relief.wide / 2 + 0.05f
        val b = relief.deep / 2 + 0.05f
        face(plate, eye.see(-a, -b, 0f), eye.see(a, -b, 0f), eye.see(a, b, 0f), eye.see(-a, b, 0f))
        for (i in 0..6) {
            val x = -a + 2 * a * i / 6
            val y = -b + 2 * b * i / 6
            drawLine(lines, eye.see(x, -b, 0f), eye.see(x, b, 0f))
            drawLine(lines, eye.see(-a, y, 0f), eye.see(a, y, 0f))
        }
        (1 until relief.x.size).filter { relief.joined[it] }.sortedByDescending { eye.depth(relief.x[it], relief.y[it]) + eye.depth(relief.x[it - 1], relief.y[it - 1]) }.forEach { i ->
            val color = colors[relief.band[i]]
            val from = eye.see(relief.x[i - 1], relief.y[i - 1], relief.z[i - 1] * intro.value + 0.006f)
            val to = eye.see(relief.x[i], relief.y[i], relief.z[i] * intro.value + 0.006f)
            face(color.copy(alpha = 0.45f), from, to, eye.see(relief.x[i], relief.y[i], 0f), eye.see(relief.x[i - 1], relief.y[i - 1], 0f))
            drawLine(color, from, to, 2.5.dp.toPx(), StrokeCap.Round)
        }
        listOf(0 to Color(0xFF0F763E), relief.x.lastIndex to Color(0xFFD97706)).forEach { (i, color) ->
            val at = eye.see(relief.x[i], relief.y[i], relief.z[i] * intro.value)
            drawCircle(Color.White, 6.dp.toPx(), at)
            drawCircle(color, 4.5.dp.toPx(), at)
        }
    }
    Text("Höhe ${relief.factor}-fach. Ziehen dreht das Relief.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Every day of a year as a bar: twelve months behind each other, January at the back, 31 days side by side. */
@Composable
fun YearMountains(days: Map<String, DaySum>, year: Int, onDay: (LocalDate) -> Unit) {
    var chosen by remember(year) { mutableStateOf<LocalDate?>(null) }
    var yaw by turning(year)
    val grow = remember(year) { Animatable(0f) }
    LaunchedEffect(year) { grow.animateTo(1f, tween(1000, easing = FastOutSlowInEasing)) }
    val first = LocalDate.of(year, 1, 1)
    val all = remember(days, year) { (0 until first.lengthOfYear()).map { n -> first.plusDays(n.toLong()).let { Bar(it, days[it.toString()]?.metres ?: 0.0) } } }
    val top = remember(all) { all.maxOf { it.metres }.coerceAtLeast(1.0) }
    val green = MaterialTheme.colorScheme.primary
    val ground = MaterialTheme.colorScheme.surfaceVariant
    val tones = listOf(ground, lerp(ground, green, 0.35f), lerp(ground, green, 0.55f), lerp(ground, green, 0.78f), green)
    val mark = MaterialTheme.colorScheme.tertiary
    val names = MaterialTheme.colorScheme.onSurfaceVariant

    fun eye(width: Float, height: Float) = Eye(yaw + 0.35f, 0.62f, width / 39f, Offset(width / 2, height * 0.6f))
    fun tall(bar: Bar) = (sqrt(bar.metres / top) * 9.3).toFloat()

    Canvas(Modifier.fillMaxWidth().aspectRatio(1.25f)
        .pointerInput(all) { detectHorizontalDragGestures { change, by -> change.consume(); yaw += -by / size.width * 3.6f } }
        .pointerInput(all) {
            detectTapGestures { tap ->
                yaw += 0.0001f
                val eye = eye(size.width.toFloat(), size.height.toFloat())
                // The bar whose body is closest to the finger.
                chosen = all.filter { it.metres > 0 }.minByOrNull { bar ->
                    val foot = eye.see(bar.x + 0.5f, bar.y + 0.5f * ROW, 0f); val head = eye.see(bar.x + 0.5f, bar.y + 0.5f * ROW, tall(bar))
                    hypot(tap.x - foot.x, tap.y - tap.y.coerceIn(head.y, foot.y)) + 0.01f * eye.depth(bar.x, bar.y)
                }?.day
            }
        }
        .semantics { contentDescription = "Jahresgebirge $year, ${all.count { it.metres > 0 }} aktive Tage, längster Tag ${formatDistance(top)}" }) {
        val eye = eye(size.width, size.height)
        all.sortedByDescending { eye.depth(it.x + 0.5f, it.y + 0.5f * ROW) }.forEach { bar ->
            val z = tall(bar) * grow.value
            val color = if (bar.day == chosen) mark else tones[DayBook.shade(bar.metres)]
            val l = bar.x + 0.07f; val r = bar.x + 0.93f; val n = bar.y + 0.07f * ROW; val f = bar.y + 0.93f * ROW
            if (z > 0.05f) {
                val side = lerp(color, Color.Black, 0.28f)
                val end = lerp(color, Color.Black, 0.14f)
                if (eye.front(0f, -1f)) face(side, eye.see(l, n, 0f), eye.see(r, n, 0f), eye.see(r, n, z), eye.see(l, n, z))
                else face(side, eye.see(l, f, 0f), eye.see(r, f, 0f), eye.see(r, f, z), eye.see(l, f, z))
                if (eye.front(-1f, 0f)) face(end, eye.see(l, n, 0f), eye.see(l, f, 0f), eye.see(l, f, z), eye.see(l, n, z))
                else face(end, eye.see(r, n, 0f), eye.see(r, f, 0f), eye.see(r, f, z), eye.see(r, n, z))
            }
            face(color, eye.see(l, n, z), eye.see(r, n, z), eye.see(r, f, z), eye.see(l, f, z))
        }
        MONTHS.forEachIndexed { m, name ->
            val at = eye.see(-16.6f, (6 - m - 0.5f) * ROW, 0f)
            text.textSize = 10.sp.toPx(); text.color = names.toArgb()
            drawContext.canvas.nativeCanvas.drawText(name, at.x - text.measureText(name) / 2, at.y + text.textSize / 3, text)
        }
    }
    val day = chosen
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (day == null) "Tippe auf einen Balken. Je höher, desto weiter." else "${formatDay(day.toString())}: ${formatDistance(days[day.toString()]?.metres ?: 0.0)}",
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (day == null) FontWeight.Normal else FontWeight.Bold)
        if (day != null) TextButton(onClick = { onDay(day) }) { Text("Tag öffnen") }
    }
}

private const val ROW = 1.94f
private val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
private class Bar(val day: LocalDate, val metres: Double) {
    val x = day.dayOfMonth - 16.5f
    val y = (6 - day.monthValue) * ROW
}

/** A figure that runs up to its value. Stands still where the phone reduces motion. */
@Composable
fun counted(value: Double): Double {
    val shown = remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(value) {
        val from = shown.doubleValue
        animate(0f, 1f, animationSpec = tween(700, easing = FastOutSlowInEasing)) { v, _ -> shown.doubleValue = if (v >= 1f) value else from + (value - from) * v }
    }
    return shown.doubleValue
}

/** A curve along the way. Dragging shows the value under the finger and tells where it is. */
@Composable
fun WayChart(points: List<Pair<Double, Double>>, color: Color, filled: Boolean, spoken: String, format: (Double) -> String, low: Double? = null, onWay: (Double?) -> Unit) {
    var at by remember(points) { mutableStateOf<Float?>(null) }
    val length = points.last().first
    val bottom = low ?: points.minOf { it.second }
    val span = maxOf(points.maxOf { it.second } - bottom, if (low == null) 10.0 else 0.1)
    fun nearest(share: Float): Pair<Double, Double> = points.minBy { abs(it.first - share * length) }
    fun move(x: Float, width: Int) { val share = (x / width).coerceIn(0f, 1f); at = share; onWay(share * length) }
    val reveal = remember(points) { Animatable(0f) }
    LaunchedEffect(points) { reveal.animateTo(1f, tween(800, easing = FastOutSlowInEasing)) }
    DisposableEffect(points) { onDispose { onWay(null) } }
    Text(at?.let { s -> nearest(s).let { "${format(it.second)} nach ${formatDistance(it.first)}" } } ?: "", style = MaterialTheme.typography.bodySmall,
        fontWeight = if (at == null) FontWeight.Normal else FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(110.dp)
        .pointerInput(points) { detectTapGestures { move(it.x, size.width) } }
        .pointerInput(points) { detectHorizontalDragGestures(onDragStart = { move(it.x, size.width) }) { change, _ -> change.consume(); move(change.position.x, size.width) } }
        .semantics { contentDescription = spoken }) {
        fun place(p: Pair<Double, Double>) = Offset((p.first / length * size.width).toFloat(),
            (size.height - 4 - (p.second - bottom) / span * (size.height - 10) * reveal.value).toFloat())
        val line = Path()
        points.forEachIndexed { i, p -> place(p).let { if (i == 0) line.moveTo(it.x, it.y) else line.lineTo(it.x, it.y) } }
        if (filled) drawPath(Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }, color.copy(alpha = 0.18f))
        drawPath(line, color, style = Stroke(2.dp.toPx()))
        drawLine(color.copy(alpha = 0.3f), Offset(0f, size.height), Offset(size.width, size.height))
        at?.let { s ->
            val spot = place(nearest(s))
            drawLine(color.copy(alpha = 0.6f), Offset(spot.x, 0f), Offset(spot.x, size.height), 1.dp.toPx())
            drawCircle(Color.White, 6.dp.toPx(), spot)
            drawCircle(color, 4.dp.toPx(), spot)
        }
    }
}
