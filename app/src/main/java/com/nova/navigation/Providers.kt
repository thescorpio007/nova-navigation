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
        val ord = order(c)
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
            if (r.first != null) {
                if (i > 0) note = "${name(ord[0])} failed, used ${name(p)}"
                return r
            }
            fail = r.second
            NovaLog.warn("SEARCH", "${name(p)} failed: ${fail?.message}")
        }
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
}
