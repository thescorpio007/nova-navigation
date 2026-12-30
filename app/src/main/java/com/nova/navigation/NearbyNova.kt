package com.nova.navigation

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Build 165: Nova phones nearby. While Nova is open (and 14.35 is on) every phone announces its name, its room name and its build on the
 * local Wi-Fi network (a small UDP broadcast every 3 s) and as a Bluetooth presence signal. Both are also listened for, so the Join a room
 * screen and the "show 6 numbers" screen can list the Nova phones that are around, how each one was found, and say plainly when
 * Wi-Fi sees a phone that Bluetooth does not (and the other way round). Nothing secret is announced: only name, room name, build.
 * Joining a room still needs the 6 numbers and the encrypted link.
 */
object NearbyNova {
    const val PORT = 48731
    private val PRESENCE: UUID = UUID.fromString("5d0e8a14-93c7-4b2f-a6e1-2c7f94b0d3a8")
    private const val WIFI_FRESH_MS = 12_000L
    private const val BT_FRESH_MS = 25_000L

    class Item(val key: String, var name: String, var room: String, var owner: Boolean, var build: String, var wifiAt: Long, var btAt: Long, var rssi: Int) {
        var ip: String = ""
        var recv: Boolean = false
    }
    class Row(val name: String, val sub: String, val wifi: Boolean, val bt: Boolean, val inMyRoom: Boolean)
    class Snap(val rows: List<Row>, val wifi: Int, val bt: Int)

    private val items = ConcurrentHashMap<String, Item>()
    @Volatile private var running = false
    @Volatile private var gen = 0
    @Volatile private var sock: DatagramSocket? = null
    @Volatile private var app: Context? = null
    @Volatile private var advCb: AdvertiseCallback? = null
    @Volatile private var scanCb: ScanCallback? = null
    @Volatile private var scanWantedUntil = 0L
    private val seenLogged = ConcurrentHashMap<String, Boolean>()

    private fun myId(c: Context): String {
        val sp = c.getSharedPreferences("nova_nearby", Context.MODE_PRIVATE)
        var id = sp.getString("id", "") ?: ""
        if (id.isEmpty()) { id = java.util.UUID.randomUUID().toString().take(12); sp.edit().putString("id", id).apply() }
        return id
    }

    private fun adapter(c: Context): BluetoothAdapter? = try { (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter } catch (_: Throwable) { null }

    fun start(c: Context) {
        val cx = c.applicationContext
        app = cx
        if (running) { refresh(cx); return }
        running = true
        val g = ++gen
        thread(name = "nova-nearby-wifi") { wifiLoop(cx, g) }
        try { NearbySend.startServer(cx) } catch (_: Throwable) {}
        startAdvert(cx)
        NovaLog.info("NEARBY", "Looking for Nova phones nearby (Wi-Fi announcements and Bluetooth signal)")
    }

    fun stop() {
        running = false
        gen++
        try { sock?.close() } catch (_: Throwable) {}
        sock = null
        stopAdvert()
        stopScan()
        try { NearbySend.stopServer() } catch (_: Throwable) {}
        items.clear()
    }

    /** 14.35 was changed: the Bluetooth presence signal follows it (the Wi-Fi sender checks it every round). */
    fun refresh(c: Context) {
        if (!running) return
        if (Prefs.nearbyVisible(c)) startAdvert(c.applicationContext) else stopAdvert()
    }

    // ---------------------------------------------------------------- Wi-Fi

    private fun broadcastTargets(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        try {
            for (n in NetworkInterface.getNetworkInterfaces().toList()) {
                if (!n.isUp || n.isLoopback) continue
                if (!listOf("wlan", "ap", "swlan", "eth", "p2p").any { n.name.startsWith(it) }) continue
                for (ia in n.interfaceAddresses) ia.broadcast?.let { out.add(it) }
            }
        } catch (_: Throwable) {}
        try { out.add(InetAddress.getByName("255.255.255.255")) } catch (_: Throwable) {}
        return out.distinctBy { it.hostAddress }
    }

    private fun announce(c: Context): ByteArray {
        val r = try { Room.get(c) } catch (_: Throwable) { null }
        val j = JSONObject().put("nova", 1).put("id", myId(c)).put("n", try { CarLink.myDeviceName() } catch (_: Throwable) { Build.MODEL })
            .put("r", r?.name ?: "").put("o", if (r?.mine == true) 1 else 0).put("b", BuildInfo.label(c))
            .put("rv", if (Prefs.nearbyRecv(c)) 1 else 0)
        return j.toString().toByteArray(Charsets.UTF_8)
    }

    private fun wifiLoop(c: Context, g: Int) {
        val s = try { DatagramSocket(null as java.net.SocketAddress?).apply { reuseAddress = true; broadcast = true; bind(java.net.InetSocketAddress(PORT)); soTimeout = 1000 } } catch (e: Throwable) {
            NovaLog.warn("NEARBY", "Wi-Fi announcements could not start: ${e.message}")
            return
        }
        sock = s
        val myIdStr = myId(c)
        var nextSend = 0L
        val buf = ByteArray(1024)
        while (running && g == gen) {
            try {
                val now = SystemClock.elapsedRealtime()
                if (now >= nextSend) {
                    nextSend = now + 3000L
                    if (Prefs.nearbyVisible(c)) {
                        val data = announce(c)
                        for (t in broadcastTargets()) { try { s.send(DatagramPacket(data, data.size, t, PORT)) } catch (_: Throwable) {} }
                    }
                }
                val pk = DatagramPacket(buf, buf.size)
                try { s.receive(pk) } catch (_: java.net.SocketTimeoutException) { continue }
                val j = JSONObject(String(pk.data, 0, pk.length, Charsets.UTF_8))
                if (j.optInt("nova", 0) != 1) continue
                val id = j.optString("id")
                if (id.isEmpty() || id == myIdStr) continue
                val it = items.getOrPut("w:$id") { Item("w:$id", "", "", false, "", 0L, 0L, 0) }
                it.name = clean(j.optString("n")); it.room = clean(j.optString("r")); it.owner = j.optInt("o", 0) == 1; it.build = clean(j.optString("b"))
                it.wifiAt = SystemClock.elapsedRealtime()
                it.ip = pk.address?.hostAddress ?: ""; it.recv = j.optInt("rv", 0) == 1
                if (seenLogged.put("w:$id", true) == null) LinkLog.add("NEARBY", "Detected ${it.name} over Wi-Fi (build ${it.build})")
            } catch (e: Throwable) {
                if (!running || g != gen) break
            }
        }
        try { s.close() } catch (_: Throwable) {}
    }

    private fun clean(t: String) = t.replace(Regex("[\\u0000-\\u001f]"), " ").take(40)

    // ---------------------------------------------------------------- Bluetooth presence

    @SuppressLint("MissingPermission")
    private fun startAdvert(c: Context) {
        if (!Prefs.nearbyVisible(c) || advCb != null) return
        try {
            val ad = adapter(c) ?: return
            if (!ad.isEnabled) return
            if (Build.VERSION.SDK_INT >= 31 && androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.BLUETOOTH_ADVERTISE) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val adv = ad.bluetoothLeAdvertiser ?: return
            val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER).setConnectable(false).setTimeout(0).build()
            val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(PRESENCE)).build()
            val cb = object : AdvertiseCallback() {
                override fun onStartFailure(code: Int) { advCb = null; NovaLog.warn("NEARBY", "Bluetooth presence signal could not start (error $code)") }
            }
            advCb = cb
            adv.startAdvertising(settings, data, cb)
        } catch (e: Throwable) { advCb = null; NovaLog.warn("NEARBY", "Bluetooth presence signal: ${e.message}") }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvert() {
        try { advCb?.let { app?.let { c -> adapter(c)?.bluetoothLeAdvertiser?.stopAdvertising(it) } } } catch (_: Throwable) {}
        advCb = null
    }

    /** A screen that shows the list asks for the Bluetooth scan; it stops by itself 10 s after the last request. */
    @SuppressLint("MissingPermission")
    fun scanOn(c: Context) {
        val cx = c.applicationContext
        scanWantedUntil = SystemClock.elapsedRealtime() + 10_000L
        if (scanCb != null) return
        try {
            val ad = adapter(cx) ?: return
            if (!ad.isEnabled || !CarLink.hasScanPermission(cx)) return
            val sc = ad.bluetoothLeScanner ?: return
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, r: ScanResult) {
                    try {
                        val addr = r.device.address ?: return
                        val it = items.getOrPut("b:$addr") { Item("b:$addr", "", "", false, "", 0L, 0L, 0) }
                        val nm = try { r.device.name ?: "" } catch (_: Throwable) { "" }
                        if (nm.isNotEmpty()) it.name = clean(nm)
                        it.btAt = SystemClock.elapsedRealtime(); it.rssi = r.rssi
                        if (seenLogged.put("b:$addr", true) == null) LinkLog.add("NEARBY", "Detected a Nova phone over Bluetooth (signal ${r.rssi} dBm)")
                    } catch (_: Throwable) {}
                }
                override fun onScanFailed(code: Int) { scanCb = null; NovaLog.warn("NEARBY", "Bluetooth scan for Nova phones failed (error $code)") }
            }
            scanCb = cb
            sc.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(PRESENCE)).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            thread(name = "nova-nearby-scan-timer") {
                while (scanCb === cb && SystemClock.elapsedRealtime() < scanWantedUntil) { try { Thread.sleep(1000) } catch (_: Throwable) {} }
                if (scanCb === cb) stopScan()
            }
        } catch (e: Throwable) { scanCb = null; NovaLog.warn("NEARBY", "Bluetooth scan: ${e.message}") }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scanCb ?: return
        scanCb = null
        try { app?.let { c -> adapter(c)?.bluetoothLeScanner?.stopScan(cb) } } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- list

    /** Build 200: Nova devices seen on the Wi-Fi right now that accept files from nearby devices. */
    fun sendTargets(c: Context): List<NearbySend.Target> {
        val now = SystemClock.elapsedRealtime()
        return items.values.filter { it.key.startsWith("w:") && now - it.wifiAt < WIFI_FRESH_MS && it.recv && it.ip.isNotEmpty() }
            .map { NearbySend.Target(it.name.ifEmpty { T.t("Nova device") }, it.ip, it.build) }
    }

    fun snapshot(c: Context): Snap {
        val now = SystemClock.elapsedRealtime()
        val myRoom = try { Room.get(c)?.name ?: "" } catch (_: Throwable) { "" }
        val wifi = items.values.filter { it.key.startsWith("w:") && now - it.wifiAt < WIFI_FRESH_MS }
        val bt = items.values.filter { it.key.startsWith("b:") && now - it.btAt < BT_FRESH_MS }
        val rows = ArrayList<Row>()
        val usedBt = HashSet<String>()
        for (w in wifi) {
            val b = bt.firstOrNull { it.name.isNotEmpty() && it.name == w.name }
            if (b != null) usedBt.add(b.key)
            rows.add(row(w.name, w.room, w.owner, w.build, true, b != null, myRoom))
        }
        for (b in bt) {
            if (b.key in usedBt) continue
            rows.add(row(b.name.ifEmpty { T.t("Nova phone") }, "", false, "", false, true, myRoom))
        }
        return Snap(rows, wifi.size, bt.size)
    }

    private fun row(name: String, room: String, owner: Boolean, build: String, wifi: Boolean, bt: Boolean, myRoom: String): Row {
        val how = if (wifi && bt) T.t("Wi-Fi and Bluetooth") else if (wifi) T.t("Wi-Fi") else T.t("Bluetooth")
        val inMine = room.isNotEmpty() && room == myRoom
        val roomTxt = if (inMine) T.t("Already in your room") + " " + room else if (room.isEmpty()) T.t("No room yet") else T.t("Room") + ": " + room + (if (owner) " (" + T.t("owner") + ")" else "")
        return Row(name, roomTxt + " · " + how + (if (build.isNotEmpty()) " · build $build" else ""), wifi, bt, inMine)
    }
}
