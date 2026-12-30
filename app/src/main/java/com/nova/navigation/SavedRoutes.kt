package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Saved routes (build 84): every route you start and your usual routes are kept on the phone while it is on Wi-Fi,
 * with a map strip of 2 km each side, so they can be driven later with no data. Files are in the app's own folder
 * (not in the backup). Nothing here throws.
 */
object SavedRoutes {
    const val HALF_KM = 2
    private const val DAY = 24L * 3600 * 1000

    /** Set by the Saved routes screen; the main screen picks it up and shows that route ready to go. */
    @Volatile var pendingStart: String? = null
    /** Build 211: the route was accepted automatically on the car box: start it after a short countdown. */
    @Volatile var pendingAuto = false
    @Volatile private var lastUsualRun = 0L
    private val main = Handler(Looper.getMainLooper())

    class Item(
        val id: String, var destName: String, val destLon: Double, val destLat: Double,
        val fromName: String, val fromLon: Double, val fromLat: Double,
        var created: Long, var kind: String, var mapId: String, var distM: Double, var durS: Double, var provider: String
    ) {
        /** Build 101: the name you gave a route you saved by hand (kind "mine"); empty for the automatic ones. */
        var label: String = ""
        fun title() = label.ifEmpty { destName }
        fun dest() = Point.fromLngLat(destLon, destLat)
        fun from() = Point.fromLngLat(fromLon, fromLat)
    }

    // ---------------------------------------------------------------- network

    fun online(c: Context): Boolean = try {
        if (SimNet.noInternet) false else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = Compat.activeNet(cm)
        val cap = if (n != null) cm.getNetworkCapabilities(n) else null
        cap != null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    } catch (_: Throwable) { true }

    fun onWifi(c: Context): Boolean = try {
        if (SimNet.noInternet || SimNet.noWifi) false else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = Compat.activeNet(cm)
        val cap = if (n != null) cm.getNetworkCapabilities(n) else null
        cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    } catch (_: Throwable) { false }

    // ---------------------------------------------------------------- files

    private fun dir(c: Context): File = File(c.filesDir, "saved_routes").also { it.mkdirs() }
    private fun idxFile(c: Context) = File(dir(c), "index.json")
    private fun routeFile(c: Context, id: String) = File(dir(c), "$id.json")

    @Synchronized fun list(c: Context): List<Item> = try {
        val f = idxFile(c)
        if (!f.exists()) emptyList() else {
            val a = JSONArray(f.readText())
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Item(o.getString("id"), o.getString("dn"), o.getDouble("dx"), o.getDouble("dy"), o.optString("fn", ""), o.getDouble("fx"), o.getDouble("fy"),
                    o.optLong("t", 0L), o.optString("k", "trip"), o.optString("m", ""), o.optDouble("d", 0.0), o.optDouble("s", 0.0), o.optString("p", "")).also { x -> x.label = o.optString("lb", "") }
            }.sortedByDescending { it.created }
        }
    } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Could not read the list: ${e.message}"); emptyList() }

    @Synchronized private fun writeList(c: Context, l: List<Item>) {
        try {
            val a = JSONArray()
            l.forEach {
                a.put(JSONObject().put("id", it.id).put("dn", it.destName).put("dx", it.destLon).put("dy", it.destLat).put("fn", it.fromName)
                    .put("fx", it.fromLon).put("fy", it.fromLat).put("t", it.created).put("k", it.kind).put("m", it.mapId)
                    .put("d", it.distM).put("s", it.durS).put("p", it.provider).put("lb", it.label))
            }
            idxFile(c).writeText(a.toString())
        } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Could not write the list: ${e.message}") }
    }

    fun get(c: Context, id: String): Routing.RouteInfo? = try { fromJson(JSONObject(routeFile(c, id).readText())) } catch (e: Throwable) {
        NovaLog.warn("SAVEDROUTE", "Could not open saved route: ${e.message}"); null
    }

    /** Build 127: a duplicate map strip was removed; routes that pointed to it point to the one that was kept. */
    fun remapMapId(c: Context, from: String, to: String) {
        val l = list(c)
        if (l.none { it.mapId == from }) return
        writeList(c, l.map { x -> if (x.mapId == from) x.also { y -> y.mapId = to } else x })
    }

    fun mapReady(c: Context, it: Item): Boolean = it.mapId.isNotEmpty() && OfflineMaps.metas(c).any { m -> m.id == it.mapId }

    /** Deletes the route, its file and its map strip. */
    fun delete(c: Context, id: String) {
        val l = list(c)
        val it = l.firstOrNull { x -> x.id == id } ?: return
        try { routeFile(c, id).delete() } catch (_: Throwable) {}
        NovaAuto.removeRouteMap(c, id)
        if (it.mapId.isNotEmpty()) main.post { try { OfflineMaps.remove(c, it.mapId) } catch (_: Throwable) {} }
        writeList(c, l.filter { x -> x.id != id })
        NovaLog.info("SAVEDROUTE", "Deleted saved route to ${it.destName}")
    }

    fun oldest(c: Context): Item? = list(c).filter { it.mapId.isNotEmpty() && it.kind != "mine" }.minByOrNull { it.created }

    // ---------------------------------------------------------------- JSON

    private fun strs(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
    private fun ints(a: JSONArray?): List<Int> = if (a == null) emptyList() else (0 until a.length()).map { a.optInt(it) }
    private fun bools(a: JSONArray?): List<Boolean> = if (a == null) emptyList() else (0 until a.length()).map { a.optBoolean(it) }
    private fun r6(v: Double) = Math.round(v * 1e6) / 1e6

    private fun laneJ(l: Routing.Lane) = JSONObject().put("d", JSONArray(l.directions)).put("a", l.active).put("ad", l.activeDir)
    private fun laneP(o: JSONObject) = Routing.Lane(strs(o.optJSONArray("d")), o.optBoolean("a"), o.optString("ad"))
    private fun lanesJ(l: List<Routing.Lane>) = JSONArray().also { a -> l.forEach { a.put(laneJ(it)) } }
    private fun lanesP(a: JSONArray?): List<Routing.Lane> = if (a == null) emptyList() else (0 until a.length()).map { laneP(a.getJSONObject(it)) }

    fun toJson(r: Routing.RouteInfo): JSONObject {
        val pts = JSONArray()
        r.points.forEach { pts.put(r6(it.longitude())); pts.put(r6(it.latitude())) }
        val steps = JSONArray()
        for (s in r.steps) {
            val voice = JSONArray(); s.voice.forEach { voice.put(JSONObject().put("a", it.distanceAlong).put("t", it.text)) }
            val ban = JSONArray()
            s.banners.forEach { ban.put(JSONObject().put("a", it.distanceAlong).put("t", it.text).put("ty", it.type).put("m", it.modifier).put("l", lanesJ(it.lanes))) }
            val inter = JSONArray()
            s.intersections.forEach {
                inter.put(JSONObject().put("b", JSONArray(it.bearings)).put("e", JSONArray(it.entry)).put("i", it.inIdx).put("o", it.outIdx)
                    .put("x", it.lon).put("y", it.lat).put("sg", it.signal).put("tn", it.tunnel))
            }
            steps.put(JSONObject().put("d", s.distance).put("n", s.name).put("ty", s.type).put("m", s.modifier).put("x", s.exit)
                .put("bb", s.bearingBefore).put("ba", s.bearingAfter).put("ds", s.drivingSide).put("v", voice).put("b", ban).put("in", inter)
                .put("r", s.ref).put("to", s.toll).put("du", s.duration).put("tn", s.tunnel))
        }
        val inc = JSONArray(); r.incidents.forEach { inc.put(JSONObject().put("ty", it.type).put("d", it.description).put("i", it.startIdx)) }
        val ls = JSONArray()
        r.laneSecs.forEach {
            ls.put(JSONObject().put("sx", it.start.longitude()).put("sy", it.start.latitude()).put("ex", it.end.longitude()).put("ey", it.end.latitude()).put("l", lanesJ(it.lanes)))
        }
        val tun = JSONArray(); r.tunnelIdx.forEach { tun.put(JSONArray().put(it[0]).put(it[1])) }
        val ms = JSONArray(); r.maxSpeed.forEach { ms.put(it) }
        return JSONObject().put("pts", pts).put("dist", r.distanceM).put("dur", r.durationS).put("typ", r.typicalS ?: JSONObject.NULL)
            .put("steps", steps).put("ms", ms).put("cg", JSONArray(r.congestion)).put("inc", inc).put("ls", ls).put("tun", tun)
            .put("tag", r.tag).put("prov", r.provider)
    }

    fun fromJson(o: JSONObject): Routing.RouteInfo {
        val pa = o.getJSONArray("pts")
        val pts = (0 until pa.length() / 2).map { Point.fromLngLat(pa.getDouble(it * 2), pa.getDouble(it * 2 + 1)) }
        val sa = o.getJSONArray("steps")
        val steps = (0 until sa.length()).map { i ->
            val s = sa.getJSONObject(i)
            val va = s.optJSONArray("v"); val ba = s.optJSONArray("b"); val ia = s.optJSONArray("in")
            Routing.Step(
                s.getDouble("d"), s.optString("n"), s.optString("ty"), s.optString("m"), s.optInt("x"), s.optInt("bb"), s.optInt("ba"), s.optString("ds"),
                if (va == null) emptyList() else (0 until va.length()).map { Routing.Voice(va.getJSONObject(it).getDouble("a"), va.getJSONObject(it).optString("t")) },
                if (ba == null) emptyList() else (0 until ba.length()).map {
                    val b = ba.getJSONObject(it)
                    Routing.Banner(b.getDouble("a"), b.optString("t"), b.optString("ty"), b.optString("m"), lanesP(b.optJSONArray("l")))
                },
                if (ia == null) emptyList() else (0 until ia.length()).map {
                    val n = ia.getJSONObject(it)
                    Routing.Intersection(ints(n.optJSONArray("b")), bools(n.optJSONArray("e")), n.optInt("i"), n.optInt("o"), n.optDouble("x", 0.0), n.optDouble("y", 0.0),
                        n.optBoolean("sg"), n.optBoolean("tn"))
                },
                s.optString("r"), s.optBoolean("to"), s.optDouble("du", 0.0), s.optBoolean("tn")
            )
        }
        val ia = o.optJSONArray("inc")
        val inc = if (ia == null) emptyList() else (0 until ia.length()).map { val x = ia.getJSONObject(it); Routing.Incident(x.optString("ty"), x.optString("d"), x.optInt("i")) }
        val la = o.optJSONArray("ls")
        val laneSecs = if (la == null) emptyList() else (0 until la.length()).map {
            val x = la.getJSONObject(it)
            Routing.LaneSec(Point.fromLngLat(x.getDouble("sx"), x.getDouble("sy")), Point.fromLngLat(x.getDouble("ex"), x.getDouble("ey")), lanesP(x.optJSONArray("l")))
        }
        val ma = o.optJSONArray("ms")
        val ms = if (ma == null) DoubleArray(0) else DoubleArray(ma.length()) { ma.optDouble(it, -1.0) }
        val r = Routing.RouteInfo(pts, o.getDouble("dist"), o.getDouble("dur"), if (o.isNull("typ")) null else o.optDouble("typ"), steps, ms, strs(o.optJSONArray("cg")), inc, laneSecs)
        r.tag = o.optString("tag"); r.provider = o.optString("prov")
        val ta = o.optJSONArray("tun")
        if (ta != null) r.tunnelIdx = (0 until ta.length()).map { val t = ta.getJSONArray(it); intArrayOf(t.getInt(0), t.getInt(1)) }
        return r
    }

    // ---------------------------------------------------------------- saving

    private fun km(a: Point, b: Point) = Routing.distM(a, b) / 1000.0

    /** Saves a route you started (called from the driving screen; Wi-Fi only). Runs in a thread. */
    fun saveAsync(c: Context, r: Routing.RouteInfo, destName: String, dest: Point, fromName: String, kind: String = "trip") {
        thread { try { save(c, r, destName, dest, fromName, kind) } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Save failed: ${e.javaClass.simpleName} ${e.message}") } }
    }

    private fun save(c: Context, r: Routing.RouteInfo, destName: String, dest: Point, fromName: String, kind: String) {
        if (!Prefs.saveRoutes(c)) return
        if (r.points.size < 2) return
        // build 160: the route itself is always kept (it needs no data); its map waits for Wi-Fi
        val from = r.points.first()
        val l = list(c)
        val old = l.firstOrNull { it.kind != "mine" && km(it.dest(), dest) < 0.15 && km(it.from(), from) < 1.5 }
        val id = old?.id ?: System.currentTimeMillis().toString()
        try { routeFile(c, id).writeText(toJson(r).toString()) } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Could not write the route: ${e.message}"); return }
        val item = Item(id, destName, dest.longitude(), dest.latitude(), fromName, from.longitude(), from.latitude(), System.currentTimeMillis(),
            if (old != null && old.kind == "trip") "trip" else kind, old?.mapId ?: "", r.distanceM, r.durationS, r.provider)
        writeList(c, l.filter { it.id != id } + item)
        NovaLog.info("SAVEDROUTE", (if (old != null) "Refreshed" else "Saved") + " route to $destName (${"%.1f".format(Locale.US, r.distanceM / 1000.0)} km, ${r.provider.ifEmpty { "?" }}, ${if (kind == "usual") "usual" else "trip"})")
        ensureMap(c, id)
        try { NovaAuto.routeMapAsync(c, id, r.points, destName) } catch (_: Throwable) {}
    }

    /** Downloads the 2 km strip when the route has none (or its map is gone). Checks the 750-tile limit first. */
    private val mapBusy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun ensureMap(c: Context, id: String) {
        if (!Prefs.routeMapStrip(c)) return   // build 184: a saved trip keeps its directions only; the map strip is saved only when the switch is on
        if (!onWifi(c)) return                // build 160: the map strip is fetched on Wi-Fi only; the route is kept meanwhile
        if (!mapBusy.add(id)) return          // build 94: one download per route at a time
        val item = list(c).firstOrNull { x -> x.id == id } ?: run { mapBusy.remove(id); return }
        if (mapReady(c, item)) { mapBusy.remove(id); return }
        val r = get(c, id) ?: run { mapBusy.remove(id); return }
        val routeKm = item.distM / 1000.0
        val need = OfflineMaps.packsFor(routeKm * 2.0 * HALF_KM)
        if (!OfflineMaps.makeRoom(c, need)) {
            Prefs.setSavedFull(c, true)
            mapBusy.remove(id)
            NovaLog.warn("SAVEDROUTE", "Route to ${item.destName} saved without its map strip: it needs about $need of the ${OfflineMaps.QUOTA} offline tiles and about ${OfflineMaps.packsUsed(c)} are used")
            return
        }
        val name = "Saved $id"
        main.post {
            try {
                OfflineMaps.routeUpdate(c, name, r.points, HALF_KM, { }, "wifi") { err ->
                    mapBusy.remove(id)
                    if (err != null) { NovaLog.warn("SAVEDROUTE", "Map strip for ${item.destName} did not download: $err"); return@routeUpdate }
                    val meta = OfflineMaps.metas(c).firstOrNull { m -> m.name == name }
                    if (meta != null) {
                        writeList(c, list(c).map { x -> if (x.id == id) x.also { y -> y.mapId = meta.id } else x })
                        NovaLog.info("SAVEDROUTE", "Map strip (${HALF_KM} km each side) saved for the route to ${item.destName}")
                    }
                }
            } catch (e: Throwable) { mapBusy.remove(id); NovaLog.warn("SAVEDROUTE", "Map strip failed: ${e.message}") }
        }
    }

    /** Asks (Yes / No, No by default) whether the oldest saved route may be removed to make room. */
    fun askRoom(c: Context, done: () -> Unit) {
        if (!Prefs.savedFull(c)) return
        val o = oldest(c)
        if (o == null) { Prefs.setSavedFull(c, false); return }
        val df = java.text.SimpleDateFormat("d MMM yyyy", Locale.US)
        TBuilder(c).setTitle("Offline map space is full")
            .setMessage(T.t("Mapbox allows only ${OfflineMaps.QUOTA} offline map tiles. To save the maps of the newest routes, remove the oldest saved route") + ": " + o.destName + " (" + df.format(java.util.Date(o.created)) + ")?")
            .setNegativeButton("No") { _, _ -> Prefs.setSavedFull(c, false) }
            .setPositiveButton("Yes") { _, _ ->
                delete(c, o.id)
                Prefs.setSavedFull(c, false)
                thread { try { Thread.sleep(1500); fillMissing(c) } catch (_: Throwable) {} }
                done()
            }
            .setCancelable(false)
            .show()
    }

    /** Routes saved without their map get it now (Wi-Fi only). */
    /** Build 184: removes every map strip of saved routes (and any \"Saved ...\" Mapbox area left without a route). The routes and their directions stay. Returns how many areas were removed. */
    fun removeAllStrips(c: Context): Int {
        var n = 0
        try {
            val ids = HashSet<String>()
            for (it in list(c)) if (it.mapId.isNotEmpty()) ids.add(it.mapId)
            for (m in OfflineMaps.metas(c)) if (m.name.startsWith("Saved ")) ids.add(m.id)
            val novaStrips = try { NovaTiles.list(c).filter { it.kind == "route" || Regex("^Route \\d{8,}$").matches(it.name) } } catch (_: Throwable) { emptyList() }
            for (m in novaStrips) try { NovaTiles.delete(c, m) } catch (_: Throwable) {}
            n = ids.size + novaStrips.size
            writeList(c, list(c).map { x -> x.also { y -> y.mapId = "" } })
            for (id in ids) main.post { try { OfflineMaps.remove(c, id) } catch (_: Throwable) {} }
            Prefs.setSavedFull(c, false)
            NovaLog.info("SAVEDROUTE", "Removed $n map strip(s) of saved routes; the routes and directions are kept")
        } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Removing the map strips failed: ${e.message}") }
        return n
    }

    fun stripCount(c: Context): Int = try { OfflineMaps.metas(c).count { m -> m.name.startsWith("Saved ") } + NovaTiles.list(c).count { it.kind == "route" || Regex("^Route \\d{8,}$").matches(it.name) } } catch (_: Throwable) { 0 }

    fun fillMissing(c: Context) {
        if (!Prefs.saveRoutes(c) || !onWifi(c)) return
        for (it in list(c)) if (!mapReady(c, it)) ensureMap(c, it.id)
        try { NovaAuto.fillRouteMaps(c) } catch (_: Throwable) {}
    }

    /** Usual routes from Home: called from the main screen while no trip runs. At most once an hour. */
    fun refreshUsual(c: Context) {
        if (!Prefs.saveRoutes(c) || !onWifi(c)) return
        val now = System.currentTimeMillis()
        if (now - lastUsualRun < 3600_000L) return
        lastUsualRun = now
        thread {
            try {
                val home = Saved.home(c)?.place()?.point ?: return@thread
                val dests = Recents.usual(c, 3).filter { km(home, it.point) > 1.0 }
                val have = list(c)
                for (d in dests) {
                    val old = have.firstOrNull { it.kind != "mine" && km(it.dest(), d.point) < 0.15 && km(it.from(), home) < 1.5 }
                    if (old != null && now - old.created < DAY && (mapReady(c, old) || !Prefs.routeMapStrip(c))) continue
                    val (rs, fail) = Providers.routes(c, home, d.point, Prefs.voiceLangSpoken(c))
                    val r = rs?.firstOrNull()
                    if (r == null) { NovaLog.warn("SAVEDROUTE", "Usual route to ${d.name} not made: ${fail?.message}"); continue }
                    save(c, r, d.name, d.point, Saved.home(c)?.name ?: "Home", "usual")
                }
                fillMissing(c)
            } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Usual routes failed: ${e.javaClass.simpleName} ${e.message}") }
        }
    }

    // ---------------------------------------------------------------- saved by hand (build 101)

    /** True when this route (same ends, same length) was already saved by hand. */
    fun hasMine(c: Context, r: Routing.RouteInfo, dest: Point): Boolean = try {
        val from = r.points.first()
        list(c).any { it.kind == "mine" && km(it.dest(), dest) < 0.15 && km(it.from(), from) < 1.5 && Math.abs(it.distM - r.distanceM) < 100 }
    } catch (_: Throwable) { false }

    /** Saves the route exactly as it is, under your name. Never replaced by the automatic saves. The map strip is added when on Wi-Fi. */
    @Volatile var lastMineId = ""

    /** Build 121: a trip shared by a room phone is added under its sender's name. */
    fun importShared(c: Context, j: JSONObject, sender: String): Boolean = try {
        val r = fromJson(j.getJSONObject("route"))
        val dest = Point.fromLngLat(j.getDouble("dx"), j.getDouble("dy"))
        val ok = saveMine(c, r, j.optString("label", j.optString("dn")).take(50) + " · " + sender, j.optString("dn"), dest, j.optString("fn"))
        ok
    } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "A shared trip could not be added: ${e.message}"); false }

    fun rawRoute(c: Context, id: String): String? = try { routeFile(c, id).readText() } catch (_: Throwable) { null }

    fun saveMine(c: Context, r: Routing.RouteInfo, label: String, destName: String, dest: Point, fromName: String): Boolean {
        if (r.points.size < 2) return false
        val from = r.points.first()
        val id = "m" + System.currentTimeMillis()
        try { routeFile(c, id).writeText(toJson(r).toString()) } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Could not write the route: ${e.message}"); return false }
        val item = Item(id, destName, dest.longitude(), dest.latitude(), fromName, from.longitude(), from.latitude(), System.currentTimeMillis(), "mine", "", r.distanceM, r.durationS, r.provider)
        item.label = label
        writeList(c, list(c) + item)
        lastMineId = id
        NovaLog.info("SAVEDROUTE", "Saved by hand: $label (${"%.1f".format(Locale.US, r.distanceM / 1000.0)} km)")
        if (onWifi(c)) thread { try { ensureMap(c, id) } catch (e: Throwable) { NovaLog.warn("SAVEDROUTE", "Map strip failed: ${e.message}") } }
        return true
    }

    /** Asks for a name (suggested from the two places) and saves the route by hand. [done] runs after a successful save. */
    fun askSave(c: Context, r: Routing.RouteInfo, fromName: String, destName: String, dest: Point, done: () -> Unit = {}) {
        val et = NEditText(c).apply {
            setText(fromName.ifBlank { T.t("My location") } + " " + T.t("to") + " " + destName)
            setSelectAllOnFocus(true)
            maxLines = 1
        }
        val box = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0) }
        box.addView(et)
        TBuilder(c).setTitle("Save this route")
            .setMessage("Nova keeps this exact path with the cameras, signals and tunnels on it. Start it later from the menu, Saved routes.")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val nm = et.text.toString().trim().ifEmpty { destName }.take(60)
                if (saveMine(c, r, nm, destName, dest, fromName)) { T.toast(c, "Route saved", android.widget.Toast.LENGTH_SHORT).show(); done() }
                else T.toast(c, "The route could not be saved.", android.widget.Toast.LENGTH_LONG).show()
            }
            .show()
    }

    // ---------------------------------------------------------------- offline place search

    /** Known places only (Home, Work, saved places, history, ends of saved routes) whose name or detail has all the typed words. */
    fun knownPlaces(c: Context, q: String): List<Routing.Place> {
        val ws = q.lowercase(Locale.getDefault()).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (ws.isEmpty()) return emptyList()
        val all = ArrayList<Routing.Place>()
        try { all.addAll(Saved.list(c).map { it.place() }) } catch (_: Throwable) {}
        try { all.addAll(Recents.list(c)) } catch (_: Throwable) {}
        try { list(c).forEach { all.add(Routing.Place(it.destName, T.t("Saved route"), it.dest())); if (it.fromName.isNotBlank()) all.add(Routing.Place(it.fromName, T.t("Saved route"), it.from())) } } catch (_: Throwable) {}
        val seen = HashSet<String>()
        return all.filter { p ->
            val t = (p.name + " " + p.detail).lowercase(Locale.getDefault())
            ws.all { t.contains(it) }
        }.filter { seen.add(it.name.lowercase(Locale.getDefault()) + "|" + "%.3f,%.3f".format(Locale.US, it.point.latitude(), it.point.longitude())) }.take(10)
    }
}
