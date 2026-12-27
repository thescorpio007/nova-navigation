package com.nova.navigation

import android.app.TimePickerDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.location
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The route overview: from and to at the top, an Avoid menu, the routes on the map with their times,
 * and a card with the chosen route (time, toll, distance, roads) and Go now / Leave later.
 * In Simulation mode the same screen lets you pick any start and any end, and the button says Simulate.
 */
class Overview(private val m: MainActivity) {
    private val handler = Handler(Looper.getMainLooper())
    private val pal get() = m.pal
    private fun dp(v: Int) = Ui.dp(m, v)

    private lateinit var container: FrameLayout
    private lateinit var labelLayer: FrameLayout
    private lateinit var fromText: TextView
    private lateinit var toText: TextView
    private lateinit var simTag: TextView
    private lateinit var bottom: LinearLayout
    /** Build 107: height of the scrolling area of the bottom sheet chosen by dragging its top bar (0 = automatic). */
    private var userSheet = 0
    private var sheetScroll: ScrollView? = null
    private fun scrollNow(): Int = sheetScroll?.height ?: dp(150)

    /** A scroll area that is as tall as its content up to a cap; the cap is the dragged height, else [def]. */
    private inner class CapScroll(val def: () -> Int) : ScrollView(m) {
        override fun onMeasure(w: Int, h: Int) {
            val cap = (if (userSheet > 0) userSheet else def()).coerceAtLeast(dp(60))
            super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST))
        }
    }

    /** The grab bar: drag up or down to resize the sheet, tap to open it wide or fold it. */
    private fun grabBar(): View {
        val box = FrameLayout(m)
        box.addView(View(m).apply { background = Ui.round(pal.line, dp(3).toFloat()) },
            FrameLayout.LayoutParams(dp(48), dp(5), Gravity.CENTER))
        var downY = 0f; var startH = 0; var moved = false
        box.setOnTouchListener { v, e ->
            val maxH = (m.resources.displayMetrics.heightPixels * 0.62).toInt()
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downY = e.rawY; startH = scrollNow(); moved = false; v.parent?.requestDisallowInterceptTouchEvent(true); true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dy = downY - e.rawY
                    if (Math.abs(dy) > dp(6)) moved = true
                    if (moved) { userSheet = (startH + dy).toInt().coerceIn(dp(60), maxH); sheetScroll?.requestLayout() }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!moved) { userSheet = if (scrollNow() > dp(220)) dp(70) else maxH; sheetScroll?.requestLayout() }
                    true
                }
                else -> true
            }
        }
        return box
    }
    private var picker: FrameLayout? = null
    private var searchRun: Runnable? = null

    private var lastCenter: Point? = null
    private var lastZoom = -1.0
    private var visible = false
    /** True while a label could not be placed yet (the map was not ready); tried again on the next tick. */
    private var labelsPending = false
    private lateinit var chipsView: LinearLayout
    private lateinit var topRowView: LinearLayout
    /** True after the person moved the map by hand: the automatic fit stops until the next change of routes. */
    private var userMoved = false
    private var lastSheetH = -1
    private var carView: ImageView? = null
    private var lastCarFit: Point? = null
    private var lastRecalc = 0L
    private var moveHooked = false
    /** The bottom card shows only the chosen route; "More routes" opens the full list. */
    private var moreRoutes = false
    private val moveListener = object : com.mapbox.maps.plugin.gestures.OnMoveListener {
        override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) { userMoved = true }
        override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector) = false
        override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) {}
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!visible) return
            if (m.navigating) { visible = false; container.visibility = View.GONE; carView?.visibility = View.GONE; return }
            try {
                val cs = m.mapView?.mapboxMap?.cameraState
                if (cs != null && (lastCenter == null || cs.zoom != lastZoom ||
                        cs.center.longitude() != lastCenter!!.longitude() || cs.center.latitude() != lastCenter!!.latitude())) {
                    lastZoom = cs.zoom
                    lastCenter = cs.center
                    placeLabels()
                } else if (labelsPending) placeLabels()
                placeCar()
                followCar()
            } catch (_: Throwable) {}
            handler.postDelayed(this, 150)
        }
    }

    // ------------------------------------------------------------------ car

    private fun carPoint(): Point? {
        val l = LocationHub.lastLoc
        if (l != null && LocationHub.ageS() < 15.0) {
            val p = Point.fromLngLat(l.longitude, l.latitude)
            m.lastPoint = p      // the map's own position dot is off while the overview is open
            return p
        }
        return m.lastPoint
    }

    /** The vehicle icon (Settings 3.3) on the map while the overview is open, turned to the driving direction. */
    private fun placeCar() {
        val mv = m.mapView ?: return
        val pt = carPoint()
        val v = carView
        if (pt == null || v == null) { v?.visibility = View.GONE; return }
        val sc = try { mv.mapboxMap.pixelForCoordinate(pt) } catch (_: Throwable) { return }
        val half = v.layoutParams.width / 2f
        v.translationX = (sc.x - half).toFloat()
        v.translationY = (sc.y - half).toFloat()
        val l = LocationHub.lastLoc
        if (l != null && l.hasBearing() && l.hasSpeed() && l.speed > 1.5f) v.rotation = l.bearing
        v.visibility = View.VISIBLE
    }

    /**
     * While the start is "Your location": keep the car in the middle of the free map area, also while routes are being found,
     * and look for new routes again after about 300 m of driving.
     */
    private fun followCar() {
        if (m.navigating || userMoved || m.simMode || m.fromPlace != null) return
        val pt = carPoint() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val rs = m.routes
        if (rs.isEmpty()) {
            val last = lastCarFit
            if (last == null || NavEngine.dist(last, pt) > 4.0) {
                lastCarFit = pt
                centreOnCar(pt)
            }
        } else if (m.destination != null && !m.overviewLoading && now - lastRecalc > 60_000) {
            val from = rs[0].points.firstOrNull() ?: return
            if (NavEngine.dist(from, pt) > 300.0) {
                lastRecalc = now
                NovaLog.info("ROUTE", "Moved more than 300 m: looking for routes again")
                m.fetchRoutes(false)
            }
        }
    }

    private fun centreOnCar(pt: Point) {
        val mv = m.mapView ?: return
        if (container.height == 0) return
        val top = maxOf(chipsView.bottom, topRowView.bottom) + dp(14)
        val sheet = if (bottom.height > 0) bottom.height else dp(160)
        try {
            val z = mv.mapboxMap.cameraState.zoom.coerceIn(13.0, 16.0)
            mv.mapboxMap.setCamera(com.mapbox.maps.CameraOptions.Builder().center(pt).zoom(if (z < 14.0) 15.0 else z).bearing(0.0).pitch(0.0)
                .padding(com.mapbox.maps.EdgeInsets(top.toDouble(), 0.0, (sheet + dp(14)).toDouble(), 0.0)).build())
        } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ build

    fun build(root: FrameLayout) {
        container = FrameLayout(m).apply { visibility = View.GONE }
        labelLayer = FrameLayout(m).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        container.addView(labelLayer, FrameLayout.LayoutParams(-1, -1))
        val csz = dp(when (Prefs.iconSize(m)) { "small" -> 40; "large" -> 68; else -> 52 })
        carView = ImageView(m).apply {
            setImageBitmap(VehicleIcon.bitmap(Prefs.vehicleIcon(m), csz * 2, pal.accent))
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            elevation = dp(3).toFloat()
        }
        container.addView(carView, FrameLayout.LayoutParams(csz, csz, Gravity.LEFT or Gravity.TOP))

        // top card: back, from / to, swap
        val topRow = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        topRow.addView(NTextView(m).apply {
            text = "‹"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(pal.text)
            background = Ui.round(pal.card, dp(24).toFloat())
            elevation = dp(4).toFloat()
            setOnClickListener { m.clearRoute() }
        }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(8) })
        val card = LinearLayout(m).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.card, dp(22).toFloat())
            elevation = dp(4).toFloat()
            setPadding(dp(10), dp(2), dp(4), dp(2))
        }
        val col = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun row(icon: String, onClick: () -> Unit): TextView {
            val tv = NTextView(m).apply {
                textSize = 14f
                setTextColor(pal.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener { onClick() }
            }
            val r = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(NTextView(m).apply { text = icon; textSize = 14f; setTextColor(pal.sub) }, LinearLayout.LayoutParams(dp(22), -2))
            r.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            col.addView(r, LinearLayout.LayoutParams(0, -2, 1f))
            return tv
        }
        fromText = row("◎") { pickFrom() }
        col.addView(NTextView(m).apply { text = "→"; textSize = 16f; setTextColor(pal.sub); setPadding(dp(4), 0, dp(6), 0) })
        toText = row("📍") { pickTo() }
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(NTextView(m).apply {
            text = "⇅"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(pal.text)
            setOnClickListener { m.swapEnds() }
        }, LinearLayout.LayoutParams(dp(38), dp(38)))
        topRow.addView(card, LinearLayout.LayoutParams(0, -2, 1f))
        topRowView = topRow
        container.addView(topRow, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(10), dp(34), dp(10), 0) })

        // Avoid chip + simulation tag
        val chips = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        chips.addView(NTextView(m).apply {
            text = "Avoid  ▾"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.accent)
            background = Ui.round(pal.card, dp(24).toFloat())
            elevation = dp(4).toFloat()
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { avoidDialog() }
        })
        simTag = NTextView(m).apply {
            text = "🎬 SIMULATION"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = Ui.round(Color.parseColor("#FFB300"), dp(18).toFloat())
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        chips.addView(simTag, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        chipsView = chips
        container.addView(chips, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(56), dp(84), 0, 0) })

        // bottom card
        bottom = LinearLayout(m).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.topRound(pal.card, dp(24).toFloat())
            setPadding(dp(16), dp(6), dp(16), dp(10))
            elevation = dp(8).toFloat()
        }
        container.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        bottom.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ -> if (visible) m.menuButtonLift(b - t + dp(12)) }

        // zoom buttons: only the scale changes; the automatic fit stops until the routes change
        val zoomCol = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
        fun zbtn(t: String, d: Double) = NTextView(m).apply {
            text = t; textSize = 24f; gravity = Gravity.CENTER; setTextColor(pal.text)
            background = Ui.round(pal.card, dp(22).toFloat()); elevation = dp(4).toFloat()
            setOnClickListener {
                val mb = m.mapView?.mapboxMap ?: return@setOnClickListener
                userMoved = true
                mb.setCamera(CameraOptions.Builder().zoom((mb.cameraState.zoom + d).coerceIn(2.0, 20.0)).build())
            }
        }
        zoomCol.addView(zbtn("+", 1.0), LinearLayout.LayoutParams(dp(44), dp(44)))
        zoomCol.addView(zbtn("−", -1.0), LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = dp(10) })
        container.addView(zoomCol, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            setMargins(0, (m.resources.displayMetrics.heightPixels * 0.30).toInt(), dp(10), 0)
        })
        bottom.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            val h = b - t
            if (visible && h != lastSheetH && h != ob - ot) {
                lastSheetH = h
                if (!userMoved && m.routes.isNotEmpty()) doFit()
                placeLabels()
            }
        }
        root.addView(container, FrameLayout.LayoutParams(-1, -1))
    }

    fun show() {
        userSheet = 0
        if (m.navigating) { NovaLog.info("ROUTE", "Route screen kept hidden: a trip is running"); return }
        visible = true
        container.visibility = View.VISIBLE
        try {
            if (!moveHooked) { m.mapView?.gestures?.addOnMoveListener(moveListener); moveHooked = true }
        } catch (_: Throwable) {}
        m.menuButtonVisible(true)
        m.scaleBarOn(false)
        lastCarFit = null
        try { m.mapView?.location?.updateSettings { enabled = false } } catch (_: Throwable) {}
        refresh()
        lastCenter = null
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    fun hide() {
        visible = false
        try {
            if (moveHooked) { m.mapView?.gestures?.removeOnMoveListener(moveListener); moveHooked = false }
        } catch (_: Throwable) {}
        handler.removeCallbacks(poll)
        container.visibility = View.GONE
        m.menuButtonVisible(true)
        m.menuButtonLift(0)
        m.scaleBarOn(true)
        carView?.visibility = View.GONE
        labelLayer.removeAllViews()
        closePicker()
    }

    val isOpen get() = visible
    val pickerOpen get() = picker != null

    fun closePicker() {
        picker?.let { (it.parent as? FrameLayout)?.removeView(it) }
        picker = null
    }

    // ------------------------------------------------------------------ content

    fun refresh() {
        if (!visible) return
        fromText.text = m.fromPlace?.name ?: "Your location"
        toText.text = m.destination?.name ?: "Choose the end point"
        toText.setTextColor(if (m.destination == null) pal.sub else pal.text)
        simTag.visibility = if (m.simMode) View.VISIBLE else View.GONE
        renderBottom()
        labelLayer.removeAllViews()
        val rs = m.routes
        rs.forEachIndexed { i, r ->
            labelLayer.addView(labelFor(i, r), FrameLayout.LayoutParams(-2, -2))
        }
        labelsPending = true
        placeLabels()
        if (rs.isNotEmpty() && !userMoved) handler.postDelayed({ if (visible && !userMoved) doFit() }, 150)
    }

    /** Fits every route (with start and end) into the free map area between the top card and the bottom sheet. */
    fun fitView(force: Boolean) {
        if (force) userMoved = false
        handler.postDelayed({ if (visible && !userMoved) doFit() }, 200)
    }

    private fun doFit() {
        val mv = m.mapView ?: return
        val rs = m.routes
        if (rs.isEmpty() || container.height == 0) return
        val top = maxOf(chipsView.bottom, topRowView.bottom) + dp(14)
        val sheet = if (bottom.height > 0) bottom.height else dp(300)
        var pts = rs.flatMap { it.points }
        val car = if (m.fromPlace == null && !m.simMode) carPoint() else null
        if (car != null) {
            // mirror the points around the car: the car ends up in the middle of the free area with every route in view
            val mirrored = pts.filterIndexed { i, _ -> i % 4 == 0 }.map { Point.fromLngLat(2 * car.longitude() - it.longitude(), 2 * car.latitude() - it.latitude()) }
            pts = pts + mirrored
        }
        MapFit.fit(mv, pts, top, sheet + dp(14), dp(36))
        NovaLog.info("ROUTE", "Overview fit: ${pts.size} points, free area ${container.height - top - sheet} px, density ${"%.2f".format(m.resources.displayMetrics.density)}")
        lastCenter = null
        labelsPending = true
        placeLabels()
    }

    private fun shortDur(s: Double): String {
        val t = Math.round(s / 60.0).toInt().coerceAtLeast(1)
        return if (t >= 60) "${t / 60} h ${t % 60} min" else "$t min"
    }

    /** Small tag on the map: the time only. The chosen route's tag is filled with the route colour. */
    private fun labelFor(i: Int, r: Routing.RouteInfo): TextView {
        val on = i == m.selected
        return NTextView(m).apply {
            text = shortDur(r.durationS)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (on) Color.BLACK else pal.sub)
            background = Ui.round(if (on) pal.accent else pal.card, dp(10).toFloat())
            elevation = dp(if (on) 5 else 2).toFloat()
            setPadding(dp(8), dp(3), dp(8), dp(3))
            tag = i
            visibility = View.INVISIBLE
            setOnClickListener { m.selectRoute(i) }
        }
    }

    private val tryFractions = listOf(0.5, 0.4, 0.6, 0.3, 0.7, 0.22, 0.78, 0.14, 0.86)

    /**
     * Puts every time tag on its route, following the map when it is moved or zoomed.
     * The chosen route is placed first. A tag is moved along its route when it would touch another tag,
     * the start or the end marker, or leave the free map area.
     */
    private fun placeLabels() {
        val mv = m.mapView ?: return
        val rs = m.routes
        var pending = false
        val views = HashMap<Int, View>()
        for (k in 0 until labelLayer.childCount) {
            val v = labelLayer.getChildAt(k)
            val i = (v.tag as? Int) ?: continue
            views[i] = v
        }
        if (views.isEmpty()) { labelsPending = false; return }
        val w = labelLayer.width.takeIf { it > 0 } ?: mv.width
        val topLimit = if (chipsView.bottom > 0) maxOf(chipsView.bottom, topRowView.bottom) + dp(4) else dp(200)
        val botLimit = (if (bottom.top > 0) bottom.top else container.height - bottom.height) - dp(4)
        val ends = ArrayList<android.graphics.PointF>()
        val first = rs.firstOrNull()?.points
        if (first != null && first.isNotEmpty()) {
            try {
                mv.mapboxMap.pixelForCoordinate(first.first()).let { ends.add(android.graphics.PointF(it.x.toFloat(), it.y.toFloat())) }
                mv.mapboxMap.pixelForCoordinate(first.last()).let { ends.add(android.graphics.PointF(it.x.toFloat(), it.y.toFloat())) }
            } catch (_: Throwable) {}
        }
        val placed = ArrayList<android.graphics.RectF>()
        val order = views.keys.sortedBy { if (it == m.selected) -1 else it }
        for (i in order) {
            val v = views[i] ?: continue
            val r = rs.getOrNull(i)
            if (r == null || r.points.isEmpty()) { v.visibility = View.INVISIBLE; continue }
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            val vw = v.measuredWidth.toFloat()
            val vh = v.measuredHeight.toFloat()
            val pad = dp(6).toFloat()
            var best: android.graphics.RectF? = null
            var fallback: android.graphics.RectF? = null
            val start = (i * 2) % tryFractions.size
            for (n in tryFractions.indices) {
                val f = tryFractions[(start + n) % tryFractions.size]
                val idx = (r.points.size * f).toInt().coerceIn(0, r.points.size - 1)
                val sc = try { mv.mapboxMap.pixelForCoordinate(r.points[idx]) } catch (_: Throwable) { null }
                if (sc == null) { pending = true; break }
                val rect = android.graphics.RectF((sc.x - vw / 2).toFloat(), (sc.y - vh / 2).toFloat(), (sc.x + vw / 2).toFloat(), (sc.y + vh / 2).toFloat())
                if (fallback == null) fallback = rect
                val inside = rect.left >= dp(4) && rect.right <= w - dp(4) && rect.top >= topLimit && rect.bottom <= botLimit
                if (!inside) continue
                val box = android.graphics.RectF(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad)
                if (placed.any { android.graphics.RectF.intersects(it, box) }) continue
                if (ends.any { box.contains(it.x, it.y) || Math.hypot((it.x - rect.centerX()).toDouble(), (it.y - rect.centerY()).toDouble()) < dp(34) }) continue
                best = rect
                break
            }
            val use = best ?: fallback
            if (use == null) { v.visibility = View.INVISIBLE; continue }
            placed.add(android.graphics.RectF(use.left - pad, use.top - pad, use.right + pad, use.bottom + pad))
            v.translationX = use.left
            v.translationY = use.top
            v.visibility = View.VISIBLE
        }
        labelsPending = pending
        // the chosen route's tag on top
        views[m.selected]?.let { if (it.visibility == View.VISIBLE) it.bringToFront() }
    }

    /** "Recent simulations": the last 30 drives, one tap puts that start and end back. */
    private fun addSimHistory() {
        val l = SimHistory.list(m)
        if (l.isEmpty()) return
        bottom.addView(Ui.header(m, pal, "Recent simulations (last ${SimHistory.MAX}; hold to pin or remove)"))
        val box = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
        val df = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
        l.forEach { e ->
            val r = LinearLayout(m).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                setOnClickListener {
                    m.fromPlace = e.from()
                    m.destination = e.to()
                    m.vias = emptyList()
                    m.afterEndsChanged()
                }
                setOnLongClickListener {
                    TBuilder(m)
                        .setTitle("${e.fromName} → ${e.toName}")
                        .setItems(T.arr(arrayOf(if (e.pinned) "Unpin" else "Pin (keep it always)", "Remove"))) { _, w ->
                            if (w == 0) SimHistory.togglePin(m, e) else SimHistory.remove(m, e)
                            renderBottom()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            }
            r.addView(NTextView(m).apply {
                text = (if (e.pinned) "📌 " else "🎬 ") + e.fromName + "  →  " + e.toName
                textSize = 16f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            r.addView(NTextView(m).apply {
                text = df.format(java.util.Date(e.ts)) + (if (e.runs > 1) "  ·  ${e.runs} runs" else "")
                textSize = 13f; setTextColor(pal.sub)
            })
            box.addView(r)
        }
        val sc = CapScroll { (m.resources.displayMetrics.heightPixels * 0.38).toInt() }
        sc.addView(box)
        sheetScroll = sc
        bottom.addView(sc, LinearLayout.LayoutParams(-1, -2))
    }

    private fun renderBottom() {
        bottom.removeAllViews()
        sheetScroll = null
        bottom.addView(grabBar(), LinearLayout.LayoutParams(-1, dp(30)))

        val msg = m.overviewMessage
        val rs = m.routes
        if (msg != null || rs.isEmpty()) {
            bottom.addView(NTextView(m).apply {
                text = msg ?: if (m.simMode) "Choose the start and the end point above." else "No route."
                textSize = 16f
                setTextColor(pal.sub)
                setPadding(dp(8), dp(12), dp(8), dp(12))
            })
            if (m.simMode && m.routes.isEmpty() && m.overviewMessage == null) { addSimHistory(); return }
            if (m.overviewMessage != null && !m.overviewLoading) {
                bottom.addView(NTextView(m).apply {
                    text = "✕ Close"
                    textSize = 16f
                    setTextColor(pal.accent)
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                    setOnClickListener { m.clearRoute() }
                })
            }
            return
        }
        val sel = rs[m.selected.coerceIn(0, rs.size - 1)]

        // everything except the buttons scrolls inside a capped area, so the map keeps its room
        val content = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
        val capPx = (m.resources.displayMetrics.heightPixels * 0.55).toInt() - dp(140)
        val scroll = CapScroll { capPx.coerceAtLeast(dp(160)) }
        sheetScroll = scroll
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(content)
        bottom.addView(scroll, LinearLayout.LayoutParams(-1, -2))

        // stops on the way (Add a stop); removing one asks first
        if (!m.simMode) {
            m.vias.forEachIndexed { i, v ->
                content.addView(NTextView(m).apply {
                    text = "📍 " + v.name + "   ✕"; textSize = 15f; setTextColor(pal.text)
                    background = Ui.round(pal.chip, dp(14).toFloat()); setPadding(dp(14), dp(8), dp(14), dp(8))
                    setOnClickListener {
                        TBuilder(m).setTitle("Remove this stop?").setMessage(v.name)
                            .setPositiveButton("Remove") { _, _ -> m.vias = m.vias.filterIndexed { k, _ -> k != i }; m.afterEndsChanged() }
                            .setNegativeButton("Cancel", null).show()
                    }
                }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, 0, dp(6)) })
            }
        }

        // time, toll, distance and the small car / motorcycle switch on one line
        val head = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(NTextView(m).apply {
            text = shortDur(sel.durationS)
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
        })
        if (sel.hasToll) head.addView(NTextView(m).apply {
            text = "Toll"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.text)
            background = Ui.round(pal.line, dp(8).toFloat())
            setPadding(dp(10), dp(3), dp(10), dp(3))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        head.addView(View(m), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(NTextView(m).apply {
            text = Units.distance(sel.distanceM)
            textSize = 15f
            setTextColor(pal.sub)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        val moto = Prefs.vehicle(m) == "motorcycle"
        fun vbtn(icon: String, on: Boolean, v: String) = NTextView(m).apply {
            text = icon; textSize = 18f; gravity = Gravity.CENTER
            alpha = if (on) 1f else 0.5f
            background = if (on) Ui.round(pal.bg, dp(10).toFloat(), pal.accent, dp(2)) else null
            setOnClickListener { Prefs.setVehicle(m, v); refresh() }
        }
        head.addView(vbtn("🚗", !moto, "private"), LinearLayout.LayoutParams(dp(36), dp(32)))
        head.addView(vbtn("🏍", moto, "motorcycle"), LinearLayout.LayoutParams(dp(36), dp(32)))
        content.addView(head)

        m.departAt?.let { d ->
            content.addView(NTextView(m).apply {
                text = "Estimated for leaving at ${d.substringAfter('T')}"
                textSize = 13f
                setTextColor(pal.accent)
                setPadding(0, dp(2), 0, 0)
            })
        }

        // route rows: only the chosen one until "More routes" is opened; tapping a row chooses that route
        val shown = if (moreRoutes) rs.indices.toList() else listOf(m.selected.coerceIn(0, rs.size - 1))
        shown.forEach { i ->
            val r = rs[i]
            val on = i == m.selected
            val row = LinearLayout(m).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = if (on) Ui.round(pal.chip, dp(12).toFloat(), pal.accent, dp(2)) else null
                setOnClickListener { m.selectRoute(i) }
            }
            val left = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
            left.addView(NTextView(m).apply {
                text = if (r.tag.isNotEmpty()) r.tag else "Route ${i + 1}"
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(pal.text)
            })
            val info = ArrayList<String>()
            info.add(Units.distance(r.distanceM))
            if (r.delta.isNotEmpty()) info.add(r.delta)
            if (r.hasToll) info.add("Toll")
            if (r.via.isNotEmpty()) info.add("Via ${r.via}")
            left.addView(NTextView(m).apply {
                text = info.joinToString(" · ")
                textSize = 12f
                setTextColor(pal.sub)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val stats = ArrayList<String>()
            stats.add(String.format(java.util.Locale.US, T.t("Average %s"), Units.speed(r.avgMps)))
            if (r.highwayShare >= 0) stats.add(String.format(java.util.Locale.US, T.t("%d%% highway"), Math.round(r.highwayShare * 100).toInt()))
            if (r.trafficLossS >= 60) stats.add(String.format(java.util.Locale.US, T.t("≈%d min lost in traffic"), Math.round(r.trafficLossS / 60).toInt()))
            left.addView(NTextView(m).apply {
                text = stats.joinToString(" · ")
                textSize = 12f
                setTextColor(pal.sub)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(NTextView(m).apply {
                text = shortDur(r.durationS)
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(pal.text)
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }

        // Add a stop and More routes share one line
        val links = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (!m.simMode) {
            val cur = rs.getOrNull(m.selected)
            val dd = m.destination
            if (cur != null && dd != null && cur.points.size > 1) {
                val saved = SavedRoutes.hasMine(m, cur, dd.point)
                links.addView(NTextView(m).apply {
                    text = if (saved) "🔖 Saved ✓" else "🔖 Save route"; textSize = 14f; setTextColor(pal.accent); setPadding(dp(4), dp(8), dp(8), dp(8))
                    setOnClickListener {
                        if (saved) T.toast(m, "This route is already saved. Find it in the menu, Saved routes.", android.widget.Toast.LENGTH_SHORT).show()
                        else SavedRoutes.askSave(m, cur, m.fromPlace?.name ?: "", dd.name, dd.point) { refresh() }
                    }
                })
            }
        }
        if (!m.simMode && m.vias.size < 3) links.addView(NTextView(m).apply {
            text = "＋ Add a stop"; textSize = 14f; setTextColor(pal.accent); setPadding(dp(4), dp(8), dp(8), dp(8))
            setOnClickListener { pickPlace("Add a stop", false) { p -> if (p != null) { m.vias = m.vias + p; m.afterEndsChanged() } } }
        })
        if (!m.simMode && Prefs.carLinkOn(m) && CarCmd.linked() != null) links.addView(NTextView(m).apply {
            text = "📤 Send to car box"; textSize = 14f; setTextColor(pal.accent); setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener {
                val d = m.destination ?: return@setOnClickListener
                val who = CarCmd.linked() ?: return@setOnClickListener
                TBuilder(m).setTitle("Send this trip?")
                    .setMessage("Send the trip to ${d.name} to $who? It must approve on its screen, then it starts the trip there.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Send") { _, _ ->
                        val j = org.json.JSONObject().put("cmd", "trip").put("nm", d.name).put("lat", d.point.latitude()).put("lon", d.point.longitude())
                        val raw = rs.getOrNull(m.selected)?.raw
                        if (raw != null) j.put("route", CarCmd.gz(raw))
                        CarCmd.send(m, "Send to car box", j)
                    }.show()
            }
        })
        links.addView(View(m), LinearLayout.LayoutParams(0, 1, 1f))
        if (rs.size > 1) links.addView(NTextView(m).apply {
            text = if (moreRoutes) "▼ Fewer routes" else "▲ More routes"; textSize = 14f; setTextColor(pal.accent); setPadding(dp(8), dp(8), dp(4), dp(8))
            setOnClickListener { moreRoutes = !moreRoutes; refresh() }
        })
        content.addView(links)

        // share the destination (only in the open list)
        if (moreRoutes) m.destination?.let { d ->
            content.addView(NTextView(m).apply {
                text = "↗ Share the destination"
                textSize = 15f
                setTextColor(pal.accent)
                setPadding(dp(10), dp(8), dp(10), dp(6))
                setOnClickListener { Share.place(m, d) }
            })
        }

        // buttons
        val btns = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL }
        if (!m.simMode) btns.addView(NTextView(m).apply {
            text = "Leave later"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(pal.accent)
            background = Ui.round(pal.chip, dp(24).toFloat())
            setOnClickListener { leaveLater() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(10) })
        btns.addView(NTextView(m).apply {
            text = if (m.simMode) "▶  Simulate" else "Go now"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = Ui.round(pal.accent, dp(24).toFloat())
            setOnClickListener { m.goNow() }
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        bottom.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }

    // ------------------------------------------------------------------ Avoid and Leave later

    private fun avoidDialog() {
        val names = arrayOf("Toll roads", "Ferries", "Freeways", "Unpaved roads")
        val checked = booleanArrayOf(Prefs.avoidToll(m), Prefs.avoidFerry(m), Prefs.avoidMotorway(m), !Prefs.allowUnpaved(m))
        TBuilder(m)
            .setTitle("Avoid")
            .setMultiChoiceItems(names, checked) { _, which, on -> checked[which] = on }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply") { _, _ ->
                Prefs.setAvoidToll(m, checked[0])
                Prefs.setAvoidFerry(m, checked[1])
                Prefs.setAvoidMotorway(m, checked[2])
                Prefs.setAllowUnpaved(m, !checked[3])
                m.fetchRoutes(false)
            }
            .show()
    }

    private fun leaveLater() {
        val now = Calendar.getInstance()
        TimePickerDialog(m, { _, h, min ->
            val c = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, min); set(Calendar.SECOND, 0)
                if (timeInMillis < System.currentTimeMillis() + 60_000) add(Calendar.DAY_OF_YEAR, 1)
            }
            m.departAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).format(Date(c.timeInMillis))
            m.fetchRoutes(false)
        }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
    }

    // ------------------------------------------------------------------ place picker

    private fun pickFrom() = pickPlace("Start point", true) { p -> m.fromPlace = p; m.afterEndsChanged() }

    private fun pickTo() = pickPlace("End point", false) { p -> m.destination = p; m.vias = emptyList(); m.afterEndsChanged() }

    private fun pickPlace(title: String, allowMyLocation: Boolean, cb: (Routing.Place?) -> Unit) {
        closePicker()
        val lay = FrameLayout(m).apply { setBackgroundColor(pal.bg); isClickable = true; elevation = dp(40).toFloat() }
        val col = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(40), dp(14), dp(10)) }
        val bar = LinearLayout(m).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(NTextView(m).apply {
            text = "‹"; textSize = 36f; setTextColor(pal.text); gravity = Gravity.CENTER
            setOnClickListener { closePicker() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(NTextView(m).apply { text = title; textSize = 20f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
        col.addView(bar)
        val box = NEditText(m).apply {
            hint = "Search a place"
            isSingleLine = true
            textSize = 18f
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            background = Ui.round(pal.chip, dp(26).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })
        val list = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(m)
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        lay.addView(col, FrameLayout.LayoutParams(-1, -1))
        container.addView(lay, FrameLayout.LayoutParams(-1, -1))
        picker = lay

        fun row(icon: String, name: String, detail: String, onClick: () -> Unit) {
            val r = LinearLayout(m).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(12), dp(4), dp(12))
                setOnClickListener { onClick() }
            }
            r.addView(NTextView(m).apply { text = icon; textSize = 22f; setTextColor(pal.sub) }, LinearLayout.LayoutParams(dp(44), -2))
            val c = LinearLayout(m).apply { orientation = LinearLayout.VERTICAL }
            c.addView(NTextView(m).apply { text = name; textSize = 18f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
            if (detail.isNotEmpty()) c.addView(NTextView(m).apply { text = detail; textSize = 14f; setTextColor(pal.sub); maxLines = 1 })
            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(r)
        }

        fun showStart() {
            list.removeAllViews()
            if (allowMyLocation) row("◎", "Your location", "Use where you are now") { closePicker(); cb(null) }
            row("📍", "Choose on map", "Pan the map and confirm") {
                closePicker()
                m.pickOnMap(title, if (allowMyLocation) "Set as start" else "Set as end", null) { p -> cb(p) }
            }
            Saved.home(m)?.let { h -> row("🏠", "Home", h.name) { closePicker(); cb(h.place()) } }
            Saved.work(m)?.let { w -> row("💼", "Work", w.name) { closePicker(); cb(w.place()) } }
            Saved.favourites(m).forEach { f -> row("⭐", f.name, f.detail) { closePicker(); cb(f.place()) } }
            m.recents().forEach { p -> row("🕘", p.name, p.detail) { m.addRecent(p); closePicker(); cb(p) } }
        }
        showStart()

        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchRun?.let { handler.removeCallbacks(it) }
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 3) { showStart(); return }
                val r = Runnable {
                    val near = m.lastPoint
                    val lang = Prefs.guideLang(m)
                    thread {
                        val (places, fail) = Providers.search(m, q, near, lang)
                        m.runOnUiThread {
                            if (picker !== lay || box.text.toString().trim() != q) return@runOnUiThread
                            list.removeAllViews()
                            if (fail != null) { row("⚠", fail.message, "") {}; return@runOnUiThread }
                            if (places.isNullOrEmpty()) { row("⚠", "No place found.", "") {}; return@runOnUiThread }
                            places.forEach { p -> row("📍", p.name, p.detail) { m.addRecent(p); closePicker(); cb(p) } }
                        }
                    }
                }
                searchRun = r
                handler.postDelayed(r, 600)
            }
        })
        box.requestFocus()
        (m.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(box, 0)
    }
}
