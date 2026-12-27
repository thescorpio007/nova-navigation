package com.mapbox.maps

import com.mapbox.bindgen.DataRef
import com.mapbox.bindgen.Expected
import com.mapbox.geojson.Feature
import com.mapbox.geojson.Point

/** Nova Lite: the simple data types of the map engine, with the same names and shapes the shared code uses. */
class ScreenCoordinate(val x: Double, val y: Double)

class ScreenBox(val min: ScreenCoordinate, val max: ScreenCoordinate)

class RenderedQueryGeometry(val box: ScreenBox)

class RenderedQueryOptions(val layerIds: List<String>?, val filter: Any?)

class QueriedFeature(val feature: Feature)

class QueriedRenderedFeature(val queriedFeature: QueriedFeature)

class EdgeInsets(val top: Double, val left: Double, val bottom: Double, val right: Double)

class CameraOptions private constructor(
    val center: Point?, val zoom: Double?, val bearing: Double?, val pitch: Double?, val padding: EdgeInsets?
) {
    class Builder {
        private var c: Point? = null
        private var z: Double? = null
        private var b: Double? = null
        private var p: Double? = null
        private var pad: EdgeInsets? = null
        fun center(v: Point?): Builder { c = v; return this }
        fun zoom(v: Double?): Builder { z = v; return this }
        fun bearing(v: Double?): Builder { b = v; return this }
        fun pitch(v: Double?): Builder { p = v; return this }
        fun padding(v: EdgeInsets?): Builder { pad = v; return this }
        fun build(): CameraOptions = CameraOptions(c, z, b, p, pad)
    }
}

class CameraState(val center: Point, val padding: EdgeInsets, val zoom: Double, val bearing: Double, val pitch: Double)

class Image(val width: Int, val height: Int, val data: DataRef)

class LayerPosition(val above: String?, val below: String?, val at: Int?)

enum class MapLoadingErrorType { STYLE, SOURCE, TILE, SPRITE, GLYPHS }

class MapLoadingError(val type: MapLoadingErrorType, val message: String, val sourceId: String?)

fun interface MapLoadingErrorCallback {
    fun run(error: MapLoadingError)
}

class StyleObjectInfo(val id: String, val type: String)

class StylePropertyValue(val value: com.mapbox.bindgen.Value)

enum class GlyphsRasterizationMode { NO_GLYPHS_RASTERIZED_LOCALLY, IDEOGRAPHS_RASTERIZED_LOCALLY, ALL_GLYPHS_RASTERIZED_LOCALLY }

class TilesetDescriptorOptions private constructor(internal val style: String, internal val minZ: Int, internal val maxZ: Int) {
    class Builder {
        private var s = ""
        private var lo = 0
        private var hi = 0
        fun styleURI(s: String): Builder { this.s = s; return this }
        fun minZoom(z: Byte): Builder { lo = z.toInt(); return this }
        fun maxZoom(z: Byte): Builder { hi = z.toInt(); return this }
        fun build(): TilesetDescriptorOptions = TilesetDescriptorOptions(s, lo, hi)
    }
}

/** Nova Lite: what one saved style of an offline area is made of. */
class LiteDescriptor(val style: String, val minZoom: Int, val maxZoom: Int)


class StylePackLoadOptions private constructor() {
    class Builder {
        fun glyphsRasterizationMode(m: GlyphsRasterizationMode): Builder = this
        fun acceptExpired(b: Boolean): Builder = this
        fun build(): StylePackLoadOptions = StylePackLoadOptions()
    }
}

class StylePackError(val message: String)

class OfflineManager {
    fun createTilesetDescriptor(o: TilesetDescriptorOptions): Any = LiteDescriptor(o.style, o.minZ, o.maxZ)

    fun loadStylePack(
        uri: String, o: StylePackLoadOptions, progress: (Any) -> Unit, callback: (Expected<StylePackError, Any>) -> Unit
    ) {
        callback(Expected.createValue<StylePackError, Any>(Any()))
    }
}
