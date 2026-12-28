package com.mapbox.maps

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Nova Lite: draws the saved Nova offline maps (.novamap files, Protomaps vector tiles) by itself.
 * A tile is read from the phone's own files, unpacked, decoded (Mapbox vector tile format) and drawn to one picture.
 */
internal object NovaVector {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2)
    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 5).toInt().coerceIn(10 * 1024 * 1024, 56 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pending = HashSet<String>()
    @Volatile var wanted: Set<String> = emptySet()

    private class Src(val db: SQLiteDatabase, val gz: Boolean, val maxz: Int)
    private var srcs: List<Src> = emptyList()
    private var sig = ""
    @Volatile var maxZ = 15
    @Volatile var any = false

    /** Short text of the saved maps: changes when a map is added, deleted or updated. */
    private fun signature(c: Context): String = com.nova.navigation.NovaTiles.list(c).joinToString("|") { "${it.name}:${it.updated}:${it.bytes}" }

    @Synchronized private fun sources(c: Context): List<Src> {
        val s = try { signature(c) } catch (_: Throwable) { sig }
        if (s == sig && srcs.isNotEmpty()) return srcs
        if (s == sig && s.isEmpty()) return srcs
        for (o in srcs) try { o.db.close() } catch (_: Throwable) {}
        val out = ArrayList<Src>()
        for (m in try { com.nova.navigation.NovaTiles.list(c) } catch (_: Throwable) { emptyList() }) {
            try {
                val d = SQLiteDatabase.openDatabase(m.file.path, null, SQLiteDatabase.OPEN_READONLY)
                var gz = true
                try {
                    val cur = d.rawQuery("select v from meta where k='gz'", null)
                    if (cur.moveToFirst()) gz = cur.getString(0) == "1"
                    cur.close()
                } catch (_: Throwable) {}
                out.add(Src(d, gz, m.maxz))
            } catch (ex: Throwable) {
                com.nova.navigation.NovaLog.warn("NOVAMAP", "Lite could not open ${m.name}: ${ex.message}")
            }
        }
        srcs = out
        sig = s
        maxZ = if (out.isEmpty()) 15 else out.maxOf { it.maxz }.coerceIn(5, 15)
        any = out.isNotEmpty()
        cache.evictAll()
        return out
    }

    fun prepare(c: Context) { try { sources(c) } catch (_: Throwable) {} }
    fun signatureOf(c: Context): String = sig

    fun cached(key: String): Bitmap? = synchronized(cache) { cache.get(key) }

    fun key(z: Int, x: Int, y: Int, night: Boolean, size: Int) = "${if (night) "n" else "d"}$size/$z/$x/$y/$sig"

    fun request(c: Context, z: Int, x: Int, y: Int, night: Boolean, size: Int, onLoaded: () -> Unit) {
        val k = key(z, x, y, night, size)
        synchronized(pending) {
            if (pending.contains(k)) return
            pending.add(k)
        }
        pool.execute {
            try {
                if (!wanted.contains(k)) return@execute
                val bm = render(c, z, x, y, night, size)
                if (bm != null) {
                    synchronized(cache) { cache.put(k, bm) }
                    main.post { onLoaded() }
                }
            } catch (e: Throwable) {
                com.nova.navigation.NovaLog.warn("NOVAMAP", "Lite tile $z/$x/$y not drawn: ${e.javaClass.simpleName} ${e.message}")
            } finally {
                synchronized(pending) { pending.remove(k) }
            }
        }
    }

    // ------------------------------------------------------------------ reading tiles

    private class Data(val bytes: ByteArray, val dz: Int, val dx: Int, val dy: Int)

    private fun find(c: Context, z: Int, x: Int, y: Int): Data? {
        val list = sources(c)
        if (list.isEmpty()) return null
        var dz = min(z, list.maxOf { it.maxz })
        var steps = 0
        while (dz >= 0 && steps < 8) {
            val k = z - dz
            val dx = x shr k
            val dy = y shr k
            for (s in list) {
                if (dz > s.maxz) continue
                try {
                    val cur = s.db.rawQuery("select d from tiles where z=? and x=? and y=?", arrayOf(dz.toString(), dx.toString(), dy.toString()))
                    var raw: ByteArray? = null
                    if (cur.moveToFirst()) raw = cur.getBlob(0)
                    cur.close()
                    if (raw != null && raw.isNotEmpty()) {
                        var body: ByteArray = raw
                        if (raw.size >= 2 && (raw[0].toInt() and 0xff) == 0x1f && (raw[1].toInt() and 0xff) == 0x8b) {
                            body = GZIPInputStream(ByteArrayInputStream(raw)).readBytes()
                        }
                        return Data(body, dz, dx, dy)
                    }
                } catch (_: Throwable) {}
            }
            dz--
            steps++
        }
        return null
    }

    // ------------------------------------------------------------------ vector tile decoding

    private class Feat(val type: Int, val geom: IntArray) {
        var kind = ""
        var detail = ""
        var name: String? = null
        var tunnel = false
        var bridge = false
        var link = false
        var minZoom = 0.0
        var path: Path? = null
        var px = 0f
        var py = 0f
    }

    private class Layer(val name: String) { val feats = ArrayList<Feat>(); var extent = 4096 }

    private class Pb(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (p < end) {
                val v = b[p++].toInt()
                r = r or ((v and 0x7f).toLong() shl s)
                if (v and 0x80 == 0) return r
                s += 7
            }
            return r
        }
        fun skip(wt: Int) {
            when (wt) {
                0 -> varint()
                1 -> p += 8
                2 -> { val n = varint().toInt(); p += n }
                5 -> p += 4
                else -> p = end
            }
        }
        fun bytesLen(): Int { val n = varint().toInt(); return n }
    }

    private val WANT = setOf("kind", "kind_detail", "name", "is_tunnel", "is_bridge", "is_link", "min_zoom")

    private fun parseValue(b: ByteArray, start: Int, end: Int): Any? {
        val r = Pb(b, start, end)
        var out: Any? = null
        while (r.more()) {
            val tag = r.varint().toInt()
            val f = tag shr 3
            val wt = tag and 7
            when (f) {
                1 -> { val n = r.bytesLen(); out = String(b, r.p, n, Charsets.UTF_8); r.p += n }
                2 -> { out = java.lang.Float.intBitsToFloat(
                    (b[r.p].toInt() and 0xff) or ((b[r.p + 1].toInt() and 0xff) shl 8) or ((b[r.p + 2].toInt() and 0xff) shl 16) or ((b[r.p + 3].toInt() and 0xff) shl 24)).toDouble(); r.p += 4 }
                3 -> {
                    var l = 0L
                    for (i in 7 downTo 0) l = (l shl 8) or (b[r.p + i].toLong() and 0xff)
                    out = java.lang.Double.longBitsToDouble(l); r.p += 8
                }
                4, 5 -> out = r.varint().toDouble()
                6 -> { val v = r.varint(); out = ((v ushr 1) xor -(v and 1)).toDouble() }
                7 -> out = r.varint() != 0L
                else -> r.skip(wt)
            }
        }
        return out
    }

    private fun decode(b: ByteArray, lang: String): Map<String, Layer> {
        val layers = HashMap<String, Layer>()
        val top = Pb(b, 0, b.size)
        while (top.more()) {
            val tag = top.varint().toInt()
            val f = tag shr 3
            val wt = tag and 7
            if (f != 3 || wt != 2) { top.skip(wt); continue }
            val n = top.bytesLen()
            val lend = top.p + n
            val r = Pb(b, top.p, lend)
            top.p = lend
            var name = ""
            var extent = 4096
            val keys = ArrayList<String>()
            val valStarts = ArrayList<IntArray>()
            val featRanges = ArrayList<IntArray>()
            while (r.more()) {
                val t = r.varint().toInt()
                val ff = t shr 3
                val ww = t and 7
                when {
                    ff == 1 && ww == 2 -> { val l = r.bytesLen(); name = String(b, r.p, l, Charsets.UTF_8); r.p += l }
                    ff == 2 && ww == 2 -> { val l = r.bytesLen(); featRanges.add(intArrayOf(r.p, r.p + l)); r.p += l }
                    ff == 3 && ww == 2 -> { val l = r.bytesLen(); keys.add(String(b, r.p, l, Charsets.UTF_8)); r.p += l }
                    ff == 4 && ww == 2 -> { val l = r.bytesLen(); valStarts.add(intArrayOf(r.p, r.p + l)); r.p += l }
                    ff == 5 && ww == 0 -> extent = r.varint().toInt()
                    else -> r.skip(ww)
                }
            }
            val layer = Layer(name)
            layer.extent = if (extent <= 0) 4096 else extent
            val wantIdx = BooleanArray(keys.size) { WANT.contains(keys[it]) || keys[it] == "name:$lang" }
            val valCache = HashMap<Int, Any?>()
            for (fr in featRanges) {
                val fr2 = Pb(b, fr[0], fr[1])
                var type = 0
                var tags: IntArray? = null
                var geom: IntArray? = null
                while (fr2.more()) {
                    val t = fr2.varint().toInt()
                    val ff = t shr 3
                    val ww = t and 7
                    when {
                        ff == 2 && ww == 2 -> {
                            val l = fr2.bytesLen()
                            val e = fr2.p + l
                            val tmp = ArrayList<Int>()
                            val rr = Pb(b, fr2.p, e)
                            while (rr.more()) tmp.add(rr.varint().toInt())
                            tags = tmp.toIntArray()
                            fr2.p = e
                        }
                        ff == 3 && ww == 0 -> type = fr2.varint().toInt()
                        ff == 4 && ww == 2 -> {
                            val l = fr2.bytesLen()
                            val e = fr2.p + l
                            val tmp = ArrayList<Int>()
                            val rr = Pb(b, fr2.p, e)
                            while (rr.more()) tmp.add(rr.varint().toInt())
                            geom = tmp.toIntArray()
                            fr2.p = e
                        }
                        else -> fr2.skip(ww)
                    }
                }
                val g = geom ?: continue
                if (type == 0) continue
                val ft = Feat(type, g)
                var nm: String? = null
                var nmLang: String? = null
                val tg = tags
                if (tg != null) {
                    var i = 0
                    while (i + 1 < tg.size) {
                        val ki = tg[i]
                        val vi = tg[i + 1]
                        i += 2
                        if (ki < 0 || ki >= keys.size || !wantIdx[ki] || vi < 0 || vi >= valStarts.size) continue
                        val v = if (valCache.containsKey(vi)) valCache[vi] else { val vr = valStarts[vi]; val pv = parseValue(b, vr[0], vr[1]); valCache[vi] = pv; pv }
                        when (val k = keys[ki]) {
                            "kind" -> ft.kind = v?.toString() ?: ""
                            "kind_detail" -> ft.detail = if (v is Double) v.toInt().toString() else (v?.toString() ?: "")
                            "name" -> nm = v?.toString()
                            "is_tunnel" -> ft.tunnel = v != false
                            "is_bridge" -> ft.bridge = v != false
                            "is_link" -> ft.link = v != false
                            "min_zoom" -> ft.minZoom = (v as? Double) ?: 0.0
                            else -> if (k == "name:$lang") nmLang = v?.toString()
                        }
                    }
                }
                ft.name = nmLang ?: nm
                layer.feats.add(ft)
            }
            layers[name] = layer
        }
        return layers
    }

    // ------------------------------------------------------------------ geometry to paths

    /** Builds the path of a feature in picture pixels (sc = pixels per tile unit, ox/oy = shift in pixels). */
    private fun buildPath(f: Feat, sc: Float, ox: Float, oy: Float): Path {
        val path = Path()
        val g = f.geom
        var i = 0
        var cx = 0
        var cy = 0
        while (i < g.size) {
            val cmd = g[i++]
            val id = cmd and 7
            val cnt = cmd shr 3
            if (id == 7) { path.close(); continue }
            for (k in 0 until cnt) {
                if (i + 1 >= g.size) break
                val dx = g[i++]
                val dy = g[i++]
                cx += (dx ushr 1) xor -(dx and 1)
                cy += (dy ushr 1) xor -(dy and 1)
                val x = cx * sc - ox
                val y = cy * sc - oy
                if (id == 1) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }
        return path
    }

    /** The first point of a feature (used for labels of points). */
    private fun firstPoint(f: Feat, sc: Float, ox: Float, oy: Float, out: FloatArray): Boolean {
        val g = f.geom
        if (g.size < 3) return false
        val dx = g[1]
        val dy = g[2]
        out[0] = (((dx ushr 1) xor -(dx and 1))) * sc - ox
        out[1] = (((dy ushr 1) xor -(dy and 1))) * sc - oy
        return true
    }

    // ------------------------------------------------------------------ colours and widths

    private class Pal(val night: Boolean) {
        val earth = if (night) 0xFF1F1F1F.toInt() else 0xFFE2DFDA.toInt()
        val water = if (night) 0xFF31353F.toInt() else 0xFF80DEEA.toInt()
        val building = if (night) 0xFF111111.toInt() else 0x80CCCCCC.toInt()
        val casing = if (night) 0xFF1F1F1F.toInt() else 0xFFE0E0E0.toInt()
        val highway = if (night) 0xFF474747.toInt() else 0xFFFFFFFF.toInt()
        val major = if (night) 0xFF3D3D3D.toInt() else 0xFFFFFFFF.toInt()
        val link = if (night) 0xFF3D3D3D.toInt() else 0xFFFFFFFF.toInt()
        val minorLow = if (night) 0xFF3D3D3D.toInt() else 0xFFEBEBEB.toInt()
        val minorHigh = if (night) 0xFF333333.toInt() else 0xFFFFFFFF.toInt()
        val service = if (night) 0xFF333333.toInt() else 0xFFEBEBEB.toInt()
        val other = if (night) 0xFF333333.toInt() else 0xFFEBEBEB.toInt()
        val rail = if (night) 0xFF000000.toInt() else 0xFFA7B1B3.toInt()
        val boundary = if (night) 0xFF5B6374.toInt() else 0xFFADADAD.toInt()
        val labelRoad = if (night) 0xFF666666.toInt() else 0xFF938A8D.toInt()
        val labelMinor = if (night) 0xFF525252.toInt() else 0xFF91888B.toInt()
        val labelPlace = if (night) 0xFF8A8A8A.toInt() else 0xFF5F5F5F.toInt()
        val labelSub = if (night) 0xFF525252.toInt() else 0xFF8F8F8F.toInt()
        val labelWater = if (night) 0xFF717784.toInt() else 0xFF728DD4.toInt()
        val halo = if (night) 0xFF1F1F1F.toInt() else 0xFFFFFFFF.toInt()
        val haloWater = water

        fun landuse(kind: String): Int = when (kind) {
            "national_park", "park", "cemetery", "protected_area", "nature_reserve", "forest", "golf_course", "allotments", "village_green", "playground" ->
                if (night) 0xFF192A24.toInt() else 0xFF9CD3B4.toInt()
            "wood" -> if (night) 0xFF202121.toInt() else 0xFFA0D9A0.toInt()
            "scrub", "grassland", "grass" -> if (night) 0xFF222323.toInt() else 0xFF99D2BB.toInt()
            "sand", "beach" -> if (night) 0xFF28282A.toInt() else 0xFFE8E4D0.toInt()
            "hospital" -> if (night) 0xFF252424.toInt() else 0xFFE4DAD9.toInt()
            "industrial" -> if (night) 0xFF222222.toInt() else 0xFFD1DDE1.toInt()
            "school", "university", "college" -> if (night) 0xFF262323.toInt() else 0xFFE4DED7.toInt()
            "zoo" -> if (night) 0xFF1E2A2A.toInt() else 0xFFC6DCDC.toInt()
            "aerodrome" -> if (night) 0xFF1E1E1E.toInt() else 0xFFDADBDF.toInt()
            "runway", "taxiway" -> if (night) 0xFF2A2A2A.toInt() else 0xFFE9E9ED.toInt()
            "pedestrian", "dam", "pier" -> if (night) 0xFF242424.toInt() else 0xFFE3E0D4.toInt()
            "military" -> if (night) 0xFF222222.toInt() else 0xFFE0DDD6.toInt()
            else -> 0
        }

        fun landcover(kind: String): Int = when (kind) {
            "grassland" -> if (night) 0xFF1E291F.toInt() else 0xFFD2EFCF.toInt()
            "barren" -> if (night) 0xFF262624.toInt() else 0xFFFFF3D7.toInt()
            "urban_area" -> if (night) 0xFF1C1C1C.toInt() else 0xFFE6E6E6.toInt()
            "farmland" -> if (night) 0xFF1F2420.toInt() else 0xFFD8EFD2.toInt()
            "glacier" -> if (night) 0xFF2B2B2B.toInt() else 0xFFFFFFFF.toInt()
            "scrub" -> if (night) 0xFF22241E.toInt() else 0xFFEAEFD2.toInt()
            else -> if (night) 0xFF1C2925.toInt() else 0xFFC4E7D2.toInt()
        }
    }

    /** Linear/exponential interpolation between stops [z0, v0, z1, v1, ...] (like the map style). */
    private fun interp(z: Double, st: DoubleArray, base: Double = 1.6): Double {
        if (z <= st[0]) return st[1]
        var i = 0
        while (i + 3 < st.size) {
            val z0 = st[i]; val v0 = st[i + 1]; val z1 = st[i + 2]; val v1 = st[i + 3]
            if (z <= z1) {
                val d = z1 - z0
                val t = if (base == 1.0) (z - z0) / d else (base.pow(z - z0) - 1) / (base.pow(d) - 1)
                return v0 + (v1 - v0) * t
            }
            i += 2
        }
        return st[st.size - 1]
    }

    private val W_HIGHWAY = doubleArrayOf(3.0, 0.0, 6.0, 1.1, 12.0, 1.6, 15.0, 5.0, 18.0, 15.0)
    private val W_MAJOR = doubleArrayOf(6.0, 0.0, 12.0, 1.6, 15.0, 3.0, 18.0, 13.0)
    private val W_MINOR = doubleArrayOf(11.0, 0.0, 12.5, 0.5, 15.0, 2.0, 18.0, 11.0)
    private val W_SERVICE = doubleArrayOf(13.0, 0.0, 18.0, 8.0)
    private val W_OTHER = doubleArrayOf(14.0, 0.5, 20.0, 12.0)
    private val W_LINK = doubleArrayOf(13.0, 0.0, 13.5, 1.0, 18.0, 11.0)
    private val W_RIVER = doubleArrayOf(9.0, 0.0, 9.5, 1.0, 18.0, 12.0)
    private val W_RAIL = doubleArrayOf(3.0, 0.0, 6.0, 0.15, 18.0, 9.0)

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * tt).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * tt).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * tt).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * tt).toInt()
        )
    }

    // ------------------------------------------------------------------ drawing one tile

    private fun lang(c: Context): String {
        val raw = try { com.nova.navigation.Prefs.appLangRaw(c) } catch (_: Throwable) { "auto" }
        val l = if (raw == "auto" || raw.isBlank()) Locale.getDefault().language else raw
        return when (l) { "ar", "fr", "en" -> l; else -> "en" }
    }

    private fun roadClass(f: Feat): Int = when {
        f.kind == "highway" -> 5
        f.kind == "major_road" -> 4
        f.link -> 3
        f.kind == "minor_road" && f.detail == "service" -> 1
        f.kind == "minor_road" -> 2
        else -> 0
    }

    private fun roadWidth(cls: Int, z: Double): Double = when (cls) {
        5 -> interp(z, W_HIGHWAY)
        4 -> interp(z, W_MAJOR)
        3 -> interp(z, W_LINK)
        2 -> interp(z, W_MINOR)
        1 -> interp(z, W_SERVICE)
        else -> interp(z, W_OTHER)
    }

    private fun roadColor(p: Pal, cls: Int, z: Double, bridgeMajor: Boolean): Int = when (cls) {
        5 -> p.highway
        4 -> if (bridgeMajor && !p.night) 0xFFF5F5F5.toInt() else p.major
        3 -> p.link
        2 -> lerpColor(p.minorLow, p.minorHigh, ((z - 11.0) / 5.0).toFloat())
        1 -> p.service
        else -> p.other
    }

    private fun render(c: Context, z: Int, x: Int, y: Int, night: Boolean, size: Int): Bitmap? {
        val d = find(c, z, x, y) ?: return null
        val layers = decode(d.bytes, lang(c))
        val p = Pal(night)
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bm)
        cv.drawColor(p.earth)
        val k = 1 shl (z - d.dz)
        val s = size / 512f
        val zd = z.toDouble()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        fun scOf(l: Layer) = size.toFloat() / l.extent * k
        val ox = (x - (d.dx shl (z - d.dz))) * size.toFloat()
        val oy = (y - (d.dy shl (z - d.dz))) * size.toFloat()

        fun path(f: Feat, l: Layer): Path {
            var pp = f.path
            if (pp == null) { pp = buildPath(f, scOf(l), ox, oy); f.path = pp }
            return pp
        }

        // land cover (only far out) and land use
        layers["landcover"]?.let { l ->
            if (z < 8) {
                val a = if (z <= 5) 1f else if (z >= 7) 0f else 0.5f
                for (f in l.feats) if (f.type == 3) {
                    val col = p.landcover(f.kind)
                    fill.color = col; fill.alpha = (a * 255).toInt()
                    cv.drawPath(path(f, l), fill)
                }
                fill.alpha = 255
            }
        }
        layers["landuse"]?.let { l ->
            val a = if (z <= 6) 0f else if (z >= 11) 1f else (z - 6) / 5f
            for (f in l.feats) if (f.type == 3) {
                val col = p.landuse(f.kind)
                if (col == 0) continue
                fill.color = col
                val green = f.kind == "park" || f.kind == "national_park" || f.kind == "forest" || f.kind == "wood" || f.kind == "nature_reserve" || f.kind == "protected_area" || f.kind == "golf_course" || f.kind == "cemetery" || f.kind == "scrub" || f.kind == "grassland" || f.kind == "grass"
                fill.alpha = ((if (green) a else 1f) * 255).toInt()
                cv.drawPath(path(f, l), fill)
            }
            fill.alpha = 255
        }
        // water
        layers["water"]?.let { l ->
            fill.color = p.water
            for (f in l.feats) if (f.type == 3) cv.drawPath(path(f, l), fill)
            line.color = p.water
            line.pathEffect = null
            for (f in l.feats) if (f.type == 2 && (f.kind == "river" || f.kind == "stream" || f.kind == "canal")) {
                if (f.kind == "river" && z < 9) continue
                if (f.kind != "river" && z < 14) continue
                line.strokeWidth = (if (f.kind == "river") interp(zd, W_RIVER) else 0.5).toFloat() * s
                if (line.strokeWidth < 0.3f) continue
                cv.drawPath(path(f, l), line)
            }
        }
        // buildings
        layers["buildings"]?.let { l ->
            if (z >= 13) {
                fill.color = p.building
                for (f in l.feats) if (f.type == 3 && (f.kind == "building" || f.kind == "building_part" || f.kind == "")) cv.drawPath(path(f, l), fill)
            }
        }
        // roads: tunnels, ground, bridges; casings first in each group
        layers["roads"]?.let { l ->
            val ground = ArrayList<Feat>()
            val tunnel = ArrayList<Feat>()
            val bridge = ArrayList<Feat>()
            val rails = ArrayList<Feat>()
            for (f in l.feats) {
                if (f.type != 2) continue
                if (f.kind == "rail") { rails.add(f); continue }
                if (f.kind == "ferry" || f.kind == "") continue
                if (f.detail == "runway" || f.detail == "taxiway") { ground.add(f); continue }
                if (f.tunnel) tunnel.add(f) else if (f.bridge) bridge.add(f) else ground.add(f)
            }
            fun group(list: List<Feat>, bridgeGroup: Boolean, dim: Boolean) {
                if (list.isEmpty()) return
                val sorted = list.sortedBy { roadClass(it) }
                line.pathEffect = null
                for (f in sorted) {
                    val cls = roadClass(f)
                    val w = roadWidth(cls, zd)
                    if (w <= 0.05) continue
                    if (cls >= 2 || (cls == 1 && z >= 13)) {
                        line.color = p.casing
                        line.strokeWidth = ((w + (if (cls == 1) 1.0 else 2.0)) * s).toFloat()
                        line.strokeCap = Paint.Cap.BUTT
                        cv.drawPath(path(f, l), line)
                    }
                }
                for (f in sorted) {
                    val cls = roadClass(f)
                    val w = roadWidth(cls, zd)
                    if (w <= 0.05) continue
                    var col = roadColor(p, cls, zd, bridgeGroup)
                    if (f.detail == "runway" || f.detail == "taxiway") col = p.landuse("runway")
                    if (dim) col = lerpColor(col, p.earth, 0.5f)
                    line.color = col
                    line.strokeWidth = (w * s).toFloat()
                    line.strokeCap = Paint.Cap.ROUND
                    cv.drawPath(path(f, l), line)
                }
            }
            group(tunnel, false, true)
            group(ground, false, false)
            group(bridge, true, false)
            if (z >= 8 && rails.isNotEmpty()) {
                line.color = p.rail
                line.strokeCap = Paint.Cap.BUTT
                line.pathEffect = DashPathEffect(floatArrayOf(4f * s, 6f * s), 0f)
                for (f in rails) { line.strokeWidth = max(0.6, interp(zd, W_RAIL)).toFloat() * s; cv.drawPath(path(f, l), line) }
                line.pathEffect = null
            }
        }
        // borders
        layers["boundaries"]?.let { l ->
            line.color = p.boundary
            line.strokeCap = Paint.Cap.BUTT
            for (f in l.feats) if (f.type == 2) {
                val country = (f.detail.toIntOrNull() ?: 9) <= 2
                if (!country && z < 5) continue
                line.strokeWidth = (if (country) 0.9f else 0.5f) * s
                line.pathEffect = DashPathEffect(floatArrayOf(4f * s, 3f * s), 0f)
                cv.drawPath(path(f, l), line)
            }
            line.pathEffect = null
        }

        // names
        val boxes = ArrayList<RectF>()
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT; textAlign = Paint.Align.CENTER }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT; textAlign = Paint.Align.CENTER; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        val pt = FloatArray(2)
        val rc = RectF()

        fun pointLabel(txt: String, px: Float, py: Float, sz: Float, col: Int, hcol: Int, bold: Boolean) {
            tp.textSize = sz * s; halo.textSize = sz * s
            tp.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            halo.typeface = tp.typeface
            val w = tp.measureText(txt)
            val h = sz * s
            rc.set(px - w / 2 - 3, py - h, px + w / 2 + 3, py + h * 0.3f)
            if (rc.left < 0 || rc.right > size || rc.top < 0 || rc.bottom > size) return
            for (b in boxes) if (RectF.intersects(b, rc)) return
            boxes.add(RectF(rc))
            halo.color = hcol; halo.strokeWidth = 2.5f * s
            cv.drawText(txt, px, py, halo)
            tp.color = col
            cv.drawText(txt, px, py, tp)
        }

        layers["places"]?.let { l ->
            val sc = scOf(l)
            val order = l.feats.filter { it.type == 1 && !it.name.isNullOrBlank() }.sortedBy { it.minZoom }
            for (f in order) {
                if (!firstPoint(f, sc, ox, oy, pt)) continue
                val nm = f.name ?: continue
                when (f.kind) {
                    "country" -> if (z <= 6) pointLabel(nm, pt[0], pt[1], 13f, p.labelSub, p.earth, true)
                    "region" -> if (z in 4..9) pointLabel(nm, pt[0], pt[1], 12f, p.labelSub, p.earth, false)
                    "locality" -> if (z >= 5) pointLabel(nm, pt[0], pt[1], if (z >= 12) 15f else 13f, p.labelPlace, p.halo, true)
                    "neighbourhood", "macrohood" -> if (z >= 12) pointLabel(nm, pt[0], pt[1], 11.5f, p.labelSub, p.halo, false)
                }
            }
        }
        layers["water"]?.let { l ->
            if (z >= 4) {
                val sc = scOf(l)
                for (f in l.feats) if (f.type == 1 && !f.name.isNullOrBlank()) {
                    if (!firstPoint(f, sc, ox, oy, pt)) continue
                    pointLabel(f.name ?: continue, pt[0], pt[1], 12f, p.labelWater, p.water, false)
                }
            }
        }
        layers["roads"]?.let { l ->
            if (z >= 11) {
                val sc = scOf(l)
                tp.textAlign = Paint.Align.LEFT
                halo.textAlign = Paint.Align.LEFT
                tp.typeface = Typeface.DEFAULT
                halo.typeface = Typeface.DEFAULT
                val pm = android.graphics.PathMeasure()
                var count = 0
                val labelled = l.feats.filter { it.type == 2 && !it.name.isNullOrBlank() && it.kind != "rail" && it.kind != "ferry" }
                    .sortedByDescending { roadClass(it) }
                for (f in labelled) {
                    val major = f.kind == "highway" || f.kind == "major_road"
                    if (!major && z < 15) continue
                    if (count > 40) break
                    val nm = f.name ?: continue
                    val sz = (if (major) 12f else 11f) * s
                    tp.textSize = sz; halo.textSize = sz
                    val tw = tp.measureText(nm)
                    pm.setPath(path(f, l), false)
                    // longest piece
                    var bestPath: Path? = null
                    var bestLen = 0f
                    var g2 = 0
                    do {
                        val len = pm.length
                        if (len > bestLen) { bestLen = len; val sp = Path(); pm.getSegment(0f, len, sp, true); bestPath = sp }
                        g2++
                    } while (pm.nextContour() && g2 < 6)
                    val bp = bestPath ?: continue
                    if (bestLen < tw * 1.3f) continue
                    // keep the text upright: if the line runs right to left, walk it the other way
                    val pos = FloatArray(2)
                    val tan = FloatArray(2)
                    val m2 = android.graphics.PathMeasure(bp, false)
                    m2.getPosTan(bestLen / 2f, pos, tan)
                    val useP = Path()
                    if (tan[0] < 0) {
                        val pts = ArrayList<FloatArray>()
                        var d2 = 0f
                        while (d2 <= bestLen) { val q = FloatArray(2); m2.getPosTan(d2, q, null); pts.add(q); d2 += 6f }
                        val q = FloatArray(2); m2.getPosTan(bestLen, q, null); pts.add(q)
                        for (i in pts.indices.reversed()) { val e = pts[i]; if (i == pts.size - 1) useP.moveTo(e[0], e[1]) else useP.lineTo(e[0], e[1]) }
                    } else useP.set(bp)
                    rc.set(pos[0] - tw / 2 - 4, pos[1] - sz, pos[0] + tw / 2 + 4, pos[1] + sz)
                    var clash = false
                    for (b in boxes) if (RectF.intersects(b, rc)) { clash = true; break }
                    if (clash) continue
                    boxes.add(RectF(rc))
                    val off = (bestLen - tw) / 2f
                    halo.color = p.halo; halo.strokeWidth = 2.5f * s
                    cv.drawTextOnPath(nm, useP, off, sz * 0.35f, halo)
                    tp.color = if (major) p.labelRoad else p.labelMinor
                    cv.drawTextOnPath(nm, useP, off, sz * 0.35f, tp)
                    count++
                }
            }
        }
        return bm
    }
}
