package de.roeber.lh2gpx

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/** What Android needs so that a recording runs for hours with the screen off. */
enum class Check(val title: String, val text: String) {
    GPS("Standort eingeschaltet", "Ohne ihn misst das Handy nichts."),
    EXACT("Genauer Standort", "Damit dein Weg auf der Straße liegt."),
    ALWAYS("Standort „Immer zulassen“", "Damit die Aufnahme nach einem Neustart weiterläuft."),
    BATTERY("Akku ohne Einschränkung", "Damit Android die App nicht schlafen legt."),
    SAVER("Energiesparmodus aus", "Er kann das Messen bei dunklem Bildschirm stoppen."),
    NOTICES("Mitteilungen", "Damit du die laufende Aufnahme und Warnungen siehst."),
    MOTION("Bewegungserkennung", "Für automatischen Start und Verkehrsmittel.");

    fun good(context: Context): Boolean = when (this) {
        GPS -> context.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } != false
        EXACT -> Recorder.permitted(context)
        ALWAYS -> Recorder.backgroundPermitted(context)
        BATTERY -> context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) != false
        SAVER -> context.getSystemService(PowerManager::class.java)?.let { it.isPowerSaveMode && (Build.VERSION.SDK_INT < 28 || it.locationPowerSaveMode != PowerManager.LOCATION_MODE_NO_CHANGE) } != true
        NOTICES -> NotificationManagerCompat.from(context).areNotificationsEnabled()
        MOTION -> MotionSensors.permitted(context) || Options(context).run { !transport && autoStart == AutoStart.Mode.OFF }
    }

    companion object {
        fun open(context: Context) = entries.filterNot { it.good(context) }
        fun summary(open: Int) = when (open) { 0 -> "Alles bereit"; 1 -> "1 Punkt offen"; else -> "$open Punkte offen" }
    }
}

/** Some makers put apps to sleep on their own, beside what Android itself allows. No app can read that setting. */
fun makerHint(maker: String = Build.MANUFACTURER): Pair<String, String>? = when (maker.lowercase()) {
    "samsung" -> "Samsung" to "Akku, Hintergrundnutzung: LH2GPX zu „Apps, die nie im Standby sind“ hinzufügen."
    "xiaomi", "redmi", "poco" -> "Xiaomi" to "App-Einstellungen: „Autostart“ einschalten und Akku auf „Keine Beschränkungen“."
    "huawei", "honor" -> maker.replaceFirstChar { it.uppercase() } to "Akku, App-Start: LH2GPX von Hand verwalten und alle drei Schalter einschalten."
    "oneplus", "oppo", "realme", "vivo" -> maker.replaceFirstChar { it.uppercase() } to "App-Einstellungen, Akku: Autostart und Aktivität im Hintergrund erlauben."
    else -> null
}

/** The open points, read again whenever the app comes back from the system settings. */
@Composable
fun openChecks(vararg keys: Any?): List<Check> {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { round++; onPauseOrDispose { } }
    return remember(round, *keys) { runCatching { Check.open(context) }.getOrDefault(emptyList()) }
}

@SuppressLint("BatteryLife")
@Composable
fun CheckList() {
    val context = LocalContext.current
    var answered by remember { mutableIntStateOf(0) }
    val open = openChecks(answered)
    fun go(vararg intents: Intent) { intents.firstOrNull { runCatching { context.startActivity(it) }.isSuccess } }
    val page = Uri.parse("package:${context.packageName}")
    val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page)
    // Android asks twice at most; after that only its settings help.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answer ->
        answered++
        val refused = answer.filterValues { !it }.keys
        if (refused.isNotEmpty() && refused.none { (context as? Activity)?.shouldShowRequestPermissionRationale(it) == true }) go(app)
        AutoStart.apply(context)
    }
    fun fix(check: Check) = when (check) {
        Check.GPS -> go(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        Check.EXACT -> ask.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        Check.ALWAYS -> if (!Recorder.permitted(context)) ask.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            else if (Build.VERSION.SDK_INT >= 29) ask.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) else go(app)
        Check.BATTERY -> go(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, page), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), app)
        Check.SAVER -> go(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        Check.NOTICES -> if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            ask.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            else go(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName), app)
        Check.MOTION -> if (Build.VERSION.SDK_INT >= 29) ask.launch(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION)) else go(app)
    }
    GelaendeCard(title = Check.summary(open.size), subtitle = if (open.isEmpty()) "Die Aufnahme läuft auch bei dunklem Bildschirm weiter." else "Tippe auf „Beheben“, dann fragt Android nach.") {
        Check.entries.forEach { check ->
            val good = check !in open
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (good) Icons.Filled.CheckCircle else Icons.Filled.Warning, contentDescription = if (good) "In Ordnung" else "Offen",
                    tint = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                Column(Modifier.weight(1f)) {
                    Text(check.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    small(check.text)
                }
                if (!good) TextButton(onClick = { fix(check) }) { Text("Beheben") }
            }
        }
    }
    makerHint()?.let { (maker, text) ->
        GelaendeCard(title = "Zusätzlich bei $maker", subtitle = "Dieses Handy beendet Apps auch von sich aus. Die Namen im Menü können etwas abweichen.") {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { go(app) }) { Text("App-Einstellungen öffnen") }
        }
    }
}
