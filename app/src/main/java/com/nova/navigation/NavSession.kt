package com.nova.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.MultiLineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.addLayerBelow
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.circleLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.scalebar.scalebar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Driving screen: snapped position, banner, next turns, voice, lanes, roundabout view, rerouting, arrival.
 * With sim = true the same code is fed by a simulated drive at the posted speed limit instead of GPS.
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
    private val sim: Boolean,
    private val onEnd: () -> Unit
) {
    private var engine = NavEngine(route)
    private val pal = Theme.pal(act)
    private val voice = VoiceGuide(act, lang).also { it.enabled = Prefs.voiceOn(act) }
    private val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())

    private val spoken = HashSet<String>()
    private var speed = 0.0
    private var lastFixAt = 0L
    private val startedAt = SystemClock.elapsedRealtime()
    private var offCount = 0
    private var offM = 0.0
    private var rawPos: Point? = null
    private var rawBearing: Double? = null
    private var lastReroute = 0L
    private var rerouting = false
    private var ended = false
    private var arrivedAt = 0L
    private var cams: List<Double> = emptyList()
    private val camAlerted = HashSet<Int>()
    private var lastOverspeed = 0L
    private var lastFasterCheck = SystemClock.elapsedRealtime()
    private var offerHideAt = 0L
    private var offerRoute: Routing.RouteInfo? = null

    private var northUp = Prefs.northUp(act)
    private var follow = true
    private var overviewMode = false
    private var turnsOpen = false
    private var reportsTab = false
    private var lastTurnsBuild = 0L

    // simulation
    private var simMult = Prefs.simSpeed(act)
    private var simPaused = false
    private var simSpeed = 0.0

    private lateinit var topBox: LinearLayout
    private lateinit var gpsBanner: TextView
    private lateinit var bannerBox: LinearLayout
    private lateinit var arrowView: ArrowView
    private lateinit var bannerDist: TextView
    private lateinit var bannerText: TextView
    private lateinit var lanesRow: LinearLayout
    private lateinit var turnsPanel: LinearLayout
    private lateinit var turnsList: LinearLayout
    private lateinit var tabTurns: TextView
    private lateinit var tabReports: TextView
    private lateinit var roundabout: RoundaboutView
    private lateinit var bottom: LinearLayout
    private lateinit var barTitle: TextView
    private lateinit var barSub: TextView
    private lateinit var overviewPill: TextView
    private lateinit var compassView: CompassView
    private lateinit var muteBtn: TextView
    private lateinit var signView: TextView
    private lateinit var speedChip: TextView
    private lateinit var camChip: TextView
    private lateinit var offerBox: LinearLayout
    private lateinit var offerText: TextView
    private lateinit var bubbleLayer: FrameLayout
    private val bubbles = ArrayList<TextView>()
    private var simBar: LinearLayout? = null
    private var simPlay: TextView? = null
    private val simChips = ArrayList<Pair<Int, TextView>>()
    private val views = ArrayList<View>()

    private val listener = LocationListener { l -> onFix(l) }

    private val moveListener = object : OnMoveListener {
        override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) {
            if (follow || overviewMode) { follow = false; updateBar() }
        }
        override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector) = false
        override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) {}
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (ended) return
            tick()
            handler.postDelayed(this, 500)
        }
    }

    private val simTicker = object : Runnable {
        override fun run() {
            if (ended) return
            simStep()
            handler.postDelayed(this, 250)
        }
    }

    private fun dp(v: Int) = Ui.dp(act, v)

    private fun say(t: String) {
        if (sim && simMult >= 5) return      // too fast to be useful
        voice.speak(t)
    }

    // ------------------------------------------------------------------ start / end

    @SuppressLint("MissingPermission")
    fun start() {
        if (Prefs.keepScreen(act)) act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            mv.scalebar.updateSettings { enabled = false }
            mv.compass.updateSettings { enabled = false }
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Could not hide the map ornaments: ${e.message}")
        }
        buildUi()
        drawRoute()
        mv.location.updateSettings { enabled = false }   // our own snapped car marker replaces the default puck
        val style = mv.mapboxMap.style
        try {
            style?.addSource(geoJsonSource(CAM_SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style?.addLayer(circleLayer(CAM_LAYER, CAM_SRC) {
                circleRadius(9.0)
                circleColor("#FF6F00")
                circleStrokeColor("#FFFFFF")
                circleStrokeWidth(3.0)
            })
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
        try { mv.gestures.addOnMoveListener(moveListener) } catch (_: Throwable) {}
        if (sim) {
            NovaLog.info("SIM", "Simulation started: ${Units.distance(engine.totalM)}, x$simMult")
            handler.postDelayed(simTicker, 250)
        } else if (act.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener)
            } catch (e: Throwable) {
                NovaLog.error("NAV", "Could not start GPS updates", e)
            }
        }
        loadCams()
        NovaLog.info("NAV", "Navigation started: ${Units.distance(engine.totalM)}")
        refresh()
        handler.postDelayed(ticker, 500)
    }

    fun end(arrived: Boolean) {
        if (ended) return
        ended = true
        handler.removeCallbacksAndMessages(null)
        try { lm.removeUpdates(listener) } catch (_: Throwable) {}
        try { mv.gestures.removeOnMoveListener(moveListener) } catch (_: Throwable) {}
        voice.shutdown()
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        views.forEach { root.removeView(it) }
        views.clear()
        removeLayers()
        try { mv.location.updateSettings { enabled = true } } catch (_: Throwable) {}
        try { mv.scalebar.updateSettings { enabled = true } } catch (_: Throwable) {}
        MapFit.reset(mv)
        NovaLog.info(if (sim) "SIM" else "NAV", if (arrived) "Arrived" else "Ended by the user")
        onEnd()
    }

    fun speakTest() = voice.speak(VoiceGuide.phrase(lang, "test"))

    // ------------------------------------------------------------------ location

    private fun onFix(l: Location) {
        if (ended) return
        if (l.hasAccuracy() && l.accuracy > 60f) return
        lastFixAt = SystemClock.elapsedRealtime()
        rawPos = Point.fromLngLat(l.longitude, l.latitude)
        rawBearing = if (l.hasBearing() && l.hasSpeed() && l.speed > 2f) l.bearing.toDouble() else null
        if (l.hasSpeed()) speed = speed * 0.5 + l.speed.toDouble() * 0.5   // smoothed
        val fix = engine.update(l.longitude, l.latitude)
        offM = fix.offRouteM
        if (offM > 40.0) offCount++ else offCount = 0
        if (offCount >= 3) tryReroute(Point.fromLngLat(l.longitude, l.latitude))
        refresh()
    }

    /** Between fixes, keep moving along the route so the screen does not freeze for a second. */
    private fun tick() {
        val age = SystemClock.elapsedRealtime() - lastFixAt
        if (!sim && lastFixAt != 0L && age in 1500..15000 && speed > 1.5) {
            engine.advance(speed * 0.5)
            refresh()
        }
        if (arrivedAt != 0L && SystemClock.elapsedRealtime() - arrivedAt > 5000) end(true)
        val now = SystemClock.elapsedRealtime()
        if (offerHideAt != 0L && now > offerHideAt) hideOffer()
        if (!sim && Prefs.fasterRoute(act) && !rerouting && arrivedAt == 0L && offerHideAt == 0L && now - lastFasterCheck > 180000 && engine.remainingRoute() > 3000) {
            lastFasterCheck = now
            checkFaster()
        }
        updateGpsBanner()
    }

    private fun tryReroute(from: Point) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting || now - lastReroute < 15000) return
        rerouting = true
        lastReroute = now
        say(VoiceGuide.phrase(lang, "reroute"))
        NovaLog.info("NAV", "Off route: recalculating")
        thread {
            val (list, fail) = Providers.routes(act, from, dest, lang)
            act.runOnUiThread {
                rerouting = false
                Providers.takeNote()?.let { Toast.makeText(act, it, Toast.LENGTH_LONG).show() }
                if (ended) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    NovaLog.warn("NAV", "Reroute failed: ${fail?.message}")
                    return@runOnUiThread
                }
                engine = NavEngine(list[0])
                spoken.clear()
                offCount = 0
                offM = 0.0
                drawRoute()
                loadCams()
                say(VoiceGuide.phrase(lang, "rerouted"))
                refresh()
            }
        }
    }

    // ------------------------------------------------------------------ simulation

    private fun fallbackSpeed(): Double {
        val st = engine.route.steps.getOrNull(engine.stepIndex())
        val v = if (st != null && st.duration > 0 && st.distance > 0) st.distance / st.duration
        else engine.route.distanceM / max(1.0, engine.route.durationS)
        return v.coerceIn(3.0, 40.0)
    }

    /** One simulated moment (a quarter of a second): drive at the posted speed limit. */
    private fun simStep() {
        if (simPaused || arrivedAt != 0L) { speed = 0.0; simSpeed = 0.0; refresh(); return }
        val dt = 0.25
        val limit = engine.speedLimitKmh()
        var target = if (limit > 0) limit / 3.6 else fallbackSpeed()
        val rem = engine.remainingRoute()
        if (rem < 80) target = min(target, max(2.0, rem / 8))
        simSpeed += (target - simSpeed).coerceIn(-6.0 * dt, 3.5 * dt)
        speed = simSpeed
        engine.advance(simSpeed * dt * simMult)
        offM = 0.0
        rawPos = null
        refresh()
    }

    private fun setSimMult(v: Int) {
        simMult = v
        Prefs.setSimSpeed(act, v)
        simChips.forEach { (k, tv) -> paintChip(tv, k == v) }
    }

    private fun paintChip(tv: TextView, on: Boolean) {
        tv.setTextColor(if (on) Color.BLACK else pal.text)
        tv.background = Ui.round(if (on) pal.accent else pal.chip, dp(16).toFloat())
    }

    // ------------------------------------------------------------------ UI

    private fun add(v: View, lp: FrameLayout.LayoutParams) {
        root.addView(v, lp)
        views.add(v)
    }

    private fun roundBtn(content: View, size: Int = 48, onClick: () -> Unit) {
        content.setOnClickListener { onClick() }
    }

    private fun circleText(t: String, bg: Int, ink: Int = pal.text) = TextView(act).apply {
        text = t
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(ink)
        background = Ui.round(bg, dp(26).toFloat())
        elevation = dp(4).toFloat()
    }

    private fun buildUi() {
        // ---- top: GPS note, banner, lanes, next-turns panel
        topBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        topBox.addView(View(act), LinearLayout.LayoutParams(-1, dp(30)))
        gpsBanner = TextView(act).apply {
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFD43B"))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(8))
            text = VoiceGuide.phrase(lang, "nogps")
            visibility = View.GONE
        }
        topBox.addView(gpsBanner)
        bannerBox = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(12))
            setOnClickListener { toggleTurns() }
        }
        arrowView = ArrowView(act).apply { color = pal.text }
        bannerBox.addView(arrowView, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(14) })
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        bannerDist = TextView(act).apply { textSize = 32f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) }
        bannerText = TextView(act).apply {
            textSize = 24f; setTextColor(pal.accent); setTypeface(typeface, Typeface.BOLD)
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        col.addView(bannerDist)
        col.addView(bannerText)
        bannerBox.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        topBox.addView(bannerBox)
        lanesRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), 0, dp(16), dp(8)) }
        topBox.addView(lanesRow)

        turnsPanel = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(pal.card) }
        fun tab(t: String, reports: Boolean) = TextView(act).apply {
            text = t
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(14))
            setOnClickListener { reportsTab = reports; paintTabs(); buildTurns() }
        }
        tabTurns = tab("NEXT TURNS", false)
        tabReports = tab("REPORTS AHEAD", true)
        tabs.addView(tabTurns, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(tabReports, LinearLayout.LayoutParams(0, -2, 1f))
        turnsPanel.addView(tabs)
        turnsList = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val sc = ScrollView(act)
        sc.addView(turnsList)
        turnsPanel.addView(sc, LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.5).toInt()))
        topBox.addView(turnsPanel)
        paintTabs()
        add(topBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // ---- street name bubbles
        bubbleLayer = FrameLayout(act)
        add(bubbleLayer, FrameLayout.LayoutParams(-1, -1))
        for (k in 0..1) {
            val b = TextView(act).apply {
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = Ui.round(Color.parseColor("#1E6E8C"), dp(12).toFloat())
                setPadding(dp(12), dp(8), dp(12), dp(8))
                maxWidth = dp(220)
                visibility = View.GONE
            }
            bubbles.add(b)
            bubbleLayer.addView(b, FrameLayout.LayoutParams(-2, -2))
        }

        // ---- roundabout diagram
        roundabout = RoundaboutView(act).apply {
            setBackgroundColor(Color.parseColor("#F0FFFFFF"))
            visibility = View.GONE
        }
        add(roundabout, FrameLayout.LayoutParams(dp(200), dp(200), Gravity.START or Gravity.CENTER_VERTICAL).apply { setMargins(dp(8), 0, 0, 0) })

        // ---- bottom bar: re-centre, ETA, overview
        bottom = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.topRound(pal.card, dp(24).toFloat())
            setPadding(dp(16), dp(14), dp(16), dp(22))
            elevation = dp(8).toFloat()
        }
        val target = TargetView(act).apply {
            ring = Color.WHITE
            ink = Color.parseColor("#202124")
            setOnClickListener { recenter() }
        }
        bottom.addView(target, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(14) })
        val tcol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { recenter() } }
        barTitle = TextView(act).apply { textSize = 24f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) }
        barSub = TextView(act).apply { textSize = 20f; setTextColor(pal.text) }
        tcol.addView(barTitle)
        tcol.addView(barSub)
        bottom.addView(tcol, LinearLayout.LayoutParams(0, -2, 1f))
        overviewPill = TextView(act).apply {
            text = "Overview"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(pal.accent)
            background = Ui.round(pal.chip, dp(28).toFloat())
            setPadding(dp(22), dp(14), dp(22), dp(14))
            setOnClickListener { toggleOverview() }
        }
        bottom.addView(overviewPill)
        add(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // ---- right buttons: compass, sound, end
        val rightCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        compassView = CompassView(act).apply {
            bgColor = pal.card; ink = pal.text; accent = pal.accent
            northUp = this@NavSession.northUp
            elevation = dp(4).toFloat()
            setOnClickListener { toggleNorth() }
        }
        rightCol.addView(compassView, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        muteBtn = circleText(if (voice.enabled) "🔊" else "🔇", pal.card).apply {
            setOnClickListener {
                voice.enabled = !voice.enabled
                text = if (voice.enabled) "🔊" else "🔇"
                Prefs.setVoiceOn(act, voice.enabled)
            }
        }
        rightCol.addView(muteBtn, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        rightCol.addView(circleText("✕", Color.parseColor("#C62828"), Color.WHITE).apply {
            setOnClickListener { confirmEnd() }
        }, LinearLayout.LayoutParams(dp(50), dp(50)))
        val lift = if (sim) 176 else 116
        add(rightCol, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(12), dp(lift)) })

        // ---- speed limit sign and current speed
        signView = TextView(act).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            visibility = View.GONE
        }
        add(signView, FrameLayout.LayoutParams(dp(62), dp(62), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(12), 0, 0, dp(lift)) })
        speedChip = TextView(act).apply {
            textSize = 22f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            background = Ui.round(pal.card, dp(14).toFloat())
            elevation = dp(4).toFloat()
        }
        add(speedChip, FrameLayout.LayoutParams(dp(66), dp(62), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(82), 0, 0, dp(lift)) })

        camChip = TextView(act).apply {
            textSize = 18f
            setTextColor(Color.BLACK)
            background = Ui.round(Color.parseColor("#FFB300"), dp(16).toFloat())
            setPadding(dp(16), dp(8), dp(16), dp(8))
            visibility = View.GONE
        }
        add(camChip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, dp(190), 0, 0) })

        offerBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.card, dp(18).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(18), dp(14), dp(18), dp(14))
            visibility = View.GONE
        }
        offerText = TextView(act).apply { textSize = 18f; setTextColor(pal.text) }
        val btns = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(TextView(act).apply {
            text = "Ignore"; textSize = 18f; setTextColor(pal.sub); setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { hideOffer() }
        })
        btns.addView(TextView(act).apply {
            text = "Switch"; textSize = 18f; setTextColor(Color.BLACK)
            background = Ui.round(pal.accent, dp(20).toFloat()); setPadding(dp(22), dp(10), dp(22), dp(10))
            setOnClickListener { switchToOffer() }
        })
        offerBox.addView(offerText)
        offerBox.addView(btns)
        add(offerBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(lift + 70)) })

        if (sim) buildSimBar()
    }

    private fun buildSimBar() {
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.card, dp(26).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        bar.addView(TextView(act).apply {
            text = "🎬"; textSize = 18f; setPadding(dp(4), 0, dp(8), 0)
        })
        val play = TextView(act).apply {
            text = "⏸"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener {
                simPaused = !simPaused
                text = if (simPaused) "▶" else "⏸"
            }
        }
        simPlay = play
        bar.addView(play, LinearLayout.LayoutParams(dp(44), dp(40)))
        for (k in listOf(1, 2, 5, 10)) {
            val tv = TextView(act).apply {
                text = "×$k"; textSize = 16f; gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { setSimMult(k) }
            }
            paintChip(tv, k == simMult)
            simChips.add(k to tv)
            bar.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
        }
        bar.addView(TextView(act).apply {
            text = "⏭"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener { engine.advance(max(0.0, engine.remainingInStep() - 150.0)); spoken.clear(); refresh() }
        }, LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginStart = dp(6) })
        simBar = bar
        add(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, dp(112)) })
        add(TextView(act).apply {
            text = "🎬 SIMULATION"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = Ui.round(Color.parseColor("#FFB300"), dp(16).toFloat())
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(158), dp(12), 0) })
    }

    // ------------------------------------------------------------------ buttons

    private fun confirmEnd() {
        androidx.appcompat.app.AlertDialog.Builder(act)
            .setTitle(if (sim) "End the simulation?" else "End navigation?")
            .setNegativeButton("No, continue", null)
            .setPositiveButton("Yes, end") { _, _ -> end(false) }
            .show()
    }

    private fun toggleNorth() {
        northUp = !northUp
        Prefs.setNorthUp(act, northUp)
        compassView.northUp = northUp
        Toast.makeText(act, if (northUp) "North up" else "Heading up", Toast.LENGTH_SHORT).show()
        applyCamera()
    }

    private fun recenter() {
        follow = true
        overviewMode = false
        overviewPill.text = "Overview"
        updateBar()
        applyCamera()
    }

    private fun toggleOverview() {
        overviewMode = !overviewMode
        if (overviewMode) {
            follow = false
            overviewPill.text = "Back"
            MapFit.fit(mv, engine.remainingPoints(), dp(170), dp(150))
        } else {
            overviewPill.text = "Overview"
            follow = true
            applyCamera()
        }
        updateBar()
    }

    private fun toggleTurns() {
        turnsOpen = !turnsOpen
        turnsPanel.visibility = if (turnsOpen) View.VISIBLE else View.GONE
        if (turnsOpen) buildTurns()
    }

    private fun paintTabs() {
        tabTurns.setTextColor(if (!reportsTab) pal.text else pal.sub)
        tabReports.setTextColor(if (reportsTab) pal.text else pal.sub)
    }

    private fun updateGpsBanner() {
        if (!::gpsBanner.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        val noGps = !sim && now - max(lastFixAt, startedAt) > 8000
        gpsBanner.visibility = if (noGps) View.VISIBLE else View.GONE
    }

    private fun updateBar() {
        val left = engine.remainingRoute()
        val secs = engine.remainingSeconds()
        val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (secs * 1000).toLong()))
        val delay = engine.route.typicalS?.let { engine.route.durationS - it } ?: 0.0
        barTitle.text = if (follow && !overviewMode) eta else "Re-center"
        barSub.text = "${Units.hm(secs)}  •  ${Units.distance(left)}" +
            if (delay > 120) "  •  +${Math.round(delay / 60.0)} min" else ""
        speedChip.text = String.format(Locale.US, "%.0f\nkm/h", speed * 3.6)
        speedChip.textSize = 20f
    }

    // ------------------------------------------------------------------ next turns / reports

    private fun buildTurns() {
        if (!turnsOpen) return
        lastTurnsBuild = SystemClock.elapsedRealtime()
        turnsList.removeAllViews()
        if (!reportsTab) {
            val steps = engine.route.steps
            val idx = engine.stepIndex()
            var shown = 0
            var k = 0
            while (idx + k < steps.size - 1 && shown < 8) {
                val s = steps[idx + k]
                val nxt = steps[idx + k + 1]
                val b = s.banners.firstOrNull()
                val dist = if (k == 0) engine.remainingInStep() else s.distance
                val name = (b?.text?.ifEmpty { null } ?: nxt.name.ifEmpty { null } ?: "")
                turnsList.addView(turnRow(b?.type ?: nxt.type, b?.modifier ?: nxt.modifier, dist, name, nxt.ref, shown % 2 == 0))
                shown++
                k++
            }
            if (shown == 0) turnsList.addView(noteRow("Arriving."))
        } else {
            val items = ArrayList<Triple<Double, String, String>>()
            val along = engine.along
            for (c in cams) if (c >= along && c - along < 8000) items.add(Triple(c - along, "📷", "Speed camera"))
            for (inc in engine.route.incidents) {
                val a = engine.alongOfIndex(inc.startIdx)
                if (inc.startIdx >= 0 && a >= along) items.add(Triple(a - along, "⚠", inc.description.ifEmpty { inc.type.ifEmpty { "Incident" } }))
            }
            val cg = engine.route.congestion
            var i = 0
            while (i < cg.size) {
                if (cg[i] == "heavy" || cg[i] == "severe") {
                    val a = engine.alongOfIndex(i)
                    if (a >= along) { items.add(Triple(a - along, "🚦", if (cg[i] == "severe") "Standstill traffic" else "Heavy traffic")); break }
                }
                i++
            }
            items.sortBy { it.first }
            if (items.isEmpty()) turnsList.addView(noteRow("No reports ahead on your route."))
            items.take(10).forEachIndexed { n, (d, icon, label) ->
                val r = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(20), dp(18), dp(20), dp(18))
                    setBackgroundColor(if (n % 2 == 0) pal.bg else pal.card)
                }
                r.addView(TextView(act).apply { text = icon; textSize = 30f }, LinearLayout.LayoutParams(dp(64), -2))
                val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                c.addView(TextView(act).apply { text = Units.distanceShort(d); textSize = 26f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
                c.addView(TextView(act).apply { text = label; textSize = 20f; setTextColor(pal.accent); setTypeface(typeface, Typeface.BOLD) })
                r.addView(c)
                turnsList.addView(r)
            }
        }
    }

    private fun noteRow(t: String) = TextView(act).apply {
        text = t; textSize = 18f; setTextColor(pal.sub); setBackgroundColor(pal.bg)
        setPadding(dp(20), dp(24), dp(20), dp(24))
    }

    private fun turnRow(type: String, mod: String, dist: Double, name: String, ref: String, alt: Boolean): View {
        val r = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
            setBackgroundColor(if (alt) pal.bg else pal.card)
        }
        r.addView(ArrowView(act).apply { color = pal.text; set(type, mod) }, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(18) })
        val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        c.addView(TextView(act).apply { text = Units.distanceShort(dist); textSize = 28f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
        val nr = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (ref.isNotEmpty()) nr.addView(TextView(act).apply {
            text = ref
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#FF9F1A"))
            background = Ui.round(Color.parseColor("#1F4FA3"), dp(8).toFloat())
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        nr.addView(TextView(act).apply {
            text = name; textSize = 22f; setTextColor(pal.accent); setTypeface(typeface, Typeface.BOLD)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        c.addView(nr)
        r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        return r
    }

    // ------------------------------------------------------------------ refresh

    private fun applyCamera() {
        if (!follow || overviewMode || ended) return
        val fix = engine.currentFix()
        val centre = if (!sim && offM > 40.0 && rawPos != null) rawPos!! else fix.snapped
        val bearing = if (northUp) 0.0 else (if (offM > 40.0) rawBearing else null) ?: fix.bearing
        try {
            mv.mapboxMap.setCamera(
                CameraOptions.Builder()
                    .center(centre)
                    .zoom(if (speed > 20) 16.0 else 17.0)
                    .bearing(bearing)
                    .pitch(if (northUp) 0.0 else 50.0)
                    .padding(EdgeInsets(mv.height * (if (northUp) 0.22 else 0.35), 0.0, 0.0, 0.0))
                    .build()
            )
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Camera update failed: ${e.message}")
        }
        compassView.bearing = bearing.toFloat()
    }

    private fun updateBubbles() {
        val show = follow && !overviewMode
        val steps = engine.route.steps
        val idx = engine.stepIndex()
        for (k in 0..1) {
            val b = bubbles[k]
            val nxt = steps.getOrNull(idx + k + 1)
            val name = nxt?.name.orEmpty()
            val at = engine.stepEndAlong(idx + k)
            if (!show || nxt == null || name.isEmpty() || nxt.type == "arrive" || at - engine.along > 1500 || at - engine.along < 0) {
                b.visibility = View.GONE
                continue
            }
            try {
                val sc = mv.mapboxMap.pixelForCoordinate(engine.pointAt(at))
                b.text = name
                b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                b.translationX = (sc.x - b.measuredWidth / 2).toFloat()
                b.translationY = (sc.y - b.measuredHeight - dp(14)).toFloat()
                b.visibility = View.VISIBLE
            } catch (_: Throwable) {
                b.visibility = View.GONE
            }
        }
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
                var text = due.minByOrNull { it.value.distanceAlong }!!.value.text
                val nxt = steps.getOrNull(idx + 1)
                if (northUp && Prefs.compassVoice(act) && nxt != null && nxt.type != "arrive" && nxt.type != "depart") {
                    text += VoiceGuide.heading(lang, nxt.bearingAfter.toDouble())
                }
                say(text)
            }
        }

        // Banner: the closest one that is due.
        val banners = cur?.banners.orEmpty()
        val banner = banners.filter { it.distanceAlong >= remain }.minByOrNull { it.distanceAlong } ?: banners.firstOrNull()
        val offRoute = !sim && offM > 40.0 && arrivedAt == 0L
        if (offRoute) {
            arrowView.visibility = View.GONE
            bannerDist.visibility = View.GONE
            bannerText.text = VoiceGuide.phrase(lang, "proceed")
            bannerText.textSize = 28f
            lanesRow.removeAllViews()
        } else {
            arrowView.visibility = View.VISIBLE
            bannerDist.visibility = View.VISIBLE
            bannerText.textSize = 24f
            arrowView.set(banner?.type ?: "", banner?.modifier ?: "")
            bannerDist.text = Units.distanceShort(remain)
            bannerText.text = banner?.text ?: cur?.name.orEmpty()
            lanesRow.removeAllViews()
            banner?.lanes?.forEach { lane ->
                lanesRow.addView(TextView(act).apply {
                    text = lane.directions.joinToString("") { dirGlyph(it) }.ifEmpty { "⬆" }
                    textSize = 24f
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setTextColor(if (lane.active) Color.BLACK else pal.sub)
                    background = Ui.round(if (lane.active) pal.accent else pal.chip, dp(8).toFloat())
                }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(4), 0) })
            }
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

        updateBar()

        // Map: marker and camera
        val fix = engine.currentFix()
        val markerAt = if (!sim && offM > 40.0 && rawPos != null) rawPos!! else fix.snapped
        try {
            mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(POS_SRC)?.geometry(markerAt)
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Marker update failed: ${e.message}")
        }
        applyCamera()
        updateBubbles()
        updateAlerts()
        if (turnsOpen && SystemClock.elapsedRealtime() - lastTurnsBuild > 1000) buildTurns()

        // Arrival
        if (engine.remainingRoute() < 25.0 && arrivedAt == 0L) {
            arrivedAt = SystemClock.elapsedRealtime()
            say(VoiceGuide.phrase(lang, "arrive"))
            Toast.makeText(act, VoiceGuide.phrase(lang, "arrive"), Toast.LENGTH_LONG).show()
        }
    }

    private fun dirGlyph(d: String): String = when (d) {
        "left" -> "⬅"
        "right" -> "➡"
        "slight left" -> "↖"
        "slight right" -> "↗"
        "sharp left" -> "↙"
        "sharp right" -> "↘"
        "uturn" -> "↩"
        else -> "⬆"
    }

    // ------------------------------------------------------------------ map layers

    private fun updateAlerts() {
        val kmh = speed * 3.6
        val limit = engine.speedLimitKmh()
        if (Prefs.speedSign(act) && limit > 0) {
            val over = Prefs.overspeed(act) && kmh > limit + Prefs.tolerance(act)
            signView.visibility = View.VISIBLE
            signView.text = limit.toInt().toString()
            signView.setTextColor(if (over) Color.WHITE else Color.BLACK)
            signView.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (over) Color.parseColor("#C62828") else Color.WHITE)
                setStroke(dp(5), Color.parseColor("#C62828"))
            }
        } else {
            signView.visibility = View.GONE
        }
        val now = SystemClock.elapsedRealtime()
        if (Prefs.overspeed(act) && limit > 0 && kmh > limit + Prefs.tolerance(act) && now - lastOverspeed > 30000) {
            lastOverspeed = now
            say(VoiceGuide.phrase(lang, "overspeed"))
        }

        // Cameras ahead
        var shown = false
        if (Prefs.cameras(act)) {
            val along = engine.along
            for ((i, c) in cams.withIndex()) {
                val d = c - along
                if (d in 0.0..800.0) {
                    if (!shown) {
                        camChip.text = "📷 Speed camera · ${Units.distanceShort(d)}"
                        shown = true
                    }
                    if (d <= 500.0 && camAlerted.add(i)) say(VoiceGuide.phrase(lang, "camera"))
                }
            }
        }
        camChip.visibility = if (shown) View.VISIBLE else View.GONE
    }

    private fun loadCams() {
        if (!Prefs.cameras(act)) return
        val eng = engine
        camAlerted.clear()
        cams = emptyList()
        thread {
            val pts = Cameras.fetch(eng.route.points)
            act.runOnUiThread {
                if (ended || eng !== engine) return@runOnUiThread
                val on = pts.mapNotNull { p -> eng.alongOf(p)?.let { p to it } }
                cams = on.map { it.second }.sorted()
                try {
                    mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(CAM_SRC)
                        ?.featureCollection(FeatureCollection.fromFeatures(on.map { Feature.fromGeometry(it.first) }))
                } catch (e: Throwable) {
                    NovaLog.warn("NAV", "Could not draw cameras: ${e.message}")
                }
            }
        }
    }

    private fun checkFaster() {
        val from = engine.currentFix().snapped
        val eng = engine
        thread {
            val (list, fail) = Providers.routes(act, from, dest, lang)
            act.runOnUiThread {
                if (ended || eng !== engine || fail != null || list.isNullOrEmpty()) return@runOnUiThread
                val best = list[0]
                val remain = eng.remainingSeconds()
                val saves = remain - best.durationS
                if (saves >= maxOf(120.0, remain * 0.1)) {
                    offerRoute = best
                    offerText.text = "Faster route: saves ${Math.round(saves / 60.0)} min"
                    offerBox.visibility = View.VISIBLE
                    offerHideAt = SystemClock.elapsedRealtime() + 20000
                    say(VoiceGuide.phrase(lang, "faster"))
                    NovaLog.info("NAV", "Faster route offered: saves ${Math.round(saves / 60.0)} min")
                }
            }
        }
    }

    private fun routeHex(): String = String.format("#%06X", 0xFFFFFF and pal.accent)

    private fun hideOffer() {
        offerBox.visibility = View.GONE
        offerHideAt = 0L
        offerRoute = null
    }

    private fun switchToOffer() {
        val r = offerRoute ?: return
        hideOffer()
        engine = NavEngine(r)
        spoken.clear()
        offCount = 0
        drawRoute()
        loadCams()
        say(VoiceGuide.phrase(lang, "rerouted"))
        NovaLog.info("NAV", "Switched to the faster route")
        refresh()
    }

    private fun put(style: Style, layer: LineLayer) {
        if (style.styleLayerExists(POS_LAYER)) style.addLayerBelow(layer, POS_LAYER) else style.addLayer(layer)
    }

    private fun drawRoute() {
        val style = mv.mapboxMap.style ?: return
        try {
            removeRouteLayers(style)
            val r = engine.route
            val pts = r.points
            style.addSource(geoJsonSource(ROUTE_SRC) { geometry(LineString.fromLngLats(pts)) })
            put(style, lineLayer(CASING_LAYER, ROUTE_SRC) {
                lineColor("#FFFFFF"); lineWidth(13.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            put(style, lineLayer(ROUTE_LAYER, ROUTE_SRC) {
                lineColor(routeHex()); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            val levels = listOf("moderate" to "#FFB300", "heavy" to "#E53935", "severe" to "#7B1010")
            val c = r.congestion
            for ((k, lv) in levels.withIndex()) {
                val lines = ArrayList<List<Point>>()
                var i = 0
                while (i < c.size && i < pts.size - 1) {
                    if (c[i] == lv.first) {
                        var j = i
                        while (j + 1 < c.size && j + 1 < pts.size - 1 && c[j + 1] == lv.first) j++
                        lines.add(pts.subList(i, j + 2))
                        i = j + 1
                    } else i++
                }
                if (lines.isEmpty()) continue
                style.addSource(geoJsonSource("$CONG_SRC$k") { geometry(MultiLineString.fromLngLats(lines)) })
                put(style, lineLayer("$CONG_LAYER$k", "$CONG_SRC$k") {
                    lineColor(lv.second); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
                })
            }
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not draw the route", e)
        }
    }

    private fun removeRouteLayers(style: Style) {
        for (k in 0..2) {
            try { style.removeStyleLayer("$CONG_LAYER$k") } catch (_: Throwable) {}
            try { style.removeStyleSource("$CONG_SRC$k") } catch (_: Throwable) {}
        }
        for (id in listOf(ROUTE_LAYER, CASING_LAYER)) try { style.removeStyleLayer(id) } catch (_: Throwable) {}
        try { style.removeStyleSource(ROUTE_SRC) } catch (_: Throwable) {}
    }

    private fun removeLayers() {
        val style = mv.mapboxMap.style ?: return
        removeRouteLayers(style)
        try { style.removeStyleLayer(POS_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleLayer(CAM_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(CAM_SRC) } catch (_: Throwable) {}
        try { style.removeStyleSource(POS_SRC) } catch (_: Throwable) {}
    }

    companion object {
        private const val ROUTE_SRC = "nav-route-src"
        private const val ROUTE_LAYER = "nav-route"
        private const val CASING_LAYER = "nav-casing"
        private const val POS_SRC = "nav-pos-src"
        private const val POS_LAYER = "nav-pos"
        private const val CAM_SRC = "nav-cam-src"
        private const val CAM_LAYER = "nav-cam"
        private const val CONG_SRC = "nav-cong-src-"
        private const val CONG_LAYER = "nav-cong-"
    }
}
