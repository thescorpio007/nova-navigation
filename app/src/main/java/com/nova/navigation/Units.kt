package com.nova.navigation

import java.util.Locale

/** Units are fixed: kilometres, km/h and hours (24-hour clock). */
object Units {
    fun distance(m: Double): String =
        if (m < 100) "0.1 km" else String.format(Locale.US, "%.1f km", m / 1000.0)

    /** Short distances (under 1 km) are shown in metres, rounded: 350 m. Longer ones in km. */
    fun distanceShort(m: Double): String = when {
        m >= 1000 -> String.format(Locale.US, "%.1f km", m / 1000.0)
        m >= 100 -> "${(Math.round(m / 50.0) * 50).toInt()} m"
        else -> "${(Math.round(m / 10.0) * 10).toInt()} m"
    }

    fun speed(mps: Double): String = String.format(Locale.US, "%.0f km/h", mps * 3.6)

    fun duration(s: Double): String {
        val totalMin = Math.round(s / 60.0).toInt()
        if (totalMin < 1) return "< 1 min"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h == 0) "$m min" else String.format(Locale.US, "%d h %02d min", h, m)
    }

    /** Waze style: 1:26 h, or 34 min. */
    fun hm(s: Double): String {
        val totalMin = Math.round(s / 60.0).toInt()
        if (totalMin < 1) return "< 1 min"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h == 0) "$m min" else String.format(Locale.US, "%d:%02d h", h, m)
    }
}
