package com.nova.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.MultiLineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.Image
import com.mapbox.maps.MapView
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.addLayerBelow
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.circleLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.gestures.OnMoveListener
import com.mapbox.maps.plugin.gestures.OnMapClickListener
import com.mapbox.maps.plugin.gestures.addOnMapClickListener
import com.mapbox.maps.plugin.gestures.removeOnMapClickListener
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.scalebar.scalebar
import java.text.SimpleDateFormat
import java.util.Date
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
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
    destPoint: Point,
    private var destName: String,
    private val fromName: String,
    private val lang: String,
    private val token: String,
    private val sim: Boolean,
    private val onEnd: () -> Unit
) {
    private var engine = NavEngine(route)
        set(v) { field = v; RoadEvents.engine = v }
    init { RoadEvents.engine = engine }
    private val firstRoutePoints = route.points
    private val route0 = route
    private var offlineChecked = false
    private var lastOfflineCheck = 0L
    private var routeAreaBusy = false
    private var mapOffer = false
    private var keepBtn: TextView? = null
    private var goBtn: TextView? = null
    private var dest: Point = destPoint
    private val pal = Theme.pal(act)
    private val voice = VoiceGuide(act, lang).also { it.enabled = Prefs.voiceOn(act) }
    private val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())

    private val spoken = HashSet<String>()
    private var speed = 0.0
    private var lastFixAt = 0L
    private val startedAt = SystemClock.elapsedRealtime()
    private var offCount = 0
    private var offSince = 0L
    private var offHeld = false
    private var lastJumps = 0
    private var lastRefreshAt = 0L
    private var lastFollowCheck = 0L
    private var followFar = 0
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
    private var lastEarly = SystemClock.elapsedRealtime() - 90_000L
    private var earlyBusy = false
    /** Problems already announced: signature to the time saved when we offered (-1 = told there is no better road). */
    private val earlyMap = HashMap<String, Double>()
    private var offerHideAt = 0L
    private lateinit var aiBox: LinearLayout
    private lateinit var aiText: NTextView
    private var aiHideAt = 0L
    private var aiTask = AiSupport.SECOND
    private var lastAiCheck = SystemClock.elapsedRealtime()
    @Volatile private var aiBusy = false
    private var healthChecked = false
    private val aiSeen = HashSet<String>()
    private var offerRoute: Routing.RouteInfo? = null

    private var northUp = Prefs.northUp(act)
    private var follow = true
    private var overviewMode = false
    private var turnsOpen = false
    private var reportsTab = false
    private var lastTurnsBuild = 0L

    // camera and trip bookkeeping
    private var userZoom: Double? = null
    private var curZoom = -1.0
    private var lastAppliedZoom = -1.0
    private var camBearing = Double.NaN
    private var lastTouchAt = 0L
    private val tripStart = System.currentTimeMillis()
    private var drivenBase = 0.0
    private var camBase = 0
    private var maxKmh = 0.0
    private var overspeedEvents = 0
    private var rerouteCount = 0
    private var activeS = 0.0
    private var searchView: View? = null
    private var mapPicker: MapPicker? = null
    private var markerPoint: Point? = null
    private var markerBearing = 0.0
    private var gyroLogged = false

    // simulation
    private var simMult = Prefs.simSpeed(act)
    private var simPaused = false
    private var simSpeed = 0.0

    private lateinit var topBox: LinearLayout
    private lateinit var gpsBanner: TextView
    private lateinit var bannerBox: LinearLayout
    private lateinit var arrowSlotV: FrameLayout
    @Volatile private var rbActive = false
    private lateinit var arrowView: ArrowView
    private lateinit var signalSign: SignalSignView
    private lateinit var markerView: ImageView
    private var markerSize = 0
    private lateinit var bannerRef: TextView
    private lateinit var backBtn: TextView
    private lateinit var backCircle: View
    private lateinit var recBtn: TextView
    private lateinit var recTag: TextView
    private var lastRecAt = 0L
    private var lastRecStrip: String? = null
    private var lastRecOff = false
    private lateinit var targetView: View
    private lateinit var bannerDist: TextView
    private lateinit var bannerText: TextView
    private lateinit var nowOn: TextView
    private lateinit var lanesRow: LinearLayout
    private lateinit var laneWrap: LinearLayout
    private lateinit var lanePill: TextView
    private lateinit var laneChip: TextView
    private var laneSecsEng: NavEngine? = null
    private var laneSecsList: List<Triple<Double, Double, List<Routing.Lane>>> = emptyList()
    private var laneLogged = ""
    private lateinit var turnsPanel: LinearLayout
    private lateinit var turnsList: LinearLayout
    private lateinit var tabTurns: TextView
    private lateinit var tabReports: TextView
    private lateinit var roundabout: RoundaboutView
    private lateinit var bottom: LinearLayout
    private lateinit var rightColView: LinearLayout
    private var zinBtn: View? = null
    private var zoutBtn: View? = null
    private var endBtn: View? = null
    private var menuBtn: View? = null
    private lateinit var rightCol2: LinearLayout
    private lateinit var scaleView: ScaleView
    private lateinit var linkSpeed: NTextView
    private var shareBtn: View? = null

    /** Build 156: asks which family phones get the route being driven. */
    fun shareRoute() {
        try { RouteShare.pick(act, engine.route, fromName, destName, dest) } catch (e: Throwable) { NovaLog.warn("ROUTESHARE", "Share route failed: ${e.message}") }
    }
    private var satBadge: SatBadge? = null
    private var robotBtn: View? = null
    private var searchBtn: View? = null
    private var itemsBtn: View? = null
    private var satMapBtn: View? = null

    // ------------------------------------------------------------------ build 190: fixed right button column + screen scale
    private val slotOrder = listOf("N", "IT", "MP", "AI", "GP", "FD", "SN", "SH", "EN")
    private var zoomReg = false
    private val origTs = HashMap<View, Float>()
    private var uiF = 1f
    private var barF = 1f
    private var uiLand = false
    private var rightSig = ""
    private var barsSig = ""
    private var screenLogged = ""

    private fun slotView(id: String): View? = try {
        when (id) {
            "N" -> if (::compassView.isInitialized) compassView else null
            "ZI" -> zinBtn; "ZO" -> zoutBtn; "IT" -> itemsBtn; "MP" -> satMapBtn; "AI" -> robotBtn
            "GP" -> satBadge?.view; "FD" -> searchBtn
            "SN" -> if (::muteBtn.isInitialized) muteBtn else null
            "SH" -> shareBtn; "EN" -> endBtn
            else -> null
        }
    } catch (_: Throwable) { null }

    private fun computeScale() {
        val d = act.resources.displayMetrics.density
        val w = root.width; val h = root.height
        val land = w > h
        val pct = (if (land) Prefs.uiPctLand(act) else Prefs.uiPctPort(act)) / 100f
        val auto = if (land && Prefs.uiAuto(act)) ((h / d) / 450f).coerceIn(0.7f, 1.2f) else 1f
        val nu = (auto * (1f + pct)).coerceIn(0.5f, 1.6f)
        val nb = if (land) (0.5f * nu).coerceIn(0.3f, 0.9f) else (1f + pct).coerceIn(0.6f, 1.3f)
        if (nu != uiF || nb != barF || land != uiLand) lastBarH = -1
        uiF = nu; barF = nb; uiLand = land
        val sg = "$w x $h px, density $d, ${(w / d).toInt()} x ${(h / d).toInt()} dp, auto ${"%.2f".format(Locale.US, auto)}, user ${(pct * 100).toInt()} %, buttons ${"%.2f".format(Locale.US, uiF)}, bars ${"%.2f".format(Locale.US, barF)}"
        if (sg != screenLogged) { screenLogged = sg; NovaLog.info("SCREEN", sg) }
    }

    private fun setBtnSize(v: View, px: Int, lp: LinearLayout.LayoutParams) {
        lp.width = px; lp.height = px; lp.gravity = Gravity.CENTER_HORIZONTAL
        if (v is TextView) {
            val o = origTs.getOrPut(v) { v.textSize }
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, o * px / dp(50))
        }
        if (v === satBadge?.view) satBadge?.setSize(px)
    }

    private val extraCols = ArrayList<LinearLayout>()
    private var laneH0 = 0
    private var zoomSize = 0
    private var leftW = 0

    /** Build 193: the right buttons fill the free space between the two bars (100 % = exactly full), + and - sit on the left under Record, Menu is a square glued to the bottom bar. Bars are always full width. */
    private fun fitRight() {
        if (!::rightColView.isInitialized || !::rightCol2.isInitialized || !::bottom.isInitialized || !::topBox.isInitialized) return
        val w = root.width; val h = root.height
        if (w <= 0 || h <= 0) return
        if (ended) return
        if (pipMode) { resetBars(); return }
        computeScale()
        val d = act.resources.displayMetrics.density
        val off = Prefs.rightOff(act)
        val shown = slotOrder.filter { it !in off }.mapNotNull { id -> slotView(id)?.let { id to it } }
        val n = shown.size
        val land = uiLand
        val gap = max(dp(3), (4 * d * uiF).toInt())
        val edge = dp(8)
        val barVis = (bottom.height * barF).toInt().let { if (it <= 0) dp(60) else it }
        if (laneWrap.height > 0) laneH0 = laneWrap.height
        val topPad = if (land) (topBox.height * barF).toInt().let { if (it <= 0) dp(40) else it } + ((if (laneH0 > 0) laneH0 else dp(40)) * barF).toInt() + dp(4)
                     else (dp(144) * barF).toInt() + dp(4)
        val botBase = barVis + dp(2)
        val avail = max(dp(60), h - topPad - botBase)
        val userF = (Prefs.rbSize(act, land).coerceIn(50, 200)) / 100f
        val multi = Prefs.rbCols(act)
        val floorS = dp(24)
        val capS = dp(72)
        val units = n + 1.1f
        // size that makes c columns exactly fill the height
        fun fillFor(c: Int): Int {
            val kk = max(0, Math.ceil((units / c - 1.1f).toDouble()).toInt())
            val rest = n - kk
            val per = if (c > 1) (rest + c - 2) / (c - 1) else 0
            val um = max(kk + 1.1f, per.toFloat())
            return ((avail - gap * (um + 1) - 2) / um).toInt()
        }
        var base = fillFor(1)
        if (land || base < dp(34)) {
            if (multi) {
                val want = dp(40)
                var c = 1
                base = fillFor(1)
                while (c < 3 && base < want) { c += 1; base = fillFor(c) }
            }
        }
        base = base.coerceIn(floorS, capS)
        var s = (base * (if (multi) userF else min(1f, userF))).toInt().coerceIn(floorS, capS * 2)
        fun perCol(sz: Int) = max(1, avail / (sz + gap))
        fun outerK(sz: Int) = max(0, (avail - (sz * 1.1f).toInt()) / (sz + gap))
        fun colsFor(sz: Int): Int { val rest = n - min(n, outerK(sz)); return if (rest <= 0) 1 else 1 + (rest + perCol(sz) - 1) / perCol(sz) }
        val maxCols = if (multi) 3 else 1
        while (s > floorS && colsFor(s) > maxCols) s -= 1
        val ms = (s * 1.1f).toInt()
        val k = min(n, outerK(s))
        val per = perCol(s)
        val rest = n - k
        val nInner = if (rest <= 0) 0 else (rest + per - 1) / per
        val outerW = max(s, ms)
        val tallest = max(k * (s + gap) + ms, if (nInner > 0) min(rest, per) * (s + gap) else 0)
        val moveWant = (Prefs.rbMove(act, land) * d).toInt()
        val minBot = barVis
        val maxBot = max(minBot, h - topPad - tallest)
        val botPad = (botBase + moveWant).coerceIn(minBot, maxBot)
        val zs = min(s, dp(60))
        val sig = "$land|$s|$gap|$k|$nInner|${shown.joinToString(",") { it.first }}|$topPad|$botPad|$w|$h"
        if (sig != rightSig) {
            rightSig = sig
            rightColView.removeAllViews(); rightCol2.removeAllViews()
            for (c in extraCols) c.removeAllViews()
            for (id in slotOrder + listOf("ZI", "ZO")) { val v = slotView(id) ?: continue; (v.parent as? android.view.ViewGroup)?.removeView(v); v.visibility = View.GONE }
            while (extraCols.size < max(0, nInner - 1)) {
                val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; elevation = dp(30).toFloat() }
                root.addView(c, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM)); extraCols.add(c)
            }
            val inner = ArrayList<LinearLayout>(); inner.add(rightCol2); inner.addAll(extraCols)
            for ((i, e) in shown.withIndex()) {
                val v = e.second
                v.visibility = View.VISIBLE
                val lp = LinearLayout.LayoutParams(s, s).apply { bottomMargin = gap }
                setBtnSize(v, s, lp)
                if (i < k) rightColView.addView(v, lp)
                else {
                    val ci = (i - k) / per
                    if ((i - k) % per == per - 1 || i == n - 1) lp.bottomMargin = 0
                    inner[ci].addView(v, lp)
                }
            }
            val mlp = LinearLayout.LayoutParams(ms, ms).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = 0 }
            menuBtn?.let { mb ->
                (mb.parent as? android.view.ViewGroup)?.removeView(mb)
                if (mb is TextView) { val o = origTs.getOrPut(mb) { mb.textSize }; mb.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, o * ms / dp(50)) }
                mb.background = Ui.round(pal.card, ms * 0.22f, Color.parseColor("#EF9F27"), dp(2))
                rightColView.addView(mb, mlp)
            }
            val ol = rightColView.layoutParams as FrameLayout.LayoutParams
            ol.gravity = Gravity.END or Gravity.BOTTOM; ol.setMargins(0, 0, edge, botPad); rightColView.layoutParams = ol
            for ((ci, c) in inner.withIndex()) {
                val il = c.layoutParams as FrameLayout.LayoutParams
                il.gravity = Gravity.END or Gravity.BOTTOM; il.setMargins(0, 0, edge + outerW + gap + ci * (s + gap), botPad); c.layoutParams = il
                c.visibility = if (ci < nInner) View.VISIBLE else View.GONE
            }
            // zoom + and - on the left, under Record
            zoomSize = zs
            for ((zi, zv) in listOf("ZI" to zinBtn, "ZO" to zoutBtn)) {
                val v = zv ?: continue
                if (zi in off) { v.visibility = View.GONE; continue }
                (v.parent as? android.view.ViewGroup)?.removeView(v)
                v.visibility = View.VISIBLE
                val lp = FrameLayout.LayoutParams(zs, zs, Gravity.TOP or Gravity.START)
                if (v is TextView) { val o = origTs.getOrPut(v) { v.textSize }; v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, o * zs / dp(50)) }
                v.elevation = dp(30).toFloat()
                if (!zoomReg || v !in ownViews) { ownViews.add(v); views.add(v) }
                root.addView(v, lp)
            }
            zoomReg = true
            NovaLog.info("NAV", "Right buttons: ${n} shown, ${s / d} dp each, menu square ${ms / d} dp, ${1 + nInner} column(s) ($k + $rest), size ${(userF * 100).toInt()} %, move ${Prefs.rbMove(act, land)} dp, zoom left ${zs / d} dp, ${if (land) "landscape" else "portrait"} ${(h / d).toInt()} dp high")
        }
        val leftOn = ("ZI" !in off) || ("ZO" !in off)
        leftW = if (leftOn) edge + zoomSize + dp(8) else 0
        // the bars always use the full width
        val bsig = "0|0|$barF|$w|$h|$outerW|$nInner|$s"
        if (bsig != barsSig) {
            barsSig = bsig
            sizeBar(topBox, barF, 0, false)
            sizeBar(laneWrap, barF, 0, false)
            sizeBar(bottom, barF, 0, true)
            (camChip.layoutParams as FrameLayout.LayoutParams).let { it.rightMargin = 0; camChip.layoutParams = it }
            val rm = edge + outerW + (if (nInner > 0) nInner * (s + gap) else 0) + dp(12)
            (offerBox.layoutParams as? FrameLayout.LayoutParams)?.let { it.rightMargin = rm; offerBox.layoutParams = it }
            (aiBox.layoutParams as? FrameLayout.LayoutParams)?.let { it.rightMargin = rm; aiBox.layoutParams = it }
        } else {
            bottom.pivotY = bottom.height.toFloat()
        }
        // simulation bar (left edge): to the right of the zoom buttons, below the lane row, above the scale, shrunk to fit
        try {
            simBar?.let { sb ->
                if (sb.height > 0) {
                    val lp = sb.layoutParams as FrameLayout.LayoutParams
                    val ml = max(dp(4), leftW)
                    if (land) {
                        val top2 = topPad
                        val bot2 = barVis + (dp(44) * uiF).toInt()
                        val f = min(1f, (h - top2 - bot2).toFloat() / sb.height).coerceAtLeast(0.4f)
                        if (lp.topMargin != top2 || lp.leftMargin != ml || sb.scaleX != f) {
                            lp.gravity = Gravity.START or Gravity.TOP; lp.setMargins(ml, top2, 0, 0); sb.layoutParams = lp
                            sb.pivotX = 0f; sb.pivotY = 0f; sb.scaleX = f; sb.scaleY = f
                        }
                    } else if (lp.leftMargin != ml || sb.scaleX != 1f) {
                        lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL; lp.setMargins(ml, 0, 0, dp(40)); sb.layoutParams = lp
                        sb.scaleX = 1f; sb.scaleY = 1f
                    }
                }
            }
        } catch (_: Throwable) {}
        placeLane()
    }

    /** Zoom + and - go under the Record button (called from placeBadge with the same top). */
    private fun placeZoom(top: Int) {
        if (zoomSize <= 0) return
        val gap = dp(4)
        var y = top + dp(44) + dp(6)
        for (v in listOf(zinBtn, zoutBtn)) {
            val x = v ?: continue
            if (x.visibility != View.VISIBLE || x.parent !== root) continue
            val lp = x.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != y || lp.leftMargin != dp(8) || lp.width != zoomSize) { lp.width = zoomSize; lp.height = zoomSize; lp.setMargins(dp(8), y, 0, 0); x.layoutParams = lp }
            y += zoomSize + gap
        }
    }

    private fun sizeBar(v: View, f: Float, room: Int, bottomPivot: Boolean) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        val ww = if (f == 1f && room == 0) -1 else ((root.width - room) / f).toInt()
        if (lp.width != ww) { lp.width = ww; v.layoutParams = lp }
        v.pivotX = 0f; v.pivotY = if (bottomPivot) v.height.toFloat() else 0f
        v.scaleX = f; v.scaleY = f
    }

    private fun resetBars() {
        if (barsSig == "pip") return
        barsSig = "pip"; rightSig = ""
        for (v in listOf<View?>(topBox, laneWrap, bottom)) {
            val x = v ?: continue
            val lp = x.layoutParams as FrameLayout.LayoutParams
            lp.width = -1; x.layoutParams = lp; x.scaleX = 1f; x.scaleY = 1f
        }
    }

    private fun placeLane() {
        if (!::laneWrap.isInitialized || !::topBox.isInitialized || topBox.height <= 0) return
        val jl = laneWrap.layoutParams as FrameLayout.LayoutParams
        val want = (topBox.height * barF).toInt()
        if (jl.topMargin != want) { jl.topMargin = want; laneWrap.layoutParams = jl }
    }

    /** Called on every layout change of the banner, lane row and bottom bar. */
    private fun placeBadge() {
        if (!::topBox.isInitialized || !::laneWrap.isInitialized) return
        fitRight()
        if (topBox.bottom <= 0) return
        val laneH = if (laneWrap.visibility == View.VISIBLE) (laneWrap.height * barF).toInt() + dp(6) else 0
        val recTop = (topBox.height * barF).toInt() + dp(8) + laneH
        placeRec(recTop); placeZoom(recTop)
    }

    /** Build 189: once a second: the link speed text on the bottom bar and the scale bar. */
    private val uiTick = object : Runnable {
        override fun run() {
            if (ended) return
            try { placeBadge() } catch (_: Throwable) {}
            try {
                val t = if (Prefs.linkSpeedShow(act)) LinkStats.liveText() else ""
                if (t.isEmpty()) { if (linkSpeed.visibility != View.GONE) linkSpeed.visibility = View.GONE }
                else { linkSpeed.text = t; linkSpeed.setTextColor(LinkStats.liveColor()); linkSpeed.visibility = View.VISIBLE }
            } catch (_: Throwable) {}
            try {
                val st = mv.mapboxMap.cameraState
                val lat = st.center.latitude()
                val mpp = 40075016.686 * Math.cos(Math.toRadians(lat)) / (512.0 * Math.pow(2.0, st.zoom) * act.resources.displayMetrics.density)
                scaleView.update(mpp)
            } catch (_: Throwable) {}
            handler.postDelayed(this, 1000)
        }
    }

    private fun placeRec(top: Int) {
        if (!::recBtn.isInitialized) return
        for ((v, extra) in listOf(recBtn to 0, recTag to dp(6))) {
            val lp = v.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != top + extra) { lp.topMargin = top + extra; v.layoutParams = lp }
        }
    }

    private fun updateRecUi() {
        if (!::recBtn.isInitialized) return
        val show = Prefs.recShow(act) && !ended
        val rec = Recorder.active
        recBtn.visibility = if (show && !rec) View.VISIBLE else View.GONE
        recTag.visibility = if (show && rec) View.VISIBLE else View.GONE
        if (rec) { val s = Recorder.elapsedS(); recTag.text = "● REC %d:%02d".format(Locale.US, s / 60, s % 60) }
    }

    private fun askStartRecording() {
        val items = Prefs.recChosen(act)
        TBuilder(act).setTitle("Start recording this trip?")
            .setMessage("Nova will save: " + items.sorted().joinToString("; ") { Recorder.ITEM_NAMES[it - 1] } + ".\n\nThe file goes to Download/NovaNavigation/TripRecords (up to 200 MB). Nothing is sent anywhere unless you share it.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Start") { _, _ -> Recorder.start(act, items); lastRecAt = 0L; updateRecUi() }
            .show()
    }

    private fun askStopRecording() {
        TBuilder(act).setTitle("Stop recording?")
            .setMessage("The record is saved as one file you can share.")
            .setNegativeButton("Keep recording", null)
            .setPositiveButton("Stop and save") { _, _ -> stopRecording() }
            .show()
    }

    /** The trip ended while recording: stop and save without asking (the end-of-trip card offers Share). */
    private fun stopRecordingAtEnd() {
        Recorder.stop(act) { name ->
            T.toast(act, if (name != null) "Trip record saved in Download/NovaNavigation/TripRecords" else "The record could not be saved.", Toast.LENGTH_LONG).show()
            (act as? androidx.appcompat.app.AppCompatActivity)?.let { Recorder.trimAsk(it) }
        }
    }

    private fun stopRecording() {
        Recorder.stop(act) { name ->
            updateRecUi()
            T.toast(act, if (name != null) "Trip record saved in Download/NovaNavigation/TripRecords" else "The record could not be saved.", Toast.LENGTH_LONG).show()
            (act as? androidx.appcompat.app.AppCompatActivity)?.let { Recorder.trimAsk(it) }
        }
        updateRecUi()
    }

    /** One line per second for the recorder, only the groups that were chosen. */
    private fun recordStep() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRecAt < 1000L) return
        lastRecAt = now
        val items = Prefs.recChosen(act)
        val o = org.json.JSONObject()
        val l = LocationHub.lastLoc
        if (1 in items) {
            o.put("lat", l?.latitude ?: JSONObject.NULL).put("lon", l?.longitude ?: JSONObject.NULL)
            o.put("acc", if (l != null && l.hasAccuracy()) l.accuracy.toDouble() else JSONObject.NULL)
            o.put("kmh", Math.round(speed * 3.6)).put("speedSrc", LocationHub.speedSrc).put("bearing", if (l != null && l.hasBearing()) l.bearing.toDouble() else JSONObject.NULL)
            o.put("along", Math.round(engine.along)).put("offM", Math.round(offM)).put("limit", engine.speedLimitKmh())
        }
        if (2 in items) {
            o.put("banner", bannerText.text.toString()).put("dist", bannerDist.text.toString())
            o.put("lanePill", if (lanePill.visibility == View.VISIBLE) lanePill.text.toString() else JSONObject.NULL)
            o.put("strip", if (camChip.visibility == View.VISIBLE) camChip.text.toString() else JSONObject.NULL)
            o.put("then", if (thenRow.visibility == View.VISIBLE) thenText.text.toString() else JSONObject.NULL)
        }
        if (4 in items) {
            val st = LocationHub.status
            o.put("satUsed", st?.used ?: JSONObject.NULL).put("satSeen", st?.seen ?: JSONObject.NULL)
            o.put("source", LocationHub.lastSource).put("fixAgeS", Math.round(LocationHub.ageS() * 10) / 10.0)
        }
        if (5 in items) {
            o.put("step", engine.stepIndex()).put("reroutes", rerouteCount).put("tunnel", tunnel).put("offRoute", offM > offLimit)
        }
        val sp = if (::speedChip.isInitialized) speedChip.text.toString().replace("\n", " ") else ""
        Recorder.data(act, o, sp)
    }


    private lateinit var thenRow: LinearLayout
    private lateinit var distRow: LinearLayout
    private lateinit var junctionBox: LinearLayout
    private lateinit var junctionView: JunctionView
    private lateinit var skipPill: NTextView
    private lateinit var thenArrow: ArrowView
    private lateinit var thenText: TextView
    private var bannerSpacer: View? = null
    private var bigRound: FrameLayout? = null
    private var bigRoundView: RoundaboutView? = null
    private val geoCache = HashMap<Int, Routing.Step?>()
    private val geoAsked = HashSet<Int>()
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
    private lateinit var jamBox: LinearLayout
    private lateinit var jamTitle: TextView
    private lateinit var jamSaves: TextView
    private lateinit var jamLine1: TextView
    private lateinit var jamLine2: TextView
    private lateinit var jamWhere: TextView
    private var jamProblem: EarlyWarning.Problem? = null
    private var whereOn = false
    private lateinit var bubbleLayer: FrameLayout
    private val bubbles = ArrayList<TextView>()
    private var simBar: LinearLayout? = null
    private var simPlay: TextView? = null
    private val simChips = ArrayList<Pair<Int, TextView>>()
    private val views = ArrayList<View>()

    private val hubL: (Location, String) -> Unit = { l, src -> onFix(l, src) }
    private var gapFixes = 0          // fixes since the position came back after a gap
    private var holdSpeed = 0.0
    private var lastRouteBearing = 0.0
    private var sensorTurnAtLoss = 0.0
    private var offLimit = 50.0
    private var proceedEng: NavEngine? = null
    private var baroHeld = false
    private var lastNoData = 0L
    private var baroHoldAt = 0L

    /** True while the barometer shows a clear climb or descent near a ramp, fork, merge, flyover or tunnel part of the route; never longer than 25 s. */
    private fun baroHold(): Boolean {
        return try {
            if (!Prefs.fuseBaro(act) || SensorFusion.baroState == "level") return false
            if (baroHeld && SystemClock.elapsedRealtime() - baroHoldAt > 25000) return false
            val steps = engine.route.steps
            val idx = engine.stepIndex()
            var near = tun.at(engine.along, 150.0) != null
            for (k in (idx - 1)..(idx + 1)) {
                val s = steps.getOrNull(k) ?: continue
                if (s.type.contains("ramp") || s.type == "fork" || s.type == "merge" || s.tunnel) near = true
            }
            near
        } catch (_: Throwable) { false }
    }
    private var lostLogged = false
    private val smoothOn = Prefs.smoothMove(act)
    private var dispAlong = Double.NaN      // where the car icon is drawn, in metres along the route
    private var dispAt = 0L
    private var lastLookAt = 0L
    private var lastCamAt = 0L
    private var fixRouteBearing = 0.0
    private var gapDeviated = false

    // ---- build 65: tunnel mode, zoom hold, alert strip, route icons
    private var tunnel = false
    private var tunnelStart = 0L
    private var tunnelFrom = 0.0
    private var tunnelCap: Double? = null
    private var tunnelEndedAt = 0L
    private var tunnelDark = false
    private var tunnelMotion = false
    private var scrim: View? = null
    private var zoomHold = false
    private var liftPx = 0
    private var camPts: List<Pair<Point, Double>> = emptyList()
    private var lightPts: List<Pair<Point, Double>> = emptyList()
    private var lightAl: List<Double> = emptyList()
    /** Build 84: tunnel stretches of the route in use. */
    @Volatile private var tun: Tunnels.Result = Tunnels.NONE
    private val lightAlerted = HashSet<Int>()
    private var lastIconSync = 0L
    private var iconKey = ""
    private var hazFor: NavEngine? = null
    private var hazList: List<Pair<Double, String>> = emptyList()
    private var stripExtra = -1
    private var stripKey = ""
    private val darkPaint: Paint by lazy {
        Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                0.574f, -1.430f, -0.144f, 0f, 255f,
                -0.426f, -0.430f, -0.144f, 0f, 255f,
                -0.426f, -1.430f, 0.856f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )))
        }
    }

    private val moveListener = object : OnMoveListener {
        override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) {
            lastTouchAt = SystemClock.elapsedRealtime()
            zoomHold = false
            if (follow || overviewMode) { follow = false; updateBar(); updateBackButton() }
        }
        override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector): Boolean {
            lastTouchAt = SystemClock.elapsedRealtime()
            return false
        }
        override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) {}
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (ended) return
            tick()
            if (!sim && SystemClock.elapsedRealtime() - resumeSavedAt > 5_000) saveResume()
            handler.postDelayed(this, 500)
        }
    }

    private val smoothTicker = object : Runnable {
        override fun run() {
            if (ended) return
            try { smoothStep() } catch (e: Throwable) { NovaLog.warn("NAV", "Smooth step failed: ${e.message}") }
            handler.postDelayed(this, 33)
        }
    }

    /** Called by MainActivity's frame loop at the rate DisplayRate allows. */
    fun smoothFrame() {
        if (ended || !smoothOn) return
        smoothStep()
    }

    private val simTicker = object : Runnable {
        override fun run() {
            if (ended) return
            simStep()
            handler.postDelayed(this, 250)
        }
    }

    private fun dp(v: Int) = Ui.dp(act, v)

    // ------------------------------------------------------------------ smooth movement

    /** Smooth drawing is used while the position is on the route; off the route the raw position is shown as before. */
    private fun smoothActive() = smoothOn && !ended && (offM <= offLimit)

    private fun viewAlong(): Double = if (smoothActive() && !dispAlong.isNaN()) dispAlong else engine.along

    private fun viewFix(): NavEngine.Fix = if (smoothActive() && !dispAlong.isNaN()) engine.fixAtAlong(dispAlong) else engine.currentFix()

    /** Speed used to glide between fixes: fades in a long gap and stops when the phone says you turned off the route. */
    private fun gapFactor(): Double {
        if (lastFixAt == 0L) return 1.0
        if (tunnel) return 1.0
        if (gapDeviated) return 0.0
        val age = SystemClock.elapsedRealtime() - lastFixAt
        return if (age <= 15000) 1.0 else max(0.0, 1.0 - (age - 15000) / 45000.0)
    }

    /** About 30 times a second: the drawn position follows the real one at the driving speed and is pulled gently towards it. */
    private fun smoothStep() {
        val now = SystemClock.elapsedRealtime()
        val dt = if (dispAt == 0L) 0.033 else ((now - dispAt) / 1000.0).coerceIn(0.0, 0.2)
        dispAt = now
        if (!smoothActive()) {
            dispAlong = Double.NaN
            // build 81: off the route the arrow turns with the gyroscope between GPS fixes (the next fix puts it right again)
            try {
                val rb = rawBearing
                val y = SensorAssist.yawRate
                if (smoothOn && offM > offLimit && rb != null && SensorAssist.running && Prefs.fuseGyro(act) && abs(y) > 0.5) {
                    rawBearing = (rb + y * dt + 360.0) % 360.0
                    markerBearing = rawBearing!!
                    if (!gyroLogged) { gyroLogged = true; NovaLog.info("GYRO", "Arrow follows the gyroscope between fixes (off the route)") }
                    updateMarker()
                }
            } catch (_: Throwable) {}
            return
        }
        val a = engine.along
        val v = speed * gapFactor()
        val old = dispAlong
        if (old.isNaN() || abs(old - a) > max(40.0, 2.0 * v + 20.0)) dispAlong = a
        else {
            val vd = (v + (a - old) / 0.5).coerceIn(0.0, 2.0 * v + 8.0)
            dispAlong = min(engine.totalM, old + vd * dt)
        }
        val fix = engine.fixAtAlong(dispAlong)
        val first = old.isNaN() || markerPoint == null
        val dB = ((fix.bearing - markerBearing + 540.0) % 360.0) - 180.0
        markerBearing = if (first) fix.bearing else (markerBearing + dB * (1.0 - Math.exp(-dt / 0.25)) + 360.0) % 360.0
        markerPoint = fix.snapped
        if (!first && abs(dispAlong - old) < 0.02 && abs(dB) < 0.3 && now - lastCamAt < 1000) return   // standing still: nothing to redraw
        applyCamera()
        updateMarker()
    }

    /** level: 1 information, 2 warning, 3 urgent. In Beeps mode it plays 1, 2 or 3 beeps and no voice; in Voice mode only the voice. */
    private fun say(t: String, level: Int = 1) {
        if (sim && simSkipVoice) return      // the person chose to skip the voice in this simulation
        simCount("voice")
        Recorder.voice(t)
        when (Prefs.soundMode(act)) {
            "beep" -> Beeper.play(act, level)
            "mute" -> {}
            else -> voice.speak(t)
        }
    }

    private fun warnLevel(type: String): Int {
        val x = type.lowercase()
        return if (x.contains("accident") || x.contains("crash") || x.contains("clos")) 3 else 2
    }

    private fun soundIcon() = when (Prefs.soundMode(act)) { "beep" -> "🔔"; "mute" -> "🔇"; else -> "🔊" }

    private fun applySound(m: String) {
        Prefs.setSoundMode(act, m)
        voice.enabled = m == "voice"
        if (!voice.enabled) voice.silence()
        if (m == "beep") Beeper.play(act, 1)
        if (::muteBtn.isInitialized) muteBtn.text = soundIcon()
    }

    private fun chooseSound() {
        val items = T.arr(arrayOf("🔊  " + T.t("Voice"), "🔔  " + T.t("Beeps (1, 2 or 3)"), "🔇  " + T.t("Mute")))
        val cur = when (Prefs.soundMode(act)) { "beep" -> 1; "mute" -> 2; else -> 0 }
        TBuilder(act).setTitle("Sound").setSingleChoiceItems(items, cur) { d, i ->
            applySound(listOf("voice", "beep", "mute")[i]); d.dismiss()
        }.setNegativeButton("Close", null).show()
    }

    private var wasGpsDist = false

    // ------------------------------------------------------------------ start / end

    @SuppressLint("MissingPermission")
    fun start() {
        handler.post(uiTick)
        NovaAuto.tripActive = true
        if (!sim) try { SavedRoutes.saveAsync(act, route0, destName, dest, fromName) } catch (_: Throwable) {}
        Supervisor.reset()
        if (!sim) saveResume()
        if (!sim || Prefs.pipOn(act)) NavService.start(act)   // the navigation notification keeps every real trip alive
        LocationHub.jumpBaseM = if (Brain.on(act, "gps_jump")) Brain.num(act, "gps_jump") else 0.0
        lastJumps = LocationHub.jumpsIgnored
        if (Prefs.keepScreen(act)) act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        try {
            mv.scalebar.updateSettings { enabled = false }
            mv.compass.updateSettings { enabled = false }
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Could not hide the map ornaments: ${e.message}")
        }
        buildUi()
        applyLayout(true)
        drawRoute()
        Ai.Context.dest = { dest to destName }
        Ai.Context.aheadFacts = { aheadText() }
        Ai.Context.trip = {
            val secs = engine.remainingSeconds()
            val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (secs * 1000).toLong()))
            val nxt = engine.route.steps.getOrNull(engine.stepIndex() + 1)
            "Driving to $destName. Remaining ${Units.distance(engine.remainingRoute())}, ${Units.hm(secs)}, arrival $eta. " +
                "Speed ${"%.0f".format(Locale.US, speed * 3.6)} km/h, limit ${engine.speedLimitKmh().toInt().let { if (it > 0) "$it km/h" else "unknown" }}. " +
                "Next: ${bannerText.text} in ${Units.distance(engine.remainingInStep())}." + (if (nxt != null) "" else "")
        }
        mv.location.updateSettings { enabled = false }   // our own snapped car marker replaces the default puck
        addOverlayLayers()
        try {
            mv.gestures.addOnMoveListener(moveListener)
            // build 76: a tap on the map closes the simulation test panel
            mapTapL = OnMapClickListener { _ -> simPanel?.let { if (it.visibility == View.VISIBLE) it.visibility = View.GONE }; false }
            mv.mapboxMap.addOnMapClickListener(mapTapL!!)
            mv.gestures.updateSettings { rotateEnabled = false; pitchEnabled = false }   // the map always follows your direction
        } catch (_: Throwable) {}
        try { LocationHub.start(act); satBadge?.attach() } catch (_: Throwable) {}
        if (sim) {
            NovaLog.info("SIM", "Simulation started: ${Units.distance(engine.totalM)}, x$simMult; fake GPS fixes go through the real position path")
            LocationHub.simBegin()
            LocationHub.addListener(hubL)
            LocationHub.tracking = true
            simEng = engine
            vAlong = engine.along
            simJumpsAtStart = LocationHub.jumpsIgnored
            handler.postDelayed(simTicker, 250)
        } else if (androidx.core.content.ContextCompat.checkSelfPermission(act, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                LocationHub.addListener(hubL)
                LocationHub.tracking = true
                if (Prefs.motionAssist(act)) { SensorAssist.start(act); SensorFusion.start(act) }
            } catch (e: Throwable) {
                NovaLog.error("NAV", "Could not start GPS updates", e)
            }
        }
        loadCams()
        // build 211: the offline road graph is prepared now, so the first reroute is quick (also with no internet)
        if (!sim) try { NovaRouter.warm(act, engine.currentFix().snapped, dest) } catch (_: Throwable) {}
        NovaLog.info("NAV", "Navigation started: ${Units.distance(engine.totalM)}")
        refresh()
        handler.postDelayed(ticker, 500)
        // build 224: the smooth movement is drawn from MainActivity's frame loop (DisplayRate: 30 per second, up to 60 when the device has spare time)
    }

    /** The camera, traffic-light, ring and position sources and layers. Called at the start and again after the map style was reloaded. */
    private fun addOverlayLayers() {
        val style = mv.mapboxMap.style
        try {
            style?.addStyleImage("nova-cam", 1f, iconImage(58, "#FF6F00", "\uD83D\uDCF7", false, 0.42f, 0.05f), false, emptyList(), emptyList(), null)
            style?.addStyleImage("nova-light", 1f, iconImage(64, "#2E7D32", "\uD83D\uDEA6"), false, emptyList(), emptyList(), null)
            style?.addSource(geoJsonSource(LIGHT_SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style?.addLayer(symbolLayer(LIGHT_LAYER, LIGHT_SRC) {
                iconImage("nova-light")
                iconAllowOverlap(true)
                iconIgnorePlacement(true)
            })
            style?.addSource(geoJsonSource(CAM_SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style?.addLayer(symbolLayer(CAM_LAYER, CAM_SRC) {
                iconImage("nova-cam")
                iconAllowOverlap(true)
                iconIgnorePlacement(true)
            })
            style?.addSource(geoJsonSource(RING_SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style?.addLayer(circleLayer(RING_LAYER, RING_SRC) {
                circleRadius(16.0)
                circleOpacity(0.0)
                circleStrokeColor("#00B0FF")
                circleStrokeWidth(4.0)
                circleStrokeOpacity(1.0)
            })
            style?.addSource(geoJsonSource(POS_SRC) { geometry(engine.currentFix().snapped) })
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not add the position marker", e)
        }
    }

    /** Build 160: the map style was loaded again (the Nova offline map took over or gave back, or the satellite button): draw the trip layers again. */
    fun onStyleReloaded() {
        if (ended) return
        try {
            addOverlayLayers()
            drawRoute()
            passedAt = -1000.0
            updatePassed()
            if (simJamAlong > 0.0) try { drawRoute() } catch (_: Throwable) {}
            NovaLog.info("NAV", "Trip layers redrawn after the map changed")
        } catch (e: Throwable) { NovaLog.warn("NAV", "Redraw after the map changed failed: ${e.message}") }
    }

    private val resumeStartedAt = SystemClock.elapsedRealtime()
    private var resumeSavedAt = 0L

    private fun saveResume() {
        resumeSavedAt = SystemClock.elapsedRealtime()
        if (arrivedAt != 0L) TripResume.clear(act)
        else TripResume.save(act, destName, dest, Providers.activeVia, resumeSavedAt - resumeStartedAt > 30_000)
    }

    fun end(arrived: Boolean, keepTrip: Boolean = false) {
        if (ended) return
        ended = true
        try { BtService.tripEnded() } catch (_: Throwable) {}
        NovaAuto.tripActive = false
        if (sim) SimNet.reset()
        if (!sim && !keepTrip) TripResume.clear(act)
        RoadEvents.engine = null
        NavService.stop(act)
        handler.removeCallbacksAndMessages(null)
        try { satBadge?.detach(); LocationHub.removeListener(hubL); LocationHub.tracking = false; if (sim) LocationHub.simEnd(); LocationHub.stop(); SensorAssist.stop(); SensorFusion.stop() } catch (_: Throwable) {}
        try {
            mv.gestures.removeOnMoveListener(moveListener)
            mapTapL?.let { mv.mapboxMap.removeOnMapClickListener(it) }; mapTapL = null
            mv.gestures.updateSettings { rotateEnabled = true; pitchEnabled = true }
        } catch (_: Throwable) {}
        Ai.Context.trip = null; Ai.Context.dest = null; Ai.Context.aheadFacts = null
        closeSearch()
        saveTrip(arrived || arrivedAt != 0L)
        if (Recorder.active) { Recorder.event(act, "end", if (arrived) "arrived" else "ended", false); stopRecordingAtEnd() }
        voice.shutdown()
        act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scrim?.let { try { root.removeView(it) } catch (_: Throwable) {} }
        scrim = null
        views.forEach { root.removeView(it) }
        views.clear()
        removeLayers()
        try { mv.scalebar.updateSettings { enabled = true } } catch (_: Throwable) {}
        MapFit.reset(mv)
        NovaLog.info(if (sim) "SIM" else "NAV", if (arrived) "Arrived" else "Ended by the user")
        onEnd()
        if (sim) showSimReport(arrived || arrivedAt != 0L) else showTripEnd(arrived || arrivedAt != 0L)
    }

    fun speakTest() = voice.speak(VoiceGuide.phrase(lang, "test"))

    // ------------------------------------------------------------------ location

    private fun onFix(l: Location, src: String = "GPS") {
        if (ended) return
        if (l.hasAccuracy() && l.accuracy > 60f) return
        if (tunnel && l.hasAccuracy() && l.accuracy > 40f) return      // the first weak fixes at a tunnel exit are not used
        val now0 = SystemClock.elapsedRealtime()
        val gap = lastFixAt != 0L && now0 - lastFixAt > 4000
        if (gap) gapFixes = 0 else gapFixes++
        lastFixAt = now0
        lostLogged = false
        holdSpeed = 0.0
        SensorAssist.reset()
        if (l.hasSpeed() && (!l.hasAccuracy() || l.accuracy < 25f)) SensorAssist.onGpsSpeed(l.speed.toDouble(), SystemClock.elapsedRealtimeNanos())
        rawPos = Point.fromLngLat(l.longitude, l.latitude)
        rawBearing = if (l.hasBearing() && l.hasSpeed() && l.speed > 2f) l.bearing.toDouble() else try { SensorFusion.heading(act) } catch (_: Throwable) { null }
        if (LocationHub.speedAgeS() < 3.0) speed = speed * 0.5 + LocationHub.speedMs * 0.5     // smoothed, from the best source (GPS, movement, other phone)
        else if (l.hasSpeed()) speed = speed * 0.5 + l.speed.toDouble() * 0.5
        val tunnelBefore = engine.along
        val fix = engine.update(l.longitude, l.latitude, gap || gapFixes < 3)
        if (tunnel) {
            val secs = (now0 - tunnelStart) / 1000
            NovaLog.info("TUNNEL", "GPS back after $secs s: the car was moved ${"%.0f".format(Locale.US, tunnelBefore - tunnelFrom)} m by estimate; the real position corrected it by ${"%.0f".format(Locale.US, engine.along - tunnelBefore)} m (accuracy ${if (l.hasAccuracy()) l.accuracy.toInt().toString() else "unknown"} m)")
            tunnel = false
            tunnelCap = null
            tunnelEndedAt = now0
            NovaLog.info("TUNNEL", if (tunnelMotion) "Motion speed was used in the tunnel (ended at ${"%.0f".format(Locale.US, SensorAssist.estSpeed * 3.6)} km/h; real GPS speed ${if (l.hasSpeed()) "%.0f".format(Locale.US, l.speed * 3.6) else "unknown"} km/h; ${SensorAssist.fitInfo()})" else "Last speed was kept in the tunnel (motion speed not trusted: ${SensorAssist.fitInfo()})")
            SensorAssist.endDeadReckon()
            gapDeviated = false
        }
        offM = fix.offRouteM
        lastRouteBearing = fix.bearing
        fixRouteBearing = fix.bearing
        if (gapDeviated) { gapDeviated = false; NovaLog.info("NAV", "GPS is back after an estimated gap") }
        // the limit grows with the reported accuracy and near roundabouts and interchanges, where fixes wander most
        val acc = if (l.hasAccuracy()) l.accuracy.toDouble() else 20.0
        val wide = engine.nearComplexJunction()
        offLimit = max(50.0, 2.5 * acc) * (if (wide) 1.6 else 1.0)
        if (wide) offLimit = max(offLimit, 80.0)
        val need = if (wide) 6 else 4
        if (gapFixes < 2 || acc > 40.0) {
            // ignore: first fixes after a gap and weak fixes do not count towards leaving the route
        } else if (offM > offLimit && baroHold()) {
            // build 84: the barometer shows a climb or descent on a ramp, flyover or tunnel entrance of the route: GPS drift, not a wrong turn
            if (!baroHeld) { baroHeld = true; baroHoldAt = SystemClock.elapsedRealtime(); NovaLog.info("BARO", "Off-route held: the car is ${offM.toInt()} m from the route but the barometer shows ${SensorFusion.baroState} on a ramp, flyover or tunnel part of the route") }
        } else if (offM > offLimit) { baroHeld = false; if (offCount == 0) offSince = SystemClock.elapsedRealtime(); offCount++ } else {
            baroHeld = false
            if (offHeld) { offHeld = false; Supervisor.note("False off-route held", "the car was ${offM.toInt()} m from the route for a short time and came back; no new route was made") }
            offCount = 0
        }
        if (offCount >= need) {
            val hold = if (Brain.on(act, "false_offroute")) Brain.num(act, "false_offroute") * 1000.0 else 0.0
            if (SystemClock.elapsedRealtime() - offSince < hold) offHeld = true
            else { offHeld = false; tryReroute(Point.fromLngLat(l.longitude, l.latitude)) }
        }
        activeS += 1.0
        refresh()
    }

    /** Without GPS: finds which road at a recent junction matches the heading the phone measured, and writes it to the log. */
    private fun logGapRoad(dev: Double) {
        try {
            val steps = engine.route.steps
            val idx = engine.stepIndex()
            val heading = ((fixRouteBearing + SensorAssist.turnedDeg) % 360.0 + 360.0) % 360.0
            val all = (interList(steps, idx) + interList(steps, idx + 1))
            val near = all.filter { it.first in (engine.along - 150.0)..(engine.along + 30.0) }.minByOrNull { abs(it.first - engine.along) }
            var msg = "No GPS: the phone turned ${"%.0f".format(Locale.US, dev)}° away from the route, heading now ${"%.0f".format(Locale.US, heading)}°"
            if (near != null) {
                val x = near.second
                var bestK = -1
                var bestD = 999.0
                x.bearings.forEachIndexed { k, b ->
                    if (k != x.inIdx && x.entry.getOrElse(k) { true }) {
                        val d = abs(((b - heading) % 360.0 + 540.0) % 360.0 - 180.0)
                        if (d < bestD) { bestD = d; bestK = k }
                    }
                }
                if (bestK >= 0) msg += "; nearest junction ${"%.0f".format(Locale.US, engine.along - near.first)} m back, best matching road ${x.bearings[bestK]}° (off by ${"%.0f".format(Locale.US, bestD)}°)${if (bestK == x.outIdx) " = the route road" else ""}"
            }
            NovaLog.warn("GAP", msg)
        } catch (e: Throwable) {
            NovaLog.warn("GAP", "Road check failed: ${e.message}")
        }
    }

    /** Between fixes, keep moving along the route so the screen does not freeze for a second. */
    private var lastSpeedWarn = 0L

    /** Build 66: the live supervisor's small checks (rules and numbers come from the Brain, Settings 22). No popups. */
    private fun supervise() {
        if (ended || arrivedAt != 0L) return
        val now = SystemClock.elapsedRealtime()
        LocationHub.jumpBaseM = if (Brain.on(act, "gps_jump")) Brain.num(act, "gps_jump") else 0.0
        val j = LocationHub.jumpsIgnored
        if (j > lastJumps) { Supervisor.note("GPS jump ignored", "${j - lastJumps} position(s) that jumped were not used"); lastJumps = j }
        if (Brain.on(act, "resync") && lastRefreshAt != 0L && !tunnel && LocationHub.ageS() < 2.0 && now - lastRefreshAt > Brain.num(act, "resync") * 1000.0) {
            Supervisor.note("Banner re-synced", "the banner was not refreshed for ${(now - lastRefreshAt) / 1000} s while positions kept arriving", 20_000L)
            refresh()
        }
        if (Brain.on(act, "follow_repair") && follow && !overviewMode && !zoomHold && userZoom == null && !tunnel && now - lastFollowCheck > 2000L) {
            lastFollowCheck = now
            try {
                val c = mv.mapboxMap.cameraState.center
                val car = engine.currentFix().snapped
                val d = NavEngine.dist(c, car)
                // build 213: the distance in metres means nothing when the map is zoomed out or looks ahead (2.4 km can be 100 px). The car is lost only when it is not in the middle of the screen.
                val sc = mv.mapboxMap.pixelForCoordinate(car)
                val w = mv.width.toDouble(); val h = mv.height.toDouble()
                val lost = w > 0 && h > 0 && (sc.x < w * 0.1 || sc.x > w * 0.9 || sc.y < h * 0.1 || sc.y > h * 0.9)
                if (d > Brain.num(act, "follow_repair") && lost) followFar++ else followFar = 0
                if (followFar >= 2) {
                    followFar = 0
                    Supervisor.note("Map following repaired", "the car was off the screen centre (${d.toInt()} m, at ${sc.x.toInt()},${sc.y.toInt()} of ${w.toInt()}x${h.toInt()} px, zoom ${"%.1f".format(Locale.US, mv.mapboxMap.cameraState.zoom)}); recentred", 15_000L)
                    recenter()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun tick() {
        if (!sim) try { BtService.navTick(act, engine, dest) } catch (_: Throwable) {}
        try { updateRecUi(); if (Recorder.active) recordStep() } catch (e: Throwable) { NovaLog.warn("RECORDER", "Step failed: ${e.message}") }
        try { supervise() } catch (e: Throwable) { NovaLog.warn("SUPERVISOR", "Check failed: ${e.message}") }
        updateSpeedChip()
        if (LocationHub.speedState() == 0 && LocationHub.ageS() < 3.0 && SystemClock.elapsedRealtime() - lastSpeedWarn > 30000) {
            lastSpeedWarn = SystemClock.elapsedRealtime()
            NovaLog.warn("SPEED", "Fresh position but no speed value (source ${LocationHub.lastSource}, last speed source '${LocationHub.speedSrc}'): showing a dash")
        }
        if (voice.enabled != Prefs.voiceOn(act)) {
            voice.enabled = Prefs.voiceOn(act)
            if (!voice.enabled) voice.silence()
            if (::muteBtn.isInitialized) muteBtn.text = soundIcon()
        }
        run {
            val gd = LocationHub.guardOn && LocationHub.disturbed
            if (gd && !wasGpsDist && !sim) say(VoiceGuide.phrase(lang, "gpsdist"), 3)
            wasGpsDist = gd
        }
        val age = SystemClock.elapsedRealtime() - lastFixAt
        try { OsmLimits.tick(engine) } catch (e: Throwable) { NovaLog.warn("SPEEDLIMIT", "Check failed: ${e.message}") }
        updateTunnel(age)
        if (lastFixAt != 0L && age in 1500..(if (tunnel) tunnelMaxMs() else 60_000L) && speed > 1.5) {
            // keep going along the route; after 15 s the speed fades so a long gap does not run far ahead (not in a tunnel: up to 10 minutes at the last speed)
            val f = if (tunnel) 1.0 else if (age <= 15000) 1.0 else max(0.0, 1.0 - (age - 15000) / 45000.0)
            var sp = if (tunnel && tunnelMotion) SensorAssist.estSpeed else speed * f
            val capNow = tunnelCap
            if (tunnel && capNow != null && engine.along >= capNow) sp = 0.0
            if (!tunnel && age > 4000 && SensorAssist.running) {
                // the turn the phone felt, minus the turn the route itself makes: a bend in the route is not a deviation
                val expected = ((engine.currentFix().bearing - fixRouteBearing + 540.0) % 360.0 + 360.0) % 360.0 - 180.0
                val dev = ((SensorAssist.turnedDeg - expected) % 360.0 + 540.0) % 360.0 - 180.0
                if (Math.abs(dev) > 45.0) {
                    sp = 0.0      // the phone says we turned away from the route: stop guessing
                    if (!gapDeviated) { gapDeviated = true; logGapRoad(dev) }
                }
            }
            if (sp > 0.0) { engine.advance(sp * 0.5); refresh() }
            if (age > 5000 && !lostLogged) { lostLogged = true; NovaLog.warn("NAV", "No position for ${age / 1000} s: holding the place on the route") }
        }
        if (arrivedAt != 0L && SystemClock.elapsedRealtime() - arrivedAt > 5000) end(true)
        val now = SystemClock.elapsedRealtime()
        if (offerHideAt != 0L && now > offerHideAt) hideOffer()
        if (Providers.activeVia.isNotEmpty()) { val me = engine.currentFix().snapped; Providers.activeVia = Providers.activeVia.filter { Providers.kmBetween(me, it) > 0.08 } }
        if (aiHideAt != 0L && now > aiHideAt) { aiBox.visibility = View.GONE; aiHideAt = 0L }
        if (Prefs.aiCard(act) && arrivedAt == 0L && !rerouting && !aiBusy) {
            if (!healthChecked && now - startedAt > 20000) { healthChecked = true; checkHealthCard() }
            else if (now - lastAiCheck > 300000 && engine.remainingRoute() > 5000) { lastAiCheck = now; checkProviderCard() }
        }
        if (Prefs.fasterRoute(act) && !rerouting && arrivedAt == 0L && offerHideAt == 0L && now - lastFasterCheck > 180000 && engine.remainingRoute() > 3000) {
            lastFasterCheck = now
            checkFaster()
        }
        if (Prefs.earlyWarning(act) && !rerouting && arrivedAt == 0L && offerHideAt == 0L && !earlyBusy &&
            now - lastEarly > 120000 && engine.remainingRoute() > 2500) {
            lastEarly = now
            checkAhead()
        }
        if (arrivedAt == 0L && offerHideAt == 0L && !routeAreaBusy &&
            ((lastOfflineCheck == 0L && now - startedAt > 20000) || (lastOfflineCheck != 0L && now - lastOfflineCheck > 30 * 60_000L))) {
            offlineChecked = true
            lastOfflineCheck = now
            checkOfflineMap()
        }
        updateGpsBanner()
        updateMarker()
        val ar = Prefs.autoReturn(act)
        if (ar > 0 && !zoomHold && (!follow || overviewMode || userZoom != null) && searchView == null && mapPicker == null && now - lastTouchAt > ar * 1000L) recenter()
    }

    private fun tryReroute(from: Point) {
        val now = SystemClock.elapsedRealtime()
        if (rerouting || now - lastReroute < 15000) return
        // build 211: the box leads. Without internet Providers.routes plans offline from the routing pack; only with no saved map at all is there nothing to plan with
        val noSavedMap = RoutePack.installed(act).isEmpty() && !NovaTiles.hasAny(act)
        if (!SavedRoutes.online(act) && noSavedMap) {
            // build 84: no data, so no new road can be found; the way back to the route stays shown
            lastReroute = now
            if (now - lastNoData > 60000) {
                lastNoData = now
                T.toast(act, "No data: Nova cannot find a new road. Go back to the highlighted route.", Toast.LENGTH_LONG).show()
                NovaLog.info("NAV", "Off route with no data: showing the way back to the route only")
            }
            return
        }
        rerouting = true
        lastReroute = now
        say(VoiceGuide.phrase(lang, "reroute"), 2)
        NovaLog.info("NAV", "Off route: recalculating")
        thread {
            val (list, fail) = Providers.routes(act, from, dest, lang, quick = true)
            act.runOnUiThread {
                rerouting = false
                Providers.takeNote()?.let { T.toast(act, it, Toast.LENGTH_LONG).show() }
                if (ended) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    NovaLog.warn("NAV", "Reroute failed: ${fail?.message}")
                    return@runOnUiThread
                }
                swapEngine(NavEngine(list[0]))
                rerouteCount++
                Recorder.event(act, "route", "new route made (reroute $rerouteCount)")
                spoken.clear()
                offCount = 0
                offM = 0.0
                drawRoute()
                loadCams()
                say(VoiceGuide.phrase(lang, "rerouted"), 2)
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

    // ---- simulation state (build 54): a virtual car drives; its fake GPS fixes go through LocationHub like real ones
    private var vAlong = 0.0
    private var simEng: NavEngine? = null
    private var simOff = false              // the virtual car has left the route (wrong turn)
    private var simRejoin = false
    private var vFree: Point? = null
    private var vHead = 0.0
    private var simSpeedModeUsed = false
    private var simSpeedMode = 0            // 0 = the limit, 10/20/30 = over the limit by that many km/h, -1 = stop
    private var gpsCutUntil = 0L
    private var simNoise = false
    private var simJumpM = 0.0
    private var simJamAlong = 0.0
    private var simSkipVoice = false
    private var simTickN = 0
    private var simJumpsAtStart = 0
    private var simPanel: LinearLayout? = null
    private var mapTapL: OnMapClickListener? = null
    private val simCounts = HashMap<String, Int>()
    private val simInjected = LinkedHashMap<String, Int>()
    private val rnd = java.util.Random()

    private fun simCount(k: String) { if (sim) simCounts[k] = (simCounts[k] ?: 0) + 1 }
    private fun simInject(k: String, detail: String) {
        simInjected[k] = (simInjected[k] ?: 0) + 1
        NovaLog.info("SIM", "TEST: $detail (at ${engine.along.toInt()} m)")
    }

    private fun offsetPoint(p: Point, bearingDeg: Double, m: Double): Point {
        val r = Math.toRadians(bearingDeg)
        val dN = Math.cos(r) * m
        val dE = Math.sin(r) * m
        return Point.fromLngLat(p.longitude() + dE / (111320.0 * Math.cos(Math.toRadians(p.latitude()))), p.latitude() + dN / 110540.0)
    }

    /** The jam made by the "Jam ahead" test: reported like a real stopped-traffic problem 1.2 km ahead. */
    private fun simProblem(eng: NavEngine): EarlyWarning.Problem? {
        if (!sim || simJamAlong <= 0.0 || eng.along > simJamAlong - 400.0) return null
        return EarlyWarning.Problem("jam_severe", simJamAlong, 900.0, "simulation")
    }

    /** One simulated moment (a quarter of a second): the virtual car drives; once a second a fake GPS fix is sent. */
    private fun simStep() {
        if (simEng !== engine) { simEng = engine; vAlong = engine.along; simOff = false; vFree = null }
        val dt = 0.25
        val paused = simPaused || arrivedAt != 0L
        val limit = engine.speedLimitKmh()
        var target = if (limit > 0) limit / 3.6 else fallbackSpeed()
        if (simSpeedMode > 0) target += simSpeedMode / 3.6
        if (simSpeedMode < 0) target = 0.0
        val rem = engine.remainingRoute()
        if (!simOff && rem < 80) target = min(target, max(2.0, rem / 8))
        if (paused) { simSpeed = 0.0 } else simSpeed += (target - simSpeed).coerceIn(-6.0 * dt, 3.5 * dt)
        val step = simSpeed * dt * simMult
        if (simOff) {
            var p = vFree ?: engine.pointAt(vAlong)
            if (simRejoin) {
                val a = engine.alongOf(p, 3000.0)
                if (a != null) {
                    val tp = engine.pointAt(a)
                    if (NavEngine.dist(p, tp) < 20.0) { simOff = false; simRejoin = false; vAlong = a; vFree = null; simInject("rejoin", "The car is back on the route") }
                    else { vHead = NavEngine.bearing(p, tp); p = offsetPoint(p, vHead, step) }
                } else p = offsetPoint(p, vHead, step)
            } else p = offsetPoint(p, vHead, step)
            if (simOff) vFree = p
        } else {
            vAlong = min(engine.totalM, vAlong + step)
        }
        activeS += dt * (simMult - 1)          // every fix adds one second; this makes the trip clock run at the chosen speed
        simTickN++
        if (simTickN % 4 == 0) emitFix()
    }

    /** The fake GPS fix: where the virtual car really is, with the noise or jump the person asked for. */
    private fun emitFix() {
        val now = SystemClock.elapsedRealtime()
        if (now < gpsCutUntil || SimNet.noGps) return
        val truth = if (simOff) (vFree ?: engine.pointAt(vAlong)) else engine.pointAt(vAlong)
        val bearing = if (simOff) vHead else engine.fixAtAlong(vAlong).bearing
        var p = truth
        var acc = 3f
        if (simNoise) {
            val d = Math.abs(rnd.nextGaussian()) * 6.0
            p = offsetPoint(p, rnd.nextDouble() * 360.0, d)
            acc = 10f
        }
        if (simJumpM > 0.0) {
            p = offsetPoint(p, (bearing + 90.0) % 360.0, simJumpM)
            simJumpM = 0.0
        }
        val l = android.location.Location("sim")
        l.latitude = p.latitude(); l.longitude = p.longitude()
        l.accuracy = acc
        l.bearing = bearing.toFloat()
        l.speed = (simSpeed * simMult).toFloat()
        l.time = System.currentTimeMillis()
        l.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        LocationHub.simFeed(l)
    }

    private fun simSyncAfterSeek() {
        vAlong = engine.along; simOff = false; simRejoin = false; vFree = null
        gapFixes = 0
        LocationHub.simBegin()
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

    private val ownViews = ArrayList<View>()
    private val pipSaved = HashMap<View, Int>()

    @Volatile private var pipMode = false
    private var markerCur = 0

    /** Build 72: the saved Edit layout (offsets, size, colour, hidden) put on the driving-screen elements. */
    private fun applyLayout(on: Boolean = true) {
        try {
            val rc = rightColView
            val n = rc.childCount
            val map = listOf(
                "arrow" to arrowView, "signal" to signalSign, "dist" to bannerDist, "chips" to bannerRef,
                "street" to bannerText, "then" to thenRow,
                "spd" to speedChip, "lim" to signView, "ret" to (targetView.parent as? View), "eta" to (barTitle.parent as? View), "ovw" to overviewPill
            )
            for ((id, v) in map) LayoutStore.apply(act, id, v, on)
        } catch (e: Throwable) { NovaLog.warn("LAYOUT", "Layout not applied: ${e.javaClass.simpleName} ${e.message}") }
    }
    private val pipTick = object : Runnable {
        override fun run() {
            if (!pipMode || ended) return
            pipEnforce()
            handler.postDelayed(this, 400)
        }
    }
    private val pipLayoutL = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (pipMode) pipEnforce() }

    /** Build 71: floating window = slim banner (20 %) + map (80 %), everything scales with the window. */
    private fun pipEnforce() {
        try {
            for (v in ownViews) if (v !== topBox && v !== markerView && v.visibility != View.GONE) v.visibility = View.GONE
            for (i in 0 until topBox.childCount) { val c = topBox.getChildAt(i); if (c !== bannerBox && c.visibility != View.GONE) c.visibility = View.GONE }
            thenRow.visibility = View.GONE; nowOn.visibility = View.GONE; bannerRef.visibility = View.GONE; signalSign.visibility = View.GONE
            val h = root.height
            if (h <= 0) return
            // build 91: the car arrow stays on the map in the floating window, smaller when the window is small
            val ms = min(markerSize, max(dp(24), (root.width * 0.14f).toInt()))
            if (markerCur != ms) { markerCur = ms; val ml = markerView.layoutParams; ml.width = ms; ml.height = ms; markerView.layoutParams = ml }
            val bh = (h * 0.20f).toInt()
            val lp = topBox.layoutParams as FrameLayout.LayoutParams
            if (lp.height != bh) { lp.height = bh; topBox.layoutParams = lp }
            topBox.setPadding(0, 0, 0, 0)
            bannerBox.setPadding(bh / 8, 0, bh / 8, 0)
            val a = (bh * 0.86f).toInt()
            fun fix(v: View, w: Int, hh: Int) { val l = v.layoutParams; if (l.width != w || l.height != hh) { l.width = w; l.height = hh; v.layoutParams = l } }
            fix(arrowView, a, a); fix(roundabout, a, a)
            val sl = arrowSlotV.layoutParams as LinearLayout.LayoutParams
            if (sl.width != a || sl.height != a) { sl.width = a; sl.height = a; sl.marginEnd = bh / 10; arrowSlotV.layoutParams = sl }
            bannerDist.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, bh * 0.38f)
            TextViewCompat.setAutoSizeTextTypeWithDefaults(bannerText, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
            bannerText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, bh * 0.2f)
        } catch (_: Throwable) {}
    }

    fun setPip(on: Boolean) {
        if (on == pipMode) return
        if (on) {
            pipSaved.clear()
            for (v in ownViews) { if (v === topBox) continue; pipSaved[v] = v.visibility }
            pipMode = true
            applyLayout(false)
            root.addOnLayoutChangeListener(pipLayoutL)
            pipEnforce()
            handler.post(pipTick)
        } else {
            pipMode = false
            root.removeOnLayoutChangeListener(pipLayoutL)
            handler.removeCallbacks(pipTick)
            try {
                val lp = topBox.layoutParams as FrameLayout.LayoutParams
                lp.height = -2; topBox.layoutParams = lp
                topBox.setPadding(0, 0, 0, 0)
                bannerBox.setPadding(dp(12), 0, dp(12), dp(4))
                fun fix(v: View, w: Int, hh: Int) { val l = v.layoutParams; l.width = w; l.height = hh; v.layoutParams = l }
                fix(arrowView, dp(72), dp(72)); fix(roundabout, dp(84), dp(84))
                val sl = arrowSlotV.layoutParams as LinearLayout.LayoutParams
                sl.width = dp(110); sl.height = dp(84); sl.marginEnd = dp(6); arrowSlotV.layoutParams = sl
                bannerDist.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 28f)
                bannerText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(bannerText, 14, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            } catch (_: Throwable) {}
            for ((v, vis) in pipSaved) v.visibility = vis
            try { markerCur = markerSize; val ml = markerView.layoutParams; ml.width = markerSize; ml.height = markerSize; markerView.layoutParams = ml } catch (_: Throwable) {}
            applyLayout(true)
            for (i in 0 until topBox.childCount) { val c = topBox.getChildAt(i); if (c !== bannerBox && c !== gpsBanner && c !== turnsPanel) c.visibility = View.VISIBLE }
            pipSaved.clear()
        }
    }

    private fun add(v: View, lp: FrameLayout.LayoutParams) {
        ownViews.add(v)
        root.addView(v, lp)
        views.add(v)
        if (tunnelDark && !pal.night && v !== markerView) darken(v, true)
    }

    private fun roundBtn(content: View, size: Int = 48, onClick: () -> Unit) {
        content.setOnClickListener { onClick() }
    }

    private fun circleText(t: String, bg: Int, ink: Int = pal.text) = NTextView(act).apply {
        text = t
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(ink)
        background = Ui.round(bg, dp(26).toFloat())
        elevation = dp(4).toFloat()
    }

    private fun buildUi() {
        // ---- vehicle marker (below every other control)
        markerSize = dp(when (Prefs.iconSize(act)) { "small" -> 40; "large" -> 68; else -> 52 })
        markerView = ImageView(act).apply {
            setImageBitmap(VehicleIcon.bitmap(Prefs.vehicleIcon(act), markerSize * 2, pal.accent))
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.INVISIBLE
        }
        add(markerView, FrameLayout.LayoutParams(markerSize, markerSize, Gravity.LEFT or Gravity.TOP))

        // ---- top: GPS note, banner, lanes, next-turns panel
        topBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0B5D4A")) }
        bannerSpacer = View(act)
        topBox.addView(bannerSpacer, LinearLayout.LayoutParams(-1, dp(8)))
        root.post {
            try {
                val inset = androidx.core.view.ViewCompat.getRootWindowInsets(root)
                    ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: dp(24)
                val loc = IntArray(2)
                root.getLocationOnScreen(loc)
                val need = max(dp(4), inset - loc[1] + dp(4))
                bannerSpacer?.layoutParams = LinearLayout.LayoutParams(-1, need)
            } catch (_: Throwable) {
            }
        }
        gpsBanner = NTextView(act).apply {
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
            setPadding(dp(12), 0, dp(12), dp(4))
            setOnClickListener { if (rbActive) showBigRoundabout() else toggleTurns() }
        }
        val arrowSlot = FrameLayout(act)
        arrowSlotV = arrowSlot
        arrowView = ArrowView(act).apply { color = Color.WHITE; weight = 1.4f; outline = true }
        signalSign = SignalSignView(act).apply { visibility = View.GONE }
        arrowSlot.addView(signalSign, FrameLayout.LayoutParams(dp(34), dp(74), Gravity.START or Gravity.CENTER_VERTICAL))
        arrowSlot.addView(arrowView, FrameLayout.LayoutParams(dp(72), dp(72), Gravity.END or Gravity.CENTER_VERTICAL))
        roundabout = RoundaboutView(act).apply {
            compact = true
            style(pal.text, pal.sub, pal.accent)
            visibility = View.GONE
            setOnClickListener { showBigRoundabout() }
        }
        arrowSlot.addView(roundabout, FrameLayout.LayoutParams(dp(84), dp(84), Gravity.END or Gravity.CENTER_VERTICAL))
        bannerBox.addView(arrowSlot, LinearLayout.LayoutParams(dp(110), dp(84)).apply { marginEnd = dp(6) })
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        bannerDist = NTextView(act).apply { textSize = 28f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD); maxLines = 1 }
        val streetRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bannerRef = NTextView(act).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = Ui.round(Color.parseColor("#1B6E3C"), dp(6).toFloat())
            setPadding(dp(7), dp(1), dp(7), dp(1))
            visibility = View.GONE
        }
        bannerText = NTextView(act).apply {
            textSize = 17f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 14, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        nowOn = NTextView(act).apply { textSize = 14f; setTextColor(pal.sub); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE }
        streetRow.addView(bannerRef, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        streetRow.addView(bannerText, LinearLayout.LayoutParams(0, -2, 1f))
        distRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        distRow.addView(bannerDist, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(distRow)
        col.addView(streetRow)
        col.addView(nowOn)
        bannerBox.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        topBox.addView(bannerBox)
        lanesRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        junctionBox = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)); visibility = View.GONE
            setBackgroundColor(Color.parseColor("#06443A"))
        }
        junctionBox.addView(lanesRow, LinearLayout.LayoutParams(0, -2, 1f))
        junctionView = JunctionView(act).apply { mineColor = pal.accent; otherColor = pal.sub; cellColor = pal.chip }
        junctionBox.addView(junctionView)
        skipPill = NTextView(act).apply {
            textSize = 13f; maxLines = 2; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK)
            background = Ui.round(Color.parseColor("#FFB300"), dp(16).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5)); visibility = View.GONE
            maxWidth = dp(190)
        }
        junctionBox.addView(skipPill, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        thenRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(0x40000000, dp(16).toFloat())
            setPadding(dp(8), dp(2), dp(10), dp(2))
            visibility = View.GONE
        }
        thenRow.addView(NTextView(act).apply { text = "Then"; textSize = 12f; setTextColor(0xCCFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5) })
        thenArrow = ArrowView(act).apply { color = Color.WHITE; weight = 1.4f; outline = true }
        thenRow.addView(thenArrow, LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(5) })
        thenText = NTextView(act).apply { textSize = 13f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) }
        thenRow.addView(thenText)
        distRow.addView(thenRow, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })

        turnsPanel = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(pal.card) }
        fun tab(t: String, reports: Boolean) = NTextView(act).apply {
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
        lanePill = TextView(act).apply {
            textSize = 14f; maxLines = 2; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK); gravity = Gravity.CENTER
            background = Ui.round(Color.parseColor("#FFB300"), dp(16).toFloat())
            setPadding(dp(12), dp(5), dp(12), dp(5)); visibility = View.GONE
        }
        laneChip = TextView(act).apply {
            textSize = 12f; setTypeface(typeface, Typeface.BOLD); setTextColor(pal.text); gravity = Gravity.CENTER
            background = Ui.round(pal.chip, dp(14).toFloat())
            setPadding(dp(10), dp(3), dp(10), dp(3)); visibility = View.GONE
        }
        laneWrap = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        laneWrap.addView(junctionBox, LinearLayout.LayoutParams(-1, -2))
        laneWrap.addView(lanePill, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        laneWrap.addView(laneChip, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(3) })
        add(laneWrap, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply { setMargins(0, dp(120), 0, 0) })
        topBox.addOnLayoutChangeListener { _, _, _, _, bt, _, _, _, _ ->
            if (bt > 0) {
                val jl = laneWrap.layoutParams as FrameLayout.LayoutParams
                val want = (bt * barF).toInt()   // build 75: the lane strip touches the banner, no gap (build 190: visual height)
                if (jl.topMargin != want) { jl.topMargin = want; laneWrap.layoutParams = jl }
                placeBadge()
            }
        }
        laneWrap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeBadge() }

        // ---- trip recorder button (build 68): small round Record button, top left, under the lane row; Settings 21 shows or hides it
        recBtn = NTextView(act).apply {
            text = "●"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#E53935"))
            background = Ui.round(pal.card, dp(22).toFloat(), Color.parseColor("#E53935"), dp(2))
            elevation = dp(6).toFloat()
            visibility = View.GONE
            setOnClickListener { askStartRecording() }
        }
        add(recBtn, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(200), 0, 0) })
        recTag = NTextView(act).apply {
            text = "● REC"; textSize = 13f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
            background = Ui.round(Color.parseColor("#D32F2F"), dp(14).toFloat())
            setPadding(dp(10), dp(4), dp(10), dp(4)); elevation = dp(6).toFloat()
            visibility = View.GONE
            setOnClickListener { askStopRecording() }
        }
        add(recTag, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(206), 0, 0) })

        // ---- street name bubbles
        bubbleLayer = FrameLayout(act).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        add(bubbleLayer, FrameLayout.LayoutParams(-1, -1))
        for (k in 0..1) {
            val b = NTextView(act).apply {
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
        // build 66: the Back button lives in this circle: crosshair while following, ↩ after the map was moved
        backCircle = ReturnArrowView(act).apply {
            fillColor = pal.accent
            visibility = View.GONE
            setOnClickListener { recenter() }
        }
        val circleBox = FrameLayout(act)
        circleBox.addView(target, FrameLayout.LayoutParams(-1, -1))
        circleBox.addView(backCircle, FrameLayout.LayoutParams(-1, -1))
        bottom.addView(circleBox, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginEnd = dp(14) })
        targetView = target
        val tcol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setOnClickListener { recenter() } }
        barTitle = NTextView(act).apply { textSize = 24f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD); maxLines = 1 }
        barSub = NTextView(act).apply { textSize = 17f; setTextColor(pal.text); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        tcol.addView(barTitle)
        tcol.addView(barSub)
        bottom.addView(tcol, LinearLayout.LayoutParams(0, -2, 1f))
        linkSpeed = NTextView(act).apply { textSize = 16f; setTypeface(typeface, Typeface.BOLD); maxLines = 1; visibility = View.GONE }
        bottom.addView(linkSpeed, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
        overviewPill = NTextView(act).apply {
            text = "Overview"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(pal.accent)
            background = Ui.round(pal.chip, dp(28).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setOnClickListener { toggleOverview() }
        }
        bottom.addView(overviewPill)
        add(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        bottom.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> try { placeBadge(); placeStrip(stripExtra) } catch (_: Throwable) {} }

        // ---- right buttons: compass, sound, end
        val rightCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        rightColView = rightCol
        satBadge = SatBadge(act, pal, true)
        robotBtn = circleText("🤖", pal.card).apply { setOnClickListener { if (searchBtn?.visibility == View.GONE) TBuilder(act).setItems(T.arr(arrayOf("🤖  Ask AI", "🔍  Search")), { _, i -> if (i == 0) act.startActivity(android.content.Intent(act, AskActivity::class.java)) else openSearch() }).show() else act.startActivity(android.content.Intent(act, AskActivity::class.java)) } }
        rightCol.addView(robotBtn!!,
            LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        searchBtn = circleText("🔍", pal.card).apply { setOnClickListener { openSearch() } }
        rightCol.addView(searchBtn!!,
            LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        zinBtn = circleText("＋", pal.card).apply { textSize = 26f; setOnClickListener { zoomBy(0.8) } }
        rightCol.addView(zinBtn!!, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(4) })
        zoutBtn = circleText("－", pal.card).apply { textSize = 26f; setOnClickListener { zoomBy(-0.8) } }
        rightCol.addView(zoutBtn!!, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        compassView = CompassView(act).apply {
            bgColor = pal.card; ink = pal.text; accent = pal.accent
            northUp = this@NavSession.northUp
            elevation = dp(4).toFloat()
            setOnClickListener { toggleNorth() }
        }
        rightCol.addView(compassView, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        muteBtn = circleText(soundIcon(), pal.card).apply { setOnClickListener { chooseSound() } }
        rightCol.addView(muteBtn, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        endBtn = circleText("✕", Color.parseColor("#C62828"), Color.WHITE).apply {
            setOnClickListener { confirmEnd() }
        }
        rightCol.addView(endBtn!!, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        itemsBtn = circleText("🗂", pal.card).apply { setOnClickListener { MapItemsPanel.show(act) } }
        rightCol.addView(itemsBtn!!, 4, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        if (Prefs.satButton(act)) {
            satMapBtn = circleText(if (BaseMaps.isSat(Prefs.baseMap(act))) "🗺" else "🛰", pal.card).apply {
                setOnClickListener {
                    val m = act as? MainActivity
                    if (m == null) return@setOnClickListener
                    val nowSat = m.toggleSatellite()
                    text = if (nowSat) "🗺" else "🛰"
                }
            }
            rightCol.addView(satMapBtn!!, 5, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        }
        menuBtn = circleText("☰", pal.card).apply {
            textSize = 24f
            setOnClickListener { act.startActivity(android.content.Intent(act, SettingsSheetActivity::class.java)) }
        }
        rightCol.addView(menuBtn!!, LinearLayout.LayoutParams(dp(50), dp(50)))
        // Build 156: Share route, one place above the red End button; never hidden
        shareBtn = circleText("📤", pal.card).apply { setOnClickListener { shareRoute() } }
        rightCol.addView(shareBtn!!, rightCol.childCount - 2, LinearLayout.LayoutParams(dp(50), dp(50)).apply { bottomMargin = dp(10) })
        val lift = if (sim) 176 else 116
        liftPx = dp(lift)
        backBtn = NTextView(act).apply {
            text = "↩ Back"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = Ui.round(pal.accent, dp(30).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
            elevation = dp(10).toFloat()
            visibility = View.GONE
            setOnClickListener { recenter() }
        }
        add(backBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4), 0, 0, dp(lift + 76)) })
        add(rightCol, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(12), dp(lift)) })
        rightCol.elevation = dp(30).toFloat()      // build 152: the menu button in this column is always on top
        // Build 190: second column (landscape or many buttons); empty and hidden otherwise
        rightCol2 = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; elevation = dp(30).toFloat() }
        add(rightCol2, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob -> if (r - l != orr - ol || b - t != ob - ot) try { placeBadge() } catch (_: Throwable) {} }

        // ---- speed limit sign and current speed
        signView = NTextView(act).apply {
            textSize = 19f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            visibility = View.GONE
        }
        add(signView, FrameLayout.LayoutParams(dp(53), dp(53), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(90), 0, 0, dp(lift)) })
        speedChip = NTextView(act).apply {
            textSize = 22f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            background = Ui.round(pal.card, dp(33).toFloat())
            elevation = dp(4).toFloat()
        }
        add(speedChip, FrameLayout.LayoutParams(dp(66), dp(66), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(16), 0, 0, dp(lift)) })
        // Build 189: the scale bar, bottom-left under the speed chip
        scaleView = ScaleView(act).apply { elevation = dp(5).toFloat() }
        add(scaleView, FrameLayout.LayoutParams(-2, dp(26), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, 0, dp(lift)) })

        camChip = NTextView(act).apply {
            textSize = 17f
            setTextColor(Color.BLACK)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(12), dp(4), dp(12), dp(4))
            elevation = dp(9).toFloat()
            visibility = View.GONE
        }
        add(camChip, FrameLayout.LayoutParams(-1, dp(36), Gravity.BOTTOM).apply { setMargins(0, 0, 0, dp(90)) })

        offerBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.card, dp(18).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(18), dp(14), dp(18), dp(14))
            visibility = View.GONE
        }
        offerText = NTextView(act).apply { textSize = 18f; setTextColor(pal.text) }
        val btns = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        keepBtn = NTextView(act).apply {
            text = "Keep"; textSize = 18f; setTextColor(pal.sub); setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { hideOffer() }
        }
        btns.addView(keepBtn)
        goBtn = NTextView(act).apply {
            text = "Switch"; textSize = 18f; setTextColor(Color.BLACK)
            background = Ui.round(pal.accent, dp(20).toFloat()); setPadding(dp(22), dp(10), dp(22), dp(10))
            setOnClickListener { switchToOffer() }
        }
        btns.addView(goBtn)
        offerBox.addView(offerText)
        offerBox.addView(btns)
        add(offerBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(lift + 70)) })

        // build 100: narrow card at the left edge for "Faster route" and early warning, with Where, Keep and Switch
        val jamBlue = Color.parseColor("#0A84FF")
        jamBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.round(pal.card, dp(16).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(5), dp(10), dp(5), dp(8))
            visibility = View.GONE
        }
        jamTitle = NTextView(act).apply { textSize = 13f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER }
        val jamSavesWord = NTextView(act).apply { text = "saves"; textSize = 11f; setTextColor(pal.sub); gravity = Gravity.CENTER }
        jamSaves = NTextView(act).apply { textSize = 18f; setTextColor(jamBlue); setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER }
        jamLine1 = NTextView(act).apply { textSize = 10.5f; setTextColor(Color.parseColor("#E5484D")); gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) }
        jamLine2 = NTextView(act).apply { textSize = 10.5f; setTextColor(Color.parseColor("#E5484D")); gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(4)) }
        fun jamBtn(label: String, fill: Boolean, onTap: () -> Unit): TextView = NTextView(act).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER; maxLines = 1
            setTextColor(if (fill) Color.WHITE else if (label == "Where") jamBlue else pal.sub)
            background = Ui.round(if (fill) jamBlue else pal.chip, dp(18).toFloat())
            setOnClickListener { onTap() }
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(36)).apply { topMargin = dp(5) }
        }
        jamWhere = jamBtn("Where", false) { toggleWhere() }
        jamBox.addView(jamTitle); jamBox.addView(jamSavesWord); jamBox.addView(jamSaves)
        jamBox.addView(jamLine1); jamBox.addView(jamLine2)
        jamBox.addView(jamWhere)
        jamBox.addView(jamBtn("Keep", false) { hideOffer() })
        jamBox.addView(jamBtn("Switch", true) { switchToOffer() })
        add(jamBox, FrameLayout.LayoutParams(dp(74), -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { setMargins(dp(6), 0, 0, dp(30)) })

        aiBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.card, dp(18).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(18), dp(14), dp(18), dp(14))
            visibility = View.GONE
        }
        aiText = NTextView(act).apply { textSize = 17f; setTextColor(pal.text) }
        val aiBtns = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        aiBtns.addView(NTextView(act).apply {
            text = "Keep"; textSize = 18f; setTextColor(pal.sub); setPadding(dp(18), dp(10), dp(18), dp(10))
            setOnClickListener { aiBox.visibility = View.GONE; aiHideAt = 0L }
        })
        aiBtns.addView(NTextView(act).apply {
            text = "Ask AI"; textSize = 18f; setTextColor(Color.BLACK)
            background = Ui.round(pal.accent, dp(20).toFloat()); setPadding(dp(22), dp(10), dp(22), dp(10))
            setOnClickListener { confirmAskAi() }
        })
        aiBox.addView(aiText); aiBox.addView(aiBtns)
        add(aiBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(lift + 70)) })

        if (sim) buildSimBar()
    }

    private fun buildSimBar() {
        // build 70: the simulation controls are a vertical bar on the left edge, centred in the free area
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.round(pal.card, dp(18).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        val w = dp(54)
        bar.addView(NTextView(act).apply {
            text = "SIMU-\nLATION"; textSize = 9f; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = Ui.round(Color.parseColor("#FFB300"), dp(9).toFloat())
            setPadding(dp(2), dp(5), dp(2), dp(5))
        }, LinearLayout.LayoutParams(w, -2).apply { bottomMargin = dp(4) })
        bar.addView(NTextView(act).apply {
            text = "⏮"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener { rewind(false) }
            setOnLongClickListener { rewind(true); true }
        }, LinearLayout.LayoutParams(w, dp(38)))
        val play = NTextView(act).apply {
            text = "⏸"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener {
                simPaused = !simPaused
                text = if (simPaused) "▶" else "⏸"
            }
        }
        simPlay = play
        bar.addView(play, LinearLayout.LayoutParams(w, dp(38)))
        for (k in listOf(1, 2, 5, 10)) {
            val tv = NTextView(act).apply {
                text = "×$k"; textSize = 15f; gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { setSimMult(k) }
            }
            paintChip(tv, k == simMult)
            simChips.add(k to tv)
            bar.addView(tv, LinearLayout.LayoutParams(w, dp(36)).apply { topMargin = dp(3) })
        }
        bar.addView(NTextView(act).apply {
            text = "🧪"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener { simPanel?.let { it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE } }
        }, LinearLayout.LayoutParams(w, dp(38)).apply { topMargin = dp(3) })
        bar.addView(NTextView(act).apply {
            text = "⏭"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(pal.text)
            setOnClickListener { engine.advance(max(0.0, engine.remainingInStep() - 150.0)); simSyncAfterSeek(); spoken.clear(); refresh() }
        }, LinearLayout.LayoutParams(w, dp(38)))
        simBar = bar
        add(bar, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { setMargins(dp(4), 0, 0, dp(40)) })
        buildSimPanel()
    }

    /** Test controls of the simulation (🧪 button): speed, GPS, route and jam tests, and the voice switch. */
    private fun buildSimPanel() {
        val panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round((pal.card and 0x00FFFFFF) or (0xF0 shl 24), dp(18).toFloat())
            elevation = dp(8).toFloat()
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
        }
        val speedChips = ArrayList<Pair<Int, TextView>>()
        // build 76: header with a round X that closes the panel
        panel.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(NTextView(act).apply { text = "TEST"; textSize = 11f; setTextColor(pal.sub); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(NTextView(act).apply {
                text = "\u2715"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD)
                background = Ui.round(pal.chip, dp(16).toFloat())
                setOnClickListener { panel.visibility = View.GONE }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
        }, LinearLayout.LayoutParams(-1, -2))
        fun row(title: String, build: (LinearLayout) -> Unit) {
            panel.addView(NTextView(act).apply { text = title; textSize = 11f; setTextColor(pal.sub); setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
            val line = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            build(line)
            val sc = android.widget.HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(line) }
            panel.addView(sc, LinearLayout.LayoutParams(-1, -2))
        }
        fun chip(line: LinearLayout, label: String, onClick: (TextView) -> Unit): TextView {
            val tv = NTextView(act).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER; setTextColor(pal.text)
                setTypeface(typeface, Typeface.BOLD)
                background = Ui.round(pal.chip, dp(14).toFloat())
                setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            tv.setOnClickListener { onClick(tv) }
            line.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(5); topMargin = dp(2); bottomMargin = dp(2) })
            return tv
        }
        fun paint(tv: TextView, on: Boolean) {
            tv.setTextColor(if (on) Color.BLACK else pal.text)
            tv.background = Ui.round(if (on) pal.accent else pal.chip, dp(14).toFloat())
        }
        row("SPEED") { l ->
            for ((mode, label) in listOf(0 to "Limit", 10 to "+10 km/h", 20 to "+20 km/h", 30 to "+30 km/h", -1 to "Stop")) {
                val tv = chip(l, label) { _ ->
                    simSpeedMode = mode
                    speedChips.forEach { (m, t) -> paint(t, m == mode) }
                    if (mode > 0) simSpeedModeUsed = true
                    simInject("speed", "Speed set to ${if (mode == 0) "the limit" else if (mode < 0) "stop" else "+$mode km/h over the limit"}")
                }
                speedChips.add(mode to tv)
                paint(tv, mode == 0)
            }
        }
        row("GPS") { l ->
            for ((secs, label) in listOf(5 to "Cut 5 s", 15 to "Cut 15 s", 60 to "Cut 60 s", 120 to "Tunnel 2 min")) {
                chip(l, label) { _ ->
                    gpsCutUntil = SystemClock.elapsedRealtime() + secs * 1000L
                    simInject("gpscut", "GPS cut for $secs s")
                }
            }
            chip(l, "Noise") { tv ->
                simNoise = !simNoise; paint(tv, simNoise)
                simInject("noise", "GPS noise ${if (simNoise) "on" else "off"}")
            }
            chip(l, "Jump 40 m") { _ -> simJumpM = 40.0; simInject("jump", "A 40 m GPS jump") }
            chip(l, "Jump 150 m") { _ -> simJumpM = 150.0; simInject("jump", "A 150 m GPS jump") }
        }
        row("NETWORK (test)") { l ->
            fun poke() { try { (act as? MainActivity)?.pokeNet() } catch (_: Throwable) {} }
            val ni = chip(l, "No internet") { tv ->
                SimNet.noInternet = !SimNet.noInternet; paint(tv, SimNet.noInternet)
                simInject("noint", "Internet ${if (SimNet.noInternet) "cut (simulated)" else "back"}"); poke()
            }
            val nw = chip(l, "No Wi-Fi") { tv ->
                SimNet.noWifi = !SimNet.noWifi; paint(tv, SimNet.noWifi)
                simInject("nowifi", "Wi-Fi ${if (SimNet.noWifi) "off (simulated): mobile data only" else "back"}"); poke()
            }
            val ng = chip(l, "No GPS") { tv ->
                SimNet.noGps = !SimNet.noGps; paint(tv, SimNet.noGps)
                simInject("nogps", "GPS ${if (SimNet.noGps) "off (simulated)" else "back"}")
            }
            paint(ni, SimNet.noInternet); paint(nw, SimNet.noWifi); paint(ng, SimNet.noGps)
        }
        row("ROUTE AND TRAFFIC") { l ->
            chip(l, "Wrong turn") { _ ->
                if (!simOff) {
                    vFree = engine.pointAt(vAlong)
                    vHead = (engine.fixAtAlong(vAlong).bearing + 90.0) % 360.0
                    simOff = true; simRejoin = false
                    simInject("wrong", "Wrong turn: the car leaves the route")
                }
            }
            chip(l, "Rejoin") { _ ->
                if (simOff) { simRejoin = true; simInject("rejoin", "The car heads back to the route") }
            }
            chip(l, "Jam ahead") { _ ->
                simJamAlong = engine.along + 1200.0
                lastEarly = 0L
                try {
                    val cg = engine.route.congestion as? MutableList<String>
                    if (cg != null && cg.isNotEmpty()) {
                        for (i in cg.indices) { val a = engine.alongOfIndex(i); if (a in (simJamAlong)..(simJamAlong + 600.0)) cg[i] = "severe" }
                        drawRoute()
                    }
                } catch (_: Throwable) {}
                simInject("jam", "Stopped traffic 1.2 km ahead")
            }
            chip(l, if (simSkipVoice) "Voice: skipped" else "Voice: on") { tv ->
                simSkipVoice = !simSkipVoice
                tv.text = if (simSkipVoice) "Voice: skipped" else "Voice: on"
                if (simSkipVoice) voice.silence()
                simInject("voice", "Voice ${if (simSkipVoice) "skipped" else "on"}")
            }
        }
        simPanel = panel
        add(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(8), 0, dp(8), dp(112) + dp(64)) })
    }

    /** At the end of a simulation: what each feature did, pass or fail, from what the simulation counted. */
    /** Build 66: a short end-of-trip card for real drives: totals, supervisor corrections, and "Review this trip". */
    private fun showTripEnd(arrived: Boolean) {
        val id = lastSavedTripId
        if (id == 0L) return
        val t = Trips.list(act).firstOrNull { it.id == id } ?: return
        val autoSaved = !sim && try { TripShare.autoSave(act, route0, fromName, destName, dest) } catch (_: Throwable) { false }
        val text = (if (autoSaved) "✓ " + T.t("Route saved automatically in Saved routes") + "\n" else "") + Trips.km(t.distanceM) + " · " + Units.hm(t.durationS) + "\n" +
            T.t("Average") + " " + String.format(Locale.US, "%.0f", t.avgKmh) + " km/h · " + T.t("top") + " " + String.format(Locale.US, "%.0f", t.maxKmh) + " km/h\n" +
            T.t("Supervisor corrections") + ": " + Supervisor.summary()
        try {
            TBuilder(act).setTitle(if (arrived) "Trip finished" else "Trip ended")
                .setMessage(text)
                .apply {
                    if (!sim && !autoSaved && SavedRoutes.hasMine(act, route0, dest).not()) {
                        val box = android.widget.LinearLayout(act).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(Ui.dp(act, 20), Ui.dp(act, 4), Ui.dp(act, 20), Ui.dp(act, 4)) }
                        box.addView(NTextView(act).apply {
                            this.text = "🔖 " + T.t("Save the route you started") + "?"
                            textSize = 15f; setTextColor(Theme.pal(act).accent); setPadding(0, Ui.dp(act, 10), 0, Ui.dp(act, 10))
                            setOnClickListener { SavedRoutes.askSave(act, route0, fromName, destName, dest) { visibility = android.view.View.GONE } }
                        })
                        setView(box)
                    }
                }
                .setNegativeButton("Close", null)
                .setPositiveButton("Review this trip") { _, _ -> (act as? androidx.appcompat.app.AppCompatActivity)?.let { TripReview.start(it, t) } }
                .apply { if (Recorder.active || Recorder.preparing || Recorder.lastName != null) setNeutralButton("Share the record") { _, _ ->
                    val n = Recorder.lastName
                    if (n != null) Recorder.share(act, n) else T.toast(act, "The record is still being prepared. Share it later from Trips & reports.", Toast.LENGTH_LONG).show()
                } }
                .show()
        } catch (_: Throwable) {}
    }

    private fun showSimReport(arrived: Boolean) {
        val c = simCounts
        val inj = simInjected
        val lines = ArrayList<String>()
        fun add(ok: Boolean?, text: String) { lines.add((when (ok) { true -> "PASS"; false -> "FAIL"; null -> "INFO" }) + "  " + text) }
        add(arrived, "Trip: ${Units.distance(engine.totalM)} route, ${if (arrived) "arrived" else "ended before the end"}")
        add(null, "Fake GPS fixes went through the real position path (jump filter, loss record, snapping, smoothing)")
        val over = inj["speed"] ?: 0
        if (simSpeedModeUsed) add(overspeedEvents > 0, "Over-speed alert: $overspeedEvents alert(s) while driving over the limit")
        val cuts = inj["gpscut"] ?: 0
        if (cuts > 0) add((c["nogps"] ?: 0) > 0, "No-GPS banner: shown ${c["nogps"] ?: 0} time(s) for $cuts cut(s) (it appears after 5 s)")
        val jumps = inj["jump"] ?: 0
        if (jumps > 0) add(null, "GPS jumps sent: $jumps; ignored by the filter: ${LocationHub.jumpsIgnored - simJumpsAtStart} (a 40 m jump is within tolerance, a 150 m jump should be ignored)")
        val wrong = inj["wrong"] ?: 0
        if (wrong > 0) add(rerouteCount >= wrong, "Off-route: $wrong wrong turn(s), $rerouteCount reroute(s)")
        if ((inj["jam"] ?: 0) > 0) add((c["early"] ?: 0) > 0, "Jam ahead: early warning card or voice shown ${c["early"] ?: 0} time(s)")
        add(null, "Cameras warned about: ${camAlerted.size}")
        add(if (simSkipVoice && (c["voice"] ?: 0) == 0) null else (c["voice"] ?: 0) > 0, "Voice: ${c["voice"] ?: 0} announcement(s) spoken${if (simSkipVoice) " (skipped at the end)" else ""}")
        add(null, "Ask AI / Health cards shown: ${c["aicard"] ?: 0}; offline route-area check ran: ${c["offline"] ?: 0}")
        add(null, "Test steps used: " + (if (inj.isEmpty()) "none" else inj.entries.joinToString { "${it.key} x${it.value}" }))
        add(null, "Supervisor corrections: " + Supervisor.summary())
        val text = lines.joinToString("\n")
        NovaLog.info("SIM", "REPORT:\n$text")
        try {
            TBuilder(act).setTitle("Simulation report").setMessage(text)
                .setNegativeButton("Close", null)
                .setPositiveButton("Share") { _, _ ->
                    try {
                        val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, "Nova Navigation simulation report\n" + text)
                        act.startActivity(android.content.Intent.createChooser(i, "Share"))
                    } catch (_: Throwable) {}
                }.show()
        } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ buttons

    private fun confirmEnd() {
        TBuilder(act)
            .setTitle(if (sim) "End the simulation?" else "End navigation?")
            .setNegativeButton("No, continue", null)
            .setPositiveButton("Yes, end") { _, _ -> end(false) }
            .show()
    }

    private fun toggleNorth() {
        northUp = !northUp
        Prefs.setNorthUp(act, northUp)
        compassView.northUp = northUp
        T.toast(act, if (northUp) "North up" else "Heading up", Toast.LENGTH_SHORT).show()
        applyCamera()
    }

    private fun recenter() {
        zoomHold = false
        follow = true
        overviewMode = false
        userZoom = null
        overviewPill.text = "Overview"
        updateBar()
        updateBackButton()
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
            userZoom = null
            applyCamera()
        }
        updateBar()
        updateBackButton()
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

    /** Tunnel mode (build 65): GPS quiet while driving on the route: keep the car on the route, never say "off route", dim the screen. */
    /** Build 84: the Then pill sits at the right end of the lane strip when the strip is shown, else in the banner as before. */
    private fun placeThen() {
        val want: android.view.ViewGroup = if (junctionBox.visibility == View.VISIBLE) junctionBox else distRow
        if (thenRow.parent === want) return
        (thenRow.parent as? android.view.ViewGroup)?.removeView(thenRow)
        want.addView(thenRow, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
    }

    private fun updateTunnel(age: Long) {
        if (ended || !Prefs.tunnelMode(act) || !Brain.on(act, "tunnel_speed")) return
        val now = SystemClock.elapsedRealtime()
        if (!tunnel) {
            if (lastFixAt != 0L && arrivedAt == 0L && offM <= offLimit) {
                val idx = engine.stepIndex()
                val sp = tun.at(engine.along, 30.0)
                val known = sp != null || engine.route.steps.getOrNull(idx)?.tunnel == true
                // build 91: a sudden fall of the light (Settings 10.8) counts as support, never alone: GPS must be silent too
                val lightEv = Prefs.fuseLight(act) && SensorFusion.lightDropRecent(12_000L)
                val silent = age > (if (sp != null || lightEv) 800L else if (known) 1500L else 3000L)
                val startKmh = Brain.num(act, "tunnel_speed")
                val moving = speed * 3.6 > (if (known || lightEv) max(8.0, startKmh / 2.0) else startKmh)
                if (silent && moving) {
                    tunnel = true
                    tunnelStart = now
                    SensorAssist.beginDeadReckon(speed)
                    tunnelMotion = SensorAssist.drOk
                    tunnelFrom = engine.along
                    tunnelCap = if (sp != null) sp.to + 80.0 else if (known) engine.stepEndAlong(idx) + 120.0 else null
                    gapDeviated = false
                    setDark(true)
                    Recorder.event(act, "tunnel", "tunnel mode on")
                    if (lightEv) NovaLog.info("LIGHT", "The light drop supported tunnel mode (${"%.0f".format(Locale.US, SensorFusion.lux)} lx now)")
                    NovaLog.info("TUNNEL", "Tunnel mode on: no GPS for ${age / 1000} s at ${"%.0f".format(Locale.US, speed * 3.6)} km/h, ${if (sp != null) "the route says tunnel (${tun.source}), entrance reached" else if (known) "the route says tunnel" else "no tunnel data on the route"}; keeping the car on the route")
                }
            }
        } else if (age > tunnelMaxMs()) {
            NovaLog.warn("TUNNEL", "No GPS for ${tunnelMaxMs() / 60_000L} minutes: tunnel mode off")
            SensorAssist.endDeadReckon()
            tunnel = false
            tunnelCap = null
            tunnelEndedAt = now
        }
        if (tunnelDark && !tunnel && tunnelEndedAt != 0L && now - tunnelEndedAt > (if (Prefs.fuseLight(act) && SensorFusion.lightRiseRecent(8000L)) 1500L else 5000L)) setDark(false)
    }

    private fun tunnelMaxMs(): Long = (Brain.num(act, "tunnel_max") * 60_000.0).toLong()

    /** Dark screen: a veil over the map and a dark look for the controls; the car icon stays as it is. */
    private fun setDark(on: Boolean) {
        if (tunnelDark == on) return
        tunnelDark = on
        try {
            if (on) {
                if (scrim == null) {
                    val v = View(act)
                    v.setBackgroundColor(Color.BLACK)
                    v.alpha = 0f
                    root.addView(v, (root.indexOfChild(mv) + 1).coerceAtLeast(0), FrameLayout.LayoutParams(-1, -1))
                    scrim = v
                }
                scrim?.animate()?.alpha(if (pal.night) 0.3f else 0.55f)?.setDuration(500)?.start()
            } else {
                scrim?.animate()?.alpha(0f)?.setDuration(700)?.start()
            }
            if (!pal.night) views.forEach { v -> if (v !== markerView) darken(v, on) }
        } catch (e: Throwable) {
            NovaLog.warn("TUNNEL", "Dark screen failed: ${e.message}")
        }
        NovaLog.info("TUNNEL", "Dark screen ${if (on) "on" else "off"}")
    }

    private fun darken(v: View, on: Boolean) {
        if (on) v.setLayerType(View.LAYER_TYPE_HARDWARE, darkPaint) else v.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    private fun updateGpsBanner() {
        if (!::gpsBanner.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        val noGps = now - max(lastFixAt, startedAt) > 5000
        if (noGps) {
            val secs = (now - max(lastFixAt, startedAt)) / 1000
            gpsBanner.text = T.t(if (tunnel) "Tunnel: position estimated" else if (gapDeviated) "Position estimated: you may have left the route" else "Position estimated, no GPS") + " · $secs s"
        }
        if (noGps && gpsBanner.visibility != View.VISIBLE) simCount("nogps")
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
        updateSpeedChip()
    }

    private var speedEdge = 0
    private var speedChipKey = ""

    /** The speed sign: number, km/h and a small line with the accuracy and source; the edge turns green, orange or red. */
    private fun updateSpeedChip() {
        if (!::speedChip.isInitialized) return
        try {
            val st = LocationHub.speedState()
            val kmh = LocationHub.speedMs * 3.6
            val accK = if (LocationHub.speedAcc >= 0f) LocationHub.speedAcc * 3.6 else -1.0
            val src = LocationHub.speedSrc
            val num: String
            val sub: String
            val edge: Int
            if (st == 0) {
                num = "–"; sub = "–"; edge = Color.parseColor("#D9453D")
            } else {
                num = String.format(Locale.US, "%.0f", kmh)
                if (st == 1) { sub = "est."; edge = Color.parseColor("#F29900") }
                else {
                    sub = (if (accK >= 0) String.format(Locale.US, "±%.0f · ", max(1.0, accK)) else "") + src
                    edge = when {
                        accK > 12.0 -> Color.parseColor("#D9453D")
                        src == "Move" || accK > 6.0 -> Color.parseColor("#F29900")
                        else -> Color.parseColor("#2E9E5B")
                    }
                }
            }
            val key = "$num|$sub|$edge"
            if (key == speedChipKey) return
            speedChipKey = key
            val sb = android.text.SpannableStringBuilder()
            sb.append(num)
            sb.append("\nkm/h")
            sb.setSpan(android.text.style.RelativeSizeSpan(0.55f), num.length + 1, sb.length, 0)
            val from = sb.length
            sb.append("\n").append(sub)
            sb.setSpan(android.text.style.RelativeSizeSpan(0.45f), from, sb.length, 0)
            sb.setSpan(android.text.style.ForegroundColorSpan(edge), from, sb.length, 0)
            speedChip.textSize = 22f
            speedChip.text = sb
            if (edge != speedEdge) {
                speedEdge = edge
                speedChip.background = Ui.round(pal.card, dp(33).toFloat(), edge, dp(3))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SPEED", "Speed sign failed: ${e.message}")
        }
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
                r.addView(NTextView(act).apply { text = icon; textSize = 30f }, LinearLayout.LayoutParams(dp(64), -2))
                val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
                c.addView(NTextView(act).apply { text = Units.distanceShort(d); textSize = 26f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
                c.addView(NTextView(act).apply { text = label; textSize = 20f; setTextColor(pal.accent); setTypeface(typeface, Typeface.BOLD) })
                r.addView(c)
                turnsList.addView(r)
            }
        }
    }

    private fun noteRow(t: String) = NTextView(act).apply {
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
        r.addView(ArrowView(act).apply { color = pal.text; weight = 1.4f; outline = true; set(type, mod) }, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(18) })
        val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        c.addView(NTextView(act).apply { text = Units.distanceShort(dist); textSize = 28f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
        val nr = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (ref.isNotEmpty()) nr.addView(NTextView(act).apply {
            text = ref
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#FF9F1A"))
            background = Ui.round(Color.parseColor("#1F4FA3"), dp(8).toFloat())
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        nr.addView(NTextView(act).apply {
            text = name; textSize = 22f; setTextColor(pal.accent); setTypeface(typeface, Typeface.BOLD)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        c.addView(nr)
        r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        return r
    }

    // ------------------------------------------------------------------ refresh

    private fun autoZoom(): Double {
        val kmh = speed * 3.6
        var z = when {
            kmh > 100 -> 15.6
            kmh > 70 -> 16.2
            kmh > 40 -> 16.8
            else -> 17.5
        }
        // closer when a turn is near
        val steps = engine.route.steps
        val nxt = steps.getOrNull(engine.stepIndex() + 1)
        if (nxt != null && nxt.type != "arrive" && engine.remainingInStep() < 250.0) z += 0.7
        return z
    }

    /** Direction of the road a little ahead, smoothed, so the map turns gently with the road. */
    private fun lookBearing(fix: NavEngine.Fix): Double {
        val ahead = engine.pointAt(viewAlong() + 35.0)
        val raw = if (engine.remainingRoute() > 40.0) NavEngine.bearing(fix.snapped, ahead) else fix.bearing
        if (camBearing.isNaN()) { camBearing = raw; return raw }
        var d = ((raw - camBearing + 540.0) % 360.0) - 180.0
        val nowL = SystemClock.elapsedRealtime()
        val kb = if (smoothActive()) 1.0 - Math.exp(-(if (lastLookAt == 0L) 0.5 else ((nowL - lastLookAt) / 1000.0).coerceIn(0.0, 1.0)) / 0.8) else 0.35
        lastLookAt = nowL
        camBearing = (camBearing + d * kb + 360.0) % 360.0
        return camBearing
    }

    private fun applyCamera() {
        if (!follow || overviewMode || ended) return
        val fix = viewFix()
        val centre = if (offM > offLimit && rawPos != null) rawPos!! else fix.snapped
        val bearing = if (northUp) 0.0 else if (offM > offLimit && rawBearing != null) rawBearing!! else lookBearing(fix)
        try {
            // A pinch changes only the scale: the map stays locked to the driving direction.
            val now = mv.mapboxMap.cameraState.zoom
            if (lastAppliedZoom > 0 && abs(now - lastAppliedZoom) > 0.04) {
                userZoom = now
                zoomHold = false
                lastTouchAt = SystemClock.elapsedRealtime()
                updateBackButton()
            }
            val target = userZoom ?: (autoZoom() - (if (pipMode) 1.0 else 0.0))
            val nowMs = SystemClock.elapsedRealtime()
            val dtc = if (lastCamAt == 0L) 0.5 else ((nowMs - lastCamAt) / 1000.0).coerceIn(0.0, 1.0)
            lastCamAt = nowMs
            val kz = if (smoothActive()) 1.0 - Math.exp(-dtc / 1.5) else 0.25
            curZoom = if (curZoom < 0 || userZoom != null) target else curZoom + (target - curZoom) * kz
            lastAppliedZoom = curZoom
            mv.mapboxMap.setCamera(
                CameraOptions.Builder()
                    .center(centre)
                    .zoom(curZoom)
                    .bearing(bearing)
                    .pitch(if (northUp) 0.0 else 50.0)
                    .padding(EdgeInsets(mv.height * (if (pipMode) 0.60 else if (northUp) 0.28 else 0.42), 0.0, 0.0, 0.0))
                    .build()
            )
            camBearingApplied = bearing
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Camera update failed: ${e.message}")
        }
        compassView.bearing = bearing.toFloat()
    }

    private var camBearingApplied = 0.0

    private fun zoomBy(delta: Double) {
        val base = userZoom ?: (if (curZoom > 0) curZoom else autoZoom())
        userZoom = (base + delta).coerceIn(10.0, 19.5)
        zoomHold = true      // + and - never bring the map back by themselves: only the Back button does
        lastTouchAt = SystemClock.elapsedRealtime()
        updateBackButton()
        if (follow && !overviewMode) applyCamera()
        else try {
            val st = mv.mapboxMap.cameraState
            mv.mapboxMap.setCamera(CameraOptions.Builder().zoom((st.zoom + delta).coerceIn(2.0, 20.0)).build())
        } catch (_: Throwable) {}
    }

    private fun updateBackButton() {
        if (!::backBtn.isInitialized) return
        backBtn.visibility = View.GONE   // build 66: the floating Back button is gone; the bottom-bar circle does its job
        if (::backCircle.isInitialized) {
            val back = !follow || overviewMode || userZoom != null
            backCircle.visibility = if (back) View.VISIBLE else View.GONE
            targetView.visibility = if (back) View.INVISIBLE else View.VISIBLE
        }
    }

    /** The vehicle icon is a view placed on the map; it is turned relative to the map direction. */
    private fun updateMarker() {
        if (!::markerView.isInitialized) return
        val p = markerPoint ?: return
        try {
            val sc = mv.mapboxMap.pixelForCoordinate(p)
            val camB = if (follow && !overviewMode) camBearingApplied else mv.mapboxMap.cameraState.bearing
            val ms = if (markerCur > 0) markerCur else markerSize
            markerView.translationX = (sc.x - ms / 2.0).toFloat()
            markerView.translationY = (sc.y - ms / 2.0).toFloat()
            markerView.rotation = (markerBearing - camB).toFloat()
            markerView.visibility = View.VISIBLE
        } catch (_: Throwable) {
            markerView.visibility = View.INVISIBLE
        }
    }

    // ------------------------------------------------------------------ search, change destination, trips

    private fun swapEngine(e: NavEngine) {
        drivenBase += engine.along
        engine = e
        sideCache.clear(); bendCache.clear(); ringKey = ""; arrowLogged = ""; supp = emptyList(); suppFrom = 0.0; suppTo = 0.0; rowLogged = ""
        camBearing = Double.NaN
        dispAlong = Double.NaN
        if (sim) { simOff = false; vFree = null; simEng = e; vAlong = e.along }
    }

    private fun openSearch() {
        if (searchView != null) return
        val near = engine.currentFix().snapped
        searchView = PlacePicker.show(act, root, pal, "Search", false, near, { p ->
            if (p != null) changeDestination(p)
        }, { searchView = null }, { startMapPick() })
        lastTouchAt = SystemClock.elapsedRealtime()
    }

    /** Choose the new destination on the map while driving: the driving controls hide, following pauses. */
    private fun startMapPick() {
        if (mapPicker != null || ended) return
        val saved = views.map { it to it.visibility }
        views.forEach { it.visibility = View.GONE }
        follow = false
        val pk = MapPicker(act, root, mv, pal)
        mapPicker = pk
        fun restore() {
            mapPicker = null
            if (ended) return
            saved.forEach { (v, vis) -> v.visibility = vis }
            recenter()
        }
        pk.show("Choose destination", "Go here", null, { p -> restore(); changeDestination(p) }, { restore() })
    }

    private fun closeSearch() {
        mapPicker?.close(); mapPicker = null
        searchView?.let { (it.parent as? FrameLayout)?.removeView(it) }
        searchView = null
    }

    /** From a map item while driving: ask before the trip in progress is replaced (Cancel is the default). */
    fun poiGo(p: Routing.Place) {
        TBuilder(act).setTitle("Replace the trip?")
            .setMessage("Go to ${p.name} instead of the current destination?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Yes, go there") { _, _ -> changeDestination(p) }
            .show()
    }

    /** A place found while driving replaces the destination and the route is calculated again. */
    private fun changeDestination(p: Routing.Place) {
        Providers.activeVia = emptyList()
        val from = if (rawPos != null) rawPos!! else engine.currentFix().snapped
        T.toast(act, "Calculating the route…", Toast.LENGTH_SHORT).show()
        thread {
            val (list, fail) = Providers.routes(act, from, p.point, lang)
            act.runOnUiThread {
                Providers.takeNote()?.let { T.toast(act, it, Toast.LENGTH_LONG).show() }
                if (ended) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    T.toast(act, fail?.message ?: "No route found.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                swapEngine(NavEngine(list[0]))
                dest = p.point
                destName = p.name
                resumeSavedAt = 0L
                spoken.clear()
                camAlerted.clear()
                offCount = 0
                offM = 0.0
                arrivedAt = 0L
                rerouteCount++
                NovaLog.info("NAV", "Destination changed while driving")
                drawRoute()
                loadCams()
                recenter()
                say(VoiceGuide.phrase(lang, "rerouted"), 2)
                refresh()
            }
        }
    }

    private var lastSavedTripId = 0L

    private fun saveTrip(arrived: Boolean) {
        try {
            if (!Prefs.recordTrips(act)) return
            val driven = drivenBase + engine.along
            if (driven < 50.0) return
            val avg = if (activeS > 5) driven / activeS * 3.6 else 0.0
            val id = System.currentTimeMillis()
            val fx = if (Supervisor.total() > 0) Supervisor.summary() else ""
            Trips.add(act, Trips.Trip(
                id, sim, fromName, destName, tripStart, activeS, driven, maxKmh, avg,
                overspeedEvents, camAlerted.size, rerouteCount, arrived, engine.route.durationS, engine.totalM, fx
            ))
            TripReview.saveLog(act, id, tripStart)
            lastSavedTripId = id
        } catch (e: Throwable) {
            NovaLog.error("TRIPS", "Could not save the trip", e)
        }
    }

    private val osmAsked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Build 66: the real roads of this roundabout from OpenStreetMap (fetched once in the background; null until it arrives or if none). */
    private fun osmFor(entryIdx: Int): RoundOsm.Result? = try {
        val entryAt = if (entryIdx < 0) 0.0 else engine.stepEndAlong(entryIdx)
        val exitAt = engine.stepEndAlong(entryIdx + 1)
        val mid = engine.pointAt((entryAt + exitAt) / 2.0)
        val la = mid.latitude(); val lo = mid.longitude()
        if (RoundOsm.cached(la, lo)) RoundOsm.get(la, lo)
        else {
            val k = "%.4f,%.4f".format(java.util.Locale.US, la, lo)
            if ((osmFailAt[k] ?: 0L).let { it != 0L && SystemClock.elapsedRealtime() - it < 60_000L }) null
            else if (osmAsked.add(k)) thread {
                val r = try { RoundOsm.fetch(la, lo) } catch (e: Throwable) { NovaLog.warn("ROUNDABOUT", "OSM lookup failed: ${e.message}"); null }
                if (r == null) { osmAsked.remove(k); osmFailAt[k] = SystemClock.elapsedRealtime() }
                act.runOnUiThread { if (!ended) refresh() }
            }
            null
        }
    } catch (_: Throwable) { null }
    private val osmFailAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Real roundabout geometry for [st]: the provider's own when it has road angles, otherwise Mapbox's (asked once). */
    private fun roundGeometry(st: Routing.Step, entryStepIdx: Int): Routing.Step {
        if (st.intersections.size >= 2 || entryStepIdx < 0) return st
        val key = entryStepIdx + 1
        if (geoCache.containsKey(key)) return geoCache[key] ?: st
        if (token.isNotEmpty() && geoAsked.add(key)) {
            val steps = engine.route.steps
            val entryAt = engine.stepEndAlong(entryStepIdx)
            val exitAt = engine.stepEndAlong(entryStepIdx + 1)
            val a = engine.pointAt(max(0.0, entryAt - 45.0))
            val b = engine.pointAt(exitAt + 45.0)
            val ex = steps.getOrNull(entryStepIdx + 1)?.exit ?: st.exit
            thread {
                val g = Routing.roundaboutGeometry(token, a, b)
                // keep the provider's exit number; Mapbox supplies the angles and the size
                val patched = if (g == null) null else Routing.Step(
                    st.distance, st.name, st.type, st.modifier, if (ex > 0) ex else g.exit,
                    g.bearingBefore, g.bearingAfter, g.drivingSide, st.voice, st.banners, g.intersections, st.ref, st.toll, st.duration
                )
                act.runOnUiThread { geoCache[key] = patched; if (!ended) refresh() }
            }
        }
        return st
    }

    private fun relDeg(b: Double, before: Double): Double {
        var d = (b - before) % 360.0
        if (d > 180) d -= 360.0
        if (d <= -180) d += 360.0
        return d
    }

    /**
     * Direction of the route line just before the roundabout (entry) and just after it (exit), read from the route
     * geometry, so your exit is exact whatever the provider sends. [entryIdx] is the step that ends at the entry.
     */
    private fun roundBearings(entryIdx: Int): Pair<Double, Double>? = try {
        val entryAt = if (entryIdx < 0) 0.0 else engine.stepEndAlong(entryIdx)
        val exitAt = engine.stepEndAlong(entryIdx + 1)
        if (exitAt - entryAt < 3.0) null
        else NavEngine.bearing(engine.pointAt(max(0.0, entryAt - 30.0)), engine.pointAt(entryAt + 1.0)) to
            NavEngine.bearing(engine.pointAt(max(0.0, exitAt - 1.0)), engine.pointAt(min(engine.totalM, exitAt + 30.0)))
    } catch (_: Throwable) {
        null
    }

    private fun roundExitAngle(entryIdx: Int): Float? = roundBearings(entryIdx)?.let { relDeg(it.second, it.first).toFloat() }

    private val roundLogged = HashSet<Int>()

    /** One test-log line per roundabout, written once the road data (or the lack of it) has settled. */
    private fun logRound(st: Routing.Step, real: Routing.Step, entryIdx: Int) {
        if (!roundLogged.add(entryIdx)) return
        val ready = real.intersections.size >= 2 || token.isEmpty() || entryIdx < 0 || geoCache.containsKey(entryIdx + 1)
        if (!ready) { roundLogged.remove(entryIdx); return }
        try {
            val source = when {
                roundabout.armSource == "osm" -> "all roads from OpenStreetMap map data"
                st.intersections.size >= 2 -> "road angles from the route data"
                real !== st -> "road angles from a Mapbox lookup"
                else -> "your exit only (from the route line)"
            }
            val at = engine.pointAt(if (entryIdx < 0) 0.0 else engine.stepEndAlong(entryIdx))
            NovaLog.info("ROUNDABOUT", "Exit ${st.exit}: source ${roundabout.armSource}, ring ${roundabout.ringMetres} m, arms ${roundabout.armsText}")
            RoundLog.add(act, RoundLog.Rec(
                System.currentTimeMillis(), sim, fromName, destName, at.latitude(), at.longitude(),
                st.exit, roundabout.chosenAngleDeg, source, roundabout.ringMetres, roundabout.armCount, roundabout.numbersApproximate
            ))
        } catch (e: Throwable) {
            NovaLog.warn("ROUNDABOUT", "Test log failed: ${e.message}")
        }
    }

    private fun showBigRoundabout() {
        if (bigRound != null) { dismissBigRoundabout(); return }
        val steps = engine.route.steps
        val idx = engine.stepIndex()
        val cur = steps.getOrNull(idx)
        val next = steps.getOrNull(idx + 1)
        val entryIdx = if (cur != null && cur.isRoundabout) idx - 1 else idx
        val st = when {
            cur != null && cur.isRoundabout -> roundGeometry(cur, idx - 1)
            next != null && next.isRoundabout -> roundGeometry(next, idx)
            else -> return
        }
        val rb = roundBearings(entryIdx)
        val box = FrameLayout(act).apply {
            setBackgroundColor(Color.parseColor("#CC000000"))
            elevation = dp(60).toFloat()
            isClickable = true
            setOnClickListener { dismissBigRoundabout() }
        }
        val v = RoundaboutView(act).apply { style(Color.WHITE, Color.parseColor("#8A8F96"), pal.accent); show(st, rb?.first, rb?.second, osmFor(entryIdx)) }
        val size = min(act.resources.displayMetrics.widthPixels - dp(24), (act.resources.displayMetrics.heightPixels * 0.7).toInt())
        box.addView(v, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        box.addView(NTextView(act).apply {
            text = "Tap anywhere to close"; textSize = 15f; setTextColor(Color.WHITE)
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(48) })
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
        views.add(box)
        bigRound = box
        bigRoundView = v
    }

    private fun dismissBigRoundabout() {
        bigRound?.let { root.removeView(it); views.remove(it) }
        bigRound = null
        bigRoundView = null
    }

    private fun rectOf(v: View, layer: View): RectF {
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationOnScreen(a); layer.getLocationOnScreen(b)
        return RectF((a[0] - b[0]).toFloat(), (a[1] - b[1]).toFloat(), (a[0] - b[0] + v.width).toFloat(), (a[1] - b[1] + v.height).toFloat())
    }

    /**
     * Street-name bubbles sit beside the road after the turn, never on the manoeuvre itself: hidden near turns and
     * roundabouts, and hidden when they would touch the buttons, the banner, the bottom bar or the vehicle.
     */
    private fun updateBubbles() {
        val show = follow && !overviewMode && mapPicker == null
        val steps = engine.route.steps
        val idx = engine.stepIndex()
        val cur = steps.getOrNull(idx)
        val avoid = ArrayList<RectF>()
        if (show) {
            try {
                avoid.add(rectOf(topBox, bubbleLayer))
                if (laneWrap.visibility == View.VISIBLE) avoid.add(rectOf(laneWrap, bubbleLayer).also { it.inset(-dp(8).toFloat(), -dp(8).toFloat()) })
                avoid.add(rectOf(bottom, bubbleLayer))
                avoid.add(rectOf(rightColView, bubbleLayer).also { it.inset(-dp(10).toFloat(), -dp(10).toFloat()) })
                for (c in listOf(rightCol2) + extraCols) if (c.visibility == View.VISIBLE) avoid.add(rectOf(c, bubbleLayer).also { it.inset(-dp(10).toFloat(), -dp(10).toFloat()) })
                avoid.add(rectOf(markerView, bubbleLayer).also { it.inset(-dp(14).toFloat(), -dp(14).toFloat()) })
                backBtn.takeIf { it.visibility == View.VISIBLE }?.let { avoid.add(rectOf(it, bubbleLayer)) }
            } catch (_: Throwable) {
            }
        }
        val zones = ArrayList<RectF>()
        for (k in 0..1) {
            val b = bubbles[k]
            val nxt = steps.getOrNull(idx + k + 1)
            val name = nxt?.name.orEmpty()
            val at = engine.stepEndAlong(idx + k)
            val ahead = at - engine.along
            if (!show || nxt == null || name.isEmpty() || nxt.type == "arrive" || ahead > 1500 || ahead < 0
                || (cur?.isRoundabout == true) || nxt.isRoundabout || ahead < 300.0) {
                b.visibility = View.GONE
                continue
            }
            try {
                // keep clear of every manoeuvre point on screen
                val man = mv.mapboxMap.pixelForCoordinate(engine.pointAt(at))
                zones.add(RectF((man.x - dp(80)).toFloat(), (man.y - dp(80)).toFloat(), (man.x + dp(80)).toFloat(), (man.y + dp(80)).toFloat()))
                val on = mv.mapboxMap.pixelForCoordinate(engine.pointAt(min(engine.totalM, at + 90.0)))
                b.text = name
                b.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val bw = b.measuredWidth.toFloat(); val bh = b.measuredHeight.toFloat()
                val sw = bubbleLayer.width.toFloat()
                var placed = false
                for (side in listOf(-1f, 1f)) {
                    val x = (on.x + side * (bw / 2 + dp(22))).toFloat().coerceIn(bw / 2 + dp(6), sw - bw / 2 - dp(6))
                    val y = on.y.toFloat()
                    val r = RectF(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2)
                    if (avoid.none { RectF.intersects(it, r) } && zones.none { RectF.intersects(it, r) }) {
                        b.translationX = r.left; b.translationY = r.top
                        placed = true
                        break
                    }
                }
                b.visibility = if (placed) View.VISIBLE else View.GONE
            } catch (_: Throwable) {
                b.visibility = View.GONE
            }
        }
    }


    private var junctionLogged = ""

    // ---- wrong-junction / straight-route rules (build 42)
    private class SideRoad(val along: Double, val angle: Float)
    private val sideCache = HashMap<String, List<SideRoad>>()
    private val bendCache = HashMap<Int, Double>()
    private var arrowLogged = ""
    private var ringKey = ""

    // junction roads borrowed from Mapbox for providers that give none (TomTom, Google, ...)
    private var supp: List<Pair<Double, Routing.Intersection>> = emptyList()
    private var suppFrom = 0.0
    private var suppTo = 0.0
    private var suppBusy = false
    private var suppFailAt = 0L
    private var suppVer = 0
    private var rowLogged = ""

    private fun dirSignOf(m: String): Int = when (m) {
        "left", "slight left", "sharp left" -> -1
        "right", "slight right", "sharp right" -> 1
        else -> 0
    }

    private fun ensureSupp(steps: List<Routing.Step>, idx: Int) {
        if (steps.getOrNull(idx)?.intersections?.isNotEmpty() == true || steps.getOrNull(idx + 1)?.intersections?.isNotEmpty() == true) return
        if (suppBusy || System.currentTimeMillis() - suppFailAt < 60_000L) return
        val token = Prefs.mapboxToken(act)
        if (token.isEmpty()) return
        val here = engine.along
        if (here >= suppFrom && here + 600.0 <= suppTo) return
        val from = max(0.0, here - 40.0)
        val to = min(engine.totalM, here + 3000.0)
        if (to - from < 60.0) return
        suppBusy = true
        val eng = engine
        val spacing = max(25.0, (to - from) / 99.0)
        val pts = ArrayList<com.mapbox.geojson.Point>()
        var d = from
        while (d < to) { pts.add(eng.pointAt(d)); d += spacing }
        pts.add(eng.pointAt(to))
        thread {
            val res = Routing.junctionsAlong(token, pts)
            act.runOnUiThread {
                suppBusy = false
                if (ended || eng !== engine) return@runOnUiThread
                if (res == null) { suppFailAt = System.currentTimeMillis(); return@runOnUiThread }
                val list = ArrayList<Pair<Double, Routing.Intersection>>()
                res.forEach { x -> eng.alongOf(com.mapbox.geojson.Point.fromLngLat(x.lon, x.lat), 30.0)?.let { list.add(it to x) } }
                list.sortBy { it.first }
                val ded = ArrayList<Pair<Double, Routing.Intersection>>()
                list.forEach { if (ded.isEmpty() || it.first - ded.last().first > 3.0) ded.add(it) }
                supp = ded; suppFrom = from; suppTo = to; suppVer++
                NovaLog.info("JUNCTION", "Borrowed Mapbox junction data: ${ded.size} junctions for ${(to - from).toInt()} m")
            }
        }
    }

    /** Junctions inside step [idx] (not the one where it starts), with their distance along the route. */
    private fun interList(steps: List<Routing.Step>, idx: Int): List<Pair<Double, Routing.Intersection>> {
        val st = steps.getOrNull(idx) ?: return emptyList()
        if (st.intersections.isNotEmpty()) return st.intersections.drop(1).mapNotNull { x ->
            engine.alongOf(com.mapbox.geojson.Point.fromLngLat(x.lon, x.lat), 25.0)?.let { it to x }
        }
        val s0 = if (idx == 0) 0.0 else engine.stepEndAlong(idx - 1)
        val e = engine.stepEndAlong(idx)
        return supp.filter { it.first > s0 + 10.0 && it.first < e }
    }

    /** The junction nearest the real turn point (within 40 m), looked for in this step, the next step and any borrowed data. */
    private fun maneuverInter(steps: List<Routing.Step>, idx: Int): Routing.Intersection? {
        val turnAlong = engine.stepEndAlong(idx)
        val tp = engine.pointAt(turnAlong)
        var best: Routing.Intersection? = null
        var bestD = 40.0
        fun consider(x: Routing.Intersection) {
            if (x.lon == 0.0 && x.lat == 0.0) return
            val d = NavEngine.dist(tp, com.mapbox.geojson.Point.fromLngLat(x.lon, x.lat))
            if (d < bestD) { bestD = d; best = x }
        }
        steps.getOrNull(idx)?.intersections?.forEach { consider(it) }
        steps.getOrNull(idx + 1)?.intersections?.take(3)?.forEach { consider(it) }
        supp.forEach { if (kotlin.math.abs(it.first - turnAlong) < 60.0) consider(it.second) }
        if (best == null) {
            // providers without coordinates: the first junction of the next step, as before
            steps.getOrNull(idx + 1)?.intersections?.firstOrNull()?.let { return it }
        }
        lastInterDist = bestD
        return best
    }
    private var lastInterDist = 0.0

    private fun headingOf(x: Routing.Intersection, fallback: Int): Int =
        if (x.inIdx >= 0 && x.inIdx < x.bearings.size) (x.bearings[x.inIdx] + 180) % 360 else fallback

    /** Side roads on the turn side (15 to 150 degrees) between the car's step start and the manoeuvre. */
    private fun sideList(steps: List<Routing.Step>, idx: Int, dirSign: Int): List<SideRoad> {
        if (dirSign == 0) return emptyList()
        return sideCache.getOrPut("$idx/$dirSign/$suppVer") {
            val st = steps.getOrNull(idx) ?: return@getOrPut emptyList()
            val end = engine.stepEndAlong(idx)
            val out = ArrayList<SideRoad>()
            interList(steps, idx).forEach { (a, x) ->
                if (a > end - 25.0) return@forEach
                val h = headingOf(x, st.bearingAfter)
                var best: Float? = null
                x.bearings.withIndex().forEach { (k, b) ->
                    if (k != x.inIdx && k != x.outIdx && (x.entry.getOrNull(k) ?: true)) {
                        val r = rel(b, h)
                        if ((r * dirSign) in 15f..150f && (best == null || kotlin.math.abs(r) < kotlin.math.abs(best!!))) best = r
                    }
                }
                best?.let { out.add(SideRoad(a, it)) }
            }
            out
        }
    }

    private fun sideRoadsAhead(steps: List<Routing.Step>, idx: Int, dirSign: Int): Int {
        val here = engine.along
        return sideList(steps, idx, dirSign).count { it.along >= here + 15.0 }
    }

    /** True when the route line is nearly straight at the manoeuvre ending step [k] although the provider says turn. */
    private fun routeIsStraight(k: Int, type: String, mod: String): Boolean {
        if (mod != "left" && mod != "right" && mod != "sharp left" && mod != "sharp right") return false
        if (type != "turn" && type != "end of road") return false
        val bend = bendCache.getOrPut(k) { engine.bendAt(engine.stepEndAlong(k)) }
        return bend < 15.0
    }

    /** null = normal arrow, "wrong" = a side road on the turn side lies before the turn, "straight" = the route does not really turn. */
    private fun arrowOverride(steps: List<Routing.Step>, idx: Int, banner: Routing.Banner?): String? {
        banner ?: return null
        val nxt = steps.getOrNull(idx + 1) ?: return null
        if (nxt.isRoundabout || nxt.type == "arrive" || nxt.type == "depart" || banner.modifier == "uturn" || banner.type.isEmpty()) return null
        if (routeIsStraight(idx, banner.type, banner.modifier)) return "straight"
        if (sideRoadsAhead(steps, idx, dirSignOf(banner.modifier)) > 0) return "wrong"
        return null
    }

    private fun updateRing(steps: List<Routing.Step>, idx: Int, offRoute: Boolean) {
        val nxt = steps.getOrNull(idx + 1)
        val show = nxt != null && !offRoute && !nxt.isRoundabout && nxt.type != "arrive" && nxt.type != "depart"
        val key = if (show) "$idx" else "-"
        if (key == ringKey) return
        ringKey = key
        try {
            val fc = if (show) FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(engine.pointAt(engine.stepEndAlong(idx)))))
            else FeatureCollection.fromFeatures(emptyList<Feature>())
            mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(RING_SRC)?.featureCollection(fc)
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Could not draw the turn ring: ${e.message}")
        }
    }

    private fun rewind(hold: Boolean) {
        val before = engine.along
        val target: Double
        if (hold) {
            target = before - max(simSpeed, 8.0) * 15.0
        } else {
            var k = engine.stepIndex() - 1
            var t = 0.0
            while (k >= 0) {
                t = max(0.0, engine.stepEndAlong(k) - 150.0)
                if (before - t > 30.0) break
                k--
            }
            target = if (k < 0) 0.0 else t
        }
        engine.seek(max(0.0, target))
        simSyncAfterSeek()
        drivenBase += before - engine.along          // the trip record keeps counting the distance driven
        spoken.clear()
        junctionLogged = ""
        arrowLogged = ""
        ringKey = ""
        camBearing = Double.NaN
        NovaLog.info("SIM", "Rewind (${if (hold) "15 s" else "manoeuvre"}): ${before.toInt()} m -> ${engine.along.toInt()} m, step ${engine.stepIndex()}")
        refresh()
    }

    private fun rel(b: Int, heading: Int): Float = (((b - heading) % 360 + 540) % 360 - 180).toFloat()

    /** TomTom lane sections of this route as along-the-route ranges (worked out once per route). */
    private fun laneSecs(): List<Triple<Double, Double, List<Routing.Lane>>> {
        val eng = engine
        if (laneSecsEng === eng) return laneSecsList
        laneSecsEng = eng
        val out = ArrayList<Triple<Double, Double, List<Routing.Lane>>>()
        try {
            eng.route.laneSecs.forEach { sec ->
                val a = eng.alongOf(sec.start, 30.0)
                val b = eng.alongOf(sec.end, 30.0)
                if (a != null && b != null && b >= a) out.add(Triple(a, b, sec.lanes))
            }
        } catch (_: Throwable) {}
        laneSecsList = out
        return out
    }

    /** The best lane information for here: Mapbox, TomTom, OpenStreetMap, then a marked estimate. */
    private fun laneInfo(steps: List<Routing.Step>, idx: Int, remain: Double, banner: Routing.Banner?, ov: String?): Lanes.Info {
        var base = laneInfoBase(steps, idx, remain, banner, ov)
        val nxt = steps.getOrNull(idx + 1)
        val turnKind = nxt != null && !nxt.isRoundabout && nxt.type != "arrive" && nxt.type != "depart"
        // build 66 supervisor: highlighted lanes whose painted arrows do not lead to the manoeuvre are not trusted
        if (turnKind && ov == null && !base.estimated && !base.inferred && remain < rowGate() && Brain.on(act, "lanes_fix")) {
            val fam = Lanes.family((banner?.modifier ?: nxt?.modifier ?: "").ifEmpty { "straight" })
            val act2 = base.lanes.filter { it.active }
            if (fam != "straight" && act2.isNotEmpty() && act2.size < base.lanes.size && act2.all { l -> l.directions.isNotEmpty() && l.directions.none { Lanes.family(it) == fam } }) {
                Supervisor.note("Lane arrows contradicted the turn", "the highlighted lanes do not lead $fam; likely lanes are shown instead", 30_000L)
                base = Lanes.Info(base.lanes.map { Routing.Lane(listOf("straight"), false) }, base.source, false)
            }
        }
        if (turnKind && ov == null && remain < rowGate()) {
            val mod = (banner?.modifier ?: nxt?.modifier ?: "").ifEmpty { "straight" }
            val typ = banner?.type ?: nxt?.type ?: ""
            Lanes.infer(base, mod, typ)?.let { return it }
        }
        return base
    }

    private fun laneInfoBase(steps: List<Routing.Step>, idx: Int, remain: Double, banner: Routing.Banner?, ov: String?): Lanes.Info {
        val nxt = steps.getOrNull(idx + 1)
        val turnKind = nxt != null && !nxt.isRoundabout && nxt.type != "arrive" && nxt.type != "depart"
        val soon = turnKind && ov == null && remain < 900.0
        val bl = banner?.lanes.orEmpty()
        if (bl.isNotEmpty() && ov != "wrong" && remain <= rowGate()) return Lanes.Info(bl, "Mapbox", false)
        val turnAlong = engine.stepEndAlong(idx)
        val at = if (turnKind && remain < 500.0) turnAlong - 25.0 else engine.along + 5.0
        laneSecs().firstOrNull { at >= it.first && at <= it.second }?.let { sec ->
            val l = if (ov == null) sec.third else sec.third.map { Routing.Lane(it.directions, false) }
            return Lanes.Info(l, "TomTom", false)
        }
        val q = if (turnKind && remain < 600.0) engine.pointAt(turnAlong - 40.0) else engine.currentFix().snapped
        val hd = if (turnKind && remain < 600.0) engine.headingBefore(turnAlong) else engine.currentFix().bearing
        val osm = Lanes.osmAt(q, hd)
        if (osm?.count != null) {
            val mod = (banner?.modifier ?: nxt?.modifier ?: "").ifEmpty { "straight" }
            val fam = Lanes.family(mod)
            val lanes = osm.turn?.map { d ->
                val on = soon && nxt?.type != "continue" && d.any { Lanes.family(it) == fam }
                Routing.Lane(d, on, if (on) mod else "")
            } ?: List(osm.count) { Routing.Lane(listOf("straight"), false) }
            return Lanes.Info(lanes, "OpenStreetMap", false)
        }
        val n = Lanes.estimateCount(osm?.highway, engine.speedLimitKmh(), speed * 3.6)
        return Lanes.Info(List(n) { Routing.Lane(listOf("straight"), false) }, "Estimate", true)
    }

    private fun refColor(ref: String): Int {
        val r = ref.trim().uppercase()
        return when {
            r.startsWith("E") -> Color.parseColor("#2E9E55")
            r.startsWith("A") || r.startsWith("M") || r.startsWith("D") -> Color.parseColor("#D64545")
            else -> Color.parseColor("#33474F")
        }
    }

    private fun dashedBox(fill: Int, stroke: Int): android.graphics.drawable.Drawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(8).toFloat(); setStroke(dp(1), stroke, dp(4).toFloat(), dp(3).toFloat())
        }

    /** The lane row under the banner: always shown, full width, with the advice pill. */
    private fun renderLanes(steps: List<Routing.Step>, idx: Int, remain: Double, banner: Routing.Banner?, ov: String?) {
        lanesRow.removeAllViews(); lanesRow.visibility = View.GONE; lanePill.visibility = View.GONE; laneChip.visibility = View.GONE
        // build 75: no lane strip while the banner shows a roundabout (the numbered diagram is there instead)
        if (steps.getOrNull(idx + 1)?.isRoundabout == true || steps.getOrNull(idx)?.isRoundabout == true) return
        val info = laneInfo(steps, idx, remain, banner, ov)
        val all = info.lanes
        if (all.isEmpty()) return
        var list = all
        if (all.size > 8) {
            val f = all.indexOfFirst { it.active }
            val l = all.indexOfLast { it.active }
            list = if (f >= 0) all.subList(maxOf(0, f - 1), minOf(all.size, l + 2)) else all.take(8)
        }
        val mod = if (ov == "straight") "straight" else (banner?.modifier ?: "").ifEmpty { "straight" }
        val screenW = if (root.width > 0) root.width else act.resources.displayMetrics.widthPixels
        val per = (screenW - dp(16) - dp(16)) / list.size - dp(6)
        val maxArrows = list.maxOf { if (it.active) 1 else it.directions.size.coerceAtLeast(1) }
        val sz = ((per / maxArrows - dp(8)) * 1.1f).toInt().coerceIn(dp(18), dp(36))
        list.forEachIndexed { k, lane ->
            val box = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(4), dp(2), dp(4))
                if (info.estimated) background = dashedBox(0x00000000, 0x99FFFFFF.toInt())
            }
            val dirs = if (lane.active) listOf(if (lane.activeDir.isNotEmpty() && (mod == "straight" || info.source != "Mapbox")) lane.activeDir else mod)
            else lane.directions.ifEmpty { listOf("straight") }
            dirs.forEach { d ->
                val ls = LayoutStore.lane(act, d == "straight")
                val sz2 = (sz * ls.scale / 100f).toInt()
                box.addView(ArrowView(act).apply {
                    color = if (ls.col != 0) (if (lane.active) ls.col else (ls.col and 0x00FFFFFF) or 0x80000000.toInt()) else if (lane.active) Color.WHITE else 0x80FFFFFF.toInt()
                    weight = 1.3f * ls.thick / 6f
                    set("turn", d)
                }, LinearLayout.LayoutParams(sz2, sz2))
            }
            lanesRow.addView(box, LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(if (k == 0) 0 else dp(3), 0, if (k == list.size - 1) 0 else dp(3), 0) })
        }
        lanesRow.visibility = View.VISIBLE
        // build 69: the notices under the lane row are gone; the voice advice stays
        if (info.estimated) {
            lanePill.visibility = View.GONE
        } else if (info.inferred) {
            val text = VoiceGuide.laneProbably(lang, info.inferFam, info.inferN)
            lanePill.visibility = View.GONE
            laneChip.visibility = View.GONE
            if (remain < 1200.0 && "ln$idx" !in spoken) { spoken.add("ln$idx"); say(text) }
        } else {
            val stay = Lanes.stayIn(all)
            if (stay.isNotEmpty()) {
                val text = Lanes.advice(lang, stay, all.size)
                lanePill.visibility = View.GONE
                if (remain < 1200.0 && "ln$idx" !in spoken) { spoken.add("ln$idx"); say(text) }
            }
        }
        val key = "$idx/${info.source}/${all.size}/${all.count { it.active }}/${info.inferred}"
        if (key != laneLogged) {
            laneLogged = key
            NovaLog.info("LANES", "Step $idx: ${all.size} lane(s) from ${info.source}${if (info.estimated) " (estimate)" else if (info.inferred) " (likely lanes inferred: the map gives the count only)" else ""}, lanes to keep: ${Lanes.stayIn(all).joinToString(",").ifEmpty { "none marked" }}, ${remain.toInt()} m to the turn")
        }
    }

    /** One row for lanes or junction roads: from 1 km (town) or 2 km (fast roads) before the manoeuvre. */
    private fun rowGate(): Double = if (speed * 3.6 >= 60.0) 2000.0 else 1000.0

    private fun syncRow() {
        val any = lanesRow.visibility == View.VISIBLE || junctionView.visibility == View.VISIBLE || skipPill.visibility == View.VISIBLE
        junctionBox.visibility = if (any) View.VISIBLE else View.GONE
        laneWrap.visibility = if (any || lanePill.visibility == View.VISIBLE) View.VISIBLE else View.GONE
    }

    private fun hideJunction() { junctionView.visibility = View.GONE; skipPill.visibility = View.GONE; syncRow() }

    /** Junction picture (when the road has no lane data) and the "skip the first side road" hint. */
    private fun updateJunction(steps: List<Routing.Step>, idx: Int, remain: Double, banner: Routing.Banner?, offRoute: Boolean, ov: String? = null) {
        if (ov == "straight") { hideJunction(); return }
        val nxt = steps.getOrNull(idx + 1)
        val inter = maneuverInter(steps, idx)
        val typeOk = nxt != null && !offRoute && !nxt.isRoundabout && nxt.type != "arrive" && nxt.type != "depart"
        val trigger = rowGate()
        if (!typeOk || remain > trigger) { hideJunction(); return }
        if (inter == null || inter.bearings.isEmpty()) {
            hideJunction()
            if (rowLogged != "$idx/none") { rowLogged = "$idx/none"; NovaLog.info("JUNCTION", "Step $idx: no junction roads from the provider or Mapbox, normal arrow only") }
            return
        }
        val turnAlong = engine.stepEndAlong(idx)
        val heading = Math.round(engine.headingBefore(turnAlong)).toInt()
        val modNominal = when (banner?.modifier ?: nxt!!.modifier) {
            "left" -> -90f; "right" -> 90f; "slight left" -> -45f; "slight right" -> 45f
            "sharp left" -> -135f; "sharp right" -> 135f; "uturn" -> 180f; else -> 0f
        }
        // your road: the real bend of the route line at the turn point; the arrow's angle only when the two disagree by more than 50 degrees
        val geo = engine.signedBendAt(turnAlong).toFloat()
        val forkLike = (banner?.type ?: nxt!!.type).let { it == "fork" || it == "off ramp" || it == "on ramp" || it == "merge" }
        val useGeo = !forkLike && kotlin.math.abs(geo - modNominal) <= 50f && nxt!!.modifier != "uturn"
        val mineAng = if (useGeo) geo else modNominal
        val others = ArrayList<Float>()
        inter.bearings.forEachIndexed { k, b ->
            if (k == inter.inIdx) return@forEachIndexed
            if (!(inter.entry.getOrNull(k) ?: true)) return@forEachIndexed
            val a = rel(b, heading)
            if (kotlin.math.abs(a) > 160f) return@forEachIndexed
            others.add(a)
        }
        // the junction's own copy of your road is dropped (closest to the route's angle, within 35 degrees)
        val dropI = others.indices.minByOrNull { kotlin.math.abs(others[it] - mineAng) }?.takeIf { kotlin.math.abs(others[it] - mineAng) < 35f }
        val roads = ArrayList<JunctionView.Road>()
        others.forEachIndexed { i, a -> if (i != dropI) roads.add(JunctionView.Road(a, false)) }
        roads.add(JunctionView.Road(mineAng, true))
        val diff = kotlin.math.abs(geo - modNominal)
        val fixed = !useGeo
        if (roads.size < 2) { hideJunction(); return }
        val dirSign = if (modNominal > 15f) 1 else if (modNominal < -15f) -1 else 0
        val here = engine.along
        val ahead = sideList(steps, idx, dirSign).filter { it.along >= here + 15.0 }
        val skip = ahead.size
        val mine = roads.first { it.mine }
        val lefts = ArrayList<JunctionView.Road>()
        val rights = ArrayList<JunctionView.Road>()
        roads.filter { !it.mine }.forEach { r -> if (r.angle < mine.angle) lefts.add(r) else rights.add(r) }
        // side roads before the turn stay on the side where they really are (the turn side)
        var extra = 0
        ahead.forEach { sr ->
            if (extra < 2 && roads.none { kotlin.math.abs(it.angle - sr.angle) < 10f }) {
                val r = JunctionView.Road(sr.angle, false)
                if (dirSign > 0) rights.add(r) else lefts.add(r)
                extra++
            }
        }
        val l = lefts.sortedByDescending { it.angle }.take(2).sortedBy { it.angle }
        val r = rights.sortedBy { it.angle }.take(2)
        val n = max(l.size, r.size)
        val cells = ArrayList<JunctionView.Road?>()
        repeat(n - l.size) { cells.add(null) }
        cells.addAll(l); cells.add(mine); cells.addAll(r)
        repeat(n - r.size) { cells.add(null) }
        junctionView.roads = cells
        val logKey = "$idx/${cells.size}/${mineAng.toInt()}/$skip"
        if (logKey != junctionLogged) {
            junctionLogged = logKey
            NovaLog.info("JUNCTION", "Step $idx: roads " + (l + mine + r).joinToString { (if (it.mine) "*" else "") + it.angle.toInt() } + ", banner arrow ${modNominal.toInt()}, route line ${geo.toInt()}, junction ${lastInterDist.toInt()} m from the turn point, side roads before the turn $skip" + if (fixed) " (route line and arrow differ by ${diff.toInt()}: the icon follows the arrow)" else " (agree)")
        }
        // build 73: the hint only near the turn (150 to 400 m, about 20 s), never around a roundabout (its exits are not side roads)
        fun rbLike(st: Routing.Step?) = st != null && (st.isRoundabout || st.type.contains("roundabout") || st.type.contains("rotary"))
        val nearGate = (speed * 20.0).coerceIn(150.0, 400.0)
        val aroundRb = rbLike(steps.getOrNull(idx)) || rbLike(nxt) || rbLike(steps.getOrNull(idx - 1))
        if (skip > 0 && remain <= nearGate && !aroundRb) {
            val right = dirSign > 0
            val t = VoiceGuide.skipHint(lang, right, skip)
            skipPill.text = t
            skipPill.visibility = View.VISIBLE
            if ("sk$idx" !in spoken) { spoken.add("sk$idx"); say(t) }
        } else skipPill.visibility = View.GONE
        junctionView.visibility = if (lanesRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        syncRow()
    }

    private fun refresh() {
        if (ended) return
        lastRefreshAt = SystemClock.elapsedRealtime()
        val steps = engine.route.steps
        val idx = engine.stepIndex()
        val remain = engine.remainingInStep()
        val cur = steps.getOrNull(idx)

        try { ensureSupp(steps, idx) } catch (e: Throwable) { NovaLog.warn("JUNCTION", "Junction data failed: ${e.message}") }
        val banners = cur?.banners.orEmpty()
        val banner = banners.filter { it.distanceAlong >= remain }.minByOrNull { it.distanceAlong } ?: banners.firstOrNull()
        val ov: String? = try { arrowOverride(steps, idx, banner) } catch (e: Throwable) { null }

        // Voice: speak the closest announcement that is due, once.
        if (cur != null && ov != "wrong") {
            val due = cur.voice.withIndex().filter { (k, v) -> v.distanceAlong >= remain && "v$idx/$k" !in spoken }
            if (due.isNotEmpty()) {
                due.forEach { spoken.add("v$idx/${it.index}") }
                val dueV = due.minByOrNull { it.value.distanceAlong }!!.value
                var text = dueV.text
                val nxt = steps.getOrNull(idx + 1)
                // Build 152: the instruction is made here in the chosen language, not taken from the provider's own (often English) text
                if (nxt != null) { try { text = VoiceGuide.maneuver(lang, remain, nxt) } catch (e: Throwable) { NovaLog.warn("VOICE", "Own instruction failed: ${e.message}") } }
                if (northUp && Prefs.compassVoice(act) && nxt != null && nxt.type != "arrive" && nxt.type != "depart") {
                    text += VoiceGuide.heading(lang, nxt.bearingAfter.toDouble())
                }
                if (ov != "straight") say(text)
            }
        }

        // Banner: the closest one that is due (chosen above, with the wrong-junction / straight-route rule).
        // build 84: "Proceed to the highlighted route" stays until the car is really back (within half the off-route limit) or a new route replaces it
        val rawOff = offM > offLimit && arrivedAt == 0L
        if (rawOff) proceedEng = engine
        val offRoute = rawOff || (arrivedAt == 0L && proceedEng === engine && offM > max(20.0, offLimit * 0.5))
        if (!offRoute) proceedEng = null
        if (offRoute != lastRecOff) { lastRecOff = offRoute; Recorder.event(act, "route", if (offRoute) "off the route (${offM.toInt()} m)" else "back on the route") }
        if (offRoute) {
            arrowView.visibility = View.GONE
            bannerDist.visibility = View.GONE
            bannerRef.visibility = View.GONE
            TextViewCompat.setAutoSizeTextTypeWithDefaults(bannerText, TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
            bannerText.maxLines = 2
            nowOn.visibility = View.GONE
            bannerText.text = VoiceGuide.phrase(lang, "proceed")
            bannerText.textSize = 17f
            lanesRow.removeAllViews(); lanesRow.visibility = View.GONE; lanePill.visibility = View.GONE; laneChip.visibility = View.GONE
            thenRow.visibility = View.GONE
        } else {
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(bannerText, 16, 24, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            arrowView.visibility = View.VISIBLE
            bannerDist.visibility = View.VISIBLE
            bannerText.maxLines = if (pipMode) 1 else 2
            val here = cur?.name.orEmpty()
            nowOn.text = if (here.isNotEmpty()) T.t("Now on") + " " + here else ""
            nowOn.visibility = View.GONE   // the compact banner has no room for a third line
            arrowView.exitAngle = if (steps.getOrNull(idx + 1)?.isRoundabout == true) roundExitAngle(idx) else null
            if (ov != null) arrowView.set("turn", "straight") else arrowView.set(banner?.type ?: "", banner?.modifier ?: "")
            bannerDist.text = Units.distanceShort(remain)
            // build 75: road number and full road name only (no instruction sentence); when the next road has none, the road after it, then the road we are on
            val s1 = steps.getOrNull(idx + 1); val s2 = steps.getOrNull(idx + 2)
            val ref = listOf(s1?.ref, if (s1?.name.isNullOrBlank()) s2?.ref else null, cur?.ref).firstOrNull { !it.isNullOrBlank() }.orEmpty()
            var nameText = listOf(banner?.text, s1?.name, if (s1?.name.isNullOrBlank()) s2?.name else null, cur?.name).firstOrNull { !it.isNullOrBlank() }.orEmpty()
            if (ref.isNotEmpty()) {
                // the number is in the shield already: take it off the front of the name
                val stripped = nameText.replace(Regex("^\\s*" + Regex.escape(ref) + "\\s*[/\\-–|·:]?\\s*", RegexOption.IGNORE_CASE), "").trim()
                if (stripped.isNotEmpty()) nameText = stripped
            }
            bannerText.text = nameText
            bannerRef.text = ref
            bannerRef.background = Ui.round(refColor(ref), dp(6).toFloat())
            bannerRef.visibility = if (ref.isNotEmpty()) View.VISIBLE else View.GONE
            try { renderLanes(steps, idx, remain, banner, ov) } catch (e: Throwable) {
                lanesRow.removeAllViews(); lanesRow.visibility = View.GONE; lanePill.visibility = View.GONE; laneChip.visibility = View.GONE
                NovaLog.warn("LANES", "Lane row failed: ${e.message}")
            }
        }

        try { updateJunction(steps, idx, remain, banner, offRoute, ov) } catch (e: Throwable) { hideJunction(); NovaLog.error("JUNCTION", "Junction picture failed", e) }

        try {
            updateRing(steps, idx, offRoute)
            val key = "$idx/${banner?.type}/${banner?.modifier}/$ov"
            if (key != arrowLogged && banner != null) {
                arrowLogged = key
                Recorder.event(act, "banner", "step $idx ${banner.type} ${banner.modifier}, ${remain.toInt()} m, ${bannerText.text}")
                val tp = engine.pointAt(engine.stepEndAlong(idx))
                val cp = engine.currentFix().snapped
                NovaLog.info("ARROW", "Step $idx: ${banner.type} ${banner.modifier} -> shown " + (if (ov != null) "straight ($ov)" else "as given") +
                    ", ${remain.toInt()} m to the turn, turn point ${"%.5f".format(tp.latitude())},${"%.5f".format(tp.longitude())}, car ${"%.5f".format(cp.latitude())},${"%.5f".format(cp.longitude())}, bend ${"%.0f".format(engine.bendAt(engine.stepEndAlong(idx)))}°, side roads ${sideRoadsAhead(steps, idx, dirSignOf(banner.modifier))}")
            }
        } catch (e: Throwable) { NovaLog.warn("ARROW", "Arrow log failed: ${e.message}") }

        // Roundabout view
        val next = steps.getOrNull(idx + 1)
        val show: Routing.Step? = when {
            !Prefs.roundaboutOn(act) -> null
            cur != null && cur.isRoundabout -> cur
            next != null && next.isRoundabout && remain <= 400.0 -> next
            else -> null
        }
        if (show != null && !offRoute) {
            val entryIdx = if (show === cur) idx - 1 else idx
            val real = roundGeometry(show, entryIdx)
            val rb = roundBearings(entryIdx)
            val osm = osmFor(entryIdx)
            roundabout.show(real, rb?.first, rb?.second, osm)
            roundabout.visibility = View.GONE
            arrowView.exitAngle = roundabout.chosenAngleDeg.toFloat()
            arrowView.set("roundabout", "")
            arrowView.visibility = View.VISIBLE
            rbActive = true
            bigRoundView?.show(real, rb?.first, rb?.second, osm)
            logRound(show, real, entryIdx)
        } else {
            roundabout.visibility = View.GONE
            rbActive = false
            dismissBigRoundabout()
        }

        // "Then": the turn after the next one, when the next one is close
        try { placeThen() } catch (_: Throwable) {}
        val after = steps.getOrNull(idx + 1)
        val afterB = after?.banners?.firstOrNull()
        if (!offRoute && after != null && afterB != null && after.type != "arrive" && remain <= 400.0 && after.distance <= 600.0
            && steps.getOrNull(idx + 2) != null && afterB.type.isNotEmpty()) {
            val thenRound = steps.getOrNull(idx + 2)?.isRoundabout == true
            thenArrow.exitAngle = if (thenRound) roundExitAngle(idx + 1) else null
            val thenStraight = !thenRound && routeIsStraight(idx + 1, afterB.type, afterB.modifier)
            thenArrow.set(if (thenRound) "roundabout" else if (thenStraight) "turn" else afterB.type, if (thenStraight) "straight" else afterB.modifier)
            val thenExit = steps.getOrNull(idx + 2)?.exit ?: 0
            thenText.text = Units.distanceShort(after.distance) + (if (thenRound && thenExit > 0) "  ·  exit $thenExit" else "")
            thenRow.visibility = View.VISIBLE
        } else if (!offRoute) {
            thenRow.visibility = View.GONE
        }

        updateBar()

        // Map: marker and camera
        val fix = engine.currentFix()
        val markerAt = if (offM > offLimit && rawPos != null) rawPos!! else fix.snapped
        updatePassed()
        try {
            mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(POS_SRC)?.geometry(markerAt)
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Marker update failed: ${e.message}")
        }
        if (!smoothActive() || markerPoint == null) {
            markerPoint = markerAt
            markerBearing = if (offM > offLimit && rawBearing != null) rawBearing!! else fix.bearing
        }
        applyCamera()
        updateMarker()
        updateBubbles()
        updateAlerts()
        if (turnsOpen && SystemClock.elapsedRealtime() - lastTurnsBuild > 1000) buildTurns()

        // Arrival
        if (engine.remainingRoute() < 25.0 && arrivedAt == 0L) {
            arrivedAt = SystemClock.elapsedRealtime()
            if (!sim) TripResume.clear(act)
            say(VoiceGuide.phrase(lang, "arrive"))
            T.toast(act, VoiceGuide.phrase(lang, "arrive"), Toast.LENGTH_LONG).show()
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
        if (kmh < 300) maxKmh = max(maxKmh, kmh)
        val limit = engine.speedLimitKmh()
        if (Prefs.speedSign(act) && limit > 0) {
            val over = Prefs.overspeed(act) && kmh > limit + Prefs.tolerance(act)
            signView.visibility = View.VISIBLE
            signView.text = limit.toInt().toString()
            signView.setTextColor(if (over) Color.WHITE else Color.BLACK)
            signView.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (over) Color.parseColor("#C62828") else Color.WHITE)
                setStroke(dp(4), Color.parseColor("#C62828"))
            }
        } else {
            signView.visibility = View.GONE
        }
        val now = SystemClock.elapsedRealtime()
        if (Prefs.overspeed(act) && limit > 0 && kmh > limit + Prefs.tolerance(act) && now - lastOverspeed > 30000) {
            lastOverspeed = now
            overspeedEvents++
            say(VoiceGuide.phrase(lang, "overspeed"), 2)
        }

        // The alert strip above the bottom bar: speed camera, then hazard ahead, then traffic light, then over-speed text (one at a time)
        var stripText: String? = null
        var stripBg = "#FFB300"
        var stripInk = Color.BLACK
        val along = engine.along
        if (Prefs.cameras(act)) {
            var nearest = Double.MAX_VALUE
            for ((i, c) in cams.withIndex()) {
                val d = c - along
                if (d in 0.0..800.0) {
                    if (d < nearest) nearest = d
                    if (d <= 500.0 && camAlerted.add(i)) say(VoiceGuide.phrase(lang, "camera"), 2)
                }
            }
            if (nearest < Double.MAX_VALUE) stripText = "📷 Speed camera · ${Units.distanceShort(nearest)}"
        }
        if (stripText == null) {
            if (hazFor !== engine) {
                hazFor = engine
                hazList = try {
                    engine.route.incidents.map { inc -> engine.alongOfIndex(inc.startIdx) to inc.description.ifBlank { inc.type } }.sortedBy { it.first }
                } catch (_: Throwable) { emptyList() }
            }
            val h = hazList.firstOrNull { it.first - along in 0.0..800.0 }
            if (h != null) { stripText = "⚠ ${h.second} · ${Units.distanceShort(h.first - along)}"; stripBg = "#FF8A65" }
        }
        // build 70: a traffic-light sign beside the banner arrow, about 12 s of driving before the signal (100 to 500 m)
        try {
            if (Prefs.trafficLights(act) && lightAl.isNotEmpty()) {
                val signD = (speed * 12.0).coerceIn(100.0, 500.0)
                val sl = lightAl.firstOrNull { it - along in -5.0..signD }
                if (sl != null) { signalSign.setDistance(Units.distanceShort(max(0.0, sl - along))); signalSign.visibility = View.VISIBLE }
                else signalSign.visibility = View.GONE
            } else signalSign.visibility = View.GONE
        } catch (_: Throwable) {}
        // build 160: when the map switches by itself, one short blue line (8 s)
        if (stripText == null) {
            BaseMaps.takeBanner()?.let { mapNote = it; mapNoteAt = SystemClock.elapsedRealtime() }
            if (mapNote != null && SystemClock.elapsedRealtime() - mapNoteAt < 8000L) { stripText = "🗺 " + T.t(mapNote!!); stripBg = "#1565C0"; stripInk = Color.WHITE }
        }
        if (stripText == null && Prefs.trafficLights(act) && speed > 3.0) {
            val warnD = max(80.0, speed * 10.0)
            val li = lightAl.indexOfFirst { it - along in 0.0..warnD }
            if (li >= 0) {
                stripText = "🚦 Traffic light · ${Units.distanceShort(lightAl[li] - along)}, slow down"
                stripBg = "#FFD54F"
                if (lightAlerted.add(li)) say(VoiceGuide.phrase(lang, "light"))
            }
        }
        if (stripText == null && Prefs.overspeed(act) && limit > 0 && kmh > limit + Prefs.tolerance(act)) {
            stripText = "⚠ Over the limit: ${String.format(Locale.US, "%.0f", kmh)} km/h (limit ${limit.toInt()})"
            stripBg = "#C62828"
            stripInk = Color.WHITE
        }
        val key = "$stripBg|$stripInk"
        if (stripText != null) {
            if (key != stripKey) {
                stripKey = key
                camChip.background = Ui.round(Color.parseColor(stripBg), 0f)
                camChip.setTextColor(stripInk)
            }
            camChip.text = stripText
        }
        if (stripText != lastRecStrip) { lastRecStrip = stripText; if (stripText != null) Recorder.event(act, "alert", stripText!!) }
        camChip.visibility = if (stripText != null) View.VISIBLE else View.GONE
        placeStrip(if (stripText != null) dp(36) else 0)
        syncIcons(false)
    }

    /** The strip sits right above the bottom bar; the speed sign and the Back button move up by its height while it shows. */
    private fun placeStrip(extra: Int) {
        if (!::camChip.isInitialized || !::backBtn.isInitialized) return
        val bh = if (::bottom.isInitialized && bottom.height > 0) (bottom.height * barF).toInt() else dp(90)
        val lp = camChip.layoutParams as FrameLayout.LayoutParams
        if (lp.bottomMargin != bh) { lp.bottomMargin = bh; camChip.layoutParams = lp }
        if (extra == stripExtra && bh == lastBarH) return
        stripExtra = extra
        lastBarH = bh
        // build 66: speed chip and limit sign sit right above the bottom bar (bar height + 6 dp), at the left corner
        // build 190: the scale bar sits directly above the bar, the chip and sign above it; all follow the screen scale
        val base = bh + dp(6)
        val scaleH = if (::scaleView.isInitialized) (dp(26) * uiF).toInt() + dp(6) else 0
        val chipW = (dp(66) * uiF).toInt()
        for (v in listOf<View>(signView, speedChip)) {
            val l = v.layoutParams as FrameLayout.LayoutParams
            l.bottomMargin = base + extra + scaleH
            if (v === signView) l.leftMargin = dp(16) + chipW + dp(8) else l.leftMargin = dp(16)
            v.layoutParams = l
            v.pivotX = 0f; v.pivotY = v.layoutParams.height.toFloat(); v.scaleX = uiF; v.scaleY = uiF
        }
        if (::scaleView.isInitialized) {
            val l = scaleView.layoutParams as FrameLayout.LayoutParams
            l.bottomMargin = base + extra; l.leftMargin = dp(16)
            scaleView.layoutParams = l
            scaleView.pivotX = 0f; scaleView.pivotY = dp(26).toFloat(); scaleView.scaleX = uiF; scaleView.scaleY = uiF
        }
    }
    private var lastBarH = 0
    private var mapNote: String? = null
    private var mapNoteAt = 0L

    /** Camera and traffic-light icons on the map: only those still ahead (a little behind is kept so they do not blink away). */
    private fun syncIcons(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastIconSync < 1500) return
        lastIconSync = now
        try {
            val st = mv.mapboxMap.style ?: return
            val a = engine.along
            val cs = camPts.filter { it.second >= a - 30.0 && it.second <= a + 4000.0 }
            val ls = if (Prefs.trafficLights(act)) lightPts.filter { it.second >= a - 20.0 && it.second <= a + 2500.0 } else emptyList()
            val key = "${cs.size}:${cs.firstOrNull()?.second?.toInt()}|${ls.size}:${ls.firstOrNull()?.second?.toInt()}"
            if (!force && key == iconKey) return
            iconKey = key
            st.getSourceAs<GeoJsonSource>(CAM_SRC)?.featureCollection(FeatureCollection.fromFeatures(cs.map { Feature.fromGeometry(it.first) }))
            st.getSourceAs<GeoJsonSource>(LIGHT_SRC)?.featureCollection(FeatureCollection.fromFeatures(ls.map { Feature.fromGeometry(it.first) }))
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Could not draw the camera and light icons: ${e.message}")
        }
    }

    /** A round map icon with an emoji (same way as the map items): white disc, coloured ring. */
    private fun iconImage(size: Int, ring: String, glyph: String, whiteFill: Boolean = true, glyphK: Float = 0.55f, strokeK: Float = 0.09f): Image {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        if (whiteFill) cv.drawCircle(size / 2f, size / 2f, size / 2f - 2f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = size * strokeK
        p.color = Color.parseColor(ring)
        cv.drawCircle(size / 2f, size / 2f, size / 2f - size * 0.06f, p)
        p.style = Paint.Style.FILL
        p.textSize = size * glyphK
        p.textAlign = Paint.Align.CENTER
        p.color = Color.BLACK
        val fm = p.fontMetrics
        cv.drawText(glyph, size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p)
        val ref = com.mapbox.bindgen.DataRef.allocateNative(b.byteCount)
        b.copyPixelsToBuffer(ref.buffer)
        return Image(b.width, b.height, ref)
    }

    private fun loadCams() {
        val wantCams = Prefs.cameras(act)
        val wantLights = Prefs.trafficLights(act)
        if (!wantCams && !wantLights && !Prefs.tunnelMode(act)) return
        val eng = engine
        tun = Tunnels.NONE
        camAlerted.clear()
        lightAlerted.clear()
        cams = emptyList()
        camPts = emptyList()
        lightPts = emptyList()
        lightAl = emptyList()
        thread {
            val tn = Tunnels.compute(eng)
            val storedCams = if (wantCams) try { PoiStore.alongRoute(act, "camera", eng.route.points) } catch (_: Throwable) { null } else null
            if (wantCams) NovaLog.info("CAMERAS", if (storedCams != null) "Cameras from the saved map items (offline): ${storedCams.size} near the route" else "Saved map items do not cover this route: cameras from the internet")
            val pts = if (wantCams) (storedCams ?: Cameras.fetch(eng.route.points)) + PoiMap.userCams(act).map { Point.fromLngLat(it.lon, it.lat) } else emptyList()
            // build 84: Mapbox routes carry the traffic signals of the road they really use; Overpass is the fallback
            val own = if (wantLights && eng.route.provider == Prefs.MAPBOX) Tunnels.signalPoints(eng.route) else emptyList()
            if (wantLights && eng.route.provider == Prefs.MAPBOX) NovaLog.info("LIGHTS", "Mapbox route signals: ${own.size}${if (own.isEmpty()) "; using OpenStreetMap" else ""}")
            val lights = if (!wantLights) emptyList() else if (own.isNotEmpty()) own else ((try { PoiStore.alongRoute(act, "lights", eng.route.points) } catch (_: Throwable) { null }) ?: Cameras.fetchLights(eng.route.points))
            act.runOnUiThread {
                if (ended || eng !== engine) return@runOnUiThread
                tun = tn
                val on0 = pts.mapNotNull { p -> eng.alongOf(p)?.let { p to it } }
                // cameras inside a tunnel are kept only when OpenStreetMap maps them on the tunnel road itself
                val on = on0.filter { (p, a) -> !tn.inside(a) || tn.cams.any { c -> NavEngine.dist(c, p) < 4.0 } }
                val hiddenCams = on0.size - on.size
                camPts = on.sortedBy { it.second }
                cams = camPts.map { it.second }
                // lights closer than 40 m along the road are one junction: one warning
                val ln = ArrayList<Pair<Point, Double>>()
                val lights0 = lights.mapNotNull { p -> eng.alongOf(p, 20.0)?.let { p to it } }
                val lightsOn = lights0.filter { !tn.inside(it.second) }
                for (q in lightsOn.sortedBy { it.second }) {
                    if (ln.isEmpty() || q.second - ln.last().second > 40.0) ln.add(q)
                }
                if (hiddenCams > 0 || lights0.size > lightsOn.size) NovaLog.info("TUNNEL", "Hidden inside tunnels: $hiddenCams cameras, ${lights0.size - lightsOn.size} traffic lights")
                lightPts = ln
                lightAl = ln.map { it.second }
                NovaLog.info("NAV", "Route icons: ${camPts.size} cameras, ${lightPts.size} traffic lights")
                syncIcons(true)
            }
        }
    }

    private fun showAiCard(text: String, task: String) {
        simCount("aicard")
        act.runOnUiThread {
            if (ended || arrivedAt != 0L || offerShown()) return@runOnUiThread
            aiTask = task
            aiText.text = T.t(text)
            aiBox.visibility = View.VISIBLE
            aiHideAt = SystemClock.elapsedRealtime() + 25000
        }
    }

    /** The only action here: ask first, because the question sends position and route numbers to the assistant company. */
    private fun confirmAskAi() {
        TBuilder(act).setTitle("Ask AI?")
            .setMessage("Nova will send your position, route and provider numbers to your assistant company to answer. No keys or saved places are sent.")
            .setPositiveButton("Ask AI") { _, _ ->
                aiBox.visibility = View.GONE; aiHideAt = 0L
                act.startActivity(android.content.Intent(act, AskActivity::class.java).putExtra("task", aiTask))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** About 20 s after the start: a short card if a map key tested red. Nothing is spoken. */
    private fun checkHealthCard() {
        val bad = listOf("mapbox", "tomtom", "google").filter { id ->
            val has = when (id) { "mapbox" -> Prefs.mapboxToken(act).isNotEmpty(); "tomtom" -> Prefs.tomtomKey(act).isNotEmpty(); else -> Prefs.googleKey(act).isNotEmpty() }
            has && Prefs.keyStatus(act, id)?.first == false
        }
        if (bad.isNotEmpty()) {
            NovaLog.info("AI", "Health card: failing keys ${bad.joinToString()}")
            showAiCard("A map key is failing: ${bad.joinToString { it.replaceFirstChar { c -> c.uppercase() } }}. Ask AI for a health check?", AiSupport.HEALTH)
        }
    }

    /** Every 5 minutes: another provider's estimate for the rest of the trip; a card if it is 10 min or more faster. */
    private fun checkProviderCard() {
        val first = Prefs.provider(act)
        val others = Providers.available(act).filter { it != first && it != Prefs.OSM }
        if (others.isEmpty()) return
        aiBusy = true
        val eng = engine
        val from = eng.currentFix().snapped
        val destP = dest
        thread {
            try {
                val mine = eng.remainingSeconds()
                for (p in others) {
                    val best = Providers.routesBy(act, p, from, destP, lang)?.minByOrNull { it.durationS } ?: continue
                    val gain = mine - best.durationS
                    NovaLog.info("AI", "Second opinion ${Providers.name(p)}: ${Math.round(best.durationS / 60)} min against Nova ${Math.round(mine / 60)} min")
                    if (gain >= 600.0 && aiSeen.add(p + (gain / 600).toInt())) {
                        showAiCard("${Providers.name(p)} estimates ${Math.round(gain / 60)} min less for the rest of the trip. Ask AI for a second opinion?", AiSupport.SECOND)
                        break
                    }
                }
            } catch (e: Throwable) {
                NovaLog.warn("AI", "Provider check failed: ${e.javaClass.simpleName} ${e.message}")
            } finally { aiBusy = false }
        }
    }

    /** Facts for the assistant about the road ahead (numbers only). */
    private fun aheadText(): String {
        val e = engine
        val along = e.along
        var heavy = 0.0; var severe = 0.0; var mod = 0.0
        val cg = e.route.congestion
        for (i in cg.indices) {
            val a = maxOf(e.alongOfIndex(i), along); val b = e.alongOfIndex(i + 1)
            if (b <= a) continue
            when (cg[i]) { "heavy" -> heavy += b - a; "severe" -> severe += b - a; "moderate" -> mod += b - a }
        }
        val inc = e.route.incidents.map { it to e.alongOfIndex(it.startIdx) }.filter { it.second >= along }.sortedBy { it.second }.take(4)
            .joinToString("; ") { "${it.first.type} ${it.first.description.take(60)} in ${"%.1f".format(java.util.Locale.US, (it.second - along) / 1000.0)} km" }
        val pb = try { EarlyWarning.scan(e, speed, Prefs.tomtomKey(act)) } catch (_: Throwable) { null }
        fun k(m: Double) = "%.1f km".format(java.util.Locale.US, m / 1000.0)
        return "Remaining ${k(e.remainingRoute())}, ${Math.round(e.remainingSeconds() / 60)} min. Traffic on the remaining route: moderate ${k(mod)}, heavy ${k(heavy)}, stopped ${k(severe)}. " +
            "Incidents on the route: ${if (inc.isEmpty()) "none reported" else inc}. " +
            (pb?.let { "Early-warning scan: ${it.type} in ${k(it.startAlongM - along)}, about ${Math.round(it.delayS / 60)} min lost (${it.source})." } ?: "Early-warning scan: nothing found in the next 30 minutes.")
    }

    /** Early warning: every 2 minutes look about 30 minutes ahead for stopped or heavy traffic, accidents and closures. */
    private fun checkAhead() {
        earlyBusy = true
        val eng = engine
        val sp = speed
        val key = Prefs.tomtomKey(act)
        val from = eng.currentFix().snapped
        val destP = dest
        thread {
            try {
                val pb = simProblem(eng) ?: EarlyWarning.scan(eng, sp, key) ?: return@thread
                val sig = pb.signature
                val (list, _) = Providers.routes(act, from, destP, lang)
                val cur = Routing.RouteInfo(eng.remainingPoints(), eng.remainingRoute(), eng.remainingSeconds(), null, emptyList())
                var best: Routing.RouteInfo? = null
                var saved = 0.0
                if (!list.isNullOrEmpty()) {
                    val sameIdx = list.indexOfFirst { Routing.similar(it, cur) }
                    val known = if (pb.source == "tomtom" && Prefs.provider(act) != Prefs.TOMTOM) pb.delayS else 0.0
                    val curEst = (if (sameIdx >= 0) list[sameIdx].durationS else eng.remainingSeconds() + pb.delayS) + known
                    val cands = list.filterIndexed { i, r ->
                        if (i == sameIdx) return@filterIndexed false
                        val k = r.points.indexOfFirst { p -> Routing.distToRouteM(cur, p) > 60.0 }
                        if (k < 0) return@filterIndexed false
                        val a = eng.alongOf(r.points[maxOf(0, k - 1)], 80.0) ?: return@filterIndexed false
                        a < pb.startAlongM - 150.0 && a >= eng.along - 50.0
                    }
                    best = cands.minByOrNull { it.durationS }
                    if (best != null) saved = curEst - best.durationS
                }
                act.runOnUiThread {
                    if (ended || eng !== engine || offerHideAt != 0L || arrivedAt != 0L) return@runOnUiThread
                    val prev = earlyMap[sig]
                    val km = (pb.startAlongM - eng.along) / 1000.0
                    val kmText = if (km < 10) String.format(java.util.Locale.US, "%.1f", km) else "${Math.round(km)}"
                    val name = when (pb.type) {
                        "accident" -> "Accident"
                        "closure" -> "Road closed"
                        "jam_severe" -> "Stopped traffic"
                        else -> "Heavy traffic"
                    }
                    val b = best
                    val minsTo = minutesTo(eng, pb)
                    if (!withinWarnLimit(minsTo)) {
                        NovaLog.info("EARLY", "${pb.type} in $kmText km (in $minsTo min) is beyond the warn limit of ${Prefs.warnWithinMin(act)} min; not shown yet")
                        return@runOnUiThread
                    }
                    if (b != null && saved >= 300.0) {
                        if (prev == null || prev < 0 || saved >= prev + 300.0) {
                            earlyMap[sig] = saved
                            val mins = Math.round(saved / 60.0).toInt()
                            offerRoute = b
                            showJamOffer("Faster route", mins, pb, 30000)
                            say(VoiceGuide.warning(lang, pb.type, mins), warnLevel(pb.type))
                            simCount("early")
                            NovaLog.info("EARLY", "${pb.type} in $kmText km (${pb.source}); alternative saves $mins min")
                        }
                    } else if (prev == null) {
                        earlyMap[sig] = -1.0
                        say(VoiceGuide.warning(lang, pb.type, 0), warnLevel(pb.type))
                        simCount("early")
                        T.toast(act, "$name ahead in $kmText km. No faster road found.", Toast.LENGTH_LONG).show()
                        NovaLog.info("EARLY", "${pb.type} in $kmText km (${pb.source}); no faster road")
                    }
                }
            } catch (e: Throwable) {
                NovaLog.warn("EARLY", "Check failed: ${e.javaClass.simpleName} ${e.message}")
            } finally {
                earlyBusy = false
            }
        }
    }

    /** Once per trip: if an offline map covers the route and it changed since the download, offer to update a strip around the route. Live data is always used first. */
    private fun checkOfflineMap() {
        val mode = Prefs.routeAreaMode(act)
        if (mode == "off") return
        simCount("offline")
        val pts = firstRoutePoints
        thread {
            val st = OfflineMaps.routeStatus(act, pts)
            if (st != 2) return@thread
            act.runOnUiThread {
                if (ended) return@runOnUiThread
                if (mode == "auto") { autoRouteArea(); return@runOnUiThread }
                if (offerHideAt != 0L) return@runOnUiThread
                mapOffer = true
                keepBtn?.text = "Later"; goBtn?.text = "Update"
                offerText.text = "The offline map along your route is out of date. Update the route area (${Prefs.offlineRouteKm(act)} km each side)? It may use mobile data."
                offerBox.visibility = View.VISIBLE
                offerHideAt = SystemClock.elapsedRealtime() + 30000
                NovaLog.info("OFFLINE", "Offline map along the route looks out of date; update offered")
            }
        }
    }

    /** Settings 5.11 Automatic: the route area is updated in the background, with nothing shown; only log lines. */
    private fun autoRouteArea() {
        if (routeAreaBusy) return
        routeAreaBusy = true
        val netMode = Prefs.autoMapNet(act)
        NovaLog.info("OFFLINE", "Route area update started automatically (${Prefs.offlineRouteKm(act)} km each side, connection: ${if (netMode == "wifi") "Wi-Fi only" else "any network"})")
        try {
            OfflineMaps.routeUpdate(act, "Route to $destName", firstRoutePoints, Prefs.offlineRouteKm(act), { }, netMode) { err ->
                routeAreaBusy = false
                if (err == null) NovaLog.info("OFFLINE", "Route area updated automatically")
                else NovaLog.warn("OFFLINE", "Route area update did not run: $err (next try in 30 minutes)")
            }
        } catch (e: Throwable) {
            routeAreaBusy = false
            NovaLog.warn("OFFLINE", "Route area update failed: ${e.message}")
        }
    }

    private fun updateRouteMap() {
        val pts = firstRoutePoints
        val name = "Route to $destName"
        T.toast(act, "Updating the map along your route…", Toast.LENGTH_LONG).show()
        OfflineMaps.routeUpdate(act, name, pts, Prefs.offlineRouteKm(act), { }) { err ->
            act.runOnUiThread { T.toast(act, err ?: "Route area updated ✔", Toast.LENGTH_LONG).show() }
        }
    }

    private fun checkFaster() {
        val from = engine.currentFix().snapped
        val eng = engine
        val sp = speed
        val key = Prefs.tomtomKey(act)
        thread {
            val (list, fail) = Providers.routes(act, from, dest, lang)
            val pb = try { EarlyWarning.scan(eng, sp, key) } catch (_: Throwable) { null }
            act.runOnUiThread {
                if (ended || eng !== engine || fail != null || list.isNullOrEmpty()) return@runOnUiThread
                val best = list[0]
                val remain = eng.remainingSeconds()
                val saves = remain - best.durationS
                if (saves >= maxOf(120.0, remain * 0.1)) {
                    if (pb != null) {
                        val minsTo = minutesTo(eng, pb)
                        if (!withinWarnLimit(minsTo)) {
                            NovaLog.info("NAV", "Faster route saves ${Math.round(saves / 60.0)} min but the problem is ${minsTo} min ahead, beyond the warn limit of ${Prefs.warnWithinMin(act)} min; not shown yet")
                            return@runOnUiThread
                        }
                    }
                    offerRoute = best
                    showJamOffer("Faster route", Math.round(saves / 60.0).toInt(), pb, 20000)
                    say(VoiceGuide.phrase(lang, "faster"))
                    NovaLog.info("NAV", "Faster route offered: saves ${Math.round(saves / 60.0)} min")
                }
            }
        }
    }

    private fun routeHex(): String = String.format("#%06X", 0xFFFFFF and pal.accent)

    private fun hideOffer() {
        if (mapOffer) { mapOffer = false; keepBtn?.text = "Keep"; goBtn?.text = "Switch" }
        if (whereOn) { clearJamLayers(); whereOn = false; jamWhere.text = "Where"; recenter() }
        jamBox.visibility = View.GONE
        jamProblem = null
        offerBox.visibility = View.GONE
        offerHideAt = 0L
        offerRoute = null
    }

    private fun offerShown(): Boolean = offerBox.visibility == View.VISIBLE || jamBox.visibility == View.VISIBLE

    /** Minutes of driving until [pb], from the time the route still needs. */
    private fun minutesTo(eng: NavEngine, pb: EarlyWarning.Problem): Int {
        val rem = eng.remainingRoute()
        if (rem <= 1.0) return 1
        val frac = ((pb.startAlongM - eng.along) / rem).coerceIn(0.0, 1.0)
        return Math.max(1, Math.round(eng.remainingSeconds() * frac / 60.0).toInt())
    }

    /** Settings 6.22: a problem further away than this stays silent. 0 = any distance. */
    private fun withinWarnLimit(mins: Int): Boolean {
        val lim = Prefs.warnWithinMin(act)
        return lim == 0 || mins <= lim
    }

    /** Build 100: the narrow card at the left edge. [pb] is the problem ahead, or null when it is not known. */
    private fun showJamOffer(title: String, saveMin: Int, pb: EarlyWarning.Problem?, hideMs: Long) {
        jamTitle.text = title
        jamSaves.text = "$saveMin min"
        jamProblem = pb
        if (pb != null) {
            val m = minutesTo(engine, pb)
            val km = Math.max(0.0, (pb.startAlongM - engine.along) / 1000.0)
            val kmText = if (km < 10) String.format(Locale.US, "%.1f", km) else "${Math.round(km)}"
            val word = when (pb.type) { "accident" -> "accident"; "closure" -> "closure"; "jam_severe" -> "stopped"; else -> "jam" }
            jamLine1.text = "$word in $m min"
            jamLine2.text = "$kmText km ahead"
            jamLine1.visibility = View.VISIBLE; jamLine2.visibility = View.VISIBLE; jamWhere.visibility = View.VISIBLE
        } else {
            jamLine1.visibility = View.GONE; jamLine2.visibility = View.GONE; jamWhere.visibility = View.GONE
        }
        whereOn = false
        jamWhere.text = "Where"
        jamBox.visibility = View.VISIBLE
        offerHideAt = SystemClock.elapsedRealtime() + hideMs
    }

    private fun toggleWhere() {
        if (whereOn) { hideOffer(); return }
        val pb = jamProblem ?: return
        val eng = engine
        val style = mv.mapboxMap.style ?: return
        try {
            clearJamLayers()
            val from = max(eng.along, pb.startAlongM)
            val to = min(eng.totalM, pb.startAlongM + max(pb.lenM, 400.0))
            val seg = ArrayList<Point>()
            var d = from
            while (d < to) { seg.add(eng.pointAt(d)); d += 40.0 }
            seg.add(eng.pointAt(to))
            if (seg.size < 2) seg.add(eng.pointAt(min(eng.totalM, to + 30.0)))
            val pin = eng.pointAt(pb.startAlongM)
            style.addSource(geoJsonSource(JAM_SRC) { geometry(LineString.fromLngLats(seg)) })
            put(style, lineLayer(JAM_LAYER, JAM_SRC) {
                lineColor("#D32F2F"); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
            val km = Math.max(0.0, (pb.startAlongM - eng.along) / 1000.0)
            val kmText = if (km < 10) String.format(Locale.US, "%.1f", km) else "${Math.round(km)}"
            val label = "Jam · $kmText km ahead · in ${minutesTo(eng, pb)} min"
            style.addSource(geoJsonSource(JAM_PIN_SRC) { geometry(pin) })
            style.addLayer(circleLayer(JAM_PIN_LAYER, JAM_PIN_SRC) {
                circleRadius(9.0); circleColor("#D32F2F"); circleStrokeColor("#FFFFFF"); circleStrokeWidth(3.0)
            })
            style.addLayer(symbolLayer(JAM_TXT_LAYER, JAM_PIN_SRC) {
                textField(label); textSize(13.0); textColor("#A32D2D"); textHaloColor("#FFFFFF"); textHaloWidth(2.0)
                textOffset(listOf(0.0, -1.8)); textAllowOverlap(true); textIgnorePlacement(true)
            })
            whereOn = true
            jamWhere.text = "Back"
            follow = false
            overviewMode = false
            updateBar()
            updateBackButton()
            val fit = ArrayList<Point>()
            fit.add(eng.currentFix().snapped); fit.addAll(seg)
            MapFit.fit(mv, fit, dp(200), dp(150), 80, 16.0)
            offerHideAt = SystemClock.elapsedRealtime() + 60000
            NovaLog.info("NAV", "Where: ${pb.type} in $kmText km, shown on the map")
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Where failed: ${e.javaClass.simpleName} ${e.message}")
            clearJamLayers()
        }
    }

    private fun clearJamLayers() {
        val style = mv.mapboxMap.style ?: return
        for (id in listOf(JAM_TXT_LAYER, JAM_PIN_LAYER, JAM_LAYER)) try { style.removeStyleLayer(id) } catch (_: Throwable) {}
        for (id in listOf(JAM_PIN_SRC, JAM_SRC)) try { style.removeStyleSource(id) } catch (_: Throwable) {}
    }

    private fun switchToOffer() {
        if (mapOffer) { hideOffer(); updateRouteMap(); return }
        val r = offerRoute ?: return
        hideOffer()
        swapEngine(NavEngine(r))
        spoken.clear()
        offCount = 0
        drawRoute()
        loadCams()
        say(VoiceGuide.phrase(lang, "rerouted"), 2)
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
            // Build 154: the part already driven is grey (on top of the route and the traffic colours)
            passedAt = -1.0
            style.addSource(geoJsonSource(PASSED_SRC) { geometry(passedLine()) })
            put(style, lineLayer(PASSED_LAYER, PASSED_SRC) {
                lineColor("#9E9E9E"); lineWidth(9.0); lineCap(LineCap.ROUND); lineJoin(LineJoin.ROUND)
            })
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not draw the route", e)
        }
    }

    private var passedAt = -1.0

    /** Build 154: the route from its start to the car, as one line. */
    private fun passedLine(): LineString {
        val pts = engine.route.points
        val a = engine.along
        val out = ArrayList<Point>()
        var i = 0
        while (i < pts.size && engine.alongOfIndex(i) <= a) { out.add(pts[i]); i++ }
        out.add(engine.pointAt(a))
        if (out.size < 2) out.add(out[0])
        return LineString.fromLngLats(out)
    }

    private fun updatePassed() {
        try {
            val a = engine.along
            if (kotlin.math.abs(a - passedAt) < 8.0) return
            passedAt = a
            mv.mapboxMap.style?.getSourceAs<GeoJsonSource>(PASSED_SRC)?.geometry(passedLine())
        } catch (e: Throwable) { NovaLog.warn("NAV", "Passed route update failed: ${e.message}") }
    }

    private fun removeRouteLayers(style: Style) {
        for (k in 0..2) {
            try { style.removeStyleLayer("$CONG_LAYER$k") } catch (_: Throwable) {}
            try { style.removeStyleSource("$CONG_SRC$k") } catch (_: Throwable) {}
        }
        try { style.removeStyleLayer(PASSED_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(PASSED_SRC) } catch (_: Throwable) {}
        for (id in listOf(ROUTE_LAYER, CASING_LAYER)) try { style.removeStyleLayer(id) } catch (_: Throwable) {}
        try { style.removeStyleSource(ROUTE_SRC) } catch (_: Throwable) {}
    }

    private fun removeLayers() {
        val style = mv.mapboxMap.style ?: return
        removeRouteLayers(style)
        try { style.removeStyleLayer(POS_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleLayer(RING_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(RING_SRC) } catch (_: Throwable) {}
        try { style.removeStyleLayer(CAM_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(CAM_SRC) } catch (_: Throwable) {}
        try { style.removeStyleLayer(LIGHT_LAYER) } catch (_: Throwable) {}
        try { style.removeStyleSource(LIGHT_SRC) } catch (_: Throwable) {}
        try { style.removeStyleSource(POS_SRC) } catch (_: Throwable) {}
    }

    companion object {
        private const val PASSED_SRC = "nav-passed-src"
        private const val PASSED_LAYER = "nav-passed"
        private const val ROUTE_SRC = "nav-route-src"
        private const val ROUTE_LAYER = "nav-route"
        private const val CASING_LAYER = "nav-casing"
        private const val POS_SRC = "nav-pos-src"
        private const val POS_LAYER = "nav-pos"
        private const val RING_SRC = "nav-ring-src"
        private const val RING_LAYER = "nav-ring"
        private const val CAM_SRC = "nav-cam-src"
        private const val CAM_LAYER = "nav-cam"
        private const val LIGHT_SRC = "nav-light-src"
        private const val LIGHT_LAYER = "nav-light"
        private const val CONG_SRC = "nav-cong-src-"
        private const val CONG_LAYER = "nav-cong-"
        private const val JAM_SRC = "nav-jam-src"
        private const val JAM_LAYER = "nav-jam"
        private const val JAM_PIN_SRC = "nav-jam-pin-src"
        private const val JAM_PIN_LAYER = "nav-jam-pin"
        private const val JAM_TXT_LAYER = "nav-jam-txt"
    }
}
