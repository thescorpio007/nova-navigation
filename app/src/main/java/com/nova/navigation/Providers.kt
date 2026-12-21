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

    private fun order(c: Context): List<String> {
        fun has(p: String) = when (p) {
            Prefs.MAPBOX -> Prefs.mapboxToken(c).isNotEmpty()
            Prefs.TOMTOM -> Prefs.tomtomKey(c).isNotEmpty()
            Prefs.GOOGLE -> Prefs.googleKey(c).isNotEmpty()
            else -> true
        }
        val all = listOf(Prefs.provider(c), Prefs.MAPBOX, Prefs.TOMTOM, Prefs.GOOGLE, Prefs.OSM).distinct()
        return all.filter { has(it) }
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
    fun search(c: Context, q0: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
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
        val out = sorted.map { s ->
            if (near == null) s.p else Routing.Place(s.p.name, "%.1f km".format(Locale.US, s.d) + (if (s.p.detail.isNotEmpty()) " · " + s.p.detail else ""), s.p.point)
        }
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
                    Prefs.MAPBOX -> Routing.search(Prefs.mapboxToken(c), q, near, lang)
                    Prefs.TOMTOM -> TomTomApi.search(Prefs.tomtomKey(c), q, near, lang)
                    Prefs.GOOGLE -> GoogleApi.search(Prefs.googleKey(c), q, near, lang)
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

    fun routes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null, via0: List<Point>? = null): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val via = via0 ?: activeVia
        var fail: Routing.Failure? = null
        val ord = order(c)
        for ((i, p) in ord.withIndex()) {
            val r = try {
                when (p) {
                    Prefs.MAPBOX -> Routing.routes(Prefs.mapboxToken(c), from, to, lang, avoid(c), departAt, "driving-traffic", via)
                    Prefs.TOMTOM -> TomTomApi.routes(Prefs.tomtomKey(c), from, to, lang, avoid(c), via)
                    Prefs.GOOGLE -> GoogleApi.routes(Prefs.googleKey(c), from, to, lang, avoid(c), via)
                    else -> OsmApi.routes(from, to, lang, avoid(c), via)
                }
            } catch (e: Throwable) {
                NovaLog.error("ROUTE", "${name(p)} routing crashed", e)
                null to Routing.Failure("${name(p)} routing failed.")
            }
            if (!r.first.isNullOrEmpty()) {
                if (i > 0) note = "${name(ord[0])} failed, used ${name(p)}"
                return r
            }
            fail = r.second ?: Routing.Failure("No route found.")
            NovaLog.warn("ROUTE", "${name(p)} failed: ${fail.message}")
        }
        return null to (fail ?: Routing.Failure("Routing is not available now."))
    }

    /** Routes from one named provider only (second opinion). Null when that provider has no key or fails. */
    fun routesBy(c: Context, p: String, from: Point, to: Point, lang: String, via: List<Point> = activeVia): List<Routing.RouteInfo>? {
        if (p !in order(c)) return null
        return try {
            when (p) {
                Prefs.MAPBOX -> Routing.routes(Prefs.mapboxToken(c), from, to, lang, avoid(c), null, "driving-traffic", via)
                Prefs.TOMTOM -> TomTomApi.routes(Prefs.tomtomKey(c), from, to, lang, avoid(c), via)
                Prefs.GOOGLE -> GoogleApi.routes(Prefs.googleKey(c), from, to, lang, avoid(c), via)
                else -> OsmApi.routes(from, to, lang, avoid(c), via)
            }.first
        } catch (e: Throwable) { NovaLog.error("ROUTE", "${name(p)} second opinion failed", e); null }
    }

    fun available(c: Context): List<String> = order(c)

    /** Fastest plus useful variants (no toll, shortest, less highway), named and compared with the fastest. Max 4. */
    fun smartRoutes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null, via: List<Point> = emptyList()): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val base = routes(c, from, to, lang, departAt, via)
        if (via.isNotEmpty()) return base
        val list = base.first
        if (list.isNullOrEmpty()) return base
        val token = Prefs.mapboxToken(c)
        val viaMapbox = token.isNotBlank() && order(c).firstOrNull() == Prefs.MAPBOX && note == null
        val all = ArrayList<Routing.RouteInfo>(list)
        var fastest = all.minByOrNull { it.durationS }!!
        var noToll: Routing.RouteInfo? = null
        var lessHw: Routing.RouteInfo? = null
        if (viaMapbox) {
            val a = avoid(c)
            var tollRes: List<Routing.RouteInfo>? = null
            var hwRes: List<Routing.RouteInfo>? = null
            var shortRes: List<Routing.RouteInfo>? = null
            val ts = ArrayList<Thread>()
            if (!a.toll) ts.add(Thread { tollRes = try { Routing.routes(token, from, to, lang, Avoid(true, a.ferry, a.motorway, a.unpaved), departAt).first } catch (_: Throwable) { null } })
            if (!a.motorway) ts.add(Thread { hwRes = try { Routing.routes(token, from, to, lang, Avoid(a.toll, a.ferry, true, a.unpaved), departAt).first } catch (_: Throwable) { null } })
            ts.add(Thread { shortRes = try { Routing.routes(token, from, to, lang, a, null, "driving").first } catch (_: Throwable) { null } })
            ts.forEach { it.start() }
            ts.forEach { try { it.join(20000) } catch (_: Throwable) {} }
            tollRes?.firstOrNull { !it.hasToll }?.let { noToll = it }
            hwRes?.firstOrNull()?.let { lessHw = it }
            shortRes?.let { all.addAll(it) }
            tollRes?.let { all.addAll(it) }
            hwRes?.let { all.addAll(it) }
            // The traffic-free routes carry no traffic time; keep the fastest among the traffic-aware ones.
            fastest = (list + listOfNotNull(noToll, lessHw)).minByOrNull { it.durationS } ?: list[0]
        }
        val kept = ArrayList<Routing.RouteInfo>()
        fun add(r: Routing.RouteInfo?, tag: String) {
            if (r == null || kept.size >= 4) return
            if (kept.any { it === r || Routing.similar(it, r) }) return
            r.tag = tag
            kept.add(r)
        }
        add(fastest, "Fastest")
        if (fastest.hasToll) add(noToll, "No toll")
        val shortest = all.minByOrNull { it.distanceM }
        if (shortest != null && shortest.distanceM < fastest.distanceM - 1000) add(shortest, "Shortest")
        add(lessHw, "Less highway")
        list.forEach { add(it, "Alternative") }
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
        NovaLog.info("ROUTE", "Smart routes: " + kept.joinToString { it.tag })
        return kept to null
    }
}
