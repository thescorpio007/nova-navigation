package com.nova.navigation

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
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

    fun themeMode(c: Context): String = sp(c).getString("theme", "auto") ?: "auto"
    fun setThemeMode(c: Context, v: String) = sp(c).edit().putString("theme", v).apply()
    fun userName(c: Context): String = sp(c).getString("user_name", "") ?: ""
    fun setUserName(c: Context, v: String) = sp(c).edit().putString("user_name", v.trim()).apply()
    fun vehicle(c: Context): String = sp(c).getString("vehicle", "private") ?: "private"
    fun setVehicle(c: Context, v: String) = sp(c).edit().putString("vehicle", v).apply()
    fun avoidToll(c: Context) = sp(c).getBoolean("avoid_toll", false)
    fun setAvoidToll(c: Context, v: Boolean) = sp(c).edit().putBoolean("avoid_toll", v).apply()
    fun avoidFerry(c: Context) = sp(c).getBoolean("avoid_ferry", false)
    fun setAvoidFerry(c: Context, v: Boolean) = sp(c).edit().putBoolean("avoid_ferry", v).apply()
    fun avoidMotorway(c: Context) = sp(c).getBoolean("avoid_motorway", false)
    fun setAvoidMotorway(c: Context, v: Boolean) = sp(c).edit().putBoolean("avoid_motorway", v).apply()
    fun allowUnpaved(c: Context) = sp(c).getBoolean("allow_unpaved", false)
    fun setAllowUnpaved(c: Context, v: Boolean) = sp(c).edit().putBoolean("allow_unpaved", v).apply()
    fun recentsJson(c: Context): String = sp(c).getString("recents", "[]") ?: "[]"
    fun setRecentsJson(c: Context, v: String) = sp(c).edit().putString("recents", v).apply()
    fun simHistoryJson(c: Context): String = sp(c).getString("sim_history", "[]") ?: "[]"
    fun setSimHistoryJson(c: Context, v: String) = sp(c).edit().putString("sim_history", v).apply()
    fun lastLoc(c: Context): Pair<Double, Double>? {
        val a = sp(c).getString("last_lat", null)?.toDoubleOrNull() ?: return null
        val b = sp(c).getString("last_lon", null)?.toDoubleOrNull() ?: return null
        return a to b
    }
    fun setLastLoc(c: Context, lat: Double, lon: Double) =
        sp(c).edit().putString("last_lat", lat.toString()).putString("last_lon", lon.toString()).apply()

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
    fun northUp(c: Context) = sp(c).getBoolean("north_up", false)
    fun setNorthUp(c: Context, v: Boolean) = sp(c).edit().putBoolean("north_up", v).apply()
    fun compassVoice(c: Context) = sp(c).getBoolean("compass_voice", true)
    fun setCompassVoice(c: Context, v: Boolean) = sp(c).edit().putBoolean("compass_voice", v).apply()
    fun simSpeed(c: Context) = sp(c).getInt("sim_speed", 1)
    fun setSimSpeed(c: Context, v: Int) = sp(c).edit().putInt("sim_speed", v).apply()
    fun vehicleIcon(c: Context) = sp(c).getString("vehicle_icon", "arrow") ?: "arrow"
    fun setVehicleIcon(c: Context, v: String) = sp(c).edit().putString("vehicle_icon", v).apply()
    fun iconSize(c: Context) = sp(c).getString("icon_size", "normal") ?: "normal"
    fun setIconSize(c: Context, v: String) = sp(c).edit().putString("icon_size", v).apply()
    /** Seconds without touching the map before the driving screen returns to normal; 0 = never. */
    fun autoReturn(c: Context) = sp(c).getInt("auto_return", 15)
    fun setAutoReturn(c: Context, v: Int) = sp(c).edit().putInt("auto_return", v).apply()
    fun recordTrips(c: Context) = sp(c).getBoolean("record_trips", true)
    fun setRecordTrips(c: Context, v: Boolean) = sp(c).edit().putBoolean("record_trips", v).apply()
    fun simInTotals(c: Context) = sp(c).getBoolean("sim_in_totals", false)
    fun setSimInTotals(c: Context, v: Boolean) = sp(c).edit().putBoolean("sim_in_totals", v).apply()
    fun savedJson(c: Context): String = sp(c).getString("saved_places", "[]") ?: "[]"
    fun setSavedJson(c: Context, v: String) = sp(c).edit().putString("saved_places", v).apply()
    fun aiProvider(c: Context) = sp(c).getString("ai_provider", "claude") ?: "claude"
    fun setAiProvider(c: Context, v: String) = sp(c).edit().putString("ai_provider", v).apply()
    fun aiKey(c: Context, p: String): String = secure(c)?.getString("ai_key_$p", "") ?: ""
    fun setAiKey(c: Context, p: String, v: String) { secure(c)?.edit()?.putString("ai_key_$p", v.trim())?.apply() }
    fun aiModel(c: Context, p: String): String = sp(c).getString("ai_model_$p", "")?.ifBlank { null } ?: Ai.defaultModel(p)
    fun setAiModel(c: Context, p: String, v: String) = sp(c).edit().putString("ai_model_$p", v.trim()).apply()
    fun aiSpeak(c: Context) = sp(c).getBoolean("ai_speak", false)
    fun setAiSpeak(c: Context, v: Boolean) = sp(c).edit().putBoolean("ai_speak", v).apply()

    private fun dump(m: Map<String, *>): JSONObject {
        val o = JSONObject()
        for ((k, v) in m) {
            val e = JSONObject()
            when (v) {
                is String -> e.put("t", "s").put("v", v)
                is Int -> e.put("t", "i").put("v", v)
                is Long -> e.put("t", "l").put("v", v)
                is Float -> e.put("t", "f").put("v", v.toDouble())
                is Boolean -> e.put("t", "b").put("v", v)
                is Set<*> -> e.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                else -> continue
            }
            o.put(k, e)
        }
        return o
    }

    private fun load(ed: android.content.SharedPreferences.Editor, o: JSONObject) {
        ed.clear()
        for (k in o.keys()) {
            val e = o.getJSONObject(k)
            when (e.getString("t")) {
                "s" -> ed.putString(k, e.getString("v"))
                "i" -> ed.putInt(k, e.getInt("v"))
                "l" -> ed.putLong(k, e.getLong("v"))
                "f" -> ed.putFloat(k, e.getDouble("v").toFloat())
                "b" -> ed.putBoolean(k, e.getBoolean("v"))
                "ss" -> { val a = e.getJSONArray("v"); ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
            }
        }
        ed.commit()
    }

    /** Everything stored on the phone (settings, saved places, keys) for the password-locked backup. */
    fun exportAll(c: Context): JSONObject =
        JSONObject().put("prefs", dump(sp(c).all)).put("secure", dump(secure(c)?.all ?: emptyMap<String, Any>()))

    fun importAll(c: Context, o: JSONObject) {
        load(sp(c).edit(), o.getJSONObject("prefs"))
        secure(c)?.let { load(it.edit(), o.getJSONObject("secure")) }
    }

    fun fasterRoute(c: Context) = sp(c).getBoolean("faster_route", true)
    fun setFasterRoute(c: Context, v: Boolean) = sp(c).edit().putBoolean("faster_route", v).apply()

    fun lastUpdateCheck(c: Context): Long = sp(c).getLong("update_check", 0L)
    fun setLastUpdateCheck(c: Context, t: Long) = sp(c).edit().putLong("update_check", t).apply()
    fun lastUpdateCheckText(c: Context): String {
        val t = lastUpdateCheck(c)
        return if (t == 0L) "never" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))
    }
}
