package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 170: sends a saved Nova map (.novamap) to a trusted phone of the room over Wi-Fi, as one fast raw stream.
 * The offer (name, size, checksum, address, one-time token) travels over the encrypted code link; the map itself goes
 * straight from phone to phone on the same Wi-Fi, so a 1 GB map does not need Bluetooth. The stream is not encrypted
 * (it is public OpenStreetMap data); the one-time token proves who may fetch it and the SHA-256 proves it arrived whole.
 * The receiver checks the file is a real Nova map before it is put in Download/NovaNavigation/Maps.
 */
object MapShare {
    @Volatile var status = ""
    @Volatile var cancelled = false
    private val done = ConcurrentHashMap<String, CountDownLatch>()
    private val result = ConcurrentHashMap<String, String>()

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun sha(f: File): String {
        val m = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(256 * 1024); while (true) { val n = i.read(b); if (n < 0) break; m.update(b, 0, n) } }
        return hex(m.digest())
    }

    private fun safe(n: String): String? {
        val x = n.substringAfterLast('/').trim()
        if (x == "map-items.zip") return x
        if (x.endsWith(".novapack") && Regex("routepack-[A-Za-z0-9_-]{1,40}\\.novapack").matches(x)) return x
        return if (x.endsWith(".novamap") && x.length in 9..90 && Regex("[A-Za-z0-9._ -]+").matches(x) && !x.startsWith(".")) x else null
    }

    private fun note(m: String) { status = m; NovaLog.info("MAPSHARE", m) }

    /** Sender. Blocking: call from a thread. Returns null when the other phone has the map, else the reason. */
    fun send(c: Context, p: CarLink.Peer, m: NovaTiles.MapInfo): String? = sendFile(c, p, m.store?.takeIf { it.exists() } ?: m.file, m.name)

    /** Build 187: sends one file (a map, a routing pack or the map items) over Wi-Fi. */
    fun sendFile(c: Context, p: CarLink.Peer, f: File, title: String): String? {
        cancelled = false
        var srv: ServerSocket? = null
        try {
            if (!FileTransfer.allowed(c, p)) return "${p.name} is not a trusted phone with file transfer on (Settings 16)"
            val ips = WifiLink.addresses()
            if (ips.isEmpty()) return "this phone has no Wi-Fi address: join the same Wi-Fi first"
            val name = f.name
            if (safe(name) == null) return "this file cannot be sent"
            note("Preparing $title for ${p.name}")
            NovaTiles.progressNote(c, "checking $title", -1)
            val hash = sha(f)
            val s = ServerSocket(0); srv = s
            val tok = hex(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val id = hash.take(12) + "-" + tok.take(6)
            val latch = CountDownLatch(1); done[id] = latch
            val offer = JSONObject().put("mp", "offer").put("id", id).put("name", name).put("size", f.length()).put("sha", hash)
                .put("ips", JSONArray(ips)).put("port", s.localPort).put("tok", tok).put("title", title)
            if (p.wifi == null && !CarLink.awaitWifi(p, 15)) return "no Wi-Fi path to ${p.name}: join its hotspot (maps are sent over Wi-Fi only)"
            if (!CarLink.sendTo(p, offer)) return "the link to ${p.name} is not open"
            note("Offered $title (${NovaTiles.mb(f.length())}) to ${p.name} over Wi-Fi, waiting for it to connect")
            s.soTimeout = 120_000
            val x = try { s.accept() } catch (e: Throwable) { return "${p.name} did not connect in 2 minutes (same Wi-Fi? guest networks block phone to phone)" }
            x.tcpNoDelay = true; x.sendBufferSize = 1 shl 20
            x.soTimeout = 60_000
            val head = x.getInputStream().bufferedReader().readLine() ?: return "the other phone closed the connection"
            val parts = head.split(' ')
            if (parts.size < 2 || parts[0] != tok) { x.close(); return "the other phone used a wrong token" }
            var off = (parts[1].toLongOrNull() ?: 0L).coerceIn(0L, f.length())
            val t0 = System.currentTimeMillis(); val start = off
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(off)
                val o = x.getOutputStream()
                val buf = ByteArray(256 * 1024)
                while (off < f.length()) {
                    if (cancelled) { x.close(); return "cancelled" }
                    val n = raf.read(buf); if (n <= 0) break
                    o.write(buf, 0, n); off += n
                    val pc = (off * 100 / f.length()).toInt()
                    val kb = (off - start) / 1024 / ((System.currentTimeMillis() - t0) / 1000 + 1)
                    status = "Sending $title to ${p.name} $pc % · ${kb / 1024} MB/s · Wi-Fi"
                    NovaTiles.progressNote(c, "sending $title $pc %", pc)
                }
                o.flush()
            }
            note("Sent $title: waiting for ${p.name} to check it")
            latch.await(10, TimeUnit.MINUTES)
            val r = result.remove(id) ?: return "no answer from ${p.name} after sending"
            try { x.close() } catch (_: Throwable) {}
            return if (r == "ok") null else r
        } catch (e: Throwable) { return e.message ?: e.javaClass.simpleName }
        finally { try { srv?.close() } catch (_: Throwable) {}; NovaTiles.clearProgress(c) }
    }

    /** Both phones: lines of the map channel. */
    fun onLine(c: Context, j: JSONObject, p: CarLink.Peer) {
        when (j.optString("mp")) {
            "offer" -> if (FileTransfer.allowed(c, p)) { val app = c.applicationContext; thread(name = "nova-mapin") { receive(app, j, p) } }
                       else CarLink.sendTo(p, JSONObject().put("mp", "done").put("id", j.optString("id")).put("ok", false).put("why", "this phone does not accept files from ${CarLink.myDeviceName()}"))
            "done" -> {
                val id = j.optString("id")
                result[id] = if (j.optBoolean("ok")) "ok" else j.optString("why", "the other phone refused it")
                done.remove(id)?.countDown()
            }
        }
    }

    private fun reply(p: CarLink.Peer, id: String, ok: Boolean, why: String = "") {
        CarLink.sendTo(p, JSONObject().put("mp", "done").put("id", id).put("ok", ok).put("why", why))
    }

    private fun receive(c: Context, j: JSONObject, p: CarLink.Peer) {
        val id = j.optString("id")
        var fail: String? = null
        try {
            val name = safe(j.optString("name")) ?: run { reply(p, id, false, "bad file name"); return }
            val size = j.optLong("size", -1); val hash = j.optString("sha"); val tok = j.optString("tok"); val port = j.optInt("port")
            val ips = j.optJSONArray("ips") ?: JSONArray()
            if (size < 1 || hash.length != 64 || tok.length != 32) { reply(p, id, false, "bad offer"); return }
            val dir = File(c.cacheDir, "mp_in"); dir.mkdirs()
            if (dir.usableSpace < size * 2 + 100L * 1024 * 1024) { reply(p, id, false, "not enough free space (needs about ${NovaTiles.mb(size * 2)})"); return }
            val part = File(dir, hash.take(24) + ".part")
            var have = if (part.exists() && part.length() <= size) part.length() else 0L
            if (part.exists() && have == 0L) part.delete()
            val title = j.optString("title", name).take(60)
            note("${p.name} sends the map $title (${NovaTiles.mb(size)})")
            var sock: Socket? = null
            for (i in 0 until ips.length()) {
                val ip = ips.optString(i)
                try { val s = Socket(); s.connect(InetSocketAddress(ip, port), 4000); sock = s; break } catch (_: Throwable) {}
            }
            val x = sock ?: run { fail = "this phone could not reach ${p.name} on the Wi-Fi (guest networks block phone to phone)"; null }
            if (x != null) {
                x.tcpNoDelay = true; x.receiveBufferSize = 1 shl 20; x.soTimeout = 60_000
                x.getOutputStream().write("$tok $have\n".toByteArray()); x.getOutputStream().flush()
                val t0 = System.currentTimeMillis(); val start = have
                java.io.FileOutputStream(part, true).use { out ->
                    val ins = x.getInputStream(); val buf = ByteArray(256 * 1024)
                    while (have < size) {
                        val n = ins.read(buf); if (n < 0) break
                        out.write(buf, 0, n); have += n
                        val pc = (have * 100 / size).toInt()
                        val mbs = (have - start) / 1048576 / ((System.currentTimeMillis() - t0) / 1000 + 1)
                        status = "Receiving $title from ${p.name} $pc % · $mbs MB/s · Wi-Fi"
                        NovaTiles.progressNote(c, "receiving $title", pc)
                    }
                }
                try { x.close() } catch (_: Throwable) {}
                if (have < size) fail = "the map stopped at ${have * 100 / size} %. Send it again: it continues from there"
            }
            if (fail == null) {
                note("Checking $title")
                NovaTiles.progressNote(c, "checking $title", -1)
                if (sha(part) != hash) { part.delete(); fail = "the map arrived damaged (checksum). Send it again" }
            }
            if (fail == null && name.endsWith(".novapack")) {
                val fin = File(RoutePack.dir(c), name)
                fin.delete()
                if (!part.renameTo(fin)) { try { part.copyTo(fin, true); part.delete() } catch (e: Throwable) { fail = "could not save the routing pack: ${e.message}" } }
                if (fail == null && RoutePack.metaOf(fin) == null) { fin.delete(); fail = "the file is not a finished routing pack" }
                if (fail == null) { try { DownloadMirror.run(c) } catch (_: Throwable) {} }
            } else if (fail == null && name == "map-items.zip") {
                val r = PoiStore.importZip(c, part)
                part.delete()
                if (r != null) fail = r
            } else if (fail == null) {
                val fin = File(NovaTiles.dir(c), name)
                NovaTiles.resetDbs()
                fin.delete()
                if (!part.renameTo(fin)) { try { part.copyTo(fin, true); part.delete() } catch (e: Throwable) { fail = "could not save the map: ${e.message}" } }
                if (fail == null && NovaTiles.readInfo(fin) == null) { fin.delete(); fail = "the file is not a finished Nova map" }
                if (fail == null) {
                    NovaTiles.invalidate()
                    NovaTiles.publish(c, fin)
                    NovaTiles.invalidate()
                }
            }
        } catch (e: Throwable) { fail = e.message ?: e.javaClass.simpleName }
        finally { NovaTiles.clearProgress(c) }
        if (fail == null) { note("Map received from ${p.name}: ready to use"); NovaTiles.notifyPublic(c, "Map received from ${p.name}") }
        else NovaLog.warn("MAPSHARE", "Receive failed: $fail")
        reply(p, id, fail == null, fail ?: "")
    }
}
