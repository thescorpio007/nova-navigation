package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 201: which internet this device uses. When it has its own working Wi-Fi internet but is set to take another device's
 * internet first (Settings 16.6), Nova measures both (a small delay probe and a 256 KB download) and uses the faster one.
 * The device's own Wi-Fi wins when it is at least 1.3 times faster than the Nova link, or when the Nova link fails. While it
 * wins, no request goes to the sharing device, so that device stops serving this one. The measurement repeats every 2 minutes
 * and at every network change. It goes back to the Nova link when the own Wi-Fi gets slower than the link or fails 3 requests in a row.
 * When this device is on the sharing device's own hotspot, Android already carries the internet and the Nova proxy is not needed.
 */
object NetSource {
    @Volatile var useOwn = false; private set
    @Volatile private var lastCheck = 0L
    @Volatile private var lastNet = 0
    @Volatile private var busy = false
    @Volatile private var ownFails = 0
    @Volatile var note = ""; private set
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    private const val BIG = "https://speed.cloudflare.com/__down?bytes=262144"
    private const val SMALL = "https://www.gstatic.com/generate_204"

    /** Called by Net after each own request. 3 failures in a row while the own Wi-Fi is in use: back to the link, measure again. */
    fun noteOwn(ok: Boolean) {
        if (ok) { ownFails = 0; return }
        if (!useOwn) return
        ownFails++
        if (ownFails >= 3) { useOwn = false; ownFails = 0; note = "Own Wi-Fi failed 3 requests: back to the Nova link"; NovaLog.warn("NETSRC", note); lastCheck = 0L }
    }

    /** Called about every 20 s. Starts a measurement when 2 minutes passed or the network changed. */
    fun tick(c: Context) {
        if (Feature.paused(c, "Internet source check")) { useOwn = false; return }
        val relevant = Prefs.netShareOn(c) && Prefs.linkData(c) && Prefs.netShareForce(c) && NetShare.hasInternet(c)
        if (!relevant) { if (useOwn) { useOwn = false }; return }
        val net = try { (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork?.hashCode() ?: 0 } catch (_: Throwable) { 0 }
        val now = SystemClock.elapsedRealtime()
        val changed = net != lastNet
        if (!changed && now - lastCheck < 120_000L) return
        if (busy) return
        lastNet = net; lastCheck = now; busy = true
        thread(name = "nova-netsrc") { try { measure(c); Feature.ok(c, "Internet source check") } catch (e: Throwable) { Feature.fail(c, "Internet source check", e.javaClass.simpleName) } finally { busy = false } }
    }

    private fun get(url: String): Pair<Long, Int>? {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            http.newCall(Request.Builder().url(url).header("User-Agent", "NovaNavigation").build()).execute().use { r ->
                val n = r.body?.bytes()?.size ?: 0
                if (!r.isSuccessful && r.code != 204) null else Pair((SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L), n)
            }
        } catch (_: Throwable) { null }
    }

    private fun measure(c: Context) {
        val d = get(SMALL); val b = get(BIG)
        val ownKbs = if (b != null && b.second > 0) b.second / 1024.0 / (b.first / 1000.0) else 0.0
        if (d == null || b == null) {
            if (useOwn) { useOwn = false; note = "Own Wi-Fi did not answer: Nova link used"; NovaLog.warn("NETSRC", note) }
            return
        }
        var linkKbs = 0.0; var linkMs = -1L
        val t0 = SystemClock.elapsedRealtime()
        val g = NetShare.fetchRaw("GET", SMALL, emptyMap(), null, null)
        if (g != null) {
            linkMs = SystemClock.elapsedRealtime() - t0
            val t1 = SystemClock.elapsedRealtime()
            val r = NetShare.fetchRaw("GET", BIG, emptyMap(), null, null)
            if (r != null && r.bytes.isNotEmpty()) linkKbs = r.bytes.size / 1024.0 / ((SystemClock.elapsedRealtime() - t1).coerceAtLeast(1L) / 1000.0)
        }
        val was = useOwn
        // hysteresis: to switch to the own Wi-Fi it must be 1.3 times faster; once on it, it stays unless it falls below the link
        val own = if (linkKbs <= 0.0) true else if (was) ownKbs >= linkKbs else ownKbs >= linkKbs * 1.3
        useOwn = own
        note = String.format(java.util.Locale.US, "Own Wi-Fi %.0f KB/s, %d ms; Nova link %.0f KB/s, %d ms: using %s", ownKbs, d.first, linkKbs, linkMs, if (own) "the own Wi-Fi" else "the Nova link")
        if (own != was || true) NovaLog.info("NETSRC", note)
        if (own) NetHealth.ok()
    }
}
