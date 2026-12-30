package com.nova.navigation

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.Image
import com.mapbox.maps.MapView
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs

/**
 * Build 140: the result of "all the mosques on my way from Abu Dhabi to Fujairah". Kept in memory (it is a result you look at now):
 * the route line, every place found in the corridor with its distance along the route and the time to reach it, and the places
 * you chose as stops. Drawn on the main map as numbered pins (1 to 99, then plain dots).
 */
object AlongMap {
    class Hit(val name: String, val lat: Double, val lon: Double, val alongKm: Double, val offKm: Double, val etaMin: Int, val hours: String? = null)

    class Found(
        val cat: PoiMap.Cat, val route: List<Point>, val hits: List<Hit>,
        val origin: Routing.Place?, val dest: Routing.Place, val totalKm: Double, val totalMin: Int, val widthM: Int
    )

    private const val SRC = "nova-along-src"
    private const val LAYER = "nova-along-lay"
    private const val RSRC = "nova-along-route"
    private const val RLAYER = "nova-along-route-lay"
    private const val MAXN = 99

    @Volatile var found: Found? = null
    val chosen = ArrayList<Hit>()
    var shown = false
        private set

    val active: Boolean get() = shown && found != null

    fun set(f: Found) { found = f; chosen.clear(); shown = false }

    fun stopsInOrder(): List<Hit> = chosen.sortedBy { it.alongKm }

    fun km(v: Double): String = "%.0f".format(java.util.Locale.US, v)

    fun timeText(min: Int): String = if (min >= 60) "${min / 60} h ${min % 60} " + T.t("min") else "$min " + T.t("min")

    /** One line for a place: where it is along the route and when you would get there. */
    fun lineFor(h: Hit): String {
        val sb = StringBuilder(T.t("km") + " " + km(h.alongKm) + " · " + timeText(h.etaMin))
        if (h.offKm > 0.15) sb.append(" · ").append("%.1f".format(java.util.Locale.US, h.offKm)).append(" ").append(T.t("km")).append(" ").append(T.t("off the road"))
        return sb.toString()
    }

    private fun bmp(n: Int, chosenColor: Boolean): Bitmap {
        val s = 60
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val col = Color.parseColor(if (chosenColor) "#2E7D32" else "#C62828")
        if (n == 0) {
            p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, 12f, p)
            p.color = col; cv.drawCircle(s / 2f, s / 2f, 8f, p)
            return b
        }
        p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, s / 2f - 2, p)
        p.color = col; cv.drawCircle(s / 2f, s / 2f, s / 2f - 7, p)
        p.color = Color.WHITE; p.textSize = if (n > 9) 26f else 30f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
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
        if (style.styleSourceExists(SRC) && style.styleLayerExists(LAYER) && style.styleLayerExists(RLAYER)) return true
        return try {
            for (i in 0..MAXN) {
                style.addStyleImage("al-$i", 1f, toImage(bmp(i, false)), false, emptyList(), emptyList(), null)
                style.addStyleImage("alc-$i", 1f, toImage(bmp(i, true)), false, emptyList(), emptyList(), null)
            }
            if (!style.styleSourceExists(RSRC)) style.addSource(geoJsonSource(RSRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            if (!style.styleLayerExists(RLAYER)) style.addLayer(lineLayer(RLAYER, RSRC) {
                lineColor("#1E88E5"); lineWidth(5.0); lineOpacity(0.85)
                lineCap(com.mapbox.maps.extension.style.layers.properties.generated.LineCap.ROUND)
                lineJoin(com.mapbox.maps.extension.style.layers.properties.generated.LineJoin.ROUND)
            })
            if (!style.styleSourceExists(SRC)) style.addSource(geoJsonSource(SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            if (!style.styleLayerExists(LAYER)) style.addLayer(symbolLayer(LAYER, SRC) {
                iconImage(Expression.get("img"))
                iconAllowOverlap(true)
                iconIgnorePlacement(true)
                iconSize(0.8)
            })
            true
        } catch (e: Throwable) {
            NovaLog.warn("ALONG", "Could not add the pins: ${e.message}")
            false
        }
    }

    private fun draw(mv: MapView) {
        val f = found ?: return
        val feats = f.hits.mapIndexed { i, h ->
            val n = if (i + 1 <= MAXN) i + 1 else 0
            val prefix = if (chosen.contains(h)) "alc-" else "al-"
            Feature.fromGeometry(Point.fromLngLat(h.lon, h.lat)).apply { addStringProperty("img", prefix + n) }
        }
        try {
            val st = mv.mapboxMap.style ?: return
            st.getSourceAs<GeoJsonSource>(SRC)?.featureCollection(FeatureCollection.fromFeatures(feats))
            st.getSourceAs<GeoJsonSource>(RSRC)?.featureCollection(FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(f.route))))
        } catch (_: Throwable) {}
    }

    /** Draws the route and all the places. Returns false when the pins could not be drawn. */
    fun show(mv: MapView): Boolean {
        if (found == null) return false
        if (!ensure(mv)) return false
        shown = true
        draw(mv)
        return true
    }

    fun refresh(mv: MapView?) { if (mv != null && shown) draw(mv) }

    /** Removes the pins and the line; the result and the chosen stops stay for the chat. */
    fun clearMap(mv: MapView?) {
        if (!shown) return
        shown = false
        try {
            val st = mv?.mapboxMap?.style ?: return
            st.getSourceAs<GeoJsonSource>(SRC)?.featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>()))
            st.getSourceAs<GeoJsonSource>(RSRC)?.featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>()))
        } catch (_: Throwable) {}
    }

    fun points(): List<Point> = found?.route ?: emptyList()

    /** The pin under a tap (within about 30 dp), or null. */
    fun hit(mv: MapView, tap: Point, dens: Float): Hit? {
        val f = found ?: return null
        if (!shown) return null
        return try {
            val t = mv.mapboxMap.pixelForCoordinate(tap)
            var best: Hit? = null
            var bd = 30.0 * dens
            for (h in f.hits) {
                val s = mv.mapboxMap.pixelForCoordinate(Point.fromLngLat(h.lon, h.lat))
                val d = Math.hypot(s.x - t.x, s.y - t.y)
                if (d < bd) { bd = d; best = h }
            }
            best
        } catch (_: Throwable) { null }
    }

    /**
     * The card for one place, from the chat list or from a pin on the map. Close is the safe button.
     * [plan] is called when the person wants the route drawn through the chosen stops; [changed] when the chosen stops changed.
     */
    fun card(act: Activity, h: Hit, plan: () -> Unit, changed: () -> Unit) {
        val f = found ?: return
        val has = chosen.contains(h)
        val b = TBuilder(act)
            .setTitle(f.cat.emoji + " " + h.name)
            .setMessage(lineFor(h) + "\n\n" + T.t("From") + " " + (f.origin?.name ?: T.t("your position")) + " " + T.t("to") + " " + f.dest.name + ": " + km(f.totalKm) + " " + T.t("km") + ", " + timeText(f.totalMin) + ".")
            .setNegativeButton("Close", null)
        if (has) {
            b.setNeutralButton("Remove this stop") { _, _ -> chosen.remove(h); changed() }
            if (chosen.isNotEmpty()) b.setPositiveButton(if (chosen.size == 1) "Plan with this stop" else "Plan with all the stops") { _, _ -> plan() }
        } else {
            b.setNeutralButton("Add, choose more") { _, _ -> chosen.add(h); changed() }
            b.setPositiveButton(if (chosen.isEmpty()) "Plan with this stop" else "Plan with all the stops") { _, _ -> chosen.add(h); changed(); plan() }
        }
        b.show()
    }
}
