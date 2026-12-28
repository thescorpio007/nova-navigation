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
        Base("sat_s2y", "Sentinel-2 yearly mosaic (free)"),
        Base("sat_nasa", "NASA daily image (free, coarse)"),
        Base("sat_s2l", "Sentinel-2 latest (needs your key, 3.15)"),
        Base("nova_test", "Nova offline map (needs a map from 3.10)")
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

    fun isSat(id: String) = id == "mb_satellite" || id == "mb_satstreets" || id == "sat_s2y" || id == "sat_nasa" || id == "sat_s2l"
    fun satTitle(c: Context): String = bases.firstOrNull { it.id == Prefs.satSource(c) }?.title ?: "Mapbox Satellite with streets"

    private val probeHttp: okhttp3.OkHttpClient by lazy { okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build() }

    /** Once a day: which year of the free Sentinel-2 mosaic is the newest one on the EOX server (2024 at least). */
    fun probeS2Async(c: Context) {
        val app = c.applicationContext
        if (System.currentTimeMillis() - Prefs.s2ProbeAt(app) < 24L * 3600 * 1000) return
        Thread {
            try {
                val now = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                var best = 2024
                for (y in now downTo 2025) {
                    val u = "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-${y}_3857/default/g/0/0/0.jpg"
                    val ok = try { probeHttp.newCall(okhttp3.Request.Builder().url(u).head().build()).execute().use { it.isSuccessful } } catch (_: Throwable) { false }
                    if (ok) { best = y; break }
                }
                Prefs.setS2Year(app, best)
                NovaLog.info("MAP", "Sentinel-2 yearly mosaic: newest year on the server is $best")
            } catch (_: Throwable) {}
        }.start()
    }

    private fun utcDay(daysAgo: Int): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date(System.currentTimeMillis() - daysAgo * 86_400_000L))
    }

    /** Raster tiles of a free satellite source, or null when it cannot be used (then a note says why). Returns url, max zoom. */
    private fun satTiles(c: Context, id: String): Pair<String, Long>? = when (id) {
        "sat_s2y" -> Pair("https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless-${Prefs.s2Year(c)}_3857/default/g/{z}/{y}/{x}.jpg", 14L)
        "sat_nasa" -> Pair("https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/MODIS_Terra_CorrectedReflectance_TrueColor/default/${utcDay(1)}/GoogleMapsCompatible_Level9/{z}/{y}/{x}.jpg", 9L)
        "sat_s2l" -> {
            val raw = Prefs.s2LatestKey(c)
            if (raw.isEmpty()) null else {
                val inst = raw.substringBefore('|').trim()
                val layer = raw.substringAfter('|', "TRUE-COLOR").trim().ifEmpty { "TRUE-COLOR" }
                Pair("https://sh.dataspace.copernicus.eu/ogc/wmts/$inst?layer=$layer&style=default&tilematrixset=PopularWebMercator256&Service=WMTS&Request=GetTile&Version=1.0.0&Format=image/jpeg&TileMatrix={z}&TileCol={x}&TileRow={y}&TIME=${utcDay(20)}/${utcDay(0)}&maxcc=40", 17L)
            }
        }
        else -> null
    }

    fun title(c: Context): String = bases.firstOrNull { it.id == Prefs.baseMap(c) }?.title ?: bases[0].title

    /** Style the map loads first. */
    @Volatile private var novaAuto = false   // the Nova map is shown because there is no internet
    @Volatile private var blankAuto = false  // build 160: no internet and no saved map here: routes on an empty background

    // build 160: one short sentence when the map switches by itself (a toast on the main screen, the bottom strip while driving)
    @Volatile private var banner: String? = null
    @Volatile var bannerAt = 0L
    private var lastMode = ""
    fun takeBanner(): String? { val b = banner; banner = null; return b }
    private fun setMode(m: String) {
        if (m == lastMode) return
        val prev = lastMode; lastMode = m
        banner = when {
            m == "nova" -> "No internet: the Nova offline map is on"
            m == "blank" -> "No internet and no saved map here: the route is drawn without a map"
            prev.isNotEmpty() -> "Internet is back: the normal map is on"
            else -> null
        }
        bannerAt = System.currentTimeMillis()
        banner?.let { NovaLog.info("MAP", it) }
    }

    /** No internet, no saved Nova map for this place and no Mapbox area to fall back on (satellite is left alone). */
    fun offlineBlank(c: Context): Boolean = try {
        val id = Prefs.baseMap(c)
        if (NovaTiles.online(c) || isSat(id) || id == "nova_test" || NovaTiles.offlineSwitch(c)) false
        else if (id == "osm" || id == "tomtom") true
        else OfflineMaps.metas(c).isEmpty()
    } catch (_: Throwable) { false }

    private fun blankStyle(night: Boolean) =
        "{\"version\":8,\"name\":\"nova-blank\",\"sources\":{},\"layers\":[{\"id\":\"nova-bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"" + (if (night) "#10151C" else "#ECE8E0") + "\"}}]}"

    private var lastWhy = ""
    /** Build 161: one line that says why this map was chosen (written only when the reason changes). */
    private fun why(c: Context, id: String, result: String) {
        try {
            val t = "Map choice: base=$id, internet=${if (NovaTiles.online(c)) "yes" else "no"}, Nova maps=${NovaTiles.list(c).size}, covers here=${if (NovaTiles.coversHere(c)) "yes" else "no"}, night=${lastNight} -> $result"
            if (t != lastWhy) { lastWhy = t; NovaLog.info("MAP", t) }
        } catch (_: Throwable) {}
    }

    private val errSeen = HashMap<String, LongArray>()
    /** Build 161: map loading errors repeat by the hundred (one per missing picture): the first is logged, then one line per minute with the count. */
    fun errLog(type: String, msg: String?) {
        val key = type + "|" + (msg ?: "").replace(Regex("[0-9]+"), "#").take(70)
        val now = System.currentTimeMillis()
        val e = synchronized(errSeen) { errSeen.getOrPut(key) { longArrayOf(0L, 0L) } }
        var out: String? = null
        synchronized(errSeen) {
            if (e[0] == 0L) { e[0] = now; e[1] = 0; out = "Map loading error: $type $msg" }
            else if (now - e[0] > 60_000L) { out = "Map loading error: $type $msg (and ${e[1]} more like it in the last minute)"; e[0] = now; e[1] = 0 }
            else e[1]++
        }
        out?.let { NovaLog.error("MAP", it) }
    }

    fun styleUri(c: Context, night: Boolean): String {
        novaAuto = false
        blankAuto = false
        val id = Prefs.baseMap(c)
        if (id == "nova_test") { setMode(""); why(c, id, "Nova map chosen by you"); return NovaTiles.styleJson(c, night) ?: (if (night) Style.DARK else Style.MAPBOX_STREETS) }
        if (!isSat(id) && NovaTiles.offlineSwitch(c)) {
            val st = NovaTiles.styleJson(c, night)
            if (st != null) { novaAuto = true; setMode("nova"); why(c, id, "Nova offline map (no internet)"); return st }
        }
        if (offlineBlank(c)) { blankAuto = true; setMode("blank"); why(c, id, "empty background (no internet, no map here)"); return blankStyle(night) }
        setMode("")
        why(c, id, "normal map")
        return when (id) {
            "mb_satellite" -> Style.SATELLITE
            "mb_satstreets" -> Style.SATELLITE_STREETS
            "mb_dark" -> Style.DARK
            else -> if (night) Style.DARK else Style.MAPBOX_STREETS
        }
    }

    /** A short text of the choices, used to see whether the map must be reloaded. */
    fun signature(c: Context, night: Boolean) =
        "${Prefs.baseMap(c)}|$night|${NovaTiles.offlineSwitch(c)}|${offlineBlank(c)}|${NovaTiles.list(c).size}|${Prefs.ttFlow(c)}|${Prefs.ttIncidents(c)}|${Prefs.layerOpacity(c)}|${Prefs.tomtomKey(c).hashCode()}|${Prefs.mapboxToken(c).hashCode()}|${Prefs.mbTraffic(c)}|${try { T.resolve(c) } catch (_: Throwable) { "en" }}"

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
        if (blankAuto) return
        if (Prefs.baseMap(c) == "nova_test" || novaAuto) { if (novaAuto) return } else localize(c, style)
        val base = Prefs.baseMap(c)
        val key = Prefs.tomtomKey(c)
        val op = Prefs.layerOpacity(c) / 100.0
        try {
            if (base == "sat_s2y" || base == "sat_nasa" || base == "sat_s2l") {
                val t = satTiles(c, base)
                if (t == null) {
                    note = "Sentinel-2 latest needs your Sentinel Hub instance ID (Settings 3.15). Showing the normal map."
                    NovaLog.warn("MAP", "Satellite source $base chosen without its key: normal map shown")
                } else {
                    hidden = style.styleLayers.map { it.id }
                    hidden.forEach { style.setStyleLayerProperty(it, "visibility", Value.valueOf("none")) }
                    style.addSource(rasterSource(SRC_BASE) { tiles(listOf(t.first)); tileSize(256L); maxzoom(t.second) })
                    style.addLayerAt(rasterLayer(LYR_BASE, SRC_BASE) {}, 0)
                    rasterActive = true
                    NovaLog.info("MAP", "Satellite source: $base")
                }
            } else if (base == "tomtom" || base == "osm") {
                if (base == "tomtom" && key.isEmpty()) {
                    note = "TomTom base map needs the TomTom key (Settings 17.3). Showing Mapbox."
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
                    note = "TomTom traffic layers need the TomTom key (Settings 17.3)."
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

    private var mbHits = 0
    private var mbFirst = 0L

    /**
     * Build 163: Mapbox refused the map pictures (HTTP 401, 403 or 429, for example the demo limit): after 3 refusals within a minute the key rests
     * and the next valid key takes over. True when the key changed (the caller points the map at the new key and reloads it).
     */
    fun mapboxRefused(c: Context, sourceId: String?, msg: String?): Boolean {
        if (msg == null) return false
        if (sourceId == SRC_FLOW || sourceId == SRC_INC || sourceId == SRC_BASE) return false
        val code = Regex("status code (401|403|429)").find(msg)?.groupValues?.get(1) ?: return false
        val now = System.currentTimeMillis()
        if (now - mbFirst > 60_000L) { mbFirst = now; mbHits = 0 }
        mbHits++
        if (mbHits < 3) return false
        mbHits = 0
        val cur = Prefs.mapboxToken(c)
        if (cur.isEmpty()) return false
        if (Keys.usable(c, Prefs.MAPBOX).none { it != cur }) return false
        Keys.markFailed(c, Prefs.MAPBOX, cur, if (code == "429") "HTTP 429, limit reached" else "HTTP $code, refused")
        return true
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
        NovaLog.warn("MAP", "TomTom allowance used up ($why): TomTom traffic layers" + (if (wasBase) " and base map" else "") + " switched off. Switch them on again in Settings 3.2 and 3.3 when the allowance renews.")
        note = "TomTom allowance used up. TomTom traffic layers are off" + (if (wasBase) " and the base map is back to Mapbox" else "") + " until you switch them on again (Settings 3.2 and 3.3)."
    }

    /** Tile errors from our own sources: TomTom credit errors switch the TomTom layers off; a layer that keeps failing is hidden (no stretched tiles); a failing base map goes back to Mapbox. */
    fun onError(c: Context, sourceId: String?, msg: String?, style: Style?) {
        val ttSrc = sourceId == SRC_FLOW || sourceId == SRC_INC || sourceId == SRC_BASE
        val m163 = msg ?: ""
        if (isCredit(msg) || (ttSrc && (m163.contains("status code 429") || m163.contains("status code 403") || m163.contains("status code 401")))) {
            ttCreditHits++
            if (ttCreditHits >= 3) {
                val why = if (isCredit(msg)) "HTTP 403, no credits" else if (m163.contains("status code 429")) "HTTP 429, too many requests" else if (m163.contains("status code 401")) "HTTP 401, refused" else "HTTP 403, refused"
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
