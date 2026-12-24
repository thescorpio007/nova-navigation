package com.nova.navigation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Point
import com.mapbox.maps.Image
import com.mapbox.maps.MapView
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs

/** Build 89: the results of a search are drawn on the main map as numbered round pins (1 to 10). */
object SearchMap {
    private const val SRC = "nova-search-src"
    private const val LAYER = "nova-search-lay"
    const val MAX = 10
    private var places: List<Routing.Place> = emptyList()

    val active: Boolean get() = places.isNotEmpty()

    private fun bmp(n: Int): Bitmap {
        val s = 72
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, s / 2f - 2, p)
        p.color = Color.parseColor("#C62828"); cv.drawCircle(s / 2f, s / 2f, s / 2f - 8, p)
        p.color = Color.WHITE; p.textSize = 36f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
        val fm = p.fontMetrics
        cv.drawText(n.toString(), s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, p)
        return b
    }

    private fun toImage(b: Bitmap): Image {
        val ref = com.mapbox.bindgen.DataRef.allocateNative(b.byteCount)
        b.copyPixelsToBuffer(ref.buffer)
        return Image(b.width, b.height, ref)
    }

    private fun ensure(mv: MapView): Boolean {
        val style = mv.mapboxMap.style ?: return false
        if (style.styleSourceExists(SRC) && style.styleLayerExists(LAYER)) return true
        return try {
            for (i in 1..MAX) style.addStyleImage("srch-$i", 1f, toImage(bmp(i)), false, emptyList(), emptyList(), null)
            if (!style.styleSourceExists(SRC)) style.addSource(geoJsonSource(SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style.addLayer(symbolLayer(LAYER, SRC) {
                iconImage(Expression.concat(Expression.literal("srch-"), Expression.get("n")))
                iconAllowOverlap(true)
                iconIgnorePlacement(true)
                iconSize(0.8)
            })
            true
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not add the result pins: ${e.message}")
            false
        }
    }

    private fun draw(mv: MapView, list: List<Routing.Place>) {
        val feats = list.mapIndexed { i, pl ->
            Feature.fromGeometry(pl.point).apply { addStringProperty("n", (i + 1).toString()) }
        }
        try { mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(SRC)?.featureCollection(FeatureCollection.fromFeatures(feats)) } catch (_: Throwable) {}
    }

    /** Draws the first ten results. Returns false when the pins could not be drawn (the list is then used alone). */
    fun show(mv: MapView, all: List<Routing.Place>): Boolean {
        val list = all.take(MAX)
        places = list
        if (!ensure(mv)) { places = emptyList(); return false }
        draw(mv, list)
        return true
    }

    fun clear(mv: MapView?) {
        if (places.isEmpty()) return
        places = emptyList()
        if (mv != null) draw(mv, emptyList())
    }

    fun points(): List<Point> = places.map { it.point }

    /** The pin under a tap (within about 30 dp), or null. */
    fun hit(mv: MapView, tap: Point, dens: Float): Routing.Place? {
        if (places.isEmpty()) return null
        return try {
            val t = mv.mapboxMap.pixelForCoordinate(tap)
            var best: Routing.Place? = null
            var bd = 30.0 * dens
            for (pl in places) {
                val s = mv.mapboxMap.pixelForCoordinate(pl.point)
                val d = Math.hypot(s.x - t.x, s.y - t.y)
                if (d < bd) { bd = d; best = pl }
            }
            best
        } catch (_: Throwable) { null }
    }
}
