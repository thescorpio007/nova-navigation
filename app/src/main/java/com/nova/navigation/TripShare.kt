package com.nova.navigation

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 121: trips by coordinates. A finished trip is saved by itself (Saved routes, kept for ever, not in the backup).
 * With sharing on, the route goes as a small file to the trusted room phones over Nova Share; the other phone gets a notification
 * and adds it with one tap. Nothing is added without that tap.
 */
object TripShare {
    const val EXT = ".novatrip"
    private fun inbox(c: Context) = File(c.filesDir, "trip_inbox").also { it.mkdirs() }

    /** Called at the end of a real trip: saves the route (once) and sends it to the room when sharing is on. */
    fun autoSave(c: Context, r: Routing.RouteInfo, fromName: String, destName: String, dest: com.mapbox.geojson.Point): Boolean {
        if (!Prefs.autoSaveTrips(c)) return false
        try {
            val stamp = SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date())
            val label = (fromName.ifBlank { T.t("My location") } + " " + T.t("to") + " " + destName).take(48) + " · " + stamp
            if (!SavedRoutes.hasMine(c, r, dest)) {
                if (!SavedRoutes.saveMine(c, r, label, destName, dest, fromName)) return false
            }
            val id = SavedRoutes.lastMineId
            if (id.isNotEmpty() && Prefs.shareTrips(c)) Thread { try { send(c, id, label, destName, dest, fromName) } catch (_: Throwable) {} }.start()
            return true
        } catch (e: Throwable) { NovaLog.warn("TRIPS", "Automatic trip save failed: ${e.message}"); return false }
    }

    private fun send(c: Context, id: String, label: String, destName: String, dest: com.mapbox.geojson.Point, fromName: String) {
        val room = Room.get(c) ?: return
        if (room.members.isEmpty()) return
        val raw = SavedRoutes.rawRoute(c, id) ?: return
        val o = JSONObject().put("nova", "trip").put("from", CarLink.myDeviceName()).put("label", label).put("dn", destName)
            .put("dx", dest.longitude()).put("dy", dest.latitude()).put("fn", fromName).put("route", JSONObject(raw))
        val name = ("Trip " + label).replace(Regex("[^\\p{L}\\p{N} ._-]"), " ").replace(Regex(" +"), " ").trim().take(80) + EXT
        if (!Prefs.ftOn(c)) { NovaLog.info("TRIPS", "Trip not sent to the room: file transfer (Settings 23.1) is off"); return }
        if (DownloadStore.write(c, FileTransfer.TO, name, o.toString().toByteArray(), "application/octet-stream")) {
            NovaLog.info("TRIPS", "Trip put in the room's outbox: $name")
            CarLink.shareWake()
            FileTransfer.ensure(c)
        }
    }

    /** A trip file arrived: kept in a private inbox until the person adds or ignores it. */
    fun received(c: Context, bytes: ByteArray, from: String): Boolean {
        return try {
            val j = JSONObject(String(bytes))
            if (j.optString("nova") != "trip") return false
            j.put("from", from.ifEmpty { j.optString("from") })
            File(inbox(c), System.currentTimeMillis().toString() + ".json").writeText(j.toString())
            notify(c, j.optString("from"), j.optString("label"))
            true
        } catch (e: Throwable) { NovaLog.warn("TRIPS", "A shared trip could not be read: ${e.message}"); false }
    }

    private fun notify(c: Context, from: String, label: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("tripshare", "Shared trips", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(c, 7, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = androidx.core.app.NotificationCompat.Builder(c, "tripshare")
                .setSmallIcon(android.R.drawable.ic_menu_directions)
                .setContentTitle("$from shared a trip")
                .setContentText("$label. Open Nova to add it.")
                .setContentIntent(pi).setAutoCancel(true).build()
            nm.notify(7001, n)
        } catch (_: Throwable) {}
    }

    fun pending(c: Context): List<File> = inbox(c).listFiles()?.filter { it.name.endsWith(".json") }?.sortedBy { it.name } ?: emptyList()

    /** Shows the oldest waiting trip: Add, Ignore or Later. */
    fun askPending(act: androidx.appcompat.app.AppCompatActivity) {
        val f = pending(act).firstOrNull() ?: return
        val j = try { JSONObject(f.readText()) } catch (_: Throwable) { f.delete(); return }
        val from = j.optString("from")
        TBuilder(act).setTitle("$from " + T.t("shared a trip"))
            .setMessage(j.optString("label") + "\n\n" + T.t("Add it to Saved routes on this phone?"))
            .setPositiveButton("Add") { _, _ ->
                if (SavedRoutes.importShared(act, j, from)) { f.delete(); T.toast(act, "Trip added to Saved routes.", android.widget.Toast.LENGTH_LONG).show() }
                else T.toast(act, "The trip could not be added.", android.widget.Toast.LENGTH_LONG).show()
                askPending(act)
            }
            .setNegativeButton("Ignore") { _, _ -> f.delete(); askPending(act) }
            .setNeutralButton("Later", null)
            .show()
    }

    /** All routes saved by hand, as one file in Download/NovaNavigation/Trips (not part of the backup). */
    fun exportAll(c: Context): String? {
        val a = JSONArray()
        for (it in SavedRoutes.list(c).filter { x -> x.kind == "mine" }) {
            val raw = SavedRoutes.rawRoute(c, it.id) ?: continue
            a.put(JSONObject().put("label", it.title()).put("at", it.created).put("dn", it.destName).put("dx", it.destLon).put("dy", it.destLat).put("fn", it.fromName).put("route", JSONObject(raw)))
        }
        val name = "NovaTrips-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".json"
        return if (DownloadStore.write(c, "Trips", name, a.toString().toByteArray(), "application/json")) name else null
    }
}
