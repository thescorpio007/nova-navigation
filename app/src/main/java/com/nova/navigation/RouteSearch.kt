package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONObject

/**
 * Build 121: "all the mosques on the way from Abu Dhabi to Fujairah". The chat AI does not know the map, so Nova plans the route
 * itself and asks the map data for the places within a few km of the route line. The AI is only used to read the spoken request.
 */
object RouteSearch {
    private val what = Regex("(mosque|masjid|prayer|petrol|gas station|fuel|hospital|clinic|pharmac|restaurant|cafe|atm|bank|charging|supermarket|toilet|parking|مسجد|مساجد|جامع|بنزين|محطة وقود|مستشفى|صيدلية|مطعم|mosqu|essence|carburant|hôpital|pharmacie)", RegexOption.IGNORE_CASE)
    private val range = Regex("(\\bfrom\\b.*\\b(to|until|till)\\b|\\bbetween\\b.*\\band\\b|\\bon the way\\b|\\balong\\b|من .* (إلى|الى|لـ)|\\bde\\b.* \\bà\\b|sur la route)", RegexOption.IGNORE_CASE)

    fun looksLike(t: String) = what.containsMatchIn(t) && range.containsMatchIn(t)

    class Hit(val name: String, val lat: Double, val lon: Double, val alongKm: Double, val offKm: Double)

    private fun catFor(c: Context, t: String): PoiMap.Cat? {
        val l = t.lowercase()
        val key = when {
            Regex("mosque|masjid|prayer|مسجد|مساجد|جامع|mosqu").containsMatchIn(l) -> "mosque"
            Regex("petrol|gas station|fuel|بنزين|محطة وقود|essence|carburant").containsMatchIn(l) -> "fuel"
            Regex("hospital|clinic|مستشفى|hôpital").containsMatchIn(l) -> "hospital"
            Regex("pharmac|صيدلية").containsMatchIn(l) -> "pharmacy"
            Regex("restaurant|cafe|مطعم").containsMatchIn(l) -> "food"
            Regex("atm|bank").containsMatchIn(l) -> "atm"
            Regex("charging").containsMatchIn(l) -> "ev"
            Regex("supermarket").containsMatchIn(l) -> "market"
            Regex("toilet").containsMatchIn(l) -> "toilets"
            Regex("parking").containsMatchIn(l) -> "parking"
            else -> null
        } ?: return null
        return PoiMap.cats.firstOrNull { it.key == key }
    }

    /** Blocking. Returns the answer text or an error text. */
    fun run(c: Context, text: String): Ai.Outcome {
        val cat = catFor(c, text) ?: return Ai.Outcome(null, "I could not tell which kind of place you want.")
        // 1. read the two ends
        var from = ""; var to = ""
        val q = "Read this spoken request and reply with JSON only, no other words: {\"from\":\"...\",\"to\":\"...\"}. \"from\" is the place where the route starts " +
            "(empty when the request does not say, meaning the current position) and \"to\" is where it ends. Use the place names as spoken. Request: \"$text\""
        val o = Ai.ask(c, q, Prefs.aiProvider(c), "Reply with JSON only. This overrides the length rules.")
        val ans = o.answer ?: return Ai.Outcome(null, o.error ?: "The assistant could not read the request.", o.allFailed)
        try {
            val j = JSONObject(ans.substring(ans.indexOf('{'), ans.lastIndexOf('}') + 1))
            from = j.optString("from").trim(); to = j.optString("to").trim()
        } catch (e: Throwable) { return Ai.Outcome(null, "I could not read the two places in your request.") }
        if (to.isEmpty()) return Ai.Outcome(null, "I could not find where the route ends.")
        val lang = Prefs.voiceLang(c)
        val here = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }
        // 2. find both places
        fun find(name: String, near: Point?): Routing.Place? = Providers.search(c, name, near, lang).first?.firstOrNull()
        val a: Point = if (from.isEmpty() || from.lowercase() in listOf("here", "my location", "current position")) here
            ?: return Ai.Outcome(null, "No position yet. Say where the route starts.")
        else (find(from, here)?.point ?: return Ai.Outcome(null, "No place found for \"$from\"."))
        val b = find(to, a)?.point ?: return Ai.Outcome(null, "No place found for \"$to\".")
        // 3. the route
        val r = Providers.routes(c, a, b, lang, null, emptyList()).first?.minByOrNull { it.durationS }
            ?: return Ai.Outcome(null, "Could not plan the route now. Check the internet and try again.")
        // 4. the places along it
        val samples = Overpass.samples(r.points, 7000.0, 80).toMutableList()
        if (samples.last() != r.points.last()) samples.add(r.points.last())
        val sb = StringBuilder("[out:json][timeout:60];(")
        for (qq in cat.q) sb.append("nwr").append(qq).append("(around:2500,").append(Overpass.pts(samples)).append(");")
        sb.append(");out tags center 500;")
        val els = Overpass.run("ROUTESEARCH", sb.toString()) ?: return Ai.Outcome(null, "The map data servers are busy. Try again in a moment.")
        // distance along the route of each point of the route
        val cum = DoubleArray(r.points.size)
        for (i in 1 until r.points.size) cum[i] = cum[i - 1] + NavEngine.dist(r.points[i - 1], r.points[i])
        val step = maxOf(1, r.points.size / 1500)
        val hits = ArrayList<Hit>()
        for (k in 0 until els.length()) {
            val e = els.getJSONObject(k)
            val t = e.optJSONObject("tags") ?: continue
            val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: continue
            val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: continue
            val p = Point.fromLngLat(lon, lat)
            var best = Double.MAX_VALUE; var bi = 0
            var i = 0
            while (i < r.points.size) { val d = NavEngine.dist(r.points[i], p); if (d < best) { best = d; bi = i }; i += step }
            if (best > 2500) continue
            val name = t.optString("name", t.optString("name:en", t.optString("name:ar", "")))
            hits.add(Hit(name.ifBlank { cat.title }, lat, lon, cum[bi] / 1000.0, best / 1000.0))
        }
        val sorted = hits.sortedBy { it.alongKm }
        val dedup = ArrayList<Hit>()
        for (h in sorted) if (dedup.none { Math.abs(it.alongKm - h.alongKm) < 0.15 && it.name == h.name }) dedup.add(h)
        val total = "%.0f".format(java.util.Locale.US, r.distanceM / 1000.0)
        if (dedup.isEmpty()) return Ai.Outcome("No ${cat.title.lowercase()} found within 2.5 km of the route (${total} km) in the map data.", null)
        val sbo = StringBuilder("${cat.emoji} ${cat.title} ${T.t("along the route")}: ${total} km, ${dedup.size} ${T.t("found")} (${T.t("within 2.5 km of the road")}).\n")
        dedup.take(60).forEachIndexed { i, h ->
            sbo.append("\n${i + 1}. ${h.name} — km ${"%.0f".format(java.util.Locale.US, h.alongKm)}")
            if (h.offKm > 0.4) sbo.append(", ${"%.1f".format(java.util.Locale.US, h.offKm)} km ${T.t("off the road")}")
        }
        if (dedup.size > 60) sbo.append("\n… ${dedup.size - 60} ${T.t("more")}")
        sbo.append("\n\n" + T.t("From the map data (OpenStreetMap). Some places may be missing."))
        NovaLog.info("ROUTESEARCH", "${cat.key}: ${dedup.size} places along ${total} km")
        return Ai.Outcome(sbo.toString(), null)
    }
}
