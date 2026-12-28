package com.nova.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File

/**
 * Build 170: Nova maps (.novamap) that another app (a file manager, a cable copy, a messenger) put in some folder are taken into
 * Download/NovaNavigation/Maps. The folder is chosen once in Settings 10.19 (Android asks for it, and only that folder is opened).
 * Each file is copied, checked to be a finished Nova map, put in Maps, and only then removed from the chosen folder.
 */
object MapFolder {
    private fun sp(c: Context) = c.getSharedPreferences("map_folder", Context.MODE_PRIVATE)
    fun uri(c: Context): Uri? = sp(c).getString("tree", null)?.let { try { Uri.parse(it) } catch (_: Throwable) { null } }

    fun label(c: Context): String {
        val u = uri(c) ?: return "No folder chosen"
        return try { Uri.decode(DocumentsContract.getTreeDocumentId(u)).substringAfter(':').ifEmpty { "storage" } } catch (_: Throwable) { "chosen folder" }
    }

    fun set(c: Context, u: Uri) {
        try { c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Throwable) {}
        sp(c).edit().putString("tree", u.toString()).apply()
    }

    fun clear(c: Context) {
        uri(c)?.let { try { c.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Throwable) {} }
        sp(c).edit().remove("tree").apply()
    }

    /** Blocking. Returns a short result line. */
    fun scan(c: Context): String {
        val tree = uri(c) ?: return "No folder chosen"
        if (NovaTiles.busy) return "A map job is running: try again later"
        var taken = 0; var skipped = 0; var same = 0
        try {
            val cr = c.contentResolver
            val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val items = ArrayList<Triple<String, String, Long>>()
            cr.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { q ->
                while (q.moveToNext()) items.add(Triple(q.getString(0), q.getString(1) ?: "", q.getLong(2)))
            }
            for ((id, name, size) in items) {
                if (!name.endsWith(".novamap") || size < 1 || !Regex("[A-Za-z0-9._ -]+").matches(name)) continue
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                val pub = File(DownloadStore.folder("Maps"), name)
                if (pub.exists() && pub.length() == size) {
                    try { DocumentsContract.deleteDocument(cr, doc) } catch (_: Throwable) {}
                    same++; continue
                }
                val tmp = File(NovaTiles.dir(c), "$name.in")
                try {
                    if (NovaTiles.dir(c).usableSpace < size * 2 + 100L * 1024 * 1024) { NovaLog.warn("NOVAMAP", "Folder import: not enough space for $name"); skipped++; continue }
                    cr.openInputStream(doc)?.use { i -> tmp.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                    val fin = File(NovaTiles.dir(c), name)
                    NovaTiles.resetDbs()
                    fin.delete()
                    if (!tmp.renameTo(fin) || NovaTiles.readInfo(fin) == null) { fin.delete(); tmp.delete(); skipped++; NovaLog.warn("NOVAMAP", "Folder import: $name is not a finished Nova map"); continue }
                    if (NovaTiles.publish(c, fin)) {
                        taken++
                        try { DocumentsContract.deleteDocument(cr, doc) } catch (_: Throwable) { NovaLog.warn("NOVAMAP", "Folder import: $name was taken but could not be removed from the chosen folder") }
                    } else skipped++
                } catch (e: Throwable) { skipped++; tmp.delete(); NovaLog.warn("NOVAMAP", "Folder import of $name failed: ${e.message}") }
            }
        } catch (e: Throwable) { NovaLog.warn("NOVAMAP", "Folder not read: ${e.message}"); return "The chosen folder could not be read: ${e.message}" }
        NovaTiles.invalidate()
        val r = "Maps taken: $taken · already there: $same · not usable: $skipped"
        if (taken + same + skipped > 0) NovaLog.info("NOVAMAP", "Folder import: $r")
        if (taken > 0) NovaTiles.notifyPublic(c, "$taken map(s) added from ${label(c)}")
        return r
    }
}
