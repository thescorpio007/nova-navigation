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
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.Image
import com.mapbox.maps.MapView
import com.mapbox.maps.RenderedQueryGeometry
import com.mapbox.maps.RenderedQueryOptions
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.getSourceAs
import com.mapbox.maps.plugin.gestures.addOnMapClickListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.math.floor

/**
 * Map items from OpenStreetMap (Overpass): speed cameras, petrol stations, mosques and more.
 * Data is fetched per small map cell, kept on the phone for 24 hours, and drawn as icons whenever the map is zoomed in.
 * Internet is needed the first time an area is looked at. Data may be incomplete or out of date.
 */
object PoiMap {
    class Cat(val key: String, val emoji: String, val color: Int, val title: String, val dense: Boolean, val q: List<String>, val defaultOn: Boolean = false)

    val cats = listOf(
        Cat("camera", "📷", 0xFFFF6F00.toInt(), "Speed cameras", false, listOf("[\"highway\"=\"speed_camera\"]", "[\"enforcement\"=\"maxspeed\"]"), true),
        Cat("fuel", "⛽", 0xFFD32F2F.toInt(), "Petrol stations", false, listOf("[\"amenity\"=\"fuel\"]"), true),
        Cat("mosque", "🕌", 0xFF2E7D32.toInt(), "Mosques and prayer places", false, listOf("[\"amenity\"=\"place_of_worship\"][\"religion\"=\"muslim\"]", "[\"building\"=\"mosque\"]"), true),
        Cat("ev", "🔌", 0xFF1E88E5.toInt(), "EV charging", false, listOf("[\"amenity\"=\"charging_station\"]")),
        Cat("parking", "🅿", 0xFF3949AB.toInt(), "Parking", true, listOf("[\"amenity\"=\"parking\"][\"access\"!=\"private\"]")),
        Cat("hospital", "🏥", 0xFFC62828.toInt(), "Hospitals and clinics", false, listOf("[\"amenity\"=\"hospital\"]", "[\"amenity\"=\"clinic\"]")),
        Cat("pharmacy", "💊", 0xFF00897B.toInt(), "Pharmacies", false, listOf("[\"amenity\"=\"pharmacy\"]")),
        Cat("food", "🍴", 0xFFEF6C00.toInt(), "Restaurants and cafes", true, listOf("[\"amenity\"=\"restaurant\"]", "[\"amenity\"=\"cafe\"]")),
        Cat("market", "🛒", 0xFF558B2F.toInt(), "Supermarkets", true, listOf("[\"shop\"=\"supermarket\"]")),
        Cat("atm", "🏧", 0xFF455A64.toInt(), "ATMs and banks", true, listOf("[\"amenity\"=\"atm\"]", "[\"amenity\"=\"bank\"]")),
        Cat("carwash", "🚿", 0xFF0288D1.toInt(), "Car wash", true, listOf("[\"amenity\"=\"car_wash\"]")),
        Cat("garage", "🔧", 0xFF6D4C41.toInt(), "Garages and car repair", true, listOf("[\"shop\"=\"car_repair\"]")),
        Cat("toilets", "🚻", 0xFF607D8B.toInt(), "Public toilets", true, listOf("[\"amenity\"=\"toilets\"]"))
    )

    private const val SRC = "nova-poi-src"
    private const val LAYER = "nova-poi"
    private const val CELL = 0.025
    private const val TTL = 24L * 3600 * 1000

    class Item(val cat: String, val lat: Double, val lon: Double, val name: String, val hours: String, val mine: Boolean = false)
    private class Cell(var items: MutableList<Item>, val fetched: HashMap<String, Long>)

    private val handler = Handler(Looper.getMainLooper())
    private val cells = HashMap<String, Cell>()
    private var loaded = false
    private var busy = false
    private var mirror = 0
    internal val MIRRORS = listOf(
        "https://overpass-api.de/api/interpreter?data=",
        "https://overpass.private.coffee/api/interpreter?data=",
        "https://overpass.kumi.systems/api/interpreter?data=",
        "https://overpass.openstreetmap.fr/api/interpreter?data=",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter?data="
    )
    private var mv: MapView? = null
    private var ctx: Context? = null
    private var clickHooked: MapView? = null
    private var lastKey = ""
    private var lastOkAt = 0L
    private var running = false
    /** Called when the person taps Go there on an item. */
    var onGo: ((Routing.Place) -> Unit)? = null

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            try { tick() } catch (e: Throwable) { NovaLog.warn("POI", "Update failed: ${e.message}") }
            handler.postDelayed(this, 1500)
        }
    }

    fun on(c: Context, key: String): Boolean = Prefs.poiOn(c, key, cats.firstOrNull { it.key == key }?.defaultOn ?: false)

    fun start(c: Context, view: MapView) {
        ctx = c.applicationContext
        mv = view
        if (!loaded) { loaded = true; loadDisk() }
        if (!running) { running = true; handler.postDelayed(poll, 800) }
        lastKey = ""
    }

    fun stop() { running = false; handler.removeCallbacks(poll) }

    /** Force a redraw after a switch was changed. */
    fun changed() { lastKey = "" }

    private var zoomPending = false
    private var hinted = false
    private var loadToastAt = 0L
    private var errToastAt = 0L

    /** The person ticked or unticked an item: redraw, and zoom in at once when the map is too far out to show them. */
    fun selectionChanged() { lastKey = ""; zoomPending = true }

    private fun say(t: String) { try { ctx?.let { T.toast(it, t, android.widget.Toast.LENGTH_SHORT).show() } } catch (_: Throwable) {} }

    // ------------------------------------------------------------------ drawing

    private fun bmp(c: Cat): Bitmap {
        val s = 64
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; cv.drawCircle(s / 2f, s / 2f, s / 2f - 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = c.color; cv.drawCircle(s / 2f, s / 2f, s / 2f - 4, p)
        p.style = Paint.Style.FILL; p.textSize = 34f; p.textAlign = Paint.Align.CENTER; p.color = Color.BLACK
        val fm = p.fontMetrics
        cv.drawText(c.emoji, s / 2f, s / 2f - (fm.ascent + fm.descent) / 2f, p)
        return b
    }

    private fun toImage(b: Bitmap): Image {
        val ref = com.mapbox.bindgen.DataRef.allocateNative(b.byteCount)
        b.copyPixelsToBuffer(ref.buffer)
        return Image(b.width, b.height, ref)
    }

    private fun ensureLayer(view: MapView): Boolean {
        val style = view.mapboxMap.style ?: return false
        if (style.styleSourceExists(SRC) && style.styleLayerExists(LAYER)) return true
        try {
            for (c in cats) style.addStyleImage("poi-${c.key}", 1f, toImage(bmp(c)), false, emptyList(), emptyList(), null)
            if (!style.styleSourceExists(SRC)) style.addSource(geoJsonSource(SRC) { featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) })
            style.addLayer(symbolLayer(LAYER, SRC) {
                iconImage(Expression.concat(Expression.literal("poi-"), Expression.get("cat")))
                iconAllowOverlap(false)
                iconIgnorePlacement(false)
                iconSize(0.62)
                minZoom(11.0)
            })
            hookClick(view)
            lastKey = ""
            return true
        } catch (e: Throwable) {
            NovaLog.warn("POI", "Could not add the map layer: ${e.message}")
            return false
        }
    }

    private fun tick() {
        val view = mv ?: return
        val c = ctx ?: return
        if (!ensureLayer(view)) return
        val cs = view.mapboxMap.cameraState
        val z = cs.zoom
        val enabled = cats.filter { on(c, it.key) }
        if (enabled.isNotEmpty() && z < 11.0 && zoomPending) {
            zoomPending = false
            view.mapboxMap.setCamera(CameraOptions.Builder().zoom(12.0).build())
            return
        }
        if (enabled.isEmpty() || z < 11.0) {
            zoomPending = false
            if (enabled.isNotEmpty() && !hinted) { hinted = true; say(T.t("Zoom in to see the map items you selected.")) }
            if (lastKey != "off") { lastKey = "off"; setItems(view, emptyList()) }
            return
        }
        zoomPending = false
        // the visible cells (a little more than the screen)
        val half = 360.0 / Math.pow(2.0, z) * (view.width / view.resources.displayMetrics.density) / 512.0
        val halfLat = half * view.height.toDouble() / view.width.toDouble()
        val lat0 = cs.center.latitude() - halfLat * 0.75; val lat1 = cs.center.latitude() + halfLat * 0.75
        val lon0 = cs.center.longitude() - half * 0.75; val lon1 = cs.center.longitude() + half * 0.75
        val i0 = floor(lat0 / CELL).toInt(); val i1 = floor(lat1 / CELL).toInt()
        val j0 = floor(lon0 / CELL).toInt(); val j1 = floor(lon1 / CELL).toInt()
        val key = "${enabled.joinToString("") { it.key.take(2) }}|$i0|$i1|$j0|$j1|${z.toInt()}|${cells.size}|${userCams(c).size}|${if (!NovaTiles.online(c)) "off" else "on"}"
        if ((i1 - i0 + 1) * (j1 - j0 + 1) > 20) return
        if (DisplayRate.hold()) return  // build 223: the screen was just stalling; extra loading waits a few seconds
        val now = System.currentTimeMillis()
        val missing = ArrayList<Triple<Int, Int, List<Cat>>>()
        val offline = !NovaTiles.online(c)
        for (i in i0..i1) for (j in j0..j1) {
            if (offline) continue
            val cell = cells["$i|$j"]
            val need = enabled.filter { cat -> val t = cell?.fetched?.get(cat.key); t == null || now - t > TTL }
            if (need.isNotEmpty()) missing.add(Triple(i, j, need))
        }
        if (missing.isNotEmpty() && !busy && now - lastOkAt > 0) {
            val cLat = cs.center.latitude(); val cLon = cs.center.longitude()
            missing.sortBy { m -> Math.abs((m.first + 0.5) * CELL - cLat) + Math.abs((m.second + 0.5) * CELL - cLon) }
            if (now - loadToastAt > 30_000) { loadToastAt = now; say(T.t("Loading the map items…") + " " + missing.first().third.joinToString(", ") { it.title }) }
            fetch(missing.first())
        }
        if (key != lastKey) {
            lastKey = key
            val out = ArrayList<Item>()
            // Build 176: a cell that has no fresh data from the internet takes the items saved on the phone (always when offline)
            val ek = enabled.map { it.key }.toSet()
            for (i in i0..i1) for (j in j0..j1) {
                val cell = cells["$i|$j"]
                val live = if (offline) emptySet() else ek.filter { cell?.fetched?.get(it) != null }.toSet()
                if (cell != null) out.addAll(cell.items.filter { it.mine || it.cat in live || (offline && it.cat in ek) })
                val rest = ek - live
                if (rest.isNotEmpty()) try { out.addAll(PoiStore.cell(c, i, j, rest)) } catch (_: Throwable) {}
            }
            for (m in userCams(c)) out.add(m)
            val show = out.filter { it.cat in enabled.map { e -> e.key } && (!(cats.first { e -> e.key == it.cat }.dense) || z >= 14.0) }.take(500)
            setItems(view, show)
        }
    }

    private fun setItems(view: MapView, items: List<Item>) {
        val feats = items.map { it ->
            Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)).apply {
                addStringProperty("cat", it.cat); addStringProperty("name", it.name); addStringProperty("hours", it.hours)
                addStringProperty("mine", if (it.mine) "1" else "0")
            }
        }
        try { view.mapboxMap.style?.getSourceAs<GeoJsonSource>(SRC)?.featureCollection(FeatureCollection.fromFeatures(feats)) } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ data

    internal fun catOf(t: JSONObject): String? {
        val am = t.optString("amenity")
        return when {
            t.optString("highway") == "speed_camera" || t.optString("enforcement") == "maxspeed" -> "camera"
            am == "fuel" -> "fuel"
            (am == "place_of_worship" && t.optString("religion") == "muslim") || t.optString("building") == "mosque" -> "mosque"
            am == "charging_station" -> "ev"
            am == "parking" -> "parking"
            am == "hospital" || am == "clinic" -> "hospital"
            am == "pharmacy" -> "pharmacy"
            am == "restaurant" || am == "cafe" -> "food"
            t.optString("shop") == "supermarket" -> "market"
            am == "atm" || am == "bank" -> "atm"
            am == "car_wash" -> "carwash"
            t.optString("shop") == "car_repair" -> "garage"
            am == "toilets" -> "toilets"
            else -> null
        }
    }

    /** Petrol stations in a box (blocking, call from a thread). Null when no server answered. */
    fun fuelIn(south: Double, west: Double, north: Double, east: Double): List<Item>? {
        val ql = "[out:json][timeout:30];(nwr[\"amenity\"=\"fuel\"]($south,$west,$north,$east););out tags center 300;"
        for (n in MIRRORS.indices) {
            val k = (mirror + n) % MIRRORS.size
            val r = Net.getJsonOnce("POI", MIRRORS[k] + Net.enc(ql))
            val els = r.json?.optJSONArray("elements") ?: continue
            mirror = k
            val out = ArrayList<Item>()
            for (i in 0 until els.length()) {
                val e = els.getJSONObject(i)
                val t = e.optJSONObject("tags") ?: continue
                val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: continue
                val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: continue
                out.add(Item("fuel", lat, lon, t.optString("name", t.optString("brand", t.optString("operator", ""))), t.optString("opening_hours", "")))
            }
            return out
        }
        return null
    }

    private fun fetch(m: Triple<Int, Int, List<Cat>>) {
        busy = true
        val (i, j, need) = m
        val s = i * CELL; val w = j * CELL
        val bbox = "$s,$w,${s + CELL},${w + CELL}"
        val sb = StringBuilder("[out:json][timeout:30];(")
        for (c in need) for (q in c.q) sb.append("nwr").append(q).append("($bbox);")
        sb.append(");out tags center 1200;")
        thread {
            // the public servers are often busy: try each one in turn and remember the one that worked
            var r: Net.Result = Net.Result(-1, null, "no server tried")
            val t0 = System.currentTimeMillis()
            for (n in MIRRORS.indices) {
                val k = (mirror + n) % MIRRORS.size
                r = Net.getJsonOnce("POI", MIRRORS[k] + Net.enc(sb.toString()))
                if (r.json?.optJSONArray("elements") != null) { mirror = k; break }
                NovaLog.warn("POI", "Server ${MIRRORS[k].substringAfter("//").substringBefore("/")} gave " + (if (r.code > 0) "HTTP ${r.code}: " + r.body.replace(Regex("\\s+"), " ").take(160) else r.error))
            }
            val ms = System.currentTimeMillis() - t0
            handler.post {
                busy = false
                val els = r.json?.optJSONArray("elements")
                if (els == null) {
                    NovaLog.warn("POI", "Map items not available (HTTP ${r.code})")
                    if (System.currentTimeMillis() - errToastAt > 60_000) { errToastAt = System.currentTimeMillis(); say(T.t("Map items could not be loaded now (the map data server is busy). Nova tries again.")) }
                    // try this cell again later
                    val cell = cells.getOrPut("$i|$j") { Cell(ArrayList(), HashMap()) }
                    for (c in need) cell.fetched[c.key] = System.currentTimeMillis() - TTL + 60_000
                    return@post
                }
                val cell = cells.getOrPut("$i|$j") { Cell(ArrayList(), HashMap()) }
                val keys = need.map { it.key }.toSet()
                cell.items.removeAll { it.cat in keys && !it.mine }
                for (k in 0 until els.length()) {
                    val e = els.getJSONObject(k)
                    val t = e.optJSONObject("tags") ?: continue
                    val cat = catOf(t) ?: continue
                    if (cat !in keys) continue
                    val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: continue
                    val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: continue
                    val name = t.optString("name", t.optString("brand", t.optString("operator", "")))
                    cell.items.add(Item(cat, lat, lon, name, t.optString("opening_hours", "")))
                }
                val now = System.currentTimeMillis()
                for (c in need) cell.fetched[c.key] = now
                lastOkAt = now
                lastKey = ""
                NovaLog.info("POI", "Cell $i/$j: ${cell.items.size} items (${els.length()} found, ${ms / 1000.0} s, server ${MIRRORS[mirror].substringAfter("//").substringBefore("/")})")
                saveDisk()
            }
        }
    }

    private fun file(): File? = ctx?.let { File(it.filesDir, "poi_cache2.json") }

    private fun saveDisk() {
        thread {
            try {
                val arr = JSONArray()
                val snap = HashMap(cells)
                for ((k, c) in snap) {
                    val o = JSONObject().put("k", k)
                    val f = JSONObject(); for ((a, b) in c.fetched) f.put(a, b)
                    o.put("f", f)
                    val it = JSONArray()
                    for (x in c.items) it.put(JSONArray().put(x.cat).put(x.lat).put(x.lon).put(x.name).put(x.hours))
                    o.put("i", it)
                    arr.put(o)
                }
                file()?.writeText(arr.toString())
            } catch (e: Throwable) { NovaLog.warn("POI", "Could not save the map items: ${e.message}") }
        }
    }

    private fun loadDisk() {
        try {
            val f = file() ?: return
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            val now = System.currentTimeMillis()
            for (n in 0 until arr.length()) {
                val o = arr.getJSONObject(n)
                val fe = HashMap<String, Long>()
                val fo = o.getJSONObject("f")
                for (k in fo.keys()) fe[k] = fo.getLong(k)
                val items = ArrayList<Item>()
                val ia = o.getJSONArray("i")
                for (q in 0 until ia.length()) {
                    val x = ia.getJSONArray(q)
                    items.add(Item(x.getString(0), x.getDouble(1), x.getDouble(2), x.getString(3), x.getString(4)))
                }
                if (fe.values.any { now - it < 7 * TTL }) cells[o.getString("k")] = Cell(items, fe)
            }
        } catch (e: Throwable) { NovaLog.warn("POI", "Could not read the saved map items: ${e.message}") }
    }

    // ------------------------------------------------------------------ my cameras

    fun userCams(c: Context): List<Item> {
        val out = ArrayList<Item>()
        try {
            val a = JSONArray(Prefs.myCams(c))
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); out.add(Item("camera", o.getDouble("lat"), o.getDouble("lon"), T.t("Camera added by me"), "", true)) }
        } catch (_: Throwable) {}
        return out
    }

    fun addUserCam(c: Context, p: Point) {
        val a = try { JSONArray(Prefs.myCams(c)) } catch (_: Throwable) { JSONArray() }
        a.put(JSONObject().put("lat", p.latitude()).put("lon", p.longitude()).put("ts", System.currentTimeMillis()))
        Prefs.setMyCams(c, a.toString())
        changed()
    }

    // ------------------------------------------------------------------ tap

    private fun hookClick(view: MapView) {
        if (clickHooked === view) return
        clickHooked = view
        try {
            view.mapboxMap.addOnMapClickListener { p ->
                val sc = view.mapboxMap.pixelForCoordinate(p)
                val r = Ui.dp(view.context, 24).toDouble()
                val geo = RenderedQueryGeometry(
                    com.mapbox.maps.ScreenBox(ScreenCoordinate(sc.x - r, sc.y - r), ScreenCoordinate(sc.x + r, sc.y + r))
                )
                view.mapboxMap.queryRenderedFeatures(geo, RenderedQueryOptions(listOf(LAYER), null)) { res ->
                    val f: Feature? = res.value?.firstOrNull()?.queriedFeature?.feature
                    if (f != null) card(view.context, f)
                }
                false
            }
        } catch (e: Throwable) { NovaLog.warn("POI", "Tap handler failed: ${e.message}") }
    }

    private fun card(c: Context, f: Feature) {
        val cat = cats.firstOrNull { it.key == f.getStringProperty("cat") } ?: return
        val pt = f.geometry() as? Point ?: return
        val name = f.getStringProperty("name")?.takeIf { it.isNotEmpty() } ?: T.t(cat.title)
        val hours = f.getStringProperty("hours") ?: ""
        val sb = StringBuilder(T.t(cat.title))
        val me = LocationHub.lastLoc
        if (me != null) sb.append("\n").append(Units.distance(NavEngine.dist(Point.fromLngLat(me.longitude, me.latitude), pt)))
        if (hours.isNotEmpty()) sb.append("\n").append(T.t("Opening hours")).append(": ").append(hours)
        TBuilder(c).setTitle(cat.emoji + "  " + name).setMessage(sb.toString())
            .setNegativeButton("Close", null)
            .setNeutralButton("Share") { _, _ -> Share.place(c, Routing.Place(name, "", pt)) }
            .setPositiveButton("Go there") { _, _ -> onGo?.invoke(Routing.Place(name, T.t(cat.title), pt)) }
            .show()
    }
}
