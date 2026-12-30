package com.nova.navigation

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Build 102: any number of keys for each map provider (Mapbox, TomTom, Google), kept encrypted, used in order.
 * When a key has no credits, hits its limit or is refused, Nova rests it until the next day and uses the next key.
 */
object Keys {
    const val REST_MS = 24L * 3600 * 1000
    private val legacy = mapOf(Prefs.MAPBOX to "mapbox_token", Prefs.TOMTOM to "tomtom_key", Prefs.GOOGLE to "google_key")
    private val main = Handler(Looper.getMainLooper())

    private fun parse(raw: String?): List<Prefs.AiKey> {
        if (raw == null) return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Prefs.AiKey(o.optString("n"), o.optString("k"), o.optLong("c", 0L), false)
            }.filter { it.key.isNotBlank() }
        } catch (_: Throwable) { emptyList() }
    }

    /** The saved list. A key found in the old single-key place (older build, or restored from an old backup) joins the front. */
    // build 202: the key page asked for the list many times per drawing and every ask decrypted all keys (slow on Nox): the answer is kept for 3 s and replaced at once by save()
    private val memo = HashMap<String, Pair<Long, List<Prefs.AiKey>>>()

    @Synchronized fun list(c: Context, prov: String): List<Prefs.AiKey> {
        memo[prov]?.let { if (System.currentTimeMillis() - it.first < 3000L) return it.second }
        val r = listRaw(c, prov)
        memo[prov] = System.currentTimeMillis() to r
        return r
    }

    private fun listRaw(c: Context, prov: String): List<Prefs.AiKey> {
        var l = parse(Prefs.pkeysGet(c, prov))
        val lg = (legacy[prov]?.let { Prefs.rawSecret(c, it) } ?: "").trim()
        if (lg.isNotEmpty() && l.none { it.key == lg }) {
            l = listOf(Prefs.AiKey("Key 1", lg)) + l
            save(c, prov, l)
        }
        return l
    }

    @Synchronized fun save(c: Context, prov: String, l: List<Prefs.AiKey>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("n", it.name).put("k", it.key).put("c", it.coolUntil)) }
        Prefs.pkeysPut(c, prov, a.toString())
        memo[prov] = System.currentTimeMillis() to l
        // the old single place always holds key 1, so older code and backups keep working
        legacy[prov]?.let { Prefs.putSecret(c, it, l.firstOrNull()?.key ?: "") }
    }

    /** Keys that are not resting, in order. */
    fun usable(c: Context, prov: String): List<String> {
        val now = System.currentTimeMillis()
        return KeyGuard.order(c, list(c, prov).filter { it.coolUntil <= now }) { it.key }.map { it.key }
    }

    /** A key passed its silent test again: it stops resting. */
    fun clearRest(c: Context, prov: String, key: String) {
        val l = list(c, prov)
        if (l.any { it.key == key && it.coolUntil != 0L }) save(c, prov, l.map { if (it.key == key) Prefs.AiKey(it.name, it.key, 0L, false) else it })
    }

    /** The key in use now: the first one that is not resting, else key 1 (tried anyway), else empty. */
    fun active(c: Context, prov: String): String = usable(c, prov).firstOrNull() ?: list(c, prov).firstOrNull()?.key ?: ""

    fun has(c: Context, prov: String): Boolean = list(c, prov).isNotEmpty()

    fun add(c: Context, prov: String, key: String, name: String? = null) {
        val k = key.trim()
        if (k.isEmpty()) return
        val l = list(c, prov)
        if (l.any { it.key == k }) return
        var n = l.size + 1
        while (l.any { it.name == "Key $n" }) n++
        save(c, prov, l + Prefs.AiKey(name ?: "Key $n", k))
    }

    private fun title(prov: String) = when (prov) { Prefs.MAPBOX -> "Mapbox"; Prefs.TOMTOM -> "TomTom"; else -> "Google" }

    /** The message of a failed call means "this key cannot serve now" (no credits, limit, refused). */
    fun isKeyFailure(msg: String?): Boolean {
        if (msg == null) return false
        return msg.contains("refused", true) || msg.contains("limit reached", true) || msg.contains("HTTP 429") ||
            msg.contains("HTTP 403") || msg.contains("HTTP 401") || msg.contains("no credits", true) || msg.contains("InsufficientFunds", true) ||
            msg.contains("status code 429") || msg.contains("status code 403") || msg.contains("status code 401")
    }

    /** Build 163: one key in the real rotation order. pos 1.. = in the rotation, 0 = left out. state: "In use", "Next", "Ready", "Resting" or "Out". */
    class Seq(val key: Prefs.AiKey, val pos: Int, val state: String)

    /** The keys of [prov] in the order Nova really uses them: tested-good first, untested next, then the ones left out (resting or failed). */
    fun sequence(c: Context, prov: String): List<Seq> {
        val all = list(c, prov)
        val use = usable(c, prov)
        val now = System.currentTimeMillis()
        val out = ArrayList<Seq>()
        use.forEachIndexed { i, k ->
            val ak = all.firstOrNull { it.key == k }
            if (ak != null) out.add(Seq(ak, i + 1, if (i == 0) "In use" else if (i == 1) "Next" else "Ready"))
        }
        val rest = all.filter { a -> use.none { it == a.key } }
        if (use.isEmpty() && rest.isNotEmpty()) {
            // every key rests or failed: Nova tries key 1 anyway
            out.add(Seq(rest[0], 1, "In use"))
            rest.drop(1).forEach { out.add(Seq(it, 0, if (it.coolUntil > now) "Resting" else "Out")) }
        } else {
            rest.forEach { out.add(Seq(it, 0, if (it.coolUntil > now) "Resting" else "Out")) }
        }
        return out
    }

    /** Rests [key] until the next day, logs it and tells the person which key is used now. */
    fun markFailed(c: Context, prov: String, key: String, why: String) {
        if (key.isEmpty()) return
        val l = list(c, prov)
        val idx = l.indexOfFirst { it.key == key }
        if (idx < 0) return
        val now = System.currentTimeMillis()
        if (l[idx].coolUntil > now) return           // already resting
        val rested = l.map { if (it.key == key) Prefs.AiKey(it.name, it.key, now + REST_MS, false) else it }
        save(c, prov, rested)
        KeyGuard.setValid(c, key, false, why)
        val next = KeyGuard.order(c, rested.filter { it.coolUntil <= now }) { it.key }.firstOrNull()
        NovaLog.warn("KEYS", "${title(prov)} ${l[idx].name} rests until tomorrow ($why)" + (if (next != null) "; using ${next.name}" else "; no other key is ready"))
        KeyGuard.blocked(c, title(prov), l[idx].name, next?.name, why)
    }

    /**
     * Runs [call] with the keys of [prov] in order. A key whose answer says "no credits / limit / refused" rests and the next key is tried.
     * With no key at all the call runs once with an empty key (as before).
     */
    fun <T> withKeys(c: Context, prov: String, call: (String) -> Pair<T?, Routing.Failure?>): Pair<T?, Routing.Failure?> {
        var keys = usable(c, prov)
        if (keys.isEmpty()) keys = list(c, prov).map { it.key }.take(1)      // all resting: try key 1 anyway
        if (keys.isEmpty()) return call("")
        var last: Pair<T?, Routing.Failure?> = null to Routing.Failure("No key.")
        for (k in keys) {
            val r = call(k)
            last = r
            val f = r.second
            if (r.first == null && f != null && isKeyFailure(f.message)) { markFailed(c, prov, k, f.message.take(60)); continue }
            return r
        }
        return last
    }
}
