package com.nova.navigation

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Build 185: copies of the routing packs, map items and trip history live in Download/NovaNavigation (RoutingPacks, MapItems, Trips).
 * Nova keeps its own working copy (it needs a real file); a pack missing from the app is put back from Download.
 */
object DownloadMirror {
    fun run(c: Context) {
        try { restoreItems(c) } catch (e: Throwable) { NovaLog.warn("FILES", "Map items not restored: ${e.message}") }
        try { restorePacks(c) } catch (e: Throwable) { NovaLog.warn("FILES", "Packs not restored: ${e.message}") }
        try { packs(c) } catch (e: Throwable) { NovaLog.warn("FILES", "Packs not copied to Download: ${e.message}") }
        try { trips(c) } catch (e: Throwable) { NovaLog.warn("FILES", "Trips not copied to Download: ${e.message}") }
        try { items(c) } catch (e: Throwable) { NovaLog.warn("FILES", "Map items not copied to Download: ${e.message}") }
    }

    private fun packs(c: Context) {
        val d = RoutePack.dir(c)
        for (f in d.listFiles() ?: emptyArray()) {
            if (!f.name.endsWith(".novapack") || f.length() == 0L) continue
            if (DownloadStore.sizeOf(c, "RoutingPacks", f.name) == f.length()) continue
            if (DownloadStore.copyFile(c, "RoutingPacks", f.name, f, "application/octet-stream")) NovaLog.info("FILES", "Routing pack ${f.name} copied to Download/NovaNavigation/RoutingPacks")
        }
    }

    private fun restorePacks(c: Context) {
        val d = RoutePack.dir(c)
        for (f in DownloadStore.folder("RoutingPacks").listFiles() ?: emptyArray()) {
            if (!f.name.matches(Regex("routepack-[A-Za-z0-9_-]+\\.novapack")) || f.length() == 0L) continue
            val mine = File(d, f.name)
            if (mine.exists()) continue
            try { f.copyTo(mine, false); NovaLog.info("FILES", "Routing pack ${f.name} put back from Download/NovaNavigation/RoutingPacks") } catch (e: Throwable) { mine.delete() }
        }
    }

    private fun trips(c: Context) {
        val f = File(c.filesDir, "trips.json")
        if (!f.exists() || f.length() == 0L) return
        if (DownloadStore.sizeOf(c, "Trips", "trips.json") == f.length()) return
        DownloadStore.delete(c, "Trips", "trips.json")
        DownloadStore.copyFile(c, "Trips", "trips.json", f, "application/json")
    }

    /** The map items as one zip in the cache (null when there are none). */
    fun itemsZip(c: Context): File? {
        val d = File(c.filesDir, "poi_store")
        val files = d.listFiles { x -> x.name.endsWith(".tsv") } ?: return null
        if (files.isEmpty()) return null
        val tmp = File(c.cacheDir, "map-items.zip")
        ZipOutputStream(tmp.outputStream().buffered()).use { z -> for (x in files) { z.putNextEntry(ZipEntry(x.name)); x.inputStream().use { it.copyTo(z) }; z.closeEntry() } }
        return tmp
    }

    private fun items(c: Context) {
        val tmp = itemsZip(c) ?: return
        if (DownloadStore.sizeOf(c, "MapItems", "map-items.zip") != tmp.length()) {
            DownloadStore.delete(c, "MapItems", "map-items.zip")
            DownloadStore.copyFile(c, "MapItems", "map-items.zip", tmp, "application/zip")
        }
    }

    /** Map items copied by hand (or kept from before) into Download/NovaNavigation/MapItems are taken when the app has none. */
    fun restoreItems(c: Context) {
        val d = File(c.filesDir, "poi_store")
        if ((d.listFiles { x -> x.name.endsWith(".tsv") } ?: emptyArray()).isNotEmpty()) return
        val z = File(DownloadStore.folder("MapItems"), "map-items.zip")
        if (!z.exists() || z.length() == 0L) return
        val r = PoiStore.importZip(c, z)
        NovaLog.info("FILES", "Map items put back from Download/NovaNavigation/MapItems: " + (r ?: "ok"))
    }
}
