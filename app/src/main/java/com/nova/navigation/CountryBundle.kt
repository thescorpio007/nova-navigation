package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Build 187: a country bundle = its routing pack + its country map + the map items. The files live in Download/NovaNavigation
 * (RoutingPacks, Maps, MapItems); Countries/<ISO>.json lists them. A bundle can be sent to a trusted phone over Wi-Fi.
 */
object CountryBundle {
    class Part(val kind: String, val file: File, val title: String)

    private fun mapsOf(c: Context, iso: String): List<NovaTiles.MapInfo> = try { NovaTiles.list(c).filter { it.kind == "country" && CountryNames.isoOf(it.name) == iso } } catch (_: Throwable) { emptyList() }

    private fun packsFor(c: Context, maps: List<NovaTiles.MapInfo>, iso: String): List<RoutePack.Meta> {
        val out = ArrayList<RoutePack.Meta>()
        for (m in RoutePack.installed(c)) {
            val byName = CountryNames.isoOf(m.name) == iso
            val cx = (m.w + m.e) / 2; val cy = (m.s + m.n) / 2
            val byBox = maps.any { cx >= it.w && cx <= it.e && cy >= it.s && cy <= it.n }
            if (byName || byBox) out.add(m)
        }
        return out
    }

    /** The files of the bundle in the order they are sent: routing pack, country map, map items. */
    fun parts(c: Context, iso: String): List<Part> {
        val maps = mapsOf(c, iso)
        val out = ArrayList<Part>()
        for (k in packsFor(c, maps, iso)) out.add(Part("pack", k.file, CountryNames.packLabel(k.name) + " · " + T.t("routing pack")))
        for (m in maps) { val f = m.store?.takeIf { it.exists() } ?: m.file; out.add(Part("map", f, CountryNames.mapLabel(m.name))) }
        DownloadMirror.itemsZip(c)?.let { out.add(Part("items", it, T.t("Map items"))) }
        return out
    }

    /** The countries that have at least a country map or a routing pack on this phone: iso codes. */
    fun countries(c: Context): List<String> {
        val s = LinkedHashSet<String>()
        try { for (m in NovaTiles.list(c)) if (m.kind == "country") CountryNames.isoOf(m.name)?.let { s.add(it) } } catch (_: Throwable) {}
        try { for (k in RoutePack.installed(c)) CountryNames.isoOf(k.name)?.let { s.add(it) } } catch (_: Throwable) {}
        return s.toList()
    }

    fun writeManifest(c: Context, iso: String) {
        try {
            val ps = parts(c, iso)
            if (ps.isEmpty()) return
            val a = JSONArray()
            for (p in ps) a.put(JSONObject().put("kind", p.kind).put("file", p.file.name).put("bytes", p.file.length()).put("saved", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(p.file.lastModified()))))
            val j = JSONObject().put("country", CountryNames.name(iso)).put("iso", iso).put("parts", a)
            DownloadStore.delete(c, "Countries", "$iso.json")
            DownloadStore.write(c, "Countries", "$iso.json", j.toString(1).toByteArray(), "application/json")
        } catch (e: Throwable) { NovaLog.warn("FILES", "Country list not written: ${e.message}") }
    }

    /** Sender, blocking: sends the parts in order to one phone. Returns null when all arrived, else the reason. */
    fun send(c: Context, p: CarLink.Peer, iso: String): String? {
        val ps = parts(c, iso)
        if (ps.isEmpty()) return "nothing saved for ${CountryNames.name(iso)}"
        var n = 0
        for (x in ps) {
            n++
            MapShare.status = "Part $n of ${ps.size}: ${x.title}"
            val r = MapShare.sendFile(c, p, x.file, x.title)
            if (r != null) return "part $n of ${ps.size} (${x.title}): $r"
        }
        return null
    }
}
