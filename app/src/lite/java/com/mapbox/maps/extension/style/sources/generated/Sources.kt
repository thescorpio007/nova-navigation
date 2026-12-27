package com.mapbox.maps.extension.style.sources.generated

import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.Geometry
import com.mapbox.maps.extension.style.sources.Source

class GeoJsonSource(id: String) : Source(id) {
    @Volatile var features: List<Feature> = emptyList()
    @Volatile var version = 0

    fun featureCollection(fc: FeatureCollection): GeoJsonSource {
        features = fc.features() ?: emptyList()
        version++
        return this
    }

    fun geometry(g: Geometry): GeoJsonSource {
        features = listOf(Feature.fromGeometry(g))
        version++
        return this
    }

    fun feature(f: Feature): GeoJsonSource {
        features = listOf(f)
        version++
        return this
    }
}

fun geoJsonSource(id: String, block: GeoJsonSource.() -> Unit): GeoJsonSource = GeoJsonSource(id).apply(block)

class RasterSource(id: String) : Source(id) {
    @Volatile var tilesList: List<String> = emptyList()
    var size = 256L
    var maxZ = 22L

    fun tiles(l: List<String>): RasterSource { tilesList = l; return this }
    fun tileSize(s: Long): RasterSource { size = s; return this }
    fun maxzoom(z: Long): RasterSource { maxZ = z; return this }
}

fun rasterSource(id: String, block: RasterSource.() -> Unit): RasterSource = RasterSource(id).apply(block)
