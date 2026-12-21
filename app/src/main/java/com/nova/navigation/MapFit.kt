package com.nova.navigation

import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapView
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Zooms the map so a set of points fits between a top and a bottom margin (north up, flat). */
object MapFit {
    private fun mercY(lat: Double): Double = ln(tan(PI / 4 + Math.toRadians(lat) / 2))

    fun fit(mv: MapView, pts: List<Point>, topPx: Int, bottomPx: Int, sidePx: Int = 60, maxZoom: Double = 17.0) {
        if (pts.isEmpty() || mv.width == 0 || mv.height == 0) return
        var minLon = 180.0; var maxLon = -180.0; var minLat = 90.0; var maxLat = -90.0
        for (p in pts) {
            minLon = min(minLon, p.longitude()); maxLon = max(maxLon, p.longitude())
            minLat = min(minLat, p.latitude()); maxLat = max(maxLat, p.latitude())
        }
        val dens = mv.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
        // Mapbox zoom works in density-independent pixels (512 per world tile), the sizes here are real pixels
        val w = max(mv.width - 2 * sidePx, 200).toDouble() / dens
        val h = max(mv.height - topPx - bottomPx, 200).toDouble() / dens
        val lonSpan = max(Math.toRadians(maxLon - minLon), 1e-6)
        val latSpan = max(mercY(maxLat) - mercY(minLat), 1e-6)
        val zLon = ln(w / 512.0 * 2 * PI / lonSpan) / ln(2.0)
        val zLat = ln(h / 512.0 * 2 * PI / latSpan) / ln(2.0)
        val zoom = min(min(zLon, zLat), maxZoom).coerceAtLeast(3.0)
        val center = Point.fromLngLat((minLon + maxLon) / 2, (minLat + maxLat) / 2)
        mv.mapboxMap.setCamera(
            CameraOptions.Builder()
                .center(center)
                .zoom(zoom)
                .bearing(0.0)
                .pitch(0.0)
                .padding(EdgeInsets(topPx.toDouble(), 0.0, bottomPx.toDouble(), 0.0))
                .build()
        )
    }

    /** Back to a plain map (no tilt, no rotation, no margins). */
    fun reset(mv: MapView) {
        try {
            mv.mapboxMap.setCamera(CameraOptions.Builder().bearing(0.0).pitch(0.0).padding(EdgeInsets(0.0, 0.0, 0.0, 0.0)).build())
        } catch (_: Throwable) {}
    }
}
