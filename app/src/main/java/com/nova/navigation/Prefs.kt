package com.nova.navigation

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings stored on the phone only. Keys are never part of the code or the repo. */
object Prefs {
    const val MAPBOX = "mapbox"
    const val TOMTOM = "tomtom"
    const val GOOGLE = "google"
    const val OSM = "osm"

    private fun sp(c: Context) = c.getSharedPreferences("nova_nav", Context.MODE_PRIVATE)

    /** Secrets (connector token) are kept encrypted with the Android Keystore. */
    private fun secure(c: Context) = try {
        val key = MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            c, "nova_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Throwable) {
        NovaLog.error("PREFS", "Encrypted storage unavailable", e)
        null
    }

    fun provider(c: Context): String = sp(c).getString("provider", MAPBOX) ?: MAPBOX
    fun setProvider(c: Context, v: String) = sp(c).edit().putString("provider", v).apply()

    fun mapboxToken(c: Context): String = sp(c).getString("mapbox_token", "") ?: ""
    fun setMapboxToken(c: Context, v: String) = sp(c).edit().putString("mapbox_token", v.trim()).apply()

    fun tomtomKey(c: Context): String = sp(c).getString("tomtom_key", "") ?: ""
    fun setTomtomKey(c: Context, v: String) = sp(c).edit().putString("tomtom_key", v.trim()).apply()
    fun googleKey(c: Context): String = sp(c).getString("google_key", "") ?: ""
    fun setGoogleKey(c: Context, v: String) = sp(c).edit().putString("google_key", v.trim()).apply()

    fun relayToken(c: Context): String = secure(c)?.getString("relay_token", "") ?: ""
    fun setRelayToken(c: Context, v: String) {
        secure(c)?.edit()?.putString("relay_token", v.trim())?.apply()
    }

    fun guideLang(c: Context): String =
        sp(c).getString("guide_lang", null) ?: when (java.util.Locale.getDefault().language) { "ar" -> "ar"; "fr" -> "fr"; else -> "en" }
    fun setGuideLang(c: Context, v: String) = sp(c).edit().putString("guide_lang", v).apply()

    fun voiceOn(c: Context) = sp(c).getBoolean("voice_on", true)
    fun setVoiceOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("voice_on", v).apply()
    fun roundaboutOn(c: Context) = sp(c).getBoolean("roundabout_on", true)
    fun setRoundaboutOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("roundabout_on", v).apply()
    fun keepScreen(c: Context) = sp(c).getBoolean("keep_screen", true)
    fun setKeepScreen(c: Context, v: Boolean) = sp(c).edit().putBoolean("keep_screen", v).apply()

    fun speedSign(c: Context) = sp(c).getBoolean("speed_sign", true)
    fun setSpeedSign(c: Context, v: Boolean) = sp(c).edit().putBoolean("speed_sign", v).apply()
    fun overspeed(c: Context) = sp(c).getBoolean("overspeed", true)
    fun setOverspeed(c: Context, v: Boolean) = sp(c).edit().putBoolean("overspeed", v).apply()
    fun tolerance(c: Context) = sp(c).getInt("tolerance", 5)
    fun setTolerance(c: Context, v: Int) = sp(c).edit().putInt("tolerance", v).apply()
    fun cameras(c: Context) = sp(c).getBoolean("cameras", true)
    fun setCameras(c: Context, v: Boolean) = sp(c).edit().putBoolean("cameras", v).apply()
    fun fasterRoute(c: Context) = sp(c).getBoolean("faster_route", true)
    fun setFasterRoute(c: Context, v: Boolean) = sp(c).edit().putBoolean("faster_route", v).apply()

    fun lastUpdateCheck(c: Context): Long = sp(c).getLong("update_check", 0L)
    fun setLastUpdateCheck(c: Context, t: Long) = sp(c).edit().putLong("update_check", t).apply()
    fun lastUpdateCheckText(c: Context): String {
        val t = lastUpdateCheck(c)
        return if (t == 0L) "never" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))
    }
}
