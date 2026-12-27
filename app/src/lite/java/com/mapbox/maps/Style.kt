package com.mapbox.maps

import android.graphics.Bitmap
import com.mapbox.bindgen.Expected
import com.mapbox.bindgen.Value
import com.mapbox.maps.extension.style.layers.Layer
import com.mapbox.maps.extension.style.layers.generated.CircleLayer
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.RasterLayer
import com.mapbox.maps.extension.style.layers.generated.SymbolLayer
import com.mapbox.maps.extension.style.sources.Source
import com.mapbox.maps.extension.style.sources.generated.RasterSource
import org.json.JSONArray
import org.json.JSONObject

/** Nova Lite: the style is a plain list of sources, layers and pictures that Nova's own map view draws. */
class Style internal constructor(internal val baseUri: String) {
    internal val sources = LinkedHashMap<String, Source>()
    internal val layers = ArrayList<Layer>()
    private val images = HashMap<String, Image>()
    private val bitmaps = HashMap<String, Bitmap?>()
    @Volatile internal var changed = 0

    internal fun touch() { changed++; onChanged?.invoke() }
    internal var onChanged: (() -> Unit)? = null

    val styleLayers: List<StyleObjectInfo>
        get() = layers.map { StyleObjectInfo(it.layerId, it.kind) }

    fun styleSourceExists(id: String): Boolean = sources.containsKey(id)
    fun styleLayerExists(id: String): Boolean = layers.any { it.layerId == id }

    fun removeStyleLayer(id: String) { layers.removeAll { it.layerId == id }; touch() }
    fun removeStyleSource(id: String) { sources.remove(id); touch() }

    fun addStyleImage(
        imageId: String, scale: Float, image: Image, sdf: Boolean, stretchX: List<Any>, stretchY: List<Any>, content: Any?
    ) {
        images[imageId] = image
        bitmaps.remove(imageId)
        touch()
    }

    /** The picture for an image name, made once from the pixels the shared code gave. */
    internal fun bitmapFor(id: String): Bitmap? {
        if (bitmaps.containsKey(id)) return bitmaps[id]
        val img = images[id]
        val bm = if (img == null) null else try {
            val b = Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888)
            img.data.buffer.rewind()
            b.copyPixelsFromBuffer(img.data.buffer)
            b
        } catch (_: Throwable) { null }
        bitmaps[id] = bm
        return bm
    }

    fun setStyleLayerProperty(id: String, prop: String, v: Value) {
        val l = layers.firstOrNull { it.layerId == id } ?: return
        if (prop == "visibility") { l.visible = v.contents.toString() != "none"; touch() }
    }

    fun getStyleLayerProperty(id: String, prop: String): StylePropertyValue =
        throw IllegalStateException("not available in Nova Lite")

    fun addStyleSource(id: String, v: Value) { /* vector sources are not drawn in Nova Lite */ }

    fun addStyleLayer(v: Value, pos: LayerPosition) { /* vector layers are not drawn in Nova Lite */ }

    fun setStyleSourceProperty(id: String, prop: String, v: Value) {
        val s = sources[id]
        if (s is RasterSource && prop == "tiles") {
            val raw = v.contents
            val list = ArrayList<String>()
            if (raw is JSONArray) for (i in 0 until raw.length()) list.add(raw.getString(i))
            if (list.isNotEmpty()) { s.tilesList = list; touch() }
        }
    }

    @PublishedApi internal fun rawSource(id: String): Source? = sources[id]

    internal fun putSource(s: Source) { sources[s.sourceId] = s; touch() }

    internal fun putLayer(l: Layer, index: Int?) {
        layers.removeAll { it.layerId == l.layerId }
        if (index == null || index >= layers.size) layers.add(l) else layers.add(index.coerceAtLeast(0), l)
        touch()
    }

    internal fun putLayerBelow(l: Layer, below: String) {
        layers.removeAll { it.layerId == l.layerId }
        val i = layers.indexOfFirst { it.layerId == below }
        if (i < 0) layers.add(l) else layers.add(i, l)
        touch()
    }

    companion object {
        const val MAPBOX_STREETS = "mapbox://styles/mapbox/streets-v12"
        const val DARK = "mapbox://styles/mapbox/dark-v11"
        const val SATELLITE = "mapbox://styles/mapbox/satellite-v9"
        const val SATELLITE_STREETS = "mapbox://styles/mapbox/satellite-streets-v12"
    }
}
