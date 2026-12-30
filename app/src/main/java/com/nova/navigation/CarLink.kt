package com.nova.navigation

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Car link: phones in the same car share their positions over Bluetooth (no internet).
 * Build 55: by default both phones search for each other (role "auto"); a fixed rule keeps one link when both connect at once.
 * Every second each phone sends one line: its fix, its satellites per system, its name, accuracy, source. A line that
 * does not arrive for 4 s closes the link, and the search starts again at once (also when Android reports the paired phone).
 * [LocationHub.onRemote] picks the better position or averages them. Runs only while the app is open and the switch is on.
 */
object CarLink {
    private val ID: UUID = UUID.fromString("7b0c2f64-5d1e-4c6a-9a43-4f0a6e1d2b90")
    /** Service of the code link: no pairing, the first line is a challenge answered with the secret from the code. */
    private val ID_Q: UUID = UUID.fromString("3d9a41c7-6b2e-4f58-8e1d-52c0a7b94e13")
    private val myId: Long = java.util.Random().nextLong() or 1L

    class Peer(val sock: BluetoothSocket, val name: String, val addr: String, val outbound: Boolean, val key: ByteArray? = null) {
        @Volatile var lastRx = SystemClock.elapsedRealtime()
        @Volatile var v2 = false
        @Volatile var rid = 0L
        /** Build 107: one line at a time on the socket (fair, so the heartbeat is never starved by a file transfer). */
        val wlock = java.util.concurrent.locks.ReentrantLock(true)
        /** Build 109: the other phone's local network addresses and the Wi-Fi path when it is open. */
        @Volatile var bld = ""
        @Volatile var lite = false
        /** Build 116: this link was made with the room key (or the phone just joined through it): room lines are accepted. */
        @Volatile var room = false
        /** Build 118: a Nova Share link (files, internet): separate from the GPS links, carries no GPS. */
        @Volatile var share = false
        @Volatile var wfIps: List<String> = emptyList()
        @Volatile var wfPort = 0
        @Volatile var wfTry = 0L
        @Volatile var wfForce = false
        @Volatile var wifi: WifiChan? = null
        @Volatile var wifiRx = 0L
        val keeping = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    class WifiChan(val sock: java.net.Socket, val lowInit: Boolean = false) { val lock = java.util.concurrent.locks.ReentrantLock(true) }

    /** "Wi-Fi" while a direct connection to this phone is open, else "Bluetooth". */
    fun pathOf(p: Peer): String = if (p.wifi != null) "Wi-Fi" else "Bluetooth"

    /** What the other phone last told us: its name, satellites per system, accuracy and so on. */
    class Remote {
        @Volatile var name = ""
        @Volatile var at = 0L
        @Volatile var sys: List<LocationHub.Sys>? = null
        @Volatile var seen = 0
        @Volatile var used = 0
        @Volatile var acc = -1f
        @Volatile var spd = -1f
        @Volatile var src = ""
        @Volatile var age = -1.0
        @Volatile var delayMs = -1
        @Volatile var newVersion = false
        @Volatile var key = ""
        @Volatile var seq = 0
        /** Build 79: the other phone's sensor readings (only while a Sensors page is open on some phone). */
        @Volatile var sen: Map<String, String> = emptyMap()
        @Volatile var senAt = 0L
        @Volatile var wantAt = 0L
    }

    /** True while a Sensors page is open on this phone: the other phone is asked to send its readings. */
    @Volatile var wantSensors = false
    private var carSensorsOn = false

    private val remotes = java.util.concurrent.ConcurrentHashMap<String, Remote>()
    private val seqCtr = java.util.concurrent.atomic.AtomicInteger()

    private fun remoteFor(key: String, name: String): Remote {
        remotes[key]?.let { return it }
        remotes.values.firstOrNull { it.name == name && it.at == 0L }?.let { old -> remotes.remove(old.key); old.key = key; remotes[key] = old; return old }
        return Remote().also { it.key = key; it.name = name; it.seq = seqCtr.incrementAndGet(); remotes[key] = it }
    }

    /** One column per phone seen or paired by code, always in the same order; phones not linked now keep their place. */
    fun columns(c: Context): List<Remote> {
        known(c).forEach { k -> if (remotes.values.none { it.key == k.addr || it.name == k.name }) remoteFor(k.addr, k.name) }
        return remotes.values.sortedBy { it.seq }
    }

    /** Car link health for the GPS page: name and whether Nova encrypts the link, for every phone linked now. */
    class LinkInfo(val name: String, val addr: String, val encrypted: Boolean)
    fun linkInfos(): List<LinkInfo> = peers.map { LinkInfo(it.name, it.addr, it.key != null) }

    fun isLinked(r: Remote): Boolean = r.at != 0L && peers.any { (it.addr.ifEmpty { it.name }) == r.key } && SystemClock.elapsedRealtime() - r.at < 5000

    private val peers = CopyOnWriteArrayList<Peer>()
    private val sharePeers = CopyOnWriteArrayList<Peer>()
    /** Build 162: phones whose Bluetooth link ended while the Wi-Fi path is still open: files keep going over Wi-Fi. */
    private val wifiOnly = CopyOnWriteArrayList<Peer>()
    private val sender = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val wakeSem = Semaphore(0)
    @Volatile var ctx: Context? = null
    @Volatile private var gen = 0
    @Volatile private var beat = 0L
    @Volatile private var lostAt = 0L
    /** Build 213: one line for the Link panel: alive with the round trip time, or lost for N seconds. */
    fun linkLine(): String {
        val now = SystemClock.elapsedRealtime()
        if (peers.any { it.key != null }) {
            val d = remote.delayMs
            return T.t("Link alive") + if (d >= 0) " · " + (d * 2) + " ms" else ""
        }
        if (lostAt > 0L) return T.t("Link lost") + " " + ((now - lostAt) / 1000) + " s · " + T.t("reconnecting")
        return T.t("No link yet")
    }
    /** Build 213: milliseconds since the search loop last ran (0 when it never started or the link is off). */
    fun heartbeatAge(): Long = if (beat == 0L) 0L else SystemClock.elapsedRealtime() - beat
    private var server: BluetoothServerSocket? = null
    private var receiverOn = false
    @Volatile private var lastSentAt = 0L
    @Volatile private var pingDue = false
    @Volatile var remote = Remote()
        private set
    @Volatile var status: String = "Off"
        private set
    @Volatile var lastFrom: String = ""
        private set
    @Volatile var lastAt = 0L
        private set
    @Volatile private var lastError = ""

    fun connectedNames(): List<String> = peers.map { it.name }

    /** Build 107: phones linked now (used by file transfer). */
    fun transferPeers(): List<Peer> {
        val w = wifiOnly.filter { it.wifi != null }
        return w + sharePeers.filter { q -> w.none { it.addr == q.addr } }
    }
    fun isConnected(p: Peer): Boolean = sharePeers.contains(p) || peers.contains(p) || p.wifi != null

    /** Build 164: when a Wi-Fi path was lost, per phone address: for the next 2 minutes a send waits up to 30 s for Wi-Fi to come back instead of using Bluetooth. */
    val wifiLostAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Number of 250 ms steps a send may wait for a Wi-Fi path before Bluetooth is used (only when there is no Wi-Fi path). */
    fun wifiSteps(p: Peer): Int {
        val lost = wifiLostAt[p.addr] ?: return 16
        return if (SystemClock.elapsedRealtime() - lost < 120_000L) 120 else 16
    }

    /** Build 201: Link panel, data switched off: every Wi-Fi path is closed at once (Bluetooth stays for the position). */
    fun closeWifiAll() {
        for (p in (sharePeers.toList() + wifiOnly.toList())) { val w = p.wifi ?: continue; p.wifi = null; try { w.sock.close() } catch (_: Throwable) {} }
        NovaLog.info("LINK", "Data switched off: Wi-Fi paths closed")
    }

    /** Build 162: the Wi-Fi path did not answer: it is dropped at once, the next try goes over Bluetooth and Wi-Fi is opened again. */
    fun dropWifi(p: Peer, why: String) {
        val w = p.wifi ?: return
        NovaLog.warn("WIFI", "Wi-Fi path to ${p.name} dropped: $why; Nova opens Wi-Fi again by itself (internet and files use Wi-Fi only)")
        wifiLostAt[p.addr] = SystemClock.elapsedRealtime()
        p.wifi = null
        try { w.sock.close() } catch (_: Throwable) {}
        tryWifi(sharePeers.firstOrNull { it.addr == p.addr } ?: p)
        keepWifi(p)
    }

    /** Build 182: waits for a Wi-Fi path (trying to open one every 2 s). Internet and files use Wi-Fi only: there is no Bluetooth fallback. */
    fun awaitWifi(p: Peer, sec: Int): Boolean {
        var n = 0
        while (p.wifi == null && n < sec * 4) { if (n % 8 == 0) tryWifi(p); try { Thread.sleep(250) } catch (_: Throwable) {}; n++ }
        return p.wifi != null
    }

    /** Build 182: after a Wi-Fi path ended, it is opened again every 3 s for up to 5 minutes. */
    private fun keepWifi(p: Peer) {
        if (!p.keeping.compareAndSet(false, true)) return
        thread(name = "nova-wifi-keep") {
            try {
                var n = 0
                while (n < 100 && p.wifi == null) {
                    try { Thread.sleep(3000) } catch (_: Throwable) {}
                    n++
                    val cx = ctx ?: break
                    if (!Prefs.ftWifi(cx) || !Prefs.linkData(cx)) break
                    val q = sharePeers.firstOrNull { it.addr == p.addr } ?: p
                    if (q.wifi != null) break
                    if (sharePeers.any { it.addr == p.addr } || wifiOnly.contains(p)) tryWifi(q)
                }
            } finally {
                if (p.wifi == null) wifiOnly.remove(p)
                p.keeping.set(false)
            }
        }
    }

    /** Build 162: before a send: if there is no Wi-Fi path yet, open one now (either phone may open it). */
    fun tryWifi(p: Peer) {
        if (p.wifi != null || wifiOnly.any { it.addr == p.addr && it.wifi != null }) return
        val cx = ctx ?: return
        if (!Prefs.ftWifi(cx) || !Prefs.linkData(cx)) return
        p.wfTry = 0L
        p.wfForce = true
        if (p.wfIps.isEmpty()) { try { sendTo(p, WifiLink.advert()) } catch (_: Throwable) {} }
        maybeWifi(p)
    }
    fun myDeviceName(): String = myName()

    /** Writes one line to one phone, encrypted when the link is a code link. False when the link is gone. */
    fun sendTo(p: Peer, j: JSONObject): Boolean {
        val w = p.wifi
        val isData = j.has("ft") || j.has("ish") || j.has("mp")
        val ctl = isData && FileTransfer.btAllowed(j)   // build 211: small trip and route files also go over Bluetooth
        if (isData && !ctl && ctx?.let { Prefs.linkData(it) } == false) return false   // build 201: Link panel, data off
        if (isData && p.key == null) return false
        if (isData && w == null && !ctl) return false   // build 182: internet and big files travel over Wi-Fi only, never over Bluetooth
        if (w != null && isData && p.key != null) {
            try {
                val d = (encrypt(p.key, j.toString()) + "\n").toByteArray()
                w.lock.lock()
                try { w.sock.getOutputStream().write(d); w.sock.getOutputStream().flush() } finally { w.lock.unlock() }
                lastSentAt = SystemClock.elapsedRealtime()
                return true
            } catch (e: Throwable) {
                NovaLog.warn("WIFI", "Wi-Fi path to ${p.name} failed (${e.message}): Nova opens Wi-Fi again by itself")
                p.wifi = null; try { w.sock.close() } catch (_: Throwable) {}
                wifiLostAt[p.addr] = SystemClock.elapsedRealtime()
                try { tryWifi(p) } catch (_: Throwable) {}
                keepWifi(p)
                return false
            }
        }
        return try {
            val plain = j.toString()
            val data = ((if (p.key != null) encrypt(p.key, plain) else plain) + "\n").toByteArray()
            p.wlock.lock()
            try { p.sock.outputStream.write(data); p.sock.outputStream.flush() } finally { p.wlock.unlock() }
            lastSentAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Throwable) { peers.remove(p); sharePeers.remove(p); try { p.sock.close() } catch (_: Throwable) {}; false }
    }

    /** Build 213: the encrypted GPS links (Bluetooth) that small services run on. */
    fun btPeers(): List<Peer> = peers.filter { it.key != null }

    /** True when the other phone sent its satellite data in the last 5 s. */
    fun remoteFresh(): Boolean = peers.isNotEmpty() && SystemClock.elapsedRealtime() - remote.at < 5000 && remote.at != 0L

    fun hasPermission(c: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun hasScanPermission(c: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun adapter(c: Context): BluetoothAdapter? = try { (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter } catch (_: Throwable) { null }


    /** Instructions between linked devices: the handler runs them (set by the main screen), the ack handler shows the answers. */
    @Volatile var commandHandler: ((JSONObject, String) -> Unit)? = null
    @Volatile var ackHandler: ((JSONObject) -> Unit)? = null

    fun sendCommand(j: JSONObject): Boolean {
        if (peers.isEmpty()) return false
        broadcast(j)
        return true
    }

    fun ack(cid: String, st: String, pct: Int = 0, msg: String = "") {
        if (peers.isEmpty()) return
        broadcast(JSONObject().put("ack", cid).put("st", st).put("p", pct).put("msg", msg))
    }

    fun myName(): String = try {
        android.provider.Settings.Global.getString(ctx!!.contentResolver, "device_name") ?: Build.MODEL
    } catch (_: Throwable) { Build.MODEL }

    /** Bonded (paired) phones the person can join. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(c: Context): List<Pair<String, String>> = try {
        if (!hasPermission(c)) emptyList() else adapter(c)?.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address }
    } catch (_: Throwable) { emptyList() }

    /** Ask the search to run now instead of waiting for the next try. */
    // ---- Build 118: Nova Share link. A second Bluetooth connection per phone, with its own service, opened only when Nova Share
    // is switched on or asked for. It is proved with the room key (members only) and carries files and internet, never GPS.
    private val ID_S: UUID = UUID.fromString("7f2c9b14-5a3d-4e86-b0c1-93d8e4a62f57")
    @Volatile private var shareAskUntil = 0L
    private val shareNext = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val shareFails = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val shareConnecting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var shareUnwantedSince = 0L
    @Volatile private var shareLastKeep = 0L

    /** Called when the user asks for a Nova Share connection (Connect now, Start): opens it for 2 minutes. */
    fun shareWake() { shareAskUntil = SystemClock.elapsedRealtime() + 120_000L; shareNext.clear(); shareFails.clear(); wakeSem.release() }

    private fun shareWanted(c: Context): Boolean =
        Prefs.ftOn(c) || Prefs.netShareOn(c) || Prefs.vpnServe(c) || SystemClock.elapsedRealtime() < shareAskUntil

    private fun shareTick(now: Long) {
        val c = ctx ?: return
        if (sharePeers.isEmpty()) return
        if (now - shareLastKeep > 4000) { shareLastKeep = now; for (p in sharePeers) sendTo(p, JSONObject().put("sk", 1).put("id", myId)) }
        for (p in sharePeers) if (now - p.lastRx > 15_000) {
            NovaLog.warn("SHARE", "No data from ${p.name} for 15 s: Nova Share link closed")
            try { p.sock.close() } catch (_: Throwable) {}
        }
        if (shareWanted(c)) shareUnwantedSince = 0L
        else {
            if (shareUnwantedSince == 0L) shareUnwantedSince = now
            else if (now - shareUnwantedSince > 60_000L) { sharePeers.forEach { try { it.sock.close() } catch (_: Throwable) {} }; shareUnwantedSince = 0L }
        }
    }

    @SuppressLint("MissingPermission")
    private fun shareLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            val c = ctx ?: return
            val room = Room.get(c)
            if (room != null && shareWanted(c)) {
                val now = SystemClock.elapsedRealtime()
                for (m in room.members) {
                    if (g != gen) return
                    if (sharePeers.any { it.addr == m.addr }) { shareFails.remove(m.addr); continue }
                    if ((shareNext[m.addr] ?: 0L) > now) continue
                    if (LinkedPhones.get(c, m.addr)?.trusted != true) continue
                    if (!shareConnecting.add(m.addr)) continue
                    thread {
                        try {
                            val err = connectShare(ad, ad.getRemoteDevice(m.addr), room.key, g)
                            if (err == null) { shareFails.remove(m.addr); shareNext.remove(m.addr) }
                            else {
                                val n = (shareFails[m.addr] ?: 0) + 1
                                shareFails[m.addr] = n
                                shareNext[m.addr] = SystemClock.elapsedRealtime() + minOf(30_000L, 2_000L shl minOf(n, 4))
                            }
                        } catch (_: Throwable) { shareNext[m.addr] = SystemClock.elapsedRealtime() + 10_000L }
                        finally { shareConnecting.remove(m.addr) }
                    }
                }
            }
            try { wakeSem.tryAcquire(2, TimeUnit.SECONDS) } catch (_: Throwable) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectShare(ad: BluetoothAdapter, dev: BluetoothDevice, secret: ByteArray, g: Int): String? {
        var s: BluetoothSocket? = null
        try {
            try { ad.cancelDiscovery() } catch (_: Throwable) {}
            s = dev.createInsecureRfcommSocketToServiceRecord(ID_S)
            s.connect()
            val sock = s
            val killer = Runnable { try { sock.close() } catch (_: Throwable) {} }
            handler.postDelayed(killer, 7000)
            val rd = BufferedReader(InputStreamReader(sock.inputStream))
            val ch = JSONObject(rd.readLine() ?: return "no answer").getString("ch")
            sock.outputStream.write((JSONObject().put("rs", hex(hmac(secret, ch.toByteArray()))).toString() + "\n").toByteArray()); sock.outputStream.flush()
            val ok = JSONObject(rd.readLine() ?: return "refused")
            handler.removeCallbacks(killer)
            if (!ok.has("ok")) { try { sock.close() } catch (_: Throwable) {}; return "refused" }
            shareAdopt(sock, true, g, sessionKey(secret, ch), rd)
            return null
        } catch (e: Throwable) {
            try { s?.close() } catch (_: Throwable) {}
            return e.message ?: "no answer"
        }
    }

    @SuppressLint("MissingPermission")
    private fun shareHostLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            try {
                val srv = ad.listenUsingInsecureRfcommWithServiceRecord("NovaShare", ID_S)
                while (g == gen) { val s = srv.accept(); thread { acceptShare(s, g) } }
            } catch (e: Throwable) {
                if (g != gen) return
                try { Thread.sleep(2000) } catch (_: Throwable) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptShare(s: BluetoothSocket, g: Int) {
        val c = ctx ?: return
        val killer = Runnable { try { s.close() } catch (_: Throwable) {} }
        handler.postDelayed(killer, 7000)
        try {
            val room = Room.get(c) ?: throw Exception("no room")
            val ch = hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
            s.outputStream.write((JSONObject().put("ch", ch).toString() + "\n").toByteArray()); s.outputStream.flush()
            val rd = BufferedReader(InputStreamReader(s.inputStream))
            val rs = JSONObject(rd.readLine() ?: throw Exception("closed")).getString("rs")
            val addr = s.remoteDevice.address
            if (!MessageDigest.isEqual(hmac(room.key, ch.toByteArray()), unhex(rs)) || !Room.isMember(c, addr)) {
                NovaLog.warn("SHARE", "A Nova Share connection was refused (not a phone of the room)"); s.close(); return
            }
            if (!shareWanted(c)) { NovaLog.info("SHARE", "A Nova Share connection was refused: Nova Share is off on this phone"); s.close(); return }
            s.outputStream.write((JSONObject().put("ok", 1).toString() + "\n").toByteArray()); s.outputStream.flush()
            handler.removeCallbacks(killer)
            shareAdopt(s, false, g, sessionKey(room.key, ch), rd)
        } catch (e: Throwable) { try { s.close() } catch (_: Throwable) {} }
    }

    @SuppressLint("MissingPermission")
    private fun shareAdopt(s: BluetoothSocket, outbound: Boolean, g: Int, key: ByteArray, reader: BufferedReader) {
        val name = try { s.remoteDevice.name ?: s.remoteDevice.address } catch (_: Throwable) { "phone" }
        val addr = try { s.remoteDevice.address } catch (_: Throwable) { "" }
        val p = Peer(s, name, addr, outbound, key)
        p.share = true; p.room = true
        p.lastRx = SystemClock.elapsedRealtime()
        sharePeers.add(p)
        NovaLog.info("SHARE", "Nova Share link to $name open (${if (outbound) "this phone connected" else "the other phone connected"}, encrypted)")
        thread {
            try {
                sendTo(p, JSONObject().put("sk", 1).put("id", myId))
                if (ctx?.let { (Prefs.ftOn(it) || Prefs.netShareOn(it) || Prefs.vpnServe(it)) && Prefs.ftWifi(it) } == true) sendTo(p, WifiLink.advert())
                while (g == gen) {
                    var line = reader.readLine() ?: break
                    if (!line.startsWith("E:")) continue
                    line = decrypt(key, line) ?: continue
                    receive(line, p)
                }
            } catch (e: Throwable) {
                if (g == gen) NovaLog.warn("SHARE", "Nova Share link to $name ended: ${e.message}")
            } finally {
                sharePeers.remove(p)
                try { s.close() } catch (_: Throwable) {}
                // build 162: the Wi-Fi path does not depend on Bluetooth: it stays open and files keep going over it
                if (p.wifi != null) { wifiOnly.add(p); NovaLog.info("WIFI", "Bluetooth to $name ended: the Wi-Fi path stays in use") }
            }
        }
    }

    private fun receiveShare(j: JSONObject, p: Peer) {
        val cx = ctx ?: return
        if (j.has("ft")) { FileTransfer.onLine(cx, j, p); return }
        if (j.has("ish")) { NetShare.onLine(cx, j, p); return }
        if (j.has("mp")) { MapShare.onLine(cx, j, p); return }
        if (j.has("wf")) {
            val a = j.optJSONArray("ips")
            p.wfIps = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
            p.wfPort = j.optInt("port", 0)
            if (Prefs.ftWifi(cx) && FileTransfer.linkAllowed(cx, p)) maybeWifi(p)
            return
        }
        if (j.has("sk")) {
            if (j.has("id") && p.rid == 0L) {
                p.rid = j.getLong("id")
                val same = sharePeers.filter { it.addr == p.addr }
                if (same.size > 1) {
                    val keepOutbound = myId < p.rid
                    for (q in same) if (q.outbound != keepOutbound) { try { q.sock.close() } catch (_: Throwable) {} }
                }
            }
        }
    }

    // ---- Build 116: room lines
    @Volatile private var joinUntil = 0L
    @Volatile var nameChanged = false

    /** Owner: the keys go to every room phone (encrypted room link). */
    fun sendKeysToRoom(c: Context) {
        val j = KeyGuard.keysLine(c) ?: return
        for (p in peers) if (p.room && p.key != null) sendTo(p, j)
    }

    /** Build 122: owner sends the connector token and the 9.0 default to every room phone. */
    @Volatile private var lastTokHash = ""
    fun tokenLine(c: Context): JSONObject? {
        val r = Room.get(c) ?: return null
        if (!r.mine) return null
        val t = Prefs.relayToken(c)
        if (t.isEmpty() || Prefs.relayShared(c)) return null
        return JSONObject().put("rm", "rtok").put("id", r.id).put("t", t).put("c9", if (Prefs.roomConnectorDefault(c)) 1 else 0)
    }
    fun sendTokenToRoom(c: Context) {
        val j = tokenLine(c) ?: return
        for (p in peers) if (p.room && p.key != null) sendTo(p, j)
    }
    fun tokenIfChanged(c: Context) {
        val j = tokenLine(c) ?: return
        val h = KeyGuard.id(j.toString())
        if (h == lastTokHash) return
        lastTokHash = h
        sendTokenToRoom(c)
    }

    /** Sends the new room name (with its time) to every room phone. */
    fun broadcastName(c: Context) {
        val r = Room.get(c) ?: return
        val j = JSONObject().put("rm", "nm").put("id", r.id).put("nm", r.name).put("nt", r.nameAt)
        for (p in peers) if (p.room && p.key != null) sendTo(p, j)
    }

    /** Owner: removes a phone, tells it, then gives every other phone the new key. */
    fun removeFromRoom(c: Context, addr: String) {
        val r = Room.get(c) ?: return
        if (!r.mine) return
        val id = r.id
        peers.firstOrNull { it.addr == addr && it.room && it.key != null }?.let { sendTo(it, JSONObject().put("rm", "kick").put("id", id)) }
        Thread.sleep(300)
        peers.filter { it.addr == addr }.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        Room.removeMember(c, addr) ?: return
        sendRekeys(c)
    }

    private fun rekeyLine(c: Context, toAddr: String): JSONObject? {
        val r = Room.get(c) ?: return null
        return JSONObject().put("rm", "rekey").put("id", r.id).put("k", Room.inviteLine(r, toAddr).getString("k")).put("mem", Room.memberArray(r, toAddr))
    }

    private fun sendRekeys(c: Context) {
        for (p in peers) if (p.room && p.key != null) rekeyLine(c, p.addr)?.let { sendTo(p, it) }
    }

    /** The phone that showed the code (or numbers): gives the fresh phone the room, then tells the other members. */
    fun sendInvite(c: Context, addr: String) {
        val p = peers.firstOrNull { it.addr == addr && it.key != null } ?: return
        val r = Room.ensure(c)
        if (!sendTo(p, Room.inviteLine(r, p.addr))) return
        p.room = true
        Room.addMember(c, p.addr, p.name)
        val add = JSONObject().put("rm", "add").put("id", r.id).put("mem", JSONArray().put(JSONObject().put("a", p.addr).put("n", p.name)))
        for (q in peers) if (q !== p && q.room && q.key != null) sendTo(q, add)
        NovaLog.info("ROOM", "${p.name} was invited to the room ${r.name}")
        handler.post { try { android.widget.Toast.makeText(c, T.t("Added to the room") + ": " + p.name, android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
    }

    private fun sendMembers(p: Peer) {
        val c = ctx ?: return
        val r = Room.get(c) ?: return
        sendTo(p, JSONObject().put("rm", "mem").put("id", r.id).put("nm", r.name).put("nt", r.nameAt).put("mem", Room.memberArray(r, p.addr)))
    }

    private fun roomLine(j: JSONObject, p: Peer) {
        val c = ctx ?: return
        if (p.key == null) return
        when (j.optString("rm")) {
            "inv" -> if (!p.room && SystemClock.elapsedRealtime() < joinUntil) {
                joinUntil = 0L
                if (Room.acceptInvite(c, j, p)) {
                    p.room = true
                    handler.post { try { android.widget.Toast.makeText(c, T.t("Joined the room") + ": " + j.optString("nm"), android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
                    wake()
                }
            }
            "lreq" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.owner == p.addr) sendTo(p, JSONObject().put("rm", "lrep").put("b", LinkLog.pack(LinkLog.reportText(c))))
            }
            "lrep" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.mine) LinkLog.putReport(p.addr, p.name, LinkLog.unpack(j.optString("b")))
            }
            "add", "mem" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id != j.optString("id")) return
                Room.addMember(c, p.addr, p.name)
                Room.merge(c, j.optJSONArray("mem"))
                if (j.has("nm") && Room.applyName(c, j.optString("nm"), j.optLong("nt", 0L))) nameChanged = true
                wake()
            }
            "nm" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id == j.optString("id") && Room.applyName(c, j.optString("nm"), j.optLong("nt", 0L))) {
                    nameChanged = true
                    for (q in peers) if (q !== p && q.room && q.key != null) sendTo(q, j)
                }
            }
            "kick" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id == j.optString("id") && r.owner == p.addr) { NovaLog.warn("ROOM", "The owner removed this phone from the room"); Room.leave(c); handler.post { try { android.widget.Toast.makeText(c, T.t("You were removed from the room"), android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} } }
            }
            "keys" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id == j.optString("id") && r.owner == p.addr && !r.mine) KeyGuard.applyShared(c, j)
            }
            "rtok" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id == j.optString("id") && r.owner == p.addr && !r.mine) {
                    val t = j.optString("t")
                    if (t.isNotBlank() && (Prefs.relayToken(c).isEmpty() || Prefs.relayShared(c))) {
                        if (Prefs.relayToken(c) != t) { Prefs.setRelayToken(c, t); NovaLog.info("RELAY", "Connector token received from the room owner") }
                        Prefs.setRelayShared(c, true)
                    }
                    val c9 = j.optInt("c9", 0)
                    if (c9 != Prefs.roomC9Applied(c)) { Prefs.setRoomC9Applied(c, c9); Prefs.setConnectorOn(c, c9 == 1); NovaLog.info("RELAY", "Room default for the connector switch 20.0: " + (if (c9 == 1) "on" else "off")) }
                }
            }
            "rekey" -> if (p.room || true) {
                if (Room.applyRekey(c, j, p.addr)) { wake() }
            }
            "close" -> if (p.room) {
                val r = Room.get(c) ?: return
                if (r.id == j.optString("id") && r.owner == p.addr) { NovaLog.warn("ROOM", "${p.name} closed the room"); Room.leave(c) }
            }
        }
    }

    /** Tells every member that the room is closed, then leaves it. */
    fun closeRoomForAll(c: Context) {
        val r = Room.get(c) ?: return
        val j = JSONObject().put("rm", "close").put("id", r.id)
        for (p in peers) if (p.room && p.key != null) sendTo(p, j)
        Thread.sleep(300)
        Room.leave(c)
    }

    /** One line per room member for the Room page. */
    class MemberState(val name: String, val addr: String, val connected: Boolean, val path: String, val ageMs: Long, val used: Int, val seen: Int, val acc: Float, val spd: Float, val src: String, val fixAge: Double, val delayMs: Int, val build: String)

    fun roomState(c: Context): List<MemberState> {
        val r = Room.get(c) ?: return emptyList()
        val now = SystemClock.elapsedRealtime()
        return r.members.map { m ->
            val p = peers.firstOrNull { it.addr == m.addr && it.key != null }
            val rm = remotes[m.addr] ?: remotes.values.firstOrNull { it.name == m.name }
            val age = if (rm == null || rm.at == 0L) -1L else now - rm.at
            MemberState(rm?.name?.ifEmpty { m.name } ?: m.name.ifEmpty { m.addr }, m.addr, p != null, if (p == null) "" else pathOf(p), age,
                rm?.used ?: 0, rm?.seen ?: 0, rm?.acc ?: -1f, rm?.spd ?: -1f, rm?.src ?: "", rm?.age ?: -1.0, rm?.delayMs ?: -1, p?.bld ?: "")
        }
    }

    /** Build 164: the owner asks every connected room phone for its link log (the answers arrive as "lrep" lines). */
    fun requestLinkReports(c: Context) {
        val r = Room.get(c) ?: return
        if (!r.mine) return
        for (p in peers.toList()) if (p.room && p.key != null && r.members.any { it.addr == p.addr }) sendTo(p, JSONObject().put("rm", "lreq"))
    }

    private var lastWakeClear = 0L
    /** Build 189: a wake-up cleared the Bluetooth backoff every time, so a missing phone was tried again and again (it slows the Wi-Fi of a box). Now it clears it at most every 3 minutes. */
    fun wake() { val t = SystemClock.elapsedRealtime(); if (t - lastWakeClear > 180_000L) { lastWakeClear = t; nextTry.clear(); fails.clear() }; wakeSem.release() }
    private fun wakeNow() { lastWakeClear = SystemClock.elapsedRealtime(); nextTry.clear(); fails.clear(); wakeSem.release() }

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> { NovaLog.info("CARLINK", "Android reports a phone link: searching now"); wakeNow() }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED ->
                    if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED) { NovaLog.info("CARLINK", "A phone was paired"); wakeNow() }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)
                    if (st == BluetoothAdapter.STATE_ON) { NovaLog.info("CARLINK", "Bluetooth is on again"); handler.postDelayed({ if (Prefs.carLinkOn(c)) start(c) }, 1500) }
                    if (st == BluetoothAdapter.STATE_OFF) { halt(); status = "Bluetooth is off. Switch it on." }
                }
            }
        }
    }

    fun start(c: Context) {
        stop()
        ctx = c.applicationContext
        val cx = ctx!!
        if (!Prefs.carLinkOn(cx)) { status = "Off"; return }
        if (Recovery.safe(cx)) { status = "Safe mode: the link is off"; return }
        beat = 0L
        try { NearbyNova.start(cx) } catch (_: Throwable) {}
        val ad = adapter(cx)
        if (ad == null) { status = "This phone has no Bluetooth."; return }
        if (!hasPermission(cx)) { status = "Bluetooth permission is needed (tap to allow)."; return }
        try {
            val f = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED); addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) cx.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED) else cx.registerReceiver(receiver, f)
            receiverOn = true
        } catch (_: Throwable) {}
        if (!ad.isEnabled) { status = "Bluetooth is off. Switch it on."; return }
        val role = "room"
        val g = ++gen
        remote = Remote()
        thread { qrHostLoop(ad, g) }
        thread { connectLoop(ad, g) }
        thread { shareHostLoop(ad, g) }
        thread { shareLoop(ad, g) }
        thread { watchdog(g) }
        FileTransfer.start(cx)
        refreshStatus()
        try { androidx.core.content.ContextCompat.startForegroundService(cx, Intent(cx, CarLinkService::class.java)) } catch (e: Throwable) { NovaLog.warn("CARLINK", "Background notification not started: ${e.message}") }
        NovaLog.info("CARLINK", "Started, role $role")
    }

    /** Closes the links and the search, keeps the Bluetooth listener (used when Bluetooth goes off). */
    private fun halt() {
        gen++
        try { server?.close() } catch (_: Throwable) {}
        server = null
        peers.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        peers.clear()
        sharePeers.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        sharePeers.clear()
        wake()
    }

    fun stop() {
        try { NearbyNova.stop() } catch (_: Throwable) {}
        FileTransfer.stop()
        WifiLink.stop()
        halt()
        if (receiverOn) { try { ctx?.unregisterReceiver(receiver) } catch (_: Throwable) {}; receiverOn = false }
        try { ctx?.stopService(Intent(ctx, CarLinkService::class.java)) } catch (_: Throwable) {}
        remote = Remote()
        status = "Off"
    }

    private fun refreshStatus() {
        val c = ctx ?: return
        val room = Room.get(c)
        status = when {
            peers.isNotEmpty() -> "Connected to " + peers.joinToString(", ") { it.name }
            room == null -> "No room yet. Create a room or join one (14.22)."
            else -> "Searching for the room phones…" + (if (lastError.isNotEmpty()) " ($lastError)" else "")
        }
    }

    @SuppressLint("MissingPermission")
    private fun hostLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            try {
                val srv = ad.listenUsingRfcommWithServiceRecord("NovaCarLink", ID)
                server = srv
                while (g == gen) {
                    val s = srv.accept()
                    adopt(s, false, g)
                }
            } catch (e: Throwable) {
                if (g != gen) return
                NovaLog.warn("CARLINK", "Waiting loop: ${e.message}")
                try { Thread.sleep(2000) } catch (_: Throwable) {}
            }
        }
    }

    /** Phones to try, best first: the last one that worked, the chosen one, then every paired phone. */
    @SuppressLint("MissingPermission")
    private fun candidates(ad: BluetoothAdapter, role: String): List<BluetoothDevice> {
        val c = ctx ?: return emptyList()
        val out = LinkedHashMap<String, BluetoothDevice>()
        try {
            known(c).forEach { k -> out[k.addr] = ad.getRemoteDevice(k.addr) }
            if (role == "join") {
                val a = Prefs.carLinkAddr(c)
                if (a.isNotEmpty()) out[a] = ad.getRemoteDevice(a)
            } else {
                val bonded = ad.bondedDevices.orEmpty()
                val last = Prefs.carLinkLast(c); val chosen = Prefs.carLinkAddr(c)
                for (a in listOf(last, chosen)) if (a.isNotEmpty()) bonded.firstOrNull { it.address == a }?.let { out[a] = it }
                for (d in bonded) {
                    val major = d.bluetoothClass?.majorDeviceClass
                    if (major == null || major == BluetoothClass.Device.Major.PHONE || major == BluetoothClass.Device.Major.UNCATEGORIZED) out.putIfAbsent(d.address, d)
                }
            }
        } catch (_: Throwable) {}
        return out.values.toList()
    }

    private val connecting = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val nextTry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val fails = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Build 116: one connection attempt per remembered phone, in parallel, each with its own growing pause after a failure (2 s up to 30 s). */
    @SuppressLint("MissingPermission")
    private fun connectLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            val c = ctx ?: return
            val now = SystemClock.elapsedRealtime()
            beat = now
            for (k in known(c)) {
                if (g != gen) return
                if (peers.any { it.addr == k.addr && it.key != null }) { fails.remove(k.addr); continue }
                if ((nextTry[k.addr] ?: 0L) > now) continue
                if (!connecting.add(k.addr)) continue
                thread {
                    try {
                        val dev = ad.getRemoteDevice(k.addr)
                        val err = connectQr(ad, dev, k.secret, g)
                        LinkStats.noteBt(err == null)
                        if (err == null) { Prefs.setCarLinkLast(c, k.addr); fails.remove(k.addr); nextTry.remove(k.addr) }
                        else {
                            lastError = err
                            val n = (fails[k.addr] ?: 0) + 1
                            fails[k.addr] = n
                            nextTry[k.addr] = SystemClock.elapsedRealtime() + (if (n <= 2) 2_000L shl n else if (n <= 12) 15_000L else if (n <= 30) 30_000L else 60_000L)   // build 211: a lost link is looked for again every 15 to 30 s, not every 5 to 15 minutes
                        }
                    } catch (e: Throwable) {
                        nextTry[k.addr] = SystemClock.elapsedRealtime() + 10_000L
                    } finally { connecting.remove(k.addr); if (g == gen) refreshStatus() }
                }
            }
            try { wakeSem.tryAcquire(2, TimeUnit.SECONDS) } catch (_: Throwable) {}
            wakeSem.drainPermits()
        }
    }

    /** Takes a connected socket: starts reading it in its own thread. */
    @SuppressLint("MissingPermission")
    private fun adopt(s: BluetoothSocket, outbound: Boolean, g: Int, key: ByteArray? = null, reader: BufferedReader? = null, room: Boolean = false) {
        if (key == null) { NovaLog.warn("CARLINK", "A plain Bluetooth link was refused: Car link uses the room (encrypted) link only"); try { s.close() } catch (_: Throwable) {}; return }
        val name = try { s.remoteDevice.name ?: s.remoteDevice.address } catch (_: Throwable) { "phone" }
        val addr = try { s.remoteDevice.address } catch (_: Throwable) { "" }
        val cx = ctx
        if (cx != null) {
            if (key != null && addr == LinkedPhones.freshAddr) { LinkedPhones.freshAddr = ""; LinkedPhones.get(cx, addr)?.let { it.lastAt = System.currentTimeMillis(); LinkedPhones.save(cx, it) } }
            if (LinkedPhones.expired(cx, addr)) {
                NovaLog.warn("CARLINK", "$name refused: not used for 90 days. Link it again by code (Settings 14.6 and 14.7), or mark it Permanent in Linked phones.")
                try { s.close() } catch (_: Throwable) {}
                return
            }
            if (key == null && Prefs.carSecureOnly(cx) && !LinkedPhones.allowedPaired(cx, addr)) {
                NovaLog.warn("CARLINK", "$name refused: Secure links only is on and this phone has no code link (allow it in Linked phones, or link it by code).")
                try { s.close() } catch (_: Throwable) {}
                return
            }
            val isNew = LinkedPhones.touch(cx, addr, name, if (key != null) "code" else "paired")
            if (isNew) {
                NovaLog.warn("CARLINK", "New phone linked: $name (${if (key != null) "by code, encrypted" else "paired, not encrypted by Nova"})")
                handler.post { try { android.widget.Toast.makeText(cx, T.t("New phone linked") + ": " + name, android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
            }
        }
        val p = Peer(s, name, addr, outbound, key)
        lostAt = 0L
        if (key == null && addr.isNotEmpty() && peers.any { it.addr == addr && it.key != null }) {
            NovaLog.info("CARLINK", "Plain link from $name closed: the encrypted code link is already open")
            try { s.close() } catch (_: Throwable) {}
            return
        }
        p.room = room
        peers.add(p)
        if (key != null && addr.isNotEmpty()) peers.filter { it !== p && it.addr == addr && it.key == null }.forEach {
            NovaLog.info("CARLINK", "Plain link to $name replaced by the encrypted code link")
            try { it.sock.close() } catch (_: Throwable) {}
        }
        lastError = ""
        refreshStatus()
        NovaLog.info("CARLINK", "Connected to $name (${if (outbound) "this phone connected" else "the other phone connected"}${if (key != null) ", encrypted code link" else ""})")
        thread {
            try {
                broadcast(buildLine(null, false))
                if (p.room) { sendMembers(p); ctx?.let { cx9 -> KeyGuard.keysLine(cx9)?.let { sendTo(p, it) }; tokenLine(cx9)?.let { sendTo(p, it) } } }
                val rd = reader ?: BufferedReader(InputStreamReader(s.inputStream))
                while (g == gen) {
                    var line = rd.readLine() ?: break
                    if (key != null) {
                        if (!line.startsWith("E:")) continue          // a code link accepts only encrypted lines
                        line = decrypt(key, line) ?: run { NovaLog.warn("CARLINK", "An encrypted line could not be read"); null } ?: continue
                    }
                    receive(line, p)
                }
            } catch (e: Throwable) {
                if (g == gen) {
                    val m = e.message ?: ""
                    val hint = if (m.contains("closed", true) || m.contains("-1") || m.contains("timeout", true) || m.contains("reset", true)) " (the other phone is probably out of Bluetooth range, or Bluetooth or Nova was closed there)" else ""
                    NovaLog.warn("CARLINK", "Link to $name ended: $m$hint")
                }
            } finally {
                peers.remove(p)
                try { s.close() } catch (_: Throwable) {}
                if (peers.isEmpty()) remote = Remote()
                if (g == gen && peers.none { it.key != null } && lostAt == 0L) { lostAt = SystemClock.elapsedRealtime(); NovaLog.info("LINK", "Link to $name lost: searching again (first try in 1.5 s)") }
                if (g == gen) {
                    // build 211: after a lost link the first new try comes after 1.5 s (the watchdog keeps the link alive)
                    if (addr.isNotEmpty()) { fails.remove(addr); nextTry[addr] = SystemClock.elapsedRealtime() + 1500L }
                    refreshStatus(); wake()
                }
            }
        }
    }

    /** Every second: closes a link that has gone quiet for 4 s, sends a status line if no fix went out, asks for a delay check. */
    private fun watchdog(g: Int) {
        var n = 0
        while (g == gen) {
            try { Thread.sleep(1000) } catch (_: Throwable) {}
            if (g != gen) return
            val now = SystemClock.elapsedRealtime()
            for (p in peers) {
                if (p.v2 && now - p.lastRx > 4000) {
                    NovaLog.warn("CARLINK", "No data from ${p.name} for 4 s: closing the link and searching again")
                    try { p.sock.close() } catch (_: Throwable) {}
                }
            }
            n++
            if (n % 10 == 2) {
                val cx = ctx
                if (cx != null && (Prefs.ftOn(cx) || Prefs.netShareOn(cx) || Prefs.vpnServe(cx)) && Prefs.ftWifi(cx)) for (p in sharePeers) if (p.key != null && FileTransfer.linkAllowed(cx, p)) sendTo(p, WifiLink.advert())
            }
            shareTick(now)
            if (n % 5 == 0) pingDue = true
            if (peers.isNotEmpty() && now - lastSentAt > 900) broadcast(buildLine(null, false))
        }
    }

    /** Two links to the same phone (both connected at once): keep the one started by the phone with the lower number. */
    private fun resolveDuplicates(p: Peer) {
        if (p.rid == 0L) return
        val same = peers.filter { it.addr == p.addr }
        if (same.size < 2) return
        val keepOutbound = myId < p.rid
        for (q in same) if (q.outbound != keepOutbound) {
            NovaLog.info("CARLINK", "Two links to ${p.name}: closing one")
            try { q.sock.close() } catch (_: Throwable) {}
        }
    }

    private fun receive(line: String, p: Peer, viaWifi: Boolean = false) {
        try {
            val j = JSONObject(line)
            val now = SystemClock.elapsedRealtime()
            p.lastRx = now
            if (p.share) {
                val ctl = j.has("ft") && FileTransfer.btAllowed(j)   // build 211: small trip and route files are accepted over Bluetooth too
                if (!viaWifi && !ctl && (j.has("ft") || j.has("ish") || j.has("mp"))) return   // build 182: data lines are accepted over Wi-Fi only
                if (!ctl && (j.has("ft") || j.has("ish") || j.has("mp")) && ctx?.let { Prefs.linkData(it) } == false) return   // build 201: data off
                receiveShare(j, p); return
            }
            if (j.has("rm")) { roomLine(j, p); return }
            if (j.has("bt")) { if (p.key != null) ctx?.let { BtService.onLine(it, j, p) }; return }   // build 213: small services over Bluetooth
            if (j.has("ft") || j.has("ish") || j.has("wf")) return   // Build 118: files and internet use the Nova Share link only
            if (j.has("cmd")) {
                val cx = ctx
                if (cx != null && !LinkedPhones.commandsOk(cx, p.addr)) {
                    NovaLog.warn("CARLINK", "Command from ${p.name} refused (commands are off for this phone or on this device)")
                    ack(j.optString("cid"), "no", 0, "Commands are switched off on ${myName()}.")
                    return
                }
                val h = commandHandler
                if (h != null) h(j, p.name) else ack(j.optString("cid"), "fail", 0, "Nova is not open on ${myName()}.")
                return
            }
            if (j.has("ack")) { ackHandler?.invoke(j); return }
            if (j.has("bld")) p.bld = j.optString("bld")
            if (j.has("lt")) p.lite = j.optBoolean("lt")
            if (j.has("id") && p.rid == 0L) { p.rid = j.getLong("id"); resolveDuplicates(p) }
            if (j.has("hb")) p.v2 = true
            val r = remoteFor(p.addr.ifEmpty { p.name }, p.name)
            remote = r
            if (j.has("pong")) { r.delayMs = ((now - j.getLong("pong")) / 2).toInt().coerceAtLeast(0); return }
            if (j.has("ping")) { val pg = j.getLong("ping"); broadcast(JSONObject().put("pong", pg).put("id", myId).put("hb", 1)) }
            if (j.has("hb")) {
                r.newVersion = true
                r.name = j.optString("nm", p.name).ifEmpty { p.name }
                r.seen = j.optInt("seen", 0); r.used = j.optInt("sat", 0)
                r.acc = j.optDouble("acc", -1.0).toFloat(); r.spd = j.optDouble("spd", -1.0).toFloat()
                r.src = j.optString("rsrc", ""); r.age = j.optDouble("age", -1.0)
                if (j.has("wsen")) r.wantAt = now
                j.optJSONObject("sf")?.let { sf -> SensorFusion.setRemote(r.name, sf.optDouble("h", Double.NaN), sf.optBoolean("ok", false), sf.optDouble("p", Double.NaN), sf.optString("tr", ""), sf.optDouble("yr", Double.NaN)) }
                j.optString("sen", "").let { sv -> if (sv.isNotEmpty()) { r.sen = PhoneSensors.fromCar(sv); r.senAt = now } }
                val arr = j.optJSONArray("sys")
                r.sys = if (arr == null) null else (0 until arr.length()).map {
                    val a = arr.getJSONArray(it)
                    val cn = a.optDouble(3, 0.0).toFloat()
                    LocationHub.Sys(a.getInt(0), a.getInt(1), a.getInt(2), cn, if (cn > 0f) 1 else 0)
                }
                r.at = now
            } else if (j.has("sat")) {
                // an older version sends only the number of satellites it uses
                r.name = p.name; r.used = j.optInt("sat", 0); r.seen = 0; r.sys = null
                r.acc = j.optDouble("acc", -1.0).toFloat(); r.spd = j.optDouble("spd", -1.0).toFloat(); r.at = now
            }
            if (j.has("lat") && ctx?.let { Prefs.linkGps(it) } != false) {
                val l = Location("carlink")
                l.latitude = j.getDouble("lat"); l.longitude = j.getDouble("lon")
                l.accuracy = j.getDouble("acc").toFloat()
                if (j.has("spd")) l.speed = j.getDouble("spd").toFloat()
                if (j.has("brg")) l.bearing = j.getDouble("brg").toFloat()
                l.time = j.optLong("t", System.currentTimeMillis())
                l.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                // build 81: the line is a little old when it arrives (Bluetooth delay): move the fix forward along its own heading and speed
                try {
                    val dtS = ((if (r.delayMs >= 0) r.delayMs else 150) / 1000.0 + 0.05).coerceAtMost(1.5)
                    if (l.hasSpeed() && l.speed > 1f && l.hasBearing()) {
                        val dd = l.speed * dtS
                        val br = Math.toRadians(l.bearing.toDouble())
                        l.latitude += dd * Math.cos(br) / 110540.0
                        l.longitude += dd * Math.sin(br) / (111320.0 * Math.cos(Math.toRadians(l.latitude)))
                    }
                } catch (_: Throwable) {}
                lastFrom = p.name
                lastAt = now
                val cxu = ctx
                if (cxu == null || Prefs.carUse(cxu)) LocationHub.onRemote(l, p.name)
            }
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Bad message: ${e.message}")
        }
    }

    /** One line of text: this phone's fix (when there is one) and its satellite state, name and source. */
    private fun buildLine(l: Location?, ping: Boolean): JSONObject {
        val j = JSONObject().put("hb", 1).put("id", myId).put("nm", myName()).put("bld", ctx?.let { BuildInfo.label(it) } ?: "").put("lt", NovaFlavor.LITE)
        val st = LocationHub.status
        if (st != null) {
            j.put("seen", st.seen).put("sat", st.used)
            val arr = JSONArray()
            for (s in st.systems) arr.put(JSONArray().put(s.type).put(s.seen).put(s.used).put(s.avgCn0.toDouble()))
            j.put("sys", arr)
        }
        j.put("rsrc", LocationHub.lastSource).put("age", LocationHub.ageS())
        val cxs = ctx
        if (l != null && (cxs == null || Prefs.carSend(cxs))) {
            j.put("lat", l.latitude).put("lon", l.longitude).put("acc", (if (l.hasAccuracy()) l.accuracy else 50f).toDouble()).put("t", l.time)
            if (l.hasSpeed()) j.put("spd", l.speed.toDouble())
            if (l.hasBearing()) j.put("brg", l.bearing.toDouble())
        } else {
            LocationHub.lastLoc?.let { j.put("acc", (if (it.hasAccuracy()) it.accuracy else 50f).toDouble()); if (it.hasSpeed()) j.put("spd", it.speed.toDouble()) }
        }
        if (ping || pingDue) { j.put("ping", SystemClock.elapsedRealtime()); pingDue = false }
        try {
            SensorFusion.carJson()?.let { j.put("sf", it) }
            if (wantSensors) j.put("wsen", 1)
            val asked = remote.wantAt > 0 && SystemClock.elapsedRealtime() - remote.wantAt < 6000
            val cx = ctx
            if (asked && !carSensorsOn && cx != null) { PhoneSensors.start(cx); carSensorsOn = true }
            if (!asked && carSensorsOn) { PhoneSensors.stop(); carSensorsOn = false }
            if (asked) PhoneSensors.carText().let { if (it.isNotEmpty()) j.put("sen", it) }
        } catch (_: Throwable) {}
        return j
    }

    private fun broadcast(j: JSONObject) {
        if (peers.isEmpty()) return
        lastSentAt = SystemClock.elapsedRealtime()
        val plain = j.toString()
        sender.execute {
            for (p in peers) {
                try {
                    val data = ((if (p.key != null) encrypt(p.key, plain) else plain) + "\n").toByteArray()
                    p.wlock.lock()
                    try { p.sock.outputStream.write(data); p.sock.outputStream.flush() } finally { p.wlock.unlock() } }
                catch (e: Throwable) { peers.remove(p); try { p.sock.close() } catch (_: Throwable) {} }
            }
        }
    }

    /** Sends this phone's fix to every linked phone. */
    fun send(l: Location, used: Int) {
        if (peers.isEmpty()) return
        if (ctx?.let { Prefs.linkGps(it) } == false) return   // build 201: Link panel, GPS off
        broadcast(buildLine(l, false))
    }

    // ---- Build 109: Wi-Fi path

    /** The phone with the lower number opens the connection (so there is only one); tried at most every 20 s. */
    private fun maybeWifi(p: Peer) {
        if (NovaFlavor.A5) return   // build 216: Nova A5 uses Bluetooth only
        if (ctx?.let { Prefs.linkData(it) } == false) return
        if (p.wifi != null || p.rid == 0L || (myId >= p.rid && !(p.wfForce && SystemClock.elapsedRealtime() - (wifiLostAt[p.addr] ?: 0L) > 30_000L)) || p.wfIps.isEmpty() || p.wfPort == 0) return
        if (wifiOnly.any { it.addr == p.addr && it.wifi != null }) return
        val now = SystemClock.elapsedRealtime()
        if (now - p.wfTry < 20_000) return
        p.wfTry = now
        val key = p.key ?: return
        thread(name = "nova-wifi-connect") {
            var s: java.net.Socket? = null
            try {
                val mine = WifiLink.addresses().map { it.substringBeforeLast('.') }
                val gw = ctx?.let { WifiLink.gateway(it) }
                val ips = (p.wfIps + listOfNotNull(gw)).distinct().sortedBy { if (it.substringBeforeLast('.') in mine) 0 else 1 }
                for (ip in ips) {
                    try { val x = java.net.Socket(); x.connect(java.net.InetSocketAddress(ip, p.wfPort), 2500); s = x; break } catch (_: Throwable) {}
                }
                val sock = s ?: run { NovaLog.info("WIFI", "${p.name} is not reachable on the local network (${p.wfIps.joinToString()}): Nova tries Wi-Fi again (join the hotspot of the phone)"); return@thread }
                sock.soTimeout = 6000; sock.tcpNoDelay = true
                val nonce = b64(ByteArray(12).also { java.security.SecureRandom().nextBytes(it) })
                val out = sock.getOutputStream()
                val rd = BufferedReader(InputStreamReader(sock.getInputStream()))
                out.write((encrypt(key, JSONObject().put("hello", nonce).put("id", myId).toString()) + "\n").toByteArray()); out.flush()
                val line = rd.readLine() ?: throw java.io.IOException("closed")
                val resp = decrypt(key, line) ?: throw java.io.IOException("the answer could not be read")
                if (JSONObject(resp).optString("ack") != nonce) throw java.io.IOException("wrong answer")
                sock.soTimeout = 0
                attachWifi(p, sock, rd, true)
            } catch (e: Throwable) {
                NovaLog.warn("WIFI", "Wi-Fi path to ${p.name} not opened: ${e.message}")
                try { s?.close() } catch (_: Throwable) {}
            }
        }
    }

    /** Another phone connected to this phone's Wi-Fi port: it must prove it knows the session key of a linked phone. */
    fun wifiAccept(sock: java.net.Socket) {
        thread(name = "nova-wifi-accept1") {
            try {
                val cx = ctx
                if (cx == null || !(Prefs.ftOn(cx) || Prefs.netShareOn(cx) || Prefs.vpnServe(cx)) || !Prefs.ftWifi(cx)) { sock.close(); return@thread }
                sock.soTimeout = 6000
                val rd = BufferedReader(InputStreamReader(sock.getInputStream()))
                val line = rd.readLine() ?: run { sock.close(); return@thread }
                var peer: Peer? = null; var hello: JSONObject? = null
                for (q in sharePeers) {
                    val k = q.key ?: continue
                    val t = decrypt(k, line) ?: continue
                    hello = try { JSONObject(t) } catch (_: Throwable) { null }
                    if (hello != null && hello.has("hello")) { peer = q; break }
                }
                val pr = peer; val h = hello
                if (pr == null || h == null || !FileTransfer.linkAllowed(cx, pr)) { NovaLog.warn("WIFI", "A connection was refused (not a trusted linked phone)"); sock.close(); return@thread }
                val out = sock.getOutputStream()
                out.write((encrypt(pr.key!!, JSONObject().put("ack", h.optString("hello")).put("id", myId).toString()) + "\n").toByteArray()); out.flush()
                sock.soTimeout = 0
                attachWifi(pr, sock, rd, false)
            } catch (e: Throwable) {
                NovaLog.warn("WIFI", "A Wi-Fi connection failed: ${e.message}")
                try { sock.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun attachWifi(p: Peer, sock: java.net.Socket, rd: BufferedReader, initiatedByMe: Boolean = false) {
        val key = p.key ?: return
        // build 211: two crossing connections no longer cancel each other: the one started by the device with the lower number is kept
        val low = if (initiatedByMe) myId < p.rid else p.rid < myId
        val cur = p.wifi
        if (cur != null && !cur.sock.isClosed) {
            val active = SystemClock.elapsedRealtime() - p.wifiRx < 15_000L
            if (active && !(low && !cur.lowInit)) {
                NovaLog.info("WIFI", "A second Wi-Fi connection to ${p.name} was ignored: the first one works")
                try { sock.close() } catch (_: Throwable) {}
                return
            }
        }
        p.wifi?.let { try { it.sock.close() } catch (_: Throwable) {} }
        val ch = WifiChan(sock, low)
        p.wifi = ch
        NovaLog.info("WIFI", "Wi-Fi path to ${p.name} is open (encrypted)")
        thread(name = "nova-wifi-rx") {
            try {
                while (true) {
                    var line = rd.readLine() ?: break
                    if (!line.startsWith("E:")) continue
                    line = decrypt(key, line) ?: continue
                    p.lastRx = SystemClock.elapsedRealtime()
                    p.wifiRx = p.lastRx
                    if (line.contains("\"wh\"")) continue
                    receive(line, p, true)
                }
            } catch (_: Throwable) {
            } finally {
                if (p.wifi === ch) p.wifi = null
                try { sock.close() } catch (_: Throwable) {}
                NovaLog.info("WIFI", "Wi-Fi path to ${p.name} closed")
                keepWifi(p)
            }
        }
        // build 182: a heartbeat every 5 s on the Wi-Fi path; no answer for 16 s drops it and opens a new one
        p.wifiRx = SystemClock.elapsedRealtime()
        thread(name = "nova-wifi-hb") {
            try {
                while (p.wifi === ch) {
                    Thread.sleep(5000)
                    if (p.wifi !== ch) break
                    val d = (encrypt(key, JSONObject().put("wh", 1).toString()) + "\n").toByteArray()
                    ch.lock.lock()
                    try { sock.getOutputStream().write(d); sock.getOutputStream().flush() } finally { ch.lock.unlock() }
                    if (SystemClock.elapsedRealtime() - p.wifiRx > 30_000L) { dropWifi(p, "no answer on the Wi-Fi path for 30 s"); break }
                }
            } catch (_: Throwable) { if (p.wifi === ch) dropWifi(p, "the Wi-Fi path could not be written to") }
        }
    }

    // ---- scan for phones that are not paired yet (Settings 11.5)

    /** Looks for nearby phones that are not paired. Calls [done] on the main thread with (name, address) pairs. */
    @SuppressLint("MissingPermission")
    fun scan(c: Context, done: (List<Pair<String, String>>) -> Unit) {
        val ad = adapter(c)
        if (ad == null || !hasScanPermission(c) || !ad.isEnabled) { done(emptyList()); return }
        val found = LinkedHashMap<String, String>()
        val rec = object : BroadcastReceiver() {
            override fun onReceive(cx: Context, i: Intent) {
                if (i.action == BluetoothDevice.ACTION_FOUND) {
                    val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (d != null && d.bondState != BluetoothDevice.BOND_BONDED) {
                        val major = d.bluetoothClass?.majorDeviceClass
                        if (major == null || major == BluetoothClass.Device.Major.PHONE || major == BluetoothClass.Device.Major.UNCATEGORIZED) found[d.address] = d.name ?: d.address
                    }
                } else {
                    try { cx.unregisterReceiver(this) } catch (_: Throwable) {}
                    handler.removeCallbacksAndMessages("scan")
                    done(found.map { it.value to it.key })
                }
            }
        }
        val f = IntentFilter().apply { addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
        try {
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(rec, f, Context.RECEIVER_EXPORTED) else c.registerReceiver(rec, f)
            try { ad.cancelDiscovery() } catch (_: Throwable) {}
            if (!ad.startDiscovery()) { try { c.unregisterReceiver(rec) } catch (_: Throwable) {}; done(emptyList()) }
            else NovaLog.info("CARLINK", "Scanning for nearby phones")
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Scan failed: ${e.message}")
            try { c.unregisterReceiver(rec) } catch (_: Throwable) {}
            done(emptyList())
        }
    }

    /** Starts Android's pairing with a phone found by [scan]; both phones show a confirmation. */
    @SuppressLint("MissingPermission")
    fun pair(c: Context, addr: String): Boolean = try { adapter(c)?.getRemoteDevice(addr)?.createBond() ?: false } catch (_: Throwable) { false }

    // ---- link with a code (QR): no pairing, secret from the code, encrypted lines

    private fun sha(vararg parts: ByteArray): ByteArray { val m = MessageDigest.getInstance("SHA-256"); parts.forEach { m.update(it) }; return m.digest() }
    private fun hmac(key: ByteArray, msg: ByteArray): ByteArray { val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256")); return m.doFinal(msg) }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun advUuid(secret: ByteArray): UUID {
        val d = sha("adv".toByteArray(), secret)
        var msb = 0L; var lsb = 0L
        for (i in 0 until 8) { msb = (msb shl 8) or (d[i].toLong() and 0xff); lsb = (lsb shl 8) or (d[8 + i].toLong() and 0xff) }
        return UUID(msb, lsb)
    }
    private fun sessionKey(secret: ByteArray, ch: String) = sha("key".toByteArray(), secret, ch.toByteArray())

    private fun encrypt(key: ByteArray, plain: String): String {
        val iv = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return "E:" + android.util.Base64.encodeToString(iv + c.doFinal(plain.toByteArray()), android.util.Base64.NO_WRAP)
    }
    private fun decrypt(key: ByteArray, line: String): String? = try {
        val raw = android.util.Base64.decode(line.substring(2), android.util.Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        String(c.doFinal(raw, 12, raw.size - 12))
    } catch (_: Throwable) { null }

    class Known(val addr: String, val name: String, val secret: ByteArray)

    fun known(c: Context): List<Known> = try {
        val a = JSONArray(Prefs.carLinkQr(c))
        (0 until a.length()).map { val o = a.getJSONObject(it); Known(o.getString("a"), o.optString("n", o.getString("a")), unhex(o.getString("s"))) }
    } catch (_: Throwable) { emptyList() }

    fun remember(c: Context, addr: String, name: String, secret: ByteArray) {
        val list = known(c).filter { it.addr != addr } + Known(addr, name, secret)
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("a", it.addr).put("n", it.name).put("s", hex(it.secret))) }
        Prefs.setCarLinkQr(c, a.toString())
    }

    fun forgetKnown(c: Context) { Prefs.setCarLinkQr(c, "[]") }

    /** Removes one phone's code secret (the phone must be linked by code again). */
    fun forgetCodePhone(c: Context, addr: String, name: String = "") {
        val list = known(c).filter { it.addr != addr }
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("a", it.addr).put("n", it.name).put("s", hex(it.secret))) }
        Prefs.setCarLinkQr(c, a.toString())
        (peers + sharePeers).filter { it.addr == addr || (name.isNotEmpty() && it.name == name) }.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        remotes.entries.removeAll { it.key == addr || (name.isNotEmpty() && it.value.name == name) }
    }

    @Volatile private var pendingSecret: ByteArray? = null
    @Volatile private var pendingUntil = 0L
    private var advCb: AdvertiseCallback? = null
    private var scanCb: ScanCallback? = null

    /** Master: the text of the QR code, once the Bluetooth signal runs. [onReady] or [onFail] run on the main thread. */
    @SuppressLint("MissingPermission")
    fun startCode(c: Context, onReady: (String) -> Unit, onFail: (String) -> Unit) {
        val ad = adapter(c)
        if (ad == null || !ad.isEnabled) { onFail("Bluetooth is off. Switch it on."); return }
        if (Build.VERSION.SDK_INT >= 31 && androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) { onFail("Nearby devices permission is needed."); return }
        val adv = ad.bluetoothLeAdvertiser
        if (adv == null || !ad.isMultipleAdvertisementSupported) { onFail("This phone cannot send the Bluetooth signal for the code. Use the 6 numbers (14.24 and 14.26) instead."); return }
        stopCode()
        val secret = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(false).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(advUuid(secret))).build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(s: AdvertiseSettings?) {
                pendingSecret = secret; pendingUntil = SystemClock.elapsedRealtime() + 5 * 60_000L
                NovaLog.info("CARLINK", "Code shown: Bluetooth signal started")
                handler.post { onReady("NOVA1:" + hex(secret)) }
            }
            override fun onStartFailure(code: Int) {
                NovaLog.warn("CARLINK", "Code signal failed: error $code")
                handler.post { onFail("The Bluetooth signal could not start (error $code). Use the 6 numbers (14.24 and 14.26) instead.") }
            }
        }
        advCb = cb
        try { adv.startAdvertising(settings, data, cb) } catch (e: Throwable) { onFail("The Bluetooth signal could not start: ${e.message}") }
    }

    @SuppressLint("MissingPermission")
    fun stopCode() {
        pendingSecret = null; pendingUntil = 0L
        val c = ctx ?: return
        try { advCb?.let { adapter(c)?.bluetoothLeAdvertiser?.stopAdvertising(it) } } catch (_: Throwable) {}
        advCb = null
    }

    /** Slave: looks for the master's signal (20 s), then connects without pairing. [done] gets a plain message on the main thread. */
    @SuppressLint("MissingPermission")
    fun joinWithCode(c: Context, payload: String, done: (Boolean, String) -> Unit) {
        val cx = c.applicationContext
        val ad = adapter(cx)
        val secret = try { if (!payload.startsWith("NOVA1:")) null else unhex(payload.substring(6)).takeIf { it.size == 16 } } catch (_: Throwable) { null }
        if (secret == null) { done(false, "This is not a Nova code."); return }
        if (ad == null || !ad.isEnabled) { done(false, "Bluetooth is off. Switch it on."); return }
        if (!hasScanPermission(cx)) { done(false, "Nearby devices permission is needed."); return }
        val scanner = try { ad.bluetoothLeScanner } catch (_: Throwable) { null }
        if (ctx == null || status == "Off") start(cx)
        joinUntil = SystemClock.elapsedRealtime() + 3 * 60_000L
        val g = gen
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val t0 = SystemClock.elapsedRealtime()
        var scanCbLocal: ScanCallback? = null
        val lastErr = java.util.concurrent.atomic.AtomicReference("")
        val busy = java.util.concurrent.atomic.AtomicBoolean(false)
        val bonded = try { ad.bondedDevices?.toList() ?: emptyList() } catch (_: Throwable) { emptyList() }
        NovaLog.info("CARLINK", "Code join: scanner=${scanner != null}, paired devices=${bonded.size}")
        /** Tries one phone. Returns true when linked (and [done] was called). */
        fun attempt(dev: BluetoothDevice, how: String): Boolean {
            if (finished.get() || !busy.compareAndSet(false, true)) return false
            try {
                LinkedPhones.freshAddr = dev.address
                val err = connectQr(ad, dev, secret, g)
                if (err == null) {
                    if (!finished.compareAndSet(false, true)) return true
                    try { scanCbLocal?.let { scanner?.stopScan(it) } } catch (_: Throwable) {}
                    NovaLog.info("CARLINK", "Code join: linked with " + (try { dev.name ?: "a phone" } catch (_: Throwable) { "a phone" }) + " ($how)")
                    handler.post {
                        if (!Room.isMember(cx, dev.address)) remember(cx, dev.address, dev.name ?: dev.address, secret)
                        Prefs.setCarLinkLast(cx, dev.address)
                        done(true, "Connected to ${dev.name ?: dev.address}")
                    }
                    return true
                }
                lastErr.set(err)
                return false
            } finally { busy.set(false) }
        }
        // 1) paired phones: try each one directly (the other phone shows the code)
        thread {
            for (round in 0 until 30) {
                if (finished.get() || SystemClock.elapsedRealtime() - t0 > 60_000L) return@thread
                for (dev in bonded) {
                    if (finished.get()) return@thread
                    val major = try { dev.bluetoothClass?.majorDeviceClass } catch (_: Throwable) { null }
                    if (major != null && major != BluetoothClass.Device.Major.PHONE && major != BluetoothClass.Device.Major.UNCATEGORIZED && major != BluetoothClass.Device.Major.COMPUTER) continue
                    if (attempt(dev, "paired")) return@thread
                }
                try { Thread.sleep(2000) } catch (_: Throwable) {}
            }
        }
        // 2) classic Bluetooth search: the phone that shows the code is visible
        classicSearch(ad, cx, finished, t0, "Code join") { dev -> attempt(dev, "search") }
        // 3) the Bluetooth signal of the code
        if (scanner != null) {
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, r: ScanResult) {
                    if (finished.get()) return
                    val dev = r.device
                    thread {
                        NovaLog.info("CARLINK", "Code signal found, connecting")
                        attempt(dev, "signal")
                    }
                }
                override fun onScanFailed(code: Int) { NovaLog.warn("CARLINK", "Code join: the signal scan failed (error $code)") }
            }
            scanCbLocal = cb
            scanCb = cb
            try {
                val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(advUuid(secret))).build()
                scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            } catch (e: Throwable) { NovaLog.warn("CARLINK", "Code join: the signal scan could not start: ${e.message}") }
        }
        handler.postDelayed({
            if (finished.compareAndSet(false, true)) {
                try { scanCbLocal?.let { scanner?.stopScan(it) } } catch (_: Throwable) {}
                val le = lastErr.get()
                NovaLog.warn("CARLINK", "Code join: not linked in 60 seconds. Last problem: " + (if (le.isEmpty()) "none (no phone answered)" else le))
                done(false, "Could not connect in 60 seconds. Keep the code on the other phone and Bluetooth on for both." + (if (le.isEmpty()) "" else " Last problem: $le"))
            }
        }, 60_000L)
    }

    /** Connects to a phone with a secret: answers its challenge. Returns null when linked, else a short reason. */
    @SuppressLint("MissingPermission")
    private fun connectQr(ad: BluetoothAdapter, dev: BluetoothDevice, secret: ByteArray, g: Int): String? {
        var s: BluetoothSocket? = null
        var step = "connecting"
        try {
            try { ad.cancelDiscovery() } catch (_: Throwable) {}
            s = dev.createInsecureRfcommSocketToServiceRecord(ID_Q)
            s.connect()
            NovaLog.info("CARLINK", "Code link: connected, answering the challenge")
            step = "waiting for the challenge"
            val sock = s
            val killer = Runnable { try { sock.close() } catch (_: Throwable) {} }
            handler.postDelayed(killer, 7000)
            val rd = BufferedReader(InputStreamReader(sock.inputStream))
            val ch = JSONObject(rd.readLine() ?: run { NovaLog.warn("CARLINK", "Code link: the other phone closed the link while $step"); return "no answer" }).getString("ch")
            step = "waiting for the answer"
            sock.outputStream.write((JSONObject().put("rs", hex(hmac(secret, ch.toByteArray()))).toString() + "\n").toByteArray()); sock.outputStream.flush()
            val ok = JSONObject(rd.readLine() ?: run { NovaLog.warn("CARLINK", "Code link: the other phone closed the link while $step (wrong code?)"); return "refused" })
            handler.removeCallbacks(killer)
            if (!ok.has("ok")) { NovaLog.warn("CARLINK", "Code link: the other phone refused the answer"); try { sock.close() } catch (_: Throwable) {}; return "refused" }
            NovaLog.info("CARLINK", "Code link: accepted")
            adopt(sock, true, g, sessionKey(secret, ch), rd, ctx?.let { Room.isKey(it, secret) } == true)
            return null
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Code link failed while $step: ${e.javaClass.simpleName}: ${e.message}")
            try { s?.close() } catch (_: Throwable) {}
            return (e.message ?: "no answer") + " (" + step + ")"
        }
    }

    /** Waits for phones using the code link (no pairing needed); a phone must answer the challenge with a known secret. */
    @SuppressLint("MissingPermission")
    private fun qrHostLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            try {
                val srv = ad.listenUsingInsecureRfcommWithServiceRecord("NovaCarLinkQR", ID_Q)
                while (g == gen) {
                    val s = srv.accept()
                    NovaLog.info("CARLINK", "Code link: a phone connected")
                    thread { acceptQr(s, g) }
                }
            } catch (e: Throwable) {
                if (g != gen) return
                try { Thread.sleep(2000) } catch (_: Throwable) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun acceptQr(s: BluetoothSocket, g: Int) {
        val c = ctx ?: return
        val killer = Runnable { try { s.close() } catch (_: Throwable) {} }
        handler.postDelayed(killer, 7000)
        try {
            val ch = hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
            s.outputStream.write((JSONObject().put("ch", ch).toString() + "\n").toByteArray()); s.outputStream.flush()
            val rd = BufferedReader(InputStreamReader(s.inputStream))
            val rs = JSONObject(rd.readLine() ?: throw Exception("closed")).getString("rs")
            val addr = s.remoteDevice.address
            val cands = ArrayList<Pair<ByteArray, Boolean>>()
            val pend = pendingSecret
            if (pend != null && SystemClock.elapsedRealtime() < pendingUntil) cands.add(pend to true)
            known(c).sortedByDescending { it.addr == addr }.forEach { cands.add(it.secret to false) }
            val ro = Room.get(c)
            val prevKey = if (ro != null && ro.mine && addr !in ro.removed && ro.members.any { it.addr == addr }) ro.prev else null
            if (prevKey != null) cands.add(prevKey to false)
            val hit = cands.firstOrNull { MessageDigest.isEqual(hmac(it.first, ch.toByteArray()), unhex(rs)) }
            if (hit == null) { NovaLog.warn("CARLINK", "A phone answered the code challenge wrongly: refused"); s.close(); return }
            s.outputStream.write((JSONObject().put("ok", 1).toString() + "\n").toByteArray()); s.outputStream.flush()
            handler.removeCallbacks(killer)
            if (hit.second) {
                LinkedPhones.freshAddr = addr
                remember(c, addr, s.remoteDevice.name ?: addr, hit.first)
                pendingSecret = null
                handler.post { stopCode() }
            }
            val roomLink = Room.isKey(c, hit.first) || (prevKey != null && MessageDigest.isEqual(prevKey, hit.first))
            adopt(s, false, g, sessionKey(hit.first, ch), rd, roomLink)
            if (prevKey != null && MessageDigest.isEqual(prevKey, hit.first) && !Room.isKey(c, hit.first)) {
                peers.firstOrNull { it.addr == addr && it.key != null }?.let { q -> rekeyLine(c, addr)?.let { sendTo(q, it) } }
            }
            if (hit.second) sendInvite(c, addr)
            NovaLog.info("CARLINK", "Code link: the other phone is linked")
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Code link (hosting side) failed: ${e.javaClass.simpleName}: ${e.message}")
            try { s.close() } catch (_: Throwable) {}
        }
    }

    // ---- Build 101: link with 6 numbers (no camera needed, for a car box). Both phones make a one-time key (ECDH);
    // one phone SHOWS 6 numbers worked out from that exchange, the other phone TYPES them. If the numbers match, nobody sits in between.
    private val ID_N: UUID = UUID.fromString("a41e7c52-0d3b-4b6f-9c28-6e5f1b7d3a09")
    private val ADV_N: UUID = UUID.fromString("c6b2d9f0-71a4-4e83-b5d1-0f9a3e2c8b47")
    @Volatile private var numGen = 0
    @Volatile private var numSrv: BluetoothServerSocket? = null
    private var numAdv: AdvertiseCallback? = null
    private var numCtx: Context? = null

    private fun b64(b: ByteArray): String = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun unb64(t: String): ByteArray = android.util.Base64.decode(t, android.util.Base64.NO_WRAP)
    private fun newEcKey(): java.security.KeyPair {
        val g = java.security.KeyPairGenerator.getInstance("EC")
        g.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        return g.generateKeyPair()
    }
    private fun ecShared(priv: java.security.PrivateKey, otherPub: ByteArray): ByteArray {
        val pub = java.security.KeyFactory.getInstance("EC").generatePublic(java.security.spec.X509EncodedKeySpec(otherPub))
        val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
        ka.init(priv); ka.doPhase(pub, true)
        return ka.generateSecret()
    }
    private fun numCheck(pka: ByteArray, pkb: ByteArray, na: ByteArray, nb: ByteArray): String {
        val d = sha("sas".toByteArray(), pka, pkb, na, nb)
        val v = ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
        return String.format(java.util.Locale.US, "%06d", v % 1_000_000L)
    }
    private fun numKey(z: ByteArray, pka: ByteArray, pkb: ByteArray, na: ByteArray, nb: ByteArray): ByteArray =
        sha("novacode".toByteArray(), z, pka, pkb, na, nb)
    private fun sendLine(sock: BluetoothSocket, o: JSONObject) { sock.outputStream.write((o.toString() + "\n").toByteArray()); sock.outputStream.flush() }

    /**
     * The phone that SHOWS the 6 numbers. [onWaiting] runs at once; [onNumbers] (main thread) gets the 6 numbers each time the other phone connects;
     * [onResult] says when the phones are linked or the offer was cancelled (3 wrong tries, 5 minutes, error).
     */
    @SuppressLint("MissingPermission")
    fun startNumbers(c: Context, onWaiting: () -> Unit, onNumbers: (String, Int) -> Unit, onResult: (Boolean, String) -> Unit) {
        val cx = c.applicationContext
        val ad = adapter(cx)
        if (ad == null || !ad.isEnabled) { onResult(false, "Bluetooth is off. Switch it on."); return }
        if (Build.VERSION.SDK_INT >= 31 && androidx.core.content.ContextCompat.checkSelfPermission(cx, android.Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) { onResult(false, "Nearby devices permission is needed."); return }
        val adv = ad.bluetoothLeAdvertiser
        if (adv == null || !ad.isMultipleAdvertisementSupported) { onResult(false, "This phone cannot send the Bluetooth signal. Let the other phone show the numbers."); return }
        stopNumbers()
        numCtx = cx
        val my = ++numGen
        if (ctx == null || status == "Off") start(cx)
        val g = gen
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setConnectable(false).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(ADV_N)).build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(s: AdvertiseSettings?) { NovaLog.info("CARLINK", "Numbers link: Bluetooth signal started") }
            override fun onStartFailure(code: Int) {
                NovaLog.warn("CARLINK", "Numbers link: signal failed, error $code")
                handler.post { if (my == numGen) { stopNumbers(); onResult(false, "The Bluetooth signal could not start (error $code). Let the other phone show the numbers.") } }
            }
        }
        numAdv = cb
        try { adv.startAdvertising(settings, data, cb) } catch (e: Throwable) { onResult(false, "The Bluetooth signal could not start: ${e.message}"); return }
        onWaiting()
        thread {
            var bad = 0
            val until = SystemClock.elapsedRealtime() + 5 * 60_000L
            try {
                val srv = ad.listenUsingInsecureRfcommWithServiceRecord("NovaCarLinkNum", ID_N)
                numSrv = srv
                while (my == numGen && SystemClock.elapsedRealtime() < until && bad < 3) {
                    val s = try { srv.accept(15_000) } catch (_: java.io.IOException) { continue }
                    NovaLog.info("CARLINK", "Numbers link: a phone connected to the numbers link")
                    val r = numShow(s, cx, g) { code -> handler.post { if (my == numGen) onNumbers(code, bad + 1) } }
                    if (r == 1) { handler.post { if (my == numGen) { stopNumbers(); onResult(true, "Linked") } }; return@thread }
                    if (r == 0) bad++
                }
            } catch (e: Throwable) {
                NovaLog.warn("CARLINK", "Numbers link failed: ${e.message}")
            }
            handler.post {
                if (my == numGen) {
                    stopNumbers()
                    onResult(false, if (bad >= 3) "Cancelled after 3 wrong tries. Start again." else "No phone linked. Start again.")
                }
            }
        }
    }

    /** Shows side of one connection. 1 = linked, 0 = the numbers were shown but not confirmed, -1 = failed before the numbers. */
    @SuppressLint("MissingPermission")
    private fun numShow(s: BluetoothSocket, c: Context, g: Int, show: (String) -> Unit): Int {
        val killer = Runnable { try { s.close() } catch (_: Throwable) {} }
        handler.postDelayed(killer, 120_000)
        var shown = false
        var step = "waiting for the first message"
        fun closed(): Int { NovaLog.warn("CARLINK", "Numbers link (showing side): the other phone closed the link while $step"); return -1 }
        try {
            val rd = BufferedReader(InputStreamReader(s.inputStream))
            val pka = unb64(JSONObject(rd.readLine() ?: return closed()).getString("pk"))
            step = "sending the key"
            val kp = newEcKey()
            val pkb = kp.public.encoded
            val nb = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            sendLine(s, JSONObject().put("pk", b64(pkb)).put("c", hex(sha(pkb, pka, nb))))
            step = "waiting for the other phone's number"
            val na = unhex(JSONObject(rd.readLine() ?: return closed()).getString("n"))
            if (na.size != 16) { s.close(); return -1 }
            step = "working out the numbers"
            sendLine(s, JSONObject().put("n", hex(nb)))
            val z = ecShared(kp.private, pka)
            val code = numCheck(pka, pkb, na, nb)
            val key = numKey(z, pka, pkb, na, nb)
            shown = true
            show(code)
            NovaLog.info("CARLINK", "Numbers link (showing side): the numbers are shown")
            step = "waiting for the final check"
            val fin = JSONObject(rd.readLine() ?: run { NovaLog.warn("CARLINK", "Numbers link (showing side): the other phone closed the link after the numbers were shown"); return 0 }).optString("fin", "")
            if (fin.isEmpty() || !MessageDigest.isEqual(hmac(key, "fin".toByteArray()), unhex(fin))) { NovaLog.warn("CARLINK", "Numbers link (showing side): the final check was wrong (wrong numbers typed)"); s.close(); return 0 }
            sendLine(s, JSONObject().put("ok", 1))
            handler.removeCallbacks(killer)
            val addr = s.remoteDevice.address
            LinkedPhones.freshAddr = addr
            remember(c, addr, try { s.remoteDevice.name ?: addr } catch (_: Throwable) { addr }, key)
            NovaLog.info("CARLINK", "Linked with 6 numbers (showing side)")
            adopt(s, false, g, key, rd)
            sendInvite(c, addr)
            return 1
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Numbers link (showing side) failed while $step: ${e.javaClass.simpleName}: ${e.message}")
            try { s.close() } catch (_: Throwable) {}
            return if (shown) 0 else -1
        } finally {
            handler.removeCallbacks(killer)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopNumbers() {
        numGen++
        try { numSrv?.close() } catch (_: Throwable) {}
        numSrv = null
        val cx = numCtx ?: ctx ?: return
        try { numAdv?.let { adapter(cx)?.bluetoothLeAdvertiser?.stopAdvertising(it) } } catch (_: Throwable) {}
        numAdv = null
    }

    /**
     * The phone that TYPES the 6 numbers. It finds the other phone (which must be showing numbers), then calls [ask] with a function:
     * the screen shows a box, and calls that function with what the person typed (or null to cancel). [done] gets a plain message on the main thread.
     */
    @SuppressLint("MissingPermission")
    fun joinNumbers(c: Context, ask: ((String?) -> Unit) -> Unit, done: (Boolean, String) -> Unit) {
        val cx = c.applicationContext
        val ad = adapter(cx)
        if (ad == null || !ad.isEnabled) { done(false, "Bluetooth is off. Switch it on."); return }
        if (!hasScanPermission(cx)) { done(false, "Nearby devices permission is needed."); return }
        val scanner = try { ad.bluetoothLeScanner } catch (_: Throwable) { null }
        if (ctx == null || status == "Off") start(cx)
        joinUntil = SystemClock.elapsedRealtime() + 3 * 60_000L
        val g = gen
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val bonded = try { ad.bondedDevices?.toList() ?: emptyList() } catch (_: Throwable) { emptyList() }
        NovaLog.info("CARLINK", "Numbers link (typing side): scanner=${scanner != null}, paired devices=${bonded.size} (${bonded.joinToString { try { it.name ?: "?" } catch (_: Throwable) { "?" } }})")
        val t0 = SystemClock.elapsedRealtime()
        // progress line on the screen while searching
        val tick = object : Runnable {
            override fun run() {
                if (finished.get()) return
                val sec = ((SystemClock.elapsedRealtime() - t0) / 1000).toInt()
                searchNote = "Searching for the other phone… $sec s"
                handler.postDelayed(this, 1000)
            }
        }
        searchNote = "Searching for the other phone… 0 s"
        handler.post(tick)
        fun finish(ok: Boolean, msg: String) { finished.set(true); searchNote = ""; done(ok, msg) }

        // 1) the phones are usually already paired: try each paired device directly (it must be showing numbers)
        thread {
            for (round in 0 until 40) {
                if (finished.get()) return@thread
                for (dev in bonded) {
                    if (finished.get()) return@thread
                    var sock: BluetoothSocket? = null
                    try {
                        try { ad.cancelDiscovery() } catch (_: Throwable) {}
                        sock = dev.createInsecureRfcommSocketToServiceRecord(ID_N)
                        sock.connect()
                        if (!finished.compareAndSet(false, true)) { try { sock.close() } catch (_: Throwable) {}; return@thread }
                        searchNote = ""
                        NovaLog.info("CARLINK", "Numbers link: connected to a paired device")
                        numType(ad, dev, cx, g, ask, done, sock)
                        return@thread
                    } catch (e: Throwable) {
                        try { sock?.close() } catch (_: Throwable) {}
                        if (round == 0) NovaLog.info("CARLINK", "Numbers link: paired device did not answer (${e.message})")
                    }
                }
                try { Thread.sleep(1500) } catch (_: Throwable) {}
            }
        }

        // 1b) build 166/168: classic Bluetooth search. A phone that shows numbers is visible, so this gives its REAL address.
        classicSearch(ad, cx, finished, t0, "Numbers link") { dev ->
            val s2 = dev.createInsecureRfcommSocketToServiceRecord(ID_N)
            try { s2.connect() } catch (e: Throwable) { try { s2.close() } catch (_: Throwable) {}; throw e }
            if (!finished.compareAndSet(false, true)) { try { s2.close() } catch (_: Throwable) {} }
            else {
                searchNote = ""
                NovaLog.info("CARLINK", "Numbers link: connected to " + (try { dev.name ?: "a phone" } catch (_: Throwable) { "a phone" }) + " found by the Bluetooth search")
                numType(ad, dev, cx, g, ask, done, s2)
            }
            true
        }

        // 2) backup: look for the Bluetooth signal of the other phone
        if (scanner != null) {
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, r: ScanResult) {
                    if (!finished.compareAndSet(false, true)) return
                    searchNote = ""
                    try { scanner.stopScan(this) } catch (_: Throwable) {}
                    val dev = r.device
                    NovaLog.info("CARLINK", "Numbers link: signal found, connecting")
                    thread { numType(ad, dev, cx, g, ask, done, null) }
                }
                override fun onScanFailed(code: Int) { NovaLog.warn("CARLINK", "Numbers link: signal scan failed (error $code)") }
            }
            try {
                val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(ADV_N)).build()
                scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            } catch (e: Throwable) { NovaLog.warn("CARLINK", "Numbers link: signal scan could not start: ${e.message}") }
            // build 165: the signal scan is restarted every 25 s for 2 minutes (Android stops long scans), instead of one scan of 30 s
            val rescan = object : Runnable {
                override fun run() {
                    try { scanner.stopScan(cb) } catch (_: Throwable) {}
                    if (finished.get() || SystemClock.elapsedRealtime() - t0 > 115_000L) return
                    try {
                        scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(ADV_N)).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
                    } catch (_: Throwable) {}
                    handler.postDelayed(this, 25_000L)
                }
            }
            handler.postDelayed(rescan, 25_000L)
        }
        handler.postDelayed({
            if (!finished.get()) finish(false, "The other phone was not found in 2 minutes. On the other phone open 14.24 Add a phone: show 6 numbers, keep Bluetooth on for both, and try again. Compare with the Nova phones nearby list: if Wi-Fi sees the phone and Bluetooth does not, Bluetooth is the problem.")
        }, 120_000L)
    }

    /**
     * Build 168: classic Bluetooth search shared by the numbers join and the QR join. Each round waits until Android really started and finished its search
     * (a late "finished" from an earlier round is ignored), then [tryDev] is called for each phone that was seen; it returns true when it connected (it must set [finished] itself),
     * or throws when that phone is not the right one.
     */
    @SuppressLint("MissingPermission")
    private fun classicSearch(ad: BluetoothAdapter, cx: Context, finished: java.util.concurrent.atomic.AtomicBoolean, t0: Long, label: String, tryDev: (BluetoothDevice) -> Boolean) {
        searchSeen = 0
        thread {
            val tried = HashSet<String>()
            val seen = HashSet<String>()
            try {
                for (round in 0 until 9) {
                    if (finished.get() || SystemClock.elapsedRealtime() - t0 > 115_000L) return@thread
                    val got = java.util.concurrent.CopyOnWriteArrayList<BluetoothDevice>()
                    val started = java.util.concurrent.atomic.AtomicBoolean(false)
                    val latch = java.util.concurrent.CountDownLatch(1)
                    val rec = object : BroadcastReceiver() {
                        override fun onReceive(c2: Context, i: Intent) {
                            when (i.action) {
                                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> started.set(true)
                                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (started.get()) latch.countDown()
                                BluetoothDevice.ACTION_FOUND -> {
                                    val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                                    if (d != null) {
                                        if (seen.add(d.address)) searchSeen = seen.size
                                        val major = d.bluetoothClass?.majorDeviceClass
                                        if (major == null || major == BluetoothClass.Device.Major.PHONE || major == BluetoothClass.Device.Major.UNCATEGORIZED) got.add(d)
                                    }
                                }
                            }
                        }
                    }
                    val fl = IntentFilter().apply { addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED); addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED) }
                    var ran = false
                    try {
                        if (Build.VERSION.SDK_INT >= 33) cx.registerReceiver(rec, fl, Context.RECEIVER_EXPORTED) else cx.registerReceiver(rec, fl)
                        try { ad.cancelDiscovery() } catch (_: Throwable) {}
                        Thread.sleep(600)
                        if (!ad.startDiscovery()) {
                            NovaLog.warn("CARLINK", "$label: the Bluetooth search could not start (is Location switched on?)")
                        } else {
                            var w = 0
                            while (!started.get() && w < 40) { Thread.sleep(100); w++ }
                            if (!started.get()) NovaLog.warn("CARLINK", "$label: Android did not start the Bluetooth search (is Location switched on?)")
                            else { ran = true; latch.await(16, java.util.concurrent.TimeUnit.SECONDS) }
                        }
                    } catch (e: InterruptedException) { throw e }
                    catch (e: Throwable) {
                        NovaLog.warn("CARLINK", "$label: the Bluetooth search failed: ${e.message}")
                    } finally {
                        try { ad.cancelDiscovery() } catch (_: Throwable) {}
                        try { cx.unregisterReceiver(rec) } catch (_: Throwable) {}
                    }
                    val list = got.distinctBy { it.address }
                    NovaLog.info("CARLINK", "$label: Bluetooth search round ${round + 1}: ${seen.size} phones seen, trying ${list.size}" + (if (ran) "" else " (search did not run)"))
                    for (dev in list) {
                        if (finished.get()) return@thread
                        try {
                            if (tryDev(dev)) return@thread
                        } catch (e: Throwable) {
                            if (tried.add(dev.address)) NovaLog.info("CARLINK", "$label: " + (try { dev.name ?: "a phone" } catch (_: Throwable) { "a phone" }) + " did not answer (${e.message})")
                        }
                    }
                    if (!ran) Thread.sleep(2500)
                }
            } catch (_: InterruptedException) {}
        }
    }

    /** Build 166: number of phones the Bluetooth search has seen while the typing side is searching. */
    @Volatile var searchSeen: Int = 0

    /** Text shown by the screen while the typing side is searching (empty when not searching). */
    @Volatile var searchNote: String = ""

    /** Typing side of one connection. */
    @SuppressLint("MissingPermission")
    private fun numType(ad: BluetoothAdapter, dev: BluetoothDevice, c: Context, g: Int, ask: ((String?) -> Unit) -> Unit, done: (Boolean, String) -> Unit, pre: BluetoothSocket?) {
        var s: BluetoothSocket? = null
        var adopted = false
        var step = "connecting"
        val killer = Runnable { try { s?.close() } catch (_: Throwable) {} }
        try {
            try { ad.cancelDiscovery() } catch (_: Throwable) {}
            val sock = pre ?: dev.createInsecureRfcommSocketToServiceRecord(ID_N).also { it.connect() }
            s = sock
            NovaLog.info("CARLINK", "Numbers link (typing side): connected, key exchange starts")
            step = "waiting for the other phone's key"
            handler.postDelayed(killer, 120_000)
            val rd = BufferedReader(InputStreamReader(sock.inputStream))
            val kp = newEcKey()
            val pka = kp.public.encoded
            sendLine(sock, JSONObject().put("pk", b64(pka)))
            val m2 = JSONObject(rd.readLine() ?: throw Exception("no answer"))
            val pkb = unb64(m2.getString("pk"))
            val cm = m2.getString("c")
            val na = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            sendLine(sock, JSONObject().put("n", hex(na)))
            step = "waiting for the other phone's number"
            val nb = unhex(JSONObject(rd.readLine() ?: throw Exception("no answer")).getString("n"))
            if (nb.size != 16 || hex(sha(pkb, pka, nb)) != cm) {
                NovaLog.warn("CARLINK", "Numbers link: the check failed (commitment), connection closed")
                sock.close(); handler.post { done(false, "The check failed. Someone may be interfering, or the other phone changed. Try again.") }; return
            }
            val z = ecShared(kp.private, pkb)
            val code = numCheck(pka, pkb, na, nb)
            val key = numKey(z, pka, pkb, na, nb)
            val q = java.util.concurrent.LinkedBlockingQueue<String>()
            handler.post { ask { typed -> q.offer(typed ?: "") } }
            val typed = (q.poll(100, TimeUnit.SECONDS) ?: "").trim()
            if (typed.isEmpty()) { sock.close(); handler.post { done(false, "Cancelled.") }; return }
            if (!MessageDigest.isEqual(typed.toByteArray(), code.toByteArray())) {
                sock.close(); NovaLog.warn("CARLINK", "Numbers link: wrong numbers typed")
                handler.post { done(false, "Wrong numbers. Try again. The other phone allows 3 tries.") }; return
            }
            sendLine(sock, JSONObject().put("fin", hex(hmac(key, "fin".toByteArray()))))
            step = "waiting for the final answer"
            val ok = JSONObject(rd.readLine() ?: throw Exception("refused"))
            if (!ok.has("ok")) { sock.close(); handler.post { done(false, "The other phone refused. Try again.") }; return }
            handler.removeCallbacks(killer)
            val name = try { dev.name ?: dev.address } catch (_: Throwable) { dev.address }
            LinkedPhones.freshAddr = dev.address
            remember(c, dev.address, name, key)
            Prefs.setCarLinkLast(c, dev.address)
            NovaLog.info("CARLINK", "Linked with 6 numbers (typing side)")
            adopt(sock, true, g, key, rd)
            adopted = true
            handler.post { done(true, "Connected to $name") }
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Numbers link (typing side) failed while $step: ${e.javaClass.simpleName}: ${e.message}")
            try { s?.close() } catch (_: Throwable) {}
            if (!adopted) handler.post { done(false, "Could not connect (" + step + "): ${e.message ?: "no answer"}") }
        } finally {
            handler.removeCallbacks(killer)
        }
    }
}
