package de.roeber.lh2gpx

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.TileSet
import kotlin.math.cos

enum class MapStyle(val title: String) { STREETS("Straßen"), TERRAIN("Gelände"), SATELLITE("Satellit") }

/** Everything that lies on top of the ground map. Compared as a whole, so an unchanged map is never built again. */
data class MapContent(
    val fixes: List<Fix> = emptyList(),
    val others: List<List<Fix>> = emptyList(),
    val zones: List<PrivacyZone> = emptyList(),
    val photos: List<WebPhoto> = emptyList(),
    val speed: Boolean = false,
    val heat: Boolean = false,
    /** Every year in a colour of its own. */
    val byYear: Boolean = false
)

object MapData {
    const val FREE = "https://tiles.openfreemap.org/styles/"
    private const val OSM = "© OpenStreetMap"
    const val TILT = 60.0
    val LAYERS = listOf("zones", "guide", "others", "heat", "track", "flown", "photos", "ends", "measure", "marker", "me", "pin")

    private fun raster(url: String, max: Int, credit: String) = JSONObject().put("version", 8)
        .put("sources", JSONObject().put("ground", JSONObject().put("type", "raster").put("tiles", JSONArray().put(url))
            .put("tileSize", 256).put("maxzoom", max).put("attribution", credit)))
        .put("layers", JSONArray().put(JSONObject().put("id", "ground").put("type", "raster").put("source", "ground"))).toString()

    fun ground(style: MapStyle, dark: Boolean): Style.Builder = when (style) {
        MapStyle.STREETS -> Style.Builder().fromUri(FREE + if (dark) "dark" else "liberty")
        MapStyle.TERRAIN -> Style.Builder().fromJson(raster("https://tile.opentopomap.org/{z}/{x}/{y}.png", 17, "$OSM, SRTM · OpenTopoMap (CC BY-SA)"))
        MapStyle.SATELLITE -> Style.Builder().fromJson(raster("https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/{z}/{y}/{x}.jpg", 13,
            "EOxCloudless by EOX (Copernicus Sentinel)"))
    }

    fun point(lat: Double, lon: Double) = feature("Point", place(lat, lon)).toString()
    fun measured(points: List<Fix>) = collect(points.map { feature("Point", place(it.lat, it.lon)) } + (if (points.size > 1) listOf(line(points)) else emptyList()))
    fun lines(parts: List<List<Fix>>) = collect(parts.map { line(simplify(it, 5.0, 300)) })
    val nothing = collect(emptyList())

    private fun place(lat: Double, lon: Double) = JSONArray().put(lon).put(lat)
    private fun feature(type: String, coordinates: JSONArray, vararg values: Pair<String, Any>) = JSONObject().put("type", "Feature")
        .put("properties", JSONObject().apply { values.forEach { put(it.first, it.second) } })
        .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))
    private fun line(fixes: List<Fix>, vararg values: Pair<String, Any>) =
        feature("LineString", JSONArray().apply { fixes.forEach { put(place(it.lat, it.lon)) } }, *values)
    private fun collect(features: List<JSONObject>) =
        JSONObject().put("type", "FeatureCollection").put("features", JSONArray().apply { features.forEach { put(it) } }).toString()

    private fun circle(zone: PrivacyZone) = JSONArray().put(JSONArray().apply {
        for (i in 0..48) {
            val a = Math.toRadians(i * 7.5)
            put(place(zone.lat + Math.toDegrees(zone.radiusMetres * kotlin.math.sin(a) / 6371000.0),
                zone.lon + Math.toDegrees(zone.radiusMetres * cos(a) / 6371000.0 / cos(Math.toRadians(zone.lat)))))
        }
    })

    /** GeoJSON per source. Runs outside the user interface thread. */
    fun sources(content: MapContent, color: String): Map<String, String> {
        val track = if (content.speed) speedBands(content.fixes).map { (band, part) -> line(simplify(part), "color" to SPEED_COLORS[band]) }
            else splitFixes(content.fixes).filter { it.size > 1 }.map { line(simplify(it), "color" to color) }
        val ways = collect(content.others.mapIndexed { i, way -> line(simplify(way), "n" to i, "color" to if (content.byYear) yearColor(year(way.first().time)) else color) })
        val empty = collect(emptyList())
        return mapOf(
            "zones" to collect(content.zones.map { feature("Polygon", circle(it)) }),
            "others" to if (content.heat) empty else ways,
            "heat" to if (content.heat) ways else empty,
            "track" to collect(track),
            "photos" to collect(content.photos.filter { it.lat != null && it.lon != null }.map { feature("Point", place(it.lat!!, it.lon!!), "id" to it.id) }),
            "ends" to collect(if (content.fixes.isEmpty()) emptyList() else listOfNotNull(
                feature("Point", content.fixes.first().let { place(it.lat, it.lon) }, "color" to "#0F763E"),
                content.fixes.last().takeIf { content.fixes.size > 1 }?.let { feature("Point", place(it.lat, it.lon), "color" to "#D97706") }))
        )
    }

    fun year(time: Long) = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.systemDefault()).year
    private val YEARS = listOf("#2563EB", "#D97706", "#0F9D58", "#9333EA", "#DC2626", "#0891B2", "#B7791F", "#DB2777")
    fun yearColor(year: Int) = YEARS[Math.floorMod(year, YEARS.size)]

    fun color(dark: Boolean) = if (dark) "#5CD686" else "#0F763E"

    /** German names first, as on the website. */
    private fun germanNames(style: Style) = style.layers.filterIsInstance<SymbolLayer>().forEach { layer ->
        runCatching {
            if (layer.textField.expression?.toString()?.contains("name") == true) layer.setProperties(PropertyFactory.textField(
                Expression.coalesce(Expression.get("name:de"), Expression.get("name:latin"), Expression.get("name"))))
        }
    }

    fun prepare(context: android.content.Context, style: Style, dark: Boolean) {
        germanNames(style)
        runCatching { relief(style) }
        LAYERS.forEach { if (style.getSource("own-$it") == null) style.addSource(
            if (it == "photos") GeoJsonSource("own-$it", GeoJsonOptions().withCluster(true).withClusterRadius(44).withClusterMaxZoom(16)) else GeoJsonSource("own-$it")) }
        layers(color(dark)).forEach { style.addLayer(it) }
        ContextCompat.getDrawable(context, android.R.drawable.ic_menu_camera)?.let { icon ->
            val size = (30 * context.resources.displayMetrics.density).toInt()
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0F763E.toInt() })
            val edge = size / 6
            icon.mutate().apply { setBounds(edge, edge, size - edge, size - edge); setTint(Color.WHITE) }.draw(canvas)
            style.addImage("own-photo", bitmap)
            // Close photos are one sign with their number. Drawn here, because not every ground map brings a font.
            for (n in 2..10) style.addImage("own-photo-$n", badge(size * 1.15f, if (n == 10) "9+" else "$n"))
            style.addLayer(SymbolLayer("own-photos", "own-photos").withProperties(PropertyFactory.iconImage(Expression.switchCase(Expression.has("point_count"),
                Expression.concat(Expression.literal("own-photo-"), Expression.toString(Expression.min(Expression.get("point_count"), Expression.literal(10)))), Expression.literal("own-photo"))),
                PropertyFactory.iconAllowOverlap(true)))
        }
    }

    private fun badge(size: Float, text: String): Bitmap {
        val bitmap = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val canvas = Canvas(bitmap)
        canvas.drawCircle(size / 2, size / 2, size / 2, paint)
        canvas.drawCircle(size / 2, size / 2, size * 0.44f, paint.apply { color = 0xFF0F763E.toInt() })
        paint.apply { color = Color.WHITE; textSize = size * 0.46f; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true }
        canvas.drawText(text, size / 2, size / 2 - (paint.ascent() + paint.descent()) / 2, paint)
        return bitmap
    }

    private fun line(id: String, source: String, color: Expression, width: Float, opacity: Float = 1f, blur: Float = 0f) =
        LineLayer("own-$id", "own-$source").withProperties(
            PropertyFactory.lineColor(color), PropertyFactory.lineWidth(width), PropertyFactory.lineOpacity(opacity),
            PropertyFactory.lineBlur(blur), PropertyFactory.lineCap("round"), PropertyFactory.lineJoin("round"))

    private fun tone(hex: String) = Expression.color(Color.parseColor(hex))
    private val own = Expression.toColor(Expression.get("color"))

    private fun layers(color: String): List<Layer> = listOf(
        FillLayer("own-zones", "own-zones").withProperties(PropertyFactory.fillColor(tone("#B42318")),
            PropertyFactory.fillOpacity(0.16f), PropertyFactory.fillOutlineColor(tone("#B42318"))),
        line("guide-edge", "guide", tone("#FFFFFF"), 11f, 0.7f),
        line("guide", "guide", tone("#2563EB"), 7f, 0.45f),
        line("others", "others", own, 2.2f, 0.6f),
        // Translucent lines add up: the more often a way was taken, the brighter it glows.
        line("heat-glow", "heat", tone("#DC2626"), 12f, 0.4f, 6f),
        line("heat-warm", "heat", tone("#F59E0B"), 5f, 0.6f, 1.5f),
        line("heat-core", "heat", tone("#FDE68A"), 2f, 0.7f),
        line("track-edge", "track", tone("#FFFFFF"), 7f),
        line("track", "track", own, 4.5f),
        line("flown", "flown", tone(color), 6f),
        CircleLayer("own-ends", "own-ends").withProperties(PropertyFactory.circleColor(own), PropertyFactory.circleRadius(7f),
            PropertyFactory.circleStrokeWidth(2.5f), PropertyFactory.circleStrokeColor(tone("#FFFFFF"))),
        line("measure", "measure", tone("#7C3AED"), 3.5f),
        CircleLayer("own-measure-points", "own-measure").withProperties(PropertyFactory.circleColor(tone("#FFFFFF")), PropertyFactory.circleRadius(5f),
            PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor(tone("#7C3AED"))).withFilter(Expression.eq(Expression.geometryType(), Expression.literal("Point"))),
        CircleLayer("own-pin", "own-pin").withProperties(PropertyFactory.circleColor(tone("#7C3AED")), PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor(tone("#FFFFFF"))),
        CircleLayer("own-marker", "own-marker").withProperties(PropertyFactory.circleColor(tone("#D2491A")), PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor(tone("#FFFFFF"))),
        CircleLayer("own-me-glow", "own-me").withProperties(PropertyFactory.circleColor(tone("#2563EB")), PropertyFactory.circleRadius(20f), PropertyFactory.circleOpacity(0.18f)),
        CircleLayer("own-me", "own-me").withProperties(PropertyFactory.circleColor(tone("#2563EB")), PropertyFactory.circleRadius(7.5f),
            PropertyFactory.circleStrokeWidth(3f), PropertyFactory.circleStrokeColor(tone("#FFFFFF")))
    )

    /** Shaded relief below the buildings of the street map. */
    private fun relief(style: Style) {
        val below = style.layers.firstOrNull { it.id == "building" || it.id == "building-3d" || it is LineLayer }?.id ?: return
        style.addSource(RasterDemSource("own-heights", TileSet("2.1.0", "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png").apply {
            encoding = "terrarium"; setMaxZoom(13f); attribution = "Höhen: Mapzen, SRTM"
        }, 256))
        style.addLayerBelow(HillshadeLayer("own-relief", "own-heights").withProperties(PropertyFactory.hillshadeExaggeration(0.3f)), below)
    }

    fun bounds(fixes: List<Fix>): LatLngBounds? = if (fixes.isEmpty()) null else
        LatLngBounds.from(fixes.maxOf { it.lat }, fixes.maxOf { it.lon }, fixes.minOf { it.lat }, fixes.minOf { it.lon })
}

/** A phone without working graphics shows a line of text instead of ending the app. */
private fun create(context: android.content.Context): MapView? = try {
    MapLibre.getInstance(context)
    MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true).compassGravity(Gravity.TOP or Gravity.START)
        .camera(CameraPosition.Builder().target(LatLng(51.2, 10.4)).zoom(4.5).build())
        .logoEnabled(false).attributionGravity(Gravity.BOTTOM or Gravity.END)).apply { onCreate(null) }
} catch (_: Throwable) { null }

@SuppressLint("ClickableViewAccessibility")
@Composable
fun TrackMap(
    trackKey: String?,
    content: MapContent,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    style: MapStyle = MapStyle.STREETS,
    tilted: Boolean = false,
    follow: Boolean = false,
    /** Like a navigation: the newest point in the middle, the way ahead at the top. Touching the map ends it. */
    course: Boolean = false,
    onCourseEnd: () -> Unit = {},
    centerTrigger: Int = 0,
    /** What lies over the map at its edges. The way is framed in the free part. */
    edges: PaddingValues = PaddingValues(0.dp),
    /** The own place. A new object moves the map there. */
    me: Fix? = null,
    /** A single place on the way, for example the one under the finger in a chart. */
    marker: Flight.Spot? = null,
    /** While this is set the camera flies along the way, always at [flightAt] metres. */
    flight: Flight? = null,
    flightAt: () -> Double = { 0.0 },
    /** The ways of a period draw themselves one after the other. */
    play: PlayState? = null,
    radar: Bitmap? = null,
    pin: Pin? = null,
    /** Tapped points of the measuring tool. */
    measure: List<Fix> = emptyList(),
    /** The way that is followed, pale below the own one. */
    guide: List<Fix> = emptyList(),
    /** A new list moves the map so that all of it is seen. */
    look: List<Fix>? = null,
    /** Tells which part of the world is on screen. */
    onSeen: ((LatLngBounds) -> Unit)? = null,
    /** Takes a tap for itself when it returns true. */
    onTap: (Double, Double) -> Boolean = { _, _ -> false },
    onHold: (Double, Double) -> Unit = { _, _ -> },
    onPhoto: (WebPhoto) -> Unit = {}
) {
    val context = LocalContext.current
    val view = remember { create(context) }
    if (view == null) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("Karte auf diesem Gerät nicht verfügbar", Modifier.padding(16.dp)) }
        return
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var ready by remember { mutableStateOf<Style?>(null) }
    var failed by remember { mutableStateOf(false) }
    val touched = remember { longArrayOf(0L, 0L) }
    val photos by rememberUpdatedState(content.photos)
    val open by rememberUpdatedState(onPhoto)
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val seen by rememberUpdatedState(onSeen)
    val turning by rememberUpdatedState(course)
    val endCourse by rememberUpdatedState(onCourseEnd)

    DisposableEffect(view) {
        view.onStart(); view.onResume()
        // The page around the map scrolls; without this it takes every vertical swipe.
        view.setOnTouchListener { v, event -> touched[0] = System.currentTimeMillis(); if (event.actionMasked == android.view.MotionEvent.ACTION_MOVE && turning) endCourse(); v.parent?.requestDisallowInterceptTouchEvent(true); false }
        view.addOnDidFailLoadingMapListener { failed = true }
        view.getMapAsync { m ->
            map = m
            m.addOnMapClickListener { at ->
                if (tap(at.latitude, at.longitude)) return@addOnMapClickListener true
                val sign = m.queryRenderedFeatures(m.projection.toScreenLocation(at), "own-photos").firstOrNull()
                if (sign?.hasProperty("point_count") == true) { m.easeCamera(CameraUpdateFactory.newLatLngZoom(at, m.cameraPosition.zoom + 2.5), 400); return@addOnMapClickListener true }
                val hit = sign?.getStringProperty("id")
                photos.firstOrNull { it.id == hit }?.let { open(it); true } ?: false
            }
        }
        view.getMapAsync { m -> m.addOnCameraIdleListener { seen?.invoke(m.projection.visibleRegion.latLngBounds) } }
        view.getMapAsync { m -> m.addOnMapLongClickListener { at -> hold(at.latitude, at.longitude); true } }
        onDispose { ready = null; map = null; view.onPause(); view.onStop(); view.onDestroy() }
    }

    LaunchedEffect(map, style, darkTheme) {
        ready = null
        failed = false
        map?.setStyle(MapData.ground(style, darkTheme)) { loaded -> MapData.prepare(context, loaded, darkTheme); ready = loaded }
    }
    // Without a connection the way is still drawn, on an empty ground.
    LaunchedEffect(failed) {
        if (failed && ready == null) map?.setStyle(Style.Builder().fromJson("""{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"${if (darkTheme) "#1B2420" else "#E8EEE9"}"}}]}""")) { loaded ->
            MapData.prepare(context, loaded, darkTheme); ready = loaded
        }
    }
    LaunchedEffect(ready, content) {
        val loaded = ready ?: return@LaunchedEffect
        val data = withContext(Dispatchers.Default) { MapData.sources(content, MapData.color(darkTheme)) }
        // A change of the ground map in the meantime makes this style useless; the next one gets the data again.
        runCatching { data.forEach { (name, json) -> loaded.getSourceAs<GeoJsonSource>("own-$name")?.setGeoJson(json) } }
    }
    LaunchedEffect(ready, marker, flight) {
        runCatching { ready?.getSourceAs<GeoJsonSource>("own-marker")?.setGeoJson(marker?.takeIf { flight == null }?.let { MapData.point(it.lat, it.lon) } ?: MapData.nothing) }
    }
    LaunchedEffect(ready, flight) {
        val loaded = ready ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        runCatching { listOf("own-track", "own-track-edge").forEach { loaded.getLayer(it)?.setProperties(PropertyFactory.lineOpacity(if (flight == null) 1f else 0.35f)) } }
        if (flight == null) { runCatching { loaded.getSourceAs<GeoJsonSource>("own-flown")?.setGeoJson(MapData.nothing) }; return@LaunchedEffect }
        val tall = view.height / context.resources.displayMetrics.density.toDouble()
        var heading = flight.heading(flightAt()) ?: 0.0
        var before = 0L
        var shown = -1.0
        var drawn = 0L
        // The next step waits for the picture of the last one. Without this a slow phone only queues steps and the map stands still.
        val painted = java.util.concurrent.atomic.AtomicBoolean(true)
        val watch = MapView.OnDidFinishRenderingFrameListener { _, _, _ -> painted.set(true) }
        view.addOnDidFinishRenderingFrameListener(watch)
        try { while (true) withFrameNanos { now ->
            if (!painted.get() && now - before < 400_000_000L) return@withFrameNanos
            val at = flightAt()
            val target = flight.heading(at) ?: heading
            val moved = at != shown || kotlin.math.abs((target - heading + 540) % 360 - 180) > 0.2
            if (moved) runCatching {
                painted.set(false)
                val spot = flight.at(at)
                heading = Flight.turn(heading, target, if (before == 0L) 1.0 else 1 - kotlin.math.exp(-(now - before) / 0.5e9))
                m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(spot.lat, spot.lon))
                    .zoom(Flight.zoom(flight.camera, spot.lat, tall)).bearing(heading).tilt(MapData.TILT)
                    // The framing before left its margins behind; the place belongs under the dot in the middle.
                    .padding(0.0, 0.0, 0.0, 0.0).build()))
                // The line behind grows five times a second, that is smooth enough and cheap.
                if (now - drawn > 200_000_000L) { drawn = now; shown = at; loaded.getSourceAs<GeoJsonSource>("own-flown")?.setGeoJson(MapData.lines(flight.flown(at))) }
            }.onFailure { android.util.Log.w("LH2GPX", "Flug", it) }
            before = now
        } } finally { view.removeOnDidFinishRenderingFrameListener(watch) }
    }
    LaunchedEffect(ready, play) {
        val loaded = ready ?: return@LaunchedEffect
        fun until(count: Int?) = runCatching { listOf("own-others", "own-heat-glow", "own-heat-warm", "own-heat-core").forEach { id ->
            (loaded.getLayer(id) as? LineLayer)?.setFilter(if (count == null) Expression.literal(true) else Expression.lt(Expression.toNumber(Expression.get("n")), Expression.literal(count)))
        } }
        fun running(part: List<List<Fix>>) = runCatching { loaded.getSourceAs<GeoJsonSource>("own-flown")?.setGeoJson(if (part.isEmpty()) MapData.nothing else MapData.lines(part)) }
        if (play == null) { until(null); if (flight == null) running(emptyList()); return@LaunchedEffect }
        var whole = -1
        var shown = -1.0
        // Eight times a second is smooth enough for lines and spares the battery.
        while (true) {
            val at = play.at.doubleValue
            if (at != shown) {
                shown = at
                if (at.toInt() != whole) { whole = at.toInt(); until(whole) }
                running(listOf(play.part(at)).filter { it.size > 1 })
            }
            kotlinx.coroutines.delay(120)
        }
    }
    LaunchedEffect(ready, radar) {
        val loaded = ready ?: return@LaunchedEffect
        runCatching {
            val source = loaded.getSourceAs<ImageSource>("own-radar")
            if (radar == null) loaded.getLayer("own-radar")?.setProperties(PropertyFactory.visibility("none"))
            else if (source != null) { source.setImage(radar); loaded.getLayer("own-radar")?.setProperties(PropertyFactory.visibility("visible")) }
            else {
                loaded.addSource(ImageSource("own-radar", Radar.QUAD, radar))
                loaded.addLayerBelow(RasterLayer("own-radar", "own-radar").withProperties(PropertyFactory.rasterOpacity(0.6f), PropertyFactory.rasterFadeDuration(0f)), "own-zones")
            }
        }
    }
    LaunchedEffect(ready, guide) { runCatching { ready?.getSourceAs<GeoJsonSource>("own-guide")?.setGeoJson(if (guide.size > 1) MapData.lines(listOf(guide)) else MapData.nothing) } }
    LaunchedEffect(ready, measure) { runCatching { ready?.getSourceAs<GeoJsonSource>("own-measure")?.setGeoJson(MapData.measured(measure)) } }
    LaunchedEffect(ready, pin) {
        runCatching { ready?.getSourceAs<GeoJsonSource>("own-pin")?.setGeoJson(pin?.let { MapData.point(it.lat, it.lon) } ?: MapData.nothing) }
    }
    LaunchedEffect(map, pin) {
        if (pin?.fly != true) return@LaunchedEffect
        touched[0] = System.currentTimeMillis()
        map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(pin.lat, pin.lon), 13.5), 900)
    }
    val present = content.fixes.isNotEmpty() || content.others.isNotEmpty()
    val density = context.resources.displayMetrics.density
    fun px(size: androidx.compose.ui.unit.Dp) = (size.value * density).toInt()
    val around = intArrayOf(px(edges.calculateLeftPadding(LayoutDirection.Ltr)), px(edges.calculateTopPadding()), px(edges.calculateRightPadding(LayoutDirection.Ltr)), px(edges.calculateBottomPadding()))
    LaunchedEffect(map, edges) {
        val own = px(8.dp)
        map?.uiSettings?.apply {
            setCompassMargins(around[0] + own, around[1] + own, own, own)
            setAttributionMargins(own, own, around[2] + own, around[3] + own)
        }
    }
    val framed = remember { arrayOf<Any?>(null) }
    LaunchedEffect(map, trackKey, centerTrigger, present, flight == null, edges) {
        val m = map ?: return@LaunchedEffect
        if (flight != null) return@LaunchedEffect
        // Only the space has changed: somebody who moved the map keeps the view.
        val now = listOf(map, trackKey, centerTrigger, present, flight == null)
        if (framed[0] == now && touched[0] > touched[1]) return@LaunchedEffect
        val box = withContext(Dispatchers.Default) { MapData.bounds(content.fixes.ifEmpty { content.others.flatten() }) } ?: return@LaunchedEffect
        val again = framed[0] == now
        framed[0] = now
        touched[1] = System.currentTimeMillis()
        val edge = px(36.dp)
        view.post {
            val free = IntArray(4) { around[it] + edge }
            if (view.width <= free[0] + free[2] || view.height <= free[1] + free[3]) return@post
            runCatching {
                // Measured from above: a tilted map would answer with a view that is too close.
                val found = m.getCameraForLatLngBounds(box, free, 0.0, 0.0) ?: return@post
                val next = CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(found).zoom(minOf(found.zoom, 16.0)).tilt(if (tilted) MapData.TILT else 0.0).build())
                if (again) m.easeCamera(next, 350) else m.moveCamera(next)
            }
        }
    }
    LaunchedEffect(map, look) {
        val m = map ?: return@LaunchedEffect
        val box = look?.let(MapData::bounds) ?: return@LaunchedEffect
        kotlinx.coroutines.delay(150) // after the framing of the way itself
        touched[0] = System.currentTimeMillis()
        runCatching { m.easeCamera(CameraUpdateFactory.newLatLngBounds(box, around[0] + px(36.dp), around[1] + px(36.dp), around[2] + px(36.dp), around[3] + px(36.dp)), 700) }
    }
    LaunchedEffect(ready, me) {
        runCatching { ready?.getSourceAs<GeoJsonSource>("own-me")?.setGeoJson(me?.let { MapData.point(it.lat, it.lon) } ?: MapData.nothing) }
    }
    LaunchedEffect(map, me) {
        val m = map ?: return@LaunchedEffect
        if (me == null) return@LaunchedEffect
        touched[0] = System.currentTimeMillis()
        m.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(me.lat, me.lon), maxOf(m.cameraPosition.zoom, 15.0)), 700)
    }
    LaunchedEffect(map, tilted) {
        if (flight == null) map?.easeCamera(CameraUpdateFactory.tiltTo(if (tilted) MapData.TILT else 0.0), 500)
    }
    val last = content.fixes.lastOrNull()
    LaunchedEffect(last, follow, centerTrigger) {
        val m = map ?: return@LaunchedEffect
        if (!follow || course || flight != null || last == null || System.currentTimeMillis() - touched[0] < 15_000) return@LaunchedEffect
        val here = LatLng(last.lat, last.lon)
        if (!m.projection.visibleRegion.latLngBounds.contains(here)) m.easeCamera(CameraUpdateFactory.newLatLng(here), 600)
    }
    LaunchedEffect(map, last, course) {
        val m = map ?: return@LaunchedEffect
        if (!course || last == null) return@LaunchedEffect
        val next = CameraPosition.Builder().target(LatLng(last.lat, last.lon)).zoom(16.5).tilt(MapData.TILT)
            .bearing(courseOf(content.fixes) ?: m.cameraPosition.bearing)
        m.easeCamera(CameraUpdateFactory.newCameraPosition(next.build()), if (still(context)) 1 else 1200)
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        // In flight the camera always looks at the place itself.
        if (flight != null) Box(Modifier.size(22.dp).background(androidx.compose.ui.graphics.Color.White, CircleShape).padding(3.dp).background(androidx.compose.ui.graphics.Color(0xFFD2491A), CircleShape))
    }
}
