package com.nova.navigation

import android.content.ContentValues
import android.content.Context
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
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * Build 125 (B1, test): Nova's own offline map. The vector map tiles come from the free Protomaps basemap (OpenStreetMap data),
 * are read from its PMTiles file with range requests for one small area, and are kept in a database on the phone.
 * A tiny server that only listens on this phone (127.0.0.1) gives them to the Mapbox map, so the 750 Mapbox tile limit does not apply.
 */
object NovaTiles {
    const val ID = "nova_test"
    private const val MAXZ = 15
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    fun dbFile(c: Context): File = File(c.getExternalFilesDir("maps") ?: c.filesDir, "nova-test-map.db")
    fun hasMap(c: Context): Boolean = dbFile(c).exists() && dbFile(c).length() > 20_000

    fun sizeText(c: Context): String {
        val b = dbFile(c).length()
        return if (!dbFile(c).exists()) "" else if (b > 1_000_000) "${b / 1_000_000} MB" else "${b / 1000} KB"
    }

    fun info(c: Context): String {
        if (!hasMap(c)) return "No test area downloaded"
        return try {
            val db = SQLiteDatabase.openDatabase(dbFile(c).path, null, SQLiteDatabase.OPEN_READONLY)
            try {
                val cur = db.rawQuery("select v from meta where k='info'", null)
                val t = if (cur.moveToFirst()) cur.getString(0) else ""
                cur.close()
                "$t · ${sizeText(c)}"
            } finally { db.close() }
        } catch (e: Throwable) { sizeText(c) }
    }

    // ------------------------------------------------------------------ PMTiles (read over HTTP)

    private class Entry(val tileId: Long, val offset: Long, val length: Int, val run: Int)

    private class Remote(val url: String) {
        var rootOff = 0L; var rootLen = 0L; var leafOff = 0L; var dataOff = 0L
        var internalGz = false; var tileGz = false; var maxZoom = 0
        val dirs = ConcurrentHashMap<Long, List<Entry>>()

        fun range(off: Long, len: Long): ByteArray {
            val rq = Request.Builder().url(url).header("Range", "bytes=$off-${off + len - 1}").build()
            http.newCall(rq).execute().use { r ->
                if (r.code != 206) throw IOException("the map server answered HTTP ${r.code} to a range request")
                return r.body!!.bytes()
            }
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

    /** The newest daily build of the Protomaps basemap (looked up by date, newest first). */
    private fun latestBuild(): String? {
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        for (i in 0 until 45) {
            val u = "https://build.protomaps.com/${fmt.format(cal.time)}.pmtiles"
            try {
                val ok = http.newCall(Request.Builder().url(u).head().build()).execute().use { it.isSuccessful }
                if (ok) return u
            } catch (_: Throwable) { }
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return null
    }

    @Volatile var downloading = false

    /** Downloads one square area (km each way) around a point. Runs on its own thread; progress 0..100; onDone gets an error text or null. */
    fun download(c: Context, lat: Double, lon: Double, km: Double, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        if (downloading) { onDone("A download is already running."); return }
        downloading = true
        thread(name = "NovaTilesDownload") {
            var err: String? = null
            val part = File(dbFile(c).path + ".part")
            try {
                val url = latestBuild() ?: throw IOException("no map build found on the Protomaps server")
                NovaLog.info("NOVAMAP", "Using $url")
                val rem = Remote(url)
                rem.open()
                val dLat = km / 111.0
                val dLon = km / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
                val w = lon - dLon; val e = lon + dLon; val s = lat - dLat; val n = lat + dLat
                val maxz = minOf(MAXZ, rem.maxZoom)
                val list = ArrayList<IntArray>()
                for (z in 0..maxz) {
                    val x0 = lonToX(w, z); val x1 = lonToX(e, z); val y0 = latToY(n, z); val y1 = latToY(s, z)
                    for (x in x0..x1) for (y in y0..y1) list.add(intArrayOf(z, x, y))
                }
                part.delete()
                val db = SQLiteDatabase.openOrCreateDatabase(part, null)
                db.execSQL("create table tiles (z integer, x integer, y integer, d blob, primary key (z, x, y))")
                db.execSQL("create table meta (k text primary key, v text)")
                val total = list.size
                val done = AtomicInteger(0)
                val failed = AtomicInteger(0)
                val lastErr = arrayOfNulls<String>(1)
                val pool = Executors.newFixedThreadPool(4)
                for (t in list) {
                    pool.execute {
                        if (failed.get() > 25) return@execute
                        try {
                            val en = rem.find(tileId(t[0], t[1], t[2]))
                            if (en != null) {
                                val data = rem.tile(en)
                                val cv = ContentValues()
                                cv.put("z", t[0]); cv.put("x", t[1]); cv.put("y", t[2]); cv.put("d", data)
                                synchronized(db) { db.insertWithOnConflict("tiles", null, cv, SQLiteDatabase.CONFLICT_REPLACE) }
                            }
                        } catch (ex: Throwable) { failed.incrementAndGet(); lastErr[0] = ex.message }
                        val d = done.incrementAndGet()
                        if (d % 5 == 0 || d == total) onProgress(d * 100 / total)
                    }
                }
                pool.shutdown()
                pool.awaitTermination(20, TimeUnit.MINUTES)
                if (failed.get() > 25) { db.close(); part.delete(); throw IOException("too many tiles failed: ${lastErr[0]}") }
                val stamp = SimpleDateFormat("d MMM yyyy", Locale.US).format(java.util.Date())
                val ins = { k: String, v: String -> db.execSQL("insert or replace into meta (k, v) values (?, ?)", arrayOf(k, v)) }
                ins("gz", if (rem.tileGz) "1" else "0")
                ins("info", "${"%.0f".format(Locale.US, km * 2)} km area, $stamp, $total tiles")
                db.close()
                dbFile(c).delete()
                if (!part.renameTo(dbFile(c))) throw IOException("could not finish the file")
                resetDb()
                NovaLog.info("NOVAMAP", "Test area saved: ${info(c)}, ${failed.get()} tiles failed")
            } catch (ex: Throwable) {
                NovaLog.warn("NOVAMAP", "Download failed: ${ex.javaClass.simpleName} ${ex.message}")
                part.delete()
                err = "The map download failed: " + (ex.message ?: ex.javaClass.simpleName).take(120)
            } finally { downloading = false }
            onDone(err)
        }
    }

    fun delete(c: Context) { resetDb(); dbFile(c).delete(); NovaLog.info("NOVAMAP", "Test area deleted") }

    // ------------------------------------------------------------------ the tile server (this phone only)

    @Volatile private var server: ServerSocket? = null
    @Volatile var port = 0
    @Volatile private var rdb: SQLiteDatabase? = null
    @Volatile private var gz = true

    @Synchronized private fun resetDb() { try { rdb?.close() } catch (_: Throwable) {}; rdb = null }

    @Synchronized private fun readDb(c: Context): SQLiteDatabase? {
        rdb?.let { if (it.isOpen) return it }
        if (!hasMap(c)) return null
        val d = SQLiteDatabase.openDatabase(dbFile(c).path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val cur = d.rawQuery("select v from meta where k='gz'", null)
            gz = !cur.moveToFirst() || cur.getString(0) == "1"
            cur.close()
        } catch (_: Throwable) { }
        rdb = d
        return d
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
                if (z != null && x != null && y != null) {
                    val db = readDb(c)
                    if (db != null) {
                        val cur = db.rawQuery("select d from tiles where z=? and x=? and y=?", arrayOf(z.toString(), x.toString(), y.toString()))
                        if (cur.moveToFirst()) data = cur.getBlob(0)
                        cur.close()
                    }
                }
                if (data != null) send(s, 200, "OK", "application/x-protobuf", data, gz)
                else send(s, 404, "Not Found", "text/plain", ByteArray(0), false)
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

    /** The map style (Protomaps layers over the phone's own tiles), or null when no area is downloaded. */
    fun styleJson(c: Context, night: Boolean): String? {
        if (!hasMap(c)) return null
        return try {
            val p = ensureServer(c)
            val layers = c.assets.open("novamap/layers_" + (if (night) "dark" else "light") + ".json").bufferedReader().use { it.readText() }
            "{\"version\":8,\"name\":\"Nova offline map\",\"sources\":{\"protomaps\":{\"type\":\"vector\",\"tiles\":[\"http://127.0.0.1:$p/t/{z}/{x}/{y}.mvt\"],\"minzoom\":0,\"maxzoom\":15,\"attribution\":\"OpenStreetMap contributors\"}}," +
                "\"glyphs\":\"http://127.0.0.1:$p/f/{fontstack}/{range}.pbf\",\"layers\":" + layers + "}"
        } catch (e: Throwable) {
            NovaLog.warn("NOVAMAP", "Style not made: ${e.message}")
            null
        }
    }
}
