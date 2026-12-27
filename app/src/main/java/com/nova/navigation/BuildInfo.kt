package com.nova.navigation

import android.content.Context

object BuildInfo {
    /** Shown at the bottom of every page, with the signature. */
    fun label(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    fun footer(c: Context): String = "A.HAMROUNI · build ${label(c)}" + (if (NovaFlavor.LITE) " Lite" else "")
}
