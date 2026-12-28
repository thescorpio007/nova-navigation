package com.nova.navigation

/**
 * Build 160: test switches of the simulation. Nova behaves as if the internet, the Wi-Fi or the GPS were off.
 * Android cannot be told to switch the real radios off, so only Nova's own checks and requests see these. Reset when the simulation ends.
 */
object SimNet {
    @Volatile var noInternet = false
    @Volatile var noWifi = false
    @Volatile var noGps = false
    fun reset() { noInternet = false; noWifi = false; noGps = false }
    val any: Boolean get() = noInternet || noWifi || noGps
}
