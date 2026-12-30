package com.nova.navigation

import android.content.Context
import org.json.JSONObject

/**
 * Phones that ever linked with this one over the Car link (build 81): how they linked, when they were last used and three switches each:
 * Permanent (never expires), Allowed on the paired link (exception to "Secure links only"), Accept commands from this phone.
 * Kept in the app settings, never contains a secret.
 */
object LinkedPhones {
    const val EXPIRY_MS = 90L * 24 * 3600 * 1000

    class Phone(val addr: String, var name: String, var via: String, var firstAt: Long, var lastAt: Long,
                var permanent: Boolean, var paired: Boolean, var cmd: Boolean, var trusted: Boolean = false, var netOut: Boolean = false, var netIn: Boolean = false)

    /** Set just before a link made with a fresh code, so an expired phone can be linked again. */
    @Volatile var freshAddr = ""

    private fun load(c: Context): JSONObject = try { JSONObject(Prefs.linkedPhonesJson(c)) } catch (_: Throwable) { JSONObject() }

    private fun fromJson(a: String, o: JSONObject) = Phone(a, o.optString("n", a), o.optString("v", "paired"), o.optLong("f", 0L), o.optLong("l", 0L),
        o.optBoolean("p", false), o.optBoolean("pl", false), o.optBoolean("c", true), o.optBoolean("t", false), o.optBoolean("no", false), o.optBoolean("ni", false))

    fun all(c: Context): List<Phone> {
        val j = load(c)
        return j.keys().asSequence().map { fromJson(it, j.getJSONObject(it)) }.sortedByDescending { it.lastAt }.toList()
    }

    fun get(c: Context, addr: String): Phone? = load(c).optJSONObject(addr)?.let { fromJson(addr, it) }

    fun save(c: Context, p: Phone) {
        val j = load(c)
        j.put(p.addr, JSONObject().put("n", p.name).put("v", p.via).put("f", p.firstAt).put("l", p.lastAt).put("p", p.permanent).put("pl", p.paired).put("c", p.cmd).put("t", p.trusted).put("no", p.netOut).put("ni", p.netIn))
        Prefs.setLinkedPhonesJson(c, j.toString())
    }

    fun forget(c: Context, addr: String, name: String = "") {
        val j = load(c); j.remove(addr); Prefs.setLinkedPhonesJson(c, j.toString())
        CarLink.forgetCodePhone(c, addr, name)
    }

    /** Build 82: long press on a phone anywhere (GPS page, Linked phones): one choice, then a Yes / No window. */
    fun askUnlink(c: Context, addr: String, name: String, done: () -> Unit) {
        TBuilder(c).setTitle(name)
            .setMessage(T.t("What do you want to do with this device?"))
            .setPositiveButton("Unlink and delete this device") { _, _ ->
                TBuilder(c).setTitle("Unlink and delete this device?")
                    .setMessage(name + ": " + T.t("all its links are closed, it is removed from Linked devices and its code is deleted. To use it again, link it by code (Settings 14.6 and 14.7). The Android Bluetooth pairing stays until you forget it in Android settings."))
                    .setNegativeButton("No", null)
                    .setPositiveButton("Yes") { _, _ -> forget(c, addr, name); done() }
                    .show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Records a link. Returns true when this phone has never been seen before. */
    fun touch(c: Context, addr: String, name: String, via: String): Boolean {
        val now = System.currentTimeMillis()
        val old = get(c, addr)
        if (old == null) { save(c, Phone(addr, name, via, now, now, false, false, true)); return true }
        old.name = name; old.lastAt = now
        if (via == "code" || old.via != "code") old.via = via
        save(c, old)
        return false
    }

    /** True when the phone is not permanent, the expiry switch is on and it was not used for 90 days. */
    fun expired(c: Context, addr: String): Boolean {
        if (!Prefs.carExpire(c)) return false
        val p = get(c, addr) ?: return false
        if (p.permanent || p.lastAt == 0L) return false
        return System.currentTimeMillis() - p.lastAt > EXPIRY_MS
    }

    fun allowedPaired(c: Context, addr: String): Boolean = get(c, addr)?.paired == true

    fun commandsOk(c: Context, addr: String): Boolean = Prefs.carCmdOn(c) && (get(c, addr)?.cmd ?: true)
}
