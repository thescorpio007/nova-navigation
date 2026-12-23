package com.nova.navigation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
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
import kotlin.concurrent.thread

/** Road events as icons on the map (build 79): only the sources and types switched on in the Road events screen, and only when "Show on map" is on. */
object RoadEventsMap {
    private const val SRC = "nova-re-src"
    private const val LAYER = "nova-re"
    private val handler = Handler(Looper.getMainLooper())
    private var mv: MapView? = null
    private var ctx: Context? = null
    private var running = false
    private var busy = false
    private var lastFetch = 0L
    private var lastKey = ""

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            try { tick() } catch (e: Throwable) { NovaLog.warn("EVENTS", "Map update failed: ${e.message}") }
            handler.postDelayed(this, 2000)
        }
    }

    fun start(c: Context, view: MapView) {
        ctx = c.applicationContext; mv = view; lastKey = ""
        if (!running) { running = true; handler.postDelayed(poll, 1500) }
    }

    fun stop() { running = false; handler.removeCallbacks(poll) }
    fun changed() { lastKey = "" }

    private fun bmp(t: String): Image {
        val s = 64
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, s / 2f - 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = if (t == "jam" || t == "closed" || t == "accident") 0xFFD32F2F.toInt() else 0xFFF57C00.toInt()
        cv.drawCircle(s / 2f, s / 2f, s / 2f - 4, p)
        p.style = Paint.Style.FILL; p.textSize = 30f; p.textAlign = Paint.Align.CENTER; p.color = Color.BLACK
        val fm = p.fontMetrics
        cv.drawText(RoadEvents.typeEmoji(t).let { if (t == "jam" || t == "slow") "🚗" else it }, s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, p)
        val ref = com.mapbox.bindgen.DataRef.allocateNative(b.byteCount)
        b.copyPixelsToBuffer(ref.buffer)
        return Image(b.width, b.height, ref)
    }

    private fun ensureLayer(view: MapView): Boolean {
        val style = view.mapboxMap.style ?: return false
        if (style.styleSourceExists(SRC) && style.styleLayerExists(LAYER)) return true
        return try {
            for (t in RoadEvents.typesAll) style.addStyleImage("re-$t", 1f, bmp(t), false, emptyList(), emptyList(), null)
            if (!style.styleSourceExists(SRC)) style.addSource(geoJsonSource(SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style.addLayer(symbolLayer(LAYER, SRC) {
                iconImage(Expression.concat(Expression.literal("re-"), Expression.get("type")))
                iconAllowOverlap(true)
                iconSize(0.7)
                minZoom(9.0)
            })
            lastKey = ""
            true
        } catch (e: Throwable) { NovaLog.warn("EVENTS", "Could not add the map layer: ${e.message}"); false }
    }

    private fun tick() {
        val view = mv ?: return
        val c = ctx ?: return
        if (!ensureLayer(view)) return
        if (!Prefs.reMapOn(c)) {
            if (lastKey != "off") { lastKey = "off"; draw(view, emptyList()) }
            return
        }
        val now = System.currentTimeMillis()
        if (!busy && now - lastFetch > 90_000) {
            busy = true; lastFetch = now
            val me = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }
                ?: view.mapboxMap.cameraState.center
            thread { try { RoadEvents.collect(c, me) } catch (_: Throwable) {} finally { busy = false; lastKey = "" } }
        }
        val list = RoadEvents.filtered(c, RoadEvents.last)
        val key = list.joinToString("|") { "${it.type}${it.lat}${it.lon}" }
        if (key != lastKey) { lastKey = key; draw(view, list) }
    }

    private fun draw(view: MapView, list: List<RoadEvents.Event>) {
        val feats = list.map { e ->
            Feature.fromGeometry(Point.fromLngLat(e.lon, e.lat)).apply { addStringProperty("type", e.type) }
        }
        try { view.mapboxMap.style?.getSourceAs<GeoJsonSource>(SRC)?.featureCollection(FeatureCollection.fromFeatures(feats)) } catch (_: Throwable) {}
    }
}
