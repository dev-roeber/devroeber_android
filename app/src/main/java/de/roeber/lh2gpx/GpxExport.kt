package de.roeber.lh2gpx

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.time.Instant
import java.util.Locale

object GpxExport {
    /** Splits fixes into visible segments, removing any fix inside a privacy zone. */
    fun filterPrivacyZones(fixes: List<Fix>, zones: List<PrivacyZone>): List<List<Fix>> {
        if (fixes.isEmpty()) return emptyList()
        if (zones.isEmpty()) return listOf(fixes)
        val segments = mutableListOf<List<Fix>>()
        var current = mutableListOf<Fix>()
        for (fix in fixes) {
            if (zones.any { it.contains(fix) }) {
                if (current.isNotEmpty()) {
                    segments.add(current)
                    current = mutableListOf()
                }
            } else {
                current.add(fix)
            }
        }
        if (current.isNotEmpty()) segments.add(current)
        return segments
    }

    private fun escXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun buildGpx(trackName: String, fixes: List<Fix>, zones: List<PrivacyZone> = emptyList()): String {
        val segments = filterPrivacyZones(fixes, zones)
        val sb = StringBuilder(256 + fixes.size * 96)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"LH2GPX Android\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <trk>\n")
        sb.append("    <name>").append(escXml(trackName)).append("</name>\n")
        for (seg in segments) {
            sb.append("    <trkseg>\n")
            for (fix in seg) {
                sb.append(
                    String.format(
                        Locale.US,
                        "      <trkpt lat=\"%.7f\" lon=\"%.7f\">",
                        fix.lat,
                        fix.lon
                    )
                )
                fix.altitude?.let { alt ->
                    if (alt.isFinite()) {
                        sb.append(String.format(Locale.US, "<ele>%.1f</ele>", alt))
                    }
                }
                sb.append("<time>").append(Instant.ofEpochMilli(fix.time).toString()).append("</time></trkpt>\n")
            }
            sb.append("    </trkseg>\n")
        }
        sb.append("  </trk>\n</gpx>\n")
        return sb.toString()
    }

    fun shareGpx(context: Context, trackId: String, fixes: List<Fix>, zones: List<PrivacyZone>): Boolean {
        val visibleSegments = filterPrivacyZones(fixes, zones)
        if (visibleSegments.isEmpty()) return false
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val safeId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "").take(12).ifEmpty { "track" }
        val file = File(dir, "lh2gpx-$safeId.gpx")
        file.writeText(buildGpx("LH2GPX $safeId", fixes, zones), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "LH2GPX Strecke $safeId")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "GPX-Strecke teilen"))
        return true
    }
}
