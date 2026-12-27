package com.nova.navigation

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Self-update from GitHub Releases: check, download, verify SHA-256, one tap to install. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/thescorpio007/nova-navigation/releases/latest"
    // Nova Lite has its own releases (tag lite-N, marked pre-release so the normal apps never see them)
    private const val LIST = "https://api.github.com/repos/thescorpio007/nova-navigation/releases?per_page=20"
    private val http = OkHttpClient.Builder().addInterceptor(NetShare.interceptor)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    @Volatile var lastError: String = ""

    class Info(val build: Int, val apkUrl: String, val shaUrl: String, val pageUrl: String, val lite: Boolean = false)

    fun currentBuild(c: Context): Int = (BuildInfo.label(c).filter { it.isDigit() }.toIntOrNull()) ?: 0

    /** Returns the newer release, or null when up to date or when the check failed. */
    fun check(c: Context, lite: Boolean = NovaFlavor.LITE, force: Boolean = false): Info? = try {
        http.newCall(Request.Builder().url(if (lite) LIST else LATEST).header("User-Agent", "NovaNavigation").build()).execute().use { r ->
            Prefs.setLastUpdateCheck(c, System.currentTimeMillis())
            if (!r.isSuccessful) {
                NovaLog.warn("UPDATE", "Check: HTTP ${r.code}")
                null
            } else {
                val text = r.body?.string() ?: "{}"
                val j: JSONObject = if (lite) {
                    val arr = org.json.JSONArray(text)
                    var pick = JSONObject()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        if (o.optString("tag_name").startsWith("lite-")) { pick = o; break }
                    }
                    pick
                } else JSONObject(text)
                val tag = j.optString("tag_name")
                val build = tag.removePrefix("build-").removePrefix("lite-").toIntOrNull() ?: 0
                if (!force) Prefs.setUpdateSeen(c, build)
                var apk = ""
                var sha = ""
                val assets = j.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name")
                    if (n.endsWith(".apk")) apk = a.optString("browser_download_url")
                    if (n.endsWith(".sha256")) sha = a.optString("browser_download_url")
                }
                if ((force || build > currentBuild(c)) && apk.isNotEmpty()) {
                    NovaLog.info("UPDATE", "New build $build available")
                    Info(build, apk, sha, j.optString("html_url"), lite)
                } else {
                    NovaLog.info("UPDATE", "Up to date (build ${currentBuild(c)})")
                    null
                }
            }
        }
    } catch (e: Throwable) {
        NovaLog.warn("UPDATE", "Check failed: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    /** Downloads and verifies the APK. Returns the file or null (reason is logged). */
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    fun download(c: Context, info: Info, onProgress: ((Int) -> Unit)? = null): File? {
        if (!busy.compareAndSet(false, true)) { lastError = "A download is already running"; return null }
        try { return downloadOnce(c, info, onProgress) } finally { busy.set(false) }
    }

    private fun downloadOnce(c: Context, info: Info, onProgress: ((Int) -> Unit)? = null): File? = try {
        lastError = ""
        val dir = File(c.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val finalFile = File(dir, (if (info.lite) "NovaNavigationLite-build-" else "NovaNavigation-build-") + "${info.build}.apk")
        val out = File(dir, (if (info.lite) "NovaNavigationLite-build-" else "NovaNavigation-build-") + "${info.build}.apk.part")
        out.delete()
        http.newCall(Request.Builder().url(info.apkUrl).build()).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("download HTTP ${r.code}")
            val total = r.body!!.contentLength()
            r.body!!.byteStream().use { i -> out.outputStream().use { o ->
                val buf = ByteArray(1 shl 16); var done = 0L; var last = -1
                while (true) {
                    val n = i.read(buf); if (n < 0) break
                    o.write(buf, 0, n); done += n
                    if (total > 0 && onProgress != null) { val p = (done * 100 / total).toInt(); if (p != last) { last = p; onProgress(p) } }
                }
            } }
        }
        if (info.shaUrl.isNotEmpty()) {
            val expected = http.newCall(Request.Builder().url(info.shaUrl).build()).execute().use {
                (it.body?.string() ?: "").trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: ""
            }
            val actual = MessageDigest.getInstance("SHA-256").let { md ->
                out.inputStream().use { s ->
                    val buf = ByteArray(1 shl 16)
                    while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
            if (expected != actual) {
                out.delete()
                throw RuntimeException("checksum does not match - update refused")
            }
        } else {
            NovaLog.warn("UPDATE", "No checksum file in the release; installing without verification")
        }
        finalFile.delete()
        if (!out.renameTo(finalFile)) throw RuntimeException("could not finish the file")
        // Keep a copy in the main Download folder, like the other Nova apps.
        DownloadStore.copyFile(c, "Updates", finalFile.name, finalFile, "application/vnd.android.package-archive")
        finalFile
    } catch (e: Throwable) {
        NovaLog.error("UPDATE", "Download failed", e)
        lastError = (e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")).take(120)
        null
    }

    fun install(c: Context, apk: File) {
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.files", apk)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        c.startActivity(i)
    }
}
