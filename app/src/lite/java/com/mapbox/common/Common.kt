package com.mapbox.common

import com.mapbox.bindgen.Expected
import com.mapbox.geojson.Geometry

/** Nova Lite: offline map downloads of the map engine are not available; these stand-ins answer with a clear message. */
interface Cancelable {
    fun cancel()
}

object MapboxOptions {
    @JvmStatic
    var accessToken: String = ""
}

enum class NetworkRestriction { NONE, DISALLOW_ALL, DISALLOW_EXPENSIVE }

class TileRegionError(val message: String)

class TileRegionLoadProgress(val completedResourceCount: Long, val requiredResourceCount: Long)

class TileRegion(val id: String, val completedResourceSize: Long)

class TileRegionLoadOptions private constructor() {
    class Builder {
        fun geometry(g: Geometry): Builder = this
        fun descriptors(d: List<Any>): Builder = this
        fun acceptExpired(b: Boolean): Builder = this
        fun networkRestriction(n: NetworkRestriction): Builder = this
        fun build(): TileRegionLoadOptions = TileRegionLoadOptions()
    }
}

class TileStore private constructor() {
    fun loadTileRegion(
        id: String,
        options: TileRegionLoadOptions,
        progress: (TileRegionLoadProgress) -> Unit,
        callback: (Expected<TileRegionError, TileRegion>) -> Unit
    ): Cancelable {
        callback(Expected.createError(TileRegionError("Offline map downloads are not available in Nova Lite yet.")))
        return object : Cancelable { override fun cancel() {} }
    }

    fun getAllTileRegions(cb: (Expected<TileRegionError, List<TileRegion>>) -> Unit) {
        cb(Expected.createValue(emptyList()))
    }

    fun removeTileRegion(id: String) {}

    companion object {
        @JvmStatic
        fun create(): TileStore = TileStore()
    }
}
