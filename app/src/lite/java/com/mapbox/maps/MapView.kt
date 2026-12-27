package com.mapbox.maps

import android.content.Context
import android.widget.FrameLayout
import com.mapbox.bindgen.Expected
import com.mapbox.common.Cancelable
import com.mapbox.geojson.Point
import com.mapbox.maps.plugin.compass.CompassPlugin
import com.mapbox.maps.plugin.gestures.GesturesPlugin
import com.mapbox.maps.plugin.gestures.OnMapClickListener
import com.mapbox.maps.plugin.gestures.OnMapLongClickListener
import com.mapbox.maps.plugin.locationcomponent.LocationComponentPlugin
import com.mapbox.maps.plugin.scalebar.ScaleBarPlugin

/** Nova Lite: the map for old chips. It is a normal view that draws map pictures (tiles), lines, circles and pins on a canvas. */
class MapInitOptions(val context: Context, val textureView: Boolean = false)

class MapView(context: Context, options: MapInitOptions) : FrameLayout(context) {
    internal val gesturesPlugin = GesturesPlugin()
    internal val locationPlugin = LocationComponentPlugin()
    internal val compassPlugin = CompassPlugin()
    internal val scalebarPlugin = ScaleBarPlugin { redraw() }
    internal val canvasView = LiteCanvas(context, this)
    val mapboxMap: MapboxMap = MapboxMap(this)

    init {
        addView(canvasView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun redraw() { canvasView.invalidate() }
}

class MapboxMap internal constructor(private val mv: MapView) {
    internal val clickListeners = ArrayList<OnMapClickListener>()
    internal val longClickListeners = ArrayList<OnMapLongClickListener>()
    internal val errorCallbacks = ArrayList<MapLoadingErrorCallback>()

    val style: Style? get() = mv.canvasView.style

    val cameraState: CameraState get() = mv.canvasView.cameraState()

    fun setCamera(o: CameraOptions) { mv.canvasView.applyCamera(o) }

    fun pixelForCoordinate(p: Point): ScreenCoordinate = mv.canvasView.pixelFor(p)

    fun coordinateForPixel(s: ScreenCoordinate): Point = mv.canvasView.pointAt(s.x, s.y)

    fun loadStyle(uri: String, onLoaded: ((Style) -> Unit)? = null) {
        val st = Style(uri)
        mv.canvasView.setStyle(st)
        mv.post { try { onLoaded?.invoke(st) } catch (e: Throwable) { com.nova.navigation.NovaLog.error("MAP", "Style callback failed", e) } }
    }

    fun subscribeMapLoadingError(cb: MapLoadingErrorCallback): Cancelable {
        errorCallbacks.add(cb)
        return object : Cancelable { override fun cancel() { errorCallbacks.remove(cb) } }
    }

    fun queryRenderedFeatures(
        geometry: RenderedQueryGeometry, options: RenderedQueryOptions,
        callback: (Expected<String, List<QueriedRenderedFeature>>) -> Unit
    ) {
        callback(Expected.createValue(mv.canvasView.query(geometry.box, options.layerIds)))
    }

    internal fun reportError(type: MapLoadingErrorType, msg: String, sourceId: String?) {
        val e = MapLoadingError(type, msg, sourceId)
        for (cb in ArrayList(errorCallbacks)) try { cb.run(e) } catch (_: Throwable) {}
    }
}
