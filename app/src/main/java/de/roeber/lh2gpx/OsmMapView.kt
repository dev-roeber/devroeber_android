package de.roeber.lh2gpx

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import android.graphics.Color as AndroidColor

@Composable
fun OsmMapView(
    fixes: List<Fix>,
    zones: List<PrivacyZone>,
    photos: List<WebPhoto>,
    darkTheme: Boolean = isSystemInDarkTheme(),
    centerTrigger: Int = 0,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mapView = remember {
        Configuration.getInstance().userAgentValue = "LH2GPX-Android/1.0.0"
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(14.0)
            controller.setCenter(GeoPoint(53.1435, 8.2146)) // Oldenburg fallback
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
        update = { mv ->
            // Subtle dark tile filter matching Gelaende dark mode
            if (darkTheme) {
                val inv = ColorMatrix(
                    floatArrayOf(
                        -0.85f, 0f, 0f, 0f, 225f,
                        0f, -0.82f, 0f, 0f, 232f,
                        0f, 0f, -0.85f, 0f, 225f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                mv.overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(inv))
            } else {
                mv.overlayManager.tilesOverlay.setColorFilter(null)
            }

            mv.overlays.clear()

            // Privacy zone circles
            for (z in zones) {
                val circle = Polygon(mv).apply {
                    points = Polygon.pointsAsCircle(GeoPoint(z.lat, z.lon), z.radiusMetres)
                    fillPaint.color = AndroidColor.argb(42, 180, 35, 24)
                    outlinePaint.color = AndroidColor.argb(170, 180, 35, 24)
                    outlinePaint.strokeWidth = 3f
                    title = "Privatzone (${z.radiusMetres.toInt()} m)"
                }
                mv.overlays.add(circle)
            }

            // Track polyline + start/end markers
            if (fixes.isNotEmpty()) {
                val geoPts = fixes.map { GeoPoint(it.lat, it.lon) }
                for (section in splitFixes(fixes).filter { it.size >= 2 }) {
                    val line = Polyline(mv).apply {
                        setPoints(section.map { GeoPoint(it.lat, it.lon) })
                        outlinePaint.color = if (darkTheme) AndroidColor.parseColor("#6FD08F") else AndroidColor.parseColor("#1F5E3A")
                        outlinePaint.strokeWidth = 10f
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                    }
                    mv.overlays.add(line)
                }
                val startMarker = Marker(mv).apply {
                    position = geoPts.first()
                    title = "Start"
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                }
                mv.overlays.add(startMarker)
                if (geoPts.size >= 2) {
                    val endMarker = Marker(mv).apply {
                        position = geoPts.last()
                        title = "Aktuell / Ziel"
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    }
                    mv.overlays.add(endMarker)
                }
                mv.post {
                    if (geoPts.size >= 2) {
                        val box = BoundingBox.fromGeoPointsSafe(geoPts)
                        mv.zoomToBoundingBox(box, false, 96)
                    } else {
                        mv.controller.setZoom(15.5)
                        mv.controller.setCenter(geoPts.first())
                    }
                }
            }

            // Photo pins
            for (p in photos) {
                if (p.lat != null && p.lon != null) {
                    val pin = Marker(mv).apply {
                        position = GeoPoint(p.lat, p.lon)
                        title = p.name.ifBlank { "Foto" }
                        snippet = p.taken.take(16).replace('T', ' ')
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    }
                    mv.overlays.add(pin)
                }
            }

            // Force recomposition awareness on centerTrigger
            if (centerTrigger > 0 && fixes.isNotEmpty()) {
                val last = fixes.last()
                mv.controller.animateTo(GeoPoint(last.lat, last.lon))
            }
            mv.invalidate()
        }
    )
}
