package com.nova.navigation

import android.content.Context
import com.mapbox.common.MapboxOptions
import com.mapbox.common.NetworkRestriction
import com.mapbox.common.TileRegionLoadOptions
import com.mapbox.common.TileStore
import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import com.mapbox.maps.GlyphsRasterizationMode
import com.mapbox.maps.OfflineManager
import com.mapbox.maps.Style
import com.mapbox.maps.StylePackLoadOptions
import com.mapbox.maps.TilesetDescriptorOptions
import com.mapbox.common.Cancelable
import com.mapbox.geojson.Geometry
import com.mapbox.geojson.MultiPolygon
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/** Offline map areas (Mapbox tile store). Map pictures only: routes and search still need internet. */
object OfflineMaps {
    class Area(val id: String, val label: String, val bytes: Long, val stamp: String = "")

    // Nova Lite saves map pictures: day streets, night and satellite with streets
    private val styles = if (NovaFlavor.LITE) listOf(Style.MAPBOX_STREETS, Style.DARK, Style.SATELLITE_STREETS) else listOf(Style.MAPBOX_STREETS, Style.DARK)

    fun box(centre: Point, km: Double): Polygon {
        val dLat = km / 111.0
        val dLon = km / (111.0 * cos(Math.toRadians(centre.latitude())).coerceAtLeast(0.2))
        val w = centre.longitude() - dLon; val e = centre.longitude() + dLon
        val s = centre.latitude() - dLat; val n = centre.latitude() + dLat
        return Polygon.fromLngLats(listOf(listOf(
            Point.fromLngLat(w, s), Point.fromLngLat(e, s), Point.fromLngLat(e, n), Point.fromLngLat(w, n), Point.fromLngLat(w, s)
        )))
    }

    /** Downloads the style and the tiles up to zoom 14 around a point. */
    fun download(c: Context, label: String, centre: Point, km: Double, onProgress: (Int) -> Unit, netMode: String? = null, onDone: (String?) -> Unit) {
        val ts = System.currentTimeMillis()
        val id = "${label.replace('|', ' ')}|${km.toInt()}|$ts"
        val g = box(centre, km)
        val need = packsFor((2 * km) * (2 * km))
        if (!makeRoom(c, need)) { onDone(overQuotaMessage(c, need)); return }
        load(c, id, g, 14, false, onProgress, { h -> h }, netMode) { err ->
            if (err == null) {
                lastId = id
                val ring = g.coordinates()[0]
                addMeta(c, Meta(id, label, "area", 14, ts, ts, ring.minOf { it.longitude() }, ring.minOf { it.latitude() }, ring.maxOf { it.longitude() }, ring.maxOf { it.latitude() }, packsFor((2 * km) * (2 * km))))
                saveGeo(c, ts, g.toJson())
                dedupe(c)
            }
            onDone(err)
        }
    }

    /**
     * Downloads the style packs and the tile region for any shape.
     * acceptExpired false asks the server again for tiles that expired, so an update fetches what changed.
     * onHandle receives the cancel handle once the tile download has started.
     */
    @Volatile var lastId: String = ""

    fun load(
        c: Context, id: String, geometry: Geometry, maxZoom: Int, acceptExpired: Boolean,
        onProgress: (Int) -> Unit, onHandle: (Cancelable) -> Cancelable, netMode: String? = null, onDone: (String?) -> Unit
    ) {
        NetPick.acquire(c, netMode) { err ->
            if (err != null) { onDone(err); return@acquire }
            loadInner(c, id, geometry, maxZoom, acceptExpired, onProgress, onHandle) { e -> NetPick.release(c); onDone(e) }
        }
    }

    /** The raw error means "this Mapbox key cannot serve now": refused, wrong, over its limit or out of tile room. */
    private fun keyBad(e: String?): Boolean =
        e != null && (Keys.isKeyFailure(e) || e.contains("allows only", true) || e.contains("maximum allowed", true) || e.contains("limit", true) || e.contains("quota", true))

    /**
     * Build 176: every Mapbox download runs with the keys of Settings 17.2 in the rotation order. When Mapbox refuses a key
     * (401, 403, 429, limit, no tile room) the key rests and the SAME region continues with the next key (tiles already stored are kept).
     * When every key is refused the download stays recorded as unfinished and Nova tries again by itself later.
     */
    private fun loadInner(
        c: Context, id: String, geometry: Geometry, maxZoom: Int, acceptExpired: Boolean,
        onProgress: (Int) -> Unit, onHandle: (Cancelable) -> Cancelable, onDone: (String?) -> Unit
    ) {
        val tried = HashSet<String>()
        var lastErr: String? = null
        fun next() {
            val ks = Keys.usable(c, Prefs.MAPBOX).ifEmpty { Keys.list(c, Prefs.MAPBOX).map { it.key }.take(1) }
            val key = ks.firstOrNull { it !in tried } ?: (if (tried.isEmpty()) Prefs.mapboxToken(c).takeIf { it.isNotBlank() } else null)
            if (key == null) {
                onDone(if (lastErr == null) "No Mapbox key. Add one in Settings 17.2." else lastErr + " All saved Mapbox keys were refused (${tried.size}); Nova tries again later by itself.")
                return
            }
            tried.add(key)
            val nm = Keys.list(c, Prefs.MAPBOX).firstOrNull { it.key == key }?.name ?: "key"
            runOnce(c, key, id, geometry, maxZoom, acceptExpired, onProgress, onHandle) { err ->
                if (err != null && keyBad(err)) {
                    lastErr = err
                    Keys.markFailed(c, Prefs.MAPBOX, key, err.take(60))
                    val more = Keys.usable(c, Prefs.MAPBOX).any { it !in tried }
                    NovaLog.warn("OFFLINE", "Mapbox $nm refused the download ($err)" + (if (more) ": continuing with the next key" else ": no other key left"))
                    if (more) {
                        val nn = Keys.list(c, Prefs.MAPBOX).firstOrNull { k -> k.key == Keys.usable(c, Prefs.MAPBOX).first { it !in tried } }?.name ?: "next key"
                        try { NovaTiles.notifyPublic(c, "Mapbox $nm refused: continuing with $nn") } catch (_: Throwable) {}
                    }
                    next()
                } else onDone(err)
            }
        }
        next()
    }

    private fun runOnce(
        c: Context, key: String, id: String, geometry: Geometry, maxZoom: Int, acceptExpired: Boolean,
        onProgress: (Int) -> Unit, onHandle: (Cancelable) -> Cancelable, onDone: (String?) -> Unit
    ) {
        try {
            MapboxOptions.accessToken = key
            val manager = OfflineManager()
            val store = TileStore.create()
            val descriptors = styles.map {
                manager.createTilesetDescriptor(TilesetDescriptorOptions.Builder().styleURI(it).minZoom(5.toByte()).maxZoom(maxZoom.toByte()).build())
            }
            var stylesLeft = styles.size
            var failed: String? = null
            fun startRegion() {
                val opts = TileRegionLoadOptions.Builder()
                    .geometry(geometry)
                    .descriptors(descriptors)
                    .acceptExpired(acceptExpired)
                    .networkRestriction(NetworkRestriction.NONE)
                    .build()
                var needN = 0L; var gotN = 0L; var gotB = 0L
                val handle = store.loadTileRegion(id, opts, { p ->
                    needN = p.requiredResourceCount; gotN = p.completedResourceCount; gotB = p.completedResourceSize
                    if (p.requiredResourceCount > 0) onProgress((p.completedResourceCount * 100 / p.requiredResourceCount).toInt())
                }) { res ->
                    if (res.isError) {
                        NovaLog.warn("OFFLINE", "Tile download failed: ${res.error?.message}")
                        onDone(friendly(res.error?.message))
                    } else {
                        NovaLog.info("OFFLINE", "Region saved: ${id.substringBefore('|')} · pieces needed $needN, stored $gotN, real size ${gotB / 1048576} MB")
                        onDone(null)
                    }
                }
                onHandle(handle)
            }
            for (st in styles) {
                manager.loadStylePack(st, StylePackLoadOptions.Builder().glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY).acceptExpired(true).build(), { }) { res ->
                    if (res.isError && failed == null) failed = res.error?.message ?: "style download failed"
                    stylesLeft--
                    if (stylesLeft == 0) {
                        if (failed != null) { NovaLog.warn("OFFLINE", "Style pack failed: $failed"); onDone(friendly(failed)) }
                        else startRegion()
                    }
                }
            }
        } catch (e: Throwable) {
            NovaLog.error("OFFLINE", "Could not start the download", e)
            onDone("The download could not start. See Issues & history.")
        }
    }

    // ---------- Mapbox offline limit ----------

    /** Mapbox allows 750 offline map tiles (tile packs) in total on the account. One pack covers very roughly 100 km2. */
    val QUOTA: Int = if (NovaFlavor.LITE) 1_000_000 else 750   // Nova Lite keeps its own pictures: no Mapbox tile-pack limit
    private const val KM2_PER_PACK = 100.0

    fun packsFor(areaKm2: Double): Int = Math.ceil(areaKm2 / KM2_PER_PACK).toInt().coerceAtLeast(1)

    /** Packs used by the downloads Nova knows about (an estimate; downloads made before build 22 are not counted). */
    fun packsUsed(c: Context): Int = metas(c).filter { it.released == 0L }.sumOf { it.packs }

    /**
     * Build 123: makes room for [need] tiles. When the limit would be passed, the least recently used area is released:
     * its map pictures are removed from Mapbox's store, the record (name, place, size) stays so it can be downloaded again.
     * Saved-route strips and the "around me" area are left to their own rules. Returns true when the download now fits.
     */
    @Synchronized fun makeRoom(c: Context, need: Int, keepId: String = ""): Boolean {
        if (need + packsUsed(c) <= QUOTA) return true
        if (!Prefs.autoFreeMaps(c)) return false
        while (need + packsUsed(c) > QUOTA) {
            val old = metas(c).filter { it.released == 0L && it.id != keepId && !it.name.startsWith("Saved ") && !it.name.contains("(auto)") }
                .minByOrNull { it.updated } ?: return false
            release(c, old)
        }
        return true
    }

    private fun release(c: Context, m: Meta) {
        try { TileStore.create().removeTileRegion(m.id) } catch (e: Throwable) { NovaLog.warn("OFFLINE", "Could not release ${m.name}: ${e.message}") }
        val l = metas(c); l.firstOrNull { it.id == m.id }?.released = System.currentTimeMillis(); saveMetas(c, l)
        NovaLog.info("OFFLINE", "Offline map space was full: released ${m.name} (${m.packs} tiles); the record is kept")
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { T.toast(c, T.t("Offline map space was full. Removed the oldest area to make room") + ": " + m.name + ". " + T.t("It stays in the list; download it again in 10.5."), android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
        }
    }

    fun overQuotaMessage(c: Context, need: Int): String =
        "This needs about $need of the $QUOTA offline map tiles Mapbox allows, and about ${packsUsed(c)} are already used. " +
            "Delete an old area (10.22) or choose a smaller area. Roads-only detail does not save tiles."

    private fun friendly(msg: String?): String {
        val m = msg ?: "unknown"
        return if (m.contains("maximum allowed")) "Mapbox allows only $QUOTA offline map tiles in total and this download does not fit. Delete an old area or choose a smaller one."
        else "The download failed: $m"
    }

    // ---------- records (countries, route areas, areas) ----------

    /** A downloaded region we know about. created is also the name of its saved shape file. */
    class Meta(val id: String, val name: String, val kind: String, val maxZoom: Int, val created: Long, var updated: Long,
               val w: Double, val s: Double, val e: Double, val n: Double, val packs: Int = 0, var released: Long = 0L, var added: Long = 0L)

    fun metas(c: Context): List<Meta> = try {
        val a = JSONArray(Prefs.offlineMeta(c))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Meta(o.getString("id"), o.getString("name"), o.getString("kind"), o.getInt("z"), o.getLong("c"), o.getLong("u"),
                o.getDouble("w"), o.getDouble("s"), o.getDouble("e"), o.getDouble("n"), o.optInt("p", 0), o.optLong("r", 0L), o.optLong("a", 0L))
        }
    } catch (e: Throwable) { emptyList() }

    private fun saveMetas(c: Context, list: List<Meta>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind).put("z", it.maxZoom)
                .put("c", it.created).put("u", it.updated).put("w", it.w).put("s", it.s).put("e", it.e).put("n", it.n).put("p", it.packs).put("r", it.released).put("a", it.added))
        }
        Prefs.setOfflineMeta(c, a.toString())
    }

    @Synchronized fun addMeta(c: Context, m: Meta) = saveMetas(c, metas(c).filter { it.id != m.id } + m)
    @Synchronized fun touchMeta(c: Context, id: String) {
        val l = metas(c); l.firstOrNull { it.id == id }?.updated = System.currentTimeMillis(); saveMetas(c, l)
    }

    private fun geoFile(c: Context, created: Long): File {
        val d = File(c.filesDir, "offline_geo"); d.mkdirs(); return File(d, "$created.json")
    }
    fun geoJsonOf(c: Context, created: Long): String? = try { geoFile(c, created).readText() } catch (_: Throwable) { null }
    private fun saveGeo(c: Context, created: Long, json: String) {
        try { geoFile(c, created).writeText(json) } catch (e: Throwable) { NovaLog.warn("OFFLINE", "Could not save the shape: ${e.message}") }
    }
    private fun readGeometry(c: Context, created: Long): Geometry? = try {
        val t = geoFile(c, created).readText()
        if (JSONObject(t).optString("type") == "MultiPolygon") MultiPolygon.fromJson(t) else Polygon.fromJson(t)
    } catch (e: Throwable) { null }

    // ---------- countries ----------

    class Country(val name: String, val geoJson: String, val w: Double, val s: Double, val e: Double, val n: Double, val areaKm2: Double)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()
    }

    /** Looks a country up on OpenStreetMap (Nominatim) with its border. Runs on a background thread; cb gets (list, error). */
    fun searchCountry(query: String, lang: String, cb: (List<Country>, String?) -> Unit) {
        Thread {
            try {
                val url = "https://nominatim.openstreetmap.org/search?q=${Net.enc(query)}&format=jsonv2&limit=6&featureType=country" +
                    "&polygon_geojson=1&polygon_threshold=0.02&accept-language=$lang"
                val req = Request.Builder().url(url).header("User-Agent", "NovaNavigation/1.0 (offline maps)").build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) { cb(emptyList(), "Search is not available now."); return@Thread }
                    val arr = JSONArray(r.body?.string() ?: "[]")
                    val out = ArrayList<Country>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val g = o.optJSONObject("geojson") ?: continue
                        val type = g.optString("type")
                        if (type != "Polygon" && type != "MultiPolygon") continue
                        if (o.optString("addresstype", o.optString("type")) != "country" && o.optString("type") != "administrative") continue
                        val bb = o.optJSONArray("boundingbox") ?: continue
                        val name = (o.optString("name").ifBlank { o.optString("display_name").substringBefore(",") }).trim()
                        val gj = g.toString()
                        out.add(Country(name, gj, bb.getString(2).toDouble(), bb.getString(0).toDouble(), bb.getString(3).toDouble(), bb.getString(1).toDouble(), areaKm2(gj)))
                    }
                    cb(out, null)
                }
            } catch (e: Throwable) {
                NovaLog.warn("OFFLINE", "Country search failed: ${e.javaClass.simpleName} ${e.message}")
                cb(emptyList(), "No internet connection. Try again.")
            }
        }.start()
    }

    private fun rings(geoJson: String): List<JSONArray> {
        val g = JSONObject(geoJson)
        val co = g.getJSONArray("coordinates")
        val out = ArrayList<JSONArray>()
        if (g.getString("type") == "Polygon") { for (i in 0 until co.length()) out.add(co.getJSONArray(i)) }
        else for (p in 0 until co.length()) { val poly = co.getJSONArray(p); for (i in 0 until poly.length()) out.add(poly.getJSONArray(i)) }
        return out
    }

    /** Land area from the border (outer rings add, holes subtract), flat approximation. */
    fun areaKm2(geoJson: String): Double {
        var total = 0.0
        val g = JSONObject(geoJson)
        val co = g.getJSONArray("coordinates")
        fun ringArea(r: JSONArray): Double {
            var a = 0.0
            for (i in 0 until r.length() - 1) {
                val p = r.getJSONArray(i); val q = r.getJSONArray(i + 1)
                val lat = Math.toRadians((p.getDouble(1) + q.getDouble(1)) / 2)
                val x1 = Math.toRadians(p.getDouble(0)) * cos(lat); val x2 = Math.toRadians(q.getDouble(0)) * cos(lat)
                a += x1 * Math.toRadians(q.getDouble(1)) - x2 * Math.toRadians(p.getDouble(1))
            }
            return abs(a) / 2 * 6371.0 * 6371.0
        }
        fun polyArea(poly: JSONArray): Double {
            var a = ringArea(poly.getJSONArray(0))
            for (i in 1 until poly.length()) a -= ringArea(poly.getJSONArray(i))
            return a
        }
        if (g.getString("type") == "Polygon") total = polyArea(co) else for (p in 0 until co.length()) total += polyArea(co.getJSONArray(p))
        return total
    }

    /** Rough size in bytes of the vector map tiles inside an area, from zoom 5 to maxZoom. A guess, not a promise. */
    fun estimateBytes(areaKm2: Double, centreLat: Double, maxZoom: Int): Long {
        var total = 0.0
        val lat = cos(Math.toRadians(centreLat)).coerceAtLeast(0.2)
        for (z in 5..maxZoom) {
            val tileKm = 40075.0 * lat / 2.0.pow(z)
            val tiles = areaKm2 / (tileKm * tileKm) * 1.15 + 1
            val kb = when { z <= 10 -> 12.0; z == 11 -> 9.0; z == 12 -> 7.0; z == 13 -> 6.0; else -> 5.0 }
            // Nova Lite: three sets of pictures per tile (streets, night, satellite), about 55 KB together
            total += tiles * (if (NovaFlavor.LITE) 55.0 else kb) * 1024
        }
        return (total + (if (NovaFlavor.LITE) 0 else 6_000_000)).toLong()
    }

    fun freeBytes(c: Context): Long = try { c.filesDir.usableSpace } catch (_: Throwable) { Long.MAX_VALUE }

    /** Starts a country download; returns nothing, the handle goes to onHandle. maxZoom 12 = roads, 14 = streets. */
    fun downloadCountry(c: Context, country: Country, maxZoom: Int, onProgress: (Int) -> Unit, onHandle: (Cancelable) -> Cancelable, onDone: (String?) -> Unit): String {
        val ts = System.currentTimeMillis()
        val id = "${country.name.replace('|', ' ')}|z$maxZoom|$ts"
        val geo = try {
            if (JSONObject(country.geoJson).getString("type") == "MultiPolygon") MultiPolygon.fromJson(country.geoJson) else Polygon.fromJson(country.geoJson)
        } catch (e: Throwable) { onDone("The border could not be read."); return id }
        if (!makeRoom(c, packsFor(country.areaKm2))) { onDone(overQuotaMessage(c, packsFor(country.areaKm2))); return id }
        saveGeo(c, ts, country.geoJson)
        // Build 173: written down as unfinished, so Nova continues it by itself if it stops (cancelled by the user = forgotten)
        PendingDl.mapboxAdd(c, id, country.name, maxZoom, ts, country.w, country.s, country.e, country.n, packsFor(country.areaKm2))
        load(c, id, geo, maxZoom, false, onProgress, onHandle) { err ->
            if (err == null) { addMeta(c, Meta(id, country.name, "country", maxZoom, ts, ts, country.w, country.s, country.e, country.n, packsFor(country.areaKm2))); dedupe(c); PendingDl.remove(c, "mb|$id") }
            else if (err.contains("ancel", true)) { try { geoFile(c, ts).delete() } catch (_: Throwable) {}; PendingDl.remove(c, "mb|$id") }
            else NovaLog.info("OFFLINE", "Download of ${country.name} stopped ($err): it will continue by itself on Wi-Fi")
            onDone(err)
        }
        return id
    }

    /** Asks the server for newer tiles of a saved region (expired tiles are fetched again). */
    fun update(c: Context, m: Meta, onProgress: (Int) -> Unit, onHandle: (Cancelable) -> Cancelable, onDone: (String?) -> Unit) {
        val g = readGeometry(c, m.created)
        if (g == null) { onDone("The border could not be read."); return }
        if (m.released > 0L && !makeRoom(c, m.packs, m.id)) { onDone(overQuotaMessage(c, m.packs)); return }
        load(c, m.id, g, m.maxZoom, false, onProgress, onHandle) { err ->
            if (err == null) { touchMeta(c, m.id); val l = metas(c); l.firstOrNull { it.id == m.id }?.released = 0L; saveMetas(c, l) }
            onDone(err)
        }
    }

    /** First country older than 30 days, or null. */
    fun dueForUpdate(c: Context): Meta? {
        val limit = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        return metas(c).firstOrNull { it.kind == "country" && it.released == 0L && it.updated < limit }
    }

    fun forgetMeta(c: Context, id: String) {
        val l = metas(c); l.firstOrNull { it.id == id }?.let { try { geoFile(c, it.created).delete() } catch (_: Throwable) {} }
        saveMetas(c, l.filter { it.id != id })
    }

    // ---------- route area ----------

    private fun distM(a: Point, b: Point): Double {
        val dLat = Math.toRadians(b.latitude() - a.latitude()); val dLon = Math.toRadians(b.longitude() - a.longitude())
        val x = Math.sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude())) * cos(Math.toRadians(b.latitude())) * Math.sin(dLon / 2).pow(2)
        return 6371000.0 * 2 * Math.asin(Math.sqrt(x))
    }

    /** Points along the route about every stepM metres (always includes the end). */
    fun samples(points: List<Point>, stepM: Double): List<Point> {
        if (points.isEmpty()) return emptyList()
        val out = ArrayList<Point>(); out.add(points[0]); var acc = 0.0
        for (i in 1 until points.size) {
            acc += distM(points[i - 1], points[i])
            if (acc >= stepM) { out.add(points[i]); acc = 0.0 }
        }
        if (out.last() !== points.last()) out.add(points.last())
        return out
    }

    /** A strip around the route made of overlapping squares, at most 150 of them. */
    fun corridor(points: List<Point>, halfKm: Double): MultiPolygon {
        var step = halfKm * 1.6 * 1000
        val total = points.zipWithNext { a, b -> distM(a, b) }.sum()
        if (total / step > 150) step = total / 150
        val half = maxOf(halfKm, step / 1000.0 / 1.6)
        val polys = samples(points, step).map { box(it, half).coordinates() }
        return MultiPolygon.fromLngLats(polys)
    }

    fun routeUpdate(c: Context, name: String, points: List<Point>, halfKm: Int, onProgress: (Int) -> Unit, netMode: String? = null, onDone: (String?) -> Unit) {
        val ts = System.currentTimeMillis()
        val id = "${name.replace('|', ' ')}|$halfKm|$ts"
        val g = corridor(points, halfKm.toDouble())
        val routeKm = points.zipWithNext { a, b -> distM(a, b) }.sum() / 1000.0
        val need = packsFor(routeKm * 2.0 * halfKm)
        if (!makeRoom(c, need)) { onDone(overQuotaMessage(c, need)); return }
        load(c, id, g, 14, false, onProgress, { h -> h }, netMode) { err ->
            if (err == null) {
                val all = points
                addMeta(c, Meta(id, name, "route", 14, ts, ts, all.minOf { it.longitude() } - 0.05, all.minOf { it.latitude() } - 0.05, all.maxOf { it.longitude() } + 0.05, all.maxOf { it.latitude() } + 0.05, packsFor(routeKm * 2.0 * halfKm)))
                dedupe(c)
            }
            onDone(err)
        }
    }

    /** 0 = no offline map on this route, 1 = looks current, 2 = changed or old, -1 = could not tell. Needs the network; call off the main thread. */
    fun routeStatus(c: Context, points: List<Point>): Int {
        try {
            val pts = samples(points, 8000.0)
            val covering = metas(c).filter { m -> pts.any { it.longitude() in m.w..m.e && it.latitude() in m.s..m.n } }
            if (covering.isEmpty()) return 0
            val ref = covering.maxOf { it.updated }
            val token = Prefs.mapboxToken(c)
            if (token.isBlank()) return -1
            val pick = if (pts.size <= 12) pts else (0 until 12).map { pts[it * (pts.size - 1) / 11] }
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            var seen = 0
            for (p in pick.distinctBy { tileKey(it) }) {
                val (x, y) = tileXY(p, 12)
                val url = "https://api.mapbox.com/v4/mapbox.mapbox-streets-v8/12/$x/$y.vector.pbf?access_token=$token"
                try {
                    http.newCall(Request.Builder().url(url).head().header("User-Agent", "NovaNavigation").build()).execute().use { r ->
                        val lm = r.header("Last-Modified")
                        if (r.isSuccessful && lm != null) {
                            seen++
                            val t = fmt.parse(lm)?.time ?: 0L
                            if (t > ref) return 2
                        }
                    }
                } catch (_: Throwable) { }
            }
            if (seen > 0) return 1
            // the server gave no dates: fall back to the age of the download (10 days)
            return if (System.currentTimeMillis() - ref > 10L * 24 * 3600 * 1000) 2 else 1
        } catch (e: Throwable) {
            NovaLog.warn("OFFLINE", "Route check failed: ${e.javaClass.simpleName} ${e.message}")
            return -1
        }
    }

    private fun tileKey(p: Point): String { val (x, y) = tileXY(p, 12); return "$x/$y" }

    private fun tileXY(p: Point, z: Int): Pair<Int, Int> {
        val n = 2.0.pow(z)
        val x = floor((p.longitude() + 180.0) / 360.0 * n).toInt()
        val lat = Math.toRadians(p.latitude().coerceIn(-85.0, 85.0))
        val y = floor((1.0 - ln(tan(lat) + 1.0 / cos(lat)) / PI) / 2.0 * n).toInt()
        return Pair(x.coerceIn(0, n.toInt() - 1), y.coerceIn(0, n.toInt() - 1))
    }

    private fun stampText(a: Long, u: Long): String {
        val f = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        if (a <= 0L && u <= 0L) return ""
        val first = if (a > 0L) a else u
        return T.t("Added") + " " + f.format(java.util.Date(first)) + (if (u > 0L && Math.abs(u - first) > 60_000L) " · " + T.t("updated") + " " + f.format(java.util.Date(u)) else "")
    }

    /** Readable name: the saved-route strips are called "Saved <number>"; show the destination instead. */
    private fun readable(c: Context, name: String): String {
        if (!name.startsWith("Saved ")) return name
        return try {
            val sv = SavedRoutes.list(c).firstOrNull { x -> x.id == name.removePrefix("Saved ") }
            if (sv != null) T.t("Saved route") + ": " + sv.destName else name
        } catch (_: Throwable) { name }
    }

    fun list(c: Context, cb: (List<Area>) -> Unit) {
        try {
            TileStore.create().getAllTileRegions { res ->
                val ms = metas(c)
                val out = res.value?.map {
                    val parts = it.id.split("|")
                    val second = parts.getOrNull(1) ?: "?"
                    val detail = if (second.startsWith("z")) (if (second == "z12") "roads" else "streets") else "$second km"
                    val ts = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                    val m = ms.firstOrNull { x -> x.id == it.id }
                    val added = if (m != null && m.added > 0L) m.added else (m?.created ?: ts)
                    val upd = m?.updated ?: ts
                    Area(it.id, "${readable(c, parts.getOrNull(0) ?: it.id)} · $detail", it.completedResourceSize, stampText(added, upd))
                }?.sortedBy { a -> a.label.lowercase() } ?: emptyList()
                cb(out)
            }
        } catch (e: Throwable) {
            NovaLog.error("OFFLINE", "Could not list the areas", e)
            cb(emptyList())
        }
    }

    @Volatile private var dedupeBusy = false

    /**
     * Build 127: the list is checked. Areas with the same name and the same detail (for example "Route to X | 10 km") are duplicates:
     * only the newest is kept, with the date it was first added. Records whose map pictures are gone are dropped.
     * cb gets the number of duplicates removed. Safe to call often.
     */
    fun dedupe(c: Context, cb: (Int) -> Unit = {}) {
        if (dedupeBusy) { cb(0); return }
        dedupeBusy = true
        try {
            TileStore.create().getAllTileRegions { res ->
                var removed = 0
                try {
                    val regs = res.value
                    if (regs != null) {
                        val store = TileStore.create()
                        val groups = HashMap<String, MutableList<String>>()
                        for (r in regs) {
                            val parts = r.id.split("|")
                            groups.getOrPut((parts.getOrNull(0) ?: r.id) + "|" + (parts.getOrNull(1) ?: "")) { ArrayList() }.add(r.id)
                        }
                        val alive = HashSet<String>(regs.map { it.id })
                        synchronized(this@OfflineMaps) {
                            var ms = metas(c)
                            for ((_, ids) in groups) {
                                if (ids.size < 2) continue
                                val sorted = ids.sortedBy { it.split("|").getOrNull(2)?.toLongOrNull() ?: 0L }
                                val keep = sorted.last()
                                var firstAdded = Long.MAX_VALUE
                                for (id in sorted) {
                                    val m = ms.firstOrNull { it.id == id }
                                    val a = if (m != null && m.added > 0L) m.added else (m?.created ?: (id.split("|").getOrNull(2)?.toLongOrNull() ?: Long.MAX_VALUE))
                                    if (a < firstAdded) firstAdded = a
                                }
                                for (id in sorted) {
                                    if (id == keep) continue
                                    try { store.removeTileRegion(id) } catch (e: Throwable) { NovaLog.warn("OFFLINE", "Duplicate not removed: ${e.message}") }
                                    try { ms.firstOrNull { it.id == id }?.let { geoFile(c, it.created).delete() } } catch (_: Throwable) {}
                                    try { SavedRoutes.remapMapId(c, id, keep) } catch (_: Throwable) {}
                                    alive.remove(id)
                                    removed++
                                }
                                ms = ms.filter { m -> m.id == keep || !sorted.contains(m.id) }
                                if (firstAdded != Long.MAX_VALUE) ms.firstOrNull { it.id == keep }?.added = firstAdded
                                NovaLog.info("OFFLINE", "Duplicates of ${keep.substringBefore('|')} (${keep.split("|").getOrNull(1)}) removed: ${sorted.size - 1}")
                            }
                            // records whose map pictures are gone (a released record stays on purpose)
                            val gone = ms.filter { it.released == 0L && !alive.contains(it.id) }
                            if (gone.isNotEmpty()) {
                                NovaLog.info("OFFLINE", "Records without map pictures dropped: ${gone.size}")
                                ms = ms.filter { m -> m.released > 0L || alive.contains(m.id) }
                            }
                            saveMetas(c, ms)
                        }
                    }
                } catch (e: Throwable) {
                    NovaLog.warn("OFFLINE", "Duplicate check failed: ${e.javaClass.simpleName} ${e.message}")
                } finally { dedupeBusy = false }
                cb(removed)
            }
        } catch (e: Throwable) {
            dedupeBusy = false
            NovaLog.warn("OFFLINE", "Duplicate check could not start: ${e.message}")
            cb(0)
        }
    }

    fun remove(c: Context, id: String) {
        try { TileStore.create().removeTileRegion(id); forgetMeta(c, id) } catch (e: Throwable) { NovaLog.error("OFFLINE", "Could not remove the area", e) }
    }
}
