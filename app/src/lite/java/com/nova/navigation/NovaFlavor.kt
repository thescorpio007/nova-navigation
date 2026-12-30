package com.nova.navigation

/** Nova Lite for old chips (car boxes without OpenGL ES 3.0): the map is drawn by Nova itself on a normal canvas. */
object NovaFlavor {
    const val LITE = true
    /** build 216: Nova A5, the third app for Android 5 (it also draws the Lite map). */
    val A5: Boolean = BuildConfig.A5
}
