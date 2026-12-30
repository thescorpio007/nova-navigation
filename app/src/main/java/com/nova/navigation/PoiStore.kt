package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONObject
import java.io.File
import kotlin.math.*

/**
 * Build 176: the map items (speed cameras, petrol stations, mosques, hospitals, supermarkets, garages and the rest of the list in
 * "Map items") saved on the phone, so they show with no internet. The data is OpenStreetMap data read through Overpass in blocks of
 * 0.2 degrees (about 22 km). One file per block in files/poi_store; a block is written only when complete, so a stopped download
 * continues with the missing blocks. Coverage is what OpenStreetMap mappers added: some cameras and shops are missing.
 */
object PoiStore {
    private const val BLOCK = 0.2
    private const val CELL = 0.025
    private const val REFRESH_MS = 7L * 86_400_000L

    private fun dir(c: Context): File { val d = File(c.filesDir, "poi_store"); d.mkdirs(); return d }
    private fun bkey(i: Int, j: Int) = "b_${i}_$j"
    private fun bfile(c: Context, i: Int, j: Int) = File(dir(c), bkey(i, j) + ".tsv")

    @Volatile private var running = false
    @Volatile var progress = ""
        private set
    @Volatile var cancelled = false

    // ------------------------------------------------------------------ reading
    private class Blk(val cells: HashMap<Long, ArrayList<PoiMap.Item>>, val all: List<PoiMap.Item>)
    private val mem = object : LinkedHashMap<String, Blk>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Blk>?) = size > 14 }

    private fun cellKey(i: Int, j: Int) = i.toLong() * 100_000L + j.toLong()

    @Synchronized private fun block(c: Context, bi: Int, bj: Int): Blk? {
        val k = bkey(bi, bj)
        mem[k]?.let { return it }
        val f = bfile(c, bi, bj)
        if (!f.exists()) return null
        val cells = HashMap<Long, ArrayList<PoiMap.Item>>(); val all = ArrayList<PoiMap.Item>()
        try {
            f.forEachLine { ln ->
                val p = ln.split('\t')
                if (p.size >= 5) {
                    val it = PoiMap.Item(p[0], p[1].toDouble(), p[2].toDouble(), p[3], p[4])
                    all.add(it)
                    cells.getOrPut(cellKey(floor(it.lat / CELL).toInt(), floor(it.lon / CELL).toInt())) { ArrayList() }.add(it)
                }
            }
        } catch (_: Throwable) { return null }
        val b = Blk(cells, all); mem[k] = b; return b
    }

    private fun bIdx(v: Double) = floor(v / BLOCK).toInt()

    /** Saved items of one map cell (0.025 degrees) for the given kinds. Empty when this block was never downloaded. */
    fun cell(c: Context, i: Int, j: Int, cats: Set<String>): List<PoiMap.Item> {
        val b = block(c, bIdx((i + 0.5) * CELL), bIdx((j + 0.5) * CELL)) ?: return emptyList()
        return b.cells[cellKey(i, j)]?.filter { it.cat in cats } ?: emptyList()
    }

    /** Build 196/198: blocks saved before this moment (30 Dec 2026, 05:40 UAE) have no traffic lights; each is refreshed once, and a stopped download continues where it stopped. */
    private const val LIGHTS_FROM = 1798594800000L
    val isBusy: Boolean get() = running

    /** True when some block is missing or old. */
    fun needs(c: Context): Boolean = try { wanted(c, boxes(c)).isNotEmpty() } catch (_: Throwable) { false }

    /**
     * Build 196: the saved items of one kind close to a route ("camera", "lights"...). Null when the saved blocks do not cover the whole route
     * (the caller then asks the internet). The caller still checks the distance to the road.
     */
    fun alongRoute(c: Context, cat: String, route: List<Point>): List<Point>? {
        if (route.size < 2) return null
        val fine = HashSet<Long>()
        var lastB = ""
        for (p in route) {
            val bk = bkey(bIdx(p.latitude()), bIdx(p.longitude()))
            if (bk != lastB) { lastB = bk; val bf = bfile(c, bIdx(p.latitude()), bIdx(p.longitude())); if (!bf.exists() || (cat == "lights" && bf.lastModified() < LIGHTS_FROM)) return null }
            val fi = floor(p.latitude() / 0.0005).toLong(); val fj = floor(p.longitude() / 0.0005).toLong()
            for (di in -1..1) for (dj in -1..1) fine.add((fi + di) * 1_000_000L + (fj + dj))
        }
        val out = ArrayList<Point>(); val seen = HashSet<Long>()
        val cells = HashSet<Pair<Int, Int>>()
        for (p in route) cells.add(Pair(floor(p.latitude() / CELL).toInt(), floor(p.longitude() / CELL).toInt()))
        for ((i, j) in cells) {
            for (it in cell(c, i, j, setOf(cat))) {
                val k = floor(it.lat / 0.0005).toLong() * 1_000_000L + floor(it.lon / 0.0005).toLong()
                if (!fine.contains(k)) continue
                val id = (it.lat * 1e6).toLong() * 31L + (it.lon * 1e6).toLong()
                if (seen.add(id)) out.add(Point.fromLngLat(it.lon, it.lat))
            }
        }
        return out
    }

    fun hasData(c: Context): Boolean = (dir(c).listFiles()?.any { it.name.endsWith(".tsv") }) ?: false

    /** The nearest items of one kind (rings of blocks around the point, up to about 60 km). */
    fun nearest(c: Context, cat: String, p: Point, max: Int = 8): List<Routing.Place> {
        val bi = bIdx(p.latitude()); val bj = bIdx(p.longitude())
        val found = ArrayList<Pair<PoiMap.Item, Double>>()
        for (di in -1..1) for (dj in -1..1) {
            val b = block(c, bi + di, bj + dj) ?: continue
            for (it in b.all) if (it.cat == cat) found.add(it to km(p.latitude(), p.longitude(), it.lat, it.lon))
        }
        val title = PoiMap.cats.firstOrNull { it.key == cat }?.title ?: cat
        return found.sortedBy { it.second }.take(max).map { (it, d) ->
            Routing.Place(if (it.name.isNotBlank()) it.name else T.t(title), "%.1f km".format(java.util.Locale.US, d) + " · " + T.t(title) + " · " + T.t("saved map items"), Point.fromLngLat(it.lon, it.lat))
        }
    }

    private fun km(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dx = (lo2 - lo1) * 111.32 * cos(Math.toRadians((la1 + la2) / 2)); val dy = (la2 - la1) * 110.54
        return sqrt(dx * dx + dy * dy)
    }

    // ------------------------------------------------------------------ status
    class Status(val blocks: Int, val bytes: Long, val updated: Long, val items: Int)
    fun status(c: Context): Status {
        val fs = dir(c).listFiles()?.filter { it.name.endsWith(".tsv") } ?: emptyList()
        return Status(fs.size, fs.sumOf { it.length() }, fs.maxOfOrNull { it.lastModified() } ?: 0L, 0)
    }
    fun mb(c: Context): String = NovaTiles.mb(status(c).bytes)

    // ------------------------------------------------------------------ downloading
    private fun boxes(c: Context): List<DoubleArray> =
        try { NovaTiles.list(c).filter { it.kind != "route" }.map { doubleArrayOf(it.w, it.s, it.e, it.n) } } catch (_: Throwable) { emptyList() }

    /** Blocks (i, j) that cover the saved maps, nearest to the phone first. */
    private fun wanted(c: Context, bx: List<DoubleArray>): List<IntArray> {
        val set = LinkedHashSet<Long>()
        for (b in bx) for (i in bIdx(b[1])..bIdx(b[3])) for (j in bIdx(b[0])..bIdx(b[2])) set.add(i.toLong() * 100_000L + j)
        val l = set.map { intArrayOf((it / 100_000L).toInt(), (it % 100_000L).toInt()) }
        val ll = LocationHub.lastLoc
        return if (ll != null) l.sortedBy { abs((it[0] + 0.5) * BLOCK - ll.latitude) + abs((it[1] + 0.5) * BLOCK - ll.longitude) } else l
    }

    /** Pending record: the download continues by itself (see PendingDl). */
    fun pendingKey() = "poi|all"

    /**
     * Blocking, call from a thread. Downloads the missing or old blocks for every saved Nova map (not route strips).
     * Returns null when everything is saved, else the reason it stopped (the next run continues).
     */
    fun run(c: Context, force: Boolean = false): String? {
        if (running) return "already running"
        running = true; cancelled = false
        try {
            val bx = boxes(c)
            if (bx.isEmpty()) { PendingDl.remove(c, pendingKey()); return "no saved map yet" }
            val todo = wanted(c, bx).filter { b ->
                val f = bfile(c, b[0], b[1]); !f.exists() || f.lastModified() < LIGHTS_FROM || (force && System.currentTimeMillis() - f.lastModified() > 3600_000L) || System.currentTimeMillis() - f.lastModified() > REFRESH_MS
            }
            if (todo.isEmpty()) { PendingDl.remove(c, pendingKey()); progress = ""; return null }
            PendingDl.add(c, JSONObject().put("key", pendingKey()).put("type", "poi").put("name", T.t("Map items")).put("at", System.currentTimeMillis()))
            NovaLog.info("POI", "Offline map items: ${todo.size} block(s) to download")
            var done = 0; var fails = 0; var items = 0
            for (b in todo) {
                if (cancelled || !UpdateFlow.onWifi(c) || NetHealth.down) { progress = ""; return "paused (${done}/${todo.size} blocks saved); it continues by itself" }
                progress = "${done}/${todo.size}"
                NovaTiles.progressNote(c, T.t("Map items"), (done * 100 / todo.size).coerceIn(0, 99))
                val n = blockRun(c, b[0], b[1])
                if (n < 0) { fails++; if (fails >= 5) { NovaTiles.clearProgress(c); return "the Overpass servers did not answer ($done/${todo.size} blocks saved); it continues by itself" } }
                else { fails = 0; items += n }
                done++
                try { Thread.sleep(1500) } catch (_: Throwable) {}
            }
            NovaTiles.clearProgress(c)
            progress = ""
            PendingDl.remove(c, pendingKey())
            NovaLog.info("POI", "Offline map items saved: ${todo.size} block(s), $items items, ${mb(c)}")
            NovaTiles.notifyPublic(c, T.t("Map items saved for offline use") + ": " + mb(c))
            try { OfflineKit.itemsDone(c) } catch (_: Throwable) {}
            return null
        } catch (e: Throwable) {
            NovaLog.warn("POI", "Offline map items stopped: ${e.message}"); return e.message ?: "failed"
        } finally { running = false; try { NovaTiles.clearProgress(c) } catch (_: Throwable) {} }
    }

    /** One block, split in four when the server is too busy for it. Returns the item count, or -1 when no server answered. */
    private fun blockRun(c: Context, bi: Int, bj: Int): Int {
        val s = bi * BLOCK; val w = bj * BLOCK
        val lines = ArrayList<String>()
        fun part(s0: Double, w0: Double, size: Double, depth: Int): Boolean {
            val bbox = "$s0,$w0,${s0 + size},${w0 + size}"
            val sb = StringBuilder("[out:json][timeout:90];(")
            for (cat in PoiMap.cats) for (q in cat.q) sb.append("nwr").append(q).append("($bbox);")
            sb.append("node[\"highway\"=\"traffic_signals\"]($bbox);")
            sb.append(");out tags center 80000;")
            var els: org.json.JSONArray? = null
            for (n in PoiMap.MIRRORS.indices) {
                val r = Net.getJsonOnce("POI", PoiMap.MIRRORS[n] + Net.enc(sb.toString()))
                els = r.json?.optJSONArray("elements")
                if (els != null) break
                if (cancelled) return false
            }
            if (els == null) {
                if (depth >= 1) return false
                val h = size / 2
                return part(s0, w0, h, depth + 1) && part(s0, w0 + h, h, depth + 1) && part(s0 + h, w0, h, depth + 1) && part(s0 + h, w0 + h, h, depth + 1)
            }
            for (k in 0 until els.length()) {
                val e = els.getJSONObject(k)
                val t = e.optJSONObject("tags") ?: continue
                val cat = PoiMap.catOf(t) ?: (if (t.optString("highway") == "traffic_signals") "lights" else null) ?: continue
                val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: continue
                val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: continue
                val name = t.optString("name", t.optString("brand", t.optString("operator", ""))).replace('\t', ' ').replace('\n', ' ')
                val hours = t.optString("opening_hours", "").replace('\t', ' ').replace('\n', ' ')
                lines.add("$cat\t$lat\t$lon\t$name\t$hours")
            }
            return true
        }
        if (!part(s, w, BLOCK, 0)) return -1
        val f = bfile(c, bi, bj); val tmp = File(f.path + ".tmp")
        tmp.writeText(lines.joinToString("\n"))
        f.delete(); tmp.renameTo(f)
        synchronized(this) { mem.remove(bkey(bi, bj)) }
        return lines.size
    }


    /** Build 187: map items from another phone (a zip of block files). Returns null when taken, else the reason. */
    fun importZip(c: Context, zip: File): String? = try {
        var n = 0
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || !Regex("[A-Za-z0-9_.-]{1,40}\\.tsv").matches(e.name)) continue
                val f = File(dir(c), e.name); val tmp = File(f.path + ".tmp")
                tmp.outputStream().use { o -> z.copyTo(o, 1024 * 1024) }
                if (!f.exists() || tmp.length() >= f.length()) { f.delete(); tmp.renameTo(f) } else tmp.delete()
                n++
            }
        }
        synchronized(this) { mem.clear() }
        NovaLog.info("POI", "Map items taken from a zip: $n block file(s)")
        if (n == 0) "the file holds no map items" else null
    } catch (e: Throwable) { "the map items file could not be read: ${e.message}" }

    fun runAsync(c: Context, force: Boolean = false, done: ((String?) -> Unit)? = null) {
        if (running) { done?.invoke("already running"); return }
        val app = c.applicationContext
        kotlin.concurrent.thread(name = "PoiStore") { val r = run(app, force); done?.invoke(r) }
    }

    fun delete(c: Context) { synchronized(this) { mem.clear() }; dir(c).listFiles()?.forEach { it.delete() } }

    /** Every start / every few minutes on Wi-Fi: continue or refresh when due (only if the automatic map download is on). */
    fun autoAsync(c: Context) {
        try {
            if (running || !Prefs.novaMapAuto(c) || !UpdateFlow.onWifi(c) || SimNet.any || NovaTiles.busy || NetHealth.down) return
            if (NovaTiles.list(c).none { it.kind != "route" }) return
            runAsync(c)
        } catch (_: Throwable) {}
    }
}
