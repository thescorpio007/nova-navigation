package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.Locale

/** Home, Work and favourite places (stage 6). Stored on the phone only. */
object Saved {
    class Item(val id: String, val kind: String, val name: String, val detail: String, val lon: Double, val lat: Double) {
        fun place() = Routing.Place(name, detail, Point.fromLngLat(lon, lat))
    }

    fun list(c: Context): List<Item> {
        val out = ArrayList<Item>()
        try {
            val a = JSONArray(Prefs.savedJson(c))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Item(o.getString("id"), o.getString("k"), o.getString("n"), o.optString("d", ""), o.getDouble("x"), o.getDouble("y")))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SAVED", "Could not read saved places: ${e.message}")
        }
        return out
    }

    private fun save(c: Context, l: List<Item>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("id", it.id).put("k", it.kind).put("n", it.name).put("d", it.detail).put("x", it.lon).put("y", it.lat)) }
        Prefs.setSavedJson(c, a.toString())
    }

    fun home(c: Context) = list(c).firstOrNull { it.kind == "home" }
    fun work(c: Context) = list(c).firstOrNull { it.kind == "work" }
    fun favourites(c: Context) = list(c).filter { it.kind == "fav" }

    /** Home or Work: replaces the old one. */
    fun setKind(c: Context, kind: String, p: Routing.Place) {
        val l = list(c).filter { it.kind != kind }.toMutableList()
        l.add(Item("$kind", kind, p.name, p.detail, p.point.longitude(), p.point.latitude()))
        save(c, l)
        NovaLog.info("SAVED", "$kind set")
    }

    fun addFav(c: Context, p: Routing.Place, label: String) {
        val l = list(c).toMutableList()
        l.add(Item("fav-${System.currentTimeMillis()}", "fav", label.ifBlank { p.name }, p.detail, p.point.longitude(), p.point.latitude()))
        save(c, l)
        NovaLog.info("SAVED", "favourite added")
    }

    fun remove(c: Context, id: String) = save(c, list(c).filter { it.id != id })

    fun rename(c: Context, id: String, name: String) =
        save(c, list(c).map { if (it.id == id) Item(it.id, it.kind, name.ifBlank { it.name }, it.detail, it.lon, it.lat) else it })

    /** Turns a favourite into Home or Work (the favourite is removed). */
    fun promote(c: Context, id: String, kind: String) {
        val it = list(c).firstOrNull { x -> x.id == id } ?: return
        setKind(c, kind, it.place())
        remove(c, id)
    }
}

/**
 * Destinations chosen for real navigation: the last 30, plus any pinned ones (pins never push out and are never pushed out).
 * Stored in the app settings, so the password-locked backup carries them. Each entry counts visits and the part of the
 * day it was chosen in, which feeds the "Usual" suggestions.
 */
object Recents {
    const val MAX = 30

    class Entry(
        val name: String, val detail: String, val lon: Double, val lat: Double,
        val ts: Long, val visits: Int, val pinned: Boolean, val buckets: IntArray
    ) {
        fun place() = Routing.Place(name, detail, Point.fromLngLat(lon, lat))
        fun same(p: Routing.Place) = name == p.name && detail == p.detail
    }

    private fun bucket(ts: Long): Int {
        val h = java.util.Calendar.getInstance().apply { timeInMillis = ts }.get(java.util.Calendar.HOUR_OF_DAY)
        return h / 6
    }

    fun entries(c: Context): List<Entry> {
        val out = ArrayList<Entry>()
        try {
            val a = JSONArray(Prefs.recentsJson(c))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val b = IntArray(4)
                o.optJSONArray("b")?.let { ba -> for (k in 0 until minOf(4, ba.length())) b[k] = ba.optInt(k) }
                out.add(Entry(o.getString("n"), o.optString("d", ""), o.getDouble("x"), o.getDouble("y"),
                    o.optLong("t", 0L), o.optInt("v", 1), o.optBoolean("p", false), b))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not read recent places: ${e.message}")
        }
        return out
    }

    /** Pinned first, then newest first. */
    fun list(c: Context): List<Routing.Place> = entries(c).map { it.place() }

    private fun write(c: Context, l: List<Entry>) {
        val a = JSONArray()
        l.forEach {
            a.put(JSONObject().put("n", it.name).put("d", it.detail).put("x", it.lon).put("y", it.lat)
                .put("t", it.ts).put("v", it.visits).put("p", it.pinned).put("b", JSONArray(it.buckets.toList())))
        }
        Prefs.setRecentsJson(c, a.toString())
    }

    private fun order(l: List<Entry>): List<Entry> {
        val pinned = l.filter { it.pinned }.sortedByDescending { it.ts }
        val rest = l.filter { !it.pinned }.sortedByDescending { it.ts }.take(MAX)
        return pinned + rest
    }

    fun add(c: Context, p: Routing.Place) {
        try {
            val now = System.currentTimeMillis()
            val all = entries(c)
            val old = all.firstOrNull { it.same(p) }
            val b = old?.buckets?.copyOf() ?: IntArray(4)
            b[bucket(now)]++
            val e = Entry(p.name, p.detail, p.point.longitude(), p.point.latitude(), now, (old?.visits ?: 0) + 1, old?.pinned ?: false, b)
            write(c, order(all.filter { !it.same(p) } + e))
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not save recent place: ${e.message}")
        }
    }

    fun togglePin(c: Context, p: Routing.Place) {
        write(c, order(entries(c).map { if (it.same(p)) Entry(it.name, it.detail, it.lon, it.lat, it.ts, it.visits, !it.pinned, it.buckets) else it }))
    }

    fun remove(c: Context, p: Routing.Place) = write(c, entries(c).filter { !it.same(p) })

    fun clear(c: Context) = Prefs.setRecentsJson(c, "[]")

    fun isPinned(c: Context, p: Routing.Place) = entries(c).any { it.same(p) && it.pinned }

    /** Places chosen at least twice, best match for this time of day first (at most [n]). */
    fun usual(c: Context, n: Int = 3): List<Routing.Place> {
        val b = bucket(System.currentTimeMillis())
        return entries(c).filter { it.visits >= 2 }
            .sortedByDescending { it.visits + 2 * it.buckets[b] }
            .take(n).map { it.place() }
    }
}

/** Simulated drives: the last 30 (start and end with exact coordinates) plus pinned ones. In the backup like the rest. */
object SimHistory {
    const val MAX = 30

    class Entry(
        val fromName: String, val fromDetail: String, val fromLon: Double, val fromLat: Double,
        val toName: String, val toDetail: String, val toLon: Double, val toLat: Double,
        val ts: Long, val runs: Int, val pinned: Boolean
    ) {
        fun from() = Routing.Place(fromName, fromDetail, Point.fromLngLat(fromLon, fromLat))
        fun to() = Routing.Place(toName, toDetail, Point.fromLngLat(toLon, toLat))
        fun key() = "%.5f,%.5f>%.5f,%.5f".format(Locale.US, fromLon, fromLat, toLon, toLat)
    }

    fun list(c: Context): List<Entry> {
        val out = ArrayList<Entry>()
        try {
            val a = JSONArray(Prefs.simHistoryJson(c))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Entry(o.getString("fn"), o.optString("fd", ""), o.getDouble("fx"), o.getDouble("fy"),
                    o.getString("tn"), o.optString("td", ""), o.getDouble("tx"), o.getDouble("ty"),
                    o.optLong("t", 0L), o.optInt("r", 1), o.optBoolean("p", false)))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SIM", "Could not read simulation history: ${e.message}")
        }
        return out
    }

    private fun write(c: Context, l: List<Entry>) {
        val a = JSONArray()
        l.forEach {
            a.put(JSONObject().put("fn", it.fromName).put("fd", it.fromDetail).put("fx", it.fromLon).put("fy", it.fromLat)
                .put("tn", it.toName).put("td", it.toDetail).put("tx", it.toLon).put("ty", it.toLat)
                .put("t", it.ts).put("r", it.runs).put("p", it.pinned))
        }
        Prefs.setSimHistoryJson(c, a.toString())
    }

    private fun order(l: List<Entry>): List<Entry> =
        l.filter { it.pinned }.sortedByDescending { it.ts } + l.filter { !it.pinned }.sortedByDescending { it.ts }.take(MAX)

    fun add(c: Context, from: Routing.Place, to: Routing.Place) {
        try {
            val now = System.currentTimeMillis()
            val e0 = Entry(from.name, from.detail, from.point.longitude(), from.point.latitude(),
                to.name, to.detail, to.point.longitude(), to.point.latitude(), now, 1, false)
            val all = list(c)
            val old = all.firstOrNull { it.key() == e0.key() }
            val e = Entry(e0.fromName, e0.fromDetail, e0.fromLon, e0.fromLat, e0.toName, e0.toDetail, e0.toLon, e0.toLat,
                now, (old?.runs ?: 0) + 1, old?.pinned ?: false)
            write(c, order(all.filter { it.key() != e0.key() } + e))
        } catch (e: Throwable) {
            NovaLog.warn("SIM", "Could not save simulation history: ${e.message}")
        }
    }

    fun togglePin(c: Context, e: Entry) =
        write(c, order(list(c).map { if (it.key() == e.key()) Entry(it.fromName, it.fromDetail, it.fromLon, it.fromLat, it.toName, it.toDetail, it.toLon, it.toLat, it.ts, it.runs, !it.pinned) else it }))

    fun remove(c: Context, e: Entry) = write(c, list(c).filter { it.key() != e.key() })

    fun clear(c: Context) = Prefs.setSimHistoryJson(c, "[]")
}

/** What the roundabout view drew, one line per roundabout, for checking angles against the real road. */
object RoundLog {
    private const val MAX = 300

    class Rec(
        val ts: Long, val sim: Boolean, val from: String, val to: String, val lat: Double, val lon: Double,
        val exit: Int, val angle: Int, val source: String, val ringM: Int, val arms: Int, val numbersApprox: Boolean
    )

    private fun file(c: Context) = java.io.File(c.filesDir, "roundabouts.json")

    fun list(c: Context): List<Rec> {
        val out = ArrayList<Rec>()
        try {
            val f = file(c)
            if (!f.exists()) return out
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Rec(o.optLong("t"), o.optBoolean("s"), o.optString("f"), o.optString("e"), o.optDouble("la"), o.optDouble("lo"),
                    o.optInt("x"), o.optInt("a"), o.optString("src"), o.optInt("r"), o.optInt("n"), o.optBoolean("na")))
            }
        } catch (e: Throwable) {
            NovaLog.warn("ROUNDABOUT", "Could not read the test log: ${e.message}")
        }
        return out
    }

    fun add(c: Context, r: Rec) {
        try {
            val l = (list(c) + r).takeLast(MAX)
            val a = JSONArray()
            l.forEach {
                a.put(JSONObject().put("t", it.ts).put("s", it.sim).put("f", it.from).put("e", it.to).put("la", it.lat).put("lo", it.lon)
                    .put("x", it.exit).put("a", it.angle).put("src", it.source).put("r", it.ringM).put("n", it.arms).put("na", it.numbersApprox))
            }
            file(c).writeText(a.toString())
        } catch (e: Throwable) {
            NovaLog.warn("ROUNDABOUT", "Could not save the test log: ${e.message}")
        }
    }

    fun clear(c: Context) { try { file(c).delete() } catch (_: Throwable) {} }

    fun text(c: Context): String {
        val l = list(c)
        if (l.isEmpty()) return "No roundabouts recorded yet."
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder("Nova Navigation roundabout test log (${l.size})\n")
        sb.append("Angle: your exit, degrees from straight ahead, + right, - left. Source: where the road angles came from.\n\n")
        l.forEach {
            sb.append("${f.format(Date(it.ts))}${if (it.sim) " [sim]" else ""}  ${it.from} > ${it.to}\n")
            sb.append("  at %.5f, %.5f  exit %d  angle %+d  ring %d m  roads drawn %d  %s%s\n".format(Locale.US, it.lat, it.lon, it.exit, it.angle, it.ringM, it.arms,
                it.source, if (it.numbersApprox) "  (exit numbers approximate)" else ""))
        }
        return sb.toString()
    }
}
