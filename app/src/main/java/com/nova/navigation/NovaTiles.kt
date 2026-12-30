package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.database.sqlite.SQLiteDatabase
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CountDownLatch
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Nova's own offline maps (build 126). The vector map tiles come from the free Protomaps basemap (OpenStreetMap data),
 * are read from its PMTiles file with range requests for one chosen box (an area around a point, a city or a country),
 * and are kept as one database file per map on the phone. A tiny server that only listens on this phone (127.0.0.1)
 * gives them to the Mapbox map, so the 750 Mapbox tile limit does not apply.
 */
object NovaTiles {
    const val ID = "nova_test"          // base map id (kept from the test build so a saved choice still works)
    private const val MAXZ = 15
    private const val TILE_CAP = 800_000L
    private const val CHUNK_GAP = 32_768L
    private const val CHUNK_MAX = 4_000_000L
    const val MAX_AGE = 7L * 24 * 3600 * 1000
    private const val WIFI_ONLY_ABOVE = 20_000_000L
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    @Volatile var cancelled = false
    @Volatile var busy = false
    fun cancel() { cancelled = true }

    // ------------------------------------------------------------------ the saved maps

    class MapInfo(
        val file: File, val name: String, val kind: String, val w: Double, val s: Double, val e: Double, val n: Double,
        val maxz: Int, val updated: Long, val bytes: Long, val store: File? = null
    ) {
        fun covers(lat: Double, lon: Double) = lat in s..n && lon in w..e
    }

    @Volatile private var cache: List<MapInfo>? = null
    fun invalidate() { cache = null }

    fun dir(c: Context): File {
        val d = c.getExternalFilesDir("maps") ?: File(c.filesDir, "maps")
        d.mkdirs()
        return d
    }

    fun slug(name: String): String {
        val s = name.lowercase(Locale.US).map { if (it.isLetterOrDigit()) it else '-' }.joinToString("").replace(Regex("-+"), "-").trim('-')
        return s.ifEmpty { "map" }.take(60)
    }

    fun mb(b: Long): String = when {
        b >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", b / 1e9)
        b >= 1_000_000L -> "${b / 1_000_000} MB"
        else -> "${b / 1000} KB"
    }

    internal fun readInfo(f: File): MapInfo? = try {
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val m = HashMap<String, String>()
            val cur = db.rawQuery("select k, v from meta", null)
            while (cur.moveToNext()) m[cur.getString(0)] = cur.getString(1)
            cur.close()
            val w = m["w"]?.toDoubleOrNull(); val s = m["s"]?.toDoubleOrNull(); val e = m["e"]?.toDoubleOrNull(); val n = m["n"]?.toDoubleOrNull()
            if (w == null || s == null || e == null || n == null || m["done"] != "1") null
            else MapInfo(f, m["name"] ?: f.nameWithoutExtension, m["kind"] ?: "place", w, s, e, n, m["maxz"]?.toIntOrNull() ?: MAXZ, m["updated"]?.toLongOrNull() ?: f.lastModified(), f.length())
        } finally { db.close() }
    } catch (_: Throwable) { null }

    /** True for a finished map written by builds 126 and 127: its tiles were read from the wrong place and cannot be drawn. */
    private fun oldFormat(f: File): Boolean = try {
        val db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            var v: String? = null
            val cur = db.rawQuery("select v from meta where k='v'", null)
            if (cur.moveToFirst()) v = cur.getString(0)
            cur.close()
            v != "2"
        } finally { db.close() }
    } catch (_: Throwable) { false }

    @Volatile private var removedOld = 0
    /** A one-time note when damaged maps of builds 126 and 127 were removed. */
    fun takeRemovedNote(): String? {
        val n = removedOld
        if (n <= 0) return null
        removedOld = 0
        return "Nova maps saved by builds 126 and 127 were damaged and were removed. Download them again in Settings 3.10."
    }

    @Synchronized fun list(c: Context): List<MapInfo> {
        cache?.let { return it }
        val d = dir(c)
        try { File(d, "nova-test-map.db").delete(); File(d, "nova-test-map.db.part").delete() } catch (_: Throwable) {}
        val out = ArrayList<MapInfo>()
        val seen = HashSet<String>()
        // Build 170: the maps live in Download/NovaNavigation/Maps
        try {
            for (f in DownloadStore.folder("Maps").listFiles() ?: emptyArray()) {
                if (!f.name.endsWith(".novamap") || !f.canRead()) continue
                var info = readInfo(f)
                if (info == null && f.length() > 0) {
                    // the system did not let SQLite open the file where it is: work on a private copy
                    val cp = File(File(c.filesDir, "mapcache").apply { mkdirs() }, f.name)
                    try { if (cp.length() != f.length()) f.copyTo(cp, true) } catch (_: Throwable) { cp.delete() }
                    info = readInfo(cp)?.let { MapInfo(cp, it.name, it.kind, it.w, it.s, it.e, it.n, it.maxz, it.updated, it.bytes) }
                }
                if (info != null) { out.add(MapInfo(info.file, info.name, info.kind, info.w, info.s, info.e, info.n, info.maxz, info.updated, f.length(), f)); seen.add(f.name) }
            }
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Maps folder not read: ${ex.message}") }
        for (f in d.listFiles() ?: emptyArray()) {
            if (f.name in seen) continue
            if (f.name.endsWith(".novamap.part")) { if (System.currentTimeMillis() - f.lastModified() > 14L * 24 * 3600 * 1000) f.delete(); continue }
            if (!f.name.endsWith(".novamap")) continue
            if (oldFormat(f)) {
                try { f.delete(); removedOld++; NovaLog.warn("NOVAMAP", "Removed ${f.name}: saved by build 126 or 127, its tiles are damaged") } catch (_: Throwable) {}
                continue
            }
            readInfo(f)?.let { out.add(it) }
        }
        out.sortByDescending { it.updated }
        // build 202: two files of the same map (for example one copied from another phone): the newest data is used
        val seenNames = HashSet<String>()
        val dedup = ArrayList<MapInfo>()
        for (m in out) { if (seenNames.add(m.name + "|" + m.kind)) dedup.add(m) else NovaLog.info("NOVAMAP", "${m.file.name} is an older copy of ${m.name}: the newer one is used") }
        cache = dedup
        return dedup
    }

    fun hasAny(c: Context): Boolean = list(c).isNotEmpty()
    fun totalBytes(c: Context): Long = list(c).sumOf { it.bytes }
    fun info(c: Context): String { val l = list(c); return if (l.isEmpty()) "No map downloaded" else "${l.size} · ${mb(totalBytes(c))}" }

    fun coversHere(c: Context): Boolean {
        val l = LocationHub.lastLoc ?: return hasAny(c)
        return list(c).any { it.covers(l.latitude, l.longitude) }
    }

    fun online(c: Context): Boolean = try {
        if (SimNet.noInternet) false else if (NetHealth.down) { NetHealth.tick(c); false } else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    } catch (_: Throwable) { true }

    /** True when there is no working internet and a saved Nova map covers the place: the Nova map is used by itself. */
    fun offlineSwitch(c: Context): Boolean = try { hasAny(c) && (!online(c) || NetShare.viaLink(c)) && coversHere(c) } catch (_: Throwable) { false }

    fun delete(c: Context, m: MapInfo) {
        resetDbs()
        m.file.delete()
        File(m.file.path + ".part").delete()
        val st = m.store
        if (st != null) { try { if (!st.delete()) DownloadStore.delete(c, "Maps", st.name) } catch (_: Throwable) {} }
        else try { DownloadStore.delete(c, "Maps", m.file.name) } catch (_: Throwable) {}
        invalidate()
        NovaLog.info("NOVAMAP", "Map deleted: ${m.name}")
    }

    // ------------------------------------------------------------------ PMTiles (read over HTTP)

    class Entry(val tileId: Long, val offset: Long, val length: Int, val run: Int)

    class Remote(val url: String) {
        var rootOff = 0L; var rootLen = 0L; var leafOff = 0L; var dataOff = 0L
        var internalGz = false; var tileGz = false; var maxZoom = 0
        val dirs = ConcurrentHashMap<Long, List<Entry>>()

        fun range(off: Long, len: Long): ByteArray {
            var last: Throwable? = null
            for (attempt in 0 until 3) {
                try {
                    val rq = Request.Builder().url(url).header("Range", "bytes=$off-${off + len - 1}").build()
                    http.newCall(rq).execute().use { r ->
                        if (r.code != 206) throw IOException("the map server answered HTTP ${r.code} to a range request")
                        val b = r.body!!.bytes()
                        if (b.size.toLong() != len) throw IOException("short read from the map server")
                        return b
                    }
                } catch (ex: Throwable) {
                    last = ex
                    if (cancelled) break
                    try { Thread.sleep(800L * (attempt + 1)) } catch (_: Throwable) {}
                }
            }
            throw IOException(last?.message ?: "the map server did not answer")
        }

        fun open() {
            val h = range(0, 127)
            if (String(h, 0, 7, Charsets.ISO_8859_1) != "PMTiles" || h[7].toInt() != 3) throw IOException("not a PMTiles version 3 file")
            val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            rootOff = bb.getLong(8); rootLen = bb.getLong(16); leafOff = bb.getLong(40); dataOff = bb.getLong(56)
            val ic = h[97].toInt(); val tc = h[98].toInt()
            if (ic !in 1..2 || tc !in 1..2) throw IOException("unsupported compression (internal $ic, tiles $tc)")
            internalGz = ic == 2; tileGz = tc == 2
            maxZoom = h[101].toInt() and 0xff
        }

        private fun readDir(raw: ByteArray): List<Entry> {
            val data = if (internalGz) GZIPInputStream(ByteArrayInputStream(raw)).readBytes() else raw
            var p = 0
            fun varint(): Long {
                var r = 0L; var s = 0
                while (true) {
                    val b = data[p++].toInt() and 0xff
                    r = r or ((b and 0x7f).toLong() shl s)
                    if ((b and 0x80) == 0) break
                    s += 7
                }
                return r
            }
            val n = varint().toInt()
            val ids = LongArray(n)
            var last = 0L
            for (i in 0 until n) { last += varint(); ids[i] = last }
            val runs = IntArray(n)
            for (i in 0 until n) runs[i] = varint().toInt()
            val lens = IntArray(n)
            for (i in 0 until n) lens[i] = varint().toInt()
            val offs = LongArray(n)
            for (i in 0 until n) { val v = varint(); offs[i] = if (v == 0L && i > 0) offs[i - 1] + lens[i - 1] else v - 1 }
            val out = ArrayList<Entry>(n)
            for (i in 0 until n) out.add(Entry(ids[i], offs[i], lens[i], runs[i]))
            return out
        }

        private fun dir(off: Long, len: Long): List<Entry> {
            val have = dirs[off]
            if (have != null) return have
            val d = readDir(range(off, len))
            dirs[off] = d
            return d
        }

        fun find(tileId: Long): Entry? {
            var off = rootOff; var len = rootLen
            for (depth in 0 until 4) {
                val d = dir(off, len)
                var lo = 0; var hi = d.size - 1; var idx = -1
                while (lo <= hi) {
                    val m = (lo + hi) ushr 1
                    if (d[m].tileId <= tileId) { idx = m; lo = m + 1 } else hi = m - 1
                }
                if (idx < 0) return null
                val e = d[idx]
                if (e.run > 0) return if (tileId < e.tileId + e.run) e else null
                off = leafOff + e.offset; len = e.length.toLong()
            }
            return null
        }

        fun tile(e: Entry): ByteArray = range(dataOff + e.offset, e.length.toLong())
    }


    // ------------------------------------------------------------------ Hilbert ids, tile numbers, newest map build

    /** Hilbert curve tile id used by PMTiles (port of the reference code). */
    private fun tileId(z: Int, x: Int, y: Int): Long {
        var acc = 0L
        for (t in 0 until z) acc += (1L shl t) * (1L shl t)
        val n = 1L shl z
        var tx = x.toLong(); var ty = y.toLong(); var d = 0L
        var s = n / 2
        while (s > 0) {
            val rx = if ((tx and s) > 0) 1L else 0L
            val ry = if ((ty and s) > 0) 1L else 0L
            d += s * s * ((3 * rx) xor ry)
            if (ry == 0L) {
                if (rx == 1L) { tx = n - 1 - tx; ty = n - 1 - ty }
                val tmp = tx; tx = ty; ty = tmp
            }
            s /= 2
        }
        return acc + d
    }

    private fun lonToX(lon: Double, z: Int): Int {
        val n = 1 shl z
        return floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
    }
    private fun latToY(lat: Double, z: Int): Int {
        val n = 1 shl z
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
    }

    @Volatile private var buildUrl: String? = null
    @Volatile private var buildAt = 0L

    /** The newest daily build of the Protomaps basemap (looked up by date, newest first; remembered for 6 hours). */
    private fun latestBuild(): String? {
        val have = buildUrl
        if (have != null && System.currentTimeMillis() - buildAt < 6L * 3600 * 1000) return have
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        for (i in 0 until 45) {
            val u = "https://build.protomaps.com/${fmt.format(cal.time)}.pmtiles"
            try {
                val ok = http.newCall(Request.Builder().url(u).head().build()).execute().use { it.isSuccessful }
                if (ok) { buildUrl = u; buildAt = System.currentTimeMillis(); return u }
            } catch (_: Throwable) { }
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return null
    }

    // ------------------------------------------------------------------ plan (find the tiles and the real size), then download

    class Item(val z: Int, val x: Int, val y: Int, val off: Long, val len: Int)

    class Plan(
        val name: String, val kind: String, val w: Double, val s: Double, val e: Double, val n: Double,
        val wantZ: Int, val maxz: Int, val url: String, val rem: Remote, val items: Array<Item>, val tiles: Int, val bytes: Long
    ) {
        val reduced: Boolean get() = maxz < minOf(wantZ, MAXZ)
        val bigDownload: Boolean get() = bytes > WIFI_ONLY_ABOVE
    }

    /** Build 161: when set before [plan], only the tiles this accepts (zoom, x, y) are taken from zoom 10 up (a strip along a route). Cleared by plan. */
    @Volatile var corridor: ((Int, Int, Int) -> Boolean)? = null

    fun detail(m: MapInfo): String = when {
        m.maxz >= 15 -> "street level"
        m.maxz >= 13 -> "streets"
        m.maxz >= 11 -> "main roads"
        else -> "overview"
    }

    fun lonTile(lon: Double, z: Int): Int = lonToX(lon, z)
    fun latTile(lat: Double, z: Int): Int = latToY(lat, z)

    /** Step 1: finds every tile of the box in the newest map and adds up the exact size. Small traffic (only the map's index). onDone gets (plan, error). */
    fun plan(c: Context, name: String, kind: String, w0: Double, s0: Double, e0: Double, n0: Double, wantZ: Int,
             onProgress: (Int) -> Unit, onDone: (Plan?, String?) -> Unit) {
        if (busy) { onDone(null, "A map job is already running."); return }
        busy = true; cancelled = false
        val keep = corridor
        corridor = null
        progressNote(c, name, -1)
        thread(name = "NovaTilesPlan") {
            var plan: Plan? = null
            var err: String? = null
            try {
                val url = latestBuild() ?: throw IOException("no map build found on the Protomaps server (check the internet)")
                val rem = Remote(url)
                rem.open()
                val w = w0.coerceIn(-180.0, 180.0); val e = e0.coerceIn(-180.0, 180.0)
                val s = s0.coerceIn(-85.0, 85.0); val n = n0.coerceIn(-85.0, 85.0)
                var maxz = minOf(wantZ, MAXZ, rem.maxZoom)
                fun count(z: Int): Long = (lonToX(e, z) - lonToX(w, z) + 1).toLong() * (latToY(s, z) - latToY(n, z) + 1).toLong()
                fun total(mz: Int): Long { var t = 0L; for (z in 0..mz) t += count(z); return t }
                while (keep == null && maxz > 8 && total(maxz) > TILE_CAP) maxz--
                val cols = ArrayList<IntArray>()
                for (z in 0..maxz) {
                    val x0 = lonToX(w, z); val x1 = lonToX(e, z); val y0 = latToY(n, z); val y1 = latToY(s, z)
                    for (x in x0..x1) cols.add(intArrayOf(z, x, y0, y1))
                }
                val list = java.util.Collections.synchronizedList(ArrayList<Item>())
                val pool = Executors.newFixedThreadPool(4)
                val doneCols = AtomicInteger(0)
                val failed = AtomicInteger(0)
                val lastErr = arrayOfNulls<String>(1)
                for (cl in cols) {
                    pool.execute {
                        if (cancelled || failed.get() > 5) return@execute
                        try {
                            val local = ArrayList<Item>()
                            for (y in cl[2]..cl[3]) {
                                if (keep != null && cl[0] >= 10 && !keep(cl[0], cl[1], y)) continue
                                val en = rem.find(tileId(cl[0], cl[1], y))
                                if (en != null) local.add(Item(cl[0], cl[1], y, rem.dataOff + en.offset, en.length))
                            }
                            list.addAll(local)
                        } catch (ex: Throwable) { failed.incrementAndGet(); lastErr[0] = ex.message }
                        val d = doneCols.incrementAndGet()
                        if (d % 20 == 0 || d == cols.size) onProgress(d * 100 / cols.size)
                    }
                }
                pool.shutdown()
                pool.awaitTermination(30, TimeUnit.MINUTES)
                if (cancelled) throw IOException("Cancelled.")
                if (failed.get() > 5) throw IOException("the map server did not answer: ${lastErr[0]}")
                val arr = list.toTypedArray()
                arr.sortBy { it.off }
                var bytes = 0L; var lastOff = -1L; var lastLen = -1
                for (a in arr) {
                    if (a.off != lastOff || a.len != lastLen) { bytes += a.len; lastOff = a.off; lastLen = a.len }
                }
                if (arr.isEmpty()) throw IOException("the map has no tiles for this place")
                plan = Plan(name, kind, w, s, e, n, wantZ, maxz, url, rem, arr, arr.size, bytes)
                NovaLog.info("NOVAMAP", "Plan for $name: ${arr.size} tiles, ${mb(bytes)}, zoom up to $maxz")
            } catch (ex: Throwable) {
                NovaLog.warn("NOVAMAP", "Plan failed: ${ex.javaClass.simpleName} ${ex.message}")
                err = if (cancelled) "Cancelled." else "The map check failed: " + (ex.message ?: ex.javaClass.simpleName).take(120)
            } finally { busy = false }
            if (plan == null) clearProgress(c)
            onDone(plan, err)
        }
    }

    private class Chunk(val start: Long, var end: Long, val from: Int, var to: Int)

    private fun partMatches(part: File, p: Plan): Boolean = try {
        val db = SQLiteDatabase.openDatabase(part.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val m = HashMap<String, String>()
            val cur = db.rawQuery("select k, v from meta", null)
            while (cur.moveToNext()) m[cur.getString(0)] = cur.getString(1)
            cur.close()
            m["v"] == "2" && m["url"] == p.url && m["w"] == p.w.toString() && m["s"] == p.s.toString() && m["e"] == p.e.toString() && m["n"] == p.n.toString() && m["maxz"] == p.maxz.toString()
        } finally { db.close() }
    } catch (_: Throwable) { false }

    /** Step 2: downloads the tiles of a plan in big pieces into <name>.novamap (a half-finished file is continued next time). onDone gets an error text or null. */
    fun execute(c: Context, p: Plan, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        if (busy) { onDone("A map job is already running."); return }
        busy = true; cancelled = false
        thread(name = "NovaTilesDownload") {
            var err: String? = null
            var db: SQLiteDatabase? = null
            val fin = File(dir(c), slug(p.name) + ".novamap")
            val part = File(fin.path + ".part")
            try {
                PendingDl.novaAdd(c, p)
                val free = dir(c).usableSpace
                if (p.bytes + p.bytes / 5 + 30_000_000L > free) throw IOException("not enough free space on the phone (needs about ${mb(p.bytes)}, free ${mb(free)})")
                if (part.exists() && !partMatches(part, p)) part.delete()
                val d = SQLiteDatabase.openOrCreateDatabase(part, null)
                db = d
                d.execSQL("create table if not exists tiles (z integer, x integer, y integer, d blob, primary key (z, x, y))")
                d.execSQL("create table if not exists meta (k text primary key, v text)")
                val setMeta = { k: String, v: String -> d.execSQL("insert or replace into meta (k, v) values (?, ?)", arrayOf(k, v)) }
                setMeta("v", "2"); setMeta("url", p.url); setMeta("w", p.w.toString()); setMeta("s", p.s.toString()); setMeta("e", p.e.toString()); setMeta("n", p.n.toString()); setMeta("maxz", p.maxz.toString())

                val chunks = ArrayList<Chunk>()
                var cur: Chunk? = null
                for (i in p.items.indices) {
                    val a = p.items[i]
                    val aEnd = a.off + a.len
                    val cc = cur
                    if (cc != null && a.off <= cc.end + CHUNK_GAP && aEnd - cc.start <= CHUNK_MAX) {
                        if (aEnd > cc.end) cc.end = aEnd
                        cc.to = i
                    } else {
                        val nc = Chunk(a.off, aEnd, i, i)
                        chunks.add(nc); cur = nc
                    }
                }
                var totalB = 0L
                for (ch in chunks) totalB += ch.end - ch.start
                if (totalB < 1) totalB = 1
                val doneB = AtomicLong(0)
                val failed = AtomicInteger(0)
                val lastErr = arrayOfNulls<String>(1)
                val ins = d.compileStatement("insert or replace into tiles (z, x, y, d) values (?, ?, ?, ?)")
                val pool = Executors.newFixedThreadPool(4)
                for (ch in chunks) {
                    pool.execute {
                        if (cancelled || failed.get() > 0) return@execute
                        try {
                            val f0 = p.items[ch.from]
                            var have = false
                            synchronized(d) {
                                val q = d.rawQuery("select 1 from tiles where z=? and x=? and y=?", arrayOf(f0.z.toString(), f0.x.toString(), f0.y.toString()))
                                have = q.moveToFirst(); q.close()
                            }
                            if (!have) {
                                var data: ByteArray? = null
                                var tries = 0
                                while (data == null) {
                                    try { data = p.rem.range(ch.start, ch.end - ch.start) }
                                    catch (ex2: Throwable) {
                                        tries++
                                        if (tries >= 4 || cancelled) throw ex2
                                        NovaLog.info("NOVAMAP", "Piece failed (${ex2.message}), trying again in ${tries * 5} s")
                                        Thread.sleep(tries * 5000L)
                                    }
                                }
                                synchronized(d) {
                                    d.beginTransaction()
                                    try {
                                        for (i in ch.from..ch.to) {
                                            val a = p.items[i]
                                            val o = (a.off - ch.start).toInt()
                                            ins.clearBindings()
                                            ins.bindLong(1, a.z.toLong()); ins.bindLong(2, a.x.toLong()); ins.bindLong(3, a.y.toLong())
                                            ins.bindBlob(4, data!!.copyOfRange(o, o + a.len))
                                            ins.executeInsert()
                                        }
                                        d.setTransactionSuccessful()
                                    } finally { d.endTransaction() }
                                }
                            }
                        } catch (ex: Throwable) { failed.incrementAndGet(); lastErr[0] = ex.message }
                        val dn = doneB.addAndGet(ch.end - ch.start)
                        val pc = (dn * 100 / totalB).toInt().coerceIn(0, 100); onProgress(pc); progressNote(c, p.name, pc)
                    }
                }
                pool.shutdown()
                pool.awaitTermination(90, TimeUnit.MINUTES)
                if (cancelled) throw IOException("Cancelled. Start it again to continue.")
                if (failed.get() > 0) throw IOException("the download was interrupted (${lastErr[0]}). Start it again to continue.")
                ins.close()
                setMeta("name", p.name); setMeta("kind", p.kind); setMeta("updated", System.currentTimeMillis().toString())
                setMeta("gz", if (p.rem.tileGz) "1" else "0"); setMeta("tiles", p.tiles.toString()); setMeta("done", "1")
                d.close(); db = null
                resetDbs()
                // build 202: the file name carries the date and time of the data: <name>_yyyyMMdd-HHmm.novamap (the same date is inside the file)
                val stampNow = java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(java.util.Date())
                val dated = File(dir(c), slug(p.name) + "_" + stampNow + ".novamap")
                dated.delete()
                if (!part.renameTo(dated)) throw IOException("could not finish the file")
                invalidate()
                PendingDl.remove(c, PendingDl.novaKey(p.name))
                NovaLog.info("NOVAMAP", "Map saved: ${p.name}, ${mb(dated.length())}, ${p.tiles} tiles, zoom up to ${p.maxz}, file ${dated.name}")
                retireOlder(c, p.name, p.kind, dated.name)
                publish(c, dated)
                try { if (p.kind == "country") OfflineKit.afterMap(c, p.name) else if (p.kind != "route") OfflineKit.afterOther(c, p.name, p.kind, (p.s + p.n) / 2, (p.w + p.e) / 2) } catch (_: Throwable) {}
            } catch (ex: Throwable) {
                NovaLog.warn("NOVAMAP", "Download failed: ${ex.javaClass.simpleName} ${ex.message}")
                try { db?.close() } catch (_: Throwable) {}
                if (ex.message?.startsWith("Cancelled") == true) { PendingDl.remove(c, PendingDl.novaKey(p.name)); }
                err = (if (ex.message?.startsWith("Cancelled") == true) "" else "The map download failed: ") + (ex.message ?: ex.javaClass.simpleName).take(160)
            } finally { busy = false; clearProgress(c) }
            onDone(err)
        }
    }

    /** Plan and download again with the saved box (the same name, so the old file is replaced only when the new one is complete). */
    fun updateMap(c: Context, m: MapInfo, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        plan(c, m.name, m.kind, m.w, m.s, m.e, m.n, m.maxz, { }) { p, e1 ->
            if (p == null) onDone(e1) else execute(c, p, onProgress, onDone)
        }
    }

    // ------------------------------------------------------------------ automatic update on Wi-Fi

    @Volatile private var autoRunning = false

    /** Build 170: moves a finished map into Download/NovaNavigation/Maps; the private copy is removed only when the public one has the same size. */
    /** Build 202: every older file of the same map (old plain name or an older dated name) leaves the Maps folder: a country map is kept once in Maps/Previous, the others are deleted. */
    private fun retireOlder(c: Context, name: String, kind: String, keepName: String) {
        try {
            val rx = Regex("^" + Regex.escape(slug(name)) + "(_\\d{8}-\\d{4})?\\.novamap$")
            val pub = DownloadStore.folder("Maps")
            for (f in pub.listFiles() ?: emptyArray()) {
                if (f.name == keepName || !rx.matches(f.name)) continue
                if (kind == "country") keepPrevious(c, f.name) else DownloadStore.delete(c, "Maps", f.name)
            }
            for (f in dir(c).listFiles() ?: emptyArray()) if (f.name != keepName && rx.matches(f.name)) f.delete()
            invalidate()
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Older files of $name not removed: ${ex.message}") }
    }

    /** Build 187: before a country map is replaced, the map that is there is kept once in Maps/Previous with its date and time; the copy before it is deleted. */
    fun keepPrevious(c: Context, name: String) {
        try {
            val old = File(DownloadStore.folder("Maps"), name)
            if (!old.exists() || old.length() == 0L) return
            val dm = Regex("^(.*)_(\\d{8}-\\d{4})\\.novamap$").find(name)
            val stamp = dm?.groupValues?.get(2) ?: java.text.SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(java.util.Date(old.lastModified()))
            val base = dm?.groupValues?.get(1) ?: name.removeSuffix(".novamap")
            val rx = Regex("^" + Regex.escape(base) + "-\\d{8}-\\d{4}\\.novamap$")
            for (f in DownloadStore.folder("Maps/Previous").listFiles() ?: emptyArray()) if (rx.matches(f.name)) DownloadStore.delete(c, "Maps/Previous", f.name)
            if (DownloadStore.copyFile(c, "Maps/Previous", "$base-$stamp.novamap", old, "application/octet-stream")) {
                DownloadStore.delete(c, "Maps", name)
                invalidate()
                NovaLog.info("NOVAMAP", "The old $name is kept in Maps/Previous as $base-$stamp.novamap")
            }
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Old map not kept: ${ex.message}") }
    }

    fun publish(c: Context, f: File): Boolean {
        return try {
            if (!f.exists()) return false
            resetDbs()
            if (!DownloadStore.copyFile(c, "Maps", f.name, f, "application/octet-stream")) {
                NovaLog.warn("NOVAMAP", "Could not put ${f.name} in Download/NovaNavigation/Maps: the map stays in the app folder")
                return false
            }
            val pub = File(DownloadStore.folder("Maps"), f.name)
            val ok = if (pub.exists()) pub.length() == f.length() else DownloadStore.sizeOf(c, "Maps", f.name) == f.length()
            if (!ok) { NovaLog.warn("NOVAMAP", "The copy of ${f.name} in Maps has another size: the app copy is kept"); return false }
            f.delete(); invalidate()
            NovaLog.info("NOVAMAP", "${f.name} is now in Download/NovaNavigation/Maps")
            true
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Publish failed: ${ex.message}"); false }
    }

    /** Build 170: once per start, finished maps still in the private folder (older builds) move to Download/NovaNavigation/Maps. */
    fun migratePrivate(c: Context) {
        try {
            if (busy) return
            var moved = 0
            for (f in dir(c).listFiles() ?: emptyArray()) {
                if (!f.name.endsWith(".novamap") || readInfo(f) == null) continue
                if (publish(c, f)) moved++
            }
            if (moved > 0) NovaLog.info("NOVAMAP", "$moved map(s) moved to Download/NovaNavigation/Maps")
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Move failed: ${ex.message}") }
    }

    @Volatile private var lastPct = -1
    @Volatile private var lastNoteAt = 0L
    private fun noteChannel(c: Context): NotificationManager {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("novamap", "Nova offline maps", NotificationManager.IMPORTANCE_LOW))
        return nm
    }

    /** Build 170: a visible notification with a progress bar while a map downloads or updates (pct -1 = checking). */
    fun progressNote(c: Context, name: String, pct: Int) {
        try {
            val now = System.currentTimeMillis()
            if (pct == lastPct || (pct in 1..99 && now - lastNoteAt < 1500)) return
            lastPct = pct; lastNoteAt = now
            try { PendingDl.setPct(c, name, pct) } catch (_: Throwable) {}
            val b = Notification.Builder(c, "novamap").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(T.t("Nova offline maps"))
                .setContentText((if (pct < 0) T.t("Checking") else T.t("Downloading")) + ": " + name + (if (pct >= 0) " $pct %" else ""))
                .setOnlyAlertOnce(true).setOngoing(true)
            if (pct < 0) b.setProgress(0, 0, true) else b.setProgress(100, pct, false)
            noteChannel(c).notify(83, b.build())
        } catch (_: Throwable) {}
    }

    fun clearProgress(c: Context) {
        try { lastPct = -1; noteChannel(c).cancel(83) } catch (_: Throwable) {}
    }

    @Volatile private var startNoted = false
    /** Build 170: once per start, a notice that says if the offline map of this country is there, when it was updated and when the next update is due. */
    fun startNote(c: Context) {
        if (startNoted) return
        startNoted = true
        val app = c.applicationContext
        thread(name = "NovaMapStartNote") {
            try { DownloadStore.cleanPrivate(app) } catch (_: Throwable) {}
            try { migratePrivate(app) } catch (_: Throwable) {}
            try { MapFolder.scan(app) } catch (_: Throwable) {}
            try { PendingDl.resumeAsync(app) } catch (_: Throwable) {}
            try { NovaPlaces.prepareAsync(app) } catch (_: Throwable) {}
            try { PoiStore.autoAsync(app) } catch (_: Throwable) {}
            try { RoutePack.autoAsync(app) } catch (_: Throwable) {}
            try { DownloadMirror.run(app) } catch (_: Throwable) {}
            try {
                val code = CountryGuard.home(app, null) ?: return@thread
                val label = CountryGuard.label(code)
                val shown = CountryNames.mapLabel(CountryNames.name(code))
                val m = list(app).firstOrNull { it.kind == "country" && (CountryNames.isoOf(it.name) == code || it.name.startsWith(label)) }
                val text = when {
                    m == null && !Prefs.novaMapAuto(app) -> "$shown: no offline map yet. Automatic map download is off."
                    m == null -> "$shown: no offline map yet. It downloads by itself when the phone is on Wi-Fi."
                    else -> {
                        val age = (System.currentTimeMillis() - m.updated) / 86_400_000L
                        val left = (7L - age).coerceAtLeast(0)
                        val fmt = java.text.SimpleDateFormat("d MMM yyyy", Locale.US).format(java.util.Date(m.updated))
                        "$shown offline map is ready (${mb(m.bytes)}, updated $fmt). " + (if (left == 0L) "Next update: at the next Wi-Fi." else "Next update in $left day(s).")
                    }
                }
                NovaLog.info("NOVAMAP", "Start: $text")
                val b = Notification.Builder(app, "novamap").setSmallIcon(app.applicationInfo.icon)
                    .setContentTitle(T.t("Nova offline maps")).setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text)).setOnlyAlertOnce(true).setTimeoutAfter(10 * 60_000L)
                noteChannel(app).notify(84, b.build())
            } catch (_: Throwable) {}
        }
    }

    fun notifyPublic(c: Context, text: String) = notifyDone(c, text)

    private fun notifyDone(c: Context, text: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("novamap", "Nova offline maps", NotificationManager.IMPORTANCE_LOW))
            val n = Notification.Builder(c, "novamap").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(T.t("Nova offline maps")).setContentText(text)
                .setOnlyAlertOnce(true).setTimeoutAfter(10 * 60_000L).build()
            nm.notify(80, n)
        } catch (_: Throwable) {}
    }

    /** Blocking: refreshes the maps older than 7 days, one after the other, only while the phone is on unmetered Wi-Fi. Call from a thread. */
    fun autoUpdateRun(c: Context) {
        try {
            if (!Prefs.novaMapAuto(c) || autoRunning || busy || Feature.paused(c, "Automatic map updates")) return
            if (!UpdateFlow.onWifi(c)) return
            // build 202: one automatic try per map per 7 days, and none after 2 failures in a row (until the person updates by hand)
            val due = list(c).filter { System.currentTimeMillis() - it.updated > MAX_AGE && (it.kind != "route" || Prefs.routeMapStrip(c)) && AutoGate.allowed(c, "nova:" + it.name, AutoGate.WEEK, 2, it.updated) }
            if (due.isEmpty()) return
            autoRunning = true
            for (m in due) {
                if (!UpdateFlow.onWifi(c) || !Prefs.novaMapAuto(c)) break
                NovaLog.info("NOVAMAP", "Automatic update of ${m.name} (older than 7 days, on Wi-Fi)")
                val latch = CountDownLatch(1)
                var res: String? = "x"
                AutoGate.attempt(c, "nova:" + m.name)
                updateMap(c, m, { }) { err -> res = err; latch.countDown() }
                latch.await(3, TimeUnit.HOURS)
                AutoGate.result(c, "nova:" + m.name, res == null)
                if (res == null) Feature.ok(c, "Automatic map updates") else Feature.fail(c, "Automatic map updates", (res ?: "").take(60))
                if (res == null) notifyDone(c, T.t("Map updated") + ": " + m.name)
                else { NovaLog.warn("NOVAMAP", "Automatic update of ${m.name} stopped: $res"); break }
            }
        } catch (ex: Throwable) {
            NovaLog.warn("NOVAMAP", "Automatic update failed: ${ex.message}")
        } finally { autoRunning = false }
    }

    fun autoUpdateAsync(c: Context) {
        if (autoRunning || busy || !Prefs.novaMapAuto(c)) return
        if (list(c).none { System.currentTimeMillis() - it.updated > MAX_AGE && AutoGate.allowed(c, "nova:" + it.name, AutoGate.WEEK, 2, it.updated) }) return
        val app = c.applicationContext
        thread(name = "NovaTilesAuto") { autoUpdateRun(app) }
    }

    // ------------------------------------------------------------------ the tile server (this phone only)

    @Volatile private var server: ServerSocket? = null
    @Volatile var port = 0

    private class Src(val db: SQLiteDatabase, val gz: Boolean)
    @Volatile private var srcs: List<Src>? = null

    @Synchronized fun resetDbs() {
        try { srcs?.forEach { try { it.db.close() } catch (_: Throwable) {} } } catch (_: Throwable) {}
        srcs = null
    }

    @Synchronized private fun sources(c: Context): List<Src> {
        srcs?.let { return it }
        val out = ArrayList<Src>()
        for (m in list(c)) {
            try {
                val d = SQLiteDatabase.openDatabase(m.file.path, null, SQLiteDatabase.OPEN_READONLY)
                var gz = true
                try {
                    val cur = d.rawQuery("select v from meta where k='gz'", null)
                    if (cur.moveToFirst()) gz = cur.getString(0) == "1"
                    cur.close()
                } catch (_: Throwable) { }
                out.add(Src(d, gz))
                selfTest(m.name, d)
            } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Could not open ${m.name}: ${ex.message}") }
        }
        srcs = out
        return out
    }

    @Synchronized fun ensureServer(c: Context): Int {
        val cur = server
        if (cur != null && !cur.isClosed) return port
        val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = ss; port = ss.localPort
        val app = c.applicationContext
        thread(isDaemon = true, name = "NovaTileServer") {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    thread(isDaemon = true) { handle(app, s) }
                } catch (_: Throwable) { }
            }
        }
        NovaLog.info("NOVAMAP", "Tile server on 127.0.0.1:$port")
        return port
    }

    private val badCount = AtomicInteger(0)
    private val okLogged = AtomicInteger(0)
    private fun badTile(z: Int?, x: Int?, y: Int?, raw: ByteArray, why: String?) {
        if (badCount.getAndIncrement() >= 12) return
        val head = raw.take(8).joinToString(" ") { String.format("%02x", it.toInt() and 0xff) }
        NovaLog.warn("NOVAMAP", "Bad tile $z/$x/$y: ${raw.size} bytes, starts $head, $why")
    }

    /** One test tile per saved map, logged once, so a problem can be seen from the log. */
    private fun selfTest(name: String, d: SQLiteDatabase) {
        try {
            val cur = d.rawQuery("select z, x, y, d from tiles where z >= 10 limit 1", null)
            if (cur.moveToFirst()) {
                val raw = cur.getBlob(3)
                val head = raw.take(4).joinToString(" ") { String.format("%02x", it.toInt() and 0xff) }
                var res: String
                try {
                    val plain = if (raw.size >= 2 && (raw[0].toInt() and 0xff) == 0x1f && (raw[1].toInt() and 0xff) == 0x8b)
                        GZIPInputStream(ByteArrayInputStream(raw)).readBytes() else raw
                    res = "unpacks to ${plain.size} bytes"
                } catch (ex: Throwable) { res = "does NOT unpack (${ex.message})" }
                NovaLog.info("NOVAMAP", "Self-test $name: tile ${cur.getInt(0)}/${cur.getInt(1)}/${cur.getInt(2)}, ${raw.size} bytes, starts $head, $res")
            } else NovaLog.warn("NOVAMAP", "Self-test $name: no tile found at zoom 10 or more")
            cur.close()
        } catch (ex: Throwable) { NovaLog.warn("NOVAMAP", "Self-test $name failed: ${ex.message}") }
    }

    private fun send(s: Socket, code: Int, msg: String, type: String, body: ByteArray, gzip: Boolean) {
        val head = "HTTP/1.1 $code $msg\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            (if (gzip) "Content-Encoding: gzip\r\n" else "") + "Connection: close\r\n\r\n"
        val o = s.getOutputStream()
        o.write(head.toByteArray(Charsets.ISO_8859_1)); o.write(body); o.flush()
    }

    private fun handle(c: Context, s: Socket) {
        try {
            s.soTimeout = 15000
            val rd = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val line = rd.readLine() ?: return
            while (true) { val h = rd.readLine() ?: break; if (h.isEmpty()) break }
            val path = line.split(" ").getOrNull(1) ?: ""
            if (path.startsWith("/t/")) {
                val p = path.removePrefix("/t/").substringBefore('?').removeSuffix(".mvt").split("/")
                val z = p.getOrNull(0)?.toIntOrNull(); val x = p.getOrNull(1)?.toIntOrNull(); val y = p.getOrNull(2)?.toIntOrNull()
                var data: ByteArray? = null
                var gz = true
                if (z != null && x != null && y != null) {
                    for (src in sources(c)) {
                        val cur = src.db.rawQuery("select d from tiles where z=? and x=? and y=?", arrayOf(z.toString(), x.toString(), y.toString()))
                        if (cur.moveToFirst()) { data = cur.getBlob(0); gz = src.gz }
                        cur.close()
                        if (data != null) break
                    }
                }
                val raw = data
                if (raw != null && raw.isNotEmpty()) {
                    // The phone unpacks the tile itself, so the map engine always gets plain data (no content decoding on its side).
                    var body: ByteArray = raw
                    var good = true
                    if (raw.size >= 2 && (raw[0].toInt() and 0xff) == 0x1f && (raw[1].toInt() and 0xff) == 0x8b) {
                        try { body = GZIPInputStream(ByteArrayInputStream(raw)).readBytes() }
                        catch (ex: Throwable) { good = false; badTile(z, x, y, raw, ex.message) }
                    } else if (gz) {
                        good = false; badTile(z, x, y, raw, "marked packed but no gzip header")
                    }
                    if (good) {
                        if (okLogged.getAndIncrement() < 3) NovaLog.info("NOVAMAP", "Tile $z/$x/$y sent: ${raw.size} bytes stored, ${body.size} bytes plain")
                        send(s, 200, "OK", "application/x-protobuf", body, false)
                    } else send(s, 404, "Not Found", "text/plain", ByteArray(0), false)
                } else {
                    if (raw != null) badTile(z, x, y, raw, "empty tile")
                    send(s, 404, "Not Found", "text/plain", ByteArray(0), false)
                }
            } else if (path.startsWith("/f/")) {
                val parts = path.removePrefix("/f/").substringBefore('?').split("/")
                val stack = java.net.URLDecoder.decode(parts.getOrNull(0) ?: "", "UTF-8").substringBefore(',').trim()
                val range = parts.getOrNull(1) ?: ""
                var data = ByteArray(0)
                try { data = c.assets.open("novamap/fonts/$stack/$range").use { it.readBytes() } } catch (_: Throwable) { }
                send(s, 200, "OK", "application/x-protobuf", data, false)
            } else send(s, 404, "Not Found", "text/plain", ByteArray(0), false)
        } catch (_: Throwable) {
        } finally { try { s.close() } catch (_: Throwable) {} }
    }

    /** The map style (Protomaps layers over the phone's own tiles), or null when no map is saved. */
    fun styleJson(c: Context, night: Boolean): String? {
        val maps = list(c)
        if (maps.isEmpty()) return null
        return try {
            val p = ensureServer(c)
            val maxz = maps.maxOf { it.maxz }.coerceIn(5, 15)
            val dark = night && !Prefs.offlineDay(c)
            val layers = c.assets.open("novamap/layers_" + (if (dark) "dark" else "light") + ".json").bufferedReader().use { it.readText() }
            "{\"version\":8,\"name\":\"Nova offline map\",\"sources\":{\"protomaps\":{\"type\":\"vector\",\"tiles\":[\"http://127.0.0.1:$p/t/{z}/{x}/{y}.mvt\"],\"minzoom\":0,\"maxzoom\":$maxz,\"attribution\":\"OpenStreetMap contributors\"}}," +
                "\"glyphs\":\"http://127.0.0.1:$p/f/{fontstack}/{range}.pbf\",\"layers\":" + layers + "}"
        } catch (e: Throwable) {
            NovaLog.warn("NOVAMAP", "Style not made: ${e.message}")
            null
        }
    }
}
