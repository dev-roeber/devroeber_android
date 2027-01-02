package de.roeber.lh2gpx

import android.content.Context
import android.content.Intent
import android.util.JsonReader
import android.util.JsonToken
import android.util.Xml
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.io.Writer
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Locale

class ExportTrack(val id: String, val name: String, val fixes: List<Fix>)

enum class ExportFormat(val title: String, val extension: String, val mime: String) {
    GPX("GPX", "gpx", "application/gpx+xml"),
    GEOJSON("GeoJSON", "geojson", "application/geo+json"),
    KML("KML", "kml", "application/vnd.google-earth.kml+xml"),
    CSV("CSV", "csv", "text/csv")
}

object TrackExport {
    /** Visible sections: no point inside a privacy zone and no line across a gap or a zone. */
    fun sections(fixes: List<Fix>, zones: List<PrivacyZone>): List<List<Fix>> {
        val out = mutableListOf<List<Fix>>()
        for (section in splitFixes(fixes)) {
            var open = mutableListOf<Fix>()
            for (fix in section) {
                if (zones.none { it.contains(fix) }) open.add(fix)
                else if (open.isNotEmpty()) { out.add(open); open = mutableListOf() }
            }
            if (open.isNotEmpty()) out.add(open)
        }
        return out
    }

    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")
    private fun number(v: Double) = String.format(Locale.US, "%.7f", v)
    private fun height(fix: Fix) = fix.altitude?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.1f", it) }
    private fun time(fix: Fix) = Instant.ofEpochMilli(fix.time).toString()

    /** Writes piece by piece, so that very long tracks need no extra memory. */
    fun write(out: Writer, tracks: List<ExportTrack>, zones: List<PrivacyZone>, format: ExportFormat) {
        when (format) {
            ExportFormat.GPX -> {
                out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"LH2GPX Android\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
                for (track in tracks) {
                    out.append("  <trk><name>").append(xml(track.name)).append("</name>\n")
                    for (section in sections(track.fixes, zones)) {
                        out.append("    <trkseg>\n")
                        for (f in section) {
                            out.append("      <trkpt lat=\"").append(number(f.lat)).append("\" lon=\"").append(number(f.lon)).append("\">")
                            height(f)?.let { out.append("<ele>").append(it).append("</ele>") }
                            out.append("<time>").append(time(f)).append("</time></trkpt>\n")
                        }
                        out.append("    </trkseg>\n")
                    }
                    out.append("  </trk>\n")
                }
                out.append("</gpx>\n")
            }
            ExportFormat.KML -> {
                out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\" xmlns:gx=\"http://www.google.com/kml/ext/2.2\"><Document><name>LH2GPX Export</name>\n")
                for (track in tracks) for (section in sections(track.fixes, zones)) {
                    out.append("  <Placemark><name>").append(xml(track.name)).append("</name><gx:Track><altitudeMode>absolute</altitudeMode>\n")
                    section.forEach { out.append("<when>").append(time(it)).append("</when>\n") }
                    section.forEach { f -> out.append("<gx:coord>").append(number(f.lon)).append(' ').append(number(f.lat)).append(' ').append(height(f) ?: "0").append("</gx:coord>\n") }
                    out.append("  </gx:Track></Placemark>\n")
                }
                out.append("</Document></kml>\n")
            }
            ExportFormat.CSV -> {
                out.append("track_id,segment,seq,time,latitude,longitude,altitude_m\n")
                for (track in tracks) sections(track.fixes, zones).forEachIndexed { segment, section ->
                    section.forEachIndexed { seq, f ->
                        out.append("${track.id},$segment,$seq,${time(f)},${number(f.lat)},${number(f.lon)},${height(f).orEmpty()}\n")
                    }
                }
            }
            ExportFormat.GEOJSON -> {
                out.append("{\"type\":\"FeatureCollection\",\"features\":[")
                var first = true
                for (track in tracks) sections(track.fixes, zones).forEachIndexed { segment, section ->
                    if (!first) out.append(',')
                    first = false
                    fun place(f: Fix) = "[${number(f.lon)},${number(f.lat)}${height(f)?.let { ",$it" }.orEmpty()}]"
                    out.append("\n{\"type\":\"Feature\",\"properties\":{\"id\":").append(JSONObject.quote(track.id))
                        .append(",\"name\":").append(JSONObject.quote(track.name)).append(",\"segment\":$segment,\"coordTimes\":[")
                    section.forEachIndexed { i, f -> if (i > 0) out.append(','); out.append('"').append(time(f)).append('"') }
                    out.append("]},\"geometry\":{\"type\":").append(if (section.size == 1) "\"Point\",\"coordinates\":" else "\"LineString\",\"coordinates\":[")
                    section.forEachIndexed { i, f -> if (i > 0) out.append(','); out.append(place(f)) }
                    out.append(if (section.size == 1) "}}" else "]}}")
                }
                out.append("]}\n")
            }
        }
    }

    /** Creates the file. Null when every point lies inside a privacy zone. Not for the main thread. */
    fun file(context: Context, tracks: List<ExportTrack>, zones: List<PrivacyZone>, format: ExportFormat): File? {
        val visible = tracks.filter { sections(it.fixes, zones).isNotEmpty() }
        if (visible.isEmpty()) return null
        val dir = File(context.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val name = if (visible.size == 1) "lh2gpx-${visible[0].id.take(8)}" else "lh2gpx-${visible.size}-strecken"
        return File(dir, "$name.${format.extension}").apply { bufferedWriter().use { write(it, visible, zones, format) } }
    }

    fun share(context: Context, file: File, format: ExportFormat) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Strecke teilen"))
    }
}

class ImportedTrack(val name: String?, val fixes: List<Fix>)

/** [undated]: points without a time. They are left out, because an invented time would falsify the statistics. */
class ImportResult(val tracks: List<ImportedTrack>, val undated: Int, /** Lines without any time: planned tours. */ val routes: List<ImportedTrack> = emptyList())

object TrackImport {
    private const val UNKNOWN = -1f

    fun parse(input: InputStream, name: String): ImportResult {
        val stream = input.buffered()
        stream.mark(512)
        val head = ByteArray(256).let { String(it, 0, stream.read(it).coerceAtLeast(0), Charsets.UTF_8) }.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        stream.reset()
        val title = name.substringBeforeLast('.').take(80).ifBlank { null }
        val collector = Collector(title)
        when (head.firstOrNull()) {
            '<' -> xml(stream, collector)
            '{', '[' -> json(JsonReader(stream.reader()), collector)
            else -> error("Dateiformat nicht unterstützt. Möglich sind GPX, GeoJSON, KML und Google Takeout.")
        }
        return ImportResult(collector.tracks, collector.undated, if (collector.tracks.isEmpty()) collector.routes else emptyList())
    }

    private class Collector(val fallback: String?) {
        val tracks = mutableListOf<ImportedTrack>()
        var undated = 0
        val routes = mutableListOf<ImportedTrack>()
        private var plain = ArrayList<Fix>()
        fun fix(lat: Double?, lon: Double?, time: Long?, height: Double?): Fix? {
            if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            if (time == null) { undated++; if (plain.size < 200_000) plain.add(Fix(plain.size.toLong(), lat, lon, UNKNOWN)); return null }
            return Fix(time, lat, lon, UNKNOWN, height?.takeIf { it.isFinite() && it in -12000.0..100000.0 })
        }
        fun add(name: String?, fixes: List<Fix>) {
            val title = name?.trim()?.take(80)?.ifEmpty { null } ?: fallback
            if (plain.size > 1 && fixes.isEmpty()) routes.add(ImportedTrack(title, plain))
            plain = ArrayList()
            val sorted = fixes.distinctBy { it.time }.sortedBy { it.time }
            if (sorted.isNotEmpty()) tracks.add(ImportedTrack(title, sorted))
        }
    }

    fun time(text: String?): Long? {
        val t = text?.trim() ?: return null
        return runCatching { OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(t).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun xml(stream: InputStream, out: Collector) {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(stream, null)
        var name: String? = null
        var fixes = mutableListOf<Fix>()
        var lat: Double? = null; var lon: Double? = null; var height: Double? = null; var time: Long? = null
        var inPoint = false
        val times = ArrayList<Long?>()
        val places = ArrayList<List<Double?>>()
        val text = StringBuilder()
        while (parser.next() != XmlPullParser.END_DOCUMENT) when (parser.eventType) {
            XmlPullParser.START_TAG -> {
                text.clear()
                when (parser.name) {
                    "trk", "rte", "Placemark" -> { out.add(name, fixes); fixes = mutableListOf(); name = null }
                    "Track" -> { times.clear(); places.clear() }
                    "trkpt", "rtept", "wpt" -> {
                        inPoint = true
                        lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                        lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                        height = null; time = null
                    }
                }
            }
            XmlPullParser.TEXT -> text.append(parser.text)
            XmlPullParser.END_TAG -> {
                val value = text.trim().toString()
                text.clear()
                when (parser.name) {
                    "name" -> if (!inPoint && name == null) name = value
                    "ele" -> if (inPoint) height = value.toDoubleOrNull()
                    "time" -> if (inPoint) time = time(value)
                    // Single places are no way; without a time they would only bend a tour.
                    "wpt" -> { inPoint = false; if (time == null) out.undated++ else out.fix(lat, lon, time, height)?.let(fixes::add) }
                    "trkpt", "rtept" -> { inPoint = false; out.fix(lat, lon, time, height)?.let(fixes::add) }
                    "when" -> times.add(time(value))
                    "coord" -> places.add(value.split(Regex("\\s+")).map { it.toDoubleOrNull() })
                    "Track" -> places.forEachIndexed { i, p -> out.fix(p.getOrNull(1), p.getOrNull(0), times.getOrNull(i), p.getOrNull(2))?.let(fixes::add) }
                    "coordinates" -> value.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { p -> p.split(',').map { it.toDoubleOrNull() }.let { out.fix(it.getOrNull(1), it.getOrNull(0), null, null) } } // plain KML lines carry no time
                    "trk", "rte", "Placemark" -> { out.add(name, fixes); fixes = mutableListOf(); name = null }
                }
            }
        }
        out.add(name, fixes)
    }

    /** Element by element: Google files reach several hundred megabytes. */
    private fun json(reader: JsonReader, out: Collector) = reader.use {
        reader.isLenient = true
        val days = Days(out)
        if (reader.peek() == JsonToken.BEGIN_ARRAY) each(reader) { segment(it, days) }
        else {
            val rest = JSONObject()
            reader.beginObject()
            while (reader.hasNext()) when (val key = reader.nextName()) {
                "locations" -> each(reader) { location(it, days) }
                "semanticSegments" -> each(reader) { segment(it, days) }
                "features" -> each(reader) { feature(it, out) }
                "type", "geometry", "properties", "coordinates" -> rest.put(key, value(reader))
                else -> reader.skipValue()
            }
            reader.endObject()
            if (rest.has("geometry")) feature(rest, out)
            else if (rest.has("coordinates")) feature(JSONObject().put("geometry", rest), out)
        }
        days.close()
    }

    private fun each(reader: JsonReader, take: (JSONObject) -> Unit) {
        reader.beginArray()
        while (reader.hasNext()) (value(reader) as? JSONObject)?.let(take)
        reader.endArray()
    }

    private fun value(reader: JsonReader): Any? = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o ->
            reader.beginObject()
            while (reader.hasNext()) { val key = reader.nextName(); o.put(key, value(reader)) }
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a ->
            reader.beginArray()
            while (reader.hasNext()) a.put(value(reader))
            reader.endArray()
        }
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> reader.nextDouble()
        JsonToken.BOOLEAN -> reader.nextBoolean()
        else -> { reader.skipValue(); JSONObject.NULL }
    }

    private fun feature(item: JSONObject, out: Collector) {
        val geometry = item.optJSONObject("geometry") ?: return
        val properties = item.optJSONObject("properties")
        val all = geometry.optJSONArray("coordinates") ?: return
        val lines = when (geometry.optString("type")) {
            "Point" -> listOf(JSONArray().put(all))
            "LineString" -> listOf(all)
            "MultiLineString" -> (0 until all.length()).mapNotNull { all.optJSONArray(it) }
            else -> return
        }
        val stamps = properties?.optJSONArray("coordTimes") ?: properties?.optJSONArray("times")
            ?: properties?.optString("time")?.takeIf { it.isNotEmpty() }?.let { JSONArray().put(it) }
        // Several lines carry either one list of times or one list per line.
        val flat = buildList {
            for (i in 0 until (stamps?.length() ?: 0)) stamps!!.optJSONArray(i)?.let { inner -> repeat(inner.length()) { add(inner.optString(it)) } }
                ?: add(stamps.optString(i))
        }
        var index = 0
        val fixes = lines.flatMap { line ->
            (0 until line.length()).mapNotNull { i ->
                val p = line.optJSONArray(i)
                out.fix(p?.optDouble(1), p?.optDouble(0), time(flat.getOrNull(index++)), p?.optDouble(2)?.takeIf { it.isFinite() })
            }
        }
        out.add(properties?.optString("name"), fixes)
    }

    /** Google delivers years in one piece. One track per day stays readable and quick. */
    private class Days(private val out: Collector) {
        private val zone = ZoneId.systemDefault()
        private val days = java.util.TreeMap<Long, MutableList<Fix>>()
        fun add(lat: Double?, lon: Double?, time: Long?, height: Double?) {
            val fix = out.fix(lat, lon, time, height) ?: return
            days.getOrPut(Instant.ofEpochMilli(fix.time).atZone(zone).toLocalDate().toEpochDay()) { mutableListOf() }.add(fix)
        }
        fun close() = days.values.forEach { out.add(out.fallback, it) }
    }

    private fun location(item: JSONObject, days: Days) {
        if (!item.has("latitudeE7") || !item.has("longitudeE7")) return
        days.add(item.optDouble("latitudeE7") / 1e7, item.optDouble("longitudeE7") / 1e7,
            time(item.optString("timestamp")) ?: item.optString("timestampMs").toDoubleOrNull()?.toLong(),
            item.optDouble("altitude").takeIf { it.isFinite() })
    }

    private fun segment(item: JSONObject, days: Days) {
        val start = time(item.optString("startTime"))
        val path = item.optJSONArray("timelinePath") ?: return
        for (i in 0 until path.length()) {
            val entry = path.optJSONObject(i) ?: continue
            val place = entry.optString("point").replace("geo:", "").replace("°", "").split(",").map { it.trim().toDoubleOrNull() }
            if (place.size != 2) continue
            val minutes = entry.optString("durationMinutesOffsetFromStartTime").toDoubleOrNull()
            days.add(place[0], place[1], time(entry.optString("time")) ?: start?.plus(((minutes ?: 0.0) * 60_000).toLong()), null)
        }
    }
}
