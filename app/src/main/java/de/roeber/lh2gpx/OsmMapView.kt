package de.roeber.lh2gpx

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import android.graphics.Color as AndroidColor

enum class MapStyle(val title: String, internal val source: ITileSource) {
    STREETS("Straßen", TileSourceFactory.MAPNIK),
    TERRAIN("Gelände", TileSourceFactory.OpenTopo)
}

/** What the map showed last. Decides what has to be drawn again and when it may move by itself. */
private class Drawn {
    var track: String? = null
    var center = 0
    var content: List<Any?> = emptyList()
}

@Composable
fun OsmMapView(
    trackKey: String?,
    fixes: List<Fix>,
    zones: List<PrivacyZone>,
    photos: List<WebPhoto>,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    others: List<List<Fix>> = emptyList(),
    style: MapStyle = MapStyle.STREETS,
    centerTrigger: Int = 0,
    onPhoto: (WebPhoto) -> Unit = {}
) {
    val context = LocalContext.current
    val drawn = remember { Drawn() }
    val mapView = remember {
        Configuration.getInstance().userAgentValue = "LH2GPX-Android/${BuildConfig.VERSION_NAME}"
        MapView(context).apply {
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            // The page around the map scrolls; without this it takes every vertical swipe.
            setOnTouchListener { view, _ -> view.parent?.requestDisallowInterceptTouchEvent(true); false }
            controller.setZoom(6.0)
            controller.setCenter(GeoPoint(51.2, 10.4))
        }
    }

    DisposableEffect(mapView) {
        mapView.onResume()
        onDispose {
            mapView.onPause()
            mapView.onDetach()
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
        update = { map ->
            val content = listOf(fixes, zones, photos, others, darkTheme, style)
            if (drawn.content != content) {
                drawn.content = content
                draw(map, fixes, zones, photos, others, darkTheme, style, onPhoto)
            }
            val moved = drawn.track != trackKey
            val asked = drawn.center != centerTrigger
            if ((moved || asked) && (fixes.isNotEmpty() || others.isNotEmpty())) {
                drawn.track = trackKey
                drawn.center = centerTrigger
                val points = fixes.ifEmpty { others.flatten() }.map { GeoPoint(it.lat, it.lon) }
                map.post { frame(map, points) }
            }
        }
    )
}

private fun frame(map: MapView, points: List<GeoPoint>) {
    val box = BoundingBox.fromGeoPointsSafe(points)
    if (points.size < 2 || box.diagonalLengthInMeters < 50) {
        map.controller.setZoom(16.0)
        map.controller.setCenter(points.last())
    } else map.zoomToBoundingBox(box, false, 96, 17.0, null)
}

private fun draw(map: MapView, fixes: List<Fix>, zones: List<PrivacyZone>, photos: List<WebPhoto>,
                 others: List<List<Fix>>, darkTheme: Boolean, style: MapStyle, onPhoto: (WebPhoto) -> Unit) {
    val density = map.context.resources.displayMetrics.density
    if (map.tileProvider.tileSource !== style.source) map.setTileSource(style.source)
    // Subtle dark filter matching the dark theme.
    map.overlayManager.tilesOverlay.setColorFilter(if (!darkTheme) null else ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -0.85f, 0f, 0f, 0f, 225f,
        0f, -0.82f, 0f, 0f, 232f,
        0f, 0f, -0.85f, 0f, 225f,
        0f, 0f, 0f, 1f, 0f
    ))))
    map.overlays.clear()
    map.overlays.add(CopyrightOverlay(map.context).apply {
        setTextColor(if (darkTheme) AndroidColor.LTGRAY else AndroidColor.DKGRAY)
        setAlignRight(true)
    })

    for (zone in zones) map.overlays.add(Polygon(map).apply {
        points = Polygon.pointsAsCircle(GeoPoint(zone.lat, zone.lon), zone.radiusMetres)
        fillPaint.color = AndroidColor.argb(42, 180, 35, 24)
        outlinePaint.color = AndroidColor.argb(170, 180, 35, 24)
        outlinePaint.strokeWidth = density
        title = "Privatzone (${zone.radiusMetres.toInt()} m)"
    })

    fun line(section: List<Fix>, color: Int, width: Float) {
        if (section.size < 2) return
        map.overlays.add(Polyline(map).apply {
            setPoints(simplify(section).map { GeoPoint(it.lat, it.lon) })
            outlinePaint.color = color
            outlinePaint.strokeWidth = width * density
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            outlinePaint.isAntiAlias = true
            infoWindow = null
        })
    }
    val main = if (darkTheme) AndroidColor.rgb(92, 214, 134) else AndroidColor.rgb(15, 118, 62)
    others.forEach { line(it, AndroidColor.argb(130, AndroidColor.red(main), AndroidColor.green(main), AndroidColor.blue(main)), 2f) }
    splitFixes(fixes).forEach { line(it, AndroidColor.WHITE, 6.5f); line(it, main, 4f) }

    fun pin(place: GeoPoint, label: String) = Marker(map).apply {
        position = place
        title = label
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        map.overlays.add(this)
    }
    fun dot(fill: Int) = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL
        setColor(fill)
        setStroke((2.5f * density).toInt(), AndroidColor.WHITE)
        setSize((16 * density).toInt(), (16 * density).toInt())
    }
    fun Marker.asDot(fill: Int) { icon = dot(fill); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER) }
    if (fixes.isNotEmpty()) {
        pin(GeoPoint(fixes.first().lat, fixes.first().lon), "Start · ${formatClock(fixes.first().time)}").asDot(main)
        if (fixes.size > 1) pin(GeoPoint(fixes.last().lat, fixes.last().lon), "Ende · ${formatClock(fixes.last().time)}").asDot(AndroidColor.rgb(217, 119, 6))
    }
    for (photo in photos) if (photo.lat != null && photo.lon != null) {
        pin(GeoPoint(photo.lat, photo.lon), photo.name.ifBlank { "Foto" }).apply {
            icon = androidx.core.content.ContextCompat.getDrawable(map.context, android.R.drawable.ic_menu_camera)
            setOnMarkerClickListener { _, _ -> onPhoto(photo); true }
        }
    }
    map.invalidate()
}
