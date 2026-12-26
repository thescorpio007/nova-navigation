package com.nova.navigation

import android.content.Context
import com.mapbox.bindgen.Value
import com.mapbox.maps.LayerPosition
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.addLayerAt
import com.mapbox.maps.extension.style.layers.generated.rasterLayer
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.rasterSource

/**
 * Base map choices and the TomTom traffic layers drawn over the Mapbox map.
 * Mapbox styles replace the style; TomTom and OpenStreetMap are raster tiles drawn under
 * the Mapbox layers (kept hidden, so streets, map items and navigation keep working).
 */
object BaseMaps {
    class Base(val id: String, val title: String, val needsTomTom: Boolean = false)

    val bases = listOf(
        Base("auto", "Mapbox Streets (dark at night)"),
        Base("mb_satellite", "Mapbox Satellite"),
        Base("mb_satstreets", "Mapbox Satellite with streets"),
        Base("mb_dark", "Mapbox Dark"),
        Base("tomtom", "TomTom base map (day and night)", true),
        Base("osm", "OpenStreetMap standard (light use only)"),
        Base("nova_test", "Nova offline map (needs a map from 2.10)")
    )

    private const val SRC_BASE = "nova-base-src"
    private const val LYR_BASE = "nova-base-lyr"
    private const val SRC_FLOW = "nova-flow-src"
    private const val LYR_FLOW = "nova-flow-lyr"
    private const val SRC_INC = "nova-inc-src"
    private const val LYR_INC = "nova-inc-lyr"
    private const val SRC_MBT = "nova-mbtraffic-src"
    private const val LYR_MBT = "nova-mbtraffic-lyr"
    private var lastNight = false

    private var hidden: List<String> = emptyList()
    private var rasterActive = false
    private var errors = 0
    private var ttErrors = 0
    private var ttCreditHits = 0
    @Volatile private var ttCut = false
    @Volatile var note: String? = null      // message to show once (a fallback happened)

    fun title(c: Context): String = bases.firstOrNull { it.id == Prefs.baseMap(c) }?.title ?: bases[0].title

    /** Style the map loads first. */
    @Volatile private var novaAuto = false   // the Nova map is shown because there is no internet

    fun styleUri(c: Context, night: Boolean): String {
        novaAuto = false
        val id = Prefs.baseMap(c)
        if (id == "nova_test") return NovaTiles.styleJson(c, night) ?: (if (night) Style.DARK else Style.MAPBOX_STREETS)
        if (id != "mb_satellite" && id != "mb_satstreets" && NovaTiles.offlineSwitch(c)) {
            val st = NovaTiles.styleJson(c, night)
            if (st != null) { novaAuto = true; NovaLog.info("MAP", "No internet: showing the Nova offline map"); return st }
        }
        return when (id) {
            "mb_satellite" -> Style.SATELLITE
            "mb_satstreets" -> Style.SATELLITE_STREETS
            "mb_dark" -> Style.DARK
            else -> if (night) Style.DARK else Style.MAPBOX_STREETS
        }
    }

    /** A short text of the choices, used to see whether the map must be reloaded. */
    fun signature(c: Context, night: Boolean) =
        "${Prefs.baseMap(c)}|$night|${NovaTiles.offlineSwitch(c)}|${NovaTiles.list(c).size}|${Prefs.ttFlow(c)}|${Prefs.ttIncidents(c)}|${Prefs.layerOpacity(c)}|${Prefs.tomtomKey(c).hashCode()}|${Prefs.mbTraffic(c)}|${try { T.resolve(c) } catch (_: Throwable) { "en" }}"

    private fun tomtomBaseUrl(key: String, night: Boolean) =
        "https://api.tomtom.com/map/1/tile/basic/${if (night) "night" else "main"}/{z}/{x}/{y}.png?key=$key"

    private fun flowUrl(c: Context, key: String): String =
        if (Prefs.flowStyle(c) == "slow") "https://api.tomtom.com/traffic/map/4/tile/flow/relative-delay/{z}/{x}/{y}.png?key=$key&thickness=2"
        else "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.png?key=$key&thickness=4"

    private fun incUrl(key: String) = "https://api.tomtom.com/traffic/map/4/tile/incidents/s1/{z}/{x}/{y}.png?key=$key"

    /** Called after every style load, before routes and map items are drawn. */
    fun apply(c: Context, style: Style, night: Boolean) {
        rasterActive = false
        errors = 0
        ttErrors = 0
        ttCreditHits = 0
        ttCut = false
        lastNight = night
        hidden = emptyList()
        if (Prefs.baseMap(c) == "nova_test" || novaAuto) { if (novaAuto) return } else localize(c, style)
        val base = Prefs.baseMap(c)
        val key = Prefs.tomtomKey(c)
        val op = Prefs.layerOpacity(c) / 100.0
        try {
            if (base == "tomtom" || base == "osm") {
                if (base == "tomtom" && key.isEmpty()) {
                    note = "TomTom base map needs the TomTom key (Settings 1.3). Showing Mapbox."
                    NovaLog.warn("MAP", "TomTom base map chosen without a key: using Mapbox")
                } else {
                    val url = if (base == "tomtom") tomtomBaseUrl(key, night) else "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
                    hidden = style.styleLayers.map { it.id }
                    hidden.forEach { style.setStyleLayerProperty(it, "visibility", Value.valueOf("none")) }
                    style.addSource(rasterSource(SRC_BASE) { tiles(listOf(url)); tileSize(256L); maxzoom(19L) })
                    style.addLayerAt(rasterLayer(LYR_BASE, SRC_BASE) {}, 0)
                    rasterActive = true
                    NovaLog.info("MAP", "Base map: " + (if (base == "tomtom") "TomTom" else "OpenStreetMap") + (if (night) " night" else " day"))
                }
            }
            if (Prefs.ttFlow(c) || Prefs.ttIncidents(c)) {
                if (key.isEmpty()) {
                    note = "TomTom traffic layers need the TomTom key (Settings 1.3)."
                } else {
                    if (Prefs.ttFlow(c)) {
                        val fUrl = flowUrl(c, key)
                        val hideZoom = Prefs.flowHideZoom(c)
                        style.addSource(rasterSource(SRC_FLOW) { tiles(listOf(fUrl)); tileSize(256L); maxzoom(22L) })
                        style.addLayer(rasterLayer(LYR_FLOW, SRC_FLOW) { rasterOpacity(op); if (hideZoom) maxZoom(17.0) })
                    }
                    if (Prefs.ttIncidents(c)) {
                        style.addSource(rasterSource(SRC_INC) { tiles(listOf(incUrl(key))); tileSize(256L); maxzoom(18L) })
                        style.addLayer(rasterLayer(LYR_INC, SRC_INC) { rasterOpacity(op) })
                    }
                    NovaLog.info("MAP", "TomTom layers: flow ${Prefs.ttFlow(c)}, incidents ${Prefs.ttIncidents(c)}, opacity ${(op * 100).toInt()}%")
                }
            }
            if (Prefs.mbTraffic(c)) addMapboxTraffic(c, style, op)
        } catch (e: Throwable) {
            NovaLog.error("MAP", "Could not add the base map or layers", e)
            restore(style)
            note = "The chosen map could not be shown. Showing Mapbox."
        }
    }

    /** Mapbox labels follow the app language (English, Arabic, French): name_xx first, the local name when missing. */
    private fun localize(c: Context, style: Style) {
        val lang = try { T.resolve(c) } catch (_: Throwable) { "en" }
        if (lang != "en" && lang != "ar" && lang != "fr") return
        var n = 0
        try {
            for (l in style.styleLayers) {
                if (l.type != "symbol") continue
                val cur = try { style.getStyleLayerProperty(l.id, "text-field").value.toJson() } catch (_: Throwable) { continue }
                if (!cur.contains("name") || cur.contains("housenum") || cur.contains("name_$lang")) continue
                val expr = "[\"coalesce\",[\"get\",\"name_$lang\"],[\"get\",\"name\"]]"
                val v = Value.fromJson(expr)
                if (v.isValue) { style.setStyleLayerProperty(l.id, "text-field", v.value!!); n++ }
            }
            NovaLog.info("MAP", "Map labels in $lang: $n layers")
        } catch (e: Throwable) {
            NovaLog.warn("MAP", "Map language not applied: ${e.message}")
        }
    }

    /** Build 102: Mapbox's own live traffic (vector tiles, no TomTom quota). Slow roads only, or all roads when the flow style is "all". */
    private fun addMapboxTraffic(c: Context, style: Style, op: Double) {
        try {
            val all = Prefs.flowStyle(c) == "all"
            val src = Value.fromJson("{\"type\":\"vector\",\"url\":\"mapbox://mapbox.mapbox-traffic-v1\"}").value
            if (src == null) { NovaLog.warn("MAP", "Mapbox traffic source could not be made"); return }
            style.addStyleSource(SRC_MBT, src)
            val filter = if (all) "" else "\"filter\":[\"in\",[\"get\",\"congestion\"],[\"literal\",[\"moderate\",\"heavy\",\"severe\"]]],"
            val json = "{\"id\":\"$LYR_MBT\",\"type\":\"line\",\"source\":\"$SRC_MBT\",\"source-layer\":\"traffic\",\"minzoom\":8," + filter +
                "\"layout\":{\"line-cap\":\"round\",\"line-join\":\"round\"}," +
                "\"paint\":{\"line-width\":[\"interpolate\",[\"exponential\",1.5],[\"zoom\"],8,1,12,2.5,15,5,18,10]," +
                "\"line-opacity\":$op," +
                "\"line-color\":[\"match\",[\"get\",\"congestion\"],\"moderate\",\"#FFA000\",\"heavy\",\"#E53935\",\"severe\",\"#7B0000\",\"#43A047\"]}}"
            val lyr = Value.fromJson(json).value
            if (lyr == null) { NovaLog.warn("MAP", "Mapbox traffic layer could not be made"); return }
            style.addStyleLayer(lyr, LayerPosition(null, null, null))
            NovaLog.info("MAP", "Mapbox traffic layer on (${if (all) "all roads" else "slow roads only"})")
        } catch (e: Throwable) {
            NovaLog.warn("MAP", "Mapbox traffic layer failed: ${e.message}")
        }
    }

    /** Build 102: the TomTom key ran out: rest it and point the TomTom tile sources at the next key. False when no other key is ready. */
    private fun rotateTomTom(c: Context, style: Style?, why: String): Boolean {
        if (style == null) return false
        Keys.markFailed(c, Prefs.TOMTOM, Prefs.tomtomKey(c), why)
        val next = Keys.usable(c, Prefs.TOMTOM).firstOrNull() ?: return false
        return try {
            fun setTiles(id: String, url: String) {
                if (!style.styleSourceExists(id)) return
                val v = Value.fromJson("[\"$url\"]").value ?: return
                style.setStyleSourceProperty(id, "tiles", v)
            }
            setTiles(SRC_FLOW, flowUrl(c, next))
            setTiles(SRC_INC, incUrl(next))
            if (Prefs.baseMap(c) == "tomtom") setTiles(SRC_BASE, tomtomBaseUrl(next, lastNight))
            ttErrors = 0
            true
        } catch (e: Throwable) { NovaLog.warn("MAP", "Could not point TomTom tiles at the next key: ${e.message}"); false }
    }

    private fun isCredit(msg: String?): Boolean =
        msg != null && (msg.contains("InsufficientFunds", true) || msg.contains("not enough credits", true))

    /** True when the error is a repeat of the TomTom credit error after the layers were already switched off (no log line needed). */
    fun quiet(msg: String?): Boolean = ttCut && isCredit(msg)

    /** Build 101: TomTom says the allowance is used up (HTTP 403 InsufficientFunds, or 429): switch every TomTom layer off at once. */
    private fun cutTomTom(c: Context, style: Style?, why: String) {
        if (ttCut) return
        ttCut = true
        try { Prefs.setTtFlow(c, false); Prefs.setTtIncidents(c, false) } catch (_: Throwable) {}
        val wasBase = Prefs.baseMap(c) == "tomtom"
        if (wasBase) { try { Prefs.setBaseMap(c, "auto") } catch (_: Throwable) {} }
        if (style != null) {
            for (id in listOf(LYR_FLOW, LYR_INC)) { try { if (style.styleLayerExists(id)) style.removeStyleLayer(id) } catch (_: Throwable) {} }
            for (id in listOf(SRC_FLOW, SRC_INC)) { try { if (style.styleSourceExists(id)) style.removeStyleSource(id) } catch (_: Throwable) {} }
            if (wasBase && rasterActive) restore(style)
        }
        NovaLog.warn("MAP", "TomTom allowance used up ($why): TomTom traffic layers" + (if (wasBase) " and base map" else "") + " switched off. Switch them on again in Settings 2.2 and 2.3 when the allowance renews.")
        note = "TomTom allowance used up. TomTom traffic layers are off" + (if (wasBase) " and the base map is back to Mapbox" else "") + " until you switch them on again (Settings 2.2 and 2.3)."
    }

    /** Tile errors from our own sources: TomTom credit errors switch the TomTom layers off; a layer that keeps failing is hidden (no stretched tiles); a failing base map goes back to Mapbox. */
    fun onError(c: Context, sourceId: String?, msg: String?, style: Style?) {
        val ttSrc = sourceId == SRC_FLOW || sourceId == SRC_INC || sourceId == SRC_BASE
        if (isCredit(msg) || (ttSrc && msg != null && msg.contains("status code 429"))) {
            ttCreditHits++
            if (ttCreditHits >= 3) {
                val why = if (isCredit(msg)) "HTTP 403, no credits" else "HTTP 429, too many requests"
                if (rotateTomTom(c, style, why)) ttCreditHits = 0 else cutTomTom(c, style, why)
            }
            return
        }
        if (style == null) return
        if ((sourceId == SRC_FLOW || sourceId == SRC_INC) && !ttCut) {
            ttErrors++
            if (ttErrors == 8) {
                for (id in listOf(LYR_FLOW, LYR_INC)) { try { if (style.styleLayerExists(id)) style.setStyleLayerProperty(id, "visibility", Value.valueOf("none")) } catch (_: Throwable) {} }
                NovaLog.warn("MAP", "TomTom traffic tiles keep failing: layers hidden until the map reloads")
                note = "TomTom traffic could not load (internet or key). Hidden for now."
            }
            return
        }
        if (sourceId != SRC_BASE || !rasterActive) return
        errors++
        if (errors == 6) {
            NovaLog.warn("MAP", "The chosen base map keeps failing: back to Mapbox")
            restore(style)
            note = "The chosen base map did not load (key or internet). Showing Mapbox."
        }
    }

    private fun restore(style: Style) {
        try { if (style.styleLayerExists(LYR_BASE)) style.removeStyleLayer(LYR_BASE) } catch (_: Throwable) {}
        hidden.forEach { try { style.setStyleLayerProperty(it, "visibility", Value.valueOf("visible")) } catch (_: Throwable) {} }
        rasterActive = false
    }

    fun takeNote(): String? { val n = note; note = null; return n }
}
