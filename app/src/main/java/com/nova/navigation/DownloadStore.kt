package com.nova.navigation

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore

/**
 * All Nova Navigation files live in the main Download folder, like the other Nova apps:
 *   Download/NovaNavigation/Logs      issue and history log
 *   Download/NovaNavigation/Reports   status report
 *   Download/NovaNavigation/Updates   downloaded update APKs
 *   Download/NovaNavigation/Backups   (stage 8)
 * No "All files access" is needed: files are written through the system Downloads collection.
 */
object DownloadStore {
    const val ROOT = "NovaNavigation"

    /** Writes a file; when the name is taken by a file another install owns, writes the same file under a dated name. */
    fun write(c: Context, sub: String, name: String, bytes: ByteArray, mime: String = "text/plain"): Boolean {
        if (writeOne(c, sub, name, mime, false) { it.write(bytes) }) return true
        val dot = name.lastIndexOf('.')
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
        val alt = if (dot > 0) name.substring(0, dot) + "-" + stamp + name.substring(dot) else "$name-$stamp"
        return writeOne(c, sub, alt, mime, true) { it.write(bytes) }
    }

    /** Copies a (large) file in small pieces, never loading it whole. */
    fun copyFile(c: Context, sub: String, name: String, src: java.io.File, mime: String): Boolean {
        val copy: (java.io.OutputStream) -> Unit = { o -> src.inputStream().use { i -> i.copyTo(o) } }
        if (writeOne(c, sub, name, mime, false, copy)) return true
        val dot = name.lastIndexOf('.')
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
        val alt = if (dot > 0) name.substring(0, dot) + "-" + stamp + name.substring(dot) else "$name-$stamp"
        return writeOne(c, sub, alt, mime, true, copy)
    }

    private fun writeOne(c: Context, sub: String, name: String, mime: String, logFail: Boolean, body: (java.io.OutputStream) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < 29) {
            // Android 9 and older: write straight into Download/NovaNavigation (needs the storage permission)
            try {
                if (!hasStoragePermission(c)) return false
                val d = legacyDir(sub)
                d.mkdirs()
                val f = java.io.File(d, name)
                f.outputStream().use { body(it) }
                try { android.media.MediaScannerConnection.scanFile(c, arrayOf(f.path), null, null) } catch (_: Throwable) {}
                return true
            } catch (e: Throwable) {
                if (logFail) NovaLog.warn("FILES", "Could not write $sub/$name: ${e.message}")
                return false
            }
        }
        return try {
            val rel = "Download/$ROOT/$sub/"
            val resolver = c.contentResolver
            val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            var uri: android.net.Uri? = null
            resolver.query(
                coll, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                arrayOf(name, rel), null
            )?.use { cur ->
                if (cur.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, cur.getLong(0))
            }
            if (uri == null) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, rel)
                }
                uri = resolver.insert(coll, v)
            }
            val u = uri ?: return false
            resolver.openOutputStream(u, "wt")?.use { body(it) } ?: return false
            true
        } catch (e: Throwable) {
            if (logFail) NovaLog.warn("FILES", "Could not write $sub/$name (also not under a dated name): ${e.message}")
            false
        }
    }

    /** Refresh the log and status report in Download/NovaNavigation. */
    fun exportAll(c: Context) {
        write(c, "Logs", "nova-events.log", NovaLog.read().toByteArray())
        write(c, "Reports", "status.md", Report.status(c).toByteArray(), "text/markdown")
        write(c, "Reports", "trips-report.md", Trips.report(c).toByteArray(), "text/markdown")
        write(c, "Reports", "trips.csv", Trips.csv(c).toByteArray(), "text/csv")
    }

    fun folder(sub: String)  = legacyDir(sub)

    /** Build 188: the real save time of a kept old map from the file-name suffix "-yyyyMMdd-HHmm" (else the file time). */
    fun stampOf(f: java.io.File): Long {
        val m = Regex("-(\\d{8}-\\d{4})\\.[A-Za-z0-9]+$").find(f.name) ?: return f.lastModified()
        return try { java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).parse(m.groupValues[1])!!.time } catch (_: Throwable) { f.lastModified() }
    }

    private fun legacyDir(sub: String): java.io.File =
        java.io.File(java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), ROOT), sub)

    /** Android 10 and newer need no permission here; Android 9 and older need the storage permission. */
    fun hasStoragePermission(c: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 || androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private val FOLDERS = listOf(
        "Logs" to "Issue and history log, crash file.",
        "Reports" to "Status report, trips report and trips table.",
        "Updates" to "Downloaded update files.",
        "Backups" to "Password-locked backups (.novanav).",
        "Brain" to "Brain rules and history.",
        "TripRecords" to "Trip records made by the recorder.",
        "Maps" to "Nova offline maps (.novamap). Maps put here by hand are found at the next start; use Settings 10.12 to let Nova take maps from another folder.",
        "RoutingPacks" to "Routing packs (.novapack): the country roads Nova uses to find routes without internet. A copy is kept here; Nova restores it if the app data is cleared.",
        "MapItems" to "A copy of the offline map items (petrol, food, cameras and more).",
        "Trips" to "A copy of the trip history (trips.json).",
        "Countries" to "One list per country (for example ARE.json) of its routing pack, country map and map items.",
        "Transfer/To other phone" to "Put files here: they are sent by themselves to every trusted phone linked by code (Settings 16.1 must be on).",
        "Transfer/From other phone" to "Files that arrive from a trusted linked phone."
    )

    /** Build 95: creates Download/NovaNavigation and its folders straight after installation, each with a short note. */
    fun ensureFolders(c: Context) {
        for ((sub, what) in FOLDERS) {
            try {
                if (Build.VERSION.SDK_INT < 29 && !hasStoragePermission(c)) return
                // build 202: the file is looked for by its path too (after a reinstall the system hides it from the app, and a second README (1).txt was made each time)
                if (java.io.File(legacyDir(sub), "README.txt").exists()) continue
                if (Build.VERSION.SDK_INT >= 29 && find(c, sub, "README.txt") != null) continue
                write(c, sub, "README.txt", ("Nova Navigation: $sub\n$what\nThis folder is made by the app. Do not rename it.\n").toByteArray())
            } catch (_: Throwable) {}
        }
    }

    private fun find(c: Context, sub: String, name: String): android.net.Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        var uri: android.net.Uri? = null
        c.contentResolver.query(
            coll, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
            arrayOf(name, "Download/$ROOT/$sub/"), null
        )?.use { cur -> if (cur.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, cur.getLong(0)) }
        return uri
    }

    /** The content address of a file Nova wrote in Download/NovaNavigation/[sub], for sharing; null if it is gone. */
    fun uriOf(c: Context, sub: String, name: String): android.net.Uri? = try {
        if (Build.VERSION.SDK_INT < 29) {
            val f = java.io.File(legacyDir(sub), name)
            if (f.exists()) androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.files", f) else null
        } else find(c, sub, name)
    } catch (_: Throwable) { null }

    /** Size of a file Nova wrote in Download/NovaNavigation/[sub]; -1 if it is not there. */
    fun sizeOf(c: Context, sub: String, name: String): Long = try {
        if (Build.VERSION.SDK_INT < 29) java.io.File(legacyDir(sub), name).let { if (it.exists()) it.length() else -1L }
        else {
            val u = find(c, sub, name)
            if (u == null) -1L else c.contentResolver.openAssetFileDescriptor(u, "r")?.use { it.length } ?: -1L
        }
    } catch (_: Throwable) { -1L }

    /** Deletes a file Nova wrote (only Nova's own files can be deleted this way). */
    fun delete(c: Context, sub: String, name: String): Boolean = try {
        if (Build.VERSION.SDK_INT < 29) java.io.File(legacyDir(sub), name).delete()
        else {
            val u = find(c, sub, name)
            if (u == null) false else c.contentResolver.delete(u, null, null) > 0
        }
    } catch (e: Throwable) { NovaLog.warn("FILES", "Could not delete $sub/$name: ${e.message}"); false }

    /** Build 170: backups, update files and logs that older builds kept in Android/data/.../files are copied to Download (when missing there) and removed from the app folder. */
    fun cleanPrivate(c: Context) {
        try {
            val base = c.getExternalFilesDir(null) ?: return
            for ((priv, sub, mime) in listOf(Triple("backups", "Backups", "application/octet-stream"), Triple("updates", "Updates", "application/vnd.android.package-archive"), Triple("logs", "Logs", "text/plain"))) {
                val dir = java.io.File(base, priv)
                for (f in dir.listFiles() ?: emptyArray()) {
                    if (!f.isFile) continue
                    if (f.name.endsWith(".part")) { f.delete(); continue }
                    if (sizeOf(c, sub, f.name) == f.length() || (f.length() > 0 && copyFile(c, sub, f.name, f, mime))) f.delete()
                }
            }
        } catch (e: Throwable) { NovaLog.warn("FILES", "Private folders not cleaned: ${e.message}") }
    }
}
