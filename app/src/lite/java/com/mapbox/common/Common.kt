package com.mapbox.common

import android.os.Handler
import android.os.Looper
import com.mapbox.bindgen.Expected
import com.mapbox.geojson.Geometry
import com.mapbox.maps.LiteDescriptor
import com.mapbox.maps.LiteOffline
import kotlin.concurrent.thread

/** Nova Lite: stand-ins of the map engine's offline store. Lite saves Mapbox map pictures (tiles) itself, see LiteOffline. */
interface Cancelable {
    fun cancel()
}

object MapboxOptions {
    @JvmStatic
    var accessToken: String = ""
}

enum class NetworkRestriction { NONE, DISALLOW_ALL, DISALLOW_EXPENSIVE }

class TileRegionError(val message: String)

class TileRegionLoadProgress(val completedResourceCount: Long, val requiredResourceCount: Long, val completedResourceSize: Long = 0L)

class TileRegion(val id: String, val completedResourceSize: Long)

class TileRegionLoadOptions private constructor(internal val geometry: Geometry?, internal val descriptors: List<Any>) {
    class Builder {
        private var g: Geometry? = null
        private var d: List<Any> = emptyList()
        fun geometry(g: Geometry): Builder { this.g = g; return this }
        fun descriptors(d: List<Any>): Builder { this.d = d; return this }
        fun acceptExpired(b: Boolean): Builder = this
        fun networkRestriction(n: NetworkRestriction): Builder = this
        fun build(): TileRegionLoadOptions = TileRegionLoadOptions(g, d)
    }
}

class TileStore private constructor() {
    fun loadTileRegion(
        id: String,
        options: TileRegionLoadOptions,
        progress: (TileRegionLoadProgress) -> Unit,
        callback: (Expected<TileRegionError, TileRegion>) -> Unit
    ): Cancelable {
        val job = LiteOffline.Job()
        val main = Handler(Looper.getMainLooper())
        val geo = options.geometry
        val descs = options.descriptors.filterIsInstance<LiteDescriptor>()
        val token = MapboxOptions.accessToken
        thread {
            val err: String? = try {
                if (geo == null || descs.isEmpty()) "Nova Lite could not read this area."
                else LiteOffline.download(id, geo, descs, token, job) { done, total -> main.post { progress(TileRegionLoadProgress(done, total)) } }
            } catch (e: Throwable) {
                "The offline download failed: ${e.message}"
            }
            main.post {
                if (err != null) callback(Expected.createError(TileRegionError(err)))
                else callback(Expected.createValue(TileRegion(id, LiteOffline.sizeOf(id))))
            }
        }
        return object : Cancelable { override fun cancel() { job.cancelled = true } }
    }

    fun getAllTileRegions(cb: (Expected<TileRegionError, List<TileRegion>>) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        thread {
            val list = try { LiteOffline.regions().map { TileRegion(it.first, it.second) } } catch (_: Throwable) { emptyList() }
            main.post { cb(Expected.createValue(list)) }
        }
    }

    fun removeTileRegion(id: String) { try { LiteOffline.remove(id) } catch (_: Throwable) {} }

    companion object {
        @JvmStatic
        fun create(): TileStore = TileStore()
    }
}
