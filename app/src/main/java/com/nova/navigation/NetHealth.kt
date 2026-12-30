package com.nova.navigation

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 173: Nova decides by itself whether the internet works. Android can say "connected" while nothing loads
 * (a mobile signal with no data, a Wi-Fi without internet). Four failed requests in a row with no success in between
 * mean "down". While down, a tiny test request runs at once and then every 30 seconds; one success means "up" again.
 */
object NetHealth {
    @Volatile var down = false; private set
    @Volatile private var fails = 0
    @Volatile private var lastProbe = 0L
    @Volatile private var probing = false
    @Volatile private var since = 0L
    private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()
    private val targets = listOf("https://connectivitycheck.gstatic.com/generate_204", "https://api.mapbox.com/", "https://www.openstreetmap.org/")

    fun ok() { if (fails != 0 || down) { fails = 0; if (down) { down = false; NovaLog.info("NET", "Internet works again (after ${(System.currentTimeMillis() - since) / 1000} s)") } } }

    fun fail(c: Context?) {
        if (SimNet.noInternet) return
        fails++
        if (fails >= 4 && !down) { down = true; since = System.currentTimeMillis(); NovaLog.warn("NET", "Four requests failed in a row: Nova treats the internet as down and uses the saved maps") }
        if (down && c != null) probe(c, false)
    }

    /** Called often and cheap: when down and 30 s passed since the last test, start one in the background. */
    fun tick(c: Context) { if (down) probe(c, false) }

    fun probe(c: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (probing || (!force && now - lastProbe < 30_000L)) return
        probing = true; lastProbe = now
        thread(name = "net-probe") {
            try {
                var good = false
                if (!SimNet.noInternet) for (u in targets) {
                    try { client.newCall(Request.Builder().url(u).head().header("User-Agent", "NovaNavigation").build()).execute().use { good = it.code in 100..599 } } catch (_: Throwable) {}
                    if (good) break
                }
                if (good) ok()
            } catch (_: Throwable) {} finally { probing = false }
        }
    }
}
