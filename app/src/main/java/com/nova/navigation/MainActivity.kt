package com.nova.navigation

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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
    private lateinit var sheet: LinearLayout
    private lateinit var listScroll: ScrollView
    private var recenterBtn: View? = null
    private var carChip: TextView? = null
    private var menuLayer: FrameLayout? = null
    private var expanded = false
    private var searchRunnable: Runnable? = null
    private var nav: NavSession? = null
    private val chrome = ArrayList<View>()
    private var lastLocSave = 0L
    private lateinit var pal: Theme.Pal

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (r.resultCode == RESULT_OK && !t.isNullOrBlank()) {
            expand()
            searchBox.setText(t)
            searchBox.setSelection(searchBox.text.length)
        }
    }

    private val positionListener = OnIndicatorPositionChangedListener { point: Point ->
        lastPoint = point
        val now = System.currentTimeMillis()
        if (now - lastLocSave > 60_000) { lastLocSave = now; Prefs.setLastLoc(this, point.latitude(), point.longitude()) }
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
        Theme.apply(this)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        root = FrameLayout(this)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        Theme.apply(this)
        pal = Theme.pal(this)
        root.setBackgroundColor(pal.bg)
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
            addMenuButton()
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
            message("Enter your Mapbox public token in Settings › 7.2 to show the map. (The map picture is always Mapbox; search and routes can use another provider.)")
        } else {
            MapboxOptions.accessToken = token
            val mv = MapView(this)
            mapView = mv
            root.addView(mv, FrameLayout.LayoutParams(-1, -1))
            mv.mapboxMap.subscribeMapLoadingError(MapLoadingErrorCallback { err ->
                NovaLog.error("MAP", "Map loading error: ${err.type} ${err.message}")
            })
            mv.mapboxMap.loadStyle(if (pal.night) Style.DARK else Style.MAPBOX_STREETS) {
                NovaLog.info("MAP", "Style loaded (${if (pal.night) "night" else "day"})")
                styleReady = true
                if (routes.isNotEmpty()) drawRoutes()
            }
            askLocation()
            addSheet()
            addRoutePanel()
            addFloating()
        }
        addMenuButton()
        addMenu()
    }

    private fun message(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 18f
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(tv, FrameLayout.LayoutParams(-1, -1))
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun squareButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 24f
        setTextColor(pal.text)
        background = Ui.round(pal.card, dp(14).toFloat())
        gravity = Gravity.CENTER
        elevation = dp(4).toFloat()
        setOnClickListener { onClick() }
    }

    private fun addMenuButton() {
        val b = squareButton("☰") { showMenu(true) }
        root.addView(b, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.START).apply { setMargins(dp(16), dp(16), 0, 0) })
        chrome.add(b)
    }

    /** Recentre button and the vehicle chip, just above the bottom sheet. */
    private fun addFloating() {
        val rc = squareButton("◎") {
            follow = true
            lastPoint?.let { mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(it).zoom(16.0).build()) }
        }
        root.addView(rc, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(16), 0, 0, dp(190)) })
        recenterBtn = rc
        chrome.add(rc)

        val chip = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.BLACK)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = Ui.round(pal.accent, dp(22).toFloat())
            setPadding(dp(18), dp(10), dp(18), dp(10))
            elevation = dp(4).toFloat()
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java).putExtra("page", "vehicle")) }
        }
        root.addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, dp(196)) })
        carChip = chip
        chrome.add(chip)
        refreshChip()
    }

    private fun refreshChip() {
        val v = when (Prefs.vehicle(this)) { "taxi" -> "🚕 Taxi"; "motorcycle" -> "🏍 Motorcycle"; else -> "🚗 Car info" }
        carChip?.text = "$v ▾"
    }

    // ---------------------------------------------------------------- menu

    private fun addMenu() {
        val layer = FrameLayout(this).apply { visibility = View.GONE; isClickable = true }
        layer.addView(View(this).apply { setBackgroundColor(Color.parseColor("#99000000")); setOnClickListener { showMenu(false) } },
            FrameLayout.LayoutParams(-1, -1))
        val panelV = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(20), dp(36), dp(20), dp(20))
            isClickable = true
        }
        val name = Prefs.userName(this).ifEmpty { "Driver" }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(24)) }
        head.addView(TextView(this).apply {
            text = name.take(1).uppercase()
            textSize = 30f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = Ui.round(pal.accent, dp(36).toFloat())
        }, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(16) })
        head.addView(TextView(this).apply { text = name; textSize = 24f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        panelV.addView(head)
        fun item(icon: String, label: String, f: () -> Unit) {
            panelV.addView(TextView(this).apply {
                text = "$icon   $label"
                textSize = 19f
                setTextColor(pal.text)
                setPadding(0, dp(16), 0, dp(16))
                setOnClickListener { showMenu(false); f() }
            })
        }
        item("⚙", "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("📡", "GPS status") { startActivity(Intent(this, GpsActivity::class.java)) }
        item("📖", "Help & tutorials") { startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", "overview")) }
        item("🧾", "Issues & history") { startActivity(Intent(this, LogActivity::class.java)) }
        item("⏻", "Shut off") { nav?.end(false); finishAffinity() }
        panelV.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        panelV.addView(TextView(this).apply { text = BuildInfo.footer(context); textSize = 12f; setTextColor(pal.sub) })
        layer.addView(panelV, FrameLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.8).toInt(), -1, Gravity.START))
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        menuLayer = layer
    }

    private fun showMenu(on: Boolean) {
        menuLayer?.visibility = if (on) View.VISIBLE else View.GONE
    }

    // ---------------------------------------------------------------- bottom sheet: search, chips, recent

    private fun addSheet() {
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.topRound(pal.card, dp(24).toFloat())
            setPadding(dp(16), dp(8), dp(16), dp(12))
            elevation = dp(8).toFloat()
        }
        sheet.addView(View(this).apply {
            background = Ui.round(pal.line, dp(3).toFloat())
            setOnClickListener { if (expanded) collapse() else expand() }
        }, LinearLayout.LayoutParams(dp(48), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, dp(4), 0, dp(12)) })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.chip, dp(28).toFloat())
            setPadding(dp(16), 0, dp(8), 0)
        }
        bar.addView(TextView(this).apply { text = "🔍"; textSize = 20f }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        searchBox = EditText(this).apply {
            hint = "Where to?"
            isSingleLine = true
            textSize = 18f
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnFocusChangeListener { _, f -> if (f) expand() }
        }
        bar.addView(searchBox, LinearLayout.LayoutParams(0, dp(56), 1f))
        bar.addView(TextView(this).apply {
            text = "🎤"
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { startVoiceSearch() }
        })
        sheet.addView(bar)

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, dp(4)) }
        fun chip(icon: String, label: String) = TextView(this).apply {
            text = "$icon  $label"
            textSize = 17f
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            background = Ui.round(Color.TRANSPARENT, dp(20).toFloat(), pal.line, dp(2))
            setPadding(dp(8), dp(14), dp(8), dp(14))
            setOnClickListener { Toast.makeText(this@MainActivity, "Saved places arrive in stage 6.", Toast.LENGTH_SHORT).show() }
        }
        chips.addView(chip("🏠", "Home"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        chips.addView(chip("💼", "Work"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        chips.addView(chip("＋", "New"), LinearLayout.LayoutParams(0, -2, 1f))
        sheet.addView(chips)

        resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        listScroll = ScrollView(this).apply { visibility = View.GONE }
        listScroll.addView(resultsBox)
        sheet.addView(listScroll, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.42).toInt()))

        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        chrome.add(sheet)

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchRunnable?.let { handler.removeCallbacks(it) }
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 3) { if (expanded) showRecents(); return }
                val r = Runnable { runSearch(q) }
                searchRunnable = r
                handler.postDelayed(r, 600)
            }
        })
    }

    private fun expand() {
        if (!::sheet.isInitialized) return
        expanded = true
        listScroll.visibility = View.VISIBLE
        recenterBtn?.visibility = View.GONE
        carChip?.visibility = View.GONE
        if (searchBox.text.toString().trim().length < 3) showRecents()
    }

    private fun collapse() {
        if (!::sheet.isInitialized) return
        expanded = false
        listScroll.visibility = View.GONE
        searchBox.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchBox.windowToken, 0)
        if (routes.isEmpty()) { recenterBtn?.visibility = View.VISIBLE; carChip?.visibility = View.VISIBLE }
    }

    private fun startVoiceSearch() {
        val tag = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr-FR"; else -> "en-US" }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Where to?")
        try {
            speech.launch(i)
        } catch (e: ActivityNotFoundException) {
            NovaLog.warn("SEARCH", "Voice search not available on this phone")
            Toast.makeText(this, "Voice search is not available on this phone.", Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            NovaLog.error("SEARCH", "Voice search failed", e)
        }
    }

    private fun showSheet(on: Boolean) {
        if (!::sheet.isInitialized) return
        sheet.visibility = if (on) View.VISIBLE else View.GONE
        val vis = if (on && !expanded) View.VISIBLE else View.GONE
        recenterBtn?.visibility = vis
        carChip?.visibility = vis
    }

    // ---------------------------------------------------------------- recent places

    private fun recents(): List<Routing.Place> {
        val out = ArrayList<Routing.Place>()
        try {
            val a = JSONArray(Prefs.recentsJson(this))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Routing.Place(o.getString("n"), o.optString("d", ""), Point.fromLngLat(o.getDouble("x"), o.getDouble("y"))))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not read recent places: ${e.message}")
        }
        return out
    }

    private fun addRecent(p: Routing.Place) {
        try {
            val list = recents().filter { it.name != p.name || it.detail != p.detail }.toMutableList()
            list.add(0, p)
            val a = JSONArray()
            list.take(8).forEach {
                a.put(JSONObject().put("n", it.name).put("d", it.detail).put("x", it.point.longitude()).put("y", it.point.latitude()))
            }
            Prefs.setRecentsJson(this, a.toString())
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not save recent place: ${e.message}")
        }
    }

    private fun placeRow(p: Routing.Place, icon: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(12), dp(4), dp(12))
        addView(TextView(context).apply { text = icon; textSize = 22f; setTextColor(pal.sub) },
            LinearLayout.LayoutParams(dp(44), -2))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply { text = p.name; textSize = 18f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        if (p.detail.isNotEmpty()) col.addView(TextView(context).apply { text = p.detail; textSize = 14f; setTextColor(pal.sub); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        setOnClickListener { chooseDestination(p) }
    }

    private fun showRecents() {
        resultsBox.removeAllViews()
        val r = recents()
        if (r.isEmpty()) { resultsBox.addView(note("Type a place, or tap the microphone.")); return }
        resultsBox.addView(Ui.header(this, pal, "Recent"))
        r.forEach { resultsBox.addView(placeRow(it, "🕘")) }
    }

    // ---------------------------------------------------------------- search

    private fun runSearch(q: String) {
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
                for (p in places) resultsBox.addView(placeRow(p, "📍"))
            }
        }
    }

    private fun note(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(pal.sub); setPadding(dp(8), dp(16), dp(8), dp(16))
    }

    private fun chooseDestination(p: Routing.Place) {
        addRecent(p)
        resultsBox.removeAllViews()
        searchBox.setText(p.name)
        collapse()
        destination = p
        val from = lastPoint ?: lastKnown()
        if (from == null) {
            Toast.makeText(this, "Waiting for your GPS position… try again in a moment.", Toast.LENGTH_LONG).show()
            return
        }
        showPanelMessage("Finding routes…")
        val lang = Prefs.guideLang(this)
        thread {
            val (list, fail) = Providers.routes(this, from, p.point, lang)
            runOnUiThread {
                Providers.takeNote()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                if (isFinishing) return@runOnUiThread
                if (fail != null || list.isNullOrEmpty()) {
                    showPanelMessage(fail?.message ?: "No route found.", closable = true)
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
            background = Ui.topRound(pal.card, dp(24).toFloat())
            setPadding(dp(20), dp(16), dp(20), dp(16))
            elevation = dp(8).toFloat()
            visibility = View.GONE
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        chrome.add(panel)
    }

    private fun showPanelMessage(t: String, closable: Boolean = false) {
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        showSheet(false)
        panel.addView(note(t))
        if (closable) panel.addView(TextView(this).apply {
            text = "✕ Close"
            textSize = 16f
            setTextColor(pal.accent)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            setOnClickListener { clearRoute() }
        })
    }

    private fun renderPanel() {
        panel.removeAllViews()
        panel.visibility = View.VISIBLE
        showSheet(false)
        val sel = routes[selected]
        panel.addView(TextView(this).apply {
            text = "${Units.duration(sel.durationS)}  ·  ${Units.distance(sel.distanceM)}"
            textSize = 26f
            setTextColor(pal.text)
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
                setPadding(dp(16), dp(8), dp(16), dp(8))
                val on = i == selected
                setTextColor(if (on) Color.BLACK else pal.text)
                background = Ui.round(if (on) pal.accent else pal.chip, dp(14).toFloat())
                setOnClickListener { selected = i; drawRoutes(); renderPanel() }
            }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(6), dp(10), dp(6)) })
        }
        scroll.addView(row)
        panel.addView(scroll)

        panel.addView(note("Blue = the route you chose. Grey = other routes: tap one above to switch."))
        panel.addView(TextView(this).apply {
            text = "▶ Start navigation"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = Ui.round(pal.accent, dp(28).toFloat())
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setOnClickListener { startNavigation() }
        })
        panel.addView(TextView(this).apply {
            text = "✕ Clear route"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E5484D"))
            setPadding(dp(8), dp(16), dp(8), dp(4))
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
                expanded = false
                listScroll.visibility = View.GONE
                showSheet(true)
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
        if (menuLayer?.visibility == View.VISIBLE) {
            showMenu(false)
        } else if (n != null) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("End navigation?")
                .setNegativeButton("No, continue", null)
                .setPositiveButton("Yes, end") { _, _ -> n.end(false) }
                .show()
        } else if (expanded) {
            collapse()
        } else if (routes.isNotEmpty() || destination != null) {
            clearRoute()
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
        showSheet(true)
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
