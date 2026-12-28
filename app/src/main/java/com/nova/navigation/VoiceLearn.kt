package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Build 159: what Nova learns from your searches and your voice: the words you said and the place you then chose.
 * Kept only on this phone, shown in Settings 5.15 where each line can be deleted. It ranks your place first the next time
 * and its place names help the voice recognition to write them correctly. It never learns your voice itself.
 */
object VoiceLearn {
    class E(val phrase: String, val name: String, val detail: String, val lat: Double, val lon: Double, var n: Int, var last: Long)

    private fun file(c: Context) = File(c.filesDir, "voice_learn.json")

    @Synchronized fun list(c: Context): List<E> = try {
        val f = file(c)
        if (!f.exists()) emptyList() else {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { val o = a.getJSONObject(it); E(o.getString("p"), o.getString("n"), o.optString("d"), o.getDouble("y"), o.getDouble("x"), o.optInt("c", 1), o.optLong("t")) }
        }
    } catch (_: Throwable) { emptyList() }

    private fun save(c: Context, l: List<E>) {
        try {
            val a = JSONArray()
            for (e in l) a.put(JSONObject().put("p", e.phrase).put("n", e.name).put("d", e.detail).put("y", e.lat).put("x", e.lon).put("c", e.n).put("t", e.last))
            file(c).writeText(a.toString())
        } catch (e: Throwable) { NovaLog.warn("VOICE", "Learned places not saved: ${e.message}") }
    }

    private fun km(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = Math.toRadians(bLat - aLat); val dLon = Math.toRadians(bLon - aLon)
        val x = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(aLat)) * Math.cos(Math.toRadians(bLat)) * Math.sin(dLon / 2).let { it * it }
        return 12742.0 * Math.asin(Math.sqrt(x))
    }

    /** The person chose [p] after searching [phrase]. */
    @Synchronized fun learn(c: Context, phrase: String, p: Routing.Place) {
        val k = Providers.key(phrase)
        if (k.length < 3 || LinkReader.looksLikeLink(phrase)) return
        val l = list(c).toMutableList()
        val e = l.firstOrNull { it.phrase == k && km(it.lat, it.lon, p.point.latitude(), p.point.longitude()) < 0.15 }
        if (e != null) { e.n++; e.last = System.currentTimeMillis() }
        else l.add(E(k, p.name, p.detail.substringAfter(" · ", p.detail), p.point.latitude(), p.point.longitude(), 1, System.currentTimeMillis()))
        save(c, l.sortedByDescending { it.last }.take(300))
        NovaLog.info("VOICE", "Learned: a search phrase now leads to ${p.name}")
    }

    fun forPhrase(c: Context, key: String): List<E> = list(c).filter { it.phrase == key }.sortedWith(compareByDescending<E> { it.n }.thenByDescending { it.last })

    @Synchronized fun remove(c: Context, e: E) { save(c, list(c).filter { !(it.phrase == e.phrase && it.lat == e.lat && it.lon == e.lon) }) }
    @Synchronized fun clear(c: Context) { try { file(c).delete() } catch (_: Throwable) {} }

    /** Place names for the voice recognition hint. */
    fun vocabulary(c: Context): List<String> {
        val out = LinkedHashSet<String>()
        list(c).sortedByDescending { it.n }.take(15).forEach { out.add(it.name) }
        try { Saved.list(c).take(15).forEach { out.add(it.place().name) } } catch (_: Throwable) {}
        out.addAll(listOf("Abu Dhabi", "Dubai", "Sharjah", "Fujairah", "Ajman", "Ras Al Khaimah", "Al Ain", "Yas Island", "أبوظبي", "دبي", "الشارقة", "الفجيرة", "عجمان", "رأس الخيمة", "العين"))
        return out.filter { it.isNotBlank() }.take(40)
    }
}
