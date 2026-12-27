package com.mapbox.maps.plugin.compass

import com.mapbox.maps.MapView

class CompassSettings {
    var enabled: Boolean = false
}

class CompassPlugin {
    internal val settings = CompassSettings()
    fun updateSettings(block: CompassSettings.() -> Unit) { settings.block() }
}

val MapView.compass: CompassPlugin get() = compassPlugin
