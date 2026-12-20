package com.nova.navigation

import android.content.Context

/** Settings stored on the phone only. Keys are never part of the code or the repo. */
object Prefs {
    const val MAPBOX = "mapbox"
    const val TOMTOM = "tomtom"
    const val GOOGLE = "google"
    const val OSM = "osm"

    private fun sp(c: Context) = c.getSharedPreferences("nova_nav", Context.MODE_PRIVATE)

    fun provider(c: Context): String = sp(c).getString("provider", MAPBOX) ?: MAPBOX
    fun setProvider(c: Context, v: String) = sp(c).edit().putString("provider", v).apply()

    fun mapboxToken(c: Context): String = sp(c).getString("mapbox_token", "") ?: ""
    fun setMapboxToken(c: Context, v: String) = sp(c).edit().putString("mapbox_token", v.trim()).apply()
}
