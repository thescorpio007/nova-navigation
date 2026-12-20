package com.nova.navigation

import android.content.Context
import android.graphics.Color
import androidx.appcompat.app.AppCompatDelegate
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Day / night colours. "Auto" switches at sunrise and sunset where you are (worked out on the phone, no internet). */
object Theme {
    class Pal(
        val night: Boolean, val bg: Int, val card: Int, val cardA: Int, val chip: Int,
        val text: Int, val sub: Int, val line: Int, val accent: Int
    )

    private val nightPal = Pal(
        true, Color.parseColor("#000000"), Color.parseColor("#202124"), Color.parseColor("#F2202124"),
        Color.parseColor("#3C4043"), Color.WHITE, Color.parseColor("#9AA0A6"), Color.parseColor("#3C4043"),
        Color.parseColor("#2EC4F1")
    )
    private val dayPal = Pal(
        false, Color.parseColor("#EEF0F3"), Color.WHITE, Color.parseColor("#F2FFFFFF"),
        Color.parseColor("#E6E8EC"), Color.parseColor("#111111"), Color.parseColor("#6B7076"), Color.parseColor("#DADDE1"),
        Color.parseColor("#0A84FF")
    )

    fun isNight(c: Context): Boolean = when (Prefs.themeMode(c)) {
        "night" -> true
        "day" -> false
        else -> {
            val loc = Prefs.lastLoc(c)
            if (loc != null) !daylight(loc.first, loc.second, System.currentTimeMillis())
            else Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it < 6 || it >= 18 }
        }
    }

    fun pal(c: Context): Pal = if (isNight(c)) nightPal else dayPal

    /** Makes every screen (also the older ones) follow the same day or night setting. */
    fun apply(c: Context) {
        AppCompatDelegate.setDefaultNightMode(
            if (isNight(c)) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    fun label(mode: String) = when (mode) { "day" -> "Day"; "night" -> "Night"; else -> "Auto (sunrise and sunset)" }

    /** True between sunrise and sunset at this place (NOAA approximation, good to a few minutes). */
    fun daylight(lat: Double, lon: Double, nowMs: Long): Boolean {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = nowMs }
        val n = cal.get(Calendar.DAY_OF_YEAR)
        val g = 2 * PI / 365 * (n - 1)
        val eq = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) +
            0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val la = Math.toRadians(lat)
        val cosH = cos(Math.toRadians(90.833)) / (cos(la) * cos(decl)) - tan(la) * tan(decl)
        if (cosH > 1) return false
        if (cosH < -1) return true
        val ha = Math.toDegrees(acos(cosH))
        val sunrise = 720 - 4 * (lon + ha) - eq
        val sunset = 720 - 4 * (lon - ha) - eq
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        var t = (now - sunrise) % 1440
        if (t < 0) t += 1440
        var len = (sunset - sunrise) % 1440
        if (len < 0) len += 1440
        return t < len
    }
}
