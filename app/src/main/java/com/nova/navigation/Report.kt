package com.nova.navigation

import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Cleaned reports. They never contain tokens, keys, locations, routes or personal data. */
object Report {
    fun status(c: Context): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("Nova Navigation - status report")
            appendLine("App: build ${BuildInfo.label(c)} · made $ts")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("No personal data: no tokens, keys, positions, routes or trips.")
            appendLine()
            appendLine("- Setup -")
            appendLine("Map provider: ${Prefs.provider(c)}")
            appendLine("Mapbox token set: ${if (Prefs.mapboxToken(c).isNotEmpty()) "yes" else "no"}")
            appendLine("Claude connector token set: ${if (Prefs.relayToken(c).isNotEmpty()) "yes" else "no"}")
            val fine = c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            appendLine("Location permission: ${if (fine) "yes" else "no"}")
            appendLine("Last update check: ${Prefs.lastUpdateCheckText(c)}")
        }
    }

    fun errors(lines: Int = 120): String =
        NovaLog.read().lines().filter { it.isNotBlank() }.takeLast(lines).joinToString("\n")
}
