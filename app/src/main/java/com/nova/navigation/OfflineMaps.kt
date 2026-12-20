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
import kotlin.math.cos

/** Offline map areas (Mapbox tile store). Map pictures only: routes and search still need internet. */
object OfflineMaps {
    class Area(val id: String, val label: String, val bytes: Long)

    private val styles = listOf(Style.MAPBOX_STREETS, Style.DARK)

    fun box(centre: Point, km: Double): Polygon {
        val dLat = km / 111.0
        val dLon = km / (111.0 * cos(Math.toRadians(centre.latitude())).coerceAtLeast(0.2))
        val w = centre.longitude() - dLon; val e = centre.longitude() + dLon
        val s = centre.latitude() - dLat; val n = centre.latitude() + dLat
        return Polygon.fromLngLats(listOf(listOf(
            Point.fromLngLat(w, s), Point.fromLngLat(e, s), Point.fromLngLat(e, n), Point.fromLngLat(w, n), Point.fromLngLat(w, s)
        )))
    }

    /** Downloads the style and the tiles up to zoom 14. onProgress gets 0..100; onDone gets null or a message. */
    fun download(c: Context, label: String, centre: Point, km: Double, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        try {
            MapboxOptions.accessToken = Prefs.mapboxToken(c)
            val manager = OfflineManager()
            val store = TileStore.create()
            val descriptors = styles.map {
                manager.createTilesetDescriptor(TilesetDescriptorOptions.Builder().styleURI(it).minZoom(5.toByte()).maxZoom(14.toByte()).build())
            }
            var stylesLeft = styles.size
            var failed: String? = null
            fun startRegion() {
                val id = "${label.replace('|', ' ')}|${km.toInt()}|${System.currentTimeMillis()}"
                val opts = TileRegionLoadOptions.Builder()
                    .geometry(box(centre, km))
                    .descriptors(descriptors)
                    .acceptExpired(true)
                    .networkRestriction(NetworkRestriction.NONE)
                    .build()
                store.loadTileRegion(id, opts, { p ->
                    if (p.requiredResourceCount > 0) onProgress((p.completedResourceCount * 100 / p.requiredResourceCount).toInt())
                }) { res ->
                    if (res.isError) {
                        NovaLog.warn("OFFLINE", "Tile download failed: ${res.error?.message}")
                        onDone("The download failed: ${res.error?.message ?: "unknown"}")
                    } else {
                        NovaLog.info("OFFLINE", "Area saved: $label ${km.toInt()} km")
                        onDone(null)
                    }
                }
            }
            for (st in styles) {
                manager.loadStylePack(st, StylePackLoadOptions.Builder().glyphsRasterizationMode(GlyphsRasterizationMode.IDEOGRAPHS_RASTERIZED_LOCALLY).acceptExpired(true).build(), { }) { res ->
                    if (res.isError && failed == null) failed = res.error?.message ?: "style download failed"
                    stylesLeft--
                    if (stylesLeft == 0) {
                        if (failed != null) { NovaLog.warn("OFFLINE", "Style pack failed: $failed"); onDone("The download failed: $failed") }
                        else startRegion()
                    }
                }
            }
        } catch (e: Throwable) {
            NovaLog.error("OFFLINE", "Could not start the download", e)
            onDone("The download could not start. See Issues & history.")
        }
    }

    fun list(c: Context, cb: (List<Area>) -> Unit) {
        try {
            TileStore.create().getAllTileRegions { res ->
                val out = res.value?.map {
                    val parts = it.id.split("|")
                    Area(it.id, "${parts.getOrNull(0) ?: it.id} · ${parts.getOrNull(1) ?: "?"} km", it.completedResourceSize)
                } ?: emptyList()
                cb(out)
            }
        } catch (e: Throwable) {
            NovaLog.error("OFFLINE", "Could not list the areas", e)
            cb(emptyList())
        }
    }

    fun remove(id: String) {
        try { TileStore.create().removeTileRegion(id) } catch (e: Throwable) { NovaLog.error("OFFLINE", "Could not remove the area", e) }
    }
}
