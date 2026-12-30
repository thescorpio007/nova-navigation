package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONObject

/**
 * Build 121: "all the mosques on the way from Abu Dhabi to Fujairah". The chat AI does not know the map, so Nova plans the route
 * itself and asks the map data for the places within a few km of the route line. The AI is only used to read the spoken request.
 */
object RouteSearch {
    /** Build 210: shown in the waiting bubble of Ask AI while the map servers are retried. */
    @Volatile var onNote: ((String) -> Unit)? = null
    private val chunkCache = HashMap<String, org.json.JSONArray>()

    private fun overpass(q: String): org.json.JSONArray? {
        synchronized(chunkCache) { chunkCache[q]?.let { return it } }
        for (n in 1..3) {
            val a = Overpass.run("ROUTESEARCH", q)
            if (a != null) { synchronized(chunkCache) { if (chunkCache.size > 80) chunkCache.clear(); chunkCache[q] = a }; return a }
            if (n < 3) { onNote?.invoke(T.t("Map data busy. Retrying") + " (" + (n + 1) + " / 3)…"); try { Thread.sleep(3000L * n) } catch (_: InterruptedException) { } }
        }
        return null
    }

    private val what = Regex("(mosque|masjid|prayer|petrol|gas station|fuel|hospital|clinic|pharmac|restaurant|cafe|atm|bank|charging|supermarket|toilet|parking|car wash|garage|مسجد|مساجد|جامع|بنزين|محطة وقود|مستشفى|صيدلية|مطعم|مقهى|صراف|بنك|شحن|سوبرماركت|بقالة|حمام|دورة مياه|موقف|مواقف|مغسلة|ورشة|mosqu|essence|carburant|hôpital|pharmacie|toilettes|supermarché|distributeur|lavage)", RegexOption.IGNORE_CASE)
    private val range = Regex("(\\bfrom\\b.*\\b(to|until|till)\\b|\\bbetween\\b.*\\band\\b|\\b(on|in) (the|my) way\\b|\\balong\\b|\\bto\\b.*\\bon the road\\b|من .* (إلى|الى|لـ)|(على|في|ب)\\s*(ال)?طريق|\\bde\\b.* \\bà\\b|sur la route|sur mon chemin)", RegexOption.IGNORE_CASE)

    fun looksLike(t: String) = what.containsMatchIn(t) && range.containsMatchIn(t)

    private val listWords = Regex("(\\b(all|every|each|list|show me|give me|which|where are)\\b|كل |جميع|اعطيني|اعطني|أعطني|اعرض|\\b(tous|toutes|liste|donne-moi|montre-moi)\\b)", RegexOption.IGNORE_CASE)

    /** A request for every place of a kind along a route (a list) rather than one stop chosen for you (the trip planner). */
    fun wantsList(t: String) = looksLike(t) && listWords.containsMatchIn(t)

    private fun catFor(t: String): PoiMap.Cat? {
        val l = t.lowercase()
        val key = when {
            Regex("mosque|masjid|prayer|مسجد|مساجد|جامع|mosqu").containsMatchIn(l) -> "mosque"
            Regex("petrol|gas station|fuel|بنزين|محطة وقود|essence|carburant").containsMatchIn(l) -> "fuel"
            Regex("hospital|clinic|مستشفى|hôpital").containsMatchIn(l) -> "hospital"
            Regex("pharmac|صيدلية").containsMatchIn(l) -> "pharmacy"
            Regex("restaurant|cafe|مطعم|مقهى").containsMatchIn(l) -> "food"
            Regex("atm|bank|صراف|بنك|distributeur").containsMatchIn(l) -> "atm"
            Regex("charging|شحن").containsMatchIn(l) -> "ev"
            Regex("supermarket|سوبرماركت|بقالة|supermarché").containsMatchIn(l) -> "market"
            Regex("toilet|حمام|دورة مياه|toilettes").containsMatchIn(l) -> "toilets"
            Regex("parking|موقف|مواقف").containsMatchIn(l) -> "parking"
            Regex("car wash|مغسلة|lavage").containsMatchIn(l) -> "carwash"
            Regex("garage|ورشة").containsMatchIn(l) -> "garage"
            else -> null
        } ?: return null
        return PoiMap.cats.firstOrNull { it.key == key }
    }

    class Result(val found: AlongMap.Found?, val error: String?, val allFailed: Boolean = false)

    private fun fail(e: String, all: Boolean = false) = Result(null, e, all)

    /** Blocking. Reads the request, plans the route, and finds every place within the corridor (Settings 12.6). */
    fun find(c: Context, text: String): Result {
        // 1. read the request (the AI works in any language; the word lists above are only a quick first check)
        val keys = PoiMap.cats.joinToString("|") { it.key }
        val q = "Read this spoken request and reply with JSON only, no other words: {\"from\":\"...\",\"to\":\"...\",\"what\":\"...\"}. " +
            "\"from\" is the place where the route starts (empty when the request does not say, meaning the current position). \"to\" is where it ends. " +
            "\"what\" is the kind of place wanted, exactly one of: $keys (use mosque for mosques and prayer places, fuel for petrol stations). " +
            "Use the place names as spoken. Request: \"$text\""
        val o = Ai.askAuto(c, q, Prefs.aiProvider(c), "Reply with JSON only. This overrides the length rules.").out
        val ans = o.answer ?: return fail(o.error ?: "The assistant could not read the request.", o.allFailed)
        var from = ""; var to = ""; var whatKey = ""
        try {
            val j = JSONObject(ans.substring(ans.indexOf('{'), ans.lastIndexOf('}') + 1))
            from = j.optString("from").trim(); to = j.optString("to").trim(); whatKey = j.optString("what").trim().lowercase()
        } catch (e: Throwable) { return fail("I could not read the two places in your request.") }
        val cat = PoiMap.cats.firstOrNull { it.key == whatKey } ?: catFor(text) ?: return fail("I could not tell which kind of place you want.")
        if (to.isEmpty()) return fail("I could not find where the route ends.")
        val lang = Prefs.voiceLangSpoken(c)
        val here = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }
        // 2. find both places
        fun look(name: String, near: Point?): Routing.Place? = Providers.search(c, name, near, lang).first?.firstOrNull()
        val here0 = from.isEmpty() || from.lowercase() in listOf("here", "my location", "current position", "my position")
        var origin: Routing.Place? = null
        val a: Point
        if (here0) { a = here ?: return fail("No position yet. Say where the route starts.") }
        else { origin = look(from, here) ?: return fail("No place found for \"$from\"."); a = origin.point }
        val dest = look(to, a) ?: return fail("No place found for \"$to\".")
        // 3. the route
        val r = Providers.routes(c, a, dest.point, lang, null, emptyList()).first?.minByOrNull { it.durationS }
            ?: return fail("Could not plan the route now. Check the internet and try again.")
        // 4. every place in the corridor (build 209: one shared function, also used by the trip plan)
        val w = Prefs.routeSearchM(c)
        val cr = corridor(c, cat, r, w)
        val dedup = cr.first ?: return fail(cr.second ?: "No places found.")
        return Result(AlongMap.Found(cat, r.points, dedup, origin, dest, r.distanceM / 1000.0, Math.round(r.durationS / 60.0).toInt(), w), null)
    }

    /** Blocking. Every place of one kind within [w] m of the route, in order along it; or null and a message. */
    fun corridor(c: Context, cat: PoiMap.Cat, r: Routing.RouteInfo, w: Int): Pair<List<AlongMap.Hit>?, String?> {
        val rad = maxOf(2500, w + 1500)
        val spacing = 0.9 * 2.0 * Math.sqrt((rad.toDouble() * rad - w.toDouble() * w))
        val samples = Overpass.samples(r.points, spacing, 600).toMutableList()
        if (samples.last() != r.points.last()) samples.add(r.points.last())
        val seen = HashSet<String>()
        val all = ArrayList<org.json.JSONObject>()
        var k = 0
        var chunkNo = 0
        while (k < samples.size) {
            val part = samples.subList(k, minOf(samples.size, k + 35))
            k += 35
            chunkNo++
            val sb = StringBuilder("[out:json][timeout:60];(")
            for (qq in cat.q) sb.append("nwr").append(qq).append("(around:").append(rad).append(",").append(Overpass.pts(part)).append(");")
            sb.append(");out tags center 3000;")
            val els = overpass(sb.toString())
                ?: return null to "The map data servers (OpenStreetMap) are busy after 3 tries. Tap Retry in a moment."
            for (i in 0 until els.length()) {
                val e = els.getJSONObject(i)
                if (seen.add(e.optString("type") + e.optLong("id"))) all.add(e)
            }
        }
        // distance along the route of each point of the route
        val cum = DoubleArray(r.points.size)
        for (i in 1 until r.points.size) cum[i] = cum[i - 1] + NavEngine.dist(r.points[i - 1], r.points[i])
        val total = maxOf(1.0, cum[cum.size - 1])
        val step = maxOf(1, r.points.size / 2000)
        val hits = ArrayList<AlongMap.Hit>()
        for (e in all) {
            val t = e.optJSONObject("tags") ?: continue
            val lat = if (e.has("lat")) e.getDouble("lat") else e.optJSONObject("center")?.optDouble("lat") ?: continue
            val lon = if (e.has("lon")) e.getDouble("lon") else e.optJSONObject("center")?.optDouble("lon") ?: continue
            val p = Point.fromLngLat(lon, lat)
            var best = Double.MAX_VALUE; var bi = 0
            var i = 0
            while (i < r.points.size) { val d = NavEngine.dist(r.points[i], p); if (d < best) { best = d; bi = i }; i += step }
            if (step > 1) {
                var j = maxOf(0, bi - step)
                val end = minOf(r.points.size - 1, bi + step)
                while (j <= end) { val d = NavEngine.dist(r.points[j], p); if (d < best) { best = d; bi = j }; j++ }
            }
            if (best > w) continue
            val name = t.optString("name", t.optString("name:en", t.optString("name:ar", "")))
            val eta = Math.round(r.durationS / 60.0 * (cum[bi] / total)).toInt()
            hits.add(AlongMap.Hit(name.ifBlank { cat.title }, lat, lon, cum[bi] / 1000.0, best / 1000.0, eta, t.optString("opening_hours").trim().ifBlank { null }))
        }
        val sorted = hits.sortedBy { it.alongKm }
        val dedup = ArrayList<AlongMap.Hit>()
        for (h in sorted) if (dedup.none { Math.abs(it.alongKm - h.alongKm) < 0.15 && it.name == h.name }) dedup.add(h)
        NovaLog.info("ROUTESEARCH", "${cat.key}: ${dedup.size} places within $w m along ${"%.0f".format(java.util.Locale.US, r.distanceM / 1000.0)} km ($chunkNo map requests)")
        if (dedup.isEmpty()) return null to ("No ${cat.title.lowercase()} found within ${w / 1000.0} km of the route (${"%.0f".format(java.util.Locale.US, r.distanceM / 1000.0)} km) in the map data.")
        return dedup to null
    }
}
