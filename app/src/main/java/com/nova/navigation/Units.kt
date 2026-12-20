package com.nova.navigation

import java.util.Locale

/** Units are fixed: kilometres, km/h and hours (24-hour clock). */
object Units {
    fun distance(m: Double): String =
        if (m < 100) "0.1 km" else String.format(Locale.US, "%.1f km", m / 1000.0)

    fun speed(mps: Double): String = String.format(Locale.US, "%.0f km/h", mps * 3.6)

    fun duration(s: Double): String {
        val totalMin = Math.round(s / 60.0).toInt()
        if (totalMin < 1) return "< 1 min"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h == 0) "$m min" else String.format(Locale.US, "%d h %02d min", h, m)
    }
}
