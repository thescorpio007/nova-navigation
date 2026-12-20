package com.nova.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.circleLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.locationcomponent.location
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Turn-by-turn: snapped position, banner, voice, lanes, roundabout view, rerouting, arrival.
 * Works only while the app is open on screen (a background service comes later).
 */
class NavSession(
    private val act: AppCompatActivity,
    private val root: FrameLayout,
    private val mv: MapView,
    route: Routing.RouteInfo,
    private val dest: Point,
    private val lang: String,
    private val token: String,
    private val onEnd: () -> Unit
) {
    private var engine = NavEngine(route)
    private val voice = VoiceGuide(act, lang).also { it.enabled = Prefs.voiceOn(act) }
    private val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())

    private val spoken = HashSet<String>()
    private var speed = 0.0
    private var lastFixAt = 0L
    private var offCount = 0
    private var lastReroute = 0L
    private var rerouting = false
    private var ended = false
    private var arrivedAt = 0L

    private lateinit var bannerBox: LinearLayout
    private lateinit var arrow: TextView
    private lateinit var bannerDist: TextView
    private lateinit var bannerText: TextView
    private lateinit var lanesRow: LinearLayout
    private lateinit var roundabout: RoundaboutView
    private lateinit var bottom: LinearLayout
    private lateinit var etaText: TextView
    private lateinit var speedText: TextView
    private val views = ArrayList<View>()

    private val listener = LocationListener { l -> onFix(l) }

    private val ticker = object : Runnable {
        override fun run() {
            if (ended) return
            tick()
            handler.postDelayed(this, 500)
        }
    }

    // ------------------------------------------------------------------ start / end

    @SuppressLint("MissingPermission")
    fun start() {
        if (Prefs.keepScreen(act)) act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        drawRoute()
        mv.location.updateSettings { enabled = false }   // our own snapped car marker replaces the default puck
        val style = mv.mapboxMap.style
        try {
            style?.addSource(geoJsonSource(POS_SRC) { geometry(engine.currentFix().snapped) })
            style?.addLayer(circleLayer(POS_LAYER, POS_SRC) {
                circleRadius(11.0)
                circleColor("#0A84FF")
                circleStrokeColor("#FFFFFF")
                circleStrokeWidth(4.0)
            })
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not add the position marker", e)
        }
        if (act.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener)
            } catch (e: Throwable) {
                NovaLog.error("NAV", "Could not start GPS updates", e)
            }
        }
        NovaLog.info("NAV", "Navigation started: ${Units.distance(engine.totalM)}")
        refresh()
        handler.postDelayed(ticker, 500)
    }

    fun end(arrived: Boolean) {
        if (ended) return
        ended = true
        handler.removeCallbacksAndMessages(null)
        try { lm.removeUpdates(listener) } catch (_: Throwable) {}
        voice.shutdown()
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        views.forEach { root.removeView(it) }
        views.clear()
        removeLayers()
        try { mv.location.updateSettings { enabled = true } } catch (_: Throwable) {}
        NovaLog.info("NAV", if (arrived) "Arrived" else "Navigation ended by the user")
        onEnd()
    }

    fun speakTest() = voice.speak(VoiceGuide.phrase(lang, "test"))

    // ------------------------------------------------------------------ location

    private fun onFix(l: Location) {
        if (ended) return
        if (l.hasAccuracy() && l.accuracy > 60f) return
        lastFixAt = SystemClock.elapsedRealtime()
        if (l.hasSpeed()) speed = speed * 0.5 + l.speed.toDouble() * 0.5   // smoothed
        val fix = engine.update(l.longitude, l.latitude)
        if (fix.offRouteM > 40.0) offCount++ else offCount = 0
        if (offCount >= 3) tryReroute(Point.fromLngLat(l.longitude, l.latitude))
        refresh()
    }

    /** Between fixes, keep moving along the route so the screen does not freeze for a second. */
    private fun tick() {
        val age = SystemClock.elapsedRealtime() - lastFixAt
        if (lastFixAt != 0L && age in 1500..15000 && speed > 1.5) {
            engine.advance(speed * 0.5)
            refresh()
        }
        if (arrivedAt != 0L && SystemClock.elapsedRealtime() - arrivedAt > 5000) end(true)
    }

    private fun tryReroute(from: Point) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting || now - lastReroute < 15000) return
        rerouting = true
        lastReroute = now
        voice.speak(VoiceGuide.phrase(lang, "reroute"))
        NovaLog.info("NAV", "Off route: recalculating")
        thread {
            val (list, fail) = Routing.routes(token, from, dest, lang)
            act.runOnUiThread {
                rerouting = false
                if (ended) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    NovaLog.warn("NAV", "Reroute failed: ${fail?.message}")
                    return@runOnUiThread
                }
                engine = NavEngine(list[0])
                spoken.clear()
                offCount = 0
                drawRoute()
                voice.speak(VoiceGuide.phrase(lang, "rerouted"))
                refresh()
            }
        }
    }

    // ------------------------------------------------------------------ UI

    private fun add(v: View, lp: FrameLayout.LayoutParams) {
        root.addView(v, lp)
        views.add(v)
    }

    private fun buildUi() {
        bannerBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E61B2A41"))
            setPadding(24, 90, 24, 16)
        }
        val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        arrow = TextView(act).apply { textSize = 44f; setTextColor(Color.WHITE); setPadding(0, 0, 24, 0) }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        bannerDist = TextView(act).apply { textSize = 30f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) }
        bannerText = TextView(act).apply { textSize = 18f; setTextColor(Color.parseColor("#DDDDDD")) }
        col.addView(bannerDist)
        col.addView(bannerText)
        top.addView(arrow)
        top.addView(col)
        lanesRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 12, 0, 0) }
        bannerBox.addView(top)
        bannerBox.addView(lanesRow)
        add(bannerBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        roundabout = RoundaboutView(act).apply {
            setBackgroundColor(Color.parseColor("#F0FFFFFF"))
            visibility = View.GONE
        }
        add(roundabout, FrameLayout.LayoutParams(560, 560, Gravity.START or Gravity.CENTER_VERTICAL).apply { setMargins(16, 0, 0, 0) })

        bottom = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#F2FFFFFF"))
            setPadding(24, 16, 24, 16)
        }
        etaText = TextView(act).apply { textSize = 18f; setTextColor(Color.BLACK) }
        speedText = TextView(act).apply { textSize = 22f; setTextColor(Color.parseColor("#0A84FF")); setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER }
        val mute = TextView(act).apply {
            text = if (voice.enabled) "🔊" else "🔇"
            textSize = 26f
            setPadding(24, 0, 24, 0)
            setOnClickListener {
                voice.enabled = !voice.enabled
                text = if (voice.enabled) "🔊" else "🔇"
                Prefs.setVoiceOn(act, voice.enabled)
            }
        }
        val stop = TextView(act).apply {
            text = "✕ End"
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#C62828"))
            setPadding(32, 16, 32, 16)
            setOnClickListener { end(false) }
        }
        bottom.addView(etaText, LinearLayout.LayoutParams(0, -2, 1f))
        bottom.addView(speedText, LinearLayout.LayoutParams(-2, -2))
        bottom.addView(mute)
        bottom.addView(stop)
        add(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun refresh() {
        if (ended) return
        val steps = engine.route.steps
        val idx = engine.stepIndex()
        val remain = engine.remainingInStep()
        val cur = steps.getOrNull(idx)

        // Voice: speak the closest announcement that is due, once.
        if (cur != null) {
            val due = cur.voice.withIndex().filter { (k, v) -> v.distanceAlong >= remain && "v$idx/$k" !in spoken }
            if (due.isNotEmpty()) {
                due.forEach { spoken.add("v$idx/${it.index}") }
                voice.speak(due.minByOrNull { it.value.distanceAlong }!!.value.text)
            }
        }

        // Banner: the closest one that is due.
        val banners = cur?.banners.orEmpty()
        val banner = banners.filter { it.distanceAlong >= remain }.minByOrNull { it.distanceAlong } ?: banners.firstOrNull()
        arrow.text = glyph(banner?.type ?: "", banner?.modifier ?: "")
        bannerDist.text = Units.distanceShort(remain)
        bannerText.text = banner?.text ?: cur?.name.orEmpty()
        lanesRow.removeAllViews()
        banner?.lanes?.forEach { lane ->
            lanesRow.addView(TextView(act).apply {
                text = lane.directions.joinToString("") { dirGlyph(it) }.ifEmpty { "⬆" }
                textSize = 24f
                gravity = Gravity.CENTER
                setPadding(20, 8, 20, 8)
                setTextColor(if (lane.active) Color.WHITE else Color.parseColor("#7F8A99"))
                setBackgroundColor(if (lane.active) Color.parseColor("#0A84FF") else Color.parseColor("#2C3B55"))
            }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 8, 0) })
        }

        // Roundabout view
        val next = steps.getOrNull(idx + 1)
        val show: Routing.Step? = when {
            !Prefs.roundaboutOn(act) -> null
            cur != null && cur.isRoundabout -> cur
            next != null && next.isRoundabout && remain <= 400.0 -> next
            else -> null
        }
        if (show != null) {
            roundabout.show(show)
            roundabout.visibility = View.VISIBLE
        } else {
            roundabout.visibility = View.GONE
        }

        // Bottom bar
        val left = engine.remainingRoute()
        val secs = engine.remainingSeconds()
        val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (secs * 1000).toLong()))
        etaText.text = "${Units.duration(secs)} · ${Units.distance(left)} · $eta"
        speedText.text = Units.speed(speed)

        // Map: snapped marker and camera
        val fix = engine.currentFix()
        try {
            mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(POS_SRC)?.geometry(fix.snapped)
            mv.mapboxMap.setCamera(
                CameraOptions.Builder()
                    .center(fix.snapped)
                    .zoom(if (speed > 20) 16.0 else 17.0)
                    .bearing(fix.bearing)
                    .pitch(50.0)
                    .padding(EdgeInsets(mv.height * 0.35, 0.0, 0.0, 0.0))
                    .build()
            )
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Camera update failed: ${e.message}")
        }

        // Arrival
        if (left < 25.0 && arrivedAt == 0L) {
            arrivedAt = SystemClock.elapsedRealtime()
            voice.speak(VoiceGuide.phrase(lang, "arrive"))
            Toast.makeText(act, VoiceGuide.phrase(lang, "arrive"), Toast.LENGTH_LONG).show()
        }
    }

    private fun glyph(type: String, mod: String): String = when {
        type == "arrive" -> "🏁"
        type == "roundabout" || type == "rotary" || type == "roundabout turn" -> "⟳"
        else -> dirGlyph(mod)
    }

    private fun dirGlyph(d: String): String = when (d) {
        "left" -> "⬅"
        "right" -> "➡"
        "slight left" -> "↖"
        "slight right" -> "↗"
        "sharp left" -> "↙"
        "sharp right" -> "↘"
        "uturn" -> "↩"
        "straight", "none", "" -> "⬆"
        else -> "⬆"
    }

    // ------------------------------------------------------------------ map layers

    private fun drawRoute() {
        val style = mv.mapboxMap.style ?: return
        try {
            removeRouteLayers(style)
            val pts = engine.route.points
            style.addSource(geoJsonSource(ROUTE_SRC) { geometry(LineString.fromLngLats(pts)) })
            style.addLayer(lineLayer(CASING_LAYER, ROUTE_SRC) {
                lineColor("#FFFFFF"); lineWidth(13.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            style.addLayer(lineLayer(ROUTE_LAYER, ROUTE_SRC) {
                lineColor("#0A84FF"); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not draw the route", e)
        }
    }

    private fun removeRouteLayers(style: Style) {
        for (id in listOf(ROUTE_LAYER, CASING_LAYER)) try { style.removeStyleLayer(id) } catch (_: Throwable) {}
        try { style.removeStyleSource(ROUTE_SRC) } catch (_: Throwable) {}
    }

    private fun removeLayers() {
        val style = mv.mapboxMap.style ?: return
        removeRouteLayers(style)
        try { style.removeStyleLayer(POS_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(POS_SRC) } catch (_: Throwable) {}
    }

    companion object {
        private const val ROUTE_SRC = "nav-route-src"
        private const val ROUTE_LAYER = "nav-route"
        private const val CASING_LAYER = "nav-casing"
        private const val POS_SRC = "nav-pos-src"
        private const val POS_LAYER = "nav-pos"
    }
}
