package com.nova.navigation

import android.content.Context
import java.util.Locale
import com.mapbox.geojson.Point

/**
 * Picks the provider for search and routes. The chosen one goes first; if it fails, the others that have a key
 * are tried, and OpenStreetMap (no key) last. The map picture itself is always Mapbox.
 */
/** Roads the driver wants to avoid (Settings 6.1 to 4.4). */
class Avoid(val toll: Boolean, val ferry: Boolean, val motorway: Boolean, val unpaved: Boolean)

object Providers {
    /** Stops still ahead of the car on the trip being driven; rerouting and the checks keep passing them. */
    @Volatile var activeVia: List<Point> = emptyList()

    fun kmBetween(a: Point, b: Point): Double = km(a, b)

    fun avoid(c: Context) = Avoid(Prefs.avoidToll(c), Prefs.avoidFerry(c), Prefs.avoidMotorway(c), !Prefs.allowUnpaved(c))

    @Volatile private var note: String? = null
    fun lastNote(): String? = note

    fun takeNote(): String? { val n = note; note = null; return n }

    fun name(p: String) = when (p) {
        Prefs.MAPBOX -> "Mapbox"; Prefs.TOMTOM -> "TomTom"; Prefs.GOOGLE -> "Google"; else -> "OpenStreetMap"
    }

    fun httpMessage(who: String, code: Int) = when (code) {
        -1 -> "No internet connection. Try again."
        401, 403 -> "$who refused the key (HTTP $code). Check the key and that its services are enabled."
        429 -> "$who limit reached. Try again later."
        else -> "$who is not available now (HTTP $code)."
    }

    @Volatile private var osmDownUntil = 0L

    private fun order(c: Context): List<String> {
        fun has(p: String) = when (p) {
            Prefs.MAPBOX -> Prefs.mapboxToken(c).isNotEmpty()
            Prefs.TOMTOM -> Prefs.tomtomKey(c).isNotEmpty()
            Prefs.GOOGLE -> Prefs.googleKey(c).isNotEmpty()
            else -> true
        }
        val all0 = listOf(Prefs.provider(c), Prefs.MAPBOX, Prefs.TOMTOM, Prefs.GOOGLE, Prefs.OSM).distinct()
        // OpenStreetMap just failed (this device cannot reach it): put it last for 10 minutes instead of losing 8 s on every call
        val all = if (android.os.SystemClock.elapsedRealtime() < osmDownUntil) all0.filter { it != Prefs.OSM } + Prefs.OSM else all0
        val have = all.filter { has(it) }
        // borrowing another phone's slow link: OpenStreetMap is the slowest and the least complete, keep it only as the last resort
        return if (NetShare.borrowing(c) && have.size > 1) have.filter { it != Prefs.OSM } else have
    }

    private fun norm(t: String): String =
        java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private fun words(q: String): List<String> =
        norm(q).split(Regex("[\\s+,;/|]+")).map { it.trim('-', '.', '\'') }.filter { it.isNotEmpty() }

    private fun km(a: Point, b: Point): Double {
        val r = 6371.0
        val dLat = Math.toRadians(b.latitude() - a.latitude()); val dLon = Math.toRadians(b.longitude() - a.longitude())
        val x = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(b.latitude())) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(x))
    }

    /**
     * Word by word: the provider gets the whole text first, then fewer words if it finds little; every result is scored
     * by how many of your words start a word of its name or address (all words first, partial matches after),
     * places you used before rank higher, then the nearest. The distance is shown in km.
     */
    /** Build 84: with no result from the providers (no data), the places Nova already knows are offered. */
    fun search(c: Context, q0: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        // Build 173: no working internet: search the saved maps and the known places at once (no waiting for providers)
        if (!NovaTiles.online(c) && PoiStore.hasData(c) && near != null) {
            val cat = poiWord(q0)
            if (cat != null) {
                val l = try { PoiStore.nearest(c, cat, near) } catch (_: Throwable) { emptyList() }
                if (l.isNotEmpty()) { note = "No internet: the nearest ones from the saved map items"; return l to null }
            }
        }
        if (!NovaTiles.online(c) && (NovaTiles.hasAny(c) || RoutePack.installed(c).isNotEmpty())) {
            val pp = try { RoutePack.search(c, q0, near) } catch (e: Throwable) { NovaLog.warn("OFFSEARCH", "Routing pack search failed: ${e.message}"); emptyList() }
            val mp = pp + (if (pp.size >= 8) emptyList() else try { NovaPlaces.search(c, q0, near) } catch (e: Throwable) { NovaLog.warn("OFFSEARCH", "Failed: ${e.message}"); emptyList() })
            val kn = try { SavedRoutes.knownPlaces(c, q0) } catch (_: Throwable) { emptyList() }
            val both = (kn + mp).distinctBy { norm(it.name) + "|" + "%.3f".format(Locale.US, it.point.latitude()) }
            if (both.isNotEmpty()) { note = "No internet: these places come from your saved maps and saved places"; return both to null }
        }
        val r = searchNet(c, q0, near, lang)
        if (!r.first.isNullOrEmpty()) return r
        if (r.second?.message?.startsWith("No internet") == true && (NovaTiles.hasAny(c) || RoutePack.installed(c).isNotEmpty())) {
            val mp = (try { RoutePack.search(c, q0, near) } catch (_: Throwable) { emptyList() }) + (try { NovaPlaces.search(c, q0, near) } catch (_: Throwable) { emptyList() })
            if (mp.isNotEmpty()) { note = "No internet: these places come from your saved maps"; return mp to null }
        }
        val known = try { SavedRoutes.knownPlaces(c, q0) } catch (_: Throwable) { emptyList() }
        if (known.isEmpty()) return r
        NovaLog.info("SEARCH", "Offline search: ${known.size} known place(s) for the typed text" + (if (SavedRoutes.online(c)) "" else " (no data)"))
        return known to null
    }

    /** Build 176: "petrol station", "mosque", "pharmacy"... typed or spoken (English, Arabic, French) = a kind of map item. */
    private fun poiWord(q: String): String? {
        val t = norm(q)
        fun has(vararg w: String) = w.any { t.contains(norm(it)) }
        return when {
            has("petrol", "gas station", "fuel", "gasoline", "بنزين", "محطة وقود", "station service", "essence") -> "fuel"
            has("mosque", "masjid", "prayer", "مسجد", "جامع", "mosquee") -> "mosque"
            has("hospital", "clinic", "مستشفى", "عيادة", "hopital", "clinique") -> "hospital"
            has("pharmacy", "chemist", "صيدلية", "pharmacie") -> "pharmacy"
            has("supermarket", "سوبر ماركت", "سوبرماركت", "supermarche") -> "market"
            has("atm", "cash machine", "صراف", "distributeur") -> "atm"
            has("parking", "موقف", "باركينج") -> "parking"
            has("garage", "car repair", "mechanic", "كراج", "ورشة", "atelier") -> "garage"
            has("car wash", "غسيل سيارات", "lavage") -> "carwash"
            has("ev charg", "charging station", "شحن") -> "ev"
            has("restaurant", "cafe", "مطعم", "مقهى") -> "food"
            else -> null
        }
    }

    /** The words of a search as one key (used to remember what a phrase led to). */
    internal fun key(q: String): String = words(q).joinToString(" ")

    /** Build 159: the search starts in the country of the GPS (or the country written in the text); other countries only when nothing is found there. */
    private fun searchNet(c: Context, q0: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        val home = try { CountryGuard.home(c, near) } catch (_: Throwable) { null }
        val named = try { CountryGuard.named(q0) } catch (_: Throwable) { null }
        val target = named ?: home
        NovaLog.info("SEARCH", "Country for this search: ${target ?: "not known"}" + (if (named != null) " (written in the search)" else if (home != null) " (${CountryGuard.lastSource})" else ""))
        CountryGuard.tl.set(target)
        try {
            val r = searchNetCore(c, q0, near, lang)
            if (target != null && r.first.isNullOrEmpty()) {
                CountryGuard.tl.set(null)
                val r2 = searchNetCore(c, q0, near, lang)
                if (!r2.first.isNullOrEmpty()) {
                    note = "Nothing found in ${CountryGuard.label(target)}; these are from other countries"
                    NovaLog.info("SEARCH", "Nothing in $target: ${r2.first?.size} result(s) from other countries")
                    return r2
                }
            }
            return r
        } finally { CountryGuard.tl.remove() }
    }

    private fun searchNetCore(c: Context, q0: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        val ws = words(q0)
        val q = ws.joinToString(" ").ifEmpty { q0.trim() }
        var res = searchOnce(c, q, near, lang)
        if (ws.size < 2) return rank(c, res, ws, near)
        val all = LinkedHashMap<String, Routing.Place>()
        res.first?.forEach { all["${it.name}|${"%.4f".format(Locale.US, it.point.latitude())}"] = it }
        val matching = all.values.count { w -> val t = norm(w.name + " " + w.detail); ws.all { x -> t.split(Regex("[^\\p{L}\\p{N}]+")).any { it.startsWith(x) } } }
        if (matching < 3) {
            for (n in ws.size - 1 downTo 1) {
                val r = searchOnce(c, ws.take(n).joinToString(" "), near, lang)
                r.first?.forEach { all.putIfAbsent("${it.name}|${"%.4f".format(Locale.US, it.point.latitude())}", it) }
                if (res.first == null) res = r
            }
        }
        if (all.isEmpty()) return res
        return rank(c, all.values.toList() to null, ws, near)
    }

    private fun rank(c: Context, r: Pair<List<Routing.Place>?, Routing.Failure?>, ws: List<String>, near: Point?): Pair<List<Routing.Place>?, Routing.Failure?> {
        val list = r.first ?: return r
        if (list.isEmpty()) return r
        val used = try { (Recents.list(c) + Saved.list(c).map { it.place() }).map { norm(it.name) }.toSet() } catch (_: Throwable) { emptySet() }
        class S(val p: Routing.Place, val score: Int, val d: Double, val used: Boolean)
        val scored = list.map { p ->
            val toks = norm(p.name + " " + p.detail).split(Regex("[^\\p{L}\\p{N}]+"))
            val sc = ws.count { x -> toks.any { it.startsWith(x) } }
            S(p, sc, if (near != null) km(near, p.point) else 0.0, norm(p.name) in used)
        }
        val sorted = scored.sortedWith(compareByDescending<S> { it.score }.thenByDescending { it.used }.thenBy { it.d })
        var out = sorted.map { s ->
            if (near == null) s.p else Routing.Place(s.p.name, "%.1f km".format(Locale.US, s.d) + (if (s.p.detail.isNotEmpty()) " · " + s.p.detail else ""), s.p.point)
        }
        // Build 159: places you chose before for the same words come first
        try {
            val learned = VoiceLearn.forPhrase(c, ws.joinToString(" ")).take(3)
            if (learned.isNotEmpty()) {
                val front = ArrayList<Routing.Place>()
                val rest = out.toMutableList()
                for (e in learned) {
                    val i = rest.indexOfFirst { km(it.point, Point.fromLngLat(e.lon, e.lat)) < 0.15 }
                    if (i >= 0) front.add(rest.removeAt(i)) else front.add(Routing.Place(e.name, "★ " + e.detail, Point.fromLngLat(e.lon, e.lat)))
                }
                out = front + rest
            }
        } catch (_: Throwable) {}
        NovaLog.info("SEARCH", "Ranked ${out.size} results for ${ws.joinToString(" ")}: best matches ${scored.count { it.score == ws.size }}")
        return out to null
    }

    private fun searchOnce(c: Context, q: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        var fail: Routing.Failure? = null
        var empty: Pair<List<Routing.Place>?, Routing.Failure?>? = null
        val base = order(c)
        // Names of places (clinics, hospitals, buildings, shops) go to Google first when there is a key; addresses
        // (anything with a number) keep the chosen order.
        val ord = if (Prefs.GOOGLE in base && !q.any { it.isDigit() }) listOf(Prefs.GOOGLE) + base.filter { it != Prefs.GOOGLE } else base
        for ((i, p) in ord.withIndex()) {
            val r = try {
                when (p) {
                    Prefs.MAPBOX -> Keys.withKeys(c, Prefs.MAPBOX) { k -> Routing.search(k, q, near, lang) }
                    Prefs.TOMTOM -> Keys.withKeys(c, Prefs.TOMTOM) { k -> TomTomApi.search(k, q, near, lang) }
                    Prefs.GOOGLE -> Keys.withKeys(c, Prefs.GOOGLE) { k -> GoogleApi.search(k, q, near, lang) }
                    else -> OsmApi.search(q, near, lang)
                }
            } catch (e: Throwable) {
                NovaLog.error("SEARCH", "${name(p)} search crashed", e)
                null to Routing.Failure("${name(p)} search failed.")
            }
            if (!r.first.isNullOrEmpty()) {
                if (i > 0) note = "${name(ord[0])} found nothing, used ${name(p)}"
                return r
            }
            if (r.first != null) {
                // an empty answer is not an error, but the next provider may know the place
                empty = r
                NovaLog.info("SEARCH", "${name(p)} found nothing for the query")
                continue
            }
            fail = r.second
            NovaLog.warn("SEARCH", "${name(p)} failed: ${fail?.message}")
        }
        empty?.let { return it }
        return null to (fail ?: Routing.Failure("Search is not available now."))
    }

    fun routes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null, via0: List<Point>? = null, only: List<String>? = null, quick: Boolean = false): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val via = via0 ?: activeVia
        // Build 173: no internet (Android says so, or Nova's own check found it down): Nova makes the route from the saved maps
        val noNet = !NovaTiles.online(c)
        // build 213: no internet and time to wait (not a quick reroute): the linked device plans the route over Bluetooth
        if (noNet && !quick && BtService.hasPeer()) {
            val pl = try { BtService.planViaPhone(from, to, via, lang) } catch (_: Throwable) { null }
            if (!pl.isNullOrEmpty()) { note = "Routes planned by the linked device over Bluetooth"; return pl to null }
        }
        if (via.isEmpty() && noNet && (NovaTiles.hasAny(c) || RoutePack.installed(c).isNotEmpty())) {
            NovaLog.info("ROUTE", "No working internet: routing offline from the saved maps")
            val o = NovaRouter.routes(c, from, to, lang, avoid(c), quick)
            if (!o.first.isNullOrEmpty()) { note = "No internet: these routes are made by Nova from the saved map (no live traffic)"; return o }
            NovaLog.warn("ROUTE", "Offline route not made: ${o.second?.message}")
            return o
        }
        var fail: Routing.Failure? = null
        var netFail = false
        val ord = only ?: order(c)
        for ((i, p) in ord.withIndex()) {
            val r = try {
                when (p) {
                    Prefs.MAPBOX -> Keys.withKeys(c, Prefs.MAPBOX) { k -> Routing.routes(k, from, to, lang, avoid(c), departAt, "driving-traffic", via) }
                    Prefs.TOMTOM -> Keys.withKeys(c, Prefs.TOMTOM) { k -> TomTomApi.routes(k, from, to, lang, avoid(c), via) }
                    Prefs.GOOGLE -> Keys.withKeys(c, Prefs.GOOGLE) { k -> GoogleApi.routes(k, from, to, lang, avoid(c), via) }
                    else -> OsmApi.routes(from, to, lang, avoid(c), via)
                }
            } catch (e: Throwable) {
                NovaLog.error("ROUTE", "${name(p)} routing crashed", e)
                null to Routing.Failure("${name(p)} routing failed.")
            }
            if (!r.first.isNullOrEmpty()) {
                r.first?.forEach { if (it.provider.isEmpty()) it.provider = p }
                if (i > 0) note = "${name(ord[0])} failed, used ${name(p)}"
                return r
            }
            fail = r.second ?: Routing.Failure("No route found.")
            if (fail.message.startsWith("No internet")) netFail = true
            NovaLog.warn("ROUTE", "${name(p)} failed: ${fail.message}")
            // build 213: nothing could be reached: Nova marks the internet as down and stops asking the other providers
            if (netFail) { try { NetHealth.fail(c) } catch (_: Throwable) {}; NovaLog.info("ROUTE", "No internet: the other providers are not tried, offline routing next"); break }
            if (p == Prefs.OSM && ord.size > 1) osmDownUntil = android.os.SystemClock.elapsedRealtime() + 600_000L
        }
        // Build 173: every provider failed because nothing could be reached: try the saved maps whatever Android says
        if (via.isEmpty() && netFail && (NovaTiles.hasAny(c) || RoutePack.installed(c).isNotEmpty())) {
            NovaLog.info("ROUTE", "Providers could not be reached: routing offline from the saved maps")
            val o = NovaRouter.routes(c, from, to, lang, avoid(c))
            if (!o.first.isNullOrEmpty()) { note = "No internet: these routes are made by Nova from the saved map (no live traffic)"; return o }
            NovaLog.warn("ROUTE", "Offline route not made: ${o.second?.message}")
        }
        return null to (fail ?: Routing.Failure("Routing is not available now."))
    }

    /** Routes from one named provider only (second opinion). Null when that provider has no key or fails. */
    fun routesBy(c: Context, p: String, from: Point, to: Point, lang: String, via: List<Point> = activeVia): List<Routing.RouteInfo>? {
        if (p !in order(c)) return null
        return try {
            when (p) {
                Prefs.MAPBOX -> Keys.withKeys(c, Prefs.MAPBOX) { k -> Routing.routes(k, from, to, lang, avoid(c), null, "driving-traffic", via) }
                Prefs.TOMTOM -> Keys.withKeys(c, Prefs.TOMTOM) { k -> TomTomApi.routes(k, from, to, lang, avoid(c), via) }
                Prefs.GOOGLE -> Keys.withKeys(c, Prefs.GOOGLE) { k -> GoogleApi.routes(k, from, to, lang, avoid(c), via) }
                else -> OsmApi.routes(from, to, lang, avoid(c), via)
            }.first?.also { l -> l.forEach { if (it.provider.isEmpty()) it.provider = p } }
        } catch (e: Throwable) { NovaLog.error("ROUTE", "${name(p)} second opinion failed", e); null }
    }

    fun available(c: Context): List<String> = order(c)

    /** Removes the "arrived" and "head" steps a provider adds at a hidden via point, so the trip does not announce a stop. */
    private fun silenceVia(r: Routing.RouteInfo): Routing.RouteInfo {
        val last = r.steps.size - 1
        val st = ArrayList<Routing.Step>()
        r.steps.forEachIndexed { i, s ->
            when {
                i in 1 until last && s.type == "arrive" -> {}
                i in 1 until last && s.type == "depart" ->
                    st.add(Routing.Step(s.distance, s.name, "continue", "straight", 0, s.bearingBefore, s.bearingAfter, s.drivingSide, emptyList(), emptyList(), s.intersections, s.ref, s.toll, s.duration, s.tunnel))
                else -> st.add(s)
            }
        }
        return Routing.RouteInfo(r.points, r.distanceM, r.durationS, r.typicalS, st, r.maxSpeed, r.congestion, r.incidents, r.laneSecs).also { it.raw = null; it.tunnelIdx = r.tunnelIdx; it.provider = r.provider }
    }

    /** Four hidden points beside the middle of the route (two distances, both sides) that force other roads. */
    private fun corridorVias(r: Routing.RouteInfo): List<Point> {
        val pts = r.points
        if (pts.size < 10) return emptyList()
        val cum = DoubleArray(pts.size)
        var tot = 0.0
        for (i in 1 until pts.size) { tot += Routing.distM(pts[i - 1], pts[i]); cum[i] = tot }
        if (tot < 4000) return emptyList()
        val k = cum.indexOfFirst { it >= tot / 2 }.coerceIn(1, pts.size - 2)
        val a = pts[k - 1]; val b = pts[k + 1]; val m = pts[k]
        val brg = Math.atan2((b.longitude() - a.longitude()) * Math.cos(Math.toRadians(a.latitude())), b.latitude() - a.latitude())
        val base = (tot * 0.12).coerceIn(1500.0, 7000.0)
        val ang = brg + Math.PI / 2
        val out = ArrayList<Point>()
        for (mult in listOf(1.0, 2.0)) for (side in listOf(-1.0, 1.0)) {
            val d = base * mult * side
            out.add(Point.fromLngLat(m.longitude() + d * Math.sin(ang) / (111320.0 * Math.cos(Math.toRadians(m.latitude()))), m.latitude() + d * Math.cos(ang) / 111320.0))
        }
        return out
    }

    /**
     * Fastest plus more routes: variants (no toll, shortest, less highway), routes from every other provider that is
     * switched on, and routes forced through other roads. Settings 6.11 to 6.17 choose the number and the sources.
     */
    fun smartRoutes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null, via: List<Point> = emptyList()): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val slowLink = NetShare.borrowing(c)
        val max = Prefs.routeMax(c).coerceIn(1, 8)
        val on = order(c).filter { Prefs.routeSrc(c, it) }.ifEmpty { order(c) }.let { if (slowLink && it.size > 1) it.take(1) else it }
        val base = routes(c, from, to, lang, departAt, via, on)
        if (via.isNotEmpty()) return base.first?.let { it.take(max) to null } ?: base
        val list = base.first
        if (list.isNullOrEmpty()) return base
        if (list[0].provider == "nova") return list.take(max) to null
        val token = Prefs.mapboxToken(c)
        val viaMapbox = Prefs.routeVariants(c) && token.isNotBlank() && on.firstOrNull() == Prefs.MAPBOX && note == null
        val all = ArrayList<Routing.RouteInfo>(list)
        var fastest = all.minByOrNull { it.durationS }!!
        var noToll: Routing.RouteInfo? = null
        var lessHw: Routing.RouteInfo? = null
        val pooled = java.util.Collections.synchronizedList(ArrayList<Pair<String, Routing.RouteInfo>>())
        val corr = java.util.Collections.synchronizedList(ArrayList<Routing.RouteInfo>())
        var tollRes: List<Routing.RouteInfo>? = null
        var hwRes: List<Routing.RouteInfo>? = null
        var shortRes: List<Routing.RouteInfo>? = null
        val a = avoid(c)
        val ts = ArrayList<Thread>()
        if (max > 1 && viaMapbox && !slowLink) {
            if (!a.toll) ts.add(Thread { tollRes = try { Routing.routes(token, from, to, lang, Avoid(true, a.ferry, a.motorway, a.unpaved), departAt).first } catch (_: Throwable) { null } })
            if (!a.motorway) ts.add(Thread { hwRes = try { Routing.routes(token, from, to, lang, Avoid(a.toll, a.ferry, true, a.unpaved), departAt).first } catch (_: Throwable) { null } })
            ts.add(Thread { shortRes = try { Routing.routes(token, from, to, lang, a, null, "driving").first } catch (_: Throwable) { null } })
        }
        if (max > 1 && departAt == null && !slowLink) {
            for (p in on.drop(1)) ts.add(Thread {
                val r = routesBy(c, p, from, to, lang, emptyList())
                r?.forEach { if (it.provider.isEmpty()) it.provider = p; pooled.add(p to it) }
            })
            if (Prefs.routeCorridors(c)) {
                val useMapbox = token.isNotBlank() && Prefs.MAPBOX in on
                val cp = if (useMapbox) Prefs.MAPBOX else on.first()
                for (v in corridorVias(fastest)) ts.add(Thread {
                    try {
                        val r = if (useMapbox) Routing.routes(token, from, to, lang, a, null, "driving-traffic", listOf(v)).first
                                else routesBy(c, cp, from, to, lang, listOf(v))
                        r?.firstOrNull()?.let { corr.add(silenceVia(it)) }
                    } catch (_: Throwable) {}
                })
            }
        }
        // build 201: at most 4 route requests at the same time (14 at once timed out on the link)
        val gate = java.util.concurrent.Semaphore(4)
        val gated = ts.map { t0 -> Thread { try { gate.acquire() } catch (_: Throwable) {}; try { t0.run() } finally { gate.release() } } }
        gated.forEach { it.start() }
        gated.forEach { try { it.join(30000) } catch (_: Throwable) {} }
        if (viaMapbox) {
            tollRes?.firstOrNull { !it.hasToll }?.let { noToll = it }
            hwRes?.firstOrNull()?.let { lessHw = it }
            shortRes?.let { all.addAll(it) }
            tollRes?.let { all.addAll(it) }
            hwRes?.let { all.addAll(it) }
            // The traffic-free routes carry no traffic time; keep the fastest among the traffic-aware ones.
            fastest = (list + listOfNotNull(noToll, lessHw)).minByOrNull { it.durationS } ?: list[0]
        }
        // Build 172: "Fastest" is the quickest route of ALL providers, not only of the first one that answered
        run {
            val cand = ArrayList<Routing.RouteInfo>()
            synchronized(pooled) { pooled.forEach { cand.add(it.second) } }
            synchronized(corr) { cand.addAll(corr) }
            val q = cand.minByOrNull { it.durationS }
            if (q != null && q.durationS < fastest.durationS - 30) {
                NovaLog.info("ROUTE", "Fastest is ${if (q.provider.isEmpty()) "another provider" else name(q.provider)}: ${Math.round(q.durationS / 60.0)} min instead of ${Math.round(fastest.durationS / 60.0)} min")
                fastest = q
            }
        }
        val kept = ArrayList<Routing.RouteInfo>()
        fun add(r: Routing.RouteInfo?, tag: String) {
            if (r == null || kept.size >= max) return
            if (kept.any { it === r || Routing.similar(it, r) }) return
            r.tag = tag
            kept.add(r)
        }
        add(fastest, "Fastest")
        if (viaMapbox) {
            if (fastest.hasToll) add(noToll, "No toll")
            val shortest = all.minByOrNull { it.distanceM }
            if (shortest != null && shortest.distanceM < fastest.distanceM - 1000) add(shortest, "Shortest")
            add(lessHw, "Less highway")
        }
        list.forEach { add(it, "Alternative") }
        synchronized(pooled) { pooled.sortedBy { it.second.durationS } }.forEach { (p, r) -> add(r, "${name(p)} route") }
        var n = 0
        synchronized(corr) { corr.filter { it.durationS <= fastest.durationS * 1.25 && it.distanceM <= fastest.distanceM * 1.35 }.sortedBy { it.durationS } }
            .forEach { r -> val before = kept.size; add(r, if (n == 0) "Other road" else "Other road ${n + 1}"); if (kept.size > before) n++ }
        // fastest first, then by time
        val first = kept.firstOrNull()
        if (first != null) { kept.remove(first); kept.sortBy { it.durationS }; kept.add(0, first) }
        kept.forEach { r ->
            val dm = Math.round((r.durationS - fastest.durationS) / 60.0).toInt()
            val dk = (r.distanceM - fastest.distanceM) / 1000.0
            val parts = ArrayList<String>()
            if (r !== fastest) {
                parts.add(if (dm > 0) "+$dm min" else if (dm < 0) "−${-dm} min" else "same time")
                if (Math.abs(dk) >= 1.0) parts.add(String.format(java.util.Locale.US, "%s%.0f km", if (dk > 0) "+" else "−", Math.abs(dk)))
            }
            r.delta = parts.joinToString(", ")
        }
        NovaLog.info("ROUTE", "Smart routes (max $max, sources ${on.joinToString { name(it) }}): " + kept.joinToString { it.tag } + "; pooled ${pooled.size}, corridors ${corr.size}")
        return kept to null
    }
}
