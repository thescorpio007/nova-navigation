package com.mapbox.maps.extension.style.layers.generated

import android.graphics.Color
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.Layer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin

internal fun colorOf(s: String, fallback: Int): Int = try { Color.parseColor(s) } catch (_: Throwable) { fallback }

class SymbolLayer(id: String, source: String) : Layer(id, source, "symbol") {
    internal var imageName: String? = null
    internal var imageExpr: Expression? = null
    internal var allowOverlap = false
    internal var ignorePlacement = false
    internal var iconScale = 1.0
    internal var text: String? = null
    internal var textPx = 16.0
    internal var textCol = Color.BLACK
    internal var haloCol = Color.TRANSPARENT
    internal var haloPx = 0.0
    internal var textOff = listOf(0.0, 0.0)

    fun iconImage(n: String): SymbolLayer { imageName = n; return this }
    fun iconImage(e: Expression): SymbolLayer { imageExpr = e; return this }
    fun iconAllowOverlap(b: Boolean): SymbolLayer { allowOverlap = b; return this }
    fun iconIgnorePlacement(b: Boolean): SymbolLayer { ignorePlacement = b; return this }
    fun iconSize(d: Double): SymbolLayer { iconScale = d; return this }
    fun textField(s: String): SymbolLayer { text = s; return this }
    fun textSize(d: Double): SymbolLayer { textPx = d; return this }
    fun textColor(s: String): SymbolLayer { textCol = colorOf(s, Color.BLACK); return this }
    fun textHaloColor(s: String): SymbolLayer { haloCol = colorOf(s, Color.WHITE); return this }
    fun textHaloWidth(d: Double): SymbolLayer { haloPx = d; return this }
    fun textOffset(l: List<Double>): SymbolLayer { textOff = l; return this }
    fun textAllowOverlap(b: Boolean): SymbolLayer { allowOverlap = b; return this }
    fun textIgnorePlacement(b: Boolean): SymbolLayer { ignorePlacement = b; return this }
    fun minZoom(d: Double): SymbolLayer { minZ = d; return this }
    fun maxZoom(d: Double): SymbolLayer { maxZ = d; return this }
}

fun symbolLayer(id: String, source: String, block: SymbolLayer.() -> Unit): SymbolLayer = SymbolLayer(id, source).apply(block)

class LineLayer(id: String, source: String) : Layer(id, source, "line") {
    internal var color = Color.BLACK
    internal var widthPx = 1.0
    internal var alpha = 1.0
    internal var cap = LineCap.BUTT
    internal var join = LineJoin.MITER

    fun lineColor(s: String): LineLayer { color = colorOf(s, Color.BLACK); return this }
    fun lineColor(c: Int): LineLayer { color = c; return this }
    fun lineWidth(d: Double): LineLayer { widthPx = d; return this }
    fun lineOpacity(d: Double): LineLayer { alpha = d; return this }
    fun lineCap(c: LineCap): LineLayer { cap = c; return this }
    fun lineJoin(j: LineJoin): LineLayer { join = j; return this }
    fun minZoom(d: Double): LineLayer { minZ = d; return this }
    fun maxZoom(d: Double): LineLayer { maxZ = d; return this }
}

fun lineLayer(id: String, source: String, block: LineLayer.() -> Unit): LineLayer = LineLayer(id, source).apply(block)

class CircleLayer(id: String, source: String) : Layer(id, source, "circle") {
    internal var radius = 5.0
    internal var opacity = 1.0
    internal var fill = Color.BLACK
    internal var strokeCol = Color.BLACK
    internal var strokePx = 0.0
    internal var strokeAlpha = 1.0

    fun circleRadius(d: Double): CircleLayer { radius = d; return this }
    fun circleOpacity(d: Double): CircleLayer { opacity = d; return this }
    fun circleColor(s: String): CircleLayer { fill = colorOf(s, Color.BLACK); return this }
    fun circleStrokeColor(s: String): CircleLayer { strokeCol = colorOf(s, Color.BLACK); return this }
    fun circleStrokeWidth(d: Double): CircleLayer { strokePx = d; return this }
    fun circleStrokeOpacity(d: Double): CircleLayer { strokeAlpha = d; return this }
    fun minZoom(d: Double): CircleLayer { minZ = d; return this }
    fun maxZoom(d: Double): CircleLayer { maxZ = d; return this }
}

fun circleLayer(id: String, source: String, block: CircleLayer.() -> Unit): CircleLayer = CircleLayer(id, source).apply(block)

class RasterLayer(id: String, source: String) : Layer(id, source, "raster") {
    internal var alpha = 1.0

    fun rasterOpacity(d: Double): RasterLayer { alpha = d; return this }
    fun minZoom(d: Double): RasterLayer { minZ = d; return this }
    fun maxZoom(d: Double): RasterLayer { maxZ = d; return this }
}

fun rasterLayer(id: String, source: String, block: RasterLayer.() -> Unit): RasterLayer = RasterLayer(id, source).apply(block)
