package com.mapbox.maps.extension.style.layers

import com.mapbox.maps.Style

abstract class Layer(val layerId: String, val sourceId: String, internal val kind: String) {
    @Volatile internal var visible = true
    internal var minZ: Double? = null
    internal var maxZ: Double? = null
}

fun Style.addLayer(layer: Layer) { putLayer(layer, null) }

fun Style.addLayerAt(layer: Layer, index: Int) { putLayer(layer, index) }

fun Style.addLayerBelow(layer: Layer, below: String) { putLayerBelow(layer, below) }
