package com.mapbox.maps.plugin.scalebar

import android.view.Gravity
import com.mapbox.maps.MapView

class ScaleBarSettings {
    var enabled: Boolean = true
    var isMetricUnits: Boolean = true
    var position: Int = Gravity.TOP or Gravity.START
    var marginBottom: Float = 4f
    var marginLeft: Float = 4f
    var marginTop: Float = 4f
    var marginRight: Float = 4f
    var ratio: Float = 0.5f
}

class ScaleBarPlugin(private val onChange: () -> Unit) {
    internal val settings = ScaleBarSettings()
    fun updateSettings(block: ScaleBarSettings.() -> Unit) { settings.block(); onChange() }
}

val MapView.scalebar: ScaleBarPlugin get() = scalebarPlugin
