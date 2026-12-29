package com.nova.navigation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.mapbox.geojson.Point
import java.io.File
import kotlin.math.*

/**
 * Build 173: search for a place with no internet. The names of towns, places of interest and streets are read out of the
 * saved Nova maps once (an index file per map, made in the background) and searched on the phone.
 * Limit: the map has street names but not house numbers, so "Street 26" finds the street, not the door.
 */
object NovaPlaces {
    private class Ent(val name: String, val norm: String, val kind: String, val lat: Double, val lon: Double)
    @Volatile private var cache: List<Ent>? = null
    @Volatile private var cacheKey = ""
    @Volatile private var building = false

    internal fun norm(t: String): String = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private fun dir(c: Context): File { val d = File(c.filesDir, "placeindex"); d.mkdirs(); return d }

    private fun keyOf(c: Context): String = NovaTiles.list(c).joinToString("|") { it.file.name + ":" + it.updated + ":" + it.maxz }

    /** Starts the index in the background when it is missing (called at start and after a map changes). */
    fun prepareAsync(c: Context) {
        val app = c.applicationContext
        if (building) return
        val key = try { keyOf(app) } catch (_: Throwable) { return }
        if (key.isEmpty() || key == cacheKey) return
        building = true
        kotlin.concurrent.thread(name = "NovaPlaceIndex") { try { load(app) } catch (e: Throwable) { NovaLog.warn("OFFSEARCH", "Index failed: ${e.message}") } finally { building = false } }
    }

    private fun load(c: Context): List<Ent> {
        val key = keyOf(c)
        cache?.let { if (key == cacheKey) return it }
        val all = ArrayList<Ent>()
        for (m in NovaTiles.list(c)) all.addAll(indexOf(c, m))
        // one entry per name and kind and about 2 km
        val seen = HashSet<String>(); val out = ArrayList<Ent>()
        for (e in all) { val k = e.norm + "|" + e.kind + "|" + Math.round(e.lat * 50) + "|" + Math.round(e.lon * 50); if (seen.add(k)) out.add(e) }
        cache = out; cacheKey = key
        NovaLog.info("OFFSEARCH", "Place index ready: ${out.size} names from ${NovaTiles.list(c).size} saved map(s)")
        return out
    }

    private fun indexOf(c: Context, m: NovaTiles.MapInfo): List<Ent> {
        val f = File(dir(c), NovaTiles.slug(m.name) + "-" + m.updated + "-" + m.maxz + ".tsv")
        if (f.exists()) {
            try {
                val l = f.readLines().mapNotNull { ln -> val p = ln.split('\t'); if (p.size < 4) null else Ent(p[0], norm(p[0]), p[1], p[2].toDouble(), p[3].toDouble()) }
                if (l.isNotEmpty()) return l
            } catch (_: Throwable) {}
        }
        for (o in (dir(c).listFiles() ?: emptyArray())) if (o.name.startsWith(NovaTiles.slug(m.name) + "-")) o.delete()
        val t0 = System.currentTimeMillis()
        val out = ArrayList<Ent>()
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(m.file.path, null, SQLiteDatabase.OPEN_READONLY)
            val src = listOf(NovaRouter.Src(db, m.maxz))
            // wide places (towns, districts) and every named thing at zoom 12 (limited to 9000 tiles, nearest the middle first)
            val zT = min(8, m.maxz)
            for (x in NovaRouter.tileX(m.w, zT)..NovaRouter.tileX(m.e, zT)) for (y in NovaRouter.tileY(m.n, zT)..NovaRouter.tileY(m.s, zT)) {
                val d = NovaRouter.tile(src, zT, x, y) ?: continue
                names(d, zT, x, y, setOf("places"), out)
            }
            val z = min(12, m.maxz)
            val x0 = NovaRouter.tileX(m.w, z); val x1 = NovaRouter.tileX(m.e, z); val y0 = NovaRouter.tileY(m.n, z); val y1 = NovaRouter.tileY(m.s, z)
            val ll = LocationHub.lastLoc
            val cx = if (ll != null) NovaRouter.tileX(ll.longitude, z) else (x0 + x1) / 2
            val cy = if (ll != null) NovaRouter.tileY(ll.latitude, z) else (y0 + y1) / 2
            val tiles = ArrayList<IntArray>()
            for (x in x0..x1) for (y in y0..y1) tiles.add(intArrayOf(x, y))
            tiles.sortBy { abs(it[0] - cx) + abs(it[1] - cy) }
            for ((i, t) in tiles.withIndex()) {
                if (i >= 9000) break
                val d = NovaRouter.tile(src, z, t[0], t[1]) ?: continue
                names(d, z, t[0], t[1], setOf("places", "pois", "roads"), out)
            }
        } catch (e: Throwable) { NovaLog.warn("OFFSEARCH", "Index of ${m.name}: ${e.message}") } finally { try { db?.close() } catch (_: Throwable) {} }
        try { f.writeText(out.joinToString("\n") { it.name.replace('\t', ' ').replace('\n', ' ') + "\t" + it.kind + "\t" + it.lat + "\t" + it.lon }) } catch (_: Throwable) {}
        NovaLog.info("OFFSEARCH", "Names read from ${m.name}: ${out.size} in ${System.currentTimeMillis() - t0} ms")
        return out
    }

    /** Reads name and kind of every feature in the wanted layers; the point is the first vertex. */
    private fun names(b: ByteArray, z: Int, tx: Int, ty: Int, layers: Set<String>, out: ArrayList<Ent>) {
        val top = NovaRouter.Pb(b, 0, b.size)
        while (top.more()) {
            val tag = top.varint().toInt(); val f = tag shr 3; val wt = tag and 7
            if (f != 3 || wt != 2) { top.skip(wt); continue }
            val n = top.varint().toInt(); val lend = top.p + n
            val r = NovaRouter.Pb(b, top.p, lend); top.p = lend
            var name = ""; var extent = 4096
            val keys = ArrayList<String>(); val vals = ArrayList<IntArray>(); val feats = ArrayList<IntArray>()
            while (r.more()) {
                val t = r.varint().toInt(); val ff = t shr 3; val ww = t and 7
                when {
                    ff == 1 && ww == 2 -> { val l = r.varint().toInt(); name = String(b, r.p, l, Charsets.UTF_8); r.p += l }
                    ff == 2 && ww == 2 -> { val l = r.varint().toInt(); feats.add(intArrayOf(r.p, r.p + l)); r.p += l }
                    ff == 3 && ww == 2 -> { val l = r.varint().toInt(); keys.add(String(b, r.p, l, Charsets.UTF_8)); r.p += l }
                    ff == 4 && ww == 2 -> { val l = r.varint().toInt(); vals.add(intArrayOf(r.p, r.p + l)); r.p += l }
                    ff == 5 && ww == 0 -> extent = r.varint().toInt()
                    else -> r.skip(ww)
                }
            }
            if (name !in layers) continue
            val ext = if (extent <= 0) 4096 else extent
            val cache = HashMap<Int, Any?>()
            for (fr in feats) {
                val q = NovaRouter.Pb(b, fr[0], fr[1]); var tags: IntArray? = null; var geom: IntArray? = null
                while (q.more()) {
                    val t = q.varint().toInt(); val ff = t shr 3; val ww = t and 7
                    when {
                        ff == 2 && ww == 2 -> { val l = q.varint().toInt(); val e = q.p + l; val tmp = NovaRouter.IA(16); val rr = NovaRouter.Pb(b, q.p, e); while (rr.more()) tmp.add(rr.varint().toInt()); tags = tmp.a.copyOf(tmp.n); q.p = e }
                        ff == 4 && ww == 2 -> { val l = q.varint().toInt(); val e = q.p + 0 + l; val tmp = NovaRouter.IA(8); val rr = NovaRouter.Pb(b, q.p, minOf(e, q.p + 12)); while (rr.more()) tmp.add(rr.varint().toInt()); geom = tmp.a.copyOf(tmp.n); q.p = e }
                        else -> q.skip(ww)
                    }
                }
                val g = geom; val tg = tags
                if (g == null || tg == null || g.size < 3) continue
                var nm = ""; var kind = ""
                var i = 0
                while (i + 1 < tg.size) {
                    val ki = tg[i]; val vi = tg[i + 1]; i += 2
                    if (ki < 0 || ki >= keys.size || vi < 0 || vi >= vals.size) continue
                    val k = keys[ki]
                    if (k != "name" && k != "kind" && k != "kind_detail") continue
                    val v = if (cache.containsKey(vi)) cache[vi] else { val vr = vals[vi]; val pv = NovaRouter.value(b, vr[0], vr[1]); cache[vi] = pv; pv }
                    if (k == "name") nm = v?.toString() ?: "" else if (k == "kind") kind = v?.toString() ?: "" else if (kind.isEmpty()) kind = v?.toString() ?: ""
                }
                if (nm.length < 2) continue
                val px = NovaRouter.zz(g[1]).toDouble(); val py = NovaRouter.zz(g[2]).toDouble()
                val lay = if (name == "roads") "street" else if (name == "pois") "poi" else "place"
                out.add(Ent(nm, norm(nm), lay + ":" + kind, NovaRouter.latOf(z, ty, py, ext), NovaRouter.lonOf(z, tx, px, ext)))
            }
        }
    }

    /** Places from the saved maps for the typed words (all words must start a word of the name), best first. */
    fun search(c: Context, q: String, near: Point?, max: Int = 8): List<Routing.Place> {
        if (!NovaTiles.hasAny(c)) return emptyList()
        val list = cache.takeIf { cacheKey == keyOf(c) } ?: run {
            if (!building) prepareAsync(c)
            // first use: wait a little for the index (it is made once)
            val t0 = System.currentTimeMillis()
            while (building && System.currentTimeMillis() - t0 < 25_000L) Thread.sleep(200)
            cache ?: return emptyList()
        }
        val ws = norm(q).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (ws.isEmpty()) return emptyList()
        class S(val e: Ent, val sc: Int, val d: Double)
        val hits = ArrayList<S>()
        for (e in list) {
            val toks = e.norm.split(Regex("[^\\p{L}\\p{N}]+"))
            if (!ws.all { w -> toks.any { it.startsWith(w) } }) continue
            var sc = 0
            if (e.norm == ws.joinToString(" ")) sc += 40
            if (e.norm.startsWith(ws.joinToString(" "))) sc += 15
            sc += when { e.kind.startsWith("place") -> 10; e.kind.startsWith("poi") -> 6; else -> 2 }
            val d = if (near != null) hav(near.latitude(), near.longitude(), e.lat, e.lon) else 0.0
            hits.add(S(e, sc, d))
        }
        val sorted = hits.sortedWith(compareByDescending<S> { it.sc }.thenBy { it.d })
        val seen = HashSet<String>(); val out = ArrayList<Routing.Place>()
        for (h in sorted) {
            if (!seen.add(h.e.norm)) continue
            val what = h.e.kind.substringAfter(':').replace('_', ' ')
            val detail = (if (near != null) "%.1f km".format(java.util.Locale.US, h.d) + " · " else "") + (if (what.isNotEmpty()) what else h.e.kind.substringBefore(':')) + " · " + T.t("saved map")
            out.add(Routing.Place(h.e.name, detail, Point.fromLngLat(h.e.lon, h.e.lat)))
            if (out.size >= max) break
        }
        NovaLog.info("OFFSEARCH", "Saved-map search '$q': ${hits.size} match(es), showing ${out.size}")
        return out
    }

    private fun hav(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dx = (lo2 - lo1) * 111.32 * cos(Math.toRadians((la1 + la2) / 2)); val dy = (la2 - la1) * 110.54
        return sqrt(dx * dx + dy * dy)
    }
}
