package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject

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

/** Last places chosen as a destination. */
object Recents {
    fun list(c: Context): List<Routing.Place> {
        val out = ArrayList<Routing.Place>()
        try {
            val a = JSONArray(Prefs.recentsJson(c))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Routing.Place(o.getString("n"), o.optString("d", ""), Point.fromLngLat(o.getDouble("x"), o.getDouble("y"))))
            }
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not read recent places: ${e.message}")
        }
        return out
    }

    fun add(c: Context, p: Routing.Place) {
        try {
            val l = list(c).filter { it.name != p.name || it.detail != p.detail }.toMutableList()
            l.add(0, p)
            val a = JSONArray()
            l.take(8).forEach { a.put(JSONObject().put("n", it.name).put("d", it.detail).put("x", it.point.longitude()).put("y", it.point.latitude())) }
            Prefs.setRecentsJson(c, a.toString())
        } catch (e: Throwable) {
            NovaLog.warn("SEARCH", "Could not save recent place: ${e.message}")
        }
    }
}
