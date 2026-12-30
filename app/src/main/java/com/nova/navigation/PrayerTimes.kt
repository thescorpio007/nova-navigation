package com.nova.navigation

import java.util.Calendar
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

/**
 * Build 209: the five prayer times calculated inside Nova from the position and the date (no internet, no key).
 * Angles of the UAE (Fajr and Isha 18.2 degrees), Asr with the standard shadow. They can differ by a few minutes from the official table.
 */
object PrayerTimes {
    class P(val name: String, val atMs: Long)

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun fix(a: Double, b: Double): Double = a - b * floor(a / b)

    /** The five prayers of the local day that contains [dayMs]. */
    fun day(lat: Double, lon: Double, dayMs: Long): List<P> {
        val cal = Calendar.getInstance()
        cal.timeInMillis = dayMs
        cal.set(Calendar.HOUR_OF_DAY, 12); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val epochDays = floor(cal.timeInMillis / 86400000.0)
        val dd = epochDays + 2440587.5 - 2451545.0 + 0.5 - lon / 360.0
        val g = fix(357.529 + 0.98560028 * dd, 360.0)
        val q = fix(280.459 + 0.98564736 * dd, 360.0)
        val l = fix(q + 1.915 * sin(rad(g)) + 0.020 * sin(rad(2 * g)), 360.0)
        val e = 23.439 - 0.00000036 * dd
        val ra = fix(deg(atan2(cos(rad(e)) * sin(rad(l)), cos(rad(l)))) / 15.0, 24.0)
        val eqt = fix(q / 15.0 - ra + 12.0, 24.0) - 12.0
        val decl = deg(asin(sin(rad(e)) * sin(rad(l))))
        val transit = 12.0 - lon / 15.0 - eqt
        fun below(angle: Double): Double? {
            val x = (-sin(rad(angle)) - sin(rad(decl)) * sin(rad(lat))) / (cos(rad(decl)) * cos(rad(lat)))
            return if (x < -1.0 || x > 1.0) null else deg(acos(x)) / 15.0
        }
        val asrAlt = deg(atan(1.0 / (1.0 + tan(rad(abs(lat - decl))))))
        val asrT: Double? = run {
            val x = (sin(rad(asrAlt)) - sin(rad(decl)) * sin(rad(lat))) / (cos(rad(decl)) * cos(rad(lat)))
            if (x < -1.0 || x > 1.0) null else deg(acos(x)) / 15.0
        }
        val base = epochDays * 86400000.0
        fun at(h: Double) = (base + h * 3600000.0).toLong()
        val out = ArrayList<P>()
        below(18.2)?.let { out.add(P("Fajr", at(transit - it))) }
        out.add(P("Dhuhr", at(transit + 1.0 / 60.0)))
        asrT?.let { out.add(P("Asr", at(transit + it))) }
        below(0.833)?.let { out.add(P("Maghrib", at(transit + it + 2.0 / 60.0))) }
        below(18.2)?.let { out.add(P("Isha", at(transit + it))) }
        return out
    }

    /** The prayers whose time falls between [fromMs] and [toMs] (today and tomorrow are looked at). */
    fun between(lat: Double, lon: Double, fromMs: Long, toMs: Long): List<P> {
        val all = day(lat, lon, fromMs) + day(lat, lon, fromMs + 86400000L)
        return all.filter { it.atMs in fromMs..toMs }.sortedBy { it.atMs }
    }
}
