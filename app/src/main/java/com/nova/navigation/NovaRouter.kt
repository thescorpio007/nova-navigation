package com.nova.navigation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream
import kotlin.math.*

/**
 * Build 172: Nova's own road router for when there is no internet. It reads the roads out of the saved Nova maps
 * (the same vector tiles that draw the map), builds a road network for the corridor between start and target,
 * and finds the quickest route by time with A*. Roads get a typical speed for their class (motorway, main road, street...).
 * Honest limits: no live traffic, and one-way streets, banned turns and speed limits are only used when the map tiles carry them.
 */
object NovaRouter {
    private const val Z_LO = 12
    private const val INF = Float.POSITIVE_INFINITY
    @Volatile private var keysLogged = false
    private val quickTL = ThreadLocal<Boolean>()
    private class GCache(val key: String, val from: Point, val to: Point, val short: Boolean, val bbox: DoubleArray, val g: Graph, val banned: HashSet<Long>)
    @Volatile private var gcache: GCache? = null
    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Build 211: loads the road graph for a trip in the background, so the first reroute takes seconds, not 15 s. */
    fun warm(c: Context, from: Point, to: Point) {
        if (!warming.compareAndSet(false, true)) return
        Thread {
            try {
                Thread.currentThread().priority = Thread.MIN_PRIORITY
                val pk = RoutePack.forRoute(c, from, to) ?: return@Thread
                val gc = gcache
                if (gc != null && gc.key == pk.file.path + "|" + pk.built && Routing.distM(gc.to, to) < 100.0) return@Thread
                quickTL.set(true)
                packRoutes(c, pk, from, to, "en", null, System.currentTimeMillis())
                NovaLog.info("OFFROUTE", "Road graph prepared in the background for a quick reroute")
            } catch (_: Throwable) {
            } finally { quickTL.remove(); warming.set(false) }
        }.start()
    }

    // ------------------------------------------------------------------ small containers
    internal class IA(cap: Int = 1024) {
        var a = IntArray(cap); var n = 0
        fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    }
    private class FA(cap: Int = 1024) {
        var a = FloatArray(cap); var n = 0
        fun add(v: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    }
    private class LongMap {
        var cap = 1 shl 16
        var keys = LongArray(cap) { Long.MIN_VALUE }
        var vals = IntArray(cap)
        var size = 0
        private fun idx(k: Long, m: Int): Int { var h = k * -7046029254386353131L; h = h xor (h ushr 32); return h.toInt() and (m - 1) }
        fun get(k: Long): Int {
            var i = idx(k, cap)
            while (true) { val kk = keys[i]; if (kk == Long.MIN_VALUE) return -1; if (kk == k) return vals[i]; i = (i + 1) and (cap - 1) }
        }
        fun put(k: Long, v: Int) {
            if (size * 2 >= cap) grow()
            var i = idx(k, cap)
            while (true) {
                val kk = keys[i]
                if (kk == Long.MIN_VALUE) { keys[i] = k; vals[i] = v; size++; return }
                if (kk == k) { vals[i] = v; return }
                i = (i + 1) and (cap - 1)
            }
        }
        private fun grow() {
            val ok = keys; val ov = vals
            cap *= 2; keys = LongArray(cap) { Long.MIN_VALUE }; vals = IntArray(cap); size = 0
            for (i in ok.indices) if (ok[i] != Long.MIN_VALUE) put(ok[i], ov[i])
        }
    }

    // ------------------------------------------------------------------ the graph
    private class Graph {
        val map = LongMap()
        val lon = IA(); val lat = IA(); val head = IA()
        val eto = IA(); val enext = IA(); val ecost = FA(); val elen = FA(); val ename = IA(); val ecls = IA()
        val names = ArrayList<String>(); val nameIdx = HashMap<String, Int>()
        val joinNode = IA(); val joinName = IA()
        fun newNode(lo: Int, la: Int): Int { val i = lon.n; lon.add(lo); lat.add(la); head.add(-1); return i }
        fun node(lo: Double, la: Double): Int {
            val qx = Math.round(lo * 1e5); val qy = Math.round(la * 1e5)
            val key = (qx + 20_000_000L) * 40_000_000L + (qy + 10_000_000L)
            var i = map.get(key)
            if (i < 0) { i = newNode(qx.toInt(), qy.toInt()); map.put(key, i) }
            return i
        }
        fun find(lo: Double, la: Double): Int {
            val qx = Math.round(lo * 1e5); val qy = Math.round(la * 1e5)
            return map.get((qx + 20_000_000L) * 40_000_000L + (qy + 10_000_000L))
        }
        fun nameOf(s: String): Int { val e = nameIdx[s]; if (e != null) return e; names.add(s); nameIdx[s] = names.size - 1; return names.size - 1 }
        fun dist(a: Int, b: Int): Double = distE5(lon.a[a], lat.a[a], lon.a[b], lat.a[b])
        private fun one(a: Int, b: Int, len: Float, cost: Float, name: Int, cls: Int) {
            eto.add(b); enext.add(head.a[a]); head.a[a] = eto.n - 1
            ecost.add(cost); elen.add(len); ename.add(name); ecls.add(cls)
        }
        /** Edges are added in pairs: id e (a to b) and e xor 1 (b to a). A forbidden direction costs infinity. */
        /** Build 211: a private copy of the finished road graph, so a reroute can reuse it (the routing adds its own start and end nodes). */
        fun copy(): Graph {
            val o = Graph()
            fun cp(s: IA, d: IA) { d.a = s.a.copyOf(s.n + 64); d.n = s.n }
            fun cf(s: FA, d: FA) { d.a = s.a.copyOf(s.n + 64); d.n = s.n }
            cp(lon, o.lon); cp(lat, o.lat); cp(head, o.head); cp(eto, o.eto); cp(enext, o.enext); cf(ecost, o.ecost); cf(elen, o.elen); cp(ename, o.ename); cp(ecls, o.ecls)
            cp(joinNode, o.joinNode); cp(joinName, o.joinName)
            o.names.addAll(names); o.nameIdx.putAll(nameIdx)
            return o
        }
        fun edge(a: Int, b: Int, len: Float, secs: Float, name: Int, cls: Int, fwd: Boolean, back: Boolean) {
            one(a, b, len, if (fwd) secs else INF, name, cls)
            one(b, a, len, if (back) secs else INF, name, cls)
        }
    }

    private fun distE5(lo1: Int, la1: Int, lo2: Int, la2: Int): Double {
        val dx = (lo1 - lo2) * 1e-5 * 111320.0 * cos(Math.toRadians(la1 * 1e-5))
        val dy = (la1 - la2) * 1e-5 * 110540.0
        return sqrt(dx * dx + dy * dy)
    }

    // ------------------------------------------------------------------ vector tile reading (roads layer only)
    internal class Pb(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (p < end) { val v = b[p++].toInt(); r = r or ((v and 0x7f).toLong() shl s); if (v and 0x80 == 0) return r; s += 7 }
            return r
        }
        fun skip(wt: Int) { when (wt) { 0 -> varint(); 1 -> p += 8; 2 -> { val n = varint().toInt(); p += n }; 5 -> p += 4; else -> p = end } }
    }

    private class Road(val kind: String, val detail: String, val name: String, val ref: String, val oneway: Int, val link: Boolean, val maxKmh: Int, val lines: List<IntArray>)
    private class Decoded(val extent: Int, val roads: List<Road>)

    internal fun value(b: ByteArray, s: Int, e: Int): Any? {
        val r = Pb(b, s, e); var out: Any? = null
        while (r.more()) {
            val tag = r.varint().toInt(); val f = tag shr 3; val wt = tag and 7
            when (f) {
                1 -> { val n = r.varint().toInt(); out = String(b, r.p, n, Charsets.UTF_8); r.p += n }
                2 -> { out = java.lang.Float.intBitsToFloat((b[r.p].toInt() and 0xff) or ((b[r.p + 1].toInt() and 0xff) shl 8) or ((b[r.p + 2].toInt() and 0xff) shl 16) or ((b[r.p + 3].toInt() and 0xff) shl 24)).toDouble(); r.p += 4 }
                3 -> { var l = 0L; for (i in 7 downTo 0) l = (l shl 8) or (b[r.p + i].toLong() and 0xff); out = java.lang.Double.longBitsToDouble(l); r.p += 8 }
                4, 5 -> out = r.varint().toDouble()
                6 -> { val v = r.varint(); out = ((v ushr 1) xor -(v and 1)).toDouble() }
                7 -> out = r.varint() != 0L
                else -> r.skip(wt)
            }
        }
        return out
    }

    internal fun zz(v: Int) = (v ushr 1) xor -(v and 1)

    private fun lines(g: IntArray): List<IntArray> {
        val out = ArrayList<IntArray>()
        var x = 0; var y = 0; var cur = IA(); var i = 0
        while (i < g.size) {
            val cmd = g[i++]; val id = cmd and 7; val cnt = cmd shr 3
            when (id) {
                1 -> for (k in 0 until cnt) {
                    x += zz(g[i++]); y += zz(g[i++])
                    if (cur.n >= 4) out.add(cur.a.copyOf(cur.n))
                    cur = IA(16); cur.add(x); cur.add(y)
                }
                2 -> for (k in 0 until cnt) { x += zz(g[i++]); y += zz(g[i++]); cur.add(x); cur.add(y) }
                else -> {}
            }
        }
        if (cur.n >= 4) out.add(cur.a.copyOf(cur.n))
        return out
    }

    private fun onewayOf(v: Any?): Int = when (v) {
        null -> 0
        is Boolean -> if (v) 1 else 0
        is Double -> if (v > 0) 1 else if (v < 0) -1 else 0
        is String -> when (v.lowercase()) { "yes", "true", "1", "forward" -> 1; "-1", "reverse" -> -1; else -> 0 }
        else -> 0
    }

    private fun decodeRoads(b: ByteArray): Decoded? {
        val top = Pb(b, 0, b.size)
        while (top.more()) {
            val tag = top.varint().toInt(); val f = tag shr 3; val wt = tag and 7
            if (f != 3 || wt != 2) { top.skip(wt); continue }
            val n = top.varint().toInt(); val lend = top.p + n
            val r = Pb(b, top.p, lend); top.p = lend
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
            if (name != "roads") continue
            if (!keysLogged) { keysLogged = true; NovaLog.info("OFFROUTE", "Road tile properties: " + keys.joinToString(",")) }
            val cache = HashMap<Int, Any?>()
            val out = ArrayList<Road>()
            for (fr in feats) {
                val q = Pb(b, fr[0], fr[1]); var type = 0; var tags: IntArray? = null; var geom: IntArray? = null
                while (q.more()) {
                    val t = q.varint().toInt(); val ff = t shr 3; val ww = t and 7
                    when {
                        ff == 2 && ww == 2 -> { val l = q.varint().toInt(); val e = q.p + l; val tmp = IA(16); val rr = Pb(b, q.p, e); while (rr.more()) tmp.add(rr.varint().toInt()); tags = tmp.a.copyOf(tmp.n); q.p = e }
                        ff == 3 && ww == 0 -> type = q.varint().toInt()
                        ff == 4 && ww == 2 -> { val l = q.varint().toInt(); val e = q.p + l; val tmp = IA(64); val rr = Pb(b, q.p, e); while (rr.more()) tmp.add(rr.varint().toInt()); geom = tmp.a.copyOf(tmp.n); q.p = e }
                        else -> q.skip(ww)
                    }
                }
                val g = geom ?: continue
                if (type != 2) continue
                var kind = ""; var detail = ""; var nm = ""; var ref = ""; var ow = 0; var link = false; var mx = 0
                val tg = tags
                if (tg != null) {
                    var i = 0
                    while (i + 1 < tg.size) {
                        val ki = tg[i]; val vi = tg[i + 1]; i += 2
                        if (ki < 0 || ki >= keys.size || vi < 0 || vi >= vals.size) continue
                        val k = keys[ki]
                        val want = k == "kind" || k == "kind_detail" || k == "name" || k == "ref" || k == "is_link" || k.startsWith("oneway") || k.startsWith("maxspeed")
                        if (!want) continue
                        val v = if (cache.containsKey(vi)) cache[vi] else { val vr = vals[vi]; val pv = value(b, vr[0], vr[1]); cache[vi] = pv; pv }
                        when {
                            k == "kind" -> kind = v?.toString() ?: ""
                            k == "kind_detail" -> detail = v?.toString() ?: ""
                            k == "name" -> nm = v?.toString() ?: ""
                            k == "ref" -> ref = v?.toString() ?: ""
                            k == "is_link" -> link = v != false
                            k.startsWith("oneway") -> ow = onewayOf(v)
                            k.startsWith("maxspeed") -> mx = when (v) { is Double -> v.toInt(); is String -> v.filter { it.isDigit() }.toIntOrNull() ?: 0; else -> 0 }
                        }
                    }
                }
                out.add(Road(kind, detail, nm, ref, ow, link, mx, lines(g)))
            }
            return Decoded(if (extent <= 0) 4096 else extent, out)
        }
        return null
    }

    /** Typical driving speed in km/h for a road; 0 = not a road for cars. */
    private fun speedOf(r: Road, sc: Float): Int {
        if (r.kind == "path" || r.kind == "rail" || r.kind == "ferry" || r.kind == "other" || r.kind == "") return 0
        if (r.detail == "pedestrian" || r.detail == "footway" || r.detail == "cycleway" || r.detail == "steps" || r.detail == "track" || r.detail == "path") return 0
        var s = when {
            r.link -> 45
            r.kind == "highway" -> if (r.detail == "motorway") 105 else if (r.detail == "trunk") 90 else 80
            r.kind == "major_road" -> 65
            r.kind == "medium_road" -> 50
            r.kind == "minor_road" -> if (r.detail == "service") 15 else 30
            else -> 30
        }
        if (r.maxKmh in 10..140) s = min(s, max(15, (r.maxKmh * 0.92).toInt()))
        return max(5, (s * sc).toInt())
    }

    private fun clsOf(r: Road): Int = when { r.kind == "highway" -> 5; r.kind == "major_road" -> 4; r.link -> 3; r.kind == "medium_road" -> 3; else -> 2 }

    // ------------------------------------------------------------------ tiles from the saved maps
    internal class Src(val db: SQLiteDatabase, val maxz: Int)

    internal fun tile(srcs: List<Src>, z: Int, x: Int, y: Int): ByteArray? {
        for (s in srcs) {
            if (z > s.maxz) continue
            try {
                val cur = s.db.rawQuery("select d from tiles where z=? and x=? and y=?", arrayOf(z.toString(), x.toString(), y.toString()))
                var raw: ByteArray? = null
                if (cur.moveToFirst()) raw = cur.getBlob(0)
                cur.close()
                if (raw != null && raw.isNotEmpty()) {
                    return if (raw.size >= 2 && (raw[0].toInt() and 0xff) == 0x1f && (raw[1].toInt() and 0xff) == 0x8b) GZIPInputStream(ByteArrayInputStream(raw)).readBytes() else raw
                }
            } catch (_: Throwable) {}
        }
        return null
    }

    internal fun lonOf(z: Int, tx: Int, px: Double, e: Int) = (tx + px / e) / (1 shl z).toDouble() * 360.0 - 180.0
    internal fun latOf(z: Int, ty: Int, py: Double, e: Int): Double {
        val n = PI - 2.0 * PI * (ty + py / e) / (1 shl z).toDouble()
        return Math.toDegrees(atan(sinh(n)))
    }
    internal fun tileX(lon: Double, z: Int) = floor((lon + 180.0) / 360.0 * (1 shl z)).toInt()
    internal fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return floor((1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * (1 shl z)).toInt()
    }

    /** Liang-Barsky: 0 = outside the box, 1 = unchanged, 2 = shortened (tmp has the result, tmp[0..1] start, tmp[2..3] end). */
    private fun clip(x0: Double, y0: Double, x1: Double, y1: Double, bx0: Double, by0: Double, bx1: Double, by1: Double, flags: BooleanArray, tmp: DoubleArray): Int {
        var t0 = 0.0; var t1 = 1.0
        val dx = x1 - x0; val dy = y1 - y0
        val p = doubleArrayOf(-dx, dx, -dy, dy)
        val q = doubleArrayOf(x0 - bx0, bx1 - x0, y0 - by0, by1 - y0)
        for (i in 0 until 4) {
            if (p[i] == 0.0) { if (q[i] < 0) return 0 }
            else {
                val r = q[i] / p[i]
                if (p[i] < 0) { if (r > t1) return 0; if (r > t0) t0 = r }
                else { if (r < t0) return 0; if (r < t1) t1 = r }
            }
        }
        tmp[0] = x0 + t0 * dx; tmp[1] = y0 + t0 * dy; tmp[2] = x0 + t1 * dx; tmp[3] = y0 + t1 * dy
        flags[0] = t0 > 0.0; flags[1] = t1 < 1.0
        return if (flags[0] || flags[1]) 2 else 1
    }

    private fun addTile(g: Graph, z: Int, tx: Int, ty: Int, data: ByteArray, box: DoubleArray?, sc: Float): Int {
        val d = decodeRoads(data) ?: return 0
        val e = d.extent
        val b = if (box == null) doubleArrayOf(0.0, 0.0, e.toDouble(), e.toDouble()) else doubleArrayOf(box[0] * e, box[1] * e, box[2] * e, box[3] * e)
        val fl = BooleanArray(2)
        val res = DoubleArray(4)
        var segs = 0
        for (r in d.roads) {
            val sp0 = speedOf(r, 1f)
            if (sp0 <= 0) continue
            val sp = speedOf(r, sc)
            val nm = g.nameOf(r.ref + "|" + r.name)
            val cls = clsOf(r)
            val ms = (sp / 3.6).toFloat()
            val fwd = r.oneway >= 0; val back = r.oneway <= 0
            for (ln in r.lines) {
                var k = 0
                while (k + 3 < ln.size) {
                    val c = clip(ln[k].toDouble(), ln[k + 1].toDouble(), ln[k + 2].toDouble(), ln[k + 3].toDouble(), b[0], b[1], b[2], b[3], fl, res)
                    k += 2
                    if (c == 0) continue
                    val a = g.node(lonOf(z, tx, res[0], e), latOf(z, ty, res[1], e))
                    val bn = g.node(lonOf(z, tx, res[2], e), latOf(z, ty, res[3], e))
                    if (a == bn) continue
                    if (c == 2) {
                        if (fl[0]) { g.joinNode.add(a); g.joinName.add(nm) }
                        if (fl[1]) { g.joinNode.add(bn); g.joinName.add(nm) }
                    }
                    val len = g.dist(a, bn).toFloat()
                    g.edge(a, bn, len, len / ms, nm, cls, fwd, back)
                    segs++
                }
            }
        }
        return segs
    }

    private fun joinSeams(g: Graph) {
        val cells = HashMap<Long, IA>()
        fun ck(lo: Int, la: Int) = (lo / 200).toLong() * 1_000_000L + (la / 200).toLong()
        for (i in 0 until g.joinNode.n) {
            val n = g.joinNode.a[i]
            cells.getOrPut(ck(g.lon.a[n], g.lat.a[n])) { IA(4) }.add(i)
        }
        var joined = 0
        for (i in 0 until g.joinNode.n) {
            val a = g.joinNode.a[i]
            val cx = g.lon.a[a] / 200; val cy = g.lat.a[a] / 200
            for (dx in -1..1) for (dy in -1..1) {
                val list = cells[cx.toLong() * 1_000_000L + cy.toLong() + dx * 1_000_000L + dy] ?: continue
                for (t in 0 until list.n) {
                    val j = list.a[t]
                    val b = g.joinNode.a[j]
                    if (b <= a) continue
                    val na = g.joinName.a[i]; val nb = g.joinName.a[j]
                    if (na != nb && g.names[na].length > 1 && g.names[nb].length > 1) continue
                    val d = g.dist(a, b)
                    if (d > 16.0 || d < 0.01) continue
                    g.edge(a, b, d.toFloat(), (d / 8.0).toFloat(), na, 2, true, true)
                    joined++
                }
            }
        }
        NovaLog.info("OFFROUTE", "Joined $joined tile seams")
    }

    // ------------------------------------------------------------------ the search
    private class Found(val nodes: IntArray, val edges: IntArray, val cost: Double)

    private fun nearest(g: Graph, lo: Double, la: Double, k: Int, maxM: Double, limit: Int): List<Pair<Int, Double>> {
        val qx = Math.round(lo * 1e5).toInt(); val qy = Math.round(la * 1e5).toInt()
        val best = ArrayList<Pair<Int, Double>>()
        for (i in 0 until limit) {
            if (g.head.a[i] < 0) continue
            val d = distE5(qx, qy, g.lon.a[i], g.lat.a[i])
            if (d > maxM) continue
            if (best.size < k || d < best.last().second) {
                best.add(i to d); best.sortBy { it.second }
                while (best.size > k) best.removeAt(best.size - 1)
            }
        }
        return best
    }

    /** Connected pieces of the road network (direction ignored): comp[node] = piece number, size[piece] = junctions in it. */
    private class Comps(val comp: IntArray, val size: IntArray)
    private fun components(g: Graph, n: Int): Comps {
        val par = IntArray(n) { it }
        fun find(x: Int): Int { var r = x; while (par[r] != r) { par[r] = par[par[r]]; r = par[r] }; return r }
        for (e in 0 until g.eto.n) {
            val a = g.eto.a[e xor 1]; val b = g.eto.a[e]
            if (a >= n || b >= n) continue
            val ra = find(a); val rb = find(b)
            if (ra != rb) par[ra] = rb
        }
        val comp = IntArray(n); val size = IntArray(n)
        for (i in 0 until n) { val r = find(i); comp[i] = r; size[r]++ }
        return Comps(comp, size)
    }

    /** The nearest road junction of each of the biggest road pieces near a point (so a snap onto a lonely side road never blocks the route). */
    private fun snapPoints(g: Graph, cp: Comps, lo: Double, la: Double, maxM: Double, n: Int): List<Pair<Int, Double>> {
        val qx = Math.round(lo * 1e5).toInt(); val qy = Math.round(la * 1e5).toInt()
        val best = HashMap<Int, Pair<Int, Double>>()
        for (i in 0 until n) {
            if (g.head.a[i] < 0 || cp.size[cp.comp[i]] < 60) continue
            val d = distE5(qx, qy, g.lon.a[i], g.lat.a[i])
            if (d > maxM) continue
            val cur = best[cp.comp[i]]
            if (cur == null || d < cur.second) best[cp.comp[i]] = i to d
        }
        return best.values.sortedBy { it.second }.take(5)
    }

    private fun astar(g: Graph, src: Int, snk: Int, pen: FloatArray?, jn: FloatArray?, banned: HashSet<Long>? = null): Found? {
        val n = g.lon.n
        val dist = FloatArray(n) { INF }
        val prevN = IntArray(n) { -1 }
        val prevE = IntArray(n) { -1 }
        val done = BooleanArray(n)
        val tl = g.lon.a[snk]; val tb = g.lat.a[snk]
        val vmax = 110.0 / 3.6
        fun h(i: Int): Float = (distE5(g.lon.a[i], g.lat.a[i], tl, tb) / vmax).toFloat()
        val pq = PriorityQueue<Long>()
        dist[src] = 0f
        pq.add((java.lang.Float.floatToIntBits(h(src)).toLong() shl 32) or src.toLong())
        var pops = 0
        while (pq.isNotEmpty()) {
            val top = pq.poll()!!
            val u = (top and 0xffffffffL).toInt()
            if (done[u]) continue
            done[u] = true
            if (u == snk) break
            if (++pops > 6_000_000) return null
            var e = g.head.a[u]
            while (e >= 0) {
                var c = g.ecost.a[e]
                if (c != INF && !(banned != null && prevE[u] >= 0 && banned.contains((prevE[u].toLong() shl 32) or e.toLong()))) {
                    val v = g.eto.a[e]
                    if (pen != null && e < pen.size) c *= pen[e]
                    if (jn != null) c += jn[v]
                    val nd = dist[u] + c
                    if (nd < dist[v]) {
                        dist[v] = nd; prevN[v] = u; prevE[v] = e
                        pq.add((java.lang.Float.floatToIntBits(nd + h(v)).toLong() shl 32) or v.toLong())
                    }
                }
                e = g.enext.a[e]
            }
        }
        if (dist[snk] == INF) return null
        val ns = ArrayList<Int>(); val es = ArrayList<Int>()
        var x = snk
        while (x != -1) { ns.add(x); if (prevE[x] >= 0) es.add(prevE[x]); x = prevN[x] }
        ns.reverse(); es.reverse()
        return Found(ns.toIntArray(), es.toIntArray(), dist[snk].toDouble())
    }

    // ------------------------------------------------------------------ result
    private fun bearing(a: Point, b: Point): Double {
        val y = sin(Math.toRadians(b.longitude() - a.longitude())) * cos(Math.toRadians(b.latitude()))
        val x = cos(Math.toRadians(a.latitude())) * sin(Math.toRadians(b.latitude())) - sin(Math.toRadians(a.latitude())) * cos(Math.toRadians(b.latitude())) * cos(Math.toRadians(b.longitude() - a.longitude()))
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun modifier(d: Double): String {
        val a = abs(d)
        val side = if (d > 0) "right" else "left"
        return when { a < 25 -> "straight"; a < 60 -> "slight $side"; a < 125 -> side; else -> "sharp $side" }
    }

    private fun build(g: Graph, f: Found, from: Point, to: Point, lang: String, tag: String, jn: FloatArray?): Routing.RouteInfo {
        // route points: the real start, every road node, the real target (virtual first and last nodes are left out)
        val pts = ArrayList<Point>()
        pts.add(from)
        for (i in 1 until f.nodes.size - 1) pts.add(Point.fromLngLat(g.lon.a[f.nodes[i]] * 1e-5, g.lat.a[f.nodes[i]] * 1e-5))
        pts.add(to)
        // per-segment name and time (segment i joins pts[i] and pts[i+1])
        val segName = IntArray(pts.size - 1) { -1 }
        val segSec = DoubleArray(pts.size - 1)
        val segLen = DoubleArray(pts.size - 1)
        for (i in 0 until pts.size - 1) {
            segLen[i] = Routing.distM(pts[i], pts[i + 1])
            val ei = i // edge i joins nodes[i] and nodes[i+1]; nodes[0] is virtual, so edge i is the walk to the first road node
            if (ei < f.edges.size) { segSec[i] = g.ecost.a[f.edges[ei]].toDouble() + (if (jn != null && ei + 1 < f.nodes.size - 1) jn[f.nodes[ei + 1]].toDouble() else 0.0); val nm = g.ename.a[f.edges[ei]]; segName[i] = nm }
        }
        var total = 0.0; var totalS = 0.0
        for (i in segLen.indices) { total += segLen[i]; totalS += segSec[i] }
        fun nm(i: Int): String = if (i < 0 || segName[i] < 0) "" else g.names[segName[i]].substringAfter('|')
        fun rf(i: Int): String = if (i < 0 || segName[i] < 0) "" else g.names[segName[i]].substringBefore('|')
        val steps = JSONArray()
        var startIdx = 0
        var stepDist = 0.0; var stepSec = 0.0
        var curName = nm(1.coerceAtMost(segName.size - 1)); var curRef = rf(1.coerceAtMost(segName.size - 1))
        fun backPoint(i: Int): Point { var j = i; var d = 0.0; while (j > 0 && d < 30.0) { d += segLen[j - 1]; j-- }; return pts[j] }
        fun aheadPoint(i: Int): Point { var j = i; var d = 0.0; while (j < pts.size - 1 && d < 30.0) { d += segLen[j]; j++ }; return pts[j] }
        fun addStep(type: String, mod: String, atIdx: Int, name: String, ref: String, dist: Double, sec: Double, bIn: Double, bOut: Double) {
            val m = JSONObject().put("type", type).put("bearing_before", bIn.toInt()).put("bearing_after", bOut.toInt())
                .put("location", JSONArray().put(pts[atIdx].longitude()).put(pts[atIdx].latitude()))
            if (mod.isNotEmpty()) m.put("modifier", mod)
            steps.put(JSONObject().put("distance", dist).put("duration", sec).put("name", name).put("ref", ref).put("driving_side", "right").put("maneuver", m))
        }
        var pendType = "depart"; var pendMod = ""; var pendIn = 0.0
        var pendOut = bearing(pts[0], aheadPoint(0))
        for (i in 1 until pts.size - 1) {
            val bIn = bearing(backPoint(i), pts[i]); val bOut = bearing(pts[i], aheadPoint(i))
            var d = bOut - bIn; while (d > 180) d -= 360; while (d < -180) d += 360
            val n2 = nm(i); val r2 = rf(i)
            val nameChanged = (n2.isNotEmpty() || r2.isNotEmpty()) && (n2 != curName || r2 != curRef)
            val turn = abs(d) >= 35.0
            stepDist += segLen[i - 1]; stepSec += segSec[i - 1]
            if ((turn || nameChanged) && stepDist > 25.0) {
                addStep(pendType, pendMod, startIdx, curName, curRef, stepDist, stepSec, pendIn, pendOut)
                startIdx = i; stepDist = 0.0; stepSec = 0.0
                pendType = if (turn) "turn" else "new name"; pendMod = if (turn) modifier(d) else "straight"; pendIn = bIn; pendOut = bOut
                if (n2.isNotEmpty() || r2.isNotEmpty()) { curName = n2; curRef = r2 }
            }
        }
        stepDist += segLen[pts.size - 2]; stepSec += segSec[pts.size - 2]
        addStep(pendType, pendMod, startIdx, curName, curRef, stepDist, stepSec, pendIn, pendOut)
        addStep("arrive", "", pts.size - 1, "", "", 0.0, 0.0, bearing(backPoint(pts.size - 1), pts[pts.size - 1]), 0.0)
        val leg = JSONObject().put("steps", steps)
        val parsed = Instr.fill(Routing.parseSteps(JSONObject().put("legs", JSONArray().put(leg))), lang)
        val r = Routing.RouteInfo(pts, total, totalS, null, parsed)
        r.tag = tag; r.provider = "nova"
        return r
    }

    // ------------------------------------------------------------------ entry
    /** Routes from the saved Nova maps. Returns null with a reason when there is no map or no road link. */
    @Volatile private var packNote = ""

    /** Build 195: every offline route failure says where it came from. */
    fun routes(c: Context, from: Point, to: Point, lang: String, avoid: Avoid?, quick: Boolean = false): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        packNote = ""
        if (quick) quickTL.set(true)
        val r = try { routesCore(c, from, to, lang, avoid) } finally { quickTL.remove() }
        val f = r.second ?: return r
        if (r.first != null || f.message.contains("Source:")) return r
        val src = StringBuilder("Source: Nova offline router. ")
        try {
            val packs = RoutePack.installed(c)
            val maps = NovaTiles.list(c).filter { it.kind != "route" }
            src.append(when {
                packNote.isNotEmpty() -> packNote
                packs.isEmpty() -> "No routing pack is installed on this phone (Settings 10.25 downloads it), so the drawn map tiles were used."
                else -> "The installed routing pack(s) (" + packs.joinToString { it.name } + ") do not cover both places, so the drawn map tiles were used."
            })
            src.append(" Saved maps: ").append(maps.size).append(".")
            if (NovaFlavor.LITE) src.append(" Version: Lite.")
        } catch (_: Throwable) {}
        return r.first to Routing.Failure(f.message + "\n\n" + src.toString())
    }

    private fun routesCore(c: Context, from: Point, to: Point, lang: String, avoid: Avoid?): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val t0 = System.currentTimeMillis()
        val pk = try { RoutePack.forRoute(c, from, to) } catch (_: Throwable) { null }
        if (pk != null) {
            try {
                val r = packRoutes(c, pk, from, to, lang, avoid, t0)
                if (r.first != null) return r
                packNote = "The routing pack ${pk.name} found no route (${r.second?.message}), so the drawn map tiles were tried next."
                NovaLog.warn("OFFROUTE", "The routing pack found no route (${r.second?.message}); trying the saved map tiles")
            } catch (ex: Throwable) { packNote = "The routing pack ${pk.name} failed with an error (${ex.message}), so the drawn map tiles were tried next."; NovaLog.error("OFFROUTE", "The routing pack failed; trying the saved map tiles", ex) }
        }
        val maps = try { NovaTiles.list(c) } catch (_: Throwable) { emptyList() }
        if (maps.isEmpty()) return null to Routing.Failure("No internet connection, and there is no saved Nova map for offline routes. Download the map of this country in Settings 10.")
        val srcs = ArrayList<Src>()
        try {
            for (m in maps) {
                try { srcs.add(Src(SQLiteDatabase.openDatabase(m.file.path, null, SQLiteDatabase.OPEN_READONLY), m.maxz)) } catch (_: Throwable) {}
            }
            if (srcs.isEmpty()) return null to Routing.Failure("The saved Nova maps could not be opened.")
            val maxZ = srcs.maxOf { it.maxz }
            val zh = min(14, maxZ)
            val minLon = min(from.longitude(), to.longitude()); val maxLon = max(from.longitude(), to.longitude())
            val minLat = min(from.latitude(), to.latitude()); val maxLat = max(from.latitude(), to.latitude())
            var margin = max(0.08, 0.3 * max(maxLon - minLon, maxLat - minLat))
            var x0 = 0; var x1 = 0; var y0 = 0; var y1 = 0
            while (true) {
                x0 = tileX(minLon - margin, Z_LO); x1 = tileX(maxLon + margin, Z_LO)
                y0 = tileY(maxLat + margin, Z_LO); y1 = tileY(minLat - margin, Z_LO)
                if ((x1 - x0 + 1) * (y1 - y0 + 1) <= 700 || margin <= 0.05) break
                margin *= 0.8
            }
            val g = Graph()
            val sc = (if (Brain.on(c, "off_speed")) Brain.num(c, "off_speed") / 100.0 else 1.0).toFloat().coerceIn(0.4f, 1.3f)
            val jsec = (if (Brain.on(c, "off_junction")) Brain.num(c, "off_junction") else 0.0).toFloat().coerceIn(0f, 40f)
            val maxOut = (if (Brain.on(c, "off_routes")) Brain.num(c, "off_routes").toInt() else 2).coerceIn(1, 5)
            var loTiles = 0; var hiTiles = 0; var segs = 0
            val r = if (zh > Z_LO) 1 shl (zh - Z_LO) else 1
            for (tx in x0..x1) for (ty in y0..y1) {
                val lo = tile(srcs, Z_LO, tx, ty)
                if (zh > Z_LO) {
                    var anyHi = false
                    val missing = ArrayList<IntArray>()
                    for (cx in 0 until r) for (cy in 0 until r) {
                        val hd = tile(srcs, zh, tx * r + cx, ty * r + cy)
                        if (hd != null) { anyHi = true; hiTiles++; segs += addTile(g, zh, tx * r + cx, ty * r + cy, hd, null, sc) }
                        else missing.add(intArrayOf(cx, cy))
                    }
                    if (lo != null && (!anyHi || missing.isNotEmpty())) {
                        if (!anyHi) { loTiles++; segs += addTile(g, Z_LO, tx, ty, lo, null, sc) }
                        else for (m in missing) {
                            val q = 1.0 / r
                            loTiles++
                            segs += addTile(g, Z_LO, tx, ty, lo, doubleArrayOf(m[0] * q, m[1] * q, (m[0] + 1) * q, (m[1] + 1) * q), sc)
                        }
                    }
                } else if (lo != null) { loTiles++; segs += addTile(g, Z_LO, tx, ty, lo, null, sc) }
            }
            if (g.lon.n == 0) return null to Routing.Failure("The saved maps have no roads between these two places. Download the map of this area (Settings 10).")
            joinSeams(g)
            NovaLog.info("OFFROUTE", "Road network: ${g.lon.n} junctions, ${g.eto.n / 2} road pieces from $loTiles wide and $hiTiles detailed tiles in ${System.currentTimeMillis() - t0} ms")
            return finish(c, g, from, to, lang, avoid, t0, null, false)
        } catch (ex: Throwable) {
            NovaLog.error("OFFROUTE", "Offline routing failed", ex)
            return null to Routing.Failure("Offline routing failed: ${ex.message ?: ex.javaClass.simpleName}")
        } finally { for (s in srcs) try { s.db.close() } catch (_: Throwable) {} }
    }

    /** Build 177: the part of the routing that is the same for every road source: snapping, the 5 strategies, alternatives. */
    private fun finish(c: Context, g: Graph, from: Point, to: Point, lang: String, avoid: Avoid?, t0: Long, banned: HashSet<Long>?, pack: Boolean): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val jsec = (if (Brain.on(c, "off_junction")) Brain.num(c, "off_junction") else 0.0).toFloat().coerceIn(0f, 40f)
        val maxOut = if (quickTL.get() == true) 1 else (if (Brain.on(c, "off_routes")) Brain.num(c, "off_routes").toInt() else 2).coerceIn(1, 5)
            val roadNodes = g.lon.n
            val cp = components(g, roadNodes)
            var pieces = 0; var biggest = 0
            for (i in 0 until roadNodes) if (cp.comp[i] == i) { pieces++; if (cp.size[i] > biggest) biggest = cp.size[i] }
            val ns = if (pack) snapSegs(g, cp, from.longitude(), from.latitude(), 3000.0, roadNodes) else snapPoints(g, cp, from.longitude(), from.latitude(), 3000.0, roadNodes)
            val ne = if (pack) snapSegs(g, cp, to.longitude(), to.latitude(), 3000.0, roadNodes) else snapPoints(g, cp, to.longitude(), to.latitude(), 3000.0, roadNodes)
            NovaLog.info("OFFROUTE", "Road pieces: $pieces (biggest $biggest junctions); start joins pieces of ${ns.map { if (it.first < roadNodes) cp.size[cp.comp[it.first]] else -1 }} junctions at ${ns.map { it.second.toInt() }} m; target joins ${ne.map { if (it.first < roadNodes) cp.size[cp.comp[it.first]] else -1 }} at ${ne.map { it.second.toInt() }} m")
            if (ns.isEmpty()) return null to Routing.Failure("No saved road within 3 km of your position. Download a detailed map here (Settings 10).")
            if (ne.isEmpty()) return null to Routing.Failure("No saved road within 3 km of the target. Download a detailed map there (Settings 10).")
            val src = g.newNode(Math.round(from.longitude() * 1e5).toInt(), Math.round(from.latitude() * 1e5).toInt())
            val snk = g.newNode(Math.round(to.longitude() * 1e5).toInt(), Math.round(to.latitude() * 1e5).toInt())
            val walkMs = 20.0 / 3.6
            val nm = g.nameOf("|")
            for ((i, d) in ns) g.edge(src, i, d.toFloat(), (d / walkMs).toFloat(), nm, 1, true, false)
            for ((i, d) in ne) g.edge(i, snk, d.toFloat(), (d / walkMs).toFloat(), nm, 1, true, false)
            // junction time: every crossing where three or more road pieces meet costs a few seconds (not on motorways)
            val jn: FloatArray? = if (jsec <= 0f) null else FloatArray(g.lon.n).also { arr ->
                for (i in 0 until g.lon.n) {
                    var deg = 0; var hw = false; var e = g.head.a[i]
                    while (e >= 0) { deg++; if (g.ecls.a[e] >= 5) hw = true; e = g.enext.a[e] }
                    if (deg >= 3 && !hw) arr[i] = jsec
                }
            }
            val ne2 = g.eto.n
            fun penFor(mode: String): FloatArray? {
                val p = FloatArray(ne2) { 1f }
                when (mode) {
                    "time" -> return if (avoid?.motorway == true) p.also { for (e in 0 until ne2) if (g.ecls.a[e] >= 5) it[e] = 6f } else null
                    "short" -> for (e in 0 until ne2) { val cs = g.ecost.a[e]; if (cs != INF && cs > 0f) p[e] = g.elen.a[e] / cs }
                    "main" -> for (e in 0 until ne2) p[e] = when (g.ecls.a[e]) { 5, 4 -> 1f; 3 -> 2.2f; 2 -> 4f; else -> 1f }
                    "nohw" -> for (e in 0 until ne2) if (g.ecls.a[e] >= 5) p[e] = 8f
                }
                return p
            }
            fun pieceOf(n: Int): Int = if (n < roadNodes) cp.comp[n] else -1 - n
            val sharedPiece = ns.any { a -> ne.any { b -> pieceOf(a.first) == pieceOf(b.first) } }
            val best = astar(g, src, snk, penFor("time"), jn, banned) ?: run { NovaLog.warn("OFFROUTE", "No way through: start and target ${if (sharedPiece) "are in the same road piece but one-way streets or a missing link block the way" else "are in different road pieces (a gap in the saved map)"}"); return null to Routing.Failure("The saved maps have no connected road between these two places. A map piece may be missing: download the whole country or the route area (Settings 10).") }
            val out = ArrayList<Routing.RouteInfo>()
            val founds = ArrayList<Found>()
            val main = build(g, best, from, to, lang, "Fastest (offline)", jn)
            out.add(main); founds.add(best)
            var hwLen = 0.0; var allLen = 0.0
            for (e in best.edges) { val l = g.elen.a[e].toDouble(); allLen += l; if (g.ecls.a[e] >= 5) hwLen += l }
            fun sharedWith(f: Found, o: Found): Double {
                val used = HashSet<Int>(); for (e in o.edges) used.add(e shr 1)
                var same = 0.0; var all = 0.0
                for (e in f.edges) { val l = g.elen.a[e].toDouble(); all += l; if ((e shr 1) in used) same += l }
                return if (all > 0) same / all else 1.0
            }
            fun tryAdd(name: String, f: Found?, maxSlow: Double) {
                if (f == null || out.size >= maxOut) return
                try {
                    val rt = build(g, f, from, to, lang, name, jn)
                    if (rt.durationS > main.durationS * maxSlow) { NovaLog.info("OFFROUTE", "$name left out: much slower"); return }
                    for ((k, o) in founds.withIndex()) if (sharedWith(f, o) >= 0.7 || Routing.similar(out[k], rt)) { NovaLog.info("OFFROUTE", "$name left out: same road as another route"); return }
                    out.add(rt); founds.add(f)
                } catch (ex: Throwable) { NovaLog.warn("OFFROUTE", "$name not made: ${ex.message}") }
            }
            if (maxOut > 1) try {
                tryAdd("Main roads (offline)", astar(g, src, snk, penFor("main"), jn, banned), 1.6)
                if (hwLen > 0.05 * allLen && avoid?.motorway != true) tryAdd("Without motorways (offline)", astar(g, src, snk, penFor("nohw"), jn, banned), 1.8)
                tryAdd("Shortest (offline)", astar(g, src, snk, penFor("short"), jn, banned), 1.8)
                // one more road: the roads already used get 2.3 times slower and the search runs again
                val pen = penFor("time") ?: FloatArray(ne2) { 1f }
                for (f in founds) for (e in f.edges) { pen[e] = pen[e] * 2.3f; if ((e xor 1) < pen.size) pen[e xor 1] = pen[e xor 1] * 2.3f }
                tryAdd("Other road (offline)", astar(g, src, snk, pen, jn, banned), 1.6)
            } catch (ex: Throwable) { NovaLog.warn("OFFROUTE", "More roads not made: ${ex.message}") }
            out.sortBy { it.durationS }
            val fast = out[0]
            for (rt in out) rt.delta = if (rt === fast) "" else "+${Math.round((rt.durationS - fast.durationS) / 60.0)} min"
            fast.tag = "Fastest (offline)"
            NovaLog.info("OFFROUTE", "Offline route: ${out.joinToString { "${Math.round(it.distanceM / 1000.0)} km ${Math.round(it.durationS / 60.0)} min" }} in ${System.currentTimeMillis() - t0} ms")
            return out to null
    }

    /** Segment snapping (build 177): the point is joined to the nearest part of a road (a virtual junction on the road line), not only to a road node. */
    private fun snapSegs(g: Graph, cp: Comps, lo: Double, la: Double, maxM: Double, n: Int): List<Pair<Int, Double>> {
        val kx = 111320.0 * cos(Math.toRadians(la)); val ky = 110540.0
        val best = HashMap<Int, DoubleArray>()   // piece -> [edge, t, dist]
        var e = 0
        while (e < g.eto.n) {
            val b = g.eto.a[e]; val a = g.eto.a[e + 1]
            e += 2
            if (a >= n || b >= n || g.head.a[a] < 0) continue
            val comp = cp.comp[a]
            if (cp.size[comp] < 60) continue
            val ax = (g.lon.a[a] * 1e-5 - lo) * kx; val ay = (g.lat.a[a] * 1e-5 - la) * ky
            val bx = (g.lon.a[b] * 1e-5 - lo) * kx; val by = (g.lat.a[b] * 1e-5 - la) * ky
            if (abs(ax) > maxM && abs(bx) > maxM && ax * bx > 0) continue
            if (abs(ay) > maxM && abs(by) > maxM && ay * by > 0) continue
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            var t = if (l2 <= 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / l2
            t = t.coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = sqrt(px * px + py * py)
            if (d > maxM) continue
            val cur = best[comp]
            if (cur == null || d < cur[2]) best[comp] = doubleArrayOf((e - 2).toDouble(), t, d)
        }
        val out = ArrayList<Pair<Int, Double>>()
        for (v in best.values.sortedBy { it[2] }.take(5)) {
            val ed = v[0].toInt(); val t = v[1]; val d = v[2]
            val b = g.eto.a[ed]; val a = g.eto.a[ed + 1]
            if (t < 0.03) { out.add(a to d); continue }
            if (t > 0.97) { out.add(b to d); continue }
            val plon = Math.round((g.lon.a[a] + t * (g.lon.a[b] - g.lon.a[a])).toDouble()).toInt()
            val plat = Math.round((g.lat.a[a] + t * (g.lat.a[b] - g.lat.a[a])).toDouble()).toInt()
            val pn = g.newNode(plon, plat)
            val len = g.elen.a[ed]
            val fwd = g.ecost.a[ed] != INF; val back = g.ecost.a[ed + 1] != INF
            val secs = if (g.ecost.a[ed] != INF) g.ecost.a[ed] else g.ecost.a[ed + 1]
            val per = if (len > 0f && secs != INF) secs / len else 0.1f
            val l1 = (len * t).toFloat(); val l2 = len - l1
            g.edge(a, pn, l1, l1 * per, g.ename.a[ed], g.ecls.a[ed], fwd, back)
            g.edge(pn, b, l2, l2 * per, g.ename.a[ed], g.ecls.a[ed], fwd, back)
            out.add(pn to d)
        }
        return out
    }

    private fun kindOf(cls: Int, link: Boolean): Pair<String, String> = when (cls) {
        0 -> "highway" to "motorway"; 1 -> "highway" to "trunk"; 2, 3 -> "major_road" to ""; 4 -> "medium_road" to ""
        8 -> "minor_road" to "service"; else -> "minor_road" to ""
    }

    /** Routes from the Nova Routing Pack (build 177): real road shapes, one-way streets, banned turns, speeds. */
    private fun packRoutes(c: Context, pk: RoutePack.Meta, from: Point, to: Point, lang: String, avoid: Avoid?, t0: Long): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val key = pk.file.path + "|" + pk.built
        gcache?.let { gc ->
            val inBox = gc.short && from.longitude() in gc.bbox[0]..gc.bbox[1] && from.latitude() in gc.bbox[2]..gc.bbox[3]
            val nearOld = abs(from.longitude() - gc.from.longitude()) < 0.05 && abs(from.latitude() - gc.from.latitude()) < 0.05
            if (gc.key == key && Routing.distM(gc.to, to) < 100.0 && (inBox || nearOld)) {
                NovaLog.info("OFFROUTE", "Routing pack graph reused (${gc.g.lon.n} points): no loading needed")
                return finish(c, gc.g.copy(), from, to, lang, avoid, t0, gc.banned, true)
            }
        }
        val g = Graph()
        val banned = HashSet<Long>()
        val sc = (if (Brain.on(c, "off_speed")) Brain.num(c, "off_speed") / 100.0 else 1.0).toFloat().coerceIn(0.4f, 1.3f)
        val db = SQLiteDatabase.openDatabase(pk.file.path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val cs = pk.cell
            val dist = Routing.distM(from, to)
            val short = dist < 40_000.0
            val m = if (short) 0.12 else 0.2
            val cells = HashSet<Long>()
            fun ck(cx: Int, cy: Int) = cx.toLong() * 100_000L + cy.toLong()
            val steps = max(1, (max(abs(to.longitude() - from.longitude()), abs(to.latitude() - from.latitude())) / 0.05).toInt())
            for (i in 0..steps) {
                val x = from.longitude() + (to.longitude() - from.longitude()) * i / steps
                val y = from.latitude() + (to.latitude() - from.latitude()) * i / steps
                for (cx in floor((x - m) / cs).toInt()..floor((x + m) / cs).toInt()) for (cy in floor((y - m) / cs).toInt()..floor((y + m) / cs).toInt()) cells.add(ck(cx, cy))
            }
            if (short) {
                val x0 = min(from.longitude(), to.longitude()) - 0.08; val x1 = max(from.longitude(), to.longitude()) + 0.08
                val y0 = min(from.latitude(), to.latitude()) - 0.08; val y1 = max(from.latitude(), to.latitude()) + 0.08
                for (cx in floor(x0 / cs).toInt()..floor(x1 / cs).toInt()) for (cy in floor(y0 / cs).toInt()..floor(y1 / cs).toInt()) cells.add(ck(cx, cy))
            }
            fun near(cx: Int, cy: Int, p: Point): Boolean = abs((cx + 0.5) * cs - p.longitude()) < 0.1 && abs((cy + 0.5) * cs - p.latitude()) < 0.1
            val edgeMap = HashMap<Long, Int>()
            var pieces = 0; var pts = 0; var cellN = 0
            for (key in cells) {
                if (pts > 3_500_000) { NovaLog.warn("OFFROUTE", "Routing pack: the road network is very big, the far cells are left out"); break }
                val cx = Math.floorDiv(key + 50_000L, 100_000L).toInt(); val cy = (key - cx.toLong() * 100_000L).toInt()
                val full = short || near(cx, cy, from) || near(cx, cy, to)
                val cur = db.rawQuery("select l,d from cells where cx=? and cy=?", arrayOf(cx.toString(), cy.toString()))
                var any = false
                while (cur.moveToNext()) {
                    val l = cur.getInt(0)
                    if (l >= 2 && !full) continue
                    any = true
                    for (pc in RoutePack.decodeCell(cur.getBlob(1))) {
                        pieces++; pts += pc.lon.size
                        addPiece(g, pc, sc, edgeMap)
                    }
                }
                cur.close()
                if (any) cellN++
            }
            if (g.lon.n == 0) return null to Routing.Failure("The routing pack ${pk.name} has no roads between these two places.")
            // banned turns
            var bans = 0
            for (key in cells) {
                val cx = Math.floorDiv(key + 50_000L, 100_000L).toInt(); val cy = (key - cx.toLong() * 100_000L).toInt()
                val cur = db.rawQuery("select d from rest where cx=? and cy=?", arrayOf(cx.toString(), cy.toString()))
                if (cur.moveToFirst()) for (r in RoutePack.decodeRest(cur.getBlob(0))) {
                    val vn = g.find(r.vlon / 1e6, r.vlat / 1e6); val fn = g.find((r.vlon + r.flon) / 1e6, (r.vlat + r.flat) / 1e6); val tn = g.find((r.vlon + r.tlon) / 1e6, (r.vlat + r.tlat) / 1e6)
                    if (vn < 0 || fn < 0 || tn < 0) continue
                    val ein = edgeMap[(fn.toLong() shl 32) or vn.toLong()] ?: continue
                    val eout = edgeMap[(vn.toLong() shl 32) or tn.toLong()] ?: continue
                    if (r.kind == 0) { banned.add((ein.toLong() shl 32) or eout.toLong()); bans++ }
                    else {
                        var e = g.head.a[vn]
                        while (e >= 0) { if (e != eout && g.ecost.a[e] != INF) { banned.add((ein.toLong() shl 32) or e.toLong()); bans++ }; e = g.enext.a[e] }
                    }
                }
                cur.close()
            }
            NovaLog.info("OFFROUTE", "Routing pack ${pk.name} (${pk.built}): $cellN cells, $pieces road pieces, ${g.lon.n} points, $bans banned turns in ${System.currentTimeMillis() - t0} ms")
            gcache = GCache(key, from, to, short, doubleArrayOf(min(from.longitude(), to.longitude()) - 0.08, max(from.longitude(), to.longitude()) + 0.08, min(from.latitude(), to.latitude()) - 0.08, max(from.latitude(), to.latitude()) + 0.08), g, banned)
            return finish(c, g.copy(), from, to, lang, avoid, t0, banned, true)
        } finally { try { db.close() } catch (_: Throwable) {} }
    }

    private fun addPiece(g: Graph, pc: RoutePack.Piece, sc: Float, edgeMap: HashMap<Long, Int>) {
        val (kind, detail) = kindOf(pc.cls, (pc.flags and 8) != 0)
        val ow = if ((pc.flags and 1) != 0) 1 else if ((pc.flags and 2) != 0) -1 else 0
        val r = Road(kind, detail, pc.name, pc.ref, ow, (pc.flags and 8) != 0, pc.ms, emptyList())
        val sp = speedOf(r, sc)
        if (sp <= 0) return
        val nm = g.nameOf(pc.ref + "|" + pc.name)
        val cls = clsOf(r)
        val ms = (sp / 3.6).toFloat()
        val fwd = ow >= 0; val back = ow <= 0
        var prev = -1
        for (i in pc.lon.indices) {
            val cur = g.node(pc.lon[i] / 1e6, pc.lat[i] / 1e6)
            if (prev >= 0 && prev != cur) {
                val k = (prev.toLong() shl 32) or cur.toLong()
                if (!edgeMap.containsKey(k)) {
                    val len = g.dist(prev, cur).toFloat()
                    g.edge(prev, cur, len, len / ms, nm, cls, fwd, back)
                    val id = g.eto.n - 2
                    edgeMap[k] = id; edgeMap[(cur.toLong() shl 32) or prev.toLong()] = id + 1
                }
            }
            prev = cur
        }
    }
}
