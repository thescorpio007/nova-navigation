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

    fun write(c: Context, sub: String, name: String, bytes: ByteArray, mime: String = "text/plain"): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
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
            resolver.openOutputStream(u, "wt")?.use { it.write(bytes) } ?: return false
            true
        } catch (e: Throwable) {
            NovaLog.warn("FILES", "Could not write $sub/$name: ${e.message}")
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
}
