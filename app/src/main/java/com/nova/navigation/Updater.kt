package com.nova.navigation

import android.content.Context
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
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
    private const val LIST = "https://api.github.com/repos/thescorpio007/nova-navigation/releases?per_page=100"
    private val http = Compat.http().addInterceptor(NetShare.interceptor)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    @Volatile var lastError: String = ""

    class Info(val build: Int, val apkUrl: String, val shaUrl: String, val pageUrl: String, val lite: Boolean = false)

    fun currentBuild(c: Context): Int = (BuildInfo.label(c).filter { it.isDigit() }.toIntOrNull()) ?: 0

    /** Returns the newer release, or null when up to date or when the check failed. */
    @Volatile private var apiOk = true
    private const val REPO = "https://github.com/thescorpio007/nova-navigation"

    /** Build 222: asks the GitHub API first; when it fails (rate limit 403, no lite release in the list) reads the public releases feed instead. */
    fun check(c: Context, lite: Boolean = NovaFlavor.LITE, force: Boolean = false): Info? {
        if (NovaFlavor.A5) return null
        apiOk = true
        val r = checkApi(c, lite, force)
        if (r != null || apiOk) return r
        return try { viaFeed(c, lite, force) } catch (e: Throwable) {
            NovaLog.warn("UPDATE", "Feed check failed: ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    private fun viaFeed(c: Context, lite: Boolean, force: Boolean): Info? {
        http.newCall(Request.Builder().url("$REPO/releases.atom").header("User-Agent", "NovaNavigation").build()).execute().use { r ->
            if (!r.isSuccessful) { NovaLog.warn("UPDATE", "Feed: HTTP ${r.code}"); return null }
            val text = r.body?.string() ?: ""
            val pre = if (lite) "lite" else "build"
            val best = Regex("releases/tag/" + pre + "-(\\d+)").findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: return null
            Prefs.setLastUpdateCheck(c, System.currentTimeMillis())
            if (!force) Prefs.setUpdateSeen(c, best)
            if (!force && best <= currentBuild(c)) { NovaLog.info("UPDATE", "Up to date (build ${currentBuild(c)}) [feed]"); return null }
            val name = (if (lite) "NovaNavigationLite-build-" else "NovaNavigation-build-") + best
            val base = "$REPO/releases/download/$pre-$best/$name"
            NovaLog.info("UPDATE", "New build $best available [feed]")
            return Info(best, "$base.apk", "$base.sha256", "$REPO/releases/tag/$pre-$best", lite)
        }
    }

    private fun checkApi(c: Context, lite: Boolean, force: Boolean): Info? = try {
        http.newCall(Request.Builder().url(if (lite) LIST else LATEST).header("User-Agent", "NovaNavigation").build()).execute().use { r ->
            Prefs.setLastUpdateCheck(c, System.currentTimeMillis())
            if (!r.isSuccessful) {
                NovaLog.warn("UPDATE", "Check: HTTP ${r.code}")
                apiOk = false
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
                if (tag.isEmpty()) apiOk = false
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
        apiOk = false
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
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        val finalFile = File(dir, (if (info.lite) "NovaNavigationLite-build-" else "NovaNavigation-build-") + "${info.build}.apk")
        val out = File(dir, (if (info.lite) "NovaNavigationLite-build-" else "NovaNavigation-build-") + "${info.build}.apk.part")
        // Build 154: a part of the file already downloaded is kept and the download continues from there
        var have = if (out.exists()) out.length() else 0L
        val req = Request.Builder().url(info.apkUrl)
        if (have > 0) req.header("Range", "bytes=$have-")
        http.newCall(req.build()).execute().use { r ->
            if (!r.isSuccessful) { if (r.code == 416) { out.delete(); throw RuntimeException("download restarts (HTTP 416)") }; throw RuntimeException("download HTTP ${r.code}") }
            val append = r.code == 206 && have > 0
            if (!append) have = 0L
            val total = if (append) have + r.body!!.contentLength() else r.body!!.contentLength()
            r.body!!.byteStream().use { i -> java.io.FileOutputStream(out, append).use { o ->
                val buf = ByteArray(1 shl 16); var done = have; var last = -1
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

    /**
     * Build 154: opens the Android install screen. Tries the normal way, then the other install intent, then Android's PackageInstaller session
     * (for car boxes with a reduced install screen). Returns null when an install screen was started; otherwise the reason (also shown on the screen and logged).
     */
    fun install(c: Context, apk: File): String? {
        val uri = try { FileProvider.getUriForFile(c, "${c.packageName}.files", apk) } catch (e: Throwable) {
            return failInstall(c, "file access: ${e.javaClass.simpleName} ${e.message}")
        }
        var last = ""
        for (act in listOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)) {
            try {
                val i = Intent(act).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (act == Intent.ACTION_INSTALL_PACKAGE) putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                }
                c.startActivity(i)
                NovaLog.info("UPDATE", "The Android install screen opened ($act)")
                return null
            } catch (e: Throwable) {
                last = e.javaClass.simpleName + " " + (e.message ?: "")
                NovaLog.warn("UPDATE", "Install screen $act did not open: $last")
            }
        }
        val s = installSession(c, apk)
        return if (s == null) null else failInstall(c, "no install screen on this device ($last); package installer: $s")
    }

    private fun failInstall(c: Context, why: String): String {
        NovaLog.warn("UPDATE", "Install failed: $why")
        try { android.os.Handler(android.os.Looper.getMainLooper()).post { T.toast(c, T.t("Install failed") + ": " + why.take(140), android.widget.Toast.LENGTH_LONG).show() } } catch (_: Throwable) {}
        return why
    }

    @Suppress("DEPRECATION") private fun pendingIntent(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)

    private var resultRx = false
    private fun installSession(c: Context, apk: File): String? = try {
        val ctx = c.applicationContext
        val pi = ctx.packageManager.packageInstaller
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        val action = "${ctx.packageName}.INSTALL_RESULT"
        if (!resultRx) {
            resultRx = true
            val rx = object : BroadcastReceiver() {
                override fun onReceive(rc: Context, i: Intent) {
                    val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                    val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                    when (st) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            val ai = pendingIntent(i)
                            try { ai?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); if (ai != null) rc.startActivity(ai) } catch (e: Throwable) { failInstall(rc, "confirm screen: ${e.message}") }
                        }
                        PackageInstaller.STATUS_SUCCESS -> NovaLog.info("UPDATE", "The package installer finished the install")
                        else -> failInstall(rc, "package installer status $st $msg")
                    }
                }
            }
            ContextCompat.registerReceiver(ctx, rx, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        pi.openSession(id).use { s ->
            apk.inputStream().use { ins -> s.openWrite("nova.apk", 0, apk.length()).use { o -> ins.copyTo(o); s.fsync(o) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(action).setPackage(ctx.packageName), flags).intentSender)
        }
        NovaLog.info("UPDATE", "The install was handed to the package installer (session $id)")
        null
    } catch (e: Throwable) { e.javaClass.simpleName + " " + (e.message ?: "") }

    /** Build 154: the current signing certificate(s) of an installed app or an APK file, as SHA-256 text. */
    private fun certs(pi: android.content.pm.PackageInfo?): Set<String> {
        if (pi == null) return emptySet()
        val sigs: Array<android.content.pm.Signature> = (if (Build.VERSION.SDK_INT >= 28) pi.signingInfo?.apkContentsSigners else oldSigs(pi)) ?: return emptySet()
        return sigs.map { sg -> MessageDigest.getInstance("SHA-256").digest(sg.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    @Suppress("DEPRECATION") private fun oldSigs(pi: android.content.pm.PackageInfo): Array<android.content.pm.Signature>? = pi.signatures
    @Suppress("DEPRECATION") private fun sigFlag(): Int = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    /** True when the APK is Nova Navigation itself and was signed with the same key as this app. */
    fun sameApp(c: Context, apk: File): Boolean = try {
        val flag = sigFlag()
        val pm = c.packageManager
        val arch = pm.getPackageArchiveInfo(apk.absolutePath, flag)
        val own = pm.getPackageInfo(c.packageName, flag)
        arch != null && arch.packageName == c.packageName && certs(arch).isNotEmpty() && certs(arch).intersect(certs(own)).isNotEmpty()
    } catch (e: Throwable) { NovaLog.warn("UPDATE", "Signature check failed: ${e.message}"); false }
}
