package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Build 90: every search typed and every place chosen, newest first, last 100, with the date and exact time. */
object SearchHistory {
    const val MAX = 100

    class Entry(val kind: String, val text: String, val detail: String, val lat: Double, val lon: Double, val ts: Long) {
        val isPlace: Boolean get() = kind == "p"
        fun place() = Routing.Place(text, detail, Point.fromLngLat(lon, lat))
    }

    fun list(c: Context): List<Entry> {
        val out = ArrayList<Entry>()
        try {
            val a = JSONArray(Prefs.searchHistoryJson(c))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Entry(o.optString("k", "s"), o.getString("n"), o.optString("d", ""), o.optDouble("y", 0.0), o.optDouble("x", 0.0), o.optLong("t", 0L)))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not read the search history: ${e.message}")
        }
        return out
    }

    private fun save(c: Context, l: List<Entry>) {
        try {
            val a = JSONArray()
            l.take(MAX).forEach { a.put(JSONObject().put("k", it.kind).put("n", it.text).put("d", it.detail).put("y", it.lat).put("x", it.lon).put("t", it.ts)) }
            Prefs.setSearchHistoryJson(c, a.toString())
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not save the search history: ${e.message}")
        }
    }

    /** A typed search. Letters typed one after another inside 30 s are one search (the longest text is kept). */
    fun noteSearch(c: Context, q0: String) {
        val q = q0.trim()
        if (q.length < 3) return
        val l = list(c).toMutableList()
        val now = System.currentTimeMillis()
        val f = l.firstOrNull()
        if (f != null && !f.isPlace && now - f.ts < 30_000 && (q.startsWith(f.text, true) || f.text.startsWith(q, true))) {
            l[0] = Entry("s", if (q.length >= f.text.length) q else f.text, "", 0.0, 0.0, now)
        } else {
            l.add(0, Entry("s", q, "", 0.0, 0.0, now))
        }
        save(c, l)
    }

    fun notePlace(c: Context, p: Routing.Place) {
        val l = list(c).toMutableList()
        l.add(0, Entry("p", p.name, p.detail, p.point.latitude(), p.point.longitude(), System.currentTimeMillis()))
        save(c, l)
    }

    fun remove(c: Context, e: Entry) {
        save(c, list(c).filter { !(it.ts == e.ts && it.kind == e.kind && it.text == e.text) })
    }

    fun clear(c: Context) = Prefs.setSearchHistoryJson(c, "[]")

    fun stamp(ts: Long): String = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.US).format(Date(ts))
}
