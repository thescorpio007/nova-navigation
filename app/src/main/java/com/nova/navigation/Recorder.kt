package com.nova.navigation

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.PixelCopy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Build 68: the trip recorder (Settings 21). Separate from the Brain. While a trip is recorded it writes:
 *  1 position and speed, 2 banner / lanes / alerts, 3 voice messages, 4 GPS and satellites, 5 route / off-route / reroutes,
 *  6 errors and supervisor lines, 7 screen pictures, 8 a contact-sheet PDF, 9 the Settings values (no keys).
 * One ZIP per trip goes to Download/NovaNavigation/TripRecords. Nothing is sent anywhere by itself.
 */
object Recorder {
    const val LIMIT_BYTES = 200L * 1024 * 1024
    const val KEEP = 5
    val ITEM_NAMES = listOf(
        "Position and speed", "Banner, lanes and alerts", "Voice messages", "GPS and satellites",
        "Route, off-route and reroutes", "Errors and supervisor lines", "Screen pictures", "PDF contact sheet", "Settings values"
    )

    private class Pic(val file: String, val at: Long, val key: Boolean, val caption: String, val speed: String)

    @Volatile var active = false
        private set
    private var dir: File? = null
    private var startedAt = 0L
    private var startMs = 0L
    private var items: Set<Int> = emptySet()
    private var bytes = 0L
    private var dataW: java.io.Writer? = null
    private var voiceW: java.io.Writer? = null
    private var eventW: java.io.Writer? = null
    private val pics = ArrayList<Pic>()
    private var picN = 0
    private var lastPicAt = 0L
    private var picBusy = false
    private var picStopped = false
    private var lastSpeedText = ""
    private val main = Handler(Looper.getMainLooper())
    private val worker: HandlerThread by lazy { HandlerThread("nova-rec").also { it.start() } }

    /** The newest finished record (file name in TripRecords), or null while it is still being prepared. */
    @Volatile var lastName: String? = null
        private set
    @Volatile var preparing = false
        private set

    fun elapsedS(): Long = if (active) (System.currentTimeMillis() - startMs) / 1000 else 0L

    fun start(act: Activity, chosen: Set<Int>) {
        if (active) return
        val d = File(act.cacheDir, "recorder/" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()))
        d.deleteRecursively(); d.mkdirs(); File(d, "pictures").mkdirs()
        dir = d; items = chosen; startMs = System.currentTimeMillis(); startedAt = startMs
        bytes = 0L; pics.clear(); picN = 0; lastPicAt = 0L; picBusy = false; picStopped = false; lastName = null
        try {
            dataW = File(d, "data.jsonl").bufferedWriter()
            if (3 in items) voiceW = File(d, "voice.txt").bufferedWriter()
            if (5 in items || 2 in items) eventW = File(d, "events.txt").bufferedWriter()
        } catch (e: Throwable) { NovaLog.warn("RECORDER", "Could not open the files: ${e.message}") }
        if (9 in items) writeSettings(act, d)
        active = true
        NovaLog.info("RECORDER", "Recording started, items ${items.sorted().joinToString(",")}")
        event(act, "start", "Recording started", false)
    }

    private fun writeSettings(c: Context, d: File) {
        try {
            val src = Prefs.exportAll(c).optJSONObject("prefs") ?: JSONObject()
            val out = JSONObject()
            val secret = Regex("key|token|pass|secret|pw|auth|relay", RegexOption.IGNORE_CASE)
            val it = src.keys()
            while (it.hasNext()) { val k = it.next(); if (!secret.containsMatchIn(k)) out.put(k, src.get(k)) }
            File(d, "settings.json").writeText(out.toString(1))
            // the Brain rules too (numbers only)
            File(d, "brain.txt").writeText(Brain.RULES.joinToString("\n") { "${it.id}: ${Brain.valueText(c, it)}" })
        } catch (e: Throwable) { NovaLog.warn("RECORDER", "Settings values not written: ${e.message}") }
    }

    /** Called about once a second by the driving screen with the snapshot of the screen state. */
    fun data(act: Activity, snap: JSONObject, speedText: String) {
        if (!active) return
        lastSpeedText = speedText
        try {
            val line = snap.put("t", (System.currentTimeMillis() - startMs) / 1000.0).toString()
            dataW?.write(line); dataW?.write("\n")
            bytes += line.length + 1
        } catch (_: Throwable) {}
        // a picture every 5 s (15 s when the record is getting big)
        val gap = if (bytes > LIMIT_BYTES * 3 / 4) 15_000L else 5_000L
        if (7 in items && !picStopped && System.currentTimeMillis() - lastPicAt >= gap) picture(act, "every ${gap / 1000} s", false)
        flush()
    }

    private var lastFlush = 0L
    private fun flush() {
        val n = System.currentTimeMillis()
        if (n - lastFlush < 5000) return
        lastFlush = n
        try { dataW?.flush(); voiceW?.flush(); eventW?.flush() } catch (_: Throwable) {}
    }

    fun voice(text: String) {
        if (!active) return
        try { voiceW?.write("${(System.currentTimeMillis() - startMs) / 1000}s  $text\n") } catch (_: Throwable) {}
    }

    /** An important change: written to the events file and, with screen pictures on, a picture is taken at once. */
    fun event(act: Activity, kind: String, text: String, picture: Boolean = true) {
        if (!active) return
        val s = (System.currentTimeMillis() - startMs) / 1000
        try { eventW?.write("${s}s  $kind: $text\n") } catch (_: Throwable) {}
        if (picture && 7 in items && !picStopped && System.currentTimeMillis() - lastPicAt >= 1000L) picture(act, "$kind: $text", true)
    }

    private fun picture(act: Activity, caption: String, key: Boolean) {
        if (picBusy || !active) return
        val d = dir ?: return
        if (bytes > LIMIT_BYTES - 6L * 1024 * 1024) {
            picStopped = true
            NovaLog.warn("RECORDER", "The record reached the size limit: no more pictures")
            return
        }
        picBusy = true
        lastPicAt = System.currentTimeMillis()
        if (!mapViewLogged) {
            mapViewLogged = true
            try {
                val found = ArrayList<String>()
                fun walk(v: android.view.View) {
                    if (v is android.view.SurfaceView || v is android.view.TextureView || v.javaClass.simpleName.contains("Map")) found.add(v.javaClass.name)
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
                walk(act.window.decorView)
                NovaLog.info("RECORDER", "Map view types in the window (screen pictures show the map black when it is a SurfaceView): " + found.distinct().joinToString())
            } catch (_: Throwable) {}
        }
        try {
            val w = 540
            val ratio = act.window.decorView.height.toFloat() / act.window.decorView.width.coerceAtLeast(1)
            val h = (w * ratio).toInt().coerceAtLeast(100)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val at = System.currentTimeMillis()
            val sp = lastSpeedText
            if (android.os.Build.VERSION.SDK_INT >= 26) PixelCopy.request(act.window, bmp, { res ->
                if (res == PixelCopy.SUCCESS && active) {
                    try {
                        val name = "pictures/%04d.jpg".format(Locale.US, ++picN)
                        val f = File(d, name)
                        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 60, it) }
                        bytes += f.length()
                        synchronized(pics) { pics.add(Pic(name, at, key, caption, sp)) }
                    } catch (e: Throwable) { NovaLog.warn("RECORDER", "Picture not saved: ${e.message}") }
                }
                bmp.recycle()
                picBusy = false
            }, Handler(worker.looper))
        } catch (e: Throwable) {
            picBusy = false
            NovaLog.warn("RECORDER", "Screen picture failed: ${e.message}")
        }
    }

    /** Stops, builds the contact sheet and the ZIP in the background, and saves it in Download. [done] runs on the main thread with the file name or null. */
    private var mapViewLogged = false

    fun stop(act: Activity, done: (String?) -> Unit) {
        if (!active) { done(lastName); return }
        active = false
        preparing = true
        try { dataW?.close(); voiceW?.close(); eventW?.close() } catch (_: Throwable) {}
        val d = dir ?: run { preparing = false; done(null); return }
        val its = items
        val started = startMs
        val list = synchronized(pics) { ArrayList(pics) }
        val c = act.applicationContext
        NovaLog.info("RECORDER", "Recording stopped after ${(System.currentTimeMillis() - started) / 1000} s; preparing the file")
        thread {
            var name: String? = null
            try {
                if (6 in its) {
                    val from = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(started))
                    val lines = NovaLog.read().lineSequence().filter { it.length > 19 && it.substring(0, 19) >= from }.toList()
                    File(d, "log-errors-and-supervisor.txt").writeText(lines.filter { it.contains("SUPERVISOR") || it.contains("[WARN]") || it.contains("[ERROR]") || it.contains("BRAIN") }.joinToString("\n"))
                }
                if (5 in its) {
                    val from = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(started))
                    val lines = NovaLog.read().lineSequence().filter { it.length > 19 && it.substring(0, 19) >= from }
                        .filter { it.contains("NAV:") || it.contains("TUNNEL") || it.contains("GAP") || it.contains("OFFLINE") }.toList()
                    File(d, "route-log.txt").writeText(lines.joinToString("\n"))
                }
                if (8 in its && 7 in its && list.isNotEmpty()) try { contactSheet(d, list, started) } catch (e: Throwable) { NovaLog.warn("RECORDER", "Contact sheet failed: ${e.message}") }
                File(d, "README.txt").writeText(
                    "Nova Navigation trip record\nBuild ${BuildInfo.label(c)} · started ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(started))}\n" +
                        "Items: " + its.sorted().joinToString(", ") { "$it ${ITEM_NAMES[it - 1]}" } + "\n\n" +
                        "data.jsonl: one line per second (t = seconds from the start).\nevents.txt: important changes. voice.txt: spoken messages. pictures/: screen pictures. contact-sheet.pdf: key moments.\n")
                name = "NovaTrip-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(started)) + ".zip"
                val zip = File(c.cacheDir, name)
                ZipOutputStream(FileOutputStream(zip).buffered()).use { z ->
                    d.walkTopDown().filter { it.isFile }.forEach { f ->
                        z.putNextEntry(ZipEntry(f.relativeTo(d).path.replace('\\', '/')))
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
                val ok = DownloadStore.copyFile(c, "TripRecords", name, zip, "application/zip")
                val size = zip.length()
                zip.delete()
                d.deleteRecursively()
                if (!ok) { NovaLog.warn("RECORDER", "The record could not be saved in Download"); name = null }
                else {
                    addRecord(c, name, size)
                    NovaLog.info("RECORDER", "Record saved: $name (${size / 1024} KB, ${list.size} pictures)")
                }
            } catch (e: Throwable) {
                NovaLog.error("RECORDER", "Could not build the record", e)
                name = null
            }
            preparing = false
            lastName = name
            main.post { done(name) }
        }
    }

    private fun contactSheet(d: File, all: List<Pic>, started: Long) {
        val key = all.filter { it.key }.ifEmpty { all }
        val use = if (key.size > 48) (0 until 48).map { key[it * (key.size - 1) / 47] } else key
        val pdf = PdfDocument()
        val pw = 595; val ph = 842
        val perPage = 6
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 9f }
        val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 13f; isFakeBoldText = true }
        use.chunked(perPage).forEachIndexed { pi, chunk ->
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(pw, ph, pi + 1).create())
            val cv = page.canvas
            cv.drawText("Nova Navigation trip record · key moments · page ${pi + 1}", 24f, 28f, head)
            chunk.forEachIndexed { i, p ->
                val col = i % 3; val row = i / 3
                val cw = 174; val x = 24f + col * (cw + 8); val y = 44f + row * 400
                val bmp = android.graphics.BitmapFactory.decodeFile(File(d, p.file).path) ?: return@forEachIndexed
                val sc = minOf(cw.toFloat() / bmp.width, 358f / bmp.height)
                val bw = bmp.width * sc; val bh = bmp.height * sc
                cv.drawBitmap(bmp, null, android.graphics.RectF(x, y, x + bw, y + bh), null)
                bmp.recycle()
                val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(p.at))
                cv.drawText("$t  ${p.speed}", x, y + 370f, tp)
                cv.drawText(p.caption.take(34), x, y + 381f, tp)
            }
            pdf.finishPage(page)
        }
        FileOutputStream(File(d, "contact-sheet.pdf")).use { pdf.writeTo(it) }
        pdf.close()
    }

    // ---- the list of records (kept: the last 5)
    class Rec(val name: String, val size: Long, val at: Long)

    private fun recFile(c: Context) = File(c.filesDir, "trip_records.json")

    fun records(c: Context): List<Rec> = try {
        val a = JSONArray(recFile(c).readText())
        (0 until a.length()).map { val o = a.getJSONObject(it); Rec(o.getString("n"), o.optLong("s"), o.optLong("t")) }.sortedByDescending { it.at }
    } catch (_: Throwable) { emptyList() }

    private fun saveRecords(c: Context, l: List<Rec>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("n", it.name).put("s", it.size).put("t", it.at)) }
        try { recFile(c).writeText(a.toString()) } catch (_: Throwable) {}
    }

    private fun addRecord(c: Context, name: String, size: Long) = saveRecords(c, listOf(Rec(name, size, System.currentTimeMillis())) + records(c))

    /** More than 5 records: asks before deleting the oldest ones (Cancel is the default). */
    fun trimAsk(act: androidx.appcompat.app.AppCompatActivity) {
        val l = records(act)
        if (l.size <= KEEP) return
        val old = l.drop(KEEP)
        TBuilder(act).setTitle("Delete the oldest trip records?")
            .setMessage("Nova keeps the last $KEEP trip records. ${old.size} older one(s) take ${old.sumOf { it.size } / 1048576} MB: " + old.joinToString { it.name })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Yes, delete") { _, _ -> deleteRecords(act, old) }
            .show()
    }

    fun deleteRecords(c: Context, old: List<Rec>) {
        old.forEach { DownloadStore.delete(c, "TripRecords", it.name) }
        saveRecords(c, records(c).filter { r -> old.none { it.name == r.name } })
        NovaLog.info("RECORDER", "Deleted ${old.size} old record(s)")
    }

    fun share(c: Context, name: String) {
        try {
            val uri = DownloadStore.uriOf(c, "TripRecords", name)
            if (uri == null) { T.toast(c, "That record is no longer in Download.", android.widget.Toast.LENGTH_LONG).show(); return }
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            c.startActivity(android.content.Intent.createChooser(send, T.t("Share the trip record")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            NovaLog.info("RECORDER", "Record shared: $name")
        } catch (e: Throwable) {
            NovaLog.error("RECORDER", "Could not share the record", e)
            T.toast(c, "Could not share the record.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** List of the kept records: tap one to Share or Delete (delete asks first, Cancel default). */
    fun openList(act: androidx.appcompat.app.AppCompatActivity) {
        val l = records(act)
        if (l.isEmpty()) { T.toast(act, "No trip record yet.", android.widget.Toast.LENGTH_LONG).show(); return }
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.US)
        val labels = l.map { fmt.format(Date(it.at)) + " · " + (it.size / 1048576.0).let { m -> String.format(Locale.US, "%.1f MB", m) } }
        TBuilder(act).setTitle("Trip records")
            .setItems(labels.toTypedArray()) { _, i ->
                val r = l[i]
                TBuilder(act).setTitle(labels[i])
                    .setNegativeButton("Close", null)
                    .setNeutralButton("Delete") { _, _ ->
                        TBuilder(act).setTitle("Delete this record?").setMessage("It is removed from Download. This cannot be undone.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Yes, delete") { _, _ -> deleteRecords(act, listOf(r)) }.show()
                    }
                    .setPositiveButton("Share") { _, _ -> share(act, r.name) }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
