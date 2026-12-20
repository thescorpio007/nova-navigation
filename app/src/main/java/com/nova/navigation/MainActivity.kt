package com.nova.navigation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener
import com.mapbox.maps.plugin.locationcomponent.createDefault2DPuck
import com.mapbox.maps.plugin.locationcomponent.location
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Stage 2: search a destination, see every route: the chosen one in colour, the others in grey. */
class MainActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private var mapView: MapView? = null
    private var follow = true
    private var lastPoint: Point? = null
    private var styleReady = false

    private var routes: List<Routing.RouteInfo> = emptyList()
    private var selected = 0
    private var destination: Routing.Place? = null
    private var drawnLayerIds = ArrayList<String>()
    private var drawnSourceIds = ArrayList<String>()

    private lateinit var searchBox: EditText
    private lateinit var resultsBox: LinearLayout
    private lateinit var panel: LinearLayout
    private var searchRunnable: Runnable? = null
    private var nav: NavSession? = null
    private val chrome = ArrayList<View>()
    private var searchContainer: View? = null

    private val positionListener = OnIndicatorPositionChangedListener { point: Point ->
        lastPoint = point
        if (follow && routes.isEmpty()) {
            mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(point).zoom(16.0).build())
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
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        buildScreen()
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.postDelayed(pollTask, 5_000)
        if (System.currentTimeMillis() - Prefs.lastUpdateCheck(this) > 24L * 3600 * 1000) {
            UpdateFlow.run(this, manual = false)
        }
    }

    override fun onPause() {
        super.onPause()
        polling = false
        handler.removeCallbacks(pollTask)
    }

    override fun onStop() {
        super.onStop()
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
            message("The map could not start.\nThe problem was recorded in Settings › 7 · Issues & history.\n\nTap to retry.")
            root.setOnClickListener { root.setOnClickListener(null); buildScreen() }
            addButtons()
        }
    }

    private fun buildScreenInner() {
        root.removeAllViews()
        chrome.clear()
        nav = null
        mapView = null
        styleReady = false

        NovaLog.takeLastCrash()?.let {
            NovaLog.warn("RECOVERED", "The app closed unexpectedly last time: $it")
            Toast.makeText(this, "Nova recovered from an unexpected close. See Issues & history.", Toast.LENGTH_LONG).show()
        }

        val token = Prefs.mapboxToken(this)
        if (token.isEmpty()) {
            message("Enter your Mapbox public token in Settings › 2.2 to show the map. (The map picture is always Mapbox; search and routes can use another provider.)")
        } else {
            MapboxOptions.accessToken = token
            val mv = MapView(this)
            mapView = mv
            root.addView(mv, FrameLayout.LayoutParams(-1, -1))
            mv.mapboxMap.subscribeMapLoadingError(MapLoadingErrorCallback { err ->
                NovaLog.error("MAP", "Map loading error: ${err.type} ${err.message}")
            })
            mv.mapboxMap.loadStyle(Style.MAPBOX_STREETS) {
                NovaLog.info("MAP", "Style loaded")
                styleReady = true
                if (routes.isNotEmpty()) drawRoutes()
            }
            askLocation()
            addSearchUi()
            addRoutePanel()
        }
        addButtons()
    }

    private fun message(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(tv, FrameLayout.LayoutParams(-1, -1))
    }

    private fun roundButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 24f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#CC1A73E8"))
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun addButtons() {
        val gear = roundButton("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) }
        root.addView(gear, FrameLayout.LayoutParams(130, 130, Gravity.TOP or Gravity.END).apply { setMargins(0, 110, 24, 0) })
        chrome.add(gear)

        if (mapView != null) {
            val gps = roundButton("📡") { startActivity(Intent(this, GpsActivity::class.java)) }
            root.addView(gps, FrameLayout.LayoutParams(130, 130, Gravity.TOP or Gravity.END).apply { setMargins(0, 260, 24, 0) })
            chrome.add(gps)

            val recenter = roundButton("◎") {
                follow = true
                lastPoint?.let { mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(it).zoom(16.0).build()) }
            }
            root.addView(recenter, FrameLayout.LayoutParams(130, 130, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, 24, 330) })
            chrome.add(recenter)
        }
    }

    // ---------------------------------------------------------------- search

    private fun addSearchUi() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F2FFFFFF"))
            setPadding(24, 8, 24, 8)
        }
        searchBox = EditText(this).apply {
            hint = "🔍 Search a destination"
            isSingleLine = true
            textSize = 17f
            setTextColor(Color.BLACK)
            setHintTextColor(Color.GRAY)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(searchBox)
        box.addView(resultsBox)
        root.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(24, 100, 180, 0) })
        searchContainer = box
        chrome.add(box)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchRunnable?.let { handler.removeCallbacks(it) }
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 3) { resultsBox.removeAllViews(); return }
                val r = Runnable { runSearch(q) }
                searchRunnable = r
                handler.postDelayed(r, 600)
            }
        })
    }

    private fun runSearch(q: String) {
        val token = Prefs.mapboxToken(this)
        val near = lastPoint
        val lang = Prefs.guideLang(this)
        thread {
            val (places, fail) = Providers.search(this, q, near, lang)
            runOnUiThread {
                Providers.takeNote()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                if (isFinishing || searchBox.text.toString().trim() != q) return@runOnUiThread
                resultsBox.removeAllViews()
                if (fail != null) { resultsBox.addView(note(fail.message)); return@runOnUiThread }
                if (places.isNullOrEmpty()) { resultsBox.addView(note("No place found.")); return@runOnUiThread }
                for (p in places) {
                    resultsBox.addView(TextView(this).apply {
                        text = p.name + (if (p.detail.isNotEmpty()) "\n" + p.detail else "")
                        textSize = 15f
                        setTextColor(Color.BLACK)
                        setPadding(8, 16, 8, 16)
                        setOnClickListener { chooseDestination(p) }
                    })
                }
            }
        }
    }

    private fun note(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(Color.DKGRAY); setPadding(8, 16, 8, 16)
    }

    private fun chooseDestination(p: Routing.Place) {
        resultsBox.removeAllViews()
        searchBox.setText(p.name)
        searchBox.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchBox.windowToken, 0)
        destination = p
        val from = lastPoint ?: lastKnown()
        if (from == null) {
            Toast.makeText(this, "Waiting for your GPS position… try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        showPanelMessage("Finding routes…")
        val token = Prefs.mapboxToken(this)
        val lang = Prefs.guideLang(this)
        thread {
            val (list, fail) = Providers.routes(this, from, p.point, lang)
            runOnUiThread {
                Providers.takeNote()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                if (isFinishing) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    showPanelMessage(fail?.message ?: "No route found.")
                    return@runOnUiThread
                }
                routes = list
                selected = 0
                follow = false
                NovaLog.info("ROUTE", "${list.size} route(s) found")
                drawRoutes()
                fitToRoutes()
                renderPanel()
            }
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

    // ---------------------------------------------------------------- route panel

    private fun addRoutePanel() {
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F2FFFFFF"))
            setPadding(24, 16, 24, 16)
            visibility = View.GONE
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        chrome.add(panel)
    }

    private fun showPanelMessage(t: String) {
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        panel.addView(note(t))
    }

    private fun renderPanel() {
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        val sel = routes[selected]
        panel.addView(TextView(this).apply {
            text = "${Units.duration(sel.durationS)}  ·  ${Units.distance(sel.distanceM)}"
            textSize = 24f
            setTextColor(Color.BLACK)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val d = destination
        if (d != null) panel.addView(note("to ${d.name}"))

        val scroll = HorizontalScrollView(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        routes.forEachIndexed { i, r ->
            row.addView(TextView(this).apply {
                text = "${i + 1} · ${Units.duration(r.durationS)}\n${Units.distance(r.distanceM)}"
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(32, 16, 32, 16)
                val on = i == selected
                setTextColor(if (on) Color.WHITE else Color.parseColor("#444444"))
                setBackgroundColor(Color.parseColor(if (on) "#0A84FF" else "#DDDDDD"))
                setOnClickListener { selected = i; drawRoutes(); renderPanel() }
            }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 8, 16, 8) })
        }
        scroll.addView(row)
        panel.addView(scroll)

        panel.addView(note("Blue = the route you chose. Grey = other routes: tap one above to switch."))
        panel.addView(TextView(this).apply {
            text = "▶ Start navigation"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0A84FF"))
            setPadding(24, 24, 24, 24)
            setOnClickListener { startNavigation() }
        })
        panel.addView(TextView(this).apply {
            text = "✕ Clear route"
            textSize = 16f
            setTextColor(Color.parseColor("#C62828"))
            setPadding(8, 16, 8, 16)
            setOnClickListener { clearRoute() }
        })
    }

    private fun startNavigation() {
        val mv = mapView ?: return
        val d = destination ?: return
        val r = routes.getOrNull(selected) ?: return
        if (nav != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Allow Location first.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            chrome.forEach { it.visibility = View.GONE }
            removeRouteLayers()
            nav = NavSession(this, root, mv, r, d.point, Prefs.guideLang(this), Prefs.mapboxToken(this)) {
                nav = null
                chrome.forEach { it.visibility = View.VISIBLE }
                panel.visibility = View.GONE
                routes = emptyList()
                destination = null
                searchBox.setText("")
                follow = true
            }
            nav?.start()
        } catch (e: Throwable) {
            NovaLog.error("NAV", "Could not start navigation", e)
            nav = null
            chrome.forEach { it.visibility = View.VISIBLE }
            Toast.makeText(this, "Navigation could not start. See Issues & history.", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val n = nav
        if (n != null) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("End navigation?")
                .setNegativeButton("No, continue", null)
                .setPositiveButton("Yes, end") { _, _ -> n.end(false) }
                .show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        nav?.end(false)
    }

    private fun clearRoute() {
        routes = emptyList()
        destination = null
        searchBox.setText("")
        panel.visibility = View.GONE
        removeRouteLayers()
        follow = true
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
                addLine(style, "alt-$i", r, "#9E9E9E", 7.0, null)
            }
            val r = routes[selected]
            addLine(style, "sel-casing", r, "#FFFFFF", 12.0, null)
            addLine(style, "sel", r, "#0A84FF", 8.0, null)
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

    private fun mercY(lat: Double): Double = ln(tan(PI / 4 + Math.toRadians(lat) / 2))

    /** Centre and zoom so every route fits above the bottom panel. */
    private fun fitToRoutes() {
        val mv = mapView ?: return
        val pts = routes.flatMap { it.points }
        if (pts.isEmpty()) return
        var minLon = 180.0; var maxLon = -180.0; var minLat = 90.0; var maxLat = -90.0
        for (p in pts) {
            minLon = min(minLon, p.longitude()); maxLon = max(maxLon, p.longitude())
            minLat = min(minLat, p.latitude()); maxLat = max(maxLat, p.latitude())
        }
        val w = max(mv.width - 160, 200).toDouble()
        val h = max(mv.height - 800, 200).toDouble()
        val lonSpan = max(Math.toRadians(maxLon - minLon), 1e-6)
        val latSpan = max(mercY(maxLat) - mercY(minLat), 1e-6)
        val zLon = ln(w / 512.0 * 2 * PI / lonSpan) / ln(2.0)
        val zLat = ln(h / 512.0 * 2 * PI / latSpan) / ln(2.0)
        val zoom = min(min(zLon, zLat), 17.0).coerceAtLeast(3.0)
        val center = Point.fromLngLat((minLon + maxLon) / 2, (minLat + maxLat) / 2)
        // shift the centre a little down so the routes sit above the bottom panel
        mv.mapboxMap.setCamera(CameraOptions.Builder().center(center).zoom(zoom).build())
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

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 1 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) showPosition()
    }

    private fun showPosition() {
        val mv = mapView ?: return
        mv.location.updateSettings {
            enabled = true
            pulsingEnabled = true
            locationPuck = createDefault2DPuck(withBearing = true)
        }
        mv.location.addOnIndicatorPositionChangedListener(positionListener)
        mv.gestures.addOnMoveListener(object : com.mapbox.maps.plugin.gestures.OnMoveListener {
            override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) { follow = false }
            override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector) = false
            override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) {}
        })
    }

    // ---------------------------------------------------------------- Claude connector

    private fun pollRelay() {
        if (Prefs.relayToken(this).isEmpty()) return
        thread {
            val now = System.currentTimeMillis()
            if (now - lastStatusPush > 3600_000) {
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
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Claude test request")
            .setMessage("Claude asks for: ${p.tool}\n\nNothing personal is sent (no tokens, positions or trips).")
            .setCancelable(false)
            .setPositiveButton("Accept") { _, _ -> finish(true) }
            .setNegativeButton("No") { _, _ -> finish(false) }
            .create()
        dlg.show()
        handler.postDelayed({ if (!decided) { dlg.dismiss(); finish(false) } }, 120_000)
    }
}
