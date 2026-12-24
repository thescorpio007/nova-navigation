package com.nova.navigation

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-locked backup of everything: settings, keys, saved places, trips. Only this app opens it. */
object Backup {
    private val MAGIC = "NOVANAV1".toByteArray()
    private const val ITER = 150_000

    private fun key(pw: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(pw.toCharArray(), salt, ITER, 256)).encoded, "AES")
    }

    fun fileName(): String = "NovaNavigation-Backup-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date()) + ".novanav"

    /** Build 91: everything that goes into the file, before it is compressed and locked. */
    fun buildJson(c: Context): JSONObject {
        val j = JSONObject().put("app", "nova-navigation").put("build", BuildInfo.label(c))
            .put("data", Prefs.exportAll(c)).put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        val tf = File(c.filesDir, "trips.json")
        j.put("trips", if (tf.exists()) tf.readText() else "[]")
        j.put("brain", Brain.export(c))
        try {
            val sr = File(c.filesDir, "saved_routes")
            val files = JSONObject()
            sr.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }?.forEach { files.put(it.name, it.readText()) }
            j.put("saved_routes", files)
        } catch (e: Throwable) { NovaLog.warn("BACKUP", "Saved routes not included: ${e.message}") }
        try { val f = File(c.filesDir, "roundabouts.json"); if (f.exists()) j.put("roundabouts", f.readText()) } catch (_: Throwable) {}
        try {
            val tl = JSONObject()
            File(c.filesDir, "trip_logs").listFiles()?.filter { it.isFile }?.forEach { tl.put(it.name, it.readText()) }
            j.put("trip_logs", tl)
        } catch (_: Throwable) {}
        try { j.put("issue_log", NovaLog.read().takeLast(1_000_000)) } catch (_: Throwable) {}
        NovaLog.info("BACKUP", "Backup made: screen layout ${if (Prefs.layoutJson(c).isNotEmpty()) "included" else "not edited (default)"}")
        return j
    }

    fun build(c: Context, pw: String): ByteArray {
        val j = buildJson(c)
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { it.write(j.toString().toByteArray()) }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
        return MAGIC + salt + iv + ci.doFinal(raw.toByteArray())
    }

    /** Returns null when the password is wrong or the file is not a Nova Navigation backup. */
    fun open(bytes: ByteArray, pw: String): JSONObject? {
        try {
            if (bytes.size < 40 || !bytes.copyOfRange(0, 8).contentEquals(MAGIC)) return null
            val salt = bytes.copyOfRange(8, 24)
            val iv = bytes.copyOfRange(24, 36)
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
            val plain = ci.doFinal(bytes.copyOfRange(36, bytes.size))
            val text = GZIPInputStream(ByteArrayInputStream(plain)).use { String(it.readBytes()) }
            return JSONObject(text)
        } catch (e: Throwable) {
            return null
        }
    }

    private fun undoFile(c: Context) = File(c.filesDir, "pre_restore.json")

    /** Build 88: a copy of this device's settings, trips and Brain, kept before every restore (Settings 15.4 puts it back). */
    fun snapshot(c: Context) {
        try {
            val tf = File(c.filesDir, "trips.json")
            val s = JSONObject().put("at", System.currentTimeMillis()).put("data", Prefs.exportAll(c))
                .put("trips", if (tf.exists()) tf.readText() else "[]").put("brain", Brain.export(c))
            undoFile(c).writeText(s.toString())
        } catch (e: Throwable) { NovaLog.warn("BACKUP", "Could not keep a copy before the restore: ${e.message}") }
    }

    fun hasUndo(c: Context) = undoFile(c).exists()

    fun undo(c: Context): Boolean = try {
        val s = JSONObject(undoFile(c).readText())
        Prefs.importAll(c, s.getJSONObject("data"))
        Prefs.sanitize(c)
        File(c.filesDir, "trips.json").writeText(s.optString("trips", "[]"))
        if (s.has("brain")) Brain.import(c, s.optString("brain"))
        undoFile(c).delete()
        NovaLog.info("BACKUP", "The settings kept before the last restore were put back")
        true
    } catch (e: Throwable) { NovaLog.error("BACKUP", "Undo failed", e); false }

    /** Returns how many values were skipped. [withDevice]: also take the settings that belong to the device that made the backup. */
    fun restore(c: Context, j: JSONObject, withDevice: Boolean = false): Int {
        snapshot(c)
        val skipped = Prefs.importSafe(c, j.getJSONObject("data"), withDevice)
        File(c.filesDir, "trips.json").writeText(j.optString("trips", "[]"))
        if (j.has("brain")) Brain.import(c, j.optString("brain"))
        restoreExtras(c, j)
        NovaLog.info("BACKUP", "Restored from a backup made with build ${j.optString("build")} on ${j.optString("device", "?")}; device settings ${if (withDevice) "taken from the backup" else "kept as on this device"}; $skipped value(s) skipped")
        return skipped
    }

    /** Build 91: saved routes (added to the ones here, none are deleted), roundabout records, trip review logs and the old issue log. */
    private fun restoreExtras(c: Context, j: JSONObject) {
        try {
            val sr = j.optJSONObject("saved_routes")
            if (sr != null && sr.length() > 0) {
                val d = File(c.filesDir, "saved_routes").also { it.mkdirs() }
                val idx = File(d, "index.json")
                val have = org.json.JSONArray(if (idx.exists()) idx.readText() else "[]")
                val ids = HashSet<String>()
                for (i in 0 until have.length()) ids.add(have.getJSONObject(i).optString("id"))
                val inc = try { org.json.JSONArray(sr.optString("index.json", "[]")) } catch (_: Throwable) { org.json.JSONArray() }
                for (i in 0 until inc.length()) {
                    val o = inc.getJSONObject(i)
                    val id = o.optString("id")
                    val rf = File(d, "$id.json")
                    if (id.isNotEmpty() && id !in ids && sr.has("$id.json")) {
                        rf.writeText(sr.getString("$id.json"))
                        o.put("m", "")          // the map strip is fetched again on Wi-Fi
                        have.put(o); ids.add(id)
                    }
                }
                idx.writeText(have.toString())
            }
        } catch (e: Throwable) { NovaLog.warn("BACKUP", "Saved routes not restored: ${e.message}") }
        try { if (j.has("roundabouts")) File(c.filesDir, "roundabouts.json").writeText(j.optString("roundabouts")) } catch (_: Throwable) {}
        try {
            val tl = j.optJSONObject("trip_logs")
            if (tl != null) {
                val d = File(c.filesDir, "trip_logs").also { it.mkdirs() }
                for (k in tl.keys()) if (k.matches(Regex("[0-9]+\\.txt"))) File(d, k).writeText(tl.getString(k))
            }
        } catch (_: Throwable) {}
        try {
            val log = j.optString("issue_log", "")
            if (log.isNotEmpty()) DownloadStore.write(c, "Logs", "NovaNavigation-log-from-backup-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date()) + ".txt", log.toByteArray(), "text/plain")
        } catch (_: Throwable) {}
    }

    private fun prefVal(j: JSONObject, key: String): String? = try { j.getJSONObject("data").getJSONObject("prefs").optJSONObject(key)?.optString("v") } catch (_: Throwable) { null }
    private fun arrLen(s: String?): Int = try { if (s.isNullOrBlank()) 0 else org.json.JSONArray(s).length() } catch (_: Throwable) { 0 }

    /** A plain list of what a backup holds, with counts (shown before a restore and in Settings 15.5). */
    fun describe(j: JSONObject): String {
        val out = ArrayList<String>()
        fun add(label: String, v: String) { out.add(T.t(label) + ": " + v) }
        val yes = T.t("yes"); val no = T.t("no")
        try { add("Settings", j.getJSONObject("data").getJSONObject("prefs").length().toString()) } catch (_: Throwable) {}
        try {
            val sec = j.getJSONObject("data").getJSONObject("secure")
            fun has(k: String) = if (!sec.optJSONObject(k)?.optString("v").isNullOrEmpty()) yes else no
            add("Mapbox token", has("mapbox_token")); add("TomTom key", has("tomtom_key")); add("Google key", has("google_key")); add("Claude connector token", has("relay_token"))
            val ai = ArrayList<String>()
            for (k in sec.keys()) if (k.startsWith("ai_keys_")) ai.add(k.removePrefix("ai_keys_") + " " + arrLen(sec.optJSONObject(k)?.optString("v")))
            add("AI keys", if (ai.isEmpty()) "0" else ai.sorted().joinToString(", "))
        } catch (_: Throwable) {}
        add("Saved places", arrLen(prefVal(j, "saved_places")).toString())
        add("Recent places", arrLen(prefVal(j, "recents")).toString())
        add("Search history", arrLen(prefVal(j, "search_history")).toString())
        add("Simulation history", arrLen(prefVal(j, "sim_history")).toString())
        add("My cameras", arrLen(prefVal(j, "my_cams")).toString())
        add("Trips", arrLen(j.optString("trips", "[]")).toString())
        add("Saved routes", try { val sr = j.optJSONObject("saved_routes"); if (sr == null) "0" else arrLen(sr.optString("index.json", "[]")).toString() } catch (_: Throwable) { "0" })
        add("Roundabout records", arrLen(j.optString("roundabouts", "[]")).toString())
        add("Trip review logs", (j.optJSONObject("trip_logs")?.length() ?: 0).toString())
        add("Issues and history log", if (j.optString("issue_log", "").isEmpty()) no else yes)
        add("Brain rules and history", if (j.has("brain")) yes else no)
        add("Screen layout", if (!prefVal(j, "layout_v1").isNullOrEmpty()) yes else no)
        add("Offline map areas listed", arrLen(prefVal(j, "offline_meta")).toString() + " (" + T.t("the map pictures themselves are not copied") + ")")
        return out.joinToString("\n")
    }

    class Area(val name: String, val lat: Double, val lon: Double, val km: Double)

    /** Offline map areas you downloaded yourself on the device that made the backup (the automatic area downloads itself). */
    fun areasIn(j: JSONObject): List<Area> {
        val out = ArrayList<Area>()
        try {
            val a = org.json.JSONArray(prefVal(j, "offline_meta") ?: "[]")
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("kind") != "area" || o.optString("name").contains("(auto)")) continue
                val w = o.getDouble("w"); val e = o.getDouble("e"); val s = o.getDouble("s"); val n = o.getDouble("n")
                out.add(Area(o.optString("name"), (s + n) / 2, (w + e) / 2, ((n - s) / 2 * 111.0).coerceIn(2.0, 60.0)))
            }
        } catch (_: Throwable) {}
        return out
    }

    /** After a restore: offer to download again the map areas that were on the other device (Wi-Fi only, in the background). */
    fun afterRestore(act: android.app.Activity, j: JSONObject, then: () -> Unit) {
        val areas = try { areasIn(j) } catch (_: Throwable) { emptyList() }
        if (areas.isEmpty() || Prefs.mapboxToken(act).isBlank()) { then(); return }
        com.nova.navigation.TBuilder(act)
            .setTitle("Download the map areas again?")
            .setMessage(T.t("Offline map pictures cannot be copied in a backup. The device that made it had these areas:") + "\n\n" + areas.joinToString("\n") { "• " + it.name } +
                "\n\n" + T.t("They download again on Wi-Fi in the background."))
            .setCancelable(false)
            .setNegativeButton("No") { _, _ -> then() }
            .setPositiveButton("Yes, download") { _, _ -> downloadAreas(act.applicationContext, areas, 0); then() }
            .show()
    }

    private fun downloadAreas(c: Context, areas: List<Area>, i: Int) {
        if (i >= areas.size) return
        val a = areas[i]
        try {
            OfflineMaps.download(c, a.name, com.mapbox.geojson.Point.fromLngLat(a.lon, a.lat), a.km, { }, "wifi") { err ->
                NovaLog.info("OFFLINE", "Map area ${a.name} after the restore: ${err ?: "downloaded"}")
                downloadAreas(c, areas, i + 1)
            }
        } catch (e: Throwable) { NovaLog.warn("OFFLINE", "Map area ${a.name} not started: ${e.message}") }
    }

    /** Build 94: restores at once (device settings stay as on this device), then shows a short scrollable card. */
    fun restoreNow(act: android.app.Activity, j: JSONObject, onDone: () -> Unit) {
        try {
            val skipped = restore(act, j, false)
            val sv = android.widget.ScrollView(act)
            val tv = android.widget.TextView(act).apply {
                text = (if (skipped > 0) T.t("Restored") + " ($skipped " + T.t("values skipped, see Issues & history") + ")\n\n" else "") + describe(j)
                textSize = 15f; setPadding(Ui.dp(act, 22), Ui.dp(act, 8), Ui.dp(act, 22), Ui.dp(act, 8))
            }
            sv.addView(tv)
            com.nova.navigation.TBuilder(act)
                .setTitle("Restored ✔")
                .setView(sv)
                .setCancelable(false)
                .setPositiveButton("OK") { _, _ -> afterRestore(act, j, onDone) }
                .show()
        } catch (e: Throwable) {
            NovaLog.error("BACKUP", "Restore failed", e)
            T.toast(act, "The restore failed. See Issues & history.", android.widget.Toast.LENGTH_LONG).show()
            onDone()
        }
    }
}
