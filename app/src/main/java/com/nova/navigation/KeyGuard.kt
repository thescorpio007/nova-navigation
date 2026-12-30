package com.nova.navigation

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Build 121: key health for every key of every provider (Mapbox, TomTom, Google, AI).
 *  - Only keys that passed a test are rotated; keys never tested come after them; keys that failed are left out.
 *  - Every minute one key that is not valid (or is resting) is tested again, silently. When it passes it joins the rotation again.
 *  - A small label says when a key is blocked and which key replaces it.
 *  - The room owner's keys reach the other room phones over the encrypted room link; the receiver tests them and keeps only valid ones.
 */
object KeyGuard {
    private val main = Handler(Looper.getMainLooper())
    private var sched: ScheduledExecutorService? = null
    @Volatile private var turn = 0
    @Volatile private var lastShareHash = ""

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("key_guard", Context.MODE_PRIVATE)

    fun id(key: String): String = MessageDigest.getInstance("SHA-256").digest(key.trim().toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

    /** true = passed its test, false = failed (or blocked), null = never tested. */
    fun valid(c: Context, key: String): Boolean? {
        val s = sp(c).getString("v_" + id(key), null) ?: return null
        return try { JSONObject(s).getBoolean("ok") } catch (_: Throwable) { null }
    }

    fun note(c: Context, key: String): String = try { JSONObject(sp(c).getString("v_" + id(key), "{}")!!).optString("m", "") } catch (_: Throwable) { "" }

    fun setValid(c: Context, key: String, ok: Boolean, msg: String = "") {
        sp(c).edit().putString("v_" + id(key), JSONObject().put("ok", ok).put("t", System.currentTimeMillis()).put("m", msg.take(160)).toString()).apply()
    }

    /** Renewal date remark of one key (free text such as 2027-01-05). */
    fun renew(c: Context, key: String): String = sp(c).getString("r_" + id(key), "") ?: ""
    fun setRenew(c: Context, key: String, v: String) = sp(c).edit().putString("r_" + id(key), v.trim()).apply()

    /** Orders keys for use: tested valid first, never tested next, failed ones left out. */
    fun <T> order(c: Context, items: List<T>, keyOf: (T) -> String): List<T> {
        val ok = items.filter { valid(c, keyOf(it)) == true }
        val unk = items.filter { valid(c, keyOf(it)) == null }
        return ok + unk
    }

    /** The small label: shown for a few seconds on whatever screen is open, and written to the log. */
    fun label(c: Context, text: String) {
        NovaLog.warn("KEYS", text)
        main.post { try { T.toast(c, text, android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
    }

    fun blocked(c: Context, provTitle: String, failedName: String, nextName: String?, why: String) {
        label(c, if (nextName != null) "$provTitle $failedName blocked ($why). Changing to $nextName." else "$provTitle $failedName blocked ($why). No other valid key is ready.")
    }

    // ---------------------------------------------------------------- silent re-test, one key a minute

    class Item(val kind: String, val prov: String, val title: String, val name: String, val key: String, val resting: Boolean)

    private fun all(c: Context): List<Item> {
        val now = System.currentTimeMillis()
        val l = ArrayList<Item>()
        for (p in listOf(Prefs.MAPBOX, Prefs.TOMTOM, Prefs.GOOGLE)) {
            val t = when (p) { Prefs.MAPBOX -> "Mapbox"; Prefs.TOMTOM -> "TomTom"; else -> "Google" }
            Keys.list(c, p).forEach { l.add(Item("map", p, t, it.name, it.key, it.coolUntil > now)) }
        }
        for ((p, nm) in Ai.providers) Prefs.aiKeys(c, p).forEach { l.add(Item("ai", p, nm, it.name, it.key, it.refused || it.coolUntil > now)) }
        return l
    }

    private fun testOne(c: Context, it: Item): Boolean {
        return when (it.kind) {
            "map" -> when (it.prov) {
                Prefs.MAPBOX -> KeyTest.mapbox(it.key).startsWith("✓")
                Prefs.TOMTOM -> KeyTest.tomtom(it.key).startsWith("✓")
                else -> KeyTest.google(it.key).startsWith("✓")
            }
            else -> { val r = Ai.testKey(c, it.prov, it.key); r.ok && !r.message.contains("limit is reached") }
        }
    }

    /** Build 162: a key that failed is tested again after 10 minutes only (not every minute); nothing is tested while a file moves. */
    // build 202: saved, so a restart of Nova does not start testing a refused key again
    private fun bsp(c: Context) = c.applicationContext.getSharedPreferences("key_backoff", Context.MODE_PRIVATE)

    fun tick(c: Context) {
        try {
            if (FileTransfer.busy.isNotEmpty() || Feature.paused(c, "Key tests")) return
            val now0 = System.currentTimeMillis()
            val cand = all(c).filter { (valid(c, it.key) != true || it.resting) && bsp(c).getLong("n_" + id(it.key), 0L) <= now0 }
            if (cand.isEmpty()) return
            val it = cand[Math.floorMod(turn++, cand.size)]
            val was = valid(c, it.key)
            val ok = testOne(c, it)
            // build 201: a key that keeps failing is tested less and less (10 min, 20, 40 ... up to 24 h): a refused key (401) is not tested every minute
            val n = if (ok) 0 else bsp(c).getInt("c_" + id(it.key), 0) + 1
            bsp(c).edit().putInt("c_" + id(it.key), n).putLong("n_" + id(it.key), System.currentTimeMillis() + (if (ok) 0L else minOf(24L * 3_600_000L, 10L * 60_000L * (1L shl minOf(n - 1, 8))))).apply()
            setValid(c, it.key, ok, if (ok) "ok" else "failed")
            if (ok) {
                if (it.kind == "map") Keys.clearRest(c, it.prov, it.key) else Ai.clearMarks(c, it.prov, it.key)
                if (was == false || it.resting) label(c, "${it.title} ${it.name} is valid again and back in the rotation.")
            }
            shareIfChanged(c)
            CarLink.tokenIfChanged(c)
            Feature.ok(c, "Key tests")
        } catch (e: Throwable) { NovaLog.warn("KEYS", "Silent key test failed: ${e.message}"); Feature.fail(c, "Key tests", e.javaClass.simpleName) }
    }

    fun start(c: Context) {
        if (sched != null) return
        val app = c.applicationContext
        sched = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay(Runnable { tick(app) }, 20, 60, TimeUnit.SECONDS)
        }
    }

    // ---------------------------------------------------------------- keys of the room owner

    private fun mine(c: Context): List<Item> = all(c).filter { !isShared(c, it.key) }

    private fun payload(c: Context): JSONObject {
        val o = JSONObject()
        val arr = JSONArray()
        for (it in mine(c)) arr.put(JSONObject().put("kd", it.kind).put("p", it.prov).put("n", it.name).put("k", it.key))
        return o.put("keys", arr)
    }

    /** Owner: sends the keys to every room phone when they changed (and when a phone connects). */
    fun shareIfChanged(c: Context) {
        if (!Room.isOwner(c)) return
        val h = id(payload(c).toString())
        if (h == lastShareHash) return
        lastShareHash = h
        CarLink.sendKeysToRoom(c)
    }

    fun keysLine(c: Context): JSONObject? {
        val r = Room.get(c) ?: return null
        if (!r.mine) return null
        return payload(c).put("rm", "keys").put("id", r.id)
    }

    private fun sharedSet(c: Context): MutableSet<String> {
        val s = sp(c).getString("shared", "[]") ?: "[]"
        val out = mutableSetOf<String>()
        try { val a = JSONArray(s); for (i in 0 until a.length()) out.add(a.getString(i)) } catch (_: Throwable) {}
        return out
    }
    private fun saveShared(c: Context, s: Set<String>) = sp(c).edit().putString("shared", JSONArray(s.toList()).toString()).apply()
    fun isShared(c: Context, key: String) = id(key) in sharedSet(c)

    /** Member: takes the owner's keys. They are added after the phone's own keys; the silent test decides which ones are used. */
    @Synchronized fun applyShared(c: Context, j: JSONObject) {
        val a = j.optJSONArray("keys") ?: return
        val old = sharedSet(c)
        val fresh = mutableSetOf<String>()
        var added = 0
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val kind = o.optString("kd"); val prov = o.optString("p"); val key = o.optString("k"); val name = "Owner: " + o.optString("n")
            if (key.isBlank()) continue
            fresh.add(id(key))
            if (kind == "map") {
                if (prov !in listOf(Prefs.MAPBOX, Prefs.TOMTOM, Prefs.GOOGLE)) continue
                if (Keys.list(c, prov).none { it.key == key }) { Keys.add(c, prov, key, name); added++ }
            } else {
                if (Ai.providers.none { it.first == prov }) continue
                val l = Prefs.aiKeys(c, prov)
                if (l.none { it.key == key }) { Prefs.setAiKeys(c, prov, l + Prefs.AiKey(name, key)); added++ }
            }
        }
        // keys the owner no longer shares disappear again
        for (gone in old - fresh) removeById(c, gone)
        saveShared(c, fresh)
        if (added > 0) NovaLog.info("KEYS", "$added key(s) received from the room owner; they join the rotation once they pass a test")
    }

    private fun removeById(c: Context, kid: String) {
        for (p in listOf(Prefs.MAPBOX, Prefs.TOMTOM, Prefs.GOOGLE)) {
            val l = Keys.list(c, p)
            if (l.any { id(it.key) == kid }) Keys.save(c, p, l.filter { id(it.key) != kid })
        }
        for ((p, _) in Ai.providers) {
            val l = Prefs.aiKeys(c, p)
            if (l.any { id(it.key) == kid }) Prefs.setAiKeys(c, p, l.filter { id(it.key) != kid })
        }
        sp(c).edit().remove("v_$kid").apply()
    }

    /** Leaving or being removed from the room: the keys received from the owner are deleted from this phone. */
    fun wipeShared(c: Context) {
        val s = sharedSet(c)
        if (s.isEmpty()) return
        for (k in s) removeById(c, k)
        saveShared(c, emptySet())
        NovaLog.info("KEYS", "Keys received from the room owner were removed from this phone")
    }
}
