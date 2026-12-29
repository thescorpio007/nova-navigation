package com.nova.navigation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.mapbox.geojson.Point
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import kotlin.concurrent.thread

/**
 * Build 177: the Nova Routing Pack. Offline roads come from OpenStreetMap, built once a month by GitHub into one file per country:
 * real road shapes, one-way streets, banned turns, speeds and road names, plus a names index for search. The phone downloads it on Wi-Fi,
 * continues if it was stopped, and checks the file (SHA-256). Routing and search read this file instead of the drawn map tiles.
 */
object RoutePack {
    private const val INDEX = "https://github.com/thescorpio007/nova-navigation/releases/download/routepacks/routepacks.json"

    class Info(val id: String, val name: String, val w: Double, val s: Double, val e: Double, val n: Double, val bytes: Long, val sha: String, val url: String)
    class Meta(val id: String, val name: String, val w: Double, val s: Double, val e: Double, val n: Double, val cell: Double, val built: String, val file: File)
    class Piece(val cls: Int, val flags: Int, val ms: Int, val name: String, val ref: String, val lon: IntArray, val lat: IntArray)
    class Rest(val kind: Int, val vlon: Int, val vlat: Int, val flon: Int, val flat: Int, val tlon: Int, val tlat: Int)

    private val http: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build() }
    @Volatile var busy = false
    @Volatile var progress = ""

    fun dir(c: Context): File = File(c.filesDir, "routepacks").also { it.mkdirs() }
    fun file(c: Context, id: String) = File(dir(c), "routepack-$id.novapack")

    private var cache: List<Meta> = emptyList()
    private var cacheKey = ""

    @Synchronized fun installed(c: Context): List<Meta> {
        val fs = dir(c).listFiles { f -> f.name.endsWith(".novapack") }?.sortedBy { it.name } ?: emptyList()
        val key = fs.joinToString("|") { it.name + it.length() + it.lastModified() }
        if (key == cacheKey) return cache
        val out = ArrayList<Meta>()
        for (f in fs) metaOf(f)?.let { out.add(it) }
        cache = out; cacheKey = key
        return out
    }

    fun metaOf(f: File): Meta? {
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
            val m = HashMap<String, String>()
            val cur = db.rawQuery("select k,v from meta", null)
            while (cur.moveToNext()) m[cur.getString(0)] = cur.getString(1)
            cur.close()
            Meta(m["id"] ?: return null, m["name"] ?: "", m["w"]!!.toDouble(), m["s"]!!.toDouble(), m["e"]!!.toDouble(), m["n"]!!.toDouble(), (m["cell"] ?: "0.1").toDouble(), m["built"] ?: "", f)
        } catch (_: Throwable) { null } finally { try { db?.close() } catch (_: Throwable) {} }
    }

    private fun area(i: Info) = (i.e - i.w).coerceAtLeast(0.001) * (i.n - i.s).coerceAtLeast(0.001)

    /** Build 188: the pack of a country: by the country code in its name first, else the SMALLEST pack that contains the position (a wide pack such as Iran must not win over the Emirates). */
    fun pickFor(idx: List<Info>, iso: String?, lon: Double?, lat: Double?): Info? {
        if (iso != null) idx.filter { CountryNames.isosOfPack(it.name).contains(iso) }.minByOrNull { area(it) }?.let { return it }
        if (lon == null || lat == null) return null
        return idx.filter { lon >= it.w && lon <= it.e && lat >= it.s && lat <= it.n }.minByOrNull { area(it) }
    }

    /** Build 188: one pack per saved map (country maps by country code, other maps by their centre), never every pack that merely overlaps. */
    fun wantedFor(idx: List<Info>, maps: List<NovaTiles.MapInfo>): List<Info> {
        val out = LinkedHashMap<String, Info>()
        for (m in maps) {
            val iso = if (m.kind == "country") CountryNames.isoOf(m.name) else null
            pickFor(idx, iso, (m.w + m.e) / 2, (m.s + m.n) / 2)?.let { out[it.id] = it }
        }
        return out.values.toList()
    }

    /** Build 188: removes a routing pack from the app AND from Download/NovaNavigation/RoutingPacks (otherwise it would be put back). */
    fun remove(c: Context, id: String): Boolean {
        val f = file(c, id)
        val ok = !f.exists() || f.delete()
        try { shaFile(c, id).delete() } catch (_: Throwable) {}
        try { DownloadStore.delete(c, "RoutingPacks", f.name) } catch (_: Throwable) {}
        NovaLog.info("PACK", "Routing pack $id removed")
        return ok
    }

    fun forPoint(c: Context, lon: Double, lat: Double): Meta? = installed(c).firstOrNull { lon >= it.w && lon <= it.e && lat >= it.s && lat <= it.n }
    fun forRoute(c: Context, from: Point, to: Point): Meta? {
        val a = forPoint(c, from.longitude(), from.latitude()) ?: return null
        return if (a.w <= to.longitude() && to.longitude() <= a.e && a.s <= to.latitude() && to.latitude() <= a.n) a else null
    }
    fun covers(c: Context, w: Double, s: Double, e: Double, n: Double): Boolean =
        installed(c).any { it.w <= (w + e) / 2 && (w + e) / 2 <= it.e && it.s <= (s + n) / 2 && (s + n) / 2 <= it.n }

    // ------------------------------------------------------------------ reading a cell
    private class Rd(val b: ByteArray) {
        var p = 0
        fun u8(): Int = b[p++].toInt() and 0xff
        fun varint(): Long { var r = 0L; var sh = 0; while (true) { val x = u8(); r = r or ((x and 0x7f).toLong() shl sh); if (x < 0x80) return r; sh += 7 } }
        fun zz(): Int { val v = varint(); return ((v ushr 1) xor -(v and 1)).toInt() }
        fun str(n: Int): String { val s = String(b, p, n, Charsets.UTF_8); p += n; return s }
    }

    private fun inflate(z: ByteArray): ByteArray {
        val inf = Inflater()
        inf.setInput(z)
        val out = java.io.ByteArrayOutputStream(z.size * 4)
        val buf = ByteArray(65536)
        while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n) }
        inf.end()
        return out.toByteArray()
    }

    fun decodeCell(z: ByteArray): List<Piece> {
        val r = Rd(inflate(z))
        val n = r.varint().toInt()
        val ns = r.varint().toInt()
        val st = ArrayList<String>(ns + 1); st.add("")
        for (i in 0 until ns) { val l = r.varint().toInt(); st.add(r.str(l)) }
        val out = ArrayList<Piece>(n)
        for (i in 0 until n) {
            val cls = r.u8(); val fl = r.u8(); val ms = r.u8()
            val name = st[r.varint().toInt()]; val ref = st[r.varint().toInt()]
            val np = r.varint().toInt()
            val lo = IntArray(np); val la = IntArray(np)
            var x = 0; var y = 0
            for (k in 0 until np) { x += r.zz(); y += r.zz(); lo[k] = x; la[k] = y }
            out.add(Piece(cls, fl, ms, name, ref, lo, la))
        }
        return out
    }

    fun decodeRest(z: ByteArray): List<Rest> {
        val r = Rd(inflate(z))
        val n = r.varint().toInt()
        val out = ArrayList<Rest>(n)
        for (i in 0 until n) { val k = r.u8(); val vx = r.zz(); val vy = r.zz(); out.add(Rest(k, vx, vy, r.zz(), r.zz(), r.zz(), r.zz())) }
        return out
    }

    // ------------------------------------------------------------------ search
    /** Places, streets, house numbers and named places from the pack for the typed words (all words must start a word), best first. */
    fun search(c: Context, q: String, near: Point?, max: Int = 8): List<Routing.Place> {
        val packs = installed(c)
        if (packs.isEmpty()) return emptyList()
        val ws = NovaPlaces.norm(q).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (ws.isEmpty()) return emptyList()
        class H(val name: String, val kind: String, val lat: Double, val lon: Double, val sc: Int, val d: Double)
        val hits = ArrayList<H>()
        for (pk in packs) {
            var db: SQLiteDatabase? = null
            try {
                db = SQLiteDatabase.openDatabase(pk.file.path, null, SQLiteDatabase.OPEN_READONLY)
                val where = ws.joinToString(" and ") { "k like ?" }
                val args = ws.map { "%$it%" }.toTypedArray()
                val cur = db.rawQuery("select k,n,ne,na,t,lat,lon,c from names where $where limit 4000", args)
                while (cur.moveToNext()) {
                    val k = cur.getString(0)
                    val toks = k.split(Regex("[^\\p{L}\\p{N}]+"))
                    if (!ws.all { w -> toks.any { it.startsWith(w) } }) continue
                    val t = cur.getInt(4)
                    val lang = T.resolve(c)
                    val nm = when { lang == "ar" && cur.getString(3).isNotEmpty() -> cur.getString(3); lang == "en" && cur.getString(2).isNotEmpty() -> cur.getString(2); else -> cur.getString(1) }
                    var sc = when (t) { 0 -> 12; 2 -> 7; 3 -> 4; else -> 3 }
                    val joined = ws.joinToString(" ")
                    if (k == joined) sc += 40 else if (k.startsWith(joined)) sc += 15
                    val lat = cur.getDouble(5); val lon = cur.getDouble(6)
                    val d = if (near != null) hav(near.latitude(), near.longitude(), lat, lon) else 0.0
                    val kind = when (t) { 0 -> cur.getString(7); 1 -> T.t("street"); 3 -> T.t("address"); else -> cur.getString(7).substringAfter('=').replace('_', ' ') }
                    hits.add(H(nm, kind, lat, lon, sc, d))
                }
                cur.close()
            } catch (_: Throwable) {} finally { try { db?.close() } catch (_: Throwable) {} }
        }
        val sorted = hits.sortedWith(compareByDescending<H> { it.sc }.thenBy { it.d })
        val seen = HashSet<String>(); val out = ArrayList<Routing.Place>()
        for (h in sorted) {
            if (!seen.add(NovaPlaces.norm(h.name) + "|" + "%.2f".format(java.util.Locale.US, h.lat) + "|" + "%.2f".format(java.util.Locale.US, h.lon))) continue
            out.add(Routing.Place(h.name, (if (near != null) "%.1f km".format(java.util.Locale.US, h.d) + " · " else "") + h.kind + " · " + T.t("routing pack"), Point.fromLngLat(h.lon, h.lat)))
            if (out.size >= max) break
        }
        return out
    }

    private fun hav(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dLat = Math.toRadians(la2 - la1); val dLon = Math.toRadians(lo2 - lo1)
        val a = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dLon / 2).let { it * it }
        return 2 * 6371.0 * Math.asin(Math.sqrt(a))
    }

    // ------------------------------------------------------------------ download
    @Volatile var lastIndexError: String? = null

    /** Build 195: downloads may run when the chosen connection allows it (Wi-Fi only when Settings 14.12 says Wi-Fi). */
    fun netOk(c: Context): Boolean = !SimNet.any && (Prefs.dlNet(c) != "wifi" || UpdateFlow.onWifi(c))

    fun fetchIndex(): List<Info>? {
        lastIndexError = null
        if (SimNet.noInternet) { lastIndexError = "no internet (simulation)"; return null }
        return try {
            http.newCall(Request.Builder().url(INDEX).header("User-Agent", "NovaNavigation/1.0 (Android)").build()).execute().use { r ->
                if (!r.isSuccessful) { lastIndexError = "the server answered HTTP ${r.code}"; NovaLog.warn("PACK", "The routing pack list answered HTTP ${r.code}"); return null }
                val a = JSONArray(r.body?.string() ?: "[]")
                (0 until a.length()).map { val o = a.getJSONObject(it); Info(o.getString("id"), o.getString("name"), o.getDouble("w"), o.getDouble("s"), o.getDouble("e"), o.getDouble("n"), o.getLong("bytes"), o.getString("sha256"), o.getString("url")) }
            }
        } catch (e: Throwable) { lastIndexError = e.message ?: e.javaClass.simpleName; NovaLog.warn("PACK", "Routing pack list not read: ${e.message}"); null }
    }

    private fun shaOf(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins -> val b = ByteArray(1 shl 16); while (true) { val n = ins.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun shaFile(c: Context, id: String) = File(dir(c), "routepack-$id.sha")

    /** Downloads (or continues) the pack of one country. Returns null when it is saved, else the reason. Blocking. */
    @Synchronized fun download(c: Context, id: String): String? {
        if (busy) return "A routing pack download is already running"
        busy = true
        try {
            val info = fetchIndex()?.firstOrNull { it.id == id } ?: return "The routing pack list is not available now"
            val title = T.t("Routing pack") + " " + info.name
            val fin = file(c, id); val part = File(fin.path + ".part")
            PendingDl.add(c, JSONObject().put("key", "pack|$id").put("type", "pack").put("id", id).put("name", title).put("bytes", info.bytes).put("at", System.currentTimeMillis()))
            var restarted = false
            while (true) {
                var off = if (part.exists()) part.length() else 0L
                if (off > info.bytes) { part.delete(); off = 0L }
                NovaLog.info("PACK", "$title: ${NovaTiles.mb(info.bytes)}, " + (if (off > 0) "continuing at ${NovaTiles.mb(off)}" else "starting"))
                if (off < info.bytes) {
                    val rq = Request.Builder().url(info.url).header("User-Agent", "NovaNavigation/1.0 (Android)").apply { if (off > 0) header("Range", "bytes=$off-") }.build()
                    http.newCall(rq).execute().use { r ->
                        if (r.code == 200 && off > 0) { part.delete(); off = 0L }
                        else if (r.code != 200 && r.code != 206) return "The server answered HTTP ${r.code}"
                        val body = r.body ?: return "No data from the server"
                        FileOutputStream(part, off > 0).use { out ->
                            val ins = body.byteStream(); val buf = ByteArray(1 shl 16)
                            var done = off; var last = 0
                            while (true) {
                                if (!netOk(c)) return "The connection was lost or is not allowed (Settings 14.12); it continues by itself"
                                val n = ins.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                val pc = (done * 100 / info.bytes).toInt().coerceIn(0, 99)
                                if (pc != last) { last = pc; progress = "$pc %"; NovaTiles.progressNote(c, title, pc) }
                            }
                        }
                    }
                }
                if (part.length() != info.bytes) return "The file is not complete yet (${NovaTiles.mb(part.length())} of ${NovaTiles.mb(info.bytes)}); it continues later"
                if (shaOf(part) != info.sha) {
                    part.delete()
                    if (restarted) return "The file did not pass the SHA-256 check twice"
                    restarted = true; NovaLog.warn("PACK", "$title: the checksum did not match: starting again"); continue
                }
                break
            }
            if (metaOf(part) == null) { part.delete(); return "The routing pack could not be opened" }
            if (fin.exists()) fin.delete()
            if (!part.renameTo(fin)) return "The routing pack could not be saved"
            try { shaFile(c, id).writeText(info.sha) } catch (_: Throwable) {}
            PendingDl.remove(c, "pack|$id")
            NovaLog.info("PACK", "$title saved: ${NovaTiles.mb(fin.length())}")
            NovaTiles.clearProgress(c)
            NovaTiles.notifyPublic(c, T.t("Routing pack saved") + ": " + CountryNames.packLabel(info.name))
            progress = ""
            return null
        } catch (e: Throwable) {
            NovaLog.warn("PACK", "Routing pack download stopped: ${e.message}")
            NovaTiles.clearProgress(c)
            return e.message ?: e.javaClass.simpleName
        } finally { busy = false }
    }

    @Volatile private var lastAuto = 0L

    /** At every start and every few hours on Wi-Fi: packs of the countries of the saved maps are downloaded, and a newer pack replaces an older one. */
    fun autoAsync(c: Context) {
        val app = c.applicationContext
        if (busy || !Prefs.novaMapAuto(app) || !UpdateFlow.onWifi(app) || SimNet.any || NetHealth.down) return
        val now = System.currentTimeMillis()
        if (now - lastAuto < 3L * 3600_000L) return
        lastAuto = now
        thread(name = "RoutePackAuto") {
            try {
                val idx = fetchIndex() ?: return@thread
                val maps = try { NovaTiles.list(app).filter { it.kind != "route" } } catch (_: Throwable) { emptyList() }
                val wantedIds = wantedFor(idx, maps).map { it.id }.toSet()
                for (i in idx) {
                    val mine = installed(app).firstOrNull { it.id == i.id }
                    val wanted = wantedIds.contains(i.id)
                    if (mine == null) { if (wanted) { val r = download(app, i.id); if (r != null) NovaLog.warn("PACK", "${i.name}: $r") } }
                    else {
                        val old = try { shaFile(app, i.id).readText() } catch (_: Throwable) { "" }
                        if (old != i.sha && now - mine.file.lastModified() > 6L * 86_400_000L) { val r = download(app, i.id); if (r != null) NovaLog.warn("PACK", "${i.name} update: $r") }
                    }
                }
            } catch (e: Throwable) { NovaLog.warn("PACK", "Routing pack check failed: ${e.message}") }
        }
    }

    /** The button: downloads or updates the pack of the saved maps' country (or the first pack if there is no map yet). Wi-Fi needed. */
    fun runNow(c: Context, done: (String?) -> Unit) {
        val app = c.applicationContext
        if (busy) { done("A routing pack download is already running"); return }
        if (!UpdateFlow.onWifi(app)) { done("Wi-Fi is needed"); return }
        thread(name = "RoutePackNow") {
            val idx = fetchIndex()
            if (idx == null || idx.isEmpty()) { done("The routing pack list is not available now"); return@thread }
            val maps = try { NovaTiles.list(app).filter { it.kind != "route" } } catch (_: Throwable) { emptyList() }
            val loc = LocationHub.lastLoc
            val pick = wantedFor(idx, maps).ifEmpty { listOfNotNull(if (loc != null) pickFor(idx, null, loc.longitude, loc.latitude) else null) }
            if (pick.isEmpty()) { done("Choose a country first (no saved map and no position yet)"); return@thread }
            NovaLog.info("PACK", "Routing packs chosen: " + pick.joinToString { it.name })
            var err: String? = null
            for (i in pick) { val r = download(app, i.id); if (r != null) err = r }
            done(err)
        }
    }

    fun downloadAsync(c: Context, id: String, done: (String?) -> Unit) {
        val app = c.applicationContext
        if (busy) { done("A routing pack download is already running"); return }
        if (!UpdateFlow.onWifi(app)) { done("Wi-Fi is needed"); return }
        thread(name = "RoutePackOne") { done(download(app, id)) }
    }

    fun status(c: Context): String {
        val l = installed(c)
        if (l.isEmpty()) return if (busy) T.t("downloading") + " " + progress else T.t("not downloaded yet")
        return l.joinToString(" · ") { CountryNames.packLabel(it.name) + " " + NovaTiles.mb(it.file.length()) + " (" + it.built + ")" }
    }
}
