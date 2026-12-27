package com.mapbox.maps.plugin.locationcomponent

import com.mapbox.geojson.Point
import com.mapbox.maps.MapView

fun interface OnIndicatorPositionChangedListener {
    fun onIndicatorPositionChanged(point: Point)
}

class LocationComponentSettings {
    var enabled: Boolean = false
    var pulsingEnabled: Boolean = false
}

class LocationComponentPlugin {
    internal val settings = LocationComponentSettings()
    fun updateSettings(block: LocationComponentSettings.() -> Unit) { settings.block() }
}

fun createDefault2DPuck(withBearing: Boolean = false): Any = Any()

val MapView.location: LocationComponentPlugin get() = locationPlugin
