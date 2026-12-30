package com.nova.navigation

import android.content.Context
import android.telephony.TelephonyManager
import com.mapbox.geojson.Point
import java.util.Locale

/**
 * Build 159: every search starts in the country where the GPS is. The country is checked before each search (GPS first,
 * then the last known position, then the SIM). Only when the person writes a country name in the search does it search there.
 */
object CountryGuard {
    /** The country (two letters, upper case) the search running on this thread is limited to; null = no limit. */
    val tl = ThreadLocal<String?>()

    private var cLat = 0.0; private var cLon = 0.0; private var cCode = ""; private var cAt = 0L
    @Volatile var lastSource = ""

    private fun km(a: Point, lat: Double, lon: Double): Double {
        val dLat = Math.toRadians(lat - a.latitude()); val dLon = Math.toRadians(lon - a.longitude())
        val x = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(lat)) * Math.sin(dLon / 2).let { it * it }
        return 12742.0 * Math.asin(Math.sqrt(x))
    }

    /** The country of the phone right now, or null when nothing tells. Runs on a search thread (may use the network once). */
    @Synchronized fun home(c: Context, near: Point?): String? {
        val gps = try { LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) } } catch (_: Throwable) { null }
            ?: try { Prefs.lastLoc(c)?.let { Point.fromLngLat(it.second, it.first) } } catch (_: Throwable) { null }
            ?: near
        val now = System.currentTimeMillis()
        if (gps != null) {
            if (cCode.isNotEmpty() && km(gps, cLat, cLon) < 25.0 && now - cAt < 7L * 86_400_000L) { lastSource = "GPS (remembered)"; return cCode }
            val code = reverse(gps)
            if (code != null) {
                cLat = gps.latitude(); cLon = gps.longitude(); cCode = code; cAt = now; lastSource = "GPS"
                NovaLog.info("SEARCH", "Country of the GPS position: $code")
                return code
            }
            if (cCode.isNotEmpty()) { lastSource = "last known country"; return cCode }
        }
        try {
            val tm = c.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val iso = (tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso?.takeIf { it.isNotBlank() })?.uppercase(Locale.US)
            if (!iso.isNullOrEmpty()) { lastSource = "SIM"; return iso }
        } catch (_: Throwable) {}
        lastSource = ""
        return null
    }

    /** Build 205: the country of a map centre: a saved country map that covers it first (no network), else the reverse lookup. */
    fun codeAt(c: Context, lat: Double, lon: Double): String? {
        try { NovaTiles.list(c).firstOrNull { it.kind == "country" && it.covers(lat, lon) }?.let { m -> CountryNames.isoOf(m.name)?.let { return it } } } catch (_: Throwable) {}
        return reverse(Point.fromLngLat(lon, lat))
    }

    private fun reverse(p: Point): String? = try {
        val r = Net.getJson("SEARCH", "https://photon.komoot.io/reverse?lat=${p.latitude()}&lon=${p.longitude()}&limit=1")
        val f = r.json?.optJSONArray("features")?.optJSONObject(0)
        f?.optJSONObject("properties")?.optString("countrycode", "")?.uppercase(Locale.US)?.takeIf { it.length == 2 }
    } catch (_: Throwable) { null }

    private fun norm(t: String): String =
        java.text.Normalizer.normalize(t.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private val names: List<Pair<String, String>> by lazy {
        val out = ArrayList<Pair<String, String>>()
        for (iso in Locale.getISOCountries()) {
            for (l in listOf(Locale.ENGLISH, Locale("ar"), Locale.FRENCH)) {
                val n = norm(Locale("", iso).getDisplayCountry(l))
                if (n.length >= 4) out.add(n to iso)
            }
        }
        val extra = listOf("uae" to "AE", "u.a.e" to "AE", "الامارات" to "AE", "ksa" to "SA", "usa" to "US", "america" to "US", "uk" to "GB",
            "england" to "GB", "britain" to "GB", "emirats" to "AE", "arabie saoudite" to "SA", "etats unis" to "US", "tunisie" to "TN", "maroc" to "MA")
        out.addAll(extra.map { norm(it.first) to it.second })
        out.sortedByDescending { it.first.length }
    }

    /** The country written in the search text (in English, Arabic or French), or null. */
    fun named(q: String): String? {
        val t = " " + norm(q).replace(Regex("[^\\p{L}\\p{N}.]+"), " ").trim() + " "
        for ((n, iso) in names) if (t.contains(" $n ")) return iso
        return null
    }

    fun label(code: String): String = try { Locale("", code).getDisplayCountry(Locale.ENGLISH) } catch (_: Throwable) { code }
}
