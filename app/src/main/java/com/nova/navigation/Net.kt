package com.nova.navigation

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Small network helper: one retry after a short pause, never throws, always logs. */
object Net {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val slow = http.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

    /** One try only, longer wait; for servers where the caller has other servers to fall back on. */
    fun getJsonOnce(tag: String, url: String): Result {
        if (SimNet.noInternet) return Result(-1, null, "No internet (simulated)")
        val c0 = CarLink.ctx
        val via = if (c0 != null && NetShare.shouldPrefer(c0)) NetShare.fetch("GET", url, emptyMap(), null) else null
        if (via != null) return via
        return try {
            slow.newCall(Request.Builder().url(url).header("User-Agent", "NovaNavigation/1.0 (Android)").build()).execute().use { r ->
                val body = r.body?.string() ?: ""
                NetHealth.ok()
                Result(r.code, try { JSONObject(body) } catch (_: Exception) { null }, null, 0L, body.take(500))
            }
        } catch (e: Throwable) { NetHealth.fail(c0); Result(-1, null, e.javaClass.simpleName + " " + (e.message ?: "")) }
    }

    /** Build 210: the text of a page (no pictures are asked for), at most [maxBytes]; null when it cannot be read. */
    /** Build 213: a page for Nova's web reader; with no internet the linked device reads it over Bluetooth. */
    fun getText(tag: String, url: String, maxBytes: Int = 300_000): String? {
        val d = getTextDirect(tag, url, maxBytes)
        if (d != null || tag != "WEB" || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return d
        return try { BtService.fetch(url, maxBytes) } catch (_: Throwable) { null }
    }

    fun getTextDirect(tag: String, url: String, maxBytes: Int = 300_000): String? {
        if (SimNet.noInternet) return null
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return null
        return try {
            slow.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) NovaNavigation").header("Accept", "text/html,text/plain,application/json").header("Accept-Language", "en,ar;q=0.8,fr;q=0.6").build()).execute().use { r ->
                if (!r.isSuccessful) { NovaLog.warn(tag, "HTTP ${r.code} for a page"); return null }
                val ct = r.header("content-type") ?: ""
                if (ct.isNotEmpty() && !(ct.contains("text") || ct.contains("json") || ct.contains("xml"))) return null
                val src = r.body?.source() ?: return null
                val buf = okio.Buffer()
                while (buf.size < maxBytes && src.read(buf, 8192) != -1L) { }
                buf.readUtf8()
            }
        } catch (e: Throwable) { NovaLog.warn(tag, "Page not read: ${e.javaClass.simpleName}"); null }
    }

    class Result(val code: Int, val json: JSONObject?, val error: String?, val retryAfterS: Long = 0L, val body: String = "")

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun getJson(tag: String, url: String): Result =
        run(tag) { Request.Builder().url(url).header("User-Agent", "NovaNavigation").build() }

    fun getJsonH(tag: String, url: String, headers: Map<String, String>): Result =
        run(tag) {
            val b = Request.Builder().url(url).header("User-Agent", "NovaNavigation")
            headers.forEach { (k, v) -> b.header(k, v) }
            b.build()
        }

    fun postJson(tag: String, url: String, headers: Map<String, String>, body: String): Result =
        run(tag) {
            val b = Request.Builder().url(url).header("User-Agent", "NovaNavigation")
                .post(body.toRequestBody("application/json".toMediaType()))
            headers.forEach { (k, v) -> b.header(k, v) }
            b.build()
        }

    private fun hdrs(r: Request): Map<String, String> = r.headers.names().associateWith { r.header(it) ?: "" }
    private fun bodyOf(r: Request): String? = r.body?.let { b -> val buf = okio.Buffer(); b.writeTo(buf); buf.readUtf8() }

    @Volatile private var lastMainWarn = 0L
    private fun run(tag: String, make: () -> Request): Result {
        if (SimNet.noInternet) return Result(-1, null, "No internet (simulated)")
        var last: Result = Result(-1, null, "no attempt")
        val c0 = CarLink.ctx
        if (c0 != null && NetShare.shouldPrefer(c0)) { val rq = make(); NetShare.fetch(rq.method, rq.url.toString(), hdrs(rq), bodyOf(rq))?.let { return it } }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            // build 202: a web request on the screen thread is refused at once (Android would stop it anyway) and the caller is logged
            val now = System.currentTimeMillis()
            if (now - lastMainWarn > 30_000L) { lastMainWarn = now; NovaLog.warn(tag, "Web request asked on the main thread by: " + Throwable().stackTrace.filter { it.className.startsWith("com.nova.navigation") && !it.className.contains("Net") }.take(4).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber }) }
            return Result(-1, null, "main thread")
        }
        for (attempt in 1..2) {
            try {
                http.newCall(make()).execute().use { r ->
                    val body = r.body?.string() ?: ""
                    val j = try { JSONObject(body) } catch (_: Exception) { null }
                    NetHealth.ok(); NetSource.noteOwn(true)
                    last = Result(r.code, j, null, r.header("retry-after")?.toDoubleOrNull()?.toLong() ?: 0L, body.take(2000))
                    if (r.code in 500..599 && attempt == 1) {
                        NovaLog.warn(tag, "HTTP ${r.code}, retrying")
                    } else {
                        if (!r.isSuccessful) NovaLog.warn(tag, "HTTP ${r.code}")
                        return last
                    }
                }
            } catch (e: Throwable) {
                last = Result(-1, null, e.javaClass.simpleName + " " + (e.message ?: ""))
                NetHealth.fail(c0); NetSource.noteOwn(false)
                NovaLog.warn(tag, "Attempt $attempt failed: ${last.error}")
            }
            if (attempt == 1) Thread.sleep(2000)
        }
        if (last.code == -1 && c0 != null && Prefs.netShareOn(c0)) { val rq = make(); NetShare.fetch(rq.method, rq.url.toString(), hdrs(rq), bodyOf(rq))?.let { return it } }
        return last
    }
}
