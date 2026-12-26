package com.nova.navigation

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.cos

/**
 * Finds a place, city or country for a Nova offline map and gives its box (west, south, east, north).
 * Google Places first (when a Google key works), then OpenStreetMap (Nominatim). Only the box is used, once, to choose the area:
 * nothing from Google is saved with the map.
 */
object NovaMapSearch {
    class Hit(val name: String, val detail: String, val w: Double, val s: Double, val e: Double, val n: Double)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    /** A box at least 10 km wide each way, so a single building still gives a useful map. */
    private fun fit(name: String, detail: String, w: Double, s: Double, e: Double, n: Double): Hit {
        val lat = (s + n) / 2; val lon = (w + e) / 2
        val minLat = 5.0 / 111.0
        val minLon = 5.0 / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val hLat = maxOf((n - s) / 2, minLat); val hLon = maxOf((e - w) / 2, minLon)
        return Hit(name, detail, lon - hLon, lat - hLat, lon + hLon, lat + hLat)
    }

    fun find(c: Context, q: String, cb: (List<Hit>, String?) -> Unit) {
        val lang = try { T.resolve(c) } catch (_: Throwable) { "en" }
        val key = Prefs.googleKey(c)
        thread(name = "NovaMapSearch") {
            var out: List<Hit> = emptyList()
            if (key.isNotBlank()) out = google(key, q, lang)
            if (out.isEmpty()) out = nominatim(q, lang)
            if (out.isEmpty()) cb(emptyList(), "Nothing found. Check the name and the internet connection.") else cb(out, null)
        }
    }

    private fun google(key: String, q: String, lang: String): List<Hit> {
        return try {
            val body = JSONObject().put("textQuery", q).put("languageCode", lang).put("pageSize", 6)
            val r = Net.postJson("SEARCH", "https://places.googleapis.com/v1/places:searchText",
                mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to "places.displayName,places.formattedAddress,places.location,places.viewport"), body.toString())
            if (r.json == null || r.code !in 200..299) return emptyList()
            val out = ArrayList<Hit>()
            val a = r.json.optJSONArray("places") ?: return emptyList()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val name = o.optJSONObject("displayName")?.optString("text", "") ?: ""
                if (name.isEmpty()) continue
                val vp = o.optJSONObject("viewport")
                val loc = o.optJSONObject("location")
                val detail = o.optString("formattedAddress", "")
                if (vp != null) {
                    val lo = vp.getJSONObject("low"); val hi = vp.getJSONObject("high")
                    out.add(fit(name, detail, lo.getDouble("longitude"), lo.getDouble("latitude"), hi.getDouble("longitude"), hi.getDouble("latitude")))
                } else if (loc != null) {
                    val la = loc.getDouble("latitude"); val lo = loc.getDouble("longitude")
                    out.add(fit(name, detail, lo, la, lo, la))
                }
            }
            out
        } catch (ex: Throwable) {
            NovaLog.warn("NOVAMAP", "Google place search failed: ${ex.message}")
            emptyList()
        }
    }

    private fun nominatim(q: String, lang: String): List<Hit> {
        return try {
            val url = "https://nominatim.openstreetmap.org/search?q=${Net.enc(q)}&format=jsonv2&limit=6&accept-language=$lang"
            val req = Request.Builder().url(url).header("User-Agent", "NovaNavigation/1.0 (offline maps)").build()
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return emptyList()
                val arr = JSONArray(r.body?.string() ?: "[]")
                val out = ArrayList<Hit>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val bb = o.optJSONArray("boundingbox") ?: continue
                    val name = (o.optString("name").ifBlank { o.optString("display_name").substringBefore(",") }).trim()
                    if (name.isEmpty()) continue
                    out.add(fit(name, o.optString("display_name"), bb.getString(2).toDouble(), bb.getString(0).toDouble(), bb.getString(3).toDouble(), bb.getString(1).toDouble()))
                }
                out
            }
        } catch (ex: Throwable) {
            NovaLog.warn("NOVAMAP", "OpenStreetMap place search failed: ${ex.message}")
            emptyList()
        }
    }
}
