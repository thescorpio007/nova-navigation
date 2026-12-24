package com.nova.navigation

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** Build 89: reads a place from a shared map link, a geo: link, coordinates or plain address text. */
object LinkReader {
    class Found(val lat: Double?, val lon: Double?, val name: String?, val query: String?) {
        val hasPoint: Boolean get() = lat != null && lon != null
    }

    private val http = OkHttpClient.Builder().addInterceptor(NetShare.interceptor)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true).build()

    private val coordRx = Regex("(-?\\d{1,3}\\.\\d+)\\s*[,; ]\\s*(-?\\d{1,3}\\.\\d+)")

    fun urlIn(text: String): String? = Regex("https?://[^\\s<>\"]+").find(text)?.value?.trimEnd(')', '.', ',', ';')

    /** True for text that is a map link, a geo: link or a pair of coordinates (typed or pasted in the search box). */
    fun looksLikeLink(t: String): Boolean {
        val s = t.trim()
        if (s.startsWith("geo:", true)) return true
        val u = urlIn(s) ?: return coordRx.matches(s)
        val l = u.lowercase()
        return MAP_HOSTS.any { l.contains(it) }
    }

    private val MAP_HOSTS = listOf("google.com/maps", "maps.google.", "maps.app.goo.gl", "goo.gl/maps", "waze.com", "openstreetmap.org",
        "maps.apple.com", "here.com", "wego.here", "bing.com/maps", "mapcode", "g.co/kgs", "share.here.com", "maps.apple")

    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Throwable) { s }

    private fun valid(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)

    private fun pair(s: String): Pair<Double, Double>? {
        val m = coordRx.find(s) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val b = m.groupValues[2].toDoubleOrNull() ?: return null
        return if (valid(a, b)) a to b else null
    }

    /** Looks inside one address (no network). */
    fun parseUrl(u0: String, nameHint: String?): Found {
        var u = u0
        // consent pages carry the real link in "continue"
        Regex("[?&]continue=([^&]+)").find(u)?.let { if (u.contains("consent.")) u = dec(it.groupValues[1]) }
        val d = dec(u)
        if (d.startsWith("geo:", true)) {
            val body = d.substring(4)
            val q = Regex("[?&]q=([^&]+)").find(body)?.groupValues?.get(1)
            val head = body.substringBefore('?')
            val hp = pair(head.replace(",", ", "))
            val label = q?.let { Regex("\\(([^)]+)\\)").find(it)?.groupValues?.get(1) }
            if (hp != null) return Found(hp.first, hp.second, label ?: nameHint, null)
            val qp = q?.let { pair(it) }
            if (qp != null) return Found(qp.first, qp.second, label ?: nameHint, null)
            if (!q.isNullOrBlank()) return Found(null, null, null, q.replace('+', ' '))
            return Found(null, null, null, null)
        }
        val name = Regex("/maps/place/([^/@?]+)").find(d)?.groupValues?.get(1)?.replace('+', ' ')?.trim() ?: nameHint
        Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)").find(d)?.let {
            val a = it.groupValues[1].toDouble(); val b = it.groupValues[2].toDouble()
            if (valid(a, b)) return Found(a, b, name, null)
        }
        Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(d)?.let {
            val a = it.groupValues[1].toDouble(); val b = it.groupValues[2].toDouble()
            if (valid(a, b)) return Found(a, b, name, null)
        }
        Regex("[#&?]map=\\d+/(-?\\d+\\.\\d+)/(-?\\d+\\.\\d+)").find(d)?.let {
            val a = it.groupValues[1].toDouble(); val b = it.groupValues[2].toDouble()
            if (valid(a, b)) return Found(a, b, name, null)
        }
        val ml = Regex("[?&]mlat=(-?\\d+\\.\\d+)").find(d)?.groupValues?.get(1)?.toDoubleOrNull()
        val mo = Regex("[?&]mlon=(-?\\d+\\.\\d+)").find(d)?.groupValues?.get(1)?.toDoubleOrNull()
        if (ml != null && mo != null && valid(ml, mo)) return Found(ml, mo, name, null)
        for (key in listOf("ll", "q", "daddr", "destination", "query", "center", "sll", "coord", "api=1&destination")) {
            val v = Regex("[?&]$key=([^&#]+)").find(d)?.groupValues?.get(1) ?: continue
            val p = pair(v)
            if (p != null) return Found(p.first, p.second, name, null)
        }
        for (key in listOf("q", "query", "destination", "daddr")) {
            val v = Regex("[?&]$key=([^&#]+)").find(d)?.groupValues?.get(1) ?: continue
            val t = v.replace('+', ' ').trim()
            if (t.isNotEmpty()) return Found(null, null, null, t)
        }
        if (name != null && name.isNotBlank()) return Found(null, null, null, name)
        return Found(null, null, null, null)
    }

    /** Whole shared text: link (short ones are followed over the network), coordinates, or an address. Call off the main thread. */
    fun read(text0: String): Found {
        val text = text0.trim()
        if (text.isEmpty()) return Found(null, null, null, null)
        val url = if (text.startsWith("geo:", true)) text else urlIn(text)
        val before = if (url != null) text.substringBefore(url).lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } else null
        if (url == null) {
            val p = pair(text)
            if (p != null) return Found(p.first, p.second, null, null)
            return Found(null, null, null, text.lines().joinToString(" ") { it.trim() }.take(200))
        }
        val first = parseUrl(url, before)
        if (first.hasPoint) return first
        val l = url.lowercase()
        val short = l.contains("goo.gl") || l.contains("g.co") || l.contains("waze.com/ul") || l.contains("here.com") || l.contains("apple.com") || first.query == null
        if (short && url.startsWith("http", true)) {
            try {
                val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36").build()
                http.newCall(req).execute().use { r ->
                    val fin = parseUrl(r.request.url.toString(), before)
                    if (fin.hasPoint) { NovaLog.info("LINK", "Short link followed: place found"); return fin }
                    val body = try { r.body?.source()?.let { s -> s.request(300_000); s.buffer.clone().readUtf8().take(300_000) } } catch (_: Throwable) { null }
                    if (body != null) {
                        Regex("center=(-?\\d+\\.\\d+)%2C(-?\\d+\\.\\d+)").find(body)?.let {
                            val a = it.groupValues[1].toDouble(); val b = it.groupValues[2].toDouble()
                            if (valid(a, b)) return Found(a, b, fin.name ?: before, null)
                        }
                        Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(body)?.let {
                            val a = it.groupValues[1].toDouble(); val b = it.groupValues[2].toDouble()
                            if (valid(a, b)) return Found(a, b, fin.name ?: before, null)
                        }
                    }
                    if (fin.query != null) return fin
                }
            } catch (e: Throwable) {
                NovaLog.warn("LINK", "Could not follow the link: ${e.javaClass.simpleName} ${e.message}")
            }
        }
        if (first.query != null) return first
        if (!before.isNullOrBlank()) return Found(null, null, null, before)
        return first
    }
}
