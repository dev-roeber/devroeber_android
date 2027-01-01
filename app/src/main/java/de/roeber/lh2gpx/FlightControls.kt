package de.roeber.lh2gpx

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A flight along the way: where it is, whether it moves and how fast. */
@Stable
class FlightState(val flight: Flight, val still: Boolean) {
    val at = mutableDoubleStateOf(0.0)
    var playing by mutableStateOf(!still)
    var factor by mutableIntStateOf(1)
}

/** The controls of the flight. They also drive it, so it stops when they leave the screen. */
@Composable
fun FlightControls(state: FlightState, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    val screen = LocalView.current
    val flight = state.flight
    DisposableEffect(state.playing) { screen.keepScreenOn = state.playing; onDispose { screen.keepScreenOn = false } }
    LaunchedEffect(state, state.playing, state.factor) {
        if (!state.playing) return@LaunchedEffect
        if (state.at.doubleValue >= flight.metres) state.at.doubleValue = 0.0
        var before = withFrameNanos { it }
        while (state.at.doubleValue < flight.metres) withFrameNanos { t ->
            // A hanging frame must not throw the camera kilometres ahead.
            state.at.doubleValue = (state.at.doubleValue + flight.metres / flight.seconds * state.factor * ((t - before) / 1e9).coerceAtMost(0.1)).coerceAtMost(flight.metres)
            before = t
        }
        state.playing = false
    }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), shadowElevation = 6.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val spot = flight.at(state.at.doubleValue)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Figure("Uhrzeit", formatClock(spot.time))
                Figure("Strecke", formatDistance(spot.metres))
                Figure("Tempo", formatSpeed(spot.speed))
                spot.height?.let { Figure("Höhe", formatHeight(it)) }
            }
            Slider(value = (state.at.doubleValue / flight.metres).toFloat(), onValueChange = { state.playing = false; state.at.doubleValue = it * flight.metres },
                modifier = Modifier.semantics { contentDescription = "Stelle im Flug" })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.still) {
                    FilledIconButton(onClick = { state.playing = !state.playing }) { Icon(if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (state.playing) "Anhalten" else "Abspielen") }
                    listOf(1, 2, 4).forEach { f -> FilterChip(selected = state.factor == f, onClick = { state.factor = f }, label = { Text("$f×") }) }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onEnd) { Text("Beenden") }
            }
        }
    }
}

@Composable
fun Figure(label: String, value: String) = Column {
    Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
