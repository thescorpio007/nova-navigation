package com.nova.navigation

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mapbox.common.MapboxOptions
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapLoadingErrorCallback
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.gestures.addOnMapClickListener
import com.mapbox.maps.plugin.gestures.addOnMapLongClickListener
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener
import com.mapbox.maps.plugin.locationcomponent.createDefault2DPuck
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.scalebar.scalebar
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Stage 2: search a destination, see every route: the chosen one in colour, the others in grey. */
class MainActivity : NovaActivity() {

    private lateinit var root: FrameLayout
    internal var mapView: MapView? = null
    private var follow = true
    internal var lastPoint: Point? = null
    private var styleReady = false
    private var mapSig = ""

    internal var routes: List<Routing.RouteInfo> = emptyList()
    internal var selected = 0
    internal var destination: Routing.Place? = null
    /** Stops between the start and the destination (Add a stop, voice trip planner). */
    internal var vias: List<Routing.Place> = emptyList()
    internal var fromPlace: Routing.Place? = null
    internal var simMode = false
    internal var departAt: String? = null
    internal var overviewMessage: String? = null
    internal var overviewLoading = false
    private lateinit var overview: Overview
    private var menuBtn: View? = null
    private var drawnLayerIds = ArrayList<String>()
    private var drawnSourceIds = ArrayList<String>()

    private lateinit var searchBox: EditText
    private lateinit var resultsBox: LinearLayout
    private lateinit var sheet: LinearLayout
    private lateinit var listScroll: ScrollView
    private var foldBar: NTextView? = null
    private var foldCount = 0
    private var recenterBtn: View? = null
    private var menuBase = 0
    private var carChip: TextView? = null
    private var menuLayer: FrameLayout? = null
    private var expanded = false
    private var searchRunnable: Runnable? = null
    private var nav: NavSession? = null
    /** True while a trip is running: the route screen must stay hidden (build 51). */
    internal val navigating: Boolean get() = nav != null

    /** A language change redraws this screen only when no trip is running. */
    override fun canRedraw(): Boolean = nav == null
    private val chrome = ArrayList<View>()
    private var satBadge: SatBadge? = null
    private var sheetBack: View? = null
    private var sheetClose: View? = null
    private var focusSink: View? = null
    private var resumeChecked = false
    private var mapCol: LinearLayout? = null
    private var mapCol2: LinearLayout? = null
    private var zoomCol: LinearLayout? = null
    private var zoomIn: TextView? = null
    private var zoomOut: TextView? = null
    private var linkBtn: TextView? = null
    private var menuLiftPx = 0
    private val origMainTs = HashMap<View, Float>()
    private var glNote: String? = null
    private var hubOn = false
    private val hubStopTask = Runnable {
        if (hubOn && nav == null) { hubOn = false; LocationHub.stop(); NovaLog.info("GPS", "GPS stopped after the wait time away from Nova") }
    }
    private var lastLocSave = 0L
    /** When the last position arrived from the phone; the locate button is green only while it is fresh (15 s). */
    private var lastFixAt = 0L
    private var gpsLabel: TextView? = null
    private var gpsGreen: Boolean? = null
    internal lateinit var pal: Theme.Pal

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == RESULT_OK && !t.isNullOrBlank()) onHeard(t)
    }

    /** A spoken trip with stops or a petrol station: show the plan and up to 3 ranked petrol proposals. Nothing starts by itself. */
    private fun planTrip(t: String) {
        val here = lastPoint ?: lastKnown()
        if (here == null) { T.toast(this, "Waiting for your GPS position… try again in a moment.", Toast.LENGTH_LONG).show(); return }
        T.toast(this, "Planning your trip…", Toast.LENGTH_LONG).show()
        thread {
            val tokens = TripPlanner.parse(this, t)
            if (tokens == null) { runOnUiThread { voiceTop3(t) }; return@thread }
            val (plan, err) = try { TripPlanner.build(this, tokens, here) } catch (e: Throwable) { NovaLog.error("PLAN", "Planner failed", e); null to "Planning failed: ${e.message ?: e.javaClass.simpleName}" }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (plan == null) { T.toast(this, err ?: "No plan.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val title = T.t("Your plan") + ": " + plan.summary
                val msg = T.t("Heard") + ": \"" + t + "\". " + T.t("Speech can be misheard: check the plan before you go.")
                if (plan.options.isEmpty()) {
                    TBuilder(this).setTitle(title).setMessage(msg)
                        .setPositiveButton("Show the route") { _, _ -> applyPlan(plan, null) }
                        .setNegativeButton("Cancel", null).show()
                } else {
                    val items = plan.options.map { TripPlanner.optionText(it) }
                    val ad = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
                        override fun getView(i: Int, v: View?, parent: android.view.ViewGroup): View {
                            val tv = super.getView(i, v, parent) as TextView
                            tv.textSize = 19f; tv.setPadding(dp(20), dp(16), dp(20), dp(16)); tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                            return tv
                        }
                    }
                    TBuilder(this).setTitle(title).setMessage(msg)
                        .setAdapter(ad) { _, i -> applyPlan(plan, plan.options[i]) }
                        .setNegativeButton("Cancel", null).show()
                }
            }
        }
    }

    private fun applyPlan(plan: TripPlanner.Plan, o: TripPlanner.Option?) {
        resultsBox.removeAllViews()
        collapse()
        simMode = false; fromPlace = null; departAt = null
        if (o == null) { vias = plan.before; destination = plan.finalPlace }
        else {
            val s = Routing.Place(o.station.name.ifBlank { "Petrol station" }, "", Point.fromLngLat(o.station.lon, o.station.lat))
            if (plan.after.isEmpty()) { vias = plan.before; destination = s }
            else { vias = plan.before + s + plan.after.dropLast(1); destination = plan.after.last() }
        }
        searchBox.setText(destination?.name ?: "")
        fetchRoutes(false)
    }

    /** After a spoken search: the three best places as big buttons to tap. */
    private fun voiceTop3(t: String) {
        val near = lastPoint
        val lang = Prefs.guideLang(this)
        thread {
            val (places, _) = Providers.search(this, t, near, lang)
            val top = places.orEmpty().take(3)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (top.isEmpty()) { T.toast(this, "No place found for what you said.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val items = top.map { it.name + "\n" + it.detail }
                val ad = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
                    override fun getView(i: Int, v: View?, parent: android.view.ViewGroup): View {
                        val tv = super.getView(i, v, parent) as TextView
                        tv.textSize = 20f; tv.setPadding(dp(20), dp(18), dp(20), dp(18)); tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                        return tv
                    }
                }
                TBuilder(this).setTitle(T.t("Which one?"))
                    .setAdapter(ad) { _, i -> VoiceLearn.learn(this, t, top[i]); chooseDestination(top[i]) }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    // ---- position dot and following (build 65): both come from Nova's own merged position, not from the map engine's feed
    private var dotView: MainDotView? = null
    private var dotHave = false
    private var dotLat = 0.0
    private var dotLon = 0.0
    private var tgtLat = 0.0
    private var tgtLon = 0.0
    private var dotBearing = 0.0
    private var dotMoving = false
    private var tgtSpeed = 0f
    private var lastStepNs = 0L
    private var dotRunning = false
    private var camLat = 999.0
    private var camLon = 999.0
    private var zoomPending = true
    private var userMoved = false
    private var userMoveAt = 0L
    private var lastWatch = 0L
    private var lastRepairLog = 0L
    private var hubListening = false
    private val hubFixL: (android.location.Location, String) -> Unit = { l, _ -> onHubFix(l) }

    private fun listenHub() {
        if (hubListening) return
        hubListening = true
        LocationHub.addListener(hubFixL)
    }

    private fun unlistenHub() {
        if (!hubListening) return
        hubListening = false
        LocationHub.removeListener(hubFixL)
    }

    private fun onHubFix(l: android.location.Location) {
        val point = Point.fromLngLat(l.longitude, l.latitude)
        lastPoint = point
        lastFixAt = android.os.SystemClock.elapsedRealtime()
        tgtLat = l.latitude
        tgtLon = l.longitude
        if (!dotHave) { dotLat = tgtLat; dotLon = tgtLon; dotHave = true }
        tgtSpeed = if (l.hasSpeed()) l.speed else 0f
        if (l.hasBearing() && l.hasSpeed() && l.speed > 2f) { dotBearing = l.bearing.toDouble(); dotMoving = true }
        else if (l.hasSpeed() && l.speed < 1f) dotMoving = false
        updateLocateButton()
        Ai.Context.where = { lastPoint?.let { "Current position: %.5f, %.5f.".format(java.util.Locale.US, it.latitude(), it.longitude()) } ?: "" }
        val now = System.currentTimeMillis()
        if (now - lastLocSave > 60_000) { lastLocSave = now; Prefs.setLastLoc(this, point.latitude(), point.longitude()) }
    }

    /** Build 223: driven by the screen frames at the rate DisplayRate allows (starts at 30 per second). */
    private val dotTask = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!dotRunning) return
            DisplayRate.onFrame(frameTimeNanos)
            if (DisplayRate.due(frameTimeNanos)) {
                val s0 = System.nanoTime()
                try { dotStep() } catch (e: Throwable) { NovaLog.warn("POS", "Dot step failed: ${e.message}") }
                try { nav?.smoothFrame() } catch (e: Throwable) { NovaLog.warn("NAV", "Smooth frame failed: ${e.message}") }
                DisplayRate.stepDone(System.nanoTime() - s0, dotMoving)
            }
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private fun startDotLoop() {
        android.view.Choreographer.getInstance().removeFrameCallback(dotTask)
        val hz = try { (getSystemService(WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.refreshRate } catch (_: Throwable) { 60f }
        DisplayRate.start(hz)
        lastStepNs = 0L
        dotRunning = true
        android.view.Choreographer.getInstance().postFrameCallback(dotTask)
    }
    private fun stopDotLoop() {
        dotRunning = false
        try { android.view.Choreographer.getInstance().removeFrameCallback(dotTask) } catch (_: Throwable) {}
    }

    private fun followNow(): Boolean = follow && routes.isEmpty() && !simMode && nav == null

    /** Build 162: the open search panel no longer stops following; only a typed search (pins and results on the map) does. */
    private fun panelBlocks(): Boolean = expanded && ::searchBox.isInitialized && !searchBox.text.isNullOrBlank()
    private var lastPadKey = ""

    /** The free map area: the panel covers the bottom (phone) or the left side (wide screen); the dot is centred in what is left. */
    private fun freePadding(): EdgeInsets {
        if (!expanded || !::sheet.isInitialized || sheet.visibility != View.VISIBLE) return EdgeInsets(0.0, 0.0, 0.0, 0.0)
        return if (sideMode) EdgeInsets(0.0, sheet.width.toDouble(), 0.0, 0.0) else EdgeInsets(0.0, 0.0, sheet.height.toDouble(), 0.0)
    }

    /** About 20 times a second: the dot glides to the newest position, the map follows it, and a check repairs a missing dot. */
    private fun dotStep() {
        val mv = mapView ?: return
        val dv = dotView ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val showIt = dotHave && nav == null && !(::overview.isInitialized && overview.isOpen)
        if (!showIt) { if (dv.visibility != View.GONE) dv.visibility = View.GONE; return }
        // Build 223: between two GPS fixes the dot keeps going at the last speed and heading (at most 1 s), and glides to that predicted spot
        val nowNs = System.nanoTime()
        val dt = if (lastStepNs == 0L) 0.033 else ((nowNs - lastStepNs) / 1e9).coerceIn(0.005, 0.25)
        lastStepNs = nowNs
        var pLat = tgtLat
        var pLon = tgtLon
        if (dotMoving && tgtSpeed > 2f) {
            val ahead = ((now - lastFixAt) / 1000.0).coerceIn(0.0, 1.0)
            val d = tgtSpeed * ahead
            val br = Math.toRadians(dotBearing)
            pLat += d * Math.cos(br) / 111_320.0
            pLon += d * Math.sin(br) / (111_320.0 * Math.cos(Math.toRadians(tgtLat)))
        }
        val dLat = pLat - dotLat
        val dLon = pLon - dotLon
        if (Math.abs(dLat) > 0.0005 || Math.abs(dLon) > 0.0005) { dotLat = pLat; dotLon = pLon }
        else { val a = 1.0 - Math.exp(-dt / 0.18); dotLat += dLat * a; dotLon += dLon * a }
        val sc = mv.mapboxMap.pixelForCoordinate(Point.fromLngLat(dotLon, dotLat))
        val half = dv.layoutParams.width / 2f
        dv.translationX = (sc.x - half).toFloat()
        dv.translationY = (sc.y - half).toFloat()
        val h = (dotBearing - mv.mapboxMap.cameraState.bearing).toFloat()
        if (dv.showHeading != dotMoving || Math.abs(dv.heading - h) > 0.5f) { dv.showHeading = dotMoving; dv.heading = h; dv.invalidate() }
        if (dv.visibility != View.VISIBLE) dv.visibility = View.VISIBLE
        // after a manual move the map comes back to the position by itself (15 s), on the main screen only
        if (userMoved && !follow && routes.isEmpty() && !simMode && !panelBlocks() && now - userMoveAt > 15_000 && lastFixAt != 0L && now - lastFixAt < 15_000) {
            follow = true; userMoved = false
        }
        if (followNow() && !panelBlocks()) {
            val pad = freePadding()
            val padKey = "${pad.left.toInt()}/${pad.bottom.toInt()}"
            val padChanged = padKey != lastPadKey
            if (Math.abs(dotLat - camLat) > 1e-7 || Math.abs(dotLon - camLon) > 1e-7 || zoomPending || padChanged) {
                camLat = dotLat; camLon = dotLon
                val b = CameraOptions.Builder().center(Point.fromLngLat(dotLon, dotLat)).bearing(0.0).pitch(0.0)
                if (padChanged) { b.padding(pad); lastPadKey = padKey }
                if (zoomPending) { b.zoom(16.0); zoomPending = false }
                mv.mapboxMap.setCamera(b.build())
            }
        }
        if (now - lastWatch > 2000) { lastWatch = now; dotWatchdog(now) }
    }

    /** Every 2 s while a fresh position exists: the dot and the map must be where the position is; if not, repair and write a POS line. */
    private fun dotWatchdog(now: Long) {
        val mv = mapView ?: return
        val dv = dotView ?: return
        if (LocationHub.ageS() > 5.0) return
        var why = ""
        if (dv.parent !== root) {
            try { (dv.parent as? ViewGroup)?.removeView(dv); root.addView(dv, 1) } catch (_: Throwable) {}
            why = "dot was not on the screen"
        } else if (Math.abs(dotLat - tgtLat) > 0.0007 || Math.abs(dotLon - tgtLon) > 0.0007) {
            dotLat = tgtLat; dotLon = tgtLon
            why = "dot was behind the position"
        }
        if (followNow() && !panelBlocks()) {
            val c = mv.mapboxMap.cameraState.center
            if (Math.abs(c.latitude() - dotLat) > 0.0004 || Math.abs(c.longitude() - dotLon) > 0.0004) {
                camLat = 999.0
                why = if (why.isEmpty()) "map was not following" else "$why, map was not following"
            }
        }
        if (why.isNotEmpty() && now - lastRepairLog > 30_000) {
            lastRepairLog = now
            NovaLog.warn("POS", "Repaired: $why (fix ${"%.1f".format(LocationHub.ageS())} s old, source ${LocationHub.lastSource}, accuracy ${LocationHub.lastLoc?.accuracy?.toInt() ?: -1} m)")
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var polling = false
    private var asking = false
    private var lastStatusPush = 0L
    private val answered = HashSet<String>()

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            pollRelay()
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        UpdateFlow.driving = { nav != null }
        try { MapUpdateJob.schedule(applicationContext) } catch (_: Throwable) {}
        try { watchNet() } catch (e: Throwable) { NovaLog.warn("MAP", "Network watch not started: ${e.message}") }
        try { OfflineMaps.dedupe(applicationContext) } catch (_: Throwable) {}
        try { BaseMaps.probeS2Async(applicationContext) } catch (_: Throwable) {}
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root = FrameLayout(this)
        setContentView(root)
        // build 214: when the keyboard opens the window shrinks and the Menu button rose above it; push it back down so it stays behind the keyboard
        try {
            val dv = window.decorView
            dv.viewTreeObserver.addOnGlobalLayoutListener {
                try {
                    val r = android.graphics.Rect(); dv.getWindowVisibleDisplayFrame(r)
                    val full = dv.rootView.height
                    val kb = full - r.bottom
                    val open = kb > full * 0.15f
                    menuBtn?.translationY = if (open) kb.toFloat() else 0f
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    override fun onStart() {
        super.onStart()
        KeepGpsService.stop(this)
        if (nav != null) return      // a trip is running: keep its screen as it is
        askStorage()
        Theme.apply(this)
        pal = Theme.pal(this)
        root.setBackgroundColor(pal.bg)
        handler.removeCallbacks(hubStopTask)
        if (!hubOn) { LocationHub.start(this); hubOn = true }
        listenHub()
        Prefs.setShutOff(this, false)
        UpdateJob.cancel(this)
        UpdateWatcher.start(this)
        CarLink.commandHandler = { j, from -> runOnUiThread { try { handleCarCommand(j, from) } catch (e: Throwable) { NovaLog.error("CARLINK", "Command failed", e); CarLink.ack(j.optString("cid"), "fail", 0, "Could not run the command.") } } }
        try { if (Prefs.carLinkOn(this) && CarLink.status == "Off") CarLink.start(this) } catch (_: Throwable) {}
        buildScreen()
    }

    override fun onResume() {
        super.onResume()
        refreshLink()
        if (intent?.hasExtra("link_lat") == true || intent?.hasExtra("link_q") == true) handler.postDelayed({ handleLink(intent) }, 700)
        polling = true
        handler.postDelayed(pollTask, 5_000)
        handler.postDelayed(gpsTask, 1_000)
        startDotLoop()
        camLat = 999.0
        lastWatch = 0L
        UpdateWatcher.foreground = this
        handler.postDelayed({ try { TripShare.askPending(this) } catch (_: Throwable) {} }, 2500)
        handler.postDelayed({ try { RouteShare.askPending(this) } catch (_: Throwable) {} }, 3300)
        handler.removeCallbacks(autoMapTask)
        handler.postDelayed(autoMapTask, 20_000)
        if (intent?.getBooleanExtra("update", false) == true) {
            intent.removeExtra("update")
            Prefs.setUpdateSnoozeUntil(this, 0L)
            UpdateFlow.run(this, manual = true)
        } else if (NovaFlavor.LITE && System.currentTimeMillis() >= Prefs.updateSnoozeUntil(this)) {
            UpdateFlow.run(this, manual = false)
        } else if (UpdateWatcher.due(this)) {
            UpdateFlow.run(this, manual = false)
        }
        connectorNotice()
        offlineUpdateCard()
        reloadMapIfChanged()
        try {
            if (BootGuard.takeNotice(this)) {
                TBuilder(this).setTitle("Nova started with default settings")
                    .setMessage("Nova crashed twice when it opened, so it started again with default settings (your provider keys were kept). The settings it had are saved: Settings 11.4 puts them back, but that may cause the crash again. The error is in Download/NovaNavigation/Logs.")
                    .setPositiveButton("OK", null).show()
            }
        } catch (_: Throwable) {}
        try {
            if (nav == null) {
                SavedRoutes.pendingStart?.let { id -> SavedRoutes.pendingStart = null; showSavedRoute(id); autoStartIfAsked() }
                SavedRoutes.askRoom(this) { }
                SavedRoutes.refreshUsual(this)
            }
        } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Resume hook failed: ${e.message}") }
    }

    /** Build 156: a route shared by a family phone was accepted: its route screen opens with Start ready. */
    fun openSharedRoute(id: String) {
        if (nav != null) return
        SavedRoutes.pendingStart = null
        showSavedRoute(id)
        autoStartIfAsked()
    }

    private var autoDlg: android.app.AlertDialog? = null

    /** Build 213: the linked device found a faster route while this device (without internet) leads the trip. */
    fun offerFasterRoute(saveMin: Int, from: String, r: Routing.RouteInfo) {
        if (nav == null) return
        Recovery.card(this, pal, "Faster route found", T.t("Saves about") + " " + saveMin + " " + T.t("min") + " (" + from + ")", listOf(
            "Take it" to {
                val d = destination
                val fp = fromPlace
                NovaLog.info("SUGGEST", "Faster route taken (saves $saveMin min)")
                nav?.end(false, keepTrip = true)
                handler.postDelayed({
                    if (d != null && nav == null) {
                        destination = d; fromPlace = fp; routes = listOf(r); selected = 0
                        startNavigation()
                    }
                }, 900)
            },
            "Ignore" to { NovaLog.info("SUGGEST", "Faster route ignored") }), 30_000L)
    }

    /** Build 213: a trip arrived while this one is being driven. */
    fun offerNewTripWhileDriving(id: String, from: String, label: String) {
        Recovery.card(this, pal, "New trip", from + ": " + label, listOf(
            "Start" to {
                NovaLog.info("ROUTESHARE", "New trip chosen while driving: the current trip ends")
                nav?.end(false)
                SavedRoutes.pendingAuto = false
                handler.postDelayed({ RouteShare.startNow(this, id) }, 600)
            },
            "Keep current" to { RouteShare.keepForLater(this, id) }), 0L)
    }

    /** Build 211: a trip shared by the owner phone starts by itself on the car box after a few seconds; Cancel stops it. */
    private fun autoStartIfAsked() {
        if (!SavedRoutes.pendingAuto) return
        SavedRoutes.pendingAuto = false
        if (nav != null || routes.isEmpty()) return
        var left = Prefs.boxAutoStartS(this)
        val d = android.app.AlertDialog.Builder(this).setTitle(T.t("Trip from the phone"))
            .setMessage("")
            .setNegativeButton(T.t("Cancel")) { dd, _ -> autoDlg = null; dd.dismiss() }
            .setPositiveButton(T.t("Start now")) { dd, _ -> autoDlg = null; dd.dismiss(); if (nav == null) startNavigation() }
            .setCancelable(false).create()
        autoDlg = d
        d.show()
        NovaLog.info("ROUTESHARE", "Auto start in $left s (the box leads from then on)")
        val tick = object : Runnable {
            override fun run() {
                if (autoDlg !== d || !d.isShowing) return
                if (left <= 0) { autoDlg = null; d.dismiss(); if (nav == null) startNavigation(); return }
                d.setMessage((destination?.name ?: "") + "\n\n" + T.t("Starting in") + " " + left + " s")
                left--
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(tick)
    }

    /** Build 156: Share route (menu and navigation button). */
    fun shareRouteNow() {
        val n = nav
        if (n != null) { n.shareRoute(); return }
        val r = routes.getOrNull(selected); val d = destination
        if (r == null || d == null) { T.toast(this, "Plan a route first, then share it.", Toast.LENGTH_LONG).show(); return }
        RouteShare.pick(this, r, fromPlace?.name ?: "", d.name, d.point)
    }

    /** Build 84: a saved route is shown ready to go (Go now); it is driven exactly as saved, so it works with no data. */
    private fun showSavedRoute(id: String) {
        val sv = SavedRoutes.list(this).firstOrNull { x -> x.id == id } ?: return
        val r = SavedRoutes.get(this, id)
        if (r == null) { T.toast(this, "This saved route could not be opened.", Toast.LENGTH_LONG).show(); return }
        simMode = false; departAt = null; vias = emptyList()
        destination = Routing.Place(sv.destName, "", sv.dest())
        fromPlace = Routing.Place(sv.fromName.ifEmpty { "Start" }, "", sv.from())
        routes = listOf(r); selected = 0
        overviewMessage = null
        drawRoutes(); fitToRoutes(); overview.show()
        NovaLog.info("SAVEDROUTE", "Saved route to ${sv.destName} opened (${if (SavedRoutes.online(this)) "online" else "no data"})")
        if (!SavedRoutes.online(this)) T.toast(this, "No data: this saved route works with its saved map. Press Go now.", Toast.LENGTH_LONG).show()
    }

    /** The base map or layers were changed (Settings 2 or the Layers button): load the map style again. */
    private fun reloadMapIfChanged() {
        val mv = mapView ?: return
        val sig = BaseMaps.signature(this, pal.night)
        if (sig == mapSig || !styleReady) return
        mapSig = sig
        styleReady = false
        mv.mapboxMap.loadStyle(BaseMaps.styleUri(this, pal.night)) { st ->
            styleReady = true
            BaseMaps.apply(this, st, pal.night)
            BaseMaps.takeNote()?.let { n -> T.toast(this, n, Toast.LENGTH_LONG).show() }
            if (routes.isNotEmpty()) drawRoutes()
            try { nav?.onStyleReloaded() } catch (e: Throwable) { NovaLog.warn("NAV", "Trip layers not redrawn: ${e.message}") }
            if (nav == null) BaseMaps.takeBanner()?.let { n -> T.toast(this, n, Toast.LENGTH_SHORT).show() }
            try { PoiMap.start(this, mv); PoiMap.changed(); RoadEventsMap.start(this, mv); RoadEventsMap.changed() } catch (_: Throwable) {}
        }
    }

    /** Once a day at most: a country map older than 30 days can be refreshed (Later is the default). */
    private fun offlineUpdateCard() {
        try {
            val day = System.currentTimeMillis() / 86_400_000L
            if (nav != null || Prefs.offlineAskedDay(this) == day) return
            val m = OfflineMaps.dueForUpdate(this) ?: return
            Prefs.setOfflineAskedDay(this, day)
            TBuilder(this).setTitle("Update the map of ${m.name}?")
                .setMessage("This map is older than 30 days. Only map pieces that expired are fetched again. It may use your mobile data.")
                .setNegativeButton("Later", null)
                .setPositiveButton("Update") { _, _ ->
                    var handle: com.mapbox.common.Cancelable? = null
                    var cancelled = false
                    val dlg = TBuilder(this).setTitle("Updating ${m.name}").setMessage("0 %").setCancelable(false)
                        .setNegativeButton("Cancel download") { _, _ -> cancelled = true; try { handle?.cancel() } catch (_: Throwable) {} }.show()
                    AutoGate.manual(this, "mb:" + m.name)
                    OfflineMaps.update(this, m, { pc -> runOnUiThread { dlg.setMessage("$pc %") } }, { h -> handle = h; h }) { err ->
                        runOnUiThread {
                            if (cancelled) return@runOnUiThread
                            dlg.dismiss()
                            T.toast(this, err ?: "Area saved for offline use ✔", Toast.LENGTH_LONG).show()
                        }
                    }
                }.show()
        } catch (e: Throwable) {
            NovaLog.warn("OFFLINE", "Update card failed: ${e.message}")
        }
    }

    override fun onPause() {
        if (UpdateWatcher.foreground === this) UpdateWatcher.foreground = null
        super.onPause()
        polling = false
        handler.removeCallbacks(pollTask)
        handler.removeCallbacks(gpsTask)
        stopDotLoop()
    }

    /** Build 70: leaving Nova during a trip turns it into a small floating window (picture-in-picture). */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        keepGpsAfterLeaving()
        try {
            if (nav != null && Prefs.pipOn(this) && android.os.Build.VERSION.SDK_INT >= 26 && !isInPictureInPictureMode) {
                enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(3, 4)).build())
                NovaLog.info("NAV", "Floating window started")
            }
        } catch (e: Throwable) { NovaLog.warn("NAV", "Floating window not started: ${e.javaClass.simpleName} ${e.message}") }
    }

    /** Build 139: the GPS stays locked for the time in Settings 10.4 while Nova is out of sight. */
    private fun keepGpsAfterLeaving() {
        try {
            if (nav != null || !hubOn) return
            val g = Prefs.gpsGraceMin(this)
            if (g < 0) return
            KeepGpsService.start(this, g)
        } catch (_: Throwable) {}
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        try { nav?.setPip(isInPictureInPictureMode) } catch (_: Throwable) {}
    }

    override fun onStop() {
        super.onStop()
        if (VoiceRec.recording) finishVoiceRec(false)
        unlistenHub()
        satBadge?.detach()
        PoiMap.stop()
        RoadEventsMap.stop()
        // The GPS keeps running while you move between Nova screens or visit another app for a while.
        val g = Prefs.gpsGraceMin(this)
        handler.removeCallbacks(hubStopTask)
        if (hubOn && g > 0) handler.postDelayed(hubStopTask, g * 60_000L)
        thread { DownloadStore.exportAll(applicationContext) }
    }

    // ---------------------------------------------------------------- screen

    private fun buildScreen() {
        try {
            buildScreenInner()
        } catch (e: Throwable) {
            NovaLog.error("MAP", "Could not build the map screen", e)
            root.removeAllViews()
            mapView = null
            message("The map could not start.\nThe problem was recorded in Settings › 22 · Issues & history.\n\nTap to retry.")
            root.setOnClickListener { root.setOnClickListener(null); buildScreen() }
            addMenuButton()
        }
    }

    private fun buildScreenInner() {
        root.removeAllViews()
        chrome.clear()
        nav = null
        mapView = null
        styleReady = false
        dotView = null

        val crashText = NovaLog.takeLastCrash()
        if (crashText != null) NovaLog.warn("RECOVERED", "The app closed unexpectedly last time: $crashText")
        // build 213: the card after a crash, a restart or Safe mode (the trip itself resumes in offerResume)
        val cardTrip = if (Recovery.recovered && Recovery.wasNav && Recovery.resumeOn(this)) TripResume.load(this)?.destName else null
        root.post { Recovery.onMainReady(this, pal, crashText, cardTrip) }

        val token = Prefs.mapboxToken(this)
        if (token.isEmpty() && !NovaFlavor.LITE) {
            message("Enter your Mapbox public token in Settings › 17.2 to start the map. Nova needs it for the map engine even when the map picture, search and routes use OpenStreetMap.")
        } else if (GlCheck.blocked(this).also { glNote = it } != null) {
            message(glNote ?: "")
            if (LiteSwitch.available(this)) {
                val sw = squareButton("Switch to Nova Lite") { LiteSwitch.offer(this) }
                sw.textSize = 20f
                sw.setPadding(dp(24), dp(14), dp(24), dp(14))
                root.addView(sw, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = dp(90) })
                root.post { LiteSwitch.askOnce(this) }
            }
        } else {
            MapboxOptions.accessToken = token
            // build 84: with the Record button on, the map is drawn on a TextureView, so screen pictures of the window show the map (a SurfaceView comes out black)
            val mv = MapView(this, MapInitOptions(this, textureView = Prefs.recShow(this) || GlCheck.mode(this) == 1))
            mapView = mv
            root.addView(mv, FrameLayout.LayoutParams(-1, -1))
            setStartCamera(mv)
            val dv = MainDotView(this)
            dv.visibility = View.GONE
            root.addView(dv, FrameLayout.LayoutParams(dp(56), dp(56)))
            dotView = dv
            zoomPending = true
            camLat = 999.0
            mv.mapboxMap.subscribeMapLoadingError(MapLoadingErrorCallback { err ->
                if (!BaseMaps.quiet(err.message)) BaseMaps.errLog(err.type.toString(), err.message)
                try { BaseMaps.onError(this, err.sourceId, err.message, mv.mapboxMap.style); if (BaseMaps.mapboxRefused(this, err.sourceId, err.message)) runOnUiThread { try { MapboxOptions.accessToken = Prefs.mapboxToken(this); reloadMapIfChanged() } catch (_: Throwable) {} }; BaseMaps.takeNote()?.let { n -> runOnUiThread { T.toast(this, n, Toast.LENGTH_LONG).show() } } } catch (_: Throwable) {}
            })
            mapSig = BaseMaps.signature(this, pal.night)
            mv.mapboxMap.loadStyle(BaseMaps.styleUri(this, pal.night)) { st ->
                NovaLog.info("MAP", "Style loaded (${if (pal.night) "night" else "day"}, ${BaseMaps.title(this)})")
                styleReady = true
                try { NovaTiles.list(this); NovaTiles.startNote(this); NovaTiles.takeRemovedNote()?.let { n -> T.toast(this, n, Toast.LENGTH_LONG).show() } } catch (_: Throwable) {}
                try { if (Prefs.baseMap(this) == "nova_test" && NovaTiles.hasAny(this) && !NovaTiles.coversHere(this)) T.toast(this, "No saved Nova map covers this place. Download one in Settings 3.10.", Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
                BaseMaps.apply(this, st, pal.night)
                BaseMaps.takeNote()?.let { n -> T.toast(this, n, Toast.LENGTH_LONG).show() }
                if (routes.isNotEmpty()) drawRoutes()
                try { PoiMap.start(this, mv); RoadEventsMap.start(this, mv); PoiMap.onGo = { p -> poiGo(p) } } catch (e: Throwable) { NovaLog.warn("POI", "Not started: ${e.message}") }
            }
            try {
                mv.mapboxMap.addOnMapClickListener { p -> onMapTap(p) }
                mv.mapboxMap.addOnMapLongClickListener { p -> onMapLong(p) }
            } catch (e: Throwable) {
                NovaLog.warn("MAP", "Could not add the map tap handlers: ${e.message}")
            }
            try {
                mv.scalebar.updateSettings {
                    enabled = true
                    isMetricUnits = true
                    position = Gravity.BOTTOM or Gravity.START
                    marginBottom = (if (sideMode) dp(16) else dp(108)).toFloat()
                    marginLeft = (if (sideMode) panelW() + dp(80) else dp(84)).toFloat()
                    isMetricUnits = true
                    ratio = 0.5f
                }
                mv.compass.updateSettings { enabled = false }
            } catch (e: Throwable) {
                NovaLog.warn("MAP", "Could not set the scale bar: ${e.message}")
            }
            askLocation()
            addSheet()
            addFloating()
            overview = Overview(this).also { it.build(root) }
        }
        addMenuButton()
        if (mapView != null) addMapColumn()
        if (mapView != null && !resumeChecked) { resumeChecked = true; offerResume() }
        addMenu()
        if (mapView != null && (simMode || routes.isNotEmpty() || destination != null)) {
            showSheet(false)
            overview.show()
        }
    }

    private fun message(text: String) {
        val tv = NTextView(this).apply {
            this.text = text
            textSize = 18f
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(tv, FrameLayout.LayoutParams(-1, -1))
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun squareButton(label: String, onClick: () -> Unit) = NTextView(this).apply {
        text = label
        textSize = 24f
        setTextColor(pal.text)
        background = Ui.round(pal.card, dp(14).toFloat())
        gravity = Gravity.CENTER
        elevation = dp(4).toFloat()
        setOnClickListener { onClick() }
    }

    private fun addMenuButton() {
        // Build 152: the menu button replaces the Settings button at the bottom right; fixed, always on top (Settings is the first menu item)
        val b = squareButton("☰") { showMenu(true) }
        b.elevation = dp(40).toFloat()
        b.translationZ = dp(20).toFloat()
        val mb = if (sideMode) dp(30) else dp(122)
        root.addView(b, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(12), mb) })
        chrome.add(b)
        menuBtn = b
        menuBase = mb
    }

    private fun roundBtn(label: String, size: Float = 22f, onClick: () -> Unit) = NTextView(this).apply {
        text = label
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(pal.text)
        background = Ui.round(pal.card, dp(25).toFloat())
        elevation = dp(4).toFloat()
        setOnClickListener { onClick() }
    }

    /** Right-hand buttons of the normal map: North, zoom in, zoom out, Layers, AI, satellite status. */
    private fun addMapColumn() {
        try {
            satBadge?.detach()
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val sb = SatBadge(this, pal, compact = true)
            val comp = CompassView(this).apply {
                bgColor = pal.card; ink = pal.text; accent = pal.accent
                northUp = Prefs.northUp(this@MainActivity)
                elevation = dp(4).toFloat()
                setOnClickListener {
                    val nu = !Prefs.northUp(this@MainActivity)
                    Prefs.setNorthUp(this@MainActivity, nu)
                    northUp = nu
                    mapView?.let { MapFit.reset(it) }
                    T.toast(this@MainActivity, if (nu) "North up" else "Heading up", Toast.LENGTH_SHORT).show()
                }
            }
            col.addView(comp, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(8) })
            col.addView(roundBtn("🗂") { MapItemsPanel.show(this) }, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(8) })
            satMainBtn = null
            if (Prefs.satButton(this)) {
                val sbt = roundBtn(if (BaseMaps.isSat(Prefs.baseMap(this))) "🗺" else "🛰") {}
                sbt.setOnClickListener { val nowSat = toggleSatellite(); sbt.text = if (nowSat) "🗺" else "🛰" }
                satMainBtn = sbt
                col.addView(sbt, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(14) })
            }
            col.addView(roundBtn("🤖") { openAi() }, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(8) })
            col.addView(sb.view, LinearLayout.LayoutParams(dp(50), dp(50)))
            root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, dp(40), dp(12), 0) })
            chrome.add(col)
            mapCol = col
            // Build 194: second column (wide screens) and zoom + / - on the left
            val c2 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            root.addView(c2, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
            chrome.add(c2); mapCol2 = c2
            val zc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            zoomIn = roundBtn("＋", 26f) { zoomMap(1.0) }.also { it.background = Ui.round(pal.card, dp(40).toFloat(), Color.parseColor("#2BC4F0"), dp(2)) }
            zoomOut = roundBtn("－", 26f) { zoomMap(-1.0) }.also { it.background = Ui.round(pal.card, dp(40).toFloat(), Color.parseColor("#2BC4F0"), dp(2)) }
            zc.addView(zoomIn, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(6) })
            zc.addView(zoomOut, LinearLayout.LayoutParams(dp(50), dp(50)))
            // Build 197: Link ON / OFF (car link + Nova Share + being seen nearby) in one tap
            linkBtn = NTextView(this).apply {
                gravity = Gravity.CENTER; setTextColor(pal.text); elevation = dp(4).toFloat()
                setOnClickListener { toggleLink() }
            }
            zc.addView(linkBtn, LinearLayout.LayoutParams(dp(50), dp(50)).apply { topMargin = dp(14) })
            refreshLink()
            root.addView(zc, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(120), 0, 0) })
            chrome.add(zc); zoomCol = zc
            satBadge = sb
            sb.attach()
            fitMapColumn(col)
            root.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) fitMapColumn(col) }
            root.viewTreeObserver.addOnGlobalLayoutListener { fitMapColumn(col) }
        } catch (e: Throwable) { NovaLog.warn("MAP", "Button column failed: ${e.message}") }
    }

    private var satMainBtn: TextView? = null

    /** Build 194: right buttons grouped at the top (portrait) or in two columns above the panel (wide screen), Menu a square at the bottom, zoom + / - on the left. Size and up/down come from Settings 2.18. */
    private fun fitMapColumn(col: LinearLayout) {
        try {
            val w = root.width; val h = root.height
            if (w <= 0 || h <= 0) return
            val c2 = mapCol2 ?: return
            val land = w > h
            val d = resources.displayMetrics.density
            val userF = Prefs.rbSize(this, land).coerceIn(50, 200) / 100f
            val gap = dp(8)
            val topM0 = dp(40)
            // lowest free point: the top of a full-width panel, else the bottom of the screen
            val limit = if (::sheet.isInitialized && sheet.visibility == View.VISIBLE && sheet.height > 0 && sheet.width >= w * 0.9) sheet.top else h - dp(8)
            val moveUp = (Prefs.rbMove(this, land) * d).toInt()
            val topM = (topM0 - (if (land) 0 else moveUp)).coerceIn(dp(4), max(dp(4), h / 2))
            val kids = ArrayList<View>()
            for (i in 0 until col.childCount) kids.add(col.getChildAt(i))
            for (i in 0 until c2.childCount) kids.add(c2.getChildAt(i))
            val n = kids.size
            if (n == 0) return
            val freeH = limit - topM
            var s = (dp(if (land) 54 else 60) * userF).toInt().coerceIn(dp(30), dp(110))
            var cap = max(1, (freeH + gap) / (s + gap))
            val items = n + 1
            while (items > cap * (if (land) 2 else 1) && s > dp(30)) { s -= 1; cap = max(1, (freeH + gap) / (s + gap)) }
            val twoCols = land && items > cap
            val kOuter = if (twoCols) max(0, cap - 1) else n
            val menuBottom = if (land || !::sheet.isInitialized) (h - limit + dp(4)) else dp(103)
            val sig = "$w|$h|$s|$kOuter|$n|$topM|$limit|$twoCols|$land"
            if (sig != mainSig) {
                mainSig = sig
                col.removeAllViews(); c2.removeAllViews()
                for ((i, v) in kids.withIndex()) {
                    if (v is TextView) { val o = origMainTs.getOrPut(v) { v.textSize }; v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, o * s / dp(50)) }
                    if (v === satBadge?.view) satBadge?.setSize(s)
                    val lp = LinearLayout.LayoutParams(s, s).apply { bottomMargin = gap }
                    if (i < kOuter) col.addView(v, lp) else { if (i == n - 1) lp.bottomMargin = 0; c2.addView(v, lp) }
                }
                val cl = col.layoutParams as FrameLayout.LayoutParams
                cl.gravity = Gravity.TOP or Gravity.END; cl.setMargins(0, topM, dp(12), 0); col.layoutParams = cl
                val c2l = c2.layoutParams as FrameLayout.LayoutParams
                c2l.gravity = Gravity.BOTTOM or Gravity.END; c2l.setMargins(0, 0, dp(12) + s + gap, menuBottom); c2.layoutParams = c2l
                c2.visibility = if (c2.childCount > 0) View.VISIBLE else View.GONE
                menuBtn?.let { mb ->
                    val ml = mb.layoutParams as FrameLayout.LayoutParams
                    ml.width = s; ml.height = s
                    if (mb is TextView) { val o = origMainTs.getOrPut(mb) { mb.textSize }; mb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, o * s / dp(52)) }
                    mb.background = Ui.round(pal.card, s * 0.22f, Color.parseColor("#EF9F27"), dp(2))
                    mb.layoutParams = ml
                }
                menuBase = menuBottom
                menuButtonLift(menuLiftPx)
                // zoom + and - : landscape on the left; build 199: portrait on the right, Link + - between the grey buttons and Menu with equal gaps
                zoomCol?.let { zc ->
                    var zs = if (land) s else min(s, dp(60))
                    var eq = 0
                    var zTop = 0
                    if (!land) {
                        val colBottom = topM + kOuter * (s + gap) - gap
                        val menuTop = h - menuBottom - s
                        eq = (menuTop - colBottom - 3 * zs) / 4
                        while (eq < dp(6) && zs > dp(36)) { zs -= dp(2); eq = (menuTop - colBottom - 3 * zs) / 4 }
                        eq = max(eq, dp(2))
                        zTop = colBottom + eq
                    }
                    for (z in listOf(zoomIn, zoomOut, linkBtn)) z?.let { v ->
                        val lp = v.layoutParams as LinearLayout.LayoutParams; lp.width = zs; lp.height = zs; v.layoutParams = lp
                        if (v !== linkBtn) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f * resources.displayMetrics.scaledDensity * zs / dp(50))
                    }
                    val zl = zc.layoutParams as FrameLayout.LayoutParams
                    if (land) {
                        // Build 207: wide screens: one row at the bottom right, left of the menu button: - + Link, same size as the right buttons
                        val c2on = c2.visibility == View.VISIBLE && c2.childCount > 0
                        zl.gravity = Gravity.BOTTOM or Gravity.END
                        zl.setMargins(0, 0, dp(12) + s + gap + (if (c2on) s + gap else 0), if (menuLiftPx > 0) maxOf(menuBottom, menuLiftPx) else menuBottom)
                    }
                    else { zl.gravity = Gravity.TOP or Gravity.END; zl.setMargins(0, zTop, dp(12) + (s - zs) / 2, 0) }
                    zc.layoutParams = zl
                    zc.orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    for (zb in listOf(zoomIn, zoomOut)) zb?.background = if (land) Ui.round(pal.card, zs / 2f) else Ui.round(pal.card, dp(40).toFloat(), Color.parseColor("#2BC4F0"), dp(2))
                    val order: List<View?> = if (land) listOf(zoomOut, zoomIn, linkBtn) else listOf(linkBtn, zoomIn, zoomOut)
                    zc.removeAllViews()
                    for ((i, v) in order.withIndex()) v?.let { x ->
                        val lp = LinearLayout.LayoutParams(zs, zs)
                        if (land) { lp.marginStart = if (i == 0) 0 else gap } else { lp.topMargin = if (i == 0) 0 else eq }
                        zc.addView(x, lp)
                    }
                }
            }
        } catch (_: Throwable) {}
    }
    private var mainSig = ""

    /** Build 201: the Link square shows the state: OFF grey, GPS green, DATA blue, GPS and data purple. */
    private fun refreshLink() {
        val b = linkBtn ?: return
        val on = Prefs.carLinkOn(this)
        val g = on && Prefs.linkGps(this); val d = on && Prefs.linkData(this)
        val col = when { g && d -> Color.parseColor("#8E44AD"); g -> Color.parseColor("#1E9650"); d -> Color.parseColor("#1E88E5"); else -> Color.parseColor("#7A7E85") }
        val label = when { g && d -> "BOTH"; g -> "GPS"; d -> "DATA"; else -> "OFF" }
        val icon = if (g || d) "\uD83D\uDD17" else "\u26D3"
        val sp = android.text.SpannableString(icon + "\n" + label)
        val at = icon.length + 1
        sp.setSpan(android.text.style.RelativeSizeSpan(0.55f), at, sp.length, 0)
        sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), at, sp.length, 0)
        sp.setSpan(android.text.style.ForegroundColorSpan(col), at, sp.length, 0)
        b.text = sp
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f)
        b.background = Ui.round(pal.card, dp(11).toFloat(), col, dp(2))
        b.alpha = if (g || d) 1f else 0.85f
    }

    private var linkPop: android.widget.PopupWindow? = null

    /** Build 201: tap on Link opens the panel with 3 switches: 1 Share GPS, 2 Share internet and data, 3 Both. */
    private fun toggleLink() {
        linkPop?.let { if (it.isShowing) { it.dismiss(); return } }
        val on = Prefs.carLinkOn(this)
        var gps = on && Prefs.linkGps(this); var data = on && Prefs.linkData(this)
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12)); background = Ui.round(pal.card, dp(14).toFloat(), Color.parseColor("#8E44AD"), dp(2)) }
        // Build 208: title and the close button share one header row (no negative margins)
        val linkHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        linkHead.addView(NTextView(this).apply { text = T.t("Link – Car link and Nova Share"); setTextColor(pal.text); setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f); setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        linkHead.addView(Ui.closeX(this, pal) { linkPop?.dismiss() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = -dp(8) })
        card.addView(linkHead, LinearLayout.LayoutParams(-1, -2))
        // build 213: the link status with the round trip time, refreshed every second while the panel is open
        val statusTv = NTextView(this).apply { setTextColor(pal.text); alpha = 0.85f; setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f); text = CarLink.linkLine() }
        card.addView(statusTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        val statusTick = object : Runnable { override fun run() { if (linkPop?.isShowing == true) { statusTv.text = CarLink.linkLine(); handler.postDelayed(this, 1000) } } }
        handler.postDelayed(statusTick, 1000)
        val sw = arrayOfNulls<android.widget.Switch>(3)
        var busy = false
        fun row(i: Int, title: String, sub: String) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0) }
            val tv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            tv.addView(NTextView(this).apply { text = T.t(title); setTextColor(pal.text); setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f) })
            tv.addView(NTextView(this).apply { text = T.t(sub); setTextColor(pal.text); alpha = 0.65f; setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f) })
            r.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            val s = android.widget.Switch(this); sw[i] = s; r.addView(s)
            card.addView(r)
        }
        row(0, "1  Share GPS", "Position over Bluetooth")
        row(1, "2  Share internet and data", "Internet, files, routes, commands over Wi-Fi")
        row(2, "3  Both", "Shortcut: on only when 1 and 2 are on")
        fun sync() { busy = true; sw[0]!!.isChecked = gps; sw[1]!!.isChecked = data; sw[2]!!.isChecked = gps && data; busy = false }
        fun apply(g: Boolean, d: Boolean) {
            if (!g && !d) {
                TBuilder(this).setTitle(T.t("Switch the link off?"))
                    .setMessage(T.t("The car link, Nova Share and the nearby announcements stop. Nothing is sent while it is off, and the battery use is lower. Every device that is connected now (master or slave, for example the car box) will be disconnected, and receiving files from nearby devices stops."))
                    .setNegativeButton(T.t("Cancel")) { _, _ -> sync() }
                    .setPositiveButton(T.t("Switch off")) { _, _ ->
                        gps = false; data = false
                        Prefs.setLinkParts(this, false, false)
                        getSharedPreferences("nova_nav", MODE_PRIVATE).edit().putBoolean("link_prev_near", Prefs.nearbyVisible(this)).apply()
                        Prefs.setCarLinkOn(this, false); try { CarLink.stop() } catch (_: Throwable) {}
                        Prefs.setNearbyVisible(this, false); try { NearbyNova.refresh(this) } catch (_: Throwable) {}
                        NovaLog.info("LINK", "Link switched off from the panel")
                        refreshLink(); sync()
                    }.setOnCancelListener { sync() }.show()
                return
            }
            val wasOn = Prefs.carLinkOn(this)
            if (!wasOn && !CarLink.hasPermission(this)) { androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 19); T.toast(this, "Allow Bluetooth, then tap Link again.", Toast.LENGTH_LONG).show(); sync(); return }
            val dataWas = data
            gps = g; data = d
            Prefs.setLinkParts(this, g, d)
            Prefs.setCarLinkOn(this, true)
            if (!wasOn) { try { CarLink.start(this) } catch (_: Throwable) {} }
            if (!d) {
                try { CarLink.closeWifiAll() } catch (_: Throwable) {}
                if (dataWas) getSharedPreferences("nova_nav", MODE_PRIVATE).edit().putBoolean("link_prev_near", Prefs.nearbyVisible(this)).apply()
                Prefs.setNearbyVisible(this, false)
            } else if (!dataWas) Prefs.setNearbyVisible(this, getSharedPreferences("nova_nav", MODE_PRIVATE).getBoolean("link_prev_near", true))
            try { NearbyNova.refresh(this) } catch (_: Throwable) {}
            NovaLog.info("LINK", "Link panel: GPS ${if (g) "on" else "off"}, data ${if (d) "on" else "off"}")
            refreshLink(); sync()
        }
        sw[0]!!.setOnCheckedChangeListener { _, v -> if (!busy) apply(v, data) }
        sw[1]!!.setOnCheckedChangeListener { _, v -> if (!busy) apply(gps, v) }
        sw[2]!!.setOnCheckedChangeListener { _, v -> if (!busy) apply(v, v) }
        sync()
        card.addView(NTextView(this).apply { text = T.t("Both off stops the link and nearby sending. Nova asks first."); setTextColor(pal.text); alpha = 0.65f; setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f); setPadding(0, dp(8), 0, dp(6)) })
        val linkScroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(card) }
        val pw = android.widget.PopupWindow(linkScroll, dp(290), -2, true)
        card.addView(NTextView(this).apply { text = T.t("Close"); gravity = Gravity.CENTER; setTextColor(Color.WHITE); setPadding(0, dp(8), 0, dp(8)); background = Ui.round(Color.parseColor("#8E44AD"), dp(10).toFloat(), Color.TRANSPARENT, 0); setOnClickListener { pw.dismiss() } })
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); pw.elevation = dp(8).toFloat()
        linkPop = pw
        // Build 208: the panel opens right above the Link button (below it when there is no room), right edge lined up, never off the screen; a tall panel scrolls
        val lb = linkBtn
        if (lb != null) {
            val pwW = dp(290)
            linkScroll.measure(View.MeasureSpec.makeMeasureSpec(pwW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val want = linkScroll.measuredHeight
            val lp2 = IntArray(2); lb.getLocationOnScreen(lp2)
            val rp = IntArray(2); root.getLocationOnScreen(rp)
            val bx = lp2[0] - rp[0]; val by = lp2[1] - rp[1]
            val gapPx = dp(8)
            val above = by - gapPx - dp(4); val below = root.height - (by + lb.height) - gapPx - dp(4)
            val up = want <= above || above >= below
            val hgt = min(want, if (up) above else below).coerceAtLeast(dp(120))
            val x = (bx + lb.width - pwW).coerceIn(dp(8), max(dp(8), root.width - pwW - dp(8)))
            val y = if (up) by - gapPx - hgt else by + lb.height + gapPx
            pw.height = hgt
            pw.showAtLocation(root, Gravity.TOP or Gravity.START, rp[0] + x, rp[1] + y.coerceAtLeast(0))
        }
    }

    /** Build 131: switches between the normal map and the satellite map. Returns true when the satellite map is now chosen. */
    fun toggleSatellite(): Boolean {
        val cur = Prefs.baseMap(this)
        val nowSat: Boolean
        if (BaseMaps.isSat(cur)) {
            val back = Prefs.btnNormal(this).ifEmpty { Prefs.lastNormal(this) }.ifEmpty { "auto" }
            Prefs.setBaseMap(this, back)
            nowSat = false
        } else {
            Prefs.setLastNormal(this, cur)
            Prefs.setBaseMap(this, Prefs.satSource(this))
            nowSat = true
        }
        if (nowSat && !NovaTiles.online(this)) T.toast(this, "The satellite map needs internet.", Toast.LENGTH_LONG).show()
        reloadMapIfChanged()
        return nowSat
    }

    /** Ask AI from the main screen: the four ready questions, and a spoken trip is handed back here as a plan. */
    private fun openAi() {
        startActivity(Intent(this, AskActivity::class.java).putExtra("fromMain", true))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("plan")?.let { t ->
            intent.removeExtra("plan")
            if (t.isNotBlank()) { expand(); searchBox.setText(t); planTrip(t) }
        }
        intent.getStringExtra("along")?.let { what ->
            intent.removeExtra("along")
            if (what == "plan") applyAlong() else showAlongOnMap()
        }
    }

    /** Build 140: the places found by "all the mosques on my way from A to B" as numbered pins with the route. */
    private fun showAlongOnMap() {
        val mv = mapView ?: return
        if (nav != null) { T.toast(this, "A trip is running. Open the list in Ask AI instead.", Toast.LENGTH_LONG).show(); return }
        if (AlongMap.found == null) return
        try {
            resultsBox.removeAllViews()
            collapse()
            if (!AlongMap.show(mv)) { T.toast(this, "The pins could not be drawn. Use the list in Ask AI.", Toast.LENGTH_LONG).show(); return }
            follow = false
            root.postDelayed({
                try { MapFit.fit(mv, AlongMap.points() + listOfNotNull(lastPoint), dp(130), dp(150), 60, 16.0) } catch (_: Throwable) {}
            }, 300)
            T.toast(this, "Tap a number to see its distance and time and to add it as a stop.", Toast.LENGTH_LONG).show()
        } catch (e: Throwable) { NovaLog.warn("ALONG", "Could not show the places: ${e.message}") }
    }

    /** Draws the route from the start to the end of the search through the stops you chose. Nothing starts by itself. */
    private fun applyAlong() {
        val f = AlongMap.found ?: return
        val stops = AlongMap.stopsInOrder().map { Routing.Place(it.name, "", Point.fromLngLat(it.lon, it.lat)) }
        if (stops.isEmpty()) return
        if (nav != null) { T.toast(this, "A trip is running. Stop it first.", Toast.LENGTH_LONG).show(); return }
        try { AlongMap.clearMap(mapView) } catch (_: Throwable) {}
        resultsBox.removeAllViews()
        collapse()
        simMode = false; departAt = null
        fromPlace = f.origin
        vias = stops
        destination = f.dest
        searchBox.setText(f.dest.name)
        NovaLog.info("ROUTESEARCH", "Route planned through ${stops.size} stop(s): " + stops.joinToString { it.name })
        fetchRoutes(false)
    }

    private fun zoomMap(d: Double) {
        try {
            val mv = mapView ?: return
            mv.mapboxMap.setCamera(CameraOptions.Builder().zoom((mv.mapboxMap.cameraState.zoom + d).coerceIn(2.0, 20.0)).build())
        } catch (_: Throwable) {}
    }

    /** Layers: base map, TomTom traffic layers and the map items. */
    private fun layersPanel() {
        val flow = Prefs.ttFlow(this); val inc = Prefs.ttIncidents(this); val mbt = Prefs.mbTraffic(this)
        val items = T.arr(arrayOf(
            "🗺  " + T.t("Base map") + ": " + T.t(BaseMaps.title(this)),
            (if (flow) "✓ " else "○ ") + "🚦  " + T.t("TomTom traffic flow"),
            (if (inc) "✓ " else "○ ") + "⚠️  " + T.t("TomTom traffic incidents"),
            (if (mbt) "✓ " else "○ ") + "🛣  " + T.t("Mapbox traffic layer"),
            "📍  " + T.t("Map items"),
            "🚧  " + T.t("Road events")
        ))
        TBuilder(this).setTitle("Layers")
            .setMessage("For an exact fit use the TomTom base map with the TomTom traffic layers (same road data).")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> {
                        val names = T.arr(BaseMaps.bases.map { it.title }.toTypedArray())
                        val cur = BaseMaps.bases.indexOfFirst { it.id == Prefs.baseMap(this) }.coerceAtLeast(0)
                        TBuilder(this).setTitle("Base map").setSingleChoiceItems(names, cur) { d, k ->
                            Prefs.setBaseMap(this, BaseMaps.bases[k].id); d.dismiss(); reloadMapIfChanged()
                        }.setNegativeButton("Close", null).show()
                    }
                    1 -> { Prefs.setTtFlow(this, !flow); reloadMapIfChanged() }
                    2 -> { Prefs.setTtIncidents(this, !inc); reloadMapIfChanged() }
                    3 -> { Prefs.setMbTraffic(this, !mbt); reloadMapIfChanged() }
                    4 -> poiPanel()
                    else -> startActivity(Intent(this, RoadEventsActivity::class.java))
                }
            }
            .setNegativeButton("Close", null)
            .setPositiveButton("More in Settings") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "mapbase")) }
            .show()
    }

    /** Map items: a switch for every kind; changes show at once. */
    private fun poiPanel() {
        val cats = PoiMap.cats
        val names = T.arr(cats.map { it.emoji + "  " + it.title }.toTypedArray())
        val checked = BooleanArray(cats.size) { PoiMap.on(this, cats[it].key) }
        TBuilder(this).setTitle("Map items")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                Prefs.setPoiOn(this, cats[i].key, on)
                PoiMap.changed()
            }
            .setNegativeButton("Close", null)
            .setPositiveButton("More in Settings") { _, _ -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "mapitems")) }
            .show()
    }

    /** Build 98: wide (landscape) windows put the Where to? panel at the left instead of the bottom. */
    private val sideMode: Boolean get() = resources.displayMetrics.let { it.widthPixels > it.heightPixels * 1.15 }
    private fun panelW(): Int = (resources.displayMetrics.widthPixels * 0.30).toInt().coerceIn(dp(280), dp(420))

    /** Recentre button, just above the bottom sheet. */
    private fun addFloating() {
        val rc = squareButton("◎") {
            if (gpsGreen == true) {
                follow = true; userMoved = false; zoomPending = true; camLat = 999.0
                lastPoint?.let { mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(it).zoom(16.0).build()) }
            } else explainNoLocation()
        }
        val locL = if (sideMode) panelW() + dp(20) else dp(16)
        val locB = if (sideMode) dp(30) else dp(122)
        root.addView(rc, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.START).apply { setMargins(locL, 0, 0, locB) })
        recenterBtn = rc
        chrome.add(rc)
        val gl = NTextView(this).apply {
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(1), dp(8), dp(1))
        }
        root.addView(gl, FrameLayout.LayoutParams(dp(52), dp(16), Gravity.BOTTOM or Gravity.START).apply { setMargins(locL, 0, 0, locB - dp(19)) })
        gpsLabel = gl
        chrome.add(gl)
        updateLocateButton()

    }

    private fun refreshChip() {
        val v = when (Prefs.vehicle(this)) { "taxi" -> "🚕 Taxi"; "motorcycle" -> "🏍 Motorcycle"; else -> "🚗 Car info" }
        carChip?.text = "$v ▾"
    }

    // ---------------------------------------------------------------- menu

    private fun addMenu() {
        val layer = FrameLayout(this).apply { visibility = View.GONE; isClickable = true; elevation = dp(60).toFloat() }
        layer.addView(View(this).apply { setBackgroundColor(Color.parseColor(if (sideMode) "#33000000" else "#99000000")); setOnClickListener { showMenu(false) } },
            FrameLayout.LayoutParams(-1, -1))
        val dm = resources.displayMetrics
        // Build 101: the 11 rows share the screen height, so the whole menu fits a portrait phone without scrolling.
        val availDp = dm.heightPixels / dm.density - 24f - 20f - 56f - 34f
        val rowDp = (availDp / 12f).coerceIn(34f, 56f)
        val txtSp = (rowDp * 0.36f / resources.configuration.fontScale.coerceAtLeast(0.85f)).coerceIn(12f, 19f)
        val panelV = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(16), dp(24), dp(16), dp(10))
            isClickable = true
        }
        val name = Prefs.userName(this).ifEmpty { "Driver" }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(10)) }
        head.addView(android.widget.ImageView(this).apply {
            try { setImageResource(R.mipmap.ic_launcher) } catch (_: Throwable) {}
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val headTxt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headTxt.addView(NTextView(this).apply { text = "Nova Navigation"; textSize = 17f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD); maxLines = 1 })
        headTxt.addView(NTextView(this).apply { text = name; textSize = 12f; setTextColor(pal.sub); maxLines = 1 })
        head.addView(headTxt)
        panelV.addView(head)
        fun item(icon: String, label: String, f: () -> Unit) {
            panelV.addView(NTextView(this).apply {
                text = "$icon   $label"
                textSize = txtSp
                setTextColor(pal.text)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setOnClickListener { showMenu(false); f() }
            }, LinearLayout.LayoutParams(-1, dp(rowDp.toInt())))
        }
        item("⚙", "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("📤", "Share route") { shareRouteNow() }
        item("🎬", "Simulation") { enterSimulation() }
        item("🛣", "Saved routes") { startActivity(Intent(this, SavedRoutesActivity::class.java)) }
        item("🕘", "Trips & reports") { startActivity(Intent(this, TripsActivity::class.java)) }
        item("🤖", "Ask AI") { startActivity(Intent(this, AskActivity::class.java)) }
        item("🚧", "Road events") { startActivity(Intent(this, RoadEventsActivity::class.java)) }
        item("📡", "GPS status") { startActivity(Intent(this, GpsActivity::class.java)) }
        item("📖", "Help & tutorials") { startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", "overview")) }
        item("🧾", "Issues & history") { startActivity(Intent(this, LogActivity::class.java)) }
        item("⬆️", "Update") { UpdateFlow.run(this, manual = true) }
        updateRow = panelV.getChildAt(panelV.childCount - 1) as? TextView
        item("🔴", "Quit / Off") { nav?.end(false); NovaApp.shutDown(this) }
        panelV.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        panelV.addView(NTextView(this).apply { text = BuildInfo.footer(context); textSize = 12f; setTextColor(pal.sub) })
        val menuScroll = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(pal.card) }
        menuScroll.addView(panelV)
        // Build 157: on a wide screen the menu is 30 % of the width and the rest stays the map
        val menuW = if (sideMode) (resources.displayMetrics.widthPixels * 0.30).toInt().coerceIn(dp(280), dp(420)) else (resources.displayMetrics.widthPixels * 0.8).toInt()
        layer.addView(menuScroll, FrameLayout.LayoutParams(menuW, -1, Gravity.START))
        layer.elevation = dp(80).toFloat()      // above the menu button (build 152)
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        menuLayer = layer
    }

    private var updateRow: TextView? = null

    private var updateChecking = false
    private val updateSpin by lazy { SpinDrawable(Ui.dp(this, 18), android.graphics.Color.parseColor("#2F81F7")) }

    private fun refreshUpdateRow() {
        val row = updateRow ?: return
        val seen = Prefs.updateSeen(this)
        val cur = Updater.currentBuild(this)
        if (updateChecking) {
            row.text = "⬆️   " + T.t("Update") + " · " + T.t("searching for update…")
            row.compoundDrawablePadding = Ui.dp(this, 10)
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, updateSpin, null)
            updateSpin.start()
        } else {
            updateSpin.stop()
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
            row.text = "⬆️   " + T.t("Update") + " · " + (if (seen > cur) T.t("build") + " $seen " + T.t("available") else T.t("up to date"))
        }
    }

    private fun showMenu(on: Boolean) {
        menuLayer?.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            menuLayer?.bringToFront()
            if (!updateChecking && System.currentTimeMillis() - Prefs.lastUpdateCheck(this) > 2 * 60_000L) {
                updateChecking = true
                refreshUpdateRow()
                Thread {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    try { Updater.check(applicationContext) } catch (_: Throwable) {}
                    val rest = 1200L - (android.os.SystemClock.elapsedRealtime() - t0)   // the circle stays visible long enough to be seen
                    if (rest > 0) try { Thread.sleep(rest) } catch (_: Throwable) {}
                    runOnUiThread { updateChecking = false; refreshUpdateRow() }
                }.start()
            } else refreshUpdateRow()
        }
    }

    // ---------------------------------------------------------------- bottom sheet: search, chips, recent

    private fun addSheet() {
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (sideMode) Ui.round(pal.card, dp(20).toFloat()) else Ui.topRound(pal.card, dp(24).toFloat())
            if (sideMode) setPadding(dp(10), dp(8), dp(10), dp(8)) else setPadding(dp(12), dp(0), dp(12), dp(4))
            elevation = dp(8).toFloat()
        }
        // handle in the middle; while the panel is open, Back on the left and X on the right
        val head = FrameLayout(this)
        head.minimumHeight = dp(40)
        head.addView(View(this).apply {
            background = Ui.round(pal.line, dp(3).toFloat())
        }, FrameLayout.LayoutParams(dp(64), dp(5), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, dp(14), 0, dp(6)) })
        attachSheetDrag(head)
        sheetClose = Ui.closeX(this, pal) { collapse() }.also {
            it.visibility = View.GONE
            head.addView(it, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END))
        }
        fun headBtn(label: String, side: Int, tap: () -> Unit) = NTextView(this).apply {
            text = label
            textSize = 20f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(pal.text)
            background = Ui.round(pal.chip, dp(18).toFloat())
            visibility = View.GONE
            setOnClickListener { tap() }
            head.addView(this, FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP or side).apply { setMargins(0, 0, 0, dp(8)) })
        }
        // Build 207: an invisible view that takes the focus when the panel folds, so the search box can never get it back by itself
        focusSink = View(this).apply { isFocusable = true; isFocusableInTouchMode = true }
        sheet.addView(focusSink, LinearLayout.LayoutParams(1, 1))
        focusSink?.post { if (!expanded) focusSink?.requestFocus() }
        sheet.addView(head, LinearLayout.LayoutParams(-1, -2))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.chip, dp(22).toFloat())
            setPadding(dp(14), 0, dp(4), 0)
        }
        searchBox = NEditText(this).apply {
            hint = "Where to?"
            isSingleLine = true
            textSize = 16f
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Build 207: the panel raises only when the box is tapped (or by the History chip, the voice result, a drag), never by a focus that Android hands back by itself
            setOnTouchListener { _, ev -> if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) expand(); false }
            setOnClickListener { expand() }
            // Build 141: Enter runs the search at once and closes the keyboard
            setOnEditorActionListener { _, a, ev ->
                if (a == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH || (ev != null && ev.keyCode == android.view.KeyEvent.KEYCODE_ENTER && ev.action == android.view.KeyEvent.ACTION_DOWN)) {
                    submitSearch()
                    true
                } else false
            }
        }
        bar.addView(searchBox, LinearLayout.LayoutParams(0, dp(38), 1f))
        clearBtn = NTextView(this).apply {
            text = "✕"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.round(Color.parseColor("#CD3232"), dp(17).toFloat())
            visibility = View.GONE
            contentDescription = T.t("Clear")
            setOnClickListener { if (searchBox.text.isNotEmpty()) { searchBox.setText(""); searchBox.requestFocus() } }
        }
        // build 213: grey Enter button (runs the search) left of the X that clears the box; the microphone is no longer in this box
        enterBtn = NTextView(this).apply {
            text = "\u21B5"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.round(Color.parseColor("#2EA043"), dp(17).toFloat())
            alpha = 0.4f
            contentDescription = T.t("Search")
            setOnClickListener { submitSearch() }
        }
        bar.addView(enterBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(4) })
        bar.addView(clearBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(2) })
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun chip(icon: String, label: String, tap: () -> Unit, hold: (() -> Unit)? = null) = NTextView(this).apply {
            text = icon
            contentDescription = T.t(label)
            textSize = 15f
            maxLines = 1
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = Ui.round(Color.TRANSPARENT, dp(16).toFloat(), pal.line, dp(2))
            setPadding(0, 0, 0, 0)
            setOnClickListener { tap() }
            if (hold != null) setOnLongClickListener { hold(); true }
        }
        val chipViews = listOf(
            chip("🕘", "History", { expand(); showHistory() }),
            chip("🏠", "Home", { goSaved("home") }, { editSaved("home") }),
            chip("💼", "Work", { goSaved("work") }, { editSaved("work") }),
            chip("＋", "New", { addFavourite() })
        )
        // Build 152: the bar is split in two parts: the address on the left, the shortcut buttons (history, home, work, new) on the right
        val splitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(4)) }
        splitRow.addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        chipViews.forEachIndexed { i, v -> chips.addView(v, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(if (i == 0) 8 else 3) }) }
        splitRow.addView(chips, LinearLayout.LayoutParams(-2, -2))
        sheet.addView(splitRow, LinearLayout.LayoutParams(-1, -2))
        splitRowV = splitRow; splitBar = bar; splitChips = chips

        foldBar = NTextView(this).apply {
            textSize = 16f
            setTextColor(pal.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Ui.round(Color.TRANSPARENT, dp(14).toFloat(), pal.line, dp(2))
            visibility = View.GONE
        }
        foldBar?.let { fb -> attachSheetDrag(fb) { toggleFold() } }
        sheet.addView(foldBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listScroll = ScrollView(this).apply { visibility = View.GONE }
        listScroll.addView(resultsBox)
        if (sideMode) sheet.addView(listScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        else sheet.addView(listScroll, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.42).toInt()))

        if (sideMode) root.addView(sheet, FrameLayout.LayoutParams(panelW(), -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), dp(8), 0, dp(8)) })
        else root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        chrome.add(sheet)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchRunnable?.let { handler.removeCallbacks(it) }
                updateClear()
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 3) { if (expanded) showRecents(); return }
                val r = Runnable { runSearch(q) }
                searchRunnable = r
                handler.postDelayed(r, 600)
            }
        })
    }

    private var splitRowV: LinearLayout? = null
    private var splitBar: View? = null
    private var splitChips: LinearLayout? = null

    /** Build 155: wide screen, panel open: the search bar takes the full panel width and the four shortcut buttons are in a row below it. */
    private fun layoutSplit(open: Boolean) {
        val row = splitRowV ?: return; val bar = splitBar ?: return; val chips = splitChips ?: return
        val vertical = open
        row.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        bar.layoutParams = if (vertical) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(0, -2, 1f)
        chips.layoutParams = (if (vertical) LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) } else LinearLayout.LayoutParams(-2, -2))
        for (i in 0 until chips.childCount) {
            val lp = chips.getChildAt(i).layoutParams as LinearLayout.LayoutParams
            lp.marginStart = if (vertical) dp(if (i == 0) 2 else 10) else dp(if (i == 0) 8 else 3)
            chips.getChildAt(i).layoutParams = lp
        }
        row.requestLayout()
    }

    private var clearBtn: NTextView? = null
    private var micBtn: NTextView? = null
    private var enterBtn: NTextView? = null
    /** Build 213: runs the search at once (Enter key and the Enter button). */
    private fun submitSearch() {
        val q = searchBox.text.toString().trim()
        if (q.isEmpty()) return
        searchRunnable?.let { handler.removeCallbacks(it) }
        expand()
        runSearch(q)
        try { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(searchBox.windowToken, 0) } catch (_: Throwable) {}
        searchBox.clearFocus()
    }
    private fun updateClear() { sheetClose?.visibility = if (expanded) View.VISIBLE else View.GONE; clearBtn?.visibility = if (searchBox.text.isNullOrEmpty()) View.GONE else View.VISIBLE; enterBtn?.alpha = if (searchBox.text.isNullOrBlank()) 0.4f else 1f }

    /** Back arrow and the phone's Back button: clear what was typed first, then close the panel. */
    private fun sheetStepBack() {
        if (searchBox.text.isNotEmpty()) searchBox.setText("") else collapse()
    }

    private var listH = 0
    private fun maxListH(): Int = (resources.displayMetrics.heightPixels * 0.78).toInt()

    private fun setListH(h: Int) {
        if (sideMode) return
        val lp = listScroll.layoutParams
        if (lp.height != h) { lp.height = h; listScroll.layoutParams = lp }
    }

    /** Build 90: the top edge of the panel is dragged up and down with the finger; the panel stays at any height. A tap still opens or closes it. */
    private fun attachSheetDrag(grab: View, onTap: (() -> Unit)? = null) {
        var downY = 0f; var startH = 0; var moved = false; var startSide = 0
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        grab.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY; moved = false
                    startH = if (expanded && listScroll.visibility == View.VISIBLE) listScroll.height else 0
                    startSide = if (sideMode) sheet.height else 0
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dy = downY - ev.rawY
                    if (!moved && Math.abs(dy) > slop) moved = true
                    if (moved && sideMode) {
                        // Build 147: on a wide screen the left panel is lowered and raised by its top edge
                        val top = (root.height - dp(16)).coerceAtLeast(dp(160))
                        val sh = (startSide + dy).toInt().coerceIn(dp(120), top)
                        if (!expanded && dy > dp(24)) expand()
                        if (expanded) {
                            if (listScroll.visibility != View.VISIBLE) listScroll.visibility = View.VISIBLE
                            (sheet.layoutParams as FrameLayout.LayoutParams).height = sh
                            sheet.requestLayout()
                        }
                    } else if (moved) {
                        val nh = (startH + dy).toInt().coerceIn(0, maxListH())
                        if (!expanded && nh > dp(24)) expand()
                        if (expanded) {
                            if (nh > 0 && listScroll.visibility != View.VISIBLE) listScroll.visibility = View.VISIBLE
                            setListH(nh)
                            foldBar?.let { fb -> if (fb.visibility == View.VISIBLE) fb.text = foldText(nh > 0) }
                        }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    try { NovaLog.info("SHEET", "Bar handle ${if (moved) "dragged" else "tapped"} (${if (sideMode) "wide" else "tall"} screen, panel ${if (expanded) "open" else "closed"}, height ${sheet.height} px)") } catch (_: Throwable) {}
                    if (!moved && ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        if (onTap != null) onTap() else if (expanded) collapse() else expand()
                    } else if (expanded && sideMode) {
                        if (sheet.height < dp(170) && onTap == null) collapse()
                    } else if (expanded && !sideMode) {
                        val h = listScroll.layoutParams.height
                        if (h < dp(60)) { listH = (resources.displayMetrics.heightPixels * 0.42).toInt(); if (onTap != null) { listScroll.visibility = View.GONE; foldBar?.text = foldText(false) } else collapse() }
                        else listH = h
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun expand() {
        if (!::sheet.isInitialized) return
        expanded = true
        listScroll.visibility = View.VISIBLE
        updateClear()
        if (listH <= 0) listH = (resources.displayMetrics.heightPixels * 0.42).toInt()
        setListH(listH)
        if (sideMode) {
            (sheet.layoutParams as FrameLayout.LayoutParams).height = -1
            sheet.setPadding(dp(10), dp(14), dp(10), dp(8))
            sheet.requestLayout()
        }
        layoutSplit(true)   // build 158: phones too: the address bar takes the full width, the shortcut buttons go below it
        // Build 155: on a wide screen the panel only covers the left side: the buttons on the right stay
        if (!sideMode) { recenterBtn?.visibility = View.GONE; mapCol?.visibility = View.GONE ; zoomCol?.visibility = View.GONE; mapCol2?.visibility = View.GONE }
        if (searchBox.text.toString().trim().length < 3) showRecents()
    }

    private fun collapse() {
        if (!::sheet.isInitialized) return
        expanded = false
        listScroll.visibility = View.GONE
        if (sideMode) {
            (sheet.layoutParams as FrameLayout.LayoutParams).height = -2
            sheet.setPadding(dp(10), dp(8), dp(10), dp(8))
            sheet.requestLayout()
        }
        layoutSplit(false)
        updateClear()
        clearSearchPins()
        searchBox.clearFocus()
        focusSink?.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchBox.windowToken, 0)
        if (routes.isEmpty()) { recenterBtn?.visibility = View.VISIBLE; mapCol?.visibility = View.VISIBLE ; zoomCol?.visibility = View.VISIBLE; mapCol2?.visibility = View.VISIBLE }
    }

    // ---- Build 141: the microphone in the search line records in Nova and the AI understands mixed Arabic, English and French
    private val micTick = android.os.Handler(android.os.Looper.getMainLooper())
    private val micTicker = object : Runnable {
        override fun run() {
            if (!VoiceRec.recording) return
            val sec = VoiceRec.seconds()
            searchBox.hint = T.t("Recording") + " " + (sec / 60) + ":" + "%02d".format(sec % 60) + " · " + T.t("tap ⏹ to send")
            if (sec >= 60) { finishVoiceRec(true); return }
            micTick.postDelayed(this, 500)
        }
    }
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) beginVoiceRec() else T.toast(this, "The microphone is not allowed. See Settings 15.5.", Toast.LENGTH_LONG).show()
    }

    private fun onHeard(t: String) {
        expand()
        searchBox.setText(t)
        searchBox.setSelection(searchBox.text.length)
        if (TripPlanner.looksLikePlan(t)) planTrip(t) else voiceTop3(t)
    }

    private fun beginVoiceRec() {
        if (!VoiceRec.start(this)) { T.toast(this, "The microphone could not start. Using the Google voice box.", Toast.LENGTH_LONG).show(); googleVoiceSearch(); return }
        micBtn?.text = "⏹"; micBtn?.setTextColor(Color.RED)
        micTick.post(micTicker)
    }

    private fun resetVoiceUi() { micBtn?.text = "🎤"; micBtn?.setTextColor(pal.text); searchBox.hint = T.t("Where to?") }

    private fun finishVoiceRec(send: Boolean) {
        micTick.removeCallbacks(micTicker)
        if (!send) { VoiceRec.cancel(); resetVoiceUi(); return }
        val f = VoiceRec.stop()
        resetVoiceUi()
        if (f == null) { T.toast(this, "Nothing was recorded. Hold the phone closer and try again.", Toast.LENGTH_LONG).show(); return }
        searchBox.hint = T.t("Understanding your voice…")
        val lang = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr"; else -> "en" }
        val app = applicationContext
        Thread {
            val o = VoiceRec.transcribe(app, f, lang)
            try { f.delete() } catch (_: Throwable) {}
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                searchBox.hint = T.t("Where to?")
                if (!o.text.isNullOrBlank()) onHeard(o.text)
                else {
                    T.toast(this, (o.error ?: "The voice was not understood.") + " " + T.t("Using the Google voice box."), Toast.LENGTH_LONG).show()
                    googleVoiceSearch()
                }
            }
        }.start()
    }

    private fun startVoiceSearch() {
        if (!Prefs.voiceAi(this)) { googleVoiceSearch(); return }
        if (VoiceRec.recording) { finishVoiceRec(true); return }
        if (!Compat.perm(this, android.Manifest.permission.RECORD_AUDIO)) { micPerm.launch(android.Manifest.permission.RECORD_AUDIO); return }
        beginVoiceRec()
    }

    private fun googleVoiceSearch() {
        val tag = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr-FR"; else -> "en-US" }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Where to?")
        try {
            speech.launch(i)
        } catch (e: ActivityNotFoundException) {
            NovaLog.warn("SEARCH", "Voice search not available on this phone")
            T.toast(this, "Voice search is not available on this phone.", Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            NovaLog.error("SEARCH", "Voice search failed", e)
        }
    }

    private fun showSheet(on: Boolean) {
        if (!::sheet.isInitialized) return
        sheet.visibility = if (on) View.VISIBLE else View.GONE
        val vis = if (on && (!expanded || sideMode)) View.VISIBLE else View.GONE
        recenterBtn?.visibility = vis
        mapCol?.visibility = vis; zoomCol?.visibility = vis; mapCol2?.visibility = vis
    }

    // ---------------------------------------------------------------- recent places

    internal fun recents(): List<Routing.Place> = Recents.list(this)

    internal fun addRecent(p: Routing.Place) { Recents.add(this, p); SearchHistory.notePlace(this, p) }

    /** Hold a place in the history: pin it, or remove it. */
    private fun historyMenu(p: Routing.Place) {
        val pinned = Recents.isPinned(this, p)
        TBuilder(this)
            .setTitle(p.name)
            .setItems(T.arr(arrayOf(if (pinned) "Unpin" else "Pin (keep it always)", "Remove from history", "Share"))) { _, w ->
                if (w == 2) { Share.place(this, p); return@setItems }
                if (w == 0) Recents.togglePin(this, p) else Recents.remove(this, p)
                showRecents()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun placeRow(p: Routing.Place, icon: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(12), dp(4), dp(12))
        addView(NTextView(context).apply { text = icon; textSize = 22f; setTextColor(pal.sub) },
            LinearLayout.LayoutParams(dp(44), -2))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(NTextView(context).apply { text = p.name; textSize = 18f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        if (p.detail.isNotEmpty()) col.addView(NTextView(context).apply { text = p.detail; textSize = 14f; setTextColor(pal.sub); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        setOnClickListener {
            val q = searchBox.text.toString().trim()
            if (q.isNotEmpty() && expanded) VoiceLearn.learn(this@MainActivity, q, p)
            chooseDestination(p)
        }
    }

    /** Build 90: every search and every chosen place, newest first, each with its date and exact time. */
    private fun showHistory() {
        clearSearchPins()
        if (expanded) listScroll.visibility = View.VISIBLE
        resultsBox.removeAllViews()
        val h = SearchHistory.list(this)
        if (h.isEmpty()) { resultsBox.addView(note("Nothing here yet. Your searches and chosen places appear here.")); return }
        for (e in h) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
            }
            row.addView(NTextView(this).apply { text = if (e.isPlace) "📍" else "🔍"; textSize = 22f; setTextColor(pal.sub) }, LinearLayout.LayoutParams(dp(44), -2))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(NTextView(this).apply { text = e.text; textSize = 18f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            col.addView(NTextView(this).apply {
                text = SearchHistory.stamp(e.ts) + (if (e.isPlace && e.detail.isNotEmpty()) " · " + e.detail else "")
                textSize = 13f; setTextColor(pal.sub); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.setOnClickListener { if (e.isPlace) chooseDestination(e.place()) else searchBox.setText(e.text) }
            row.setOnLongClickListener {
                TBuilder(this).setTitle("Remove from history?").setMessage(e.text)
                    .setNegativeButton("No", null)
                    .setPositiveButton("Yes, remove") { _, _ -> SearchHistory.remove(this, e); showHistory() }
                    .show()
                true
            }
            resultsBox.addView(row)
        }
        resultsBox.addView(NTextView(this).apply {
            text = T.t("Clear history")
            textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#C62828"))
            setPadding(dp(8), dp(18), dp(8), dp(18))
            setOnClickListener {
                TBuilder(this@MainActivity).setTitle("Clear the whole history?").setMessage("All searches and chosen places in this list are deleted. This cannot be undone.")
                    .setNegativeButton("No", null)
                    .setPositiveButton("Yes, clear") { _, _ -> SearchHistory.clear(this@MainActivity); showHistory() }
                    .show()
            }
        })
    }

    private fun showRecents() {
        clearSearchPins()
        if (expanded) listScroll.visibility = View.VISIBLE
        resultsBox.removeAllViews()
        resultsBox.addView(placeRow(Routing.Place("Choose on map", "Pan the map and confirm", Point.fromLngLat(0.0, 0.0)), "📍").apply {
            setOnClickListener { collapse(); pickOnMap("Choose destination", "Go here", null) { chooseDestination(it) } }
        })
        val r = recents()
        val fav = Saved.favourites(this)
        if (r.isEmpty() && fav.isEmpty()) { resultsBox.addView(note("Type a place, or tap the microphone.")); return }
        if (fav.isNotEmpty()) {
            resultsBox.addView(Ui.header(this, pal, "Saved"))
            fav.forEach { f ->
                resultsBox.addView(placeRow(Routing.Place(f.name, f.detail, Point.fromLngLat(f.lon, f.lat)), "⭐").apply {
                    setOnLongClickListener { favouriteMenu(f); true }
                })
            }
        }
        val usual = Recents.usual(this)
        if (usual.isNotEmpty()) {
            resultsBox.addView(Ui.header(this, pal, "Usual for this time"))
            usual.forEach { u -> resultsBox.addView(placeRow(u, "🔁").apply { setOnLongClickListener { Share.place(this@MainActivity, u); true } }) }
        }
        if (r.isNotEmpty()) {
            resultsBox.addView(Ui.header(this, pal, "Recent (last ${Recents.MAX}; hold to pin or remove)"))
            r.forEach { p ->
                resultsBox.addView(placeRow(p, if (Recents.isPinned(this, p)) "📌" else "🕘").apply {
                    setOnLongClickListener { historyMenu(p); true }
                })
            }
        }
    }

    // ---------------------------------------------------------------- saved places

    private fun goSaved(kind: String) {
        val it = if (kind == "home") Saved.home(this) else Saved.work(this)
        if (it == null) { editSaved(kind); return }
        chooseDestination(it.place())
    }

    /** Pick or change Home / Work. */
    private fun editSaved(kind: String) {
        val label = if (kind == "home") "Home" else "Work"
        val old = if (kind == "home") Saved.home(this) else Saved.work(this)
        fun pick() {
            val save = { p: Routing.Place ->
                Saved.setKind(this, kind, p)
                T.toast(this, "$label saved: ${p.name}", Toast.LENGTH_SHORT).show()
            }
            PlacePicker.show(this, root, pal, "Set $label", false, lastPoint, { p -> if (p != null) save(p) }, {},
                { pickOnMap("Set $label", "Save as $label", null) { save(it) } })
        }
        if (old == null) { pick(); return }
        TBuilder(this)
            .setTitle("$label: ${old.name}")
            .setItems(T.arr(arrayOf("Go there", "Change", "Share"))) { _, i ->
                when (i) { 0 -> chooseDestination(old.place()); 1 -> pick(); else -> Share.place(this, old.place()) }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun addFavourite() {
        PlacePicker.show(this, root, pal, "Save a place", false, lastPoint, { p ->
            if (p == null) return@show
            val input = NEditText(this).apply { setText(p.name); setSelectAllOnFocus(true); setSingleLine() }
            TBuilder(this)
                .setTitle("Name this place")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    Saved.addFav(this, p, input.text.toString().trim())
                    T.toast(this, "Saved", Toast.LENGTH_SHORT).show()
                    if (expanded) showRecents()
                }
                .show()
        }, {}, { pickOnMap("Save a place", "Use this place", null) { addFavouriteFrom(it) } })
    }

    private fun addFavouriteFrom(p: Routing.Place) {
        val input = NEditText(this).apply { setText(p.name); setSelectAllOnFocus(true); setSingleLine() }
        TBuilder(this)
            .setTitle("Name this place")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                Saved.addFav(this, p, input.text.toString().trim())
                T.toast(this, "Saved", Toast.LENGTH_SHORT).show()
                if (expanded) showRecents()
            }
            .show()
    }

    private fun favouriteMenu(f: Saved.Item) {
        val items = arrayOf("Rename", "Set as Home", "Set as Work", "Share", "Delete")
        TBuilder(this)
            .setTitle(f.name)
            .setItems(T.arr(items)) { _, i ->
                when (i) {
                    0 -> {
                        val input = NEditText(this).apply { setText(f.name); setSingleLine() }
                        TBuilder(this).setTitle("Rename").setView(input)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Save") { _, _ -> Saved.rename(this, f.id, input.text.toString().trim()); showRecents() }
                            .show()
                    }
                    1 -> { Saved.promote(this, f.id, "home"); showRecents() }
                    2 -> { Saved.promote(this, f.id, "work"); showRecents() }
                    3 -> Share.place(this, Routing.Place(f.name, f.detail, Point.fromLngLat(f.lon, f.lat)))
                    else -> TBuilder(this)
                        .setTitle("Delete ${f.name}?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Yes, delete") { _, _ -> Saved.remove(this, f.id); showRecents() }
                        .show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------------------------------------------------------- choose on map, route tap

    private var mapPicker: MapPicker? = null

    /** Shows the crosshair picker over the map and hides the other screens while it is open. */
    internal fun pickOnMap(title: String, confirm: String, fixed: Point?, onPick: (Routing.Place) -> Unit) {
        val mv = mapView ?: return
        if (nav != null || mapPicker?.isOpen == true) return
        val wasOverview = overview.isOpen
        overview.hide()
        chrome.forEach { it.visibility = View.GONE }
        menuBtn?.visibility = View.GONE
        showMenu(false)
        val pk = MapPicker(this, root, mv, pal)
        mapPicker = pk
        pk.show(title, confirm, fixed, { p -> restoreAfterPick(wasOverview); onPick(p) }, { restoreAfterPick(wasOverview) })
    }

    private fun restoreAfterPick(wasOverview: Boolean) {
        mapPicker = null
        if (nav != null) return
        if (wasOverview) {
            overview.show()
            if (routes.isNotEmpty()) fitToRoutes()
        } else {
            chrome.forEach { it.visibility = View.VISIBLE }
            menuBtn?.visibility = View.VISIBLE
            showSheet(true)
        }
    }

    /** Tapping a route line (not only its label) makes that route the main route. */
    private fun onMapTap(p: Point): Boolean {
        if (nav == null && AlongMap.active) {
            val mva = mapView
            val ah = if (mva != null) AlongMap.hit(mva, p, resources.displayMetrics.density) else null
            if (ah != null) { AlongMap.card(this, ah, { applyAlong() }, { AlongMap.refresh(mapView) }); return true }
        }
        if (nav == null && SearchMap.active) {
            val mvv = mapView
            val hit = if (mvv != null) SearchMap.hit(mvv, p, resources.displayMetrics.density) else null
            if (hit != null) { chooseDestination(hit); return true }
        }
        // a tap (not a drag or a zoom) on the map closes the open search panel
        if (nav == null && expanded && ::sheet.isInitialized && sheet.visibility == View.VISIBLE) { collapse(); return true }
        if (nav != null || mapPicker?.isOpen == true || routes.size < 2 || !overview.isOpen) return false
        val mv = mapView ?: return false
        val z = try { mv.mapboxMap.cameraState.zoom } catch (_: Throwable) { return false }
        val mpp = 78271.5 * Math.cos(Math.toRadians(p.latitude())) / Math.pow(2.0, z)
        val limit = dp(36) * mpp
        val dists = routes.map { Routing.distToRouteM(it, p) }
        val best = dists.minOrNull() ?: return false
        if (best > limit) return false
        // on shared stretches prefer a route that is not selected yet
        val pick = dists.indices.filter { dists[it] <= best + 5.0 }.firstOrNull { it != selected } ?: selected
        if (pick != selected) selectRoute(pick)
        return true
    }

    /** Long-press on the main map: choose that spot as the destination. */
    private fun onMapLong(p: Point): Boolean {
        if (nav != null || overview.isOpen || mapPicker?.isOpen == true || menuLayer?.visibility == View.VISIBLE) return false
        pickOnMap("Go to this place", "Go here", p) { chooseDestination(it) }
        return true
    }

    // ---------------------------------------------------------------- search

    private fun placeFrom(f: LinkReader.Found) = Routing.Place((f.name ?: "").ifBlank { "Shared place" }, "%.5f, %.5f".format(java.util.Locale.US, f.lat, f.lon), Point.fromLngLat(f.lon!!, f.lat!!))

    /** A map link or coordinates typed or pasted in the search box. */
    private fun runLinkSearch(q: String) {
        thread {
            val f = try { LinkReader.read(q) } catch (e: Throwable) { NovaLog.warn("LINK", "Link not read: ${e.message}"); null }
            runOnUiThread {
                if (isFinishing || searchBox.text.toString().trim() != q) return@runOnUiThread
                resultsBox.removeAllViews()
                when {
                    f == null || (!f.hasPoint && f.query.isNullOrBlank()) -> resultsBox.addView(note("Nova could not find a place in that link."))
                    f.hasPoint -> chooseDestination(placeFrom(f))
                    else -> searchBox.setText(f.query)
                }
            }
        }
    }

    /** Build 89: a place handed over by IncomingActivity (a shared map link, geo: link or address). */
    private fun handleLink(i: Intent?) {
        if (i == null || isFinishing) return
        val lat = i.getDoubleExtra("link_lat", 999.0)
        val q = i.getStringExtra("link_q")
        if (lat == 999.0 && q == null) return
        val lon = i.getDoubleExtra("link_lon", 0.0)
        val nm = i.getStringExtra("link_name") ?: ""
        i.removeExtra("link_lat"); i.removeExtra("link_lon"); i.removeExtra("link_name"); i.removeExtra("link_q")
        if (nav != null) { T.toast(this, "A trip is running. End it first, then share the place again.", Toast.LENGTH_LONG).show(); return }
        if (q != null) { expand(); searchBox.setText(q); return }
        chooseDestination(Routing.Place(nm.ifBlank { "Shared place" }, "%.5f, %.5f".format(java.util.Locale.US, lat, lon), Point.fromLngLat(lon, lat)))
    }

    private fun runSearch(q: String) {
        if (LinkReader.looksLikeLink(q)) { runLinkSearch(q); return }
        val near = lastPoint
        val lang = Prefs.guideLang(this)
        thread {
            val (places, fail) = Providers.search(this, q, near, lang)
            runOnUiThread {
                Providers.takeNote()?.let { T.toast(this, it, Toast.LENGTH_LONG).show() }
                if (isFinishing || searchBox.text.toString().trim() != q) return@runOnUiThread
                if (expanded) SearchHistory.noteSearch(this, q)
                resultsBox.removeAllViews()
                if (fail != null) { resultsBox.addView(note(fail.message)); return@runOnUiThread }
                if (places.isNullOrEmpty()) { resultsBox.addView(note("No place found.")); return@runOnUiThread }
                places.forEachIndexed { i, p -> resultsBox.addView(placeRow(p, if (i < SearchMap.MAX) "${i + 1}." else "📍")) }
                showResultsOnMap(places)
            }
        }
    }

    private fun foldText(open: Boolean): String =
        (if (open) "▼ " else "▲ ") + foldCount + " " + T.t("results") + " · " + T.t(if (open) "tap to fold the list" else "tap to open the list")

    private fun toggleFold() {
        val open = listScroll.visibility != View.VISIBLE
        listScroll.visibility = if (open) View.VISIBLE else View.GONE
        foldBar?.text = foldText(open)
    }

    /** Build 89: all results first on the map as numbered pins, the full list folded in a bar at the bottom. */
    private fun showResultsOnMap(places: List<Routing.Place>) {
        val mv = mapView ?: return
        if (!expanded) return
        try {
            if (nav != null || !SearchMap.show(mv, places)) return
            foldCount = places.size
            listScroll.visibility = View.GONE
            foldBar?.text = foldText(false)
            foldBar?.visibility = View.VISIBLE
            root.postDelayed({
                try {
                    if (SearchMap.active) MapFit.fit(mv, SearchMap.points() + listOfNotNull(lastPoint), dp(130), (if (sideMode) dp(20) else sheet.height + dp(20)), 70, 16.0)
                } catch (_: Throwable) {}
            }, 250)
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Results not shown on the map: ${e.message}")
            listScroll.visibility = View.VISIBLE
        }
    }

    private fun clearSearchPins() {
        foldBar?.visibility = View.GONE
        try { SearchMap.clear(mapView) } catch (_: Throwable) {}
        try { AlongMap.clearMap(mapView) } catch (_: Throwable) {}
    }

    private fun note(t: String) = NTextView(this).apply {
        text = t; textSize = 14f; setTextColor(pal.sub); setPadding(dp(8), dp(16), dp(8), dp(16))
    }

    /** Go there from a map item (only on the main map; during a trip the trip screen asks first). */
    private fun poiGo(p: Routing.Place) {
        val n = nav
        if (n != null) { n.poiGo(p); return }
        chooseDestination(p)
    }

    private fun chooseDestination(p: Routing.Place) {
        addRecent(p)
        resultsBox.removeAllViews()
        searchBox.setText(p.name)
        collapse()
        simMode = false
        fromPlace = null
        departAt = null
        destination = p
        vias = emptyList()
        fetchRoutes(false)
    }

    /** An instruction sent over Car link by the linked phone: download a map area, start a trip, stop, shut off. */
    private fun handleCarCommand(j: org.json.JSONObject, from: String) {
        val cid = j.optString("cid")
        if (!Prefs.carCmdOn(this)) { CarLink.ack(cid, "no", 0, "Commands are switched off on this device (Settings 14.13)."); return }
        val nm = j.optString("nm", "the place")
        when (j.optString("cmd")) {
            "stop" -> {
                if (nav == null) { CarLink.ack(cid, "done", 100, "No trip was running."); return }
                CarLink.ack(cid, "asked", 0, "Waiting for approval on ${CarLink.myDeviceName()}")
                TBuilder(this).setTitle("Stop this trip?")
                    .setMessage("$from asks to stop the trip running on this device.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel") { _, _ -> CarLink.ack(cid, "no", 0, "Declined on the device.") }
                    .setPositiveButton("Stop") { _, _ -> nav?.end(false); CarLink.ack(cid, "done", 100, "Trip stopped.") }
                    .show()
            }
            "off" -> {
                CarLink.ack(cid, "asked", 0, "Waiting for approval on ${CarLink.myDeviceName()}")
                TBuilder(this).setTitle("Shut off Nova?")
                    .setMessage("$from asks to shut off Nova on this device completely.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel") { _, _ -> CarLink.ack(cid, "no", 0, "Declined on the device.") }
                    .setPositiveButton("Shut off") { _, _ -> CarLink.ack(cid, "done", 100, "Shutting off."); nav?.end(false); NovaApp.shutDown(this) }
                    .show()
            }
            "dl" -> {
                val km = j.optDouble("km", 25.0)
                val centre = Point.fromLngLat(j.optDouble("lon"), j.optDouble("lat"))
                CarLink.ack(cid, "asked", 0, "Waiting for approval on ${CarLink.myDeviceName()}")
                TBuilder(this).setTitle("Download a map area?")
                    .setMessage("$from asks to download the map around $nm (${km.toInt()} km each side) on this device. It uses internet: ${NetPick.describe(this)}.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel") { _, _ -> CarLink.ack(cid, "no", 0, "Declined on the device.") }
                    .setPositiveButton("Download") { _, _ ->
                        if (Prefs.mapboxToken(this).isBlank()) { CarLink.ack(cid, "fail", 0, "This device has no Mapbox token (Settings 17)."); return@setPositiveButton }
                        var last = -5
                        OfflineMaps.download(this, nm, centre, km, { pc -> if (pc >= last + 3) { last = pc; CarLink.ack(cid, "progress", pc) } }) { err ->
                            CarLink.ack(cid, if (err == null) "done" else "fail", 100, err ?: "Area saved for offline use.")
                        }
                    }
                    .show()
            }
            "trip" -> {
                CarLink.ack(cid, "asked", 0, "Waiting for approval on ${CarLink.myDeviceName()}")
                TBuilder(this).setTitle("Start this trip?")
                    .setMessage("$from sends a trip to $nm." + (if (nav != null) " The trip now running on this device is replaced." else ""))
                    .setCancelable(false)
                    .setNegativeButton("Cancel") { _, _ -> CarLink.ack(cid, "no", 0, "Declined on the device.") }
                    .setPositiveButton("Start") { _, _ ->
                        nav?.end(false)
                        val place = Routing.Place(nm, "", Point.fromLngLat(j.optDouble("lon"), j.optDouble("lat")))
                        simMode = false; fromPlace = null; departAt = null; destination = place; vias = emptyList()
                        val raw = j.optString("route")
                        val r = if (raw.isNotEmpty()) try { Routing.parseRoute(org.json.JSONObject(CarCmd.ungz(raw)), true) } catch (e: Throwable) { NovaLog.warn("CARLINK", "Route from the phone not readable: ${e.message}"); null } else null
                        if (r != null) {
                            routes = listOf(r); selected = 0
                            startNavigation()
                            CarLink.ack(cid, "done", 100, "Trip started with the route from the phone.")
                        } else {
                            fetchRoutes(true)
                            CarLink.ack(cid, "done", 100, "Trip started; this device found its own route (needs internet).")
                        }
                    }
                    .show()
            }
            else -> CarLink.ack(cid, "fail", 0, "Unknown instruction.")
        }
    }

    /** Build 152: lifts the menu button above a bottom card (route screen) so nothing covers it; 0 = normal place. */
    internal fun menuButtonLift(px: Int) {
        menuLiftPx = px
        try {
            val b = menuBtn ?: return
            val lp = b.layoutParams as? FrameLayout.LayoutParams ?: return
            val m = if (px > 0) maxOf(menuBase, px) else menuBase
            if (lp.bottomMargin != m) { lp.bottomMargin = m; b.layoutParams = lp }
            zoomCol?.let { zc -> val zl = zc.layoutParams as? FrameLayout.LayoutParams; if (zl != null && zc.orientation == LinearLayout.HORIZONTAL && zl.bottomMargin != m) { zl.bottomMargin = m; zc.layoutParams = zl } }
        } catch (_: Throwable) {}
    }

    internal fun menuButtonVisible(on: Boolean) { menuBtn?.visibility = if (on) View.VISIBLE else View.GONE }

    internal fun scaleBarOn(on: Boolean) {
        try { mapView?.scalebar?.updateSettings { enabled = on } } catch (_: Throwable) {}
    }

    /** Menu › Simulation: the overview with a free start and end. */
    private fun enterSimulation() {
        routes = emptyList()
        destination = null
        vias = emptyList()
        fromPlace = null
        departAt = null
        overviewMessage = null
        simMode = true
        follow = false
        removeRouteLayers()
        showSheet(false)
        overview.show()
    }

    /** Gets the routes between the start (your location unless chosen) and the end, then shows the overview. */
    internal fun fetchRoutes(startAfter: Boolean) {
        val to = destination ?: return
        if (nav != null) { NovaLog.info("ROUTE", "Route search skipped: a trip is running"); return }
        val from = fromPlace?.point ?: lastPoint ?: lastKnown()
        showSheet(false)
        follow = false
        if (from == null) {
            routes = emptyList()
            removeRouteLayers()
            overviewLoading = false
            overviewMessage = if (simMode) "Choose a start point (tap the start line)." else "Waiting for your GPS position… try again in a moment."
            overview.show()
            return
        }
        routes = emptyList()
        removeRouteLayers()
        overviewLoading = true
        overviewMessage = "Finding routes…"
        overview.show()
        val lang = Prefs.voiceLangSpoken(this)
        val dep = departAt
        thread {
            val (list, fail) = Providers.smartRoutes(this, from, to.point, lang, dep, vias.map { it.point })
            runOnUiThread {
                Providers.takeNote()?.let { T.toast(this, it, Toast.LENGTH_LONG).show() }
                if (isFinishing || destination !== to) return@runOnUiThread
                if (nav != null) {
                    overviewLoading = false
                    NovaLog.info("ROUTE", "Late route result ignored: a trip is running")
                    return@runOnUiThread
                }
                overviewLoading = false
                if (fail != null || list.isNullOrEmpty()) {
                    TripResume.reset(this)   // no route (e.g. offline) is not a crash
                    overviewMessage = fail?.message ?: "No route found."
                    overview.refresh()
                    return@runOnUiThread
                }
                overviewMessage = null
                routes = list
                selected = 0
                NovaLog.info("ROUTE", "${list.size} route(s) found")
                drawRoutes()
                fitToRoutes()
                overview.show()
                if (startAfter) startNavigation()
            }
        }
    }

    internal fun selectRoute(i: Int) {
        selected = i
        drawRoutes()
        overview.refresh()
    }

    internal fun afterEndsChanged() {
        if (destination != null) fetchRoutes(false) else { routes = emptyList(); removeRouteLayers(); overview.refresh() }
    }

    internal fun swapEnds() {
        val oldTo = destination ?: return
        val mine = lastPoint ?: lastKnown()
        val oldFrom = fromPlace ?: mine?.let { Routing.Place("Your location", "", it) }
        if (oldFrom == null) { T.toast(this, "Waiting for your GPS position…", Toast.LENGTH_SHORT).show(); return }
        fromPlace = oldTo
        destination = oldFrom
        vias = vias.reversed()
        afterEndsChanged()
    }

    internal fun goNow() {
        if (routes.isEmpty()) return
        if (!simMode && fromPlace != null) {
            T.toast(this, "Navigation starts from your location. To drive between two other places, use Simulation.", Toast.LENGTH_LONG).show()
            return
        }
        if (!simMode && departAt != null) { departAt = null; fetchRoutes(true); return }
        startNavigation()
    }

    // ---------------------------------------------------------------- start position and locate button

    /** Opens the map where you most likely are: the phone's last fix, else the position Nova saved, else the last destination. */
    private fun setStartCamera(mv: MapView) {
        try {
            val fix = lastKnown()
            val saved = Prefs.lastLoc(this)
            val dest = try { Recents.entries(this).maxByOrNull { it.ts } } catch (_: Throwable) { null }
            val cam = when {
                fix != null -> CameraOptions.Builder().center(fix).zoom(16.0).build()
                saved != null -> CameraOptions.Builder().center(Point.fromLngLat(saved.second, saved.first)).zoom(15.0).build()
                dest != null -> CameraOptions.Builder().center(Point.fromLngLat(dest.lon, dest.lat)).zoom(13.0).build()
                else -> null
            }
            if (cam != null) mv.mapboxMap.setCamera(cam)
        } catch (e: Throwable) {
            NovaLog.warn("MAP", "Could not set the start position: ${e.message}")
        }
    }

    private fun locationReady(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
        return true
    }

    private fun gpsSwitchedOff(): Boolean {
        return try {
            val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
            val on = lm.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
            !on
        } catch (_: Throwable) { false }
    }

    /** Green: a fresh position (within 15 s). Red: permission off, location off, or no position yet. */
    private fun updateLocateButton() {
        val b = recenterBtn ?: return
        val fresh = lastFixAt != 0L && android.os.SystemClock.elapsedRealtime() - lastFixAt < 15_000 && locationReady() && !gpsSwitchedOff()
        if (gpsGreen == fresh) { gpsLabel?.visibility = b.visibility; return }
        gpsGreen = fresh
        val col = if (fresh) Color.parseColor("#2E9E5B") else Color.parseColor("#D9453D")
        b.background = Ui.round(col, dp(14).toFloat())
        (b as? TextView)?.setTextColor(Color.WHITE)
        gpsLabel?.apply {
            text = if (fresh) "GPS" else "No GPS"
            background = Ui.round(col, dp(8).toFloat())
            visibility = b.visibility
        }
    }

    private fun explainNoLocation() {
        val ctx = this
        when {
            !locationReady() -> TBuilder(ctx).setTitle("No location")
                .setMessage("Location permission is off. Allow it for Nova Navigation in Android settings.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Open Android settings") { _, _ ->
                    try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) } catch (_: Throwable) {}
                }.show()
            gpsSwitchedOff() -> TBuilder(ctx).setTitle("No location")
                .setMessage("Location is switched off on this phone. Switch it on in Android settings.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Open Android settings") { _, _ ->
                    try { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (_: Throwable) {}
                }.show()
            else -> T.toast(ctx, "Searching for a position… Nova uses satellites, Wi-Fi and the mobile network.", Toast.LENGTH_LONG).show()
        }
    }

    private val gpsTask = object : Runnable {
        override fun run() {
            if (!polling) return
            updateLocateButton()
            handler.postDelayed(this, 1_000)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun lastKnown(): Point? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val l = try {
            lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
        } catch (_: Throwable) { null }
        return l?.let { Point.fromLngLat(it.longitude, it.latitude) }
    }

    // ---------------------------------------------------------------- resume after a crash or a close

    private fun offerResume() {
        val t = TripResume.load(this) ?: return
        if (nav != null || simMode || destination != null || intent?.hasExtra("plan") == true) return
        // build 213: after a crash or a freeze restart the trip carries on at once (up to 60 minutes), without the question
        if (Recovery.recovered && Recovery.wasNav && Recovery.resumeOn(this) && t.attempts < 2 && System.currentTimeMillis() - t.savedAt < 60 * 60_000L) {
            NovaLog.info("RESUME", "Resuming the trip at once after a restart (${(System.currentTimeMillis() - t.savedAt) / 1000} s after the last save)")
            resumeTrip(t)
            return
        }
        if (t.attempts >= 2) {
            TripResume.clear(this)
            NovaLog.warn("RESUME", "Resume failed twice: not trying again")
            T.toast(this, "Nova could not resume your last trip.", Toast.LENGTH_LONG).show()
            return
        }
        var done = false
        val d = TBuilder(this).setTitle("Resume navigation?")
            .setMessage(t.destName)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> done = true; TripResume.clear(this) }
            .setPositiveButton("Resume") { _, _ -> done = true; resumeTrip(t) }
            .show()
        // a trip interrupted a few minutes ago carries on by itself
        if (System.currentTimeMillis() - t.savedAt < TripResume.AUTO_MS) handler.postDelayed({
            if (!done && !isFinishing && !isDestroyed && d.isShowing) { done = true; try { d.dismiss() } catch (_: Throwable) {}; resumeTrip(t) }
        }, 5_000)
    }

    /** Waits for the map and a position (up to a minute), then calculates the route again from here. */
    private fun resumeTrip(t: TripResume.Trip, tries: Int = 0) {
        if (isFinishing || isDestroyed || nav != null || destination != null) return
        if (!styleReady || (lastPoint ?: lastKnown()) == null) {
            if (tries < 60) handler.postDelayed({ resumeTrip(t, tries + 1) }, 1_000)
            else T.toast(this, "Waiting for your GPS position… open Nova again to resume.", Toast.LENGTH_LONG).show()
            return
        }
        TripResume.attempt(this)
        NovaLog.info("RESUME", "Resuming the last trip")
        simMode = false
        fromPlace = null
        departAt = null
        destination = Routing.Place(t.destName, "", t.dest)
        vias = t.vias.map { Routing.Place("", "", it) }
        fetchRoutes(true)
    }

    // ---------------------------------------------------------------- start navigation

    private fun startNavigation() {
        val mv = mapView ?: return
        val d = destination ?: return
        val r = routes.getOrNull(selected) ?: return
        if (nav != null) return
        if (!simMode && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            T.toast(this, "Allow Location first.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            overview.hide()
            chrome.forEach { it.visibility = View.GONE }
            removeRouteLayers()
            if (simMode) {
                val fp = fromPlace ?: lastPoint?.let { Routing.Place("My location", "", it) }
                if (fp != null) SimHistory.add(this, fp, d)
            }
            Providers.activeVia = if (simMode) emptyList() else vias.map { it.point }
            nav = NavSession(this, root, mv, r, d.point, d.name, fromPlace?.name ?: "My location", Prefs.voiceLangSpoken(this), Prefs.mapboxToken(this), simMode) {
                nav = null
                Providers.activeVia = emptyList(); vias = emptyList()
                chrome.forEach { it.visibility = View.VISIBLE }
                overview.hide()
                routes = emptyList()
                destination = null
                fromPlace = null
                simMode = false
                departAt = null
                overviewMessage = null
                searchBox.setText("")
                follow = true
                zoomPending = true; camLat = 999.0; userMoved = false
                listenHub()
                collapse()
                showSheet(true)
            }
            nav?.start()
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not start navigation", e)
            nav = null
            chrome.forEach { it.visibility = View.VISIBLE }
            overview.show()
            T.toast(this, "Navigation could not start. See Issues & history.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val n = nav
        if (menuLayer?.visibility == View.VISIBLE) {
            showMenu(false)
        } else if (::overview.isInitialized && overview.pickerOpen) {
            overview.closePicker()
        } else if (n != null) {
            TBuilder(this)
                .setTitle("End navigation?")
                .setNegativeButton("No, continue", null)
                .setPositiveButton("Yes, end") { _, _ -> n.end(false) }
                .show()
        } else if (expanded) {
            sheetStepBack()
        } else if (routes.isNotEmpty() || destination != null || simMode) {
            clearRoute()
        } else if (Prefs.askLeave(this)) {
            val msg = when (Prefs.gpsGraceMin(this)) {
                0 -> "GPS keeps running while Nova is running (Settings 13.3)."
                1 -> "GPS keeps running for 1 min after you leave (Settings 13.3), then it stops."
                30 -> "GPS keeps running for 30 min after you leave (Settings 13.3), then it stops."
                else -> "GPS keeps running for 5 min after you leave (Settings 13.3), then it stops."
            }
            TBuilder(this)
                .setTitle("Leave Nova?")
                .setMessage(msg)
                .setPositiveButton("Stay", null)
                .setNegativeButton("Leave") { _, _ ->
                    keepGpsAfterLeaving()
                    @Suppress("DEPRECATION")
                    super.onBackPressed()
                }
                .show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private val autoMapTask = object : Runnable {
        override fun run() {
            try {
                val l = LocationHub.lastLoc
                val fresh = l != null && System.currentTimeMillis() - l.time < 10 * 60_000L
                if (nav == null && !simMode) NovaAuto.countryWatch(applicationContext)
                if (nav == null && !simMode) { NovaTiles.autoUpdateAsync(applicationContext); PendingDl.resumeAsync(applicationContext); PoiStore.autoAsync(applicationContext); RoutePack.autoAsync(applicationContext); OfflineKit.autoAsync(applicationContext); NetHealth.tick(applicationContext); NovaAuto.onNetwork(applicationContext) }
            } catch (_: Throwable) {}
            handler.postDelayed(this, 5 * 60_000L)
        }
    }

    private var netCb: android.net.ConnectivityManager.NetworkCallback? = null
    private val netTask = Runnable {
        try { reloadMapIfChanged() } catch (_: Throwable) {}
        try { if (nav == null && !simMode) NovaAuto.onNetwork(applicationContext) } catch (_: Throwable) {}
    }

    /** Build 160: the simulation switches (no internet, no Wi-Fi) ask for the same check a real network change makes. */
    fun pokeNet() { runOnUiThread { handler.removeCallbacks(netTask); handler.postDelayed(netTask, 300L) } }

    /** Build 126: when the internet comes or goes, the map is looked at again so the Nova offline map can take over (and hand back). */
    private fun watchNet() {
        val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            private fun poke() { runOnUiThread { handler.removeCallbacks(netTask); handler.postDelayed(netTask, 2500L) } }
            override fun onAvailable(network: android.net.Network) { poke() }
            override fun onLost(network: android.net.Network) { poke() }
            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) { poke() }
        }
        Compat.watchNet(cm, cb)
        netCb = cb
    }

    override fun onDestroy() {
        super.onDestroy()
        try { netCb?.let { (getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(it) } } catch (_: Throwable) {}
        handler.removeCallbacks(netTask)
        handler.removeCallbacks(autoMapTask)
        handler.removeCallbacks(hubStopTask)
        if (hubOn) { hubOn = false; LocationHub.stop() }
        nav?.end(false, keepTrip = true)   // closed by the system or swiped away: the trip can be resumed
    }

    internal fun clearRoute() {
        routes = emptyList()
        destination = null
        vias = emptyList()
        fromPlace = null
        simMode = false
        departAt = null
        overviewMessage = null
        overviewLoading = false
        searchBox.setText("")
        if (::overview.isInitialized) overview.hide()
        removeRouteLayers()
        showSheet(true)
        follow = true
        mapView?.let { MapFit.reset(it) }
        lastPoint?.let { mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(it).zoom(16.0).build()) }
    }

    // ---------------------------------------------------------------- map drawing

    private fun removeRouteLayers() {
        val style = mapView?.mapboxMap?.style ?: return
        for (id in drawnLayerIds) try { style.removeStyleLayer(id) } catch (_: Throwable) {}
        for (id in drawnSourceIds) try { style.removeStyleSource(id) } catch (_: Throwable) {}
        drawnLayerIds.clear()
        drawnSourceIds.clear()
    }

    /** Grey alternatives first, then the chosen route on top with a white edge so it stands out. */
    private fun drawRoutes() {
        if (!styleReady) return
        val style = mapView?.mapboxMap?.style ?: return
        try {
            removeRouteLayers()
            routes.forEachIndexed { i, r ->
                if (i == selected) return@forEachIndexed
                addLine(style, "alt-$i", r, "#9AA0A6", 8.0, null)
            }
            val r = routes[selected]
            addLine(style, "sel-casing", r, "#FFFFFF", 12.0, null)
            addLine(style, "sel", r, String.format("#%06X", 0xFFFFFF and pal.accent), 9.0, null)
        } catch (e: Throwable) {
            NovaLog.error("MAP", "Could not draw the routes", e)
        }
    }

    private fun addLine(style: Style, id: String, r: Routing.RouteInfo, color: String, width: Double, unused: Any?) {
        style.addSource(geoJsonSource("src-$id") { geometry(LineString.fromLngLats(r.points)) })
        style.addLayer(lineLayer("lay-$id", "src-$id") {
            lineColor(color)
            lineWidth(width)
            lineCap(LineCap.ROUND)
            lineJoin(LineJoin.ROUND)
        })
        drawnSourceIds.add("src-$id")
        drawnLayerIds.add("lay-$id")
    }

    /** Centre and zoom so every route fits between the top card and the bottom card. */
    private fun fitToRoutes() {
        overview.fitView(true)
    }

    // ---------------------------------------------------------------- location

    private fun askLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            showPosition()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                1
            )
        }
    }

    /** Build 95: Android 9 and older ask once for the storage permission, so Nova can make Download/NovaNavigation. */
    private fun askStorage() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29 || DownloadStore.hasStoragePermission(this)) return
            val sp = getSharedPreferences("nova_nav", MODE_PRIVATE)
            if (sp.getBoolean("storage_asked", false)) return
            sp.edit().putBoolean("storage_asked", true).apply()
            TBuilder(this)
                .setTitle("Storage permission")
                .setMessage("Nova saves its backups, logs, reports and updates in Download/NovaNavigation. This Android needs your permission for that.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Allow") { _, _ -> androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 30) }
                .show()
        } catch (_: Throwable) {}
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 30 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) {
            val app = applicationContext
            thread { DownloadStore.ensureFolders(app); DownloadStore.exportAll(app) }
        }
        if (code == 1 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) { LocationHub.register(this); showPosition() }
    }

    private fun showPosition() {
        val mv = mapView ?: return
        // the map engine's own puck stays off: the dot is Nova's own (see dotStep)
        try { mv.location.updateSettings { enabled = false } } catch (_: Throwable) {}
        mv.gestures.addOnMoveListener(object : com.mapbox.maps.plugin.gestures.OnMoveListener {
            override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) {
                follow = false; userMoved = true; userMoveAt = android.os.SystemClock.elapsedRealtime()
            }
            override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector): Boolean {
                userMoveAt = android.os.SystemClock.elapsedRealtime(); return false
            }
            override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) { userMoveAt = android.os.SystemClock.elapsedRealtime() }
        })
    }

    // ---------------------------------------------------------------- Claude connector

    /** The 24-hour switch: when it ended, the connector is off and the person is told once. */
    private fun connectorNotice() {
        try {
            if (Prefs.connectorCheckExpiry(this)) NovaLog.info("RELAY", "Connector switched off after 24 hours")
            if (Prefs.connectorNoticePending(this) && !isFinishing) {
                Prefs.clearConnectorNotice(this)
                TBuilder(this).setTitle("Claude connector")
                    .setMessage("The connector switched off after 24 hours. Switch it on again if you need it.")
                    .setPositiveButton("OK", null).show()
            }
        } catch (e: Throwable) { NovaLog.warn("RELAY", "Notice failed: ${e.message}") }
    }

    private fun pollRelay() {
        runOnUiThread { connectorNotice() }
        if (Prefs.relayToken(this).isEmpty() || !Prefs.connectorActive(this)) return
        thread {
            val now = System.currentTimeMillis()
            if (now - lastStatusPush > 110_000) {
                lastStatusPush = now
                Relay.pushStatus(applicationContext)
            }
            val next = Relay.pending(applicationContext).firstOrNull { it.id !in answered }
            if (next != null) runOnUiThread { askAboutRequest(next) }
        }
    }

    private fun askAboutRequest(p: Relay.PendingRequest) {
        if (asking || isFinishing) return
        asking = true
        var decided = false
        fun finish(ok: Boolean) {
            if (decided) return
            decided = true
            asking = false
            answered.add(p.id)
            thread { Relay.respond(applicationContext, p, ok) }
        }
        val dlg = TBuilder(this)
            .setTitle("Claude test request")
            .setMessage("Claude asks for: ${p.tool}\n\nNothing personal is sent (no tokens, positions or trips).")
            .setCancelable(false)
            .setPositiveButton("Accept") { _, _ -> finish(true) }
            .setNegativeButton("No") { _, _ -> finish(false) }
            .create()
        dlg.show()
        handler.postDelayed({ if (!decided) { try { dlg.dismiss() } catch (_: Throwable) {}; finish(false) } }, 120_000)
    }
}
