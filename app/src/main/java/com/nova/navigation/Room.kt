package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Build 116: the Car link room. A room is a name, an id and one secret key shared by every member. Every member remembers every
 * other member with the room key as the code-link secret, so the phones reconnect to each other by themselves (a mesh) after a restart.
 * A new phone joins once, with the QR code or 6 numbers shown by any member; that member sends it the room key over the fresh link.
 */
object Room {
    class Member(val addr: String, var name: String)
    class Info(val id: String, var name: String, var key: ByteArray, val members: MutableList<Member>) {
        /** Build 119: Bluetooth address of the phone that created the room; "" on the creator itself. */
        var owner = ""
        var mine = false
        var nameAt = 0L
        /** The key before the last removal: kept by the owner so phones that were away can still receive the new key. */
        var prev: ByteArray? = null
        val removed = mutableSetOf<String>()
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun get(c: Context): Info? = try {
        val s = Prefs.carRoom(c)
        if (s.isEmpty()) null else {
            val o = JSONObject(s)
            val a = o.optJSONArray("mem") ?: JSONArray()
            Info(o.getString("id"), o.optString("nm", "Nova room"), unhex(o.getString("k")),
                (0 until a.length()).map { Member(a.getJSONObject(it).getString("a"), a.getJSONObject(it).optString("n", "")) }.toMutableList()).also { i ->
                i.owner = o.optString("ow", ""); i.mine = o.optBoolean("mine", false); i.nameAt = o.optLong("nt", 0L)
                if (o.has("pk")) i.prev = unhex(o.getString("pk"))
                o.optJSONArray("rm")?.let { x -> for (n in 0 until x.length()) i.removed.add(x.getString(n)) }
            }
        }
    } catch (_: Throwable) { null }

    @Synchronized fun save(c: Context, r: Info) {
        val a = JSONArray()
        r.members.forEach { a.put(JSONObject().put("a", it.addr).put("n", it.name)) }
        val o = JSONObject().put("id", r.id).put("nm", r.name).put("k", hex(r.key)).put("mem", a).put("ow", r.owner).put("mine", r.mine).put("nt", r.nameAt)
        r.prev?.let { o.put("pk", hex(it)) }
        o.put("rm", JSONArray(r.removed.toList()))
        Prefs.setCarRoom(c, o.toString())
    }

    fun create(c: Context, name: String): Info {
        val sr = java.security.SecureRandom()
        val key = ByteArray(16).also { sr.nextBytes(it) }
        val id = hex(ByteArray(6).also { sr.nextBytes(it) })
        val r = Info(id, name.ifBlank { "Nova room" }, key, mutableListOf())
        r.mine = true; r.nameAt = System.currentTimeMillis()
        save(c, r)
        NovaLog.info("ROOM", "Room created: ${r.name}")
        return r
    }

    fun ensure(c: Context): Info = get(c) ?: create(c, "Nova room")

    fun isKey(c: Context, secret: ByteArray): Boolean = get(c)?.let { MessageDigest.isEqual(it.key, secret) } == true

    fun isMember(c: Context, addr: String): Boolean = get(c)?.members?.any { it.addr == addr } == true

    fun rename(c: Context, name: String): Boolean { val r = get(c) ?: return false; r.name = name.ifBlank { r.name }; r.nameAt = System.currentTimeMillis(); save(c, r); return true }

    /** A name change from another phone: the latest change wins on every phone. */
    fun applyName(c: Context, nm: String, at: Long): Boolean {
        val r = get(c) ?: return false
        if (nm.isBlank() || at <= r.nameAt || nm == r.name) return false
        r.name = nm; r.nameAt = at; save(c, r); return true
    }

    fun isOwner(c: Context) = get(c)?.mine == true

    /** Adds or refreshes a member and makes the room key its code-link secret. True when it is new. */
    @Synchronized fun addMember(c: Context, addr: String, name: String): Boolean {
        if (addr.isEmpty()) return false
        val r = get(c) ?: return false
        if (addr in r.removed) return false
        val m = r.members.firstOrNull { it.addr == addr }
        var added = false
        if (m == null) { r.members.add(Member(addr, name)); added = true; save(c, r) }
        else if (name.isNotEmpty() && m.name != name) { m.name = name; save(c, r) }
        val k = CarLink.known(c).firstOrNull { it.addr == addr }
        if (k == null || !MessageDigest.isEqual(k.secret, r.key)) CarLink.remember(c, addr, name.ifEmpty { m?.name ?: addr }, r.key)
        if (added) NovaLog.info("ROOM", "Member added: ${name.ifEmpty { addr }}")
        return added
    }

    /** Members as a list for another phone: everyone except that phone itself (a phone does not know its own address). */
    fun memberArray(r: Info, exclude: String): JSONArray {
        val a = JSONArray()
        r.members.filter { it.addr != exclude && it.addr !in r.removed }.forEach { a.put(JSONObject().put("a", it.addr).put("n", it.name)) }
        return a
    }

    fun inviteLine(r: Info, exclude: String): JSONObject =
        JSONObject().put("rm", "inv").put("id", r.id).put("nm", r.name).put("nt", r.nameAt).put("k", hex(r.key)).put("mem", memberArray(r, exclude)).put("own", if (r.mine) "me" else r.owner)

    /** The phone that joins: takes the room from the phone that showed the code. */
    fun acceptInvite(c: Context, j: JSONObject, p: CarLink.Peer): Boolean {
        val key = try { unhex(j.getString("k")) } catch (_: Throwable) { return false }
        if (key.size != 16) return false
        val old = get(c)
        if (old != null && old.id != j.optString("id")) dropKnown(c, old, p.addr)
        val info = Info(j.getString("id"), j.optString("nm", "Nova room"), key, mutableListOf())
        info.nameAt = j.optLong("nt", 0L)
        info.owner = if (j.optString("own") == "me") p.addr else j.optString("own", "")
        save(c, info)
        addMember(c, p.addr, p.name)
        merge(c, j.optJSONArray("mem"))
        NovaLog.info("ROOM", "Joined the room ${info.name} through ${p.name}")
        return true
    }

    fun merge(c: Context, arr: JSONArray?) {
        if (arr == null) return
        for (i in 0 until arr.length()) { val o = arr.optJSONObject(i) ?: continue; addMember(c, o.optString("a"), o.optString("n")) }
    }

    private fun dropKnown(c: Context, r: Info, except: String) {
        CarLink.known(c).filter { it.addr != except && MessageDigest.isEqual(it.secret, r.key) }.forEach { CarLink.forgetCodePhone(c, it.addr, it.name) }
    }

    /** Owner only: removes a phone and makes a new room key. The owner keeps the old key so that phones that were away can still get the new one. */
    @Synchronized fun removeMember(c: Context, addr: String): ByteArray? {
        val r = get(c) ?: return null
        if (!r.mine) return null
        val m = r.members.firstOrNull { it.addr == addr } ?: return null
        r.members.remove(m); r.removed.add(addr)
        CarLink.forgetCodePhone(c, addr, m.name)
        r.prev = r.key
        r.key = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        save(c, r)
        r.members.forEach { CarLink.remember(c, it.addr, it.name, r.key) }
        NovaLog.info("ROOM", "Removed ${m.name} from the room; new room key made")
        return r.key
    }

    /** A member receives the new key from the owner. */
    @Synchronized fun applyRekey(c: Context, j: JSONObject, from: String): Boolean {
        val r = get(c) ?: return false
        if (r.id != j.optString("id") || r.owner != from || r.mine) return false
        val k = try { unhex(j.getString("k")) } catch (_: Throwable) { return false }
        if (k.size != 16) return false
        r.key = k
        val keep = mutableListOf<Member>()
        val a = j.optJSONArray("mem") ?: JSONArray()
        val names = HashMap<String, String>()
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); names[o.getString("a")] = o.optString("n", "") }
        r.members.filter { it.addr == from || names.containsKey(it.addr) }.forEach { keep.add(it) }
        r.members.filter { it !in keep }.forEach { CarLink.forgetCodePhone(c, it.addr, it.name) }
        r.members.clear(); r.members.addAll(keep)
        save(c, r)
        r.members.forEach { CarLink.remember(c, it.addr, it.name, r.key) }
        names.forEach { (ad, n) -> addMember(c, ad, n) }
        NovaLog.info("ROOM", "New room key received from the owner")
        return true
    }

    /** Leaves the room: forgets the room key for every member and closes their links. */
    fun leave(c: Context) {
        val r = get(c) ?: return
        dropKnown(c, r, "")
        Prefs.setCarRoom(c, "")
        if (!r.mine) {
            KeyGuard.wipeShared(c)
            if (Prefs.relayShared(c)) { Prefs.setRelayToken(c, ""); Prefs.setRelayShared(c, false); Prefs.setConnectorOn(c, false); NovaLog.info("RELAY", "The connector token received from the room owner was removed from this phone") }
            Prefs.setRoomC9Applied(c, -1)
        }
        NovaLog.info("ROOM", "Left the room ${r.name}")
    }
}
