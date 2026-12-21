package com.nova.navigation

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Car link: phones in the same car share their positions over Bluetooth (no internet). One phone waits (host), the other
 * joins. Each phone sends its own fix once a second; [LocationHub.onRemote] picks the better one or averages them.
 * Runs only while the app is open and the switch (Settings 11) is on.
 */
object CarLink {
    private val ID: UUID = UUID.fromString("7b0c2f64-5d1e-4c6a-9a43-4f0a6e1d2b90")

    class Peer(val sock: BluetoothSocket, val name: String)

    private val peers = CopyOnWriteArrayList<Peer>()
    private val sender = Executors.newSingleThreadExecutor()
    private var ctx: Context? = null
    private var gen = 0
    private var server: BluetoothServerSocket? = null
    @Volatile var status: String = "Off"
        private set
    @Volatile var lastFrom: String = ""
        private set
    @Volatile var lastAt = 0L
        private set

    fun connectedNames(): List<String> = peers.map { it.name }

    fun hasPermission(c: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || c.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(c: Context): BluetoothAdapter? = try { (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter } catch (_: Throwable) { null }

    /** Bonded (paired) phones the person can join. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(c: Context): List<Pair<String, String>> = try {
        if (!hasPermission(c)) emptyList() else adapter(c)?.bondedDevices.orEmpty().map { (it.name ?: it.address) to it.address }
    } catch (_: Throwable) { emptyList() }

    fun start(c: Context) {
        stop()
        ctx = c.applicationContext
        if (!Prefs.carLinkOn(c)) { status = "Off"; return }
        val ad = adapter(c)
        if (ad == null) { status = "This phone has no Bluetooth."; return }
        if (!hasPermission(c)) { status = "Bluetooth permission is needed (tap to allow)."; return }
        if (!ad.isEnabled) { status = "Bluetooth is off. Switch it on."; return }
        val g = ++gen
        if (Prefs.carLinkRole(c) == "host") {
            status = "Waiting for the other phone…"
            thread { hostLoop(ad, g) }
        } else {
            val addr = Prefs.carLinkAddr(c)
            if (addr.isEmpty()) { status = "Choose the phone to join."; return }
            status = "Connecting…"
            thread { joinLoop(ad, addr, g) }
        }
        NovaLog.info("CARLINK", "Started as ${Prefs.carLinkRole(c)}")
    }

    fun stop() {
        gen++
        try { server?.close() } catch (_: Throwable) {}
        server = null
        peers.forEach { try { it.sock.close() } catch (_: Throwable) {} }
        peers.clear()
        status = "Off"
    }

    @SuppressLint("MissingPermission")
    private fun hostLoop(ad: BluetoothAdapter, g: Int) {
        while (g == gen) {
            try {
                val srv = ad.listenUsingRfcommWithServiceRecord("NovaCarLink", ID)
                server = srv
                while (g == gen) {
                    val s = srv.accept()
                    adopt(s, g)
                }
            } catch (e: Throwable) {
                if (g != gen) return
                NovaLog.warn("CARLINK", "Host loop: ${e.message}")
                status = "Waiting for the other phone…"
                try { Thread.sleep(3000) } catch (_: Throwable) {}
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun joinLoop(ad: BluetoothAdapter, addr: String, g: Int) {
        while (g == gen) {
            var s: BluetoothSocket? = null
            try {
                val dev = ad.getRemoteDevice(addr)
                try { ad.cancelDiscovery() } catch (_: Throwable) {}
                s = dev.createRfcommSocketToServiceRecord(ID)
                s.connect()
                adopt(s, g, true)
            } catch (e: Throwable) {
                if (g != gen) return
                status = "Connecting… (${e.message ?: "no answer"})"
                try { s?.close() } catch (_: Throwable) {}
                try { Thread.sleep(5000) } catch (_: Throwable) {}
            }
        }
    }

    /** Takes a connected socket: starts reading it. For a joiner it blocks until the link ends. */
    @SuppressLint("MissingPermission")
    private fun adopt(s: BluetoothSocket, g: Int, blocking: Boolean = false) {
        val name = try { s.remoteDevice.name ?: s.remoteDevice.address } catch (_: Throwable) { "phone" }
        val p = Peer(s, name)
        peers.add(p)
        status = "Connected to $name"
        NovaLog.info("CARLINK", "Connected to $name")
        val run = Runnable {
            try {
                val rd = BufferedReader(InputStreamReader(s.inputStream))
                while (g == gen) {
                    val line = rd.readLine() ?: break
                    receive(line, name)
                }
            } catch (e: Throwable) {
                if (g == gen) NovaLog.warn("CARLINK", "Link to $name ended: ${e.message}")
            } finally {
                peers.remove(p)
                try { s.close() } catch (_: Throwable) {}
                if (g == gen) status = if (Prefs.carLinkRole(ctx ?: return@Runnable) == "host") "Waiting for the other phone…" else "Connecting…"
            }
        }
        if (blocking) run.run() else thread { run.run() }
    }

    private fun receive(line: String, name: String) {
        try {
            val j = JSONObject(line)
            val l = Location("carlink")
            l.latitude = j.getDouble("lat"); l.longitude = j.getDouble("lon")
            l.accuracy = j.getDouble("acc").toFloat()
            if (j.has("spd")) l.speed = j.getDouble("spd").toFloat()
            if (j.has("brg")) l.bearing = j.getDouble("brg").toFloat()
            l.time = j.optLong("t", System.currentTimeMillis())
            l.elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
            lastFrom = name
            lastAt = android.os.SystemClock.elapsedRealtime()
            LocationHub.onRemote(l, name)
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Bad message: ${e.message}")
        }
    }

    /** Sends this phone's fix to every linked phone (one line of text). */
    fun send(l: Location, used: Int) {
        if (peers.isEmpty()) return
        val j = JSONObject().put("lat", l.latitude).put("lon", l.longitude).put("acc", (if (l.hasAccuracy()) l.accuracy else 50f).toDouble())
            .put("t", l.time).put("sat", used)
        if (l.hasSpeed()) j.put("spd", l.speed.toDouble())
        if (l.hasBearing()) j.put("brg", l.bearing.toDouble())
        val data = (j.toString() + "\n").toByteArray()
        sender.execute {
            for (p in peers) {
                try { p.sock.outputStream.write(data); p.sock.outputStream.flush() }
                catch (e: Throwable) { peers.remove(p); try { p.sock.close() } catch (_: Throwable) {} }
            }
        }
    }
}
