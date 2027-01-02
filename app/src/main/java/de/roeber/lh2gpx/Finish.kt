package de.roeber.lh2gpx

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The time of day, every second. Stands still while nobody looks, so a recording in the pocket costs nothing here. */
@Composable
fun clock(runs: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(runs, owner) {
        if (runs) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { now = System.currentTimeMillis(); delay(1000 - now % 1000) } }
    }
    return now
}

/** What a recording that has just ended brought. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinishSheet(info: TrackInfo, owner: String, onClose: (name: String) -> Unit, onMap: (name: String) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var name by remember(info.id) { mutableStateOf(info.name.orEmpty()) }
    val fixes by produceState(emptyList<Fix>(), info.id) { value = withContext(Dispatchers.IO) { runCatching { Tracks.get(context, owner).read(info.id) }.getOrDefault(emptyList()) } }
    val live by produceState(false, info.id) { value = withContext(Dispatchers.IO) { runCatching { Tracks.get(context, owner).sentLive(info.id) }.getOrDefault(false) } }
    var sure by remember(info.id) { mutableStateOf(false) }
    val short = info.metres < 50
    ModalBottomSheet(onDismissRequest = { onClose(name) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column {
                Text(if (short) "Kaum Strecke" else "Geschafft!", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                small(if (short) "Behalten oder löschen?" else "${formatDate(info.started)}, ${formatClock(info.started)} bis ${formatClock(info.last)}")
            }
            if (!short) DrawnWay(fixes)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                KpiTile(Modifier.weight(1f), "Strecke", formatDistance(counted(info.metres)))
                KpiTile(Modifier.weight(1f), "Aufstieg", formatHeight(counted(info.climb)))
            }
            KpiTile(Modifier.fillMaxWidth(), "In Bewegung", formatDuration(computed(0L, fixes) { movingSeconds(fixes) }))
            if (!short) OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name, wenn du magst") }, shape = RoundedCornerShape(14.dp))
            if (live) small("Live gesendet. Löschen betrifft nur dieses Gerät, im Webkonto bleibt sie.")
            else if (info.uploaded > 0) small("Schon im Webkonto gesichert. Löschen betrifft nur dieses Gerät.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { if (short || sure) onDelete() else sure = true }) { Text(if (sure) "Wirklich löschen" else "Löschen", color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.weight(1f))
                if (short) Button(onClick = { onClose(name) }) { Text("Behalten") }
                else {
                    TextButton(onClick = { onClose(name) }) { Text("Fertig") }
                    Button(onClick = { onMap(name) }) { Text("Auf der Karte") }
                }
            }
        }
    }
}

/** The outline of the way draws itself from start to end. */
@Composable
private fun DrawnWay(fixes: List<Fix>) {
    val context = LocalContext.current
    val lines = remember(fixes) { outline(fixes) }
    val share = remember { Animatable(if (still(context)) 1f else 0f) }
    LaunchedEffect(lines) { if (lines.isNotEmpty()) share.animateTo(1f, tween(1600, delayMillis = 250, easing = FastOutSlowInEasing)) }
    Box(Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(24.dp)).background(Brush.linearGradient(listOf(GelaendeColors.HeroStart, GelaendeColors.HeroEnd))).padding(24.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            if (lines.isEmpty()) return@Canvas
            val side = minOf(size.width, size.height)
            val left = (size.width - side) / 2
            fun place(p: Pair<Float, Float>) = Offset(left + p.first * side, p.second * side)
            val lengths = lines.map { line -> line.zipWithNext { a, b -> (place(a) - place(b)).getDistance() } }
            var rest = lengths.sumOf { it.sum().toDouble() }.toFloat() * share.value
            val path = Path()
            var head = place(lines.first().first())
            lines.forEachIndexed { i, line ->
                if (rest <= 0f) return@forEachIndexed
                head = place(line.first())
                path.moveTo(head.x, head.y)
                for (j in lengths[i].indices) {
                    if (rest <= 0f) break
                    val t = if (lengths[i][j] > 0) (rest / lengths[i][j]).coerceAtMost(1f) else 1f
                    val a = place(line[j]); val b = place(line[j + 1])
                    head = a + (b - a) * t
                    path.lineTo(head.x, head.y)
                    rest -= lengths[i][j]
                }
            }
            drawPath(path, Color.White, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawCircle(Color(0xFF7BE3A1), 5.dp.toPx(), place(lines.first().first()))
            drawCircle(Color(0xFFFBBF24), 7.dp.toPx(), head)
        }
    }
}
