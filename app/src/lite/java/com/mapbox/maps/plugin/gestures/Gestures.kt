package com.mapbox.maps.plugin.gestures

import com.mapbox.android.gestures.MoveGestureDetector
import com.mapbox.geojson.Point
import com.mapbox.maps.MapView
import com.mapbox.maps.MapboxMap

fun interface OnMapClickListener {
    fun onMapClick(point: Point): Boolean
}

fun interface OnMapLongClickListener {
    fun onMapLongClick(point: Point): Boolean
}

interface OnMoveListener {
    fun onMoveBegin(detector: MoveGestureDetector)
    fun onMove(detector: MoveGestureDetector): Boolean
    fun onMoveEnd(detector: MoveGestureDetector)
}

class GesturesSettings {
    var rotateEnabled: Boolean = true
    var pitchEnabled: Boolean = true
    var scrollEnabled: Boolean = true
    var pinchToZoomEnabled: Boolean = true
    var doubleTapToZoomInEnabled: Boolean = true
}

class GesturesPlugin {
    internal val moveListeners = ArrayList<OnMoveListener>()
    internal val settings = GesturesSettings()

    fun addOnMoveListener(l: OnMoveListener) { if (!moveListeners.contains(l)) moveListeners.add(l) }
    fun removeOnMoveListener(l: OnMoveListener) { moveListeners.remove(l) }
    fun updateSettings(block: GesturesSettings.() -> Unit) { settings.block() }
}

val MapView.gestures: GesturesPlugin get() = gesturesPlugin

fun MapboxMap.addOnMapClickListener(l: OnMapClickListener) { if (!clickListeners.contains(l)) clickListeners.add(l) }

fun MapboxMap.removeOnMapClickListener(l: OnMapClickListener) { clickListeners.remove(l) }

fun MapboxMap.addOnMapLongClickListener(l: OnMapLongClickListener) { if (!longClickListeners.contains(l)) longClickListeners.add(l) }
