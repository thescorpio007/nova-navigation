package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point

/**
 * Picks the provider for search and routes. The chosen one goes first; if it fails, the others that have a key
 * are tried, and OpenStreetMap (no key) last. The map picture itself is always Mapbox.
 */
/** Roads the driver wants to avoid (Settings 4.1 to 4.4). */
class Avoid(val toll: Boolean, val ferry: Boolean, val motorway: Boolean, val unpaved: Boolean)

object Providers {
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

    fun search(c: Context, q: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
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

    fun routes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        var fail: Routing.Failure? = null
        val ord = order(c)
        for ((i, p) in ord.withIndex()) {
            val r = try {
                when (p) {
                    Prefs.MAPBOX -> Routing.routes(Prefs.mapboxToken(c), from, to, lang, avoid(c), departAt)
                    Prefs.TOMTOM -> TomTomApi.routes(Prefs.tomtomKey(c), from, to, lang, avoid(c))
                    Prefs.GOOGLE -> GoogleApi.routes(Prefs.googleKey(c), from, to, lang, avoid(c))
                    else -> OsmApi.routes(from, to, lang, avoid(c))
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

    /** Fastest plus useful variants (no toll, shortest, less highway), named and compared with the fastest. Max 4. */
    fun smartRoutes(c: Context, from: Point, to: Point, lang: String, departAt: String? = null): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val base = routes(c, from, to, lang, departAt)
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
