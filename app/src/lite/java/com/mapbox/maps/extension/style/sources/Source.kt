package com.mapbox.maps.extension.style.sources

import com.mapbox.maps.Style

abstract class Source(val sourceId: String)

fun Style.addSource(source: Source) { putSource(source) }

inline fun <reified T : Source> Style.getSourceAs(sourceId: String): T? = rawSource(sourceId) as? T
