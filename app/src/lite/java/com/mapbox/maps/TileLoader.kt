package com.mapbox.maps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Nova Lite: loads map pictures (tiles) from the internet, keeps them in memory and on disk. */
internal object TileLoader {
    private var client: OkHttpClient? = null
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4)
    private val mem: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 6).toInt().coerceIn(8 * 1024 * 1024, 48 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pending = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    @Volatile var wanted: Set<String> = emptySet()

    fun init(c: Context) {
        if (client != null) return
        val b = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor(com.nova.navigation.NetShare.interceptor)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", "NovaNavigationLite/1.0 (Android)").build())
            }
        try { b.cache(Cache(File(c.cacheDir, "lite_tiles"), 150L * 1024 * 1024)) } catch (_: Throwable) {}
        client = b.build()
    }

    fun cached(url: String): Bitmap? = synchronized(mem) { mem.get(url) }

    /** Asks for a tile; onLoaded runs on the main thread when it arrived, onFail with a message when it failed. */
    fun request(url: String, opaque: Boolean, onLoaded: () -> Unit, onFail: (String) -> Unit) {
        val cl = client ?: return
        synchronized(pending) {
            if (pending.contains(url)) return
            val f = failedAt[url]
            if (f != null && System.currentTimeMillis() - f < 20_000) return
            pending.add(url)
        }
        pool.execute {
            try {
                if (!wanted.contains(url)) return@execute
                cl.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) {
                        val body = try { (r.body?.string() ?: "").take(160) } catch (_: Throwable) { "" }
                        synchronized(pending) { failedAt[url] = System.currentTimeMillis() }
                        main.post { onFail("Requested resource failed: HTTP status code ${r.code} $body") }
                        return@execute
                    }
                    val o = BitmapFactory.Options().apply { inPreferredConfig = if (opaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888 }
                    val bytes = r.body?.bytes()
                    val bm = if (bytes == null) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                    if (bm == null) {
                        synchronized(pending) { failedAt[url] = System.currentTimeMillis() }
                        main.post { onFail("Tile could not be decoded") }
                    } else {
                        synchronized(mem) { mem.put(url, bm) }
                        main.post { onLoaded() }
                    }
                }
            } catch (e: Throwable) {
                synchronized(pending) { failedAt[url] = System.currentTimeMillis() }
                main.post { onFail("Tile request failed: ${e.javaClass.simpleName} ${e.message}") }
            } finally {
                synchronized(pending) { pending.remove(url) }
            }
        }
    }
}
