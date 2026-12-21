package com.nova.navigation

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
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
    private val myId: Long = java.util.Random().nextLong() or 1L

    class Peer(val sock: BluetoothSocket, val name: String, val addr: String, val outbound: Boolean) {
        @Volatile var lastRx = SystemClock.elapsedRealtime()
        @Volatile var v2 = false
        @Volatile var rid = 0L
    }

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
    }

    private val peers = CopyOnWriteArrayList<Peer>()
    private val sender = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val wakeSem = Semaphore(0)
    private var ctx: Context? = null
    @Volatile private var gen = 0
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

    /** True when the other phone sent its satellite data in the last 5 s. */
    fun remoteFresh(): Boolean = peers.isNotEmpty() && SystemClock.elapsedRealtime() - remote.at < 5000 && remote.at != 0L

    fun hasPermission(c: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun hasScanPermission(c: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    private fun adapter(c: Context): BluetoothAdapter? = try { (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter } catch (_: Throwable) { null }

    private fun myName(): String = try {
        android.provider.Settings.Global.getString(ctx!!.contentResolver, "device_name") ?: Build.MODEL
    } catch (_: Throwable) { Build.MODEL }

    /** Bonded (paired) phones the person can join. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(c: Context): List<Pair<String, String>> = try {
        if (!hasPermission(c)) emptyList() else adapter(c)?.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address }
    } catch (_: Throwable) { emptyList() }

    /** Ask the search to run now instead of waiting for the next try. */
    fun wake() { wakeSem.release() }

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> { NovaLog.info("CARLINK", "Android reports a phone link: searching now"); wake() }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED ->
                    if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED) { NovaLog.info("CARLINK", "A phone was paired"); wake() }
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
        val role = Prefs.carLinkRole(cx)
        val g = ++gen
        remote = Remote()
        if (role == "host" || role == "auto") thread { hostLoop(ad, g) }
        if (role == "join" || role == "auto") thread { connectLoop(ad, g) }
        thread { watchdog(g) }
        refreshStatus()
        try { cx.startForegroundService(Intent(cx, CarLinkService::class.java)) } catch (e: Throwable) { NovaLog.warn("CARLINK", "Background notification not started: ${e.message}") }
        NovaLog.info("CARLINK", "Started, role $role")
    }

    /** Closes the links and the search, keeps the Bluetooth listener (used when Bluetooth goes off). */
    private fun halt() {
        gen++
        try { server?.close() } catch (_: Throwable) {}
        server = null
        peers.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        peers.clear()
        wake()
    }

    fun stop() {
        halt()
        if (receiverOn) { try { ctx?.unregisterReceiver(receiver) } catch (_: Throwable) {}; receiverOn = false }
        try { ctx?.stopService(Intent(ctx, CarLinkService::class.java)) } catch (_: Throwable) {}
        remote = Remote()
        status = "Off"
    }

    private fun refreshStatus() {
        val c = ctx ?: return
        status = when {
            peers.isNotEmpty() -> "Connected to ${peers[0].name}"
            Prefs.carLinkRole(c) == "host" -> "Waiting for the other phone…"
            Prefs.carLinkRole(c) == "join" -> "Connecting…" + (if (lastError.isNotEmpty()) " ($lastError)" else "")
            else -> "Searching for the other phone…" + (if (lastError.isNotEmpty()) " ($lastError)" else "")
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

    @SuppressLint("MissingPermission")
    private fun connectLoop(ad: BluetoothAdapter, g: Int) {
        val waits = intArrayOf(1, 2, 3, 5)
        var step = 0
        while (g == gen) {
            val c = ctx ?: return
            val role = Prefs.carLinkRole(c)
            if (peers.isEmpty()) {
                val cands = candidates(ad, role)
                if (role == "join" && cands.isEmpty()) { status = "Choose the phone to join." }
                for (d in cands) {
                    if (g != gen) return
                    if (peers.isNotEmpty()) break
                    var s: BluetoothSocket? = null
                    try {
                        try { ad.cancelDiscovery() } catch (_: Throwable) {}
                        s = d.createRfcommSocketToServiceRecord(ID)
                        s.connect()
                        adopt(s, true, g)
                        Prefs.setCarLinkLast(c, d.address)
                        step = 0
                        break
                    } catch (e: Throwable) {
                        if (g != gen) return
                        lastError = e.message ?: "no answer"
                        try { s?.close() } catch (_: Throwable) {}
                    }
                }
                if (peers.isEmpty()) { refreshStatus(); step = minOf(step + 1, waits.size - 1) }
            }
            val secs = if (peers.isEmpty()) waits[step] else 5
            try { wakeSem.tryAcquire(secs.toLong(), TimeUnit.SECONDS) } catch (_: Throwable) {}
            wakeSem.drainPermits()
        }
    }

    /** Takes a connected socket: starts reading it in its own thread. */
    @SuppressLint("MissingPermission")
    private fun adopt(s: BluetoothSocket, outbound: Boolean, g: Int) {
        val name = try { s.remoteDevice.name ?: s.remoteDevice.address } catch (_: Throwable) { "phone" }
        val addr = try { s.remoteDevice.address } catch (_: Throwable) { "" }
        val p = Peer(s, name, addr, outbound)
        peers.add(p)
        lastError = ""
        refreshStatus()
        NovaLog.info("CARLINK", "Connected to $name (${if (outbound) "this phone connected" else "the other phone connected"})")
        thread {
            try {
                broadcast(buildLine(null, false))
                val rd = BufferedReader(InputStreamReader(s.inputStream))
                while (g == gen) {
                    val line = rd.readLine() ?: break
                    receive(line, p)
                }
            } catch (e: Throwable) {
                if (g == gen) NovaLog.warn("CARLINK", "Link to $name ended: ${e.message}")
            } finally {
                peers.remove(p)
                try { s.close() } catch (_: Throwable) {}
                if (peers.isEmpty()) remote = Remote()
                if (g == gen) { refreshStatus(); wake() }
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

    private fun receive(line: String, p: Peer) {
        try {
            val j = JSONObject(line)
            val now = SystemClock.elapsedRealtime()
            p.lastRx = now
            if (j.has("id") && p.rid == 0L) { p.rid = j.getLong("id"); resolveDuplicates(p) }
            if (j.has("hb")) p.v2 = true
            val r = remote
            if (j.has("pong")) { r.delayMs = ((now - j.getLong("pong")) / 2).toInt().coerceAtLeast(0); return }
            if (j.has("ping")) { val pg = j.getLong("ping"); broadcast(JSONObject().put("pong", pg).put("id", myId).put("hb", 1)) }
            if (j.has("hb")) {
                r.newVersion = true
                r.name = j.optString("nm", p.name).ifEmpty { p.name }
                r.seen = j.optInt("seen", 0); r.used = j.optInt("sat", 0)
                r.acc = j.optDouble("acc", -1.0).toFloat(); r.spd = j.optDouble("spd", -1.0).toFloat()
                r.src = j.optString("rsrc", ""); r.age = j.optDouble("age", -1.0)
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
            if (j.has("lat")) {
                val l = Location("carlink")
                l.latitude = j.getDouble("lat"); l.longitude = j.getDouble("lon")
                l.accuracy = j.getDouble("acc").toFloat()
                if (j.has("spd")) l.speed = j.getDouble("spd").toFloat()
                if (j.has("brg")) l.bearing = j.getDouble("brg").toFloat()
                l.time = j.optLong("t", System.currentTimeMillis())
                l.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                lastFrom = p.name
                lastAt = now
                LocationHub.onRemote(l, p.name)
            }
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Bad message: ${e.message}")
        }
    }

    /** One line of text: this phone's fix (when there is one) and its satellite state, name and source. */
    private fun buildLine(l: Location?, ping: Boolean): JSONObject {
        val j = JSONObject().put("hb", 1).put("id", myId).put("nm", myName())
        val st = LocationHub.status
        if (st != null) {
            j.put("seen", st.seen).put("sat", st.used)
            val arr = JSONArray()
            for (s in st.systems) arr.put(JSONArray().put(s.type).put(s.seen).put(s.used).put(s.avgCn0.toDouble()))
            j.put("sys", arr)
        }
        j.put("rsrc", LocationHub.lastSource).put("age", LocationHub.ageS())
        if (l != null) {
            j.put("lat", l.latitude).put("lon", l.longitude).put("acc", (if (l.hasAccuracy()) l.accuracy else 50f).toDouble()).put("t", l.time)
            if (l.hasSpeed()) j.put("spd", l.speed.toDouble())
            if (l.hasBearing()) j.put("brg", l.bearing.toDouble())
        } else {
            LocationHub.lastLoc?.let { j.put("acc", (if (it.hasAccuracy()) it.accuracy else 50f).toDouble()); if (it.hasSpeed()) j.put("spd", it.speed.toDouble()) }
        }
        if (ping || pingDue) { j.put("ping", SystemClock.elapsedRealtime()); pingDue = false }
        return j
    }

    private fun broadcast(j: JSONObject) {
        if (peers.isEmpty()) return
        lastSentAt = SystemClock.elapsedRealtime()
        val data = (j.toString() + "\n").toByteArray()
        sender.execute {
            for (p in peers) {
                try { p.sock.outputStream.write(data); p.sock.outputStream.flush() }
                catch (e: Throwable) { peers.remove(p); try { p.sock.close() } catch (_: Throwable) {} }
            }
        }
    }

    /** Sends this phone's fix to every linked phone. */
    fun send(l: Location, used: Int) {
        if (peers.isEmpty()) return
        broadcast(buildLine(l, false))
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
}
