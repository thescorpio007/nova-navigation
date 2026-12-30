package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.mapbox.geojson.Point
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 160: automatic Nova offline maps on Wi-Fi (never mobile data):
 *  - a map strip around every saved route ("Route <id>"),
 *  - the whole country where the GPS is ("<Country> (auto)"),
 *  - a weekly refresh of every Nova map, the Mapbox areas and the saved trips' maps.
 */
object NovaAuto {
    private const val WEEK = 7L * 24 * 3600 * 1000
    private const val ROUTE_CAP = 150_000_000L
    private const val COUNTRY_CAP = 500_000_000L
    private const val MAX_ROUTE_MAPS = 10
    @Volatile private var running = false
    /** True while a trip or a simulation runs: nothing is downloaded then. */
    @Volatile var tripActive = false

    private fun p(c: Context) = c.getSharedPreferences("nova_auto", Context.MODE_PRIVATE)

    private fun onWifi(c: Context): Boolean = try { UpdateFlow.onWifi(c) } catch (_: Throwable) { false }

    private fun notifyDone(c: Context, text: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("novamap", "Nova offline maps", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(c, "novamap").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(T.t("Nova offline maps")).setContentText(text)
                .setOnlyAlertOnce(true).setTimeoutAfter(10 * 60_000L).build()
            nm.notify(81, n)
        } catch (_: Throwable) {}
    }

    private fun freeOk(c: Context, need: Long): Boolean = try {
        val st = StatFs(NovaTiles.dir(c).path)
        st.availableBytes > need * 2 + 500_000_000L
    } catch (_: Throwable) { true }

    /** Blocking: plans a box and downloads it, trying smaller zoom levels until it fits [cap]. Returns null when saved, else the reason. */
    private fun fetchBox(c: Context, name: String, kind: String, w: Double, s: Double, e: Double, n: Double, topZ: Int, cap: Long,
                          keep: ((Int, Int, Int) -> Boolean)? = null): String? {
        var z = topZ
        var last: String? = "not started"
        while (z >= 10) {
            val latch = CountDownLatch(1)
            var plan: NovaTiles.Plan? = null
            var err: String? = null
            NovaTiles.corridor = keep
            NovaTiles.plan(c, name, kind, w, s, e, n, z, { }) { pl, er -> plan = pl; err = er; latch.countDown() }
            latch.await(20, TimeUnit.MINUTES)
            val pl = plan
            if (pl == null) { last = err ?: "no plan"; if (err?.contains("already running") == true) return last; break }
            if (pl.bytes > cap) { NovaLog.info("NOVAAUTO", "$name at zoom $z is ${NovaTiles.mb(pl.bytes)}, too big; trying a lower zoom"); z--; last = "too big"; continue }
            if (!freeOk(c, pl.bytes)) return "not enough free space for ${NovaTiles.mb(pl.bytes)}"
            val l2 = CountDownLatch(1)
            var res: String? = "x"
            NovaTiles.execute(c, pl, { }) { er -> res = er; l2.countDown() }
            l2.await(3, TimeUnit.HOURS)
            return res
        }
        return last
    }

    // ------------------------------------------------------------ routes

    private fun routeName(id: String) = "Route $id"

    /** A map strip (10 or 15 km around the route) for a saved route. Wi-Fi only, in a thread. */
    fun routeMapAsync(c: Context, id: String, points: List<Point>, destName: String) {
        val app = c.applicationContext
        thread(name = "NovaAutoRoute") {
            try { routeMap(app, id, points, destName) } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Route map failed: ${e.message}") }
        }
    }

    private fun routeMap(c: Context, id: String, points: List<Point>, destName: String) {
        if (!Prefs.novaMapAuto(c) || !Prefs.routeMapStrip(c) || points.size < 2) return
        if (!onWifi(c)) { NovaLog.info("NOVAAUTO", "Route map for $destName waits for Wi-Fi"); return }
        val name = routeName(id)
        if (NovaTiles.list(c).any { it.name == name }) return
        val lonMin = points.minOf { it.longitude() }; val lonMax = points.maxOf { it.longitude() }
        val latMin = points.minOf { it.latitude() }; val latMax = points.maxOf { it.latitude() }
        val m = 3.0
        val dLat = m / 111.0
        val dLon = m / (111.0 * Math.cos(Math.toRadians((latMin + latMax) / 2)).coerceAtLeast(0.2))
        val w = lonMin - dLon; val s = latMin - dLat; val e = lonMax + dLon; val n = latMax + dLat
        // already inside one saved area or country map with street detail?
        if (NovaTiles.list(c).any { it.kind != "route" && it.w <= w && it.s <= s && it.e >= e && it.n >= n && it.maxz >= 15 }) { NovaLog.info("NOVAAUTO", "Route to $destName is already inside a saved Nova map"); return }
        trimRouteMaps(c)
        val err = fetchBox(c, name, "route", w, s, e, n, 15, ROUTE_CAP, corridorOf(points, 2))
        if (err == null) { NovaLog.info("NOVAAUTO", "Route map saved for $destName"); notifyDone(c, T.t("Route map saved") + ": " + destName) }
        else NovaLog.warn("NOVAAUTO", "Route map for $destName not saved: $err")
    }

    /** Build 161: the tiles within [r] tiles (about 1 km each at street level) of the route line: full detail only where you drive. */
    private fun corridorOf(points: List<Point>, r: Int): (Int, Int, Int) -> Boolean {
        val set = HashSet<Long>()
        fun put(z: Int, x: Int, y: Int) { set.add((z.toLong() shl 44) or (x.toLong() shl 22) or y.toLong()) }
        var prev: Point? = null
        for (pt in points) {
            val a = prev
            val steps = if (a == null) 1 else (dist(a, pt) / 400.0).toInt() + 1
            for (i in 1..steps) {
                val lat = if (a == null) pt.latitude() else a.latitude() + (pt.latitude() - a.latitude()) * i / steps
                val lon = if (a == null) pt.longitude() else a.longitude() + (pt.longitude() - a.longitude()) * i / steps
                val tx = NovaTiles.lonTile(lon, 15); val ty = NovaTiles.latTile(lat, 15)
                for (dx in -r..r) for (dy in -r..r) {
                    val x = tx + dx; val y = ty + dy
                    if (x < 0 || y < 0) continue
                    for (z in 10..15) put(z, x shr (15 - z), y shr (15 - z))
                }
            }
            prev = pt
        }
        return { z, x, y -> set.contains((z.toLong() shl 44) or (x.toLong() shl 22) or y.toLong()) }
    }

    private fun dist(a: Point, b: Point): Double {
        val dLat = Math.toRadians(b.latitude() - a.latitude()); val dLon = Math.toRadians(b.longitude() - a.longitude())
        val x = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(b.latitude())) * Math.sin(dLon / 2).let { it * it }
        return 12742000.0 * Math.asin(Math.sqrt(x))
    }

    /** At most [MAX_ROUTE_MAPS] route maps; the oldest goes first. */
    private fun trimRouteMaps(c: Context) {
        val rm = NovaTiles.list(c).filter { it.kind == "route" }.sortedBy { it.updated }
        if (rm.size >= MAX_ROUTE_MAPS) for (m in rm.take(rm.size - MAX_ROUTE_MAPS + 1)) { NovaLog.info("NOVAAUTO", "Removing the oldest route map: ${m.name}"); NovaTiles.delete(c, m) }
    }

    fun removeRouteMap(c: Context, id: String) {
        try { NovaTiles.list(c).firstOrNull { it.name == routeName(id) }?.let { NovaTiles.delete(c, it) } } catch (_: Throwable) {}
    }

    /** Saved routes that have no Nova map yet get it now (Wi-Fi only). */
    fun fillRouteMaps(c: Context) {
        if (!Prefs.novaMapAuto(c) || !Prefs.routeMapStrip(c) || !onWifi(c)) return
        for (it in SavedRoutes.list(c)) {
            if (NovaTiles.list(c).any { m -> m.name == routeName(it.id) }) continue
            val r = SavedRoutes.get(c, it.id) ?: continue
            routeMap(c, it.id, r.points, it.destName)
        }
    }

    // ------------------------------------------------------------ country

    /** The whole country where the GPS is, once, on Wi-Fi. A small notice tells when it is saved. */
    @Volatile var lastErr: String? = null

    fun ensureCountry(c: Context, force: Boolean = false) {
        try {
            if ((!force && !Prefs.novaMapAuto(c)) || !(if (force) RoutePack.netOk(c) else onWifi(c)) || SimNet.any) { lastErr = "the connection is not allowed or the automatic map download is off"; return }
            val now = System.currentTimeMillis()
            if (!force && now - p(c).getLong("country_try", 0L) < 6L * 3600_000L) return
            val code = CountryGuard.home(c, null) ?: run { lastErr = "the country is not known yet (no GPS position)"; return }
            val label = CountryGuard.label(code)
            val name = CountryNames.name(code)
            if (NovaTiles.list(c).any { it.kind == "country" && (it.name == name || CountryNames.isoOf(it.name) == code) }) return
            if (NovaTiles.busy) { lastErr = "another map download is running"; return }
            p(c).edit().putLong("country_try", now).apply()
            NovaLog.info("NOVAAUTO", "No saved Nova map of $label: downloading it")
            val latch = CountDownLatch(1)
            var found: OfflineMaps.Country? = null
            OfflineMaps.searchCountry(label, "en") { l, _ ->
                found = l.firstOrNull { it.name.equals(label, true) } ?: l.firstOrNull()
                latch.countDown()
            }
            latch.await(60, TimeUnit.SECONDS)
            val ct = found ?: run { lastErr = "the country box of $label was not found (the place search did not answer)"; NovaLog.warn("NOVAAUTO", "Country box for $label not found"); return }
            val err = fetchBox(c, name, "country", ct.w, ct.s, ct.e, ct.n, 14, COUNTRY_CAP)
            if (err == null) { lastErr = null; p(c).edit().putLong("country_try", 0L).apply(); NovaLog.info("NOVAAUTO", "Country map saved: $label"); notifyDone(c, T.t("Country map saved") + ": " + CountryNames.mapLabel(name)) }
            else { lastErr = err; NovaLog.warn("NOVAAUTO", "Country map of $label not saved: $err") }
        } catch (e: Throwable) { lastErr = e.message ?: e.javaClass.simpleName; NovaLog.warn("NOVAAUTO", "Country map failed: ${e.message}") }
    }

    /** Build 173: a country map saved at zoom 12 shows only main roads; once, on Wi-Fi, it is made again with street detail (zoom 14, up to 500 MB) and replaces the old one only when complete. */
    fun upgradeCountry(c: Context) {
        try {
            if (!Prefs.novaMapAuto(c) || !onWifi(c) || SimNet.any || NovaTiles.busy || NetHealth.down) return
            val now = System.currentTimeMillis()
            if (now - p(c).getLong("country_up_try", 0L) < 30L * 86_400_000L) return
            val m = NovaTiles.list(c).firstOrNull { it.kind == "country" && it.maxz in 1..12 } ?: return
            if (RoutePack.covers(c, m.w, m.s, m.e, m.n)) { return }
            p(c).edit().putLong("country_up_try", now).apply()
            NovaLog.info("NOVAAUTO", "${m.name} is saved at zoom ${m.maxz} (main roads only): making it again with street detail")
            val err = fetchBox(c, m.name, "country", m.w, m.s, m.e, m.n, 14, COUNTRY_CAP)
            if (err == null) { NovaLog.info("NOVAAUTO", "Country map with street detail saved: ${m.name}"); notifyDone(c, T.t("Country map saved with street detail") + ": " + m.name) }
            else NovaLog.warn("NOVAAUTO", "Country street-detail map not saved: $err")
        } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Country upgrade failed: ${e.message}") }
    }

    // ------------------------------------------------------------ build 161

    /** Nova Lite, once: the Nova maps saved before the Lite vector drawer existed were too coarse; they are removed and come again by themselves (Wi-Fi). */
    fun liteReset(c: Context) {
        try {
            if (!NovaFlavor.LITE || p(c).getBoolean("lite161", false)) return
            val l = NovaTiles.list(c)
            for (m in l) NovaTiles.delete(c, m)
            p(c).edit().putBoolean("lite161", true).putLong("country_try", 0L).apply()
            NovaLog.info("NOVAAUTO", "Lite: ${l.size} old Nova map(s) removed once; they will be downloaded again on Wi-Fi")
        } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Lite reset failed: ${e.message}") }
    }

    /** About 25 km around the phone at full street detail (Wi-Fi only). Made again when the phone moved more than 5 km or after a week. */
    fun ensureAround(c: Context) {
        try {
            if (!Prefs.novaMapAuto(c) || !onWifi(c) || SimNet.any || NovaTiles.busy) return
            val l = LocationHub.lastLoc ?: return
            val name = "Around me (Nova)"
            if (System.currentTimeMillis() - p(c).getLong("around_try", 0L) < 3600_000L) return
            val have = NovaTiles.list(c).firstOrNull { it.name == name }
            val lat0 = Double.fromBits(p(c).getLong("around_lat", 0L)); val lon0 = Double.fromBits(p(c).getLong("around_lon", 0L))
            if (have != null) {
                val moved = dist(Point.fromLngLat(lon0, lat0), Point.fromLngLat(l.longitude, l.latitude))
                if (moved < 5000.0 && System.currentTimeMillis() - have.updated < WEEK) return
            }
            val m = 12.5
            val dLat = m / 111.0
            val dLon = m / (111.0 * Math.cos(Math.toRadians(l.latitude)).coerceAtLeast(0.2))
            NovaLog.info("NOVAAUTO", "Around-me Nova map: downloading 25 km at street level on Wi-Fi")
            p(c).edit().putLong("around_try", System.currentTimeMillis()).apply()
            if (have != null) NovaTiles.delete(c, have)
            val err = fetchBox(c, name, "place", l.longitude - dLon, l.latitude - dLat, l.longitude + dLon, l.latitude + dLat, 15, 150_000_000L)
            if (err == null) {
                p(c).edit().putLong("around_lat", l.latitude.toBits()).putLong("around_lon", l.longitude.toBits()).apply()
                NovaLog.info("NOVAAUTO", "Around-me Nova map saved")
            } else NovaLog.warn("NOVAAUTO", "Around-me Nova map not saved: $err")
        } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Around-me map failed: ${e.message}") }
    }


    /** Build 187, once: the maps made by the old automatic "Around me" are removed. */
    fun removeAround(c: Context) {
        if (p(c).getBoolean("around187", false)) return
        try {
            var n = 0
            for (m in NovaTiles.list(c).filter { it.name == "Around me (Nova)" }) { try { NovaTiles.delete(c, m); n++ } catch (_: Throwable) {} }
            val ids = OfflineMaps.metas(c).filter { it.name == "Around me (auto)" }.map { it.id }
            for (id in ids) { Handler(Looper.getMainLooper()).post { try { OfflineMaps.remove(c, id) } catch (_: Throwable) {} }; n++ }
            try { Prefs.setAutoMapOn(c, false) } catch (_: Throwable) {}
            p(c).edit().putBoolean("around187", true).apply()
            NovaLog.info("NOVAAUTO", "Automatic Around-me maps removed: $n")
        } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Around-me cleanup failed: ${e.message}") }
    }

    @Volatile private var bundleRunning = false
    @Volatile private var watchAt = 0L

    /** Build 187: about every minute while Nova is open, a thread asks where the GPS is; a new country starts its bundle. */
    fun countryWatch(c: Context) {
        val now = System.currentTimeMillis()
        if (now - watchAt < 60_000L) return
        watchAt = now
        val app = c.applicationContext
        thread(name = "NovaCountryWatch") {
            try {
                val code = CountryGuard.home(app, null) ?: return@thread
                val last = p(app).getString("last_country", "") ?: ""
                if (code == last) return@thread
                p(app).edit().putString("last_country", code).putLong("bundle_try_$code", 0L).putLong("country_try", 0L).apply()
                NovaLog.info("NOVAAUTO", "GPS is inside ${CountryNames.name(code)}: checking its country bundle")
                ensureBundle(app)
            } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Country watch failed: ${e.message}") }
        }
    }

    /** Build 187: the country where the GPS is, in this order: routing pack, country map, map items. Wi-Fi only; each part continues by itself. */
    fun ensureBundle(c: Context) {
        if (bundleRunning) return
        try {
            if (!Prefs.novaMapAuto(c) || !onWifi(c) || SimNet.any || NovaTiles.busy || NetHealth.down) return
            val code = CountryGuard.home(c, null) ?: return
            val now = System.currentTimeMillis()
            if (now - p(c).getLong("bundle_try_$code", 0L) < 6L * 3600_000L) return
            bundleRunning = true
            p(c).edit().putLong("bundle_try_$code", now).apply()
            val shown = CountryNames.mapLabel(CountryNames.name(code))
            val loc = LocationHub.lastLoc
            NovaLog.info("NOVAAUTO", "Bundle $code: started (pack, map, items)")
            // 1 of 3: routing pack
            try {
                val idx = if (loc != null) RoutePack.fetchIndex() else null
                val e = if (idx != null) RoutePack.pickFor(idx, code, loc?.longitude, loc?.latitude) else null
                if (e == null) NovaLog.info("NOVAAUTO", "Bundle $code: no routing pack found for this country")
                else if (RoutePack.installed(c).any { it.id == e.id }) NovaLog.info("NOVAAUTO", "Bundle $code: routing pack ${e.name} already saved (1/3)")
                else if (RoutePack.installed(c).none { it.id == e.id }) {
                    val r = RoutePack.download(c, e.id)
                    if (r == null) notifyDone(c, "$shown: " + T.t("routing pack saved") + " (1/3)") else NovaLog.warn("NOVAAUTO", "Bundle: routing pack ${e.name}: $r")
                }
            } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Bundle: routing pack step failed: ${e.message}") }
            // 2 of 3: country map
            try {
                val had = NovaTiles.list(c).any { it.kind == "country" && CountryNames.isoOf(it.name) == code }
                ensureCountry(c)
                if (!had && NovaTiles.list(c).any { it.kind == "country" && CountryNames.isoOf(it.name) == code }) notifyDone(c, "$shown: " + T.t("map saved") + " (2/3)")
            } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Bundle: map step failed: ${e.message}") }
            // 3 of 3: map items for the saved maps
            try {
                if (NovaTiles.list(c).any { it.kind != "route" }) {
                    val r = PoiStore.run(c, false)
                    if (r == null) notifyDone(c, "$shown: " + T.t("map items saved") + " (3/3)") else NovaLog.info("NOVAAUTO", "Bundle: map items: $r")
                }
            } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Bundle: items step failed: ${e.message}") }
            CountryBundle.writeManifest(c, code)
            try { DownloadMirror.run(c) } catch (_: Throwable) {}
            NovaLog.info("NOVAAUTO", "Bundle $code: finished")
        } catch (e: Throwable) { NovaLog.warn("NOVAAUTO", "Country bundle failed: ${e.message}") }
        finally { bundleRunning = false }
    }

    // ------------------------------------------------------------ weekly

    /** Blocking, on Wi-Fi only: everything that is due. Called by the job and while Nova is open. */
    fun weeklyRun(c: Context) {
        if (running) return
        running = true
        try {
            if (SimNet.any || tripActive || FileTransfer.busy.isNotEmpty()) return
            if (!onWifi(c)) return
            // build 202: the run happens at most every 2 hours (it used to start at every start and every network change)
            if (System.currentTimeMillis() - p(c).getLong("weekly_at", 0L) < 2L * 3600 * 1000) return
            NovaLog.info("WEEKLY", "Run started")
            liteReset(c)
            try { SavedRoutes.fillMissing(c) } catch (_: Throwable) {}
            try { fillRouteMaps(c) } catch (_: Throwable) {}
            try { removeAround(c) } catch (_: Throwable) {}
            try { ensureBundle(c) } catch (_: Throwable) {}
            try { upgradeCountry(c) } catch (_: Throwable) {}
            try { NovaTiles.autoUpdateRun(c) } catch (_: Throwable) {}
            try { mapboxWeekly(c) } catch (e: Throwable) { NovaLog.warn("WEEKLY", "Mapbox areas: ${e.message}") }
            p(c).edit().putLong("weekly_at", System.currentTimeMillis()).apply()
            NovaLog.info("WEEKLY", "Run finished")
        } finally { running = false }
    }

    private fun mapboxWeekly(c: Context) {
        if (Prefs.mapboxToken(c).isBlank() || Feature.paused(c, "Weekly Mapbox areas")) return
        val due = OfflineMaps.metas(c).filter { it.released == 0L && System.currentTimeMillis() - it.updated > WEEK && it.name != "Around me (auto)" && AutoGate.allowed(c, "mb:" + it.name, AutoGate.WEEK, 2, it.updated) }
        for (m in due) {
            if (!onWifi(c) || SimNet.any) return
            AutoGate.attempt(c, "mb:" + m.name)
            NovaLog.info("WEEKLY", "Updating the Mapbox area ${m.name}")
            val latch = CountDownLatch(1)
            var res: String? = "x"
            Handler(Looper.getMainLooper()).post {
                try { OfflineMaps.update(c, m, { }, { h -> h }) { err -> res = err; latch.countDown() } }
                catch (e: Throwable) { res = e.message; latch.countDown() }
            }
            latch.await(40, TimeUnit.MINUTES)
            AutoGate.result(c, "mb:" + m.name, res == null)
            if (res == null) Feature.ok(c, "Weekly Mapbox areas") else Feature.fail(c, "Weekly Mapbox areas", (res ?: "").take(60))
            if (res != null) NovaLog.warn("WEEKLY", "Mapbox area ${m.name} stopped: $res") else NovaLog.info("WEEKLY", "Mapbox area ${m.name} updated")
        }
    }

    /** The internet or Wi-Fi came: do what waited (not during a trip). */
    fun onNetwork(c: Context) {
        val app = c.applicationContext
        thread(name = "NovaAutoNet") { try { weeklyRun(app) } catch (_: Throwable) {} }
    }
}
