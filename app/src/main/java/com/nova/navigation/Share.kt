package com.nova.navigation

import android.content.Context
import android.content.Intent
import android.widget.Toast
import java.util.Locale

/** Shares a place through Android's share sheet (any app or SMS): name, map links and the coordinates as text. */
object Share {
    fun text(p: Routing.Place): String {
        val lat = String.format(Locale.US, "%.6f", p.point.latitude())
        val lon = String.format(Locale.US, "%.6f", p.point.longitude())
        val sb = StringBuilder()
        sb.append(p.name).append('\n')
        if (p.detail.isNotEmpty() && p.detail != "Point on the map") sb.append(p.detail).append('\n')
        sb.append("Google Maps: https://www.google.com/maps?q=").append(lat).append(',').append(lon).append('\n')
        sb.append("OpenStreetMap: https://www.openstreetmap.org/?mlat=").append(lat).append("&mlon=").append(lon)
            .append("#map=17/").append(lat).append('/').append(lon).append('\n')
        sb.append("Coordinates: ").append(lat).append(", ").append(lon)
        return sb.toString()
    }

    fun place(c: Context, p: Routing.Place) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, p.name)
                putExtra(Intent.EXTRA_TEXT, text(p))
            }
            c.startActivity(Intent.createChooser(send, T.t("Share place")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            NovaLog.info("SHARE", "Place shared")
        } catch (e: Throwable) {
            NovaLog.error("SHARE", "Could not share the place", e)
            T.toast(c, "Could not share the place.", Toast.LENGTH_LONG).show()
        }
    }
}
