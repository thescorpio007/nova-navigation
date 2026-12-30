package com.nova.navigation

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 107: files between two linked phones, both ways, in one folder: Download/NovaNavigation/Transfer.
 *   To other phone    everything put here is sent by itself to every trusted phone that is linked (once per file)
 *   From other phone  everything that arrives
 * Only a phone marked Trusted (Linked phones) on an encrypted code link can send or receive; this phone's switch
 * (Settings 23.1) must be on. Files travel in small encrypted pieces over the Car link, can resume after a break,
 * and are checked with SHA-256 before they are saved. Nova never opens or runs a received file.
 */
object FileTransfer {
    const val TO = "Transfer/To other phone"
    const val FROM = "Transfer/From other phone"
    private const val CHUNK = 6 * 1024
    /** Build 211: small control files (a shared route or trip, at most 1 MB) may travel over Bluetooth; maps and big files never do. */
    private const val MAX_BT = 1024 * 1024
    private val smallTids: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    fun smallName(n: String): Boolean = n.endsWith(RouteShare.EXT) || n.endsWith(".novatrip")
    fun smallItem(name: String, size: Long): Boolean = smallName(name) && size in 0..MAX_BT.toLong()
    /** True for the lines of a small control file (its start line registers it): these are allowed over Bluetooth, and do not depend on the data switch. */
    fun btAllowed(j: JSONObject): Boolean {
        if (!j.has("ft")) return false
        val tid = j.optString("tid")
        if (j.optString("ft") == "start") {
            val ok = smallItem(j.optString("name"), j.optLong("size", Long.MAX_VALUE))
            if (ok) { if (smallTids.size > 300) smallTids.clear(); smallTids.add(tid) }
            return ok
        }
        return smallTids.contains(tid)
    }
    private const val WIFI_CHUNK = 48 * 1024
    private const val WINDOW = 32

    class Item(val name: String, val size: Long, val mod: Long, val target: String? = null, val open: () -> InputStream)
    class Event(val at: Long, val text: String)

    val events = CopyOnWriteArrayList<Event>()
    @Volatile var busy = ""
    @Volatile private var running = false
    @Volatile private var app: Context? = null
    private val replies = ConcurrentHashMap<String, LinkedBlockingQueue<JSONObject>>()
    private val incoming = ConcurrentHashMap<String, Incoming>()
    private val sending = ConcurrentHashMap<String, Boolean>()
    private val manual = CopyOnWriteArrayList<Item>()

    private class Incoming(val name: String, val size: Long, val sha: String, val part: File, val out: FileOutputStream, var got: Long, val from: String, var cnt: Int = 0) { var addr = "" }

    private fun note(text: String) {
        events.add(Event(System.currentTimeMillis(), text))
        while (events.size > 30) events.removeAt(0)
        NovaLog.info("TRANSFER", text)
    }

    /** Build 182: a trusted, encrypted room phone may open the Wi-Fi path (also when only internet sharing is on). */
    fun linkAllowed(c: Context, p: CarLink.Peer): Boolean =
        p.key != null && Room.isMember(c, p.addr) && !LinkedPhones.expired(c, p.addr) && LinkedPhones.get(c, p.addr)?.trusted == true

    fun allowed(c: Context, p: CarLink.Peer): Boolean =
        Prefs.ftOn(c) && p.key != null && Room.isMember(c, p.addr) && !LinkedPhones.expired(c, p.addr) && LinkedPhones.get(c, p.addr)?.trusted == true

    // ---------------------------------------------------------------- the folder

    fun ensure(c: Context) {
        DownloadStore.ensureFolders(c)
    }

    private fun safeName(n: String): String {
        var s = n.substringAfterLast('/').substringAfterLast('\\')
        s = s.map { ch -> if (ch.isLetterOrDigit() || ch == ' ' || ch == '.' || ch == '_' || ch == '-') ch else '_' }.joinToString("").trim()
        s = s.trimStart('.')
        if (s.isEmpty()) s = "file"
        return s.take(120)
    }

    /** Files waiting in "To other phone" (files made by Nova itself and read-me notes are skipped). */
    fun listOut(c: Context): List<Item> {
        val out = ArrayList<Item>()
        try {
            if (Build.VERSION.SDK_INT < 29) {
                val d = File(File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), DownloadStore.ROOT), TO)
                d.listFiles()?.forEach { f -> if (f.isFile && !f.name.startsWith(".") && f.name != "README.txt") out.add(Item(f.name, f.length(), f.lastModified()) { f.inputStream() }) }
            } else {
                val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
                c.contentResolver.query(coll,
                    arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_MODIFIED),
                    "${MediaStore.Downloads.RELATIVE_PATH}=?", arrayOf("Download/${DownloadStore.ROOT}/$TO/"), null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getLong(0); val name = cur.getString(1) ?: continue
                        if (name == "README.txt" || name.startsWith(".")) continue
                        val uri = ContentUris.withAppendedId(coll, id)
                        out.add(Item(name, cur.getLong(2), cur.getLong(3) * 1000L) { c.contentResolver.openInputStream(uri) ?: throw java.io.IOException("cannot open") })
                    }
                }
            }
        } catch (e: Throwable) { NovaLog.warn("TRANSFER", "Could not list the folder: ${e.message}") }
        return out
    }

    /** Files chosen with the Send button: copied aside first, then sent like the others. */
    fun queueUri(c: Context, uri: android.net.Uri, target: String? = null) {
        try {
            val name = safeName(try {
                c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            } catch (_: Throwable) { null } ?: "file")
            val dir = File(c.cacheDir, "ft_out"); dir.mkdirs()
            val f = File(dir, System.currentTimeMillis().toString() + "-" + name)
            c.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            manual.add(Item(name, f.length(), f.lastModified(), target) { f.inputStream() })
            note("Queued $name (${f.length() / 1024} KB)" + (if (target != null) " for one phone" else ""))
        } catch (e: Throwable) { note("Could not read the chosen file: ${e.message}") }
    }

    /** Build 162: text shared from another app becomes a small .txt file for one phone. */
    fun queueText(c: Context, text: String, target: String?) {
        try {
            val dir = File(c.cacheDir, "ft_out"); dir.mkdirs()
            val f = File(dir, System.currentTimeMillis().toString() + "-Shared text.txt")
            f.writeText(text)
            manual.add(Item("Shared text.txt", f.length(), f.lastModified(), target) { f.inputStream() })
            note("Queued Shared text.txt" + (if (target != null) " for one phone" else ""))
        } catch (e: Throwable) { note("Could not keep the shared text: ${e.message}") }
    }

    /** Build 162: sends at once (the share screen calls this) instead of waiting for the next 4 s round. */
    fun kick(c: Context) {
        app = c.applicationContext
        start(c)
        thread(name = "nova-kick") { try { CarLink.shareWake(); Thread.sleep(300); scan() } catch (_: Throwable) {} }
    }

    // ---------------------------------------------------------------- ledger of what was sent to whom

    private fun key(i: Item) = i.name + "|" + i.size + "|" + i.mod
    private fun sentSet(c: Context, addr: String): MutableSet<String> {
        val o = try { JSONObject(Prefs.ftSentJson(c)) } catch (_: Throwable) { JSONObject() }
        val a = o.optJSONArray(addr) ?: return HashSet()
        return (0 until a.length()).map { a.getString(it) }.toMutableSet()
    }
    private fun markSent(c: Context, addr: String, k: String) {
        val o = try { JSONObject(Prefs.ftSentJson(c)) } catch (_: Throwable) { JSONObject() }
        val set = sentSet(c, addr); set.add(k)
        val l = set.toList().takeLast(400)
        o.put(addr, JSONArray(l))
        Prefs.setFtSentJson(c, o.toString())
    }

    // ---------------------------------------------------------------- sending

    fun start(c: Context) {
        app = c.applicationContext
        if (running) return
        running = true
        thread(name = "nova-transfer") {
            while (running) {
                try { Thread.sleep(4000) } catch (_: Throwable) {}
                try { scan() } catch (e: Throwable) { NovaLog.warn("TRANSFER", "Scan failed: ${e.message}") }
            }
        }
    }

    fun stop() { running = false }

    fun waitingCount(c: Context): Int {
        val peers = CarLink.transferPeers().filter { allowed(c, it) }
        if (peers.isEmpty()) return 0
        val set = sentSet(c, peers[0].addr)
        return listOut(c).count { key(it) !in set } + manual.size
    }

    private fun scan() {
        val c = app ?: return
        if (!Prefs.ftOn(c)) return
        for (p in CarLink.transferPeers()) {
            if (!allowed(c, p)) continue
            if (sending.putIfAbsent(p.addr, true) != null) continue
            thread(name = "nova-send") {
                try {
                    val set = sentSet(c, p.addr)
                    val todo = listOut(c).filter { key(it) !in set }.filter { System.currentTimeMillis() - it.mod > 3000 }
                    for (it in todo) { if (!sendOne(c, p, it, key(it))) break }
                    RouteShare.pump(c, p) { item -> sendOne(c, p, item, null) }
                    if (!NovaFlavor.LITE) pushUpdate(c, p)
                    val mq = manual.toList().filter { it.target == null || it.target == p.addr }
                    for (it in mq) { if (sendOne(c, p, it, null)) manual.remove(it) else break }
                } finally { sending.remove(p.addr); busy = "" }
            }
        }
    }

    /** Build 154: the normal Nova carries Nova Lite inside; a Lite phone in the room with an older build gets it (once per build) to install after a question. */
    private fun pushUpdate(c: Context, p: CarLink.Peer) {
        try {
            if (!p.lite) return
            val mine = BuildInfo.label(c).filter { it.isDigit() }.toIntOrNull() ?: return
            val theirs = p.bld.filter { it.isDigit() }.toIntOrNull() ?: return
            if (theirs >= mine) return
            val k = "update-$mine"
            if (k in sentSet(c, p.addr)) return
            val f = File(c.cacheDir, "NovaUpdate-$mine.apk")
            if (!f.exists()) c.assets.open("NovaLite.apk").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            val it = Item(f.name, f.length(), f.lastModified()) { f.inputStream() }
            if (sendOne(c, p, it, k)) note("Nova Lite build $mine sent to ${p.name} for its update")
        } catch (e: Throwable) { note("Update for ${p.name} not sent: ${e.message}") }
    }

    private fun sha(open: () -> InputStream): String {
        val m = MessageDigest.getInstance("SHA-256")
        open().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; m.update(b, 0, n) } }
        return m.digest().joinToString("") { "%02x".format(it) }
    }

    private fun awaitReply(tid: String, sec: Long): JSONObject? = replies[tid]?.poll(sec, TimeUnit.SECONDS)

    private fun sendOne(c: Context, p: CarLink.Peer, it: Item, ledgerKey: String?): Boolean {
        val name = it.name
        val hash = try { sha(it.open) } catch (e: Throwable) { note("Could not read $name: ${e.message}"); return true }
        val tid = hash.take(12) + "-" + (it.size and 0xffffff).toString(16)
        replies[tid] = LinkedBlockingQueue()
        try {
            busy = "Sending $name"
            // build 162: Wi-Fi first, always: if there is no Wi-Fi path yet, it is tried now (up to 4 s); Bluetooth only when Wi-Fi is not possible
            val small = smallItem(name, it.size)
            if (!small && p.wifi == null && !CarLink.awaitWifi(p, 15)) { note("No Wi-Fi path to ${p.name}: files go over Wi-Fi only. Join its hotspot; the transfer continues when Wi-Fi is back."); return false }
            var usedWifi = p.wifi != null
            if (!CarLink.sendTo(p, JSONObject().put("ft", "start").put("tid", tid).put("name", name).put("size", it.size).put("sha", hash))) return false
            val ok = awaitReply(tid, 20) ?: run { note("No answer from ${p.name} for $name over ${CarLink.pathOf(p)}"); CarLink.dropWifi(p, "no answer"); return false }
            if (ok.optString("ft") == "no") {
                note("${p.name} refused $name: ${ok.optString("why")}")
                return false
            }
            var off = ok.optLong("off", 0L).coerceIn(0L, it.size)
            val t0 = System.currentTimeMillis()
            it.open().use { ins ->
                var skipped = 0L
                while (skipped < off) { val n = ins.skip(off - skipped); if (n <= 0) break; skipped += n }
                val buf = ByteArray(WIFI_CHUNK)
                var sinceAck = 0
                while (off < it.size) {
                    if (!CarLink.isConnected(p)) { note("Link to ${p.name} lost during $name; it continues when the link is back"); return false }
                    if (p.wifi != null) usedWifi = true
                    else if (usedWifi && !small) {
                        // build 164: Wi-Fi stopped in the middle of a file: wait and retry Wi-Fi only; Bluetooth is used only when no Wi-Fi path comes back
                        note("Wi-Fi to ${p.name} stopped during $name: waiting for Wi-Fi (Bluetooth is not used while Wi-Fi is possible)")
                        var w2 = 0
                        while (p.wifi == null && w2 < 120) { if (w2 % 8 == 0) CarLink.tryWifi(p); try { Thread.sleep(250) } catch (_: Throwable) {}; w2++ }
                        note(if (p.wifi != null) "Wi-Fi to ${p.name} is back: $name continues over Wi-Fi" else "Wi-Fi to ${p.name} did not come back in 30 s: $name waits and continues when Wi-Fi is back")
                        if (p.wifi == null) return false
                    }
                    val n = ins.read(buf, 0, if (p.wifi != null) WIFI_CHUNK else CHUNK); if (n <= 0) break
                    if (!CarLink.sendTo(p, JSONObject().put("ft", "d").put("tid", tid).put("o", off).put("b", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)))) return false
                    off += n; sinceAck++
                    busy = "Sending $name " + (off * 100 / it.size.coerceAtLeast(1)) + " % · " + CarLink.pathOf(p)
                    if (sinceAck >= WINDOW) {
                        val a = awaitReply(tid, 40) ?: run { note("No answer from ${p.name} while sending $name over ${CarLink.pathOf(p)}"); CarLink.dropWifi(p, "no answer"); return false }
                        if (a.optString("ft") == "no") { note("${p.name} stopped $name: ${a.optString("why")}"); return false }
                        sinceAck = 0
                    }
                }
            }
            if (!CarLink.sendTo(p, JSONObject().put("ft", "end").put("tid", tid))) return false
            var done: JSONObject? = null
            val until = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < until) {
                val r = awaitReply(tid, 10) ?: continue
                if (r.optString("ft") == "done" || r.optString("ft") == "no") { done = r; break }
            }
            if (done == null || done.optString("ft") != "done" || !done.optBoolean("ok")) {
                note("$name was not saved by ${p.name}: ${done?.optString("why") ?: "no answer"}")
                return false
            }
            note("Sent $name (${it.size / 1024} KB) to ${p.name} by ${CarLink.pathOf(p)} in ${(System.currentTimeMillis() - t0) / 1000} s")
            if (ledgerKey != null) markSent(c, p.addr, ledgerKey)
            return true
        } finally {
            replies.remove(tid)
        }
    }

    // ---------------------------------------------------------------- receiving (called on the Car link reader thread)

    fun onLine(c: Context, j: JSONObject, p: CarLink.Peer) {
        val tid = j.optString("tid")
        when (j.optString("ft")) {
            "start" -> {
                if (!allowed(c, p)) { CarLink.sendTo(p, JSONObject().put("ft", "no").put("tid", tid).put("why", "This phone does not accept files from ${CarLink.myDeviceName()} (switch 16.1 off or phone not trusted).")); return }
                val name = safeName(j.optString("name")); val size = j.optLong("size", -1)
                if (size < 0) { CarLink.sendTo(p, JSONObject().put("ft", "no").put("tid", tid).put("why", "bad size")); return }
                val dir = File(c.cacheDir, "ft_in"); dir.mkdirs()
                if (dir.usableSpace < size * 2 + 50L * 1024 * 1024) { CarLink.sendTo(p, JSONObject().put("ft", "no").put("tid", tid).put("why", "Not enough free space")); note("Refused $name: not enough free space"); return }
                val part = File(dir, "$tid.part")
                var got = if (part.exists() && part.length() <= size) part.length() else 0L
                if (part.exists() && got == 0L) part.delete()
                incoming[tid]?.let { try { it.out.close() } catch (_: Throwable) {} }
                val out = FileOutputStream(part, true)
                incoming[tid] = Incoming(name, size, j.optString("sha"), part, out, got, p.name).also { it.addr = p.addr }
                busy = "Receiving $name"
                CarLink.sendTo(p, JSONObject().put("ft", "ok").put("tid", tid).put("off", got))
            }
            "d" -> {
                val inc = incoming[tid] ?: return
                if (!allowed(c, p)) return
                val o = j.optLong("o", -1)
                if (o != inc.got) { CarLink.sendTo(p, JSONObject().put("ft", "no").put("tid", tid).put("why", "out of order")); closeIn(tid); return }
                val b = Base64.decode(j.optString("b"), Base64.NO_WRAP)
                try { inc.out.write(b) } catch (e: Throwable) { CarLink.sendTo(p, JSONObject().put("ft", "no").put("tid", tid).put("why", "write failed")); closeIn(tid); return }
                inc.got += b.size
                busy = "Receiving ${inc.name} " + (inc.got * 100 / inc.size.coerceAtLeast(1)) + " %"
                inc.cnt++
                if (inc.cnt % WINDOW == 0) CarLink.sendTo(p, JSONObject().put("ft", "ack").put("tid", tid).put("o", inc.got))
            }
            "end" -> {
                val inc = incoming[tid] ?: return
                incoming.remove(tid)
                thread(name = "nova-ft-save") {
                try { inc.out.close() } catch (_: Throwable) {}
                var ok = false; var why = ""
                try {
                    if (inc.part.length() != inc.size) why = "size differs"
                    else {
                        val h = sha { inc.part.inputStream() }
                        if (h != inc.sha) { why = "checksum differs"; inc.part.delete() }
                        else {
                            if (NovaFlavor.LITE && inc.name.startsWith("NovaUpdate-") && inc.name.endsWith(".apk")) {
                                // Build 154: the only received file that is ever opened: Nova itself, same signing key, newer build
                                val myB = BuildInfo.label(c).filter { it.isDigit() }.toIntOrNull() ?: 0
                                val nb = inc.name.removePrefix("NovaUpdate-").removeSuffix(".apk").toIntOrNull() ?: 0
                                val dir = File(c.cacheDir, "updates"); dir.mkdirs()
                                val dest = File(dir, "NovaLite-from-phone-$nb.apk")
                                inc.part.copyTo(dest, true); inc.part.delete()
                                if (nb <= myB) { ok = false; why = "not newer"; dest.delete() }
                                else if (!Updater.sameApp(c, dest)) { ok = false; why = "not Nova signed with the same key"; dest.delete() }
                                else { ok = true; UpdateFlow.offerLocal(c, nb, dest, inc.from) }
                            } else if (inc.name.endsWith(RouteShare.EXT)) {
                                ok = RouteShare.received(c, inc.part.readBytes(), inc.from, inc.addr)
                                if (!ok) why = "not a route file"
                                inc.part.delete()
                            } else if (inc.name.endsWith(TripShare.EXT)) {
                                ok = TripShare.received(c, inc.part.readBytes(), inc.from)
                                if (!ok) why = "not a trip file"
                                inc.part.delete()
                            } else {
                                ok = DownloadStore.copyFile(c, FROM, uniqueName(c, inc.name), inc.part, "application/octet-stream")
                                if (!ok) why = "could not save"
                                else inc.part.delete()
                            }
                        }
                    }
                } catch (e: Throwable) { why = e.message ?: "error" }
                if (ok) {
                    note("Received ${inc.name} (${inc.size / 1024} KB) from ${inc.from}")
                    try { android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(c, T.t("File received") + ": " + inc.name, android.widget.Toast.LENGTH_LONG).show() } } catch (_: Throwable) {}
                } else note("Could not save ${inc.name} from ${inc.from}: $why")
                busy = ""
                CarLink.sendTo(p, JSONObject().put("ft", "done").put("tid", tid).put("ok", ok).put("why", why))
                }
            }
            "rr" -> RouteShare.onReply(c, j, p)
            "ok", "no", "ack", "done" -> replies[tid]?.offer(j)
        }
    }

    private fun closeIn(tid: String) { incoming.remove(tid)?.let { try { it.out.close() } catch (_: Throwable) {} } }

    /** Never overwrites: a name already in the folder gets " (2)", " (3)"... */
    private fun uniqueName(c: Context, name: String): String {
        val existing = HashSet<String>()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                c.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                    "${MediaStore.Downloads.RELATIVE_PATH}=?", arrayOf("Download/${DownloadStore.ROOT}/$FROM/"), null)?.use { while (it.moveToNext()) existing.add(it.getString(0) ?: "") }
            } else File(File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), DownloadStore.ROOT), FROM).list()?.forEach { existing.add(it) }
        } catch (_: Throwable) {}
        if (name !in existing) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while ("$base ($i)$ext" in existing) i++
        return "$base ($i)$ext"
    }
}
