package com.nova.navigation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import com.mapbox.geojson.Point
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Build 156: Share route. The exact route being planned or driven (geometry, steps, voice texts, traffic, the chosen alternative)
 * goes to the chosen room phones over Nova's own room link (Wi-Fi, then Bluetooth, then Nova internet sharing). It never goes through
 * the public relay. A phone that is away gets it as soon as it is back (kept for 24 hours). The other phone sees an Accept question
 * (Accept is the default); the car box accepts routes from the owner's phone by itself. After Accept the route screen opens with Start ready.
 */
object RouteShare {
    const val EXT = ".novaroute"
    private const val KEEP_MS = 24L * 3600 * 1000

    class Out(val id: String, val addr: String, val phone: String, val name: String, val file: File, val at: Long) {
        @Volatile var tries = 0
    }

    private val queue = CopyOnWriteArrayList<Out>()
    private val sent = java.util.concurrent.ConcurrentHashMap<String, Out>()   // id + addr
    private val main = Handler(Looper.getMainLooper())

    private fun inbox(c: Context) = File(c.filesDir, "route_inbox").also { it.mkdirs() }
    private fun toast(c: Context, text: String) { main.post { try { T.toast(c, text, android.widget.Toast.LENGTH_LONG).show() } catch (_: Throwable) {} } }

    // ------------------------------------------------------------------ sending

    /** The question "Share this route with": All family or one or more phones of the room. */
    fun pick(act: AppCompatActivity, r: Routing.RouteInfo, fromName: String, destName: String, dest: Point) {
        val room = Room.get(act)
        if (room == null || room.members.isEmpty()) {
            T.toast(act, "No other phone is in your room yet. Make a room and add the family phones in Settings 14.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val ms = room.members.toList()
        val names = (listOf(T.t("All family")) + ms.map { it.name.ifEmpty { it.addr } }).toTypedArray()
        val checked = BooleanArray(names.size)
        var dlg: androidx.appcompat.app.AlertDialog? = null
        val b = TBuilder(act)
            .setTitle("Share this route with")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                checked[i] = on
                if (i == 0) for (k in 1 until checked.size) { checked[k] = on; try { dlg?.listView?.setItemChecked(k, on) } catch (_: Throwable) {} }
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Share") { _, _ ->
                val chosen = ms.filterIndexed { i, _ -> checked[i + 1] }
                if (chosen.isEmpty()) { T.toast(act, "Choose at least one phone.", android.widget.Toast.LENGTH_LONG).show(); return@setPositiveButton }
                send(act, r, fromName, destName, dest, chosen)
            }
        dlg = b.show()
    }

    fun send(c: Context, r: Routing.RouteInfo, fromName: String, destName: String, dest: Point, to: List<Room.Member>) {
        try {
            val id = "r" + System.currentTimeMillis().toString(36) + (Math.random() * 1e6).toInt().toString(36)
            val label = (fromName.ifBlank { T.t("My location") } + " " + T.t("to") + " " + destName).take(60)
            val o = JSONObject().put("nova", "route").put("id", id).put("from", CarLink.myDeviceName()).put("label", label)
                .put("dn", destName).put("dx", dest.longitude()).put("dy", dest.latitude()).put("fn", fromName)
                .put("route", SavedRoutes.toJson(r))
            val f = File(c.cacheDir, "RouteShare-$id$EXT")
            f.writeText(o.toString())
            val name = "Route-" + id + EXT
            for (m in to) {
                val out = Out(id, m.addr, m.name.ifEmpty { m.addr }, name, f, System.currentTimeMillis())
                queue.add(out); sent[id + m.addr] = out
            }
            NovaLog.info("ROUTESHARE", "Route to $destName (${"%.1f".format(java.util.Locale.US, r.distanceM / 1000.0)} km, ${r.points.size} points) queued for ${to.joinToString { it.name.ifEmpty { it.addr } }}")
            toast(c, T.t("Sending the route to") + " " + to.joinToString { it.name.ifEmpty { it.addr } } + "…")
            FileTransfer.ensure(c)
            CarLink.shareWake()
        } catch (e: Throwable) {
            NovaLog.warn("ROUTESHARE", "Route could not be prepared: ${e.message}")
            toast(c, T.t("The route could not be shared") + ": " + (e.message ?: ""))
        }
    }

    /** Called by the file transfer for each connected, allowed phone: sends the routes waiting for it. [push] returns true when the phone saved the file. */
    fun pump(c: Context, p: CarLink.Peer, push: (FileTransfer.Item) -> Boolean) {
        val now = System.currentTimeMillis()
        for (o in queue) {
            if (now - o.at > KEEP_MS) { queue.remove(o); toast(c, T.t("The route for") + " " + o.phone + " " + T.t("was not delivered in 24 hours")); continue }
            if (o.addr != p.addr) continue
            val f = o.file
            if (!f.exists()) { queue.remove(o); continue }
            val item = FileTransfer.Item(o.name, f.length(), f.lastModified()) { f.inputStream() }
            if (push(item)) {
                queue.remove(o)
                NovaLog.info("ROUTESHARE", "Route ${o.id} delivered to ${o.phone}")
                toast(c, "✓ " + T.t("Route delivered to") + " " + o.phone)
            } else {
                o.tries++
                NovaLog.info("ROUTESHARE", "Route ${o.id} not delivered to ${o.phone} yet (try ${o.tries}); it will be tried again")
                break
            }
        }
    }

    /** The other phone answered Accept or Decline. */
    fun onReply(c: Context, j: JSONObject, p: CarLink.Peer) {
        val o = sent[j.optString("id") + p.addr]
        val who = o?.phone ?: p.name
        val ok = j.optBoolean("ok")
        NovaLog.info("ROUTESHARE", "$who ${if (ok) "accepted" else "declined"} the route ${j.optString("id")}")
        toast(c, (if (ok) "✓ " else "✗ ") + who + " " + T.t(if (ok) "accepted the route" else "declined the route"))
    }

    // ------------------------------------------------------------------ receiving

    /** A route file arrived (called by the file transfer after the checksum matched). */
    fun received(c: Context, bytes: ByteArray, from: String, addr: String): Boolean {
        return try {
            val j = JSONObject(String(bytes))
            if (j.optString("nova") != "route") return false
            val id = j.optString("id").replace(Regex("[^A-Za-z0-9]"), "")
            if (id.isEmpty() || j.optJSONObject("route") == null) return false
            j.put("id", id); j.put("from", from.ifEmpty { j.optString("from") }); j.put("addr", addr)
            File(inbox(c), "$id.json").writeText(j.toString())
            NovaLog.info("ROUTESHARE", "Route ${j.optString("label")} received from ${j.optString("from")}")
            main.post { handleNew(c, id) }
            true
        } catch (e: Throwable) { NovaLog.warn("ROUTESHARE", "A shared route could not be read: ${e.message}"); false }
    }

    private fun load(c: Context, id: String): JSONObject? = try { JSONObject(File(inbox(c), "$id.json").readText()) } catch (_: Throwable) { null }

    private fun isBox(c: Context): Boolean = NovaFlavor.LITE

    private fun handleNew(c: Context, id: String) {
        val j = load(c, id) ?: return
        val room = Room.get(c)
        val fromOwner = room != null && room.owner.isNotEmpty() && room.owner == j.optString("addr")
        if (fromOwner && isBox(c) && !UpdateFlow.driving()) { accept(c, id, auto = true); return }
        if (UpdateFlow.driving()) {
            // build 213: a card on the map: Start the new trip (ends the current one) or Keep current (the new one waits)
            val m = UpdateWatcher.foreground as? MainActivity
            if (m != null && !m.isFinishing) { m.offerNewTripWhileDriving(id, j.optString("from"), j.optString("label")); return }
            notifyPending(c, j.optString("from"), j.optString("label"), later = true); return
        }
        val a = UpdateWatcher.foreground as? MainActivity
        if (a != null && !a.isFinishing) ask(a, id) else notifyPending(c, j.optString("from"), j.optString("label"), later = false)
    }

    /** The oldest waiting route (after a trip, or when Nova opens) is offered. */
    fun askPending(act: MainActivity) {
        if (UpdateFlow.driving()) return
        val f = inbox(act).listFiles()?.filter { it.name.endsWith(".json") }?.minByOrNull { it.name } ?: return
        val id = f.name.removeSuffix(".json")
        val j = load(act, id) ?: run { f.delete(); return }
        val room = Room.get(act)
        if (room != null && room.owner.isNotEmpty() && room.owner == j.optString("addr") && isBox(act)) { accept(act, id, auto = true); return }
        ask(act, id)
    }

    private fun ask(act: MainActivity, id: String) {
        val j = load(act, id) ?: return
        TBuilder(act).setTitle(j.optString("from") + " " + T.t("shared a route"))
            .setMessage(j.optString("label") + "\n\n" + T.t("Accept to open it with Start ready."))
            .setPositiveButton("Accept") { _, _ -> accept(act, id, auto = false) }
            .setNegativeButton("Decline") { _, _ -> decline(act, id) }
            .show()
    }

    /** Build 213: the person chose Start on the new-trip card: the route is opened and started at once. */
    fun startNow(c: Context, id: String) { accept(c, id, auto = true) }
    /** Build 213: Keep current: the new trip waits until this one ends. */
    fun keepForLater(c: Context, id: String) { val j = load(c, id) ?: return; notifyPending(c, j.optString("from"), j.optString("label"), later = true) }

    private fun decline(c: Context, id: String) {
        val j = load(c, id) ?: return
        File(inbox(c), "$id.json").delete()
        reply(c, j.optString("addr"), id, false)
    }

    private fun accept(c: Context, id: String, auto: Boolean) {
        val j = load(c, id) ?: return
        val from = j.optString("from")
        val ok = SavedRoutes.importShared(c, j, from)
        File(inbox(c), "$id.json").delete()
        reply(c, j.optString("addr"), id, ok)
        if (!ok) { toast(c, T.t("The shared route could not be opened")); return }
        val sid = SavedRoutes.lastMineId
        NovaLog.info("ROUTESHARE", "Route ${j.optString("label")} from $from ${if (auto) "accepted automatically" else "accepted"}; saved as $sid")
        SavedRoutes.pendingStart = sid
        SavedRoutes.pendingAuto = auto && isBox(c)
        main.post {
            val a = UpdateWatcher.foreground as? MainActivity
            if (a != null && !a.isFinishing) a.openSharedRoute(sid)
            else try { c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
                 catch (_: Throwable) { notifyPending(c, from, j.optString("label"), later = false) }
        }
    }

    private fun reply(c: Context, addr: String, id: String, ok: Boolean) {
        Thread {
            try {
                val p = CarLink.transferPeers().firstOrNull { it.addr == addr } ?: return@Thread
                CarLink.sendTo(p, JSONObject().put("ft", "rr").put("id", id).put("ok", ok))
            } catch (_: Throwable) {}
        }.start()
    }

    private fun notifyPending(c: Context, from: String, label: String, later: Boolean) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("tripshare", "Shared trips", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, 8, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = androidx.core.app.NotificationCompat.Builder(c, "tripshare")
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentTitle("$from " + T.t("shared a route"))
                .setContentText(label + (if (later) " · " + T.t("it waits until the trip ends") else ""))
                .setContentIntent(pi).setAutoCancel(true).build()
            nm.notify(7002, n)
        } catch (_: Throwable) {}
    }
}
