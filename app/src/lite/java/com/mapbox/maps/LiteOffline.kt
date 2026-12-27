package com.mapbox.maps

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mapbox.geojson.Geometry
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan
import kotlin.math.PI
import kotlin.math.cos

/**
 * Nova Lite offline maps: an area is saved as Mapbox map pictures (256 px tiles) of each chosen style (streets, night, satellite)
 * in a folder per area under files/lite_offline. The map reads them first, so it also works with no internet. Needs the Mapbox key:
 * OpenStreetMap does not allow bulk downloads.
 */
internal object LiteOffline {
    class Job { @Volatile var cancelled = false }

    private const val MAX_TILES = 450_000
    private var dirs: List<File> = emptyList()
    @Volatile private var dirsStamp = 0L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .addInterceptor(com.nova.navigation.NetShare.interceptor)
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", "NovaNavigationLite/1.0 (Android)").build()) }
            .build()
    }

    private fun root(): File? {
        val app = com.nova.navigation.NovaApp.instance ?: return null
        return File(app.filesDir, "lite_offline").also { it.mkdirs() }
    }

    fun styleKey(path: String) = path.replace('/', '_')
    private fun regionKey(id: String) = Integer.toHexString(id.hashCode()) + "_" + id.length

    private fun regionDirs(): List<File> {
        val r = root() ?: return emptyList()
        val now = System.currentTimeMillis()
        if (now - dirsStamp < 3000) return dirs
        dirs = (r.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.endsWith(".part") && File(it, "meta.txt").exists() }
        dirsStamp = now
        return dirs
    }

    private fun invalidate() { dirsStamp = 0L }

    private fun tileFile(style: String, z: Int, x: Int, y: Int): File? {
        for (d in regionDirs()) {
            val f = File(d, "$style/$z/$x/$y.t")
            if (f.exists()) return f
        }
        return null
    }

    /** A saved tile, or a blurrier piece of a saved tile of a lower zoom when the exact one was not saved. */
    fun bitmap(style: String, z: Int, x: Int, y: Int, opaque: Boolean): Bitmap? {
        if (regionDirs().isEmpty()) return null
        val o = BitmapFactory.Options().apply { inPreferredConfig = if (opaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888 }
        try {
            val f = tileFile(style, z, x, y)
            if (f != null) { val b = BitmapFactory.decodeFile(f.path, o); if (b != null) return b }
        } catch (_: Throwable) {}
        return null
    }

    fun parentBitmap(style: String, z: Int, x: Int, y: Int, opaque: Boolean): Bitmap? {
        if (regionDirs().isEmpty()) return null
        val o = BitmapFactory.Options().apply { inPreferredConfig = if (opaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888 }
        for (k in 1..3) {
            val pz = z - k
            if (pz < 0) break
            val px = x shr k
            val py = y shr k
            try {
                val f = tileFile(style, pz, px, py) ?: continue
                val src = BitmapFactory.decodeFile(f.path, o) ?: continue
                val sub = src.width shr k
                if (sub < 8) continue
                val sx = (x - (px shl k)) * sub
                val sy = (y - (py shl k)) * sub
                val part = Bitmap.createBitmap(src, sx, sy, sub, sub)
                return Bitmap.createScaledBitmap(part, 256, 256, true)
            } catch (_: Throwable) {}
        }
        return null
    }

    fun regions(): List<Pair<String, Long>> {
        invalidate()
        val out = ArrayList<Pair<String, Long>>()
        for (d in regionDirs()) {
            try {
                val lines = File(d, "meta.txt").readLines()
                if (lines.size >= 2) out.add(Pair(lines[0], lines[1].toLongOrNull() ?: 0L))
            } catch (_: Throwable) {}
        }
        return out
    }

    fun sizeOf(id: String): Long {
        val r = root() ?: return 0L
        return try { File(File(r, regionKey(id)), "meta.txt").readLines().getOrNull(1)?.toLongOrNull() ?: 0L } catch (_: Throwable) { 0L }
    }

    fun remove(id: String) {
        val r = root() ?: return
        File(r, regionKey(id)).deleteRecursively()
        invalidate()
    }

    // ---------------------------------------------------------------- tile list of an area

    private fun rings(g: Geometry): List<List<Point>> = when (g) {
        is Polygon -> listOf(g.coordinates()[0])
        is MultiPolygon -> g.coordinates().map { it[0] }
        else -> emptyList()
    }

    private fun tx(lon: Double, n: Int) = (lon + 180.0) / 360.0 * n
    private fun ty(lat: Double, n: Int): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * n
    }

    private fun inside(rings: List<DoubleArray>, px: Double, py: Double): Boolean {
        for (ring in rings) {
            var c = false
            val m = ring.size / 2
            var j = m - 1
            for (i in 0 until m) {
                val xi = ring[i * 2]; val yi = ring[i * 2 + 1]
                val xj = ring[j * 2]; val yj = ring[j * 2 + 1]
                if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) c = !c
                j = i
            }
            if (c) return true
        }
        return false
    }

    private fun key(z: Int, x: Int, y: Int): Long = (z.toLong() shl 56) or (x.toLong() shl 28) or y.toLong()

    /** Tiles of zoom minZ..maxZ that touch the area, or null when the area is far too large. */
    private fun tilesFor(rs: List<List<Point>>, minZ: Int, maxZ: Int): LongArray? {
        val out = ArrayList<Long>()
        for (z in minZ..maxZ) {
            val n = 1 shl z
            val proj = rs.map { ring ->
                val a = DoubleArray(ring.size * 2)
                ring.forEachIndexed { i, p -> a[i * 2] = tx(p.longitude(), n); a[i * 2 + 1] = ty(p.latitude(), n) }
                a
            }
            var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (a in proj) {
                var i = 0
                while (i < a.size) { x0 = min(x0, a[i]); x1 = max(x1, a[i]); y0 = min(y0, a[i + 1]); y1 = max(y1, a[i + 1]); i += 2 }
            }
            if (x0 > x1) continue
            val bx0 = floor(x0).toInt().coerceIn(0, n - 1); val bx1 = floor(x1).toInt().coerceIn(0, n - 1)
            val by0 = floor(y0).toInt().coerceIn(0, n - 1); val by1 = floor(y1).toInt().coerceIn(0, n - 1)
            val box = (bx1 - bx0 + 1).toLong() * (by1 - by0 + 1)
            if (box > 1_500_000L) return null
            val set = HashSet<Long>()
            if (z <= 8 || box < 40) {
                for (x in bx0..bx1) for (y in by0..by1) set.add(key(z, x, y))
            } else {
                for (a in proj) {
                    val m = a.size / 2
                    for (i in 0 until m) {
                        val ax = a[i * 2]; val ay = a[i * 2 + 1]
                        val bx = a[((i + 1) % m) * 2]; val by = a[((i + 1) % m) * 2 + 1]
                        val steps = ceil(max(abs(bx - ax), abs(by - ay)) * 2.0).toInt() + 1
                        for (s in 0..steps) {
                            val px = ax + (bx - ax) * s / steps
                            val py = ay + (by - ay) * s / steps
                            set.add(key(z, floor(px).toInt().coerceIn(0, n - 1), floor(py).toInt().coerceIn(0, n - 1)))
                        }
                    }
                }
                for (x in bx0..bx1) for (y in by0..by1) if (inside(proj, x + 0.5, y + 0.5)) set.add(key(z, x, y))
            }
            out.addAll(set)
            if (out.size > MAX_TILES) return null
        }
        return out.toLongArray()
    }

    // ---------------------------------------------------------------- download

    /** Saves the area; returns null when done, else the reason. Runs on the calling (background) thread. */
    fun download(id: String, geo: Geometry, descs: List<LiteDescriptor>, token: String, job: Job, progress: (Long, Long) -> Unit): String? {
        val r = root() ?: return "Offline storage is not ready."
        if (token.isBlank()) return "Nova Lite needs your Mapbox key to save offline maps. Enter it in Settings 17.2."
        val rs = rings(geo)
        if (rs.isEmpty()) return "This area has no shape Nova Lite can save."
        val paths = ArrayList<String>()
        val keys = ArrayList<LongArray>()
        for (d in descs) {
            val path = d.style.removePrefix("mapbox://styles/")
            val t = tilesFor(rs, d.minZoom, d.maxZoom) ?: return "This area is too large for Nova Lite. Choose a smaller area or less detail."
            paths.add(path); keys.add(t)
        }
        var total = 0L
        keys.forEach { total += it.size }
        if (total > MAX_TILES) return "This area is too large for Nova Lite. Choose a smaller area or less detail."
        val part = File(r, regionKey(id) + ".part")
        part.deleteRecursively()
        part.mkdirs()

        val flat = ArrayList<Pair<Int, Long>>()
        // low zoom first so a stopped download still shows something
        val order = ArrayList<Triple<Int, Int, Long>>()
        keys.forEachIndexed { si, arr -> arr.forEach { k -> order.add(Triple((k ushr 56).toInt(), si, k)) } }
        order.sortBy { it.first }
        order.forEach { flat.add(Pair(it.second, it.third)) }

        val next = AtomicInteger(0)
        val done = AtomicLong(0)
        val bytes = AtomicLong(0)
        val bad = AtomicInteger(0)
        val fatal = AtomicReference<String?>(null)
        var lastReport = 0L
        val n = flat.size
        val workers = (0 until 6).map {
            Thread {
                while (!job.cancelled && fatal.get() == null) {
                    val i = next.getAndIncrement()
                    if (i >= n) break
                    val si = flat[i].first
                    val k = flat[i].second
                    val z = (k ushr 56).toInt()
                    val x = ((k shr 28) and 0xFFFFFFFL).toInt()
                    val y = (k and 0xFFFFFFFL).toInt()
                    val f = File(part, "${styleKey(paths[si])}/$z/$x/$y.t")
                    var ok = false
                    for (attempt in 0..1) {
                        if (job.cancelled) break
                        try {
                            val url = "https://api.mapbox.com/styles/v1/${paths[si]}/tiles/256/$z/$x/$y?access_token=$token"
                            http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                                if (resp.isSuccessful) {
                                    val b = resp.body?.bytes()
                                    if (b != null && b.isNotEmpty()) {
                                        f.parentFile?.mkdirs()
                                        f.writeBytes(b)
                                        bytes.addAndGet(b.size.toLong())
                                    }
                                    ok = true
                                } else if (resp.code == 401 || resp.code == 403) {
                                    fatal.compareAndSet(null, "Mapbox refused the download (HTTP ${resp.code}). Check the Mapbox key in Settings 17.2.")
                                } else if (resp.code == 429) {
                                    fatal.compareAndSet(null, "Mapbox says there are too many requests (429). Try again later.")
                                } else { bad.get() }
                            }
                        } catch (_: Throwable) {}
                        if (ok || fatal.get() != null) break
                    }
                    if (ok) bad.set(0) else if (fatal.get() == null && bad.incrementAndGet() >= 40) fatal.compareAndSet(null, "No internet connection. The download stopped.")
                    val d = done.incrementAndGet()
                    val now = System.currentTimeMillis()
                    synchronized(this@LiteOffline) {
                        if (now - lastReport > 400 || d == n.toLong()) { lastReport = now; progress(d, n.toLong()) }
                    }
                }
            }.also { it.start() }
        }
        workers.forEach { try { it.join() } catch (_: InterruptedException) {} }

        if (job.cancelled) { part.deleteRecursively(); return "Cancelled" }
        fatal.get()?.let { part.deleteRecursively(); return it }
        try {
            File(part, "meta.txt").writeText(id + "\n" + bytes.get() + "\n" + System.currentTimeMillis())
            val fin = File(r, regionKey(id))
            if (fin.exists()) fin.deleteRecursively()
            if (!part.renameTo(fin)) { part.deleteRecursively(); return "The saved pictures could not be stored." }
        } catch (e: Throwable) {
            part.deleteRecursively()
            return "The saved pictures could not be stored: ${e.message}"
        }
        invalidate()
        return null
    }
}
