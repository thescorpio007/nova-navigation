package com.nova.navigation

import android.content.Context
import com.mapbox.bindgen.Value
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
        Base("osm", "OpenStreetMap standard (light use only)")
    )

    private const val SRC_BASE = "nova-base-src"
    private const val LYR_BASE = "nova-base-lyr"
    private const val SRC_FLOW = "nova-flow-src"
    private const val LYR_FLOW = "nova-flow-lyr"
    private const val SRC_INC = "nova-inc-src"
    private const val LYR_INC = "nova-inc-lyr"

    private var hidden: List<String> = emptyList()
    private var rasterActive = false
    private var errors = 0
    @Volatile var note: String? = null      // message to show once (a fallback happened)

    fun title(c: Context): String = bases.firstOrNull { it.id == Prefs.baseMap(c) }?.title ?: bases[0].title

    /** Style the map loads first. */
    fun styleUri(c: Context, night: Boolean): String = when (Prefs.baseMap(c)) {
        "mb_satellite" -> Style.SATELLITE
        "mb_satstreets" -> Style.SATELLITE_STREETS
        "mb_dark" -> Style.DARK
        else -> if (night) Style.DARK else Style.MAPBOX_STREETS
    }

    /** A short text of the choices, used to see whether the map must be reloaded. */
    fun signature(c: Context, night: Boolean) =
        "${Prefs.baseMap(c)}|$night|${Prefs.ttFlow(c)}|${Prefs.ttIncidents(c)}|${Prefs.layerOpacity(c)}|${Prefs.tomtomKey(c).isNotEmpty()}|${try { T.resolve(c) } catch (_: Throwable) { "en" }}"

    private fun tomtomBaseUrl(key: String, night: Boolean) =
        "https://api.tomtom.com/map/1/tile/basic/${if (night) "night" else "main"}/{z}/{x}/{y}.png?key=$key"

    /** Called after every style load, before routes and map items are drawn. */
    fun apply(c: Context, style: Style, night: Boolean) {
        rasterActive = false
        errors = 0
        hidden = emptyList()
        localize(c, style)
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
                        val slow = Prefs.flowStyle(c) == "slow"
                        val flowUrl = if (slow) "https://api.tomtom.com/traffic/map/4/tile/flow/relative-delay/{z}/{x}/{y}.png?key=$key&thickness=2"
                            else "https://api.tomtom.com/traffic/map/4/tile/flow/relative/{z}/{x}/{y}.png?key=$key&thickness=3"
                        val hideZoom = Prefs.flowHideZoom(c)
                        style.addSource(rasterSource(SRC_FLOW) { tiles(listOf(flowUrl)); tileSize(256L); maxzoom(22L) })
                        style.addLayer(rasterLayer(LYR_FLOW, SRC_FLOW) { rasterOpacity(op); if (hideZoom) maxZoom(17.0) })
                    }
                    if (Prefs.ttIncidents(c)) {
                        style.addSource(rasterSource(SRC_INC) { tiles(listOf("https://api.tomtom.com/traffic/map/4/tile/incidents/s1/{z}/{x}/{y}.png?key=$key")); tileSize(256L); maxzoom(18L) })
                        style.addLayer(rasterLayer(LYR_INC, SRC_INC) { rasterOpacity(op) })
                    }
                    NovaLog.info("MAP", "TomTom layers: flow ${Prefs.ttFlow(c)}, incidents ${Prefs.ttIncidents(c)}, opacity ${(op * 100).toInt()}%")
                }
            }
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

    /** Tile errors from our own sources: after a few, go back to Mapbox and say so. */
    fun onError(c: Context, sourceId: String?, style: Style?) {
        if (sourceId != SRC_BASE || !rasterActive || style == null) return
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
