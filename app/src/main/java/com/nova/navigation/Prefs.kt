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
    @Volatile private var secCache: android.content.SharedPreferences? = null
    private fun secure(c: Context): android.content.SharedPreferences? {
        secCache?.let { return it }
        if (android.os.Build.VERSION.SDK_INT < 23) return null   // build 216 (Android 5): no hardware key store; the keys stay in the private file of the app
        return try {
            val key = MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val sp = EncryptedSharedPreferences.create(
                c.applicationContext, "nova_secure", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            secCache = sp
            sp
        } catch (e: Throwable) {
            NovaLog.error("PREFS", "Encrypted storage unavailable", e)
            null
        }
    }

    /** Provider keys: kept encrypted; a key saved by an older build in the plain file is moved here the first time it is read. */
    private fun secretGet(c: Context, k: String): String {
        val sec = secure(c)
        if (sec == null) return sp(c).getString(k, "") ?: ""
        val v = sec.getString(k, null)
        if (v != null) return v
        val old = sp(c).getString(k, "") ?: ""
        if (old.isNotEmpty()) {
            sec.edit().putString(k, old).apply()
            sp(c).edit().remove(k).apply()
            NovaLog.info("PREFS", "Moved the $k setting to the encrypted store")
        }
        return old
    }
    private fun secretSet(c: Context, k: String, v: String) {
        val sec = secure(c)
        if (sec != null) { sec.edit().putString(k, v.trim()).apply(); sp(c).edit().remove(k).apply() }
        else sp(c).edit().putString(k, v.trim()).apply()
    }

    /** Result of the last Test key per key: ok, time, short message. */
    fun keyStatus(c: Context, id: String): Triple<Boolean, Long, String>? {
        val raw = sp(c).getString("keystat_$id", null) ?: return null
        return try { val o = org.json.JSONObject(raw); Triple(o.getBoolean("ok"), o.getLong("t"), o.optString("m")) } catch (_: Throwable) { null }
    }
    fun setKeyStatus(c: Context, id: String, ok: Boolean, msg: String) =
        sp(c).edit().putString("keystat_$id", org.json.JSONObject().put("ok", ok).put("t", System.currentTimeMillis()).put("m", msg.take(160)).toString()).apply()
    fun clearKeyStatus(c: Context, id: String) = sp(c).edit().remove("keystat_$id").apply()

    /** A fresh install (no saved settings at all) starts with OpenStreetMap for search, routes and the map picture. Updates keep their own choices. */
    fun firstRunDefaults(c: Context) {
        val p = sp(c)
        if (p.getBoolean("defaults_v50", false)) return
        val e = p.edit().putBoolean("defaults_v50", true)
        if (p.all.isEmpty()) e.putString("provider", OSM).putString("base_map", "osm")
        e.apply()
    }

    /** Build 100: the light sensor (Settings 10.8) is switched off once on every install; the person can switch it on again. */
    fun defaultsV100(c: Context) {
        val p = sp(c)
        if (p.getBoolean("defaults_v100", false)) return
        p.edit().putBoolean("defaults_v100", true).putBoolean("fuse_light", false).apply()
    }

    /** Build 105: TomTom traffic back to the build 99 look, once on every install: flow on all roads, thick, opacity 70, no zoom limit, incidents on. */
    fun defaultsV105(c: Context) {
        val p = sp(c)
        if (p.getBoolean("defaults_v105", false)) return
        p.edit().putBoolean("defaults_v105", true).putBoolean("tt_flow", true).putBoolean("tt_inc", true)
            .putString("flow_style", "all").putInt("layer_opacity", 70).putBoolean("flow_hide_zoom", false).apply()
    }

    fun provider(c: Context): String = sp(c).getString("provider", MAPBOX) ?: MAPBOX
    fun setProvider(c: Context, v: String) = sp(c).edit().putString("provider", v).apply()

    /** Build 102: each is the key in use now (the first one that is not resting) from the list in Keys. */
    fun mapboxToken(c: Context): String = Keys.active(c, MAPBOX)
    fun setMapboxToken(c: Context, v: String) = Keys.add(c, MAPBOX, v)

    fun tomtomKey(c: Context): String = Keys.active(c, TOMTOM)
    fun setTomtomKey(c: Context, v: String) = Keys.add(c, TOMTOM, v)
    fun googleKey(c: Context): String = Keys.active(c, GOOGLE)
    fun setGoogleKey(c: Context, v: String) = Keys.add(c, GOOGLE, v)

    fun rawSecret(c: Context, k: String): String = secretGet(c, k)
    fun putSecret(c: Context, k: String, v: String) = secretSet(c, k, v)
    fun pkeysGet(c: Context, prov: String): String? = secure(c)?.getString("pkeys_$prov", null)
    fun pkeysPut(c: Context, prov: String, json: String) { secure(c)?.edit()?.putString("pkeys_$prov", json)?.apply() }

    fun relayToken(c: Context): String = secure(c)?.getString("relay_token", "") ?: ""
    fun setRelayToken(c: Context, v: String) {
        secure(c)?.edit()?.putString("relay_token", v.trim())?.apply()
    }

    /** App language chosen in Settings 16.1: auto, en, ar or fr. An older build kept one language for everything. */
    fun appLangRaw(c: Context): String = sp(c).getString("app_lang", null) ?: sp(c).getString("guide_lang", null) ?: "auto"
    fun setAppLang(c: Context, v: String) = sp(c).edit().putString("app_lang", v).apply()

    /** The language of the screens, tutorials, search results and Ask AI. */
    fun guideLang(c: Context): String = T.resolve(c)

    /** Spoken directions (and the banner texts that come with them): set in Settings 9.3, otherwise the phone language if it is English, Arabic or French. */
    fun voiceLangRaw(c: Context): String = sp(c).getString("voice_lang", null) ?: sp(c).getString("guide_lang", null) ?: ""
    fun setVoiceLang(c: Context, v: String) = sp(c).edit().putString("voice_lang", v).apply()
    fun voiceLang(c: Context): String = when (val s = voiceLangRaw(c)) { "en", "ar", "fr" -> s; else -> T.phoneLang() }

    /** Build 150: languages this device has no speech voice for (found by VoiceGuide.probe). Without a voice the engine reads only the numbers. */
    fun ttsMissing(c: Context, l: String): Boolean = sp(c).getBoolean("tts_missing_$l", false)
    fun setTtsMissing(c: Context, l: String, v: Boolean) = sp(c).edit().putBoolean("tts_missing_$l", v).apply()
    /** The language really used for spoken directions: the chosen one, or English when this device cannot speak it. */
    /** Build 152: one language only; no fallback to another language (the voice says once that no voice is installed). */
    fun voiceLangSpoken(c: Context): String = voiceLang(c)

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
    /** Build 84, Settings 5.12: save the routes you start (and usual routes) on Wi-Fi for use with no data. On by default. */
    fun saveRoutes(c: Context) = sp(c).getBoolean("save_routes", true)
    fun setSaveRoutes(c: Context, v: Boolean) = sp(c).edit().putBoolean("save_routes", v).apply()
    /** Build 123, Settings 5.17: when the 750 tiles are full, the oldest area is released (record kept) to make room. On by default. */
    fun autoFreeMaps(c: Context) = sp(c).getBoolean("auto_free_maps", true)
    fun novaMapAuto(c: Context) = sp(c).getBoolean("nova_map_auto", true)
    /** Build 205, Settings 10.3: every Nova map (country, city, area, saved place) brings its routing pack and map items with it. On by default. */
    fun autoRelated(c: Context) = sp(c).getBoolean("auto_related", true)
    fun setAutoRelated(c: Context, v: Boolean) { sp(c).edit().putBoolean("auto_related", v).apply() }
    /** Build 183: a saved trip keeps its directions; a map strip is saved with it only when this is on (default off). */
    fun routeMapStrip(c: Context) = sp(c).getBoolean("route_map_strip", false)
    fun setRouteMapStrip(c: Context, v: Boolean) { sp(c).edit().putBoolean("route_map_strip", v).apply() }
    fun setNovaMapAuto(c: Context, v: Boolean) { sp(c).edit().putBoolean("nova_map_auto", v).apply() }
    fun setAutoFreeMaps(c: Context, v: Boolean) = sp(c).edit().putBoolean("auto_free_maps", v).apply()
    /** The 750-tile Mapbox limit stopped a saved route's map: ask before removing the oldest one. */
    fun savedFull(c: Context) = sp(c).getBoolean("saved_full", false)
    fun setSavedFull(c: Context, v: Boolean) = sp(c).edit().putBoolean("saved_full", v).apply()
    fun searchHistoryJson(c: Context): String = sp(c).getString("search_history", "[]") ?: "[]"
    fun setSearchHistoryJson(c: Context, v: String) = sp(c).edit().putString("search_history", v).apply()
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
    /** Minutes the GPS keeps running after Nova is left (0 = never stop while Nova is running). */
    fun askLeave(c: Context) = sp(c).getBoolean("ask_leave", true)
    fun setAskLeave(c: Context, v: Boolean) = sp(c).edit().putBoolean("ask_leave", v).apply()
    fun gpsGraceMin(c: Context) = sp(c).getInt("gps_grace_min", 5)
    fun setGpsGraceMin(c: Context, v: Int) = sp(c).edit().putInt("gps_grace_min", v).apply()
    fun motionAssist(c: Context) = sp(c).getBoolean("motion_assist", true)
    fun setMotionAssist(c: Context, v: Boolean) = sp(c).edit().putBoolean("motion_assist", v).apply()
    fun poiOn(c: Context, key: String, def: Boolean) = sp(c).getBoolean("poi_$key", def)
    fun setPoiOn(c: Context, key: String, v: Boolean) = sp(c).edit().putBoolean("poi_$key", v).apply()
    fun myCams(c: Context): String = sp(c).getString("my_cams", "[]") ?: "[]"
    fun setMyCams(c: Context, v: String) = sp(c).edit().putString("my_cams", v).apply()
    // build 81: Car link security, linked phones, sensor fusion
    fun carSecureOnly(c: Context) = sp(c).getBoolean("car_secure_only", false)
    fun setCarSecureOnly(c: Context, v: Boolean) = sp(c).edit().putBoolean("car_secure_only", v).apply()
    fun carExpire(c: Context) = sp(c).getBoolean("car_expire", false)
    fun setCarExpire(c: Context, v: Boolean) = sp(c).edit().putBoolean("car_expire", v).apply()
    fun linkedPhonesJson(c: Context): String = sp(c).getString("linked_phones", "{}") ?: "{}"
    fun setLinkedPhonesJson(c: Context, v: String) = sp(c).edit().putString("linked_phones", v).apply()
    fun fuseHeading(c: Context) = sp(c).getBoolean("fuse_heading", true)
    fun setFuseHeading(c: Context, v: Boolean) = sp(c).edit().putBoolean("fuse_heading", v).apply()
    fun fuseBaro(c: Context) = sp(c).getBoolean("fuse_baro", true)
    fun setFuseBaro(c: Context, v: Boolean) = sp(c).edit().putBoolean("fuse_baro", v).apply()
    fun autoBoot(c: Context) = sp(c).getBoolean("auto_boot", false)
    fun setAutoBoot(c: Context, v: Boolean) = sp(c).edit().putBoolean("auto_boot", v).apply()
    fun autoBootOpen(c: Context) = sp(c).getBoolean("auto_boot_open", true)
    fun setAutoBootOpen(c: Context, v: Boolean) = sp(c).edit().putBoolean("auto_boot_open", v).apply()
    fun watchdog(c: Context) = sp(c).getBoolean("loc_watchdog", true)
    fun setWatchdog(c: Context, v: Boolean) = sp(c).edit().putBoolean("loc_watchdog", v).apply()
    fun watchWait(c: Context) = sp(c).getInt("loc_watch_wait", 15)
    fun setWatchWait(c: Context, v: Int) = sp(c).edit().putInt("loc_watch_wait", v).apply()
    fun watchRetry(c: Context) = sp(c).getInt("loc_watch_retry", 30)
    fun setWatchRetry(c: Context, v: Int) = sp(c).edit().putInt("loc_watch_retry", v).apply()
    fun gpsGuard(c: Context) = sp(c).getBoolean("gps_guard", true)
    fun setGpsGuard(c: Context, v: Boolean) = sp(c).edit().putBoolean("gps_guard", v).apply()
    fun fuseLight(c: Context) = sp(c).getBoolean("fuse_light", false)
    fun setFuseLight(c: Context, v: Boolean) = sp(c).edit().putBoolean("fuse_light", v).apply()
    fun fuseGyro(c: Context) = sp(c).getBoolean("fuse_gyro", true)
    fun setFuseGyro(c: Context, v: Boolean) = sp(c).edit().putBoolean("fuse_gyro", v).apply()
    // build 79: Road events screen
    fun reMerge(c: Context) = sp(c).getBoolean("re_merge", true)
    fun setReMerge(c: Context, v: Boolean) = sp(c).edit().putBoolean("re_merge", v).apply()
    fun reFilterOn(c: Context, k: String) = sp(c).getBoolean("re_f_$k", true)
    fun setReFilterOn(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean("re_f_$k", v).apply()
    fun reMapOn(c: Context) = sp(c).getBoolean("re_map", false)
    fun setReMapOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("re_map", v).apply()
    fun uiAuto(c: Context) = sp(c).getBoolean("ui_auto", true)
    fun setUiAuto(c: Context, v: Boolean) = sp(c).edit().putBoolean("ui_auto", v).apply()
    fun uiPctPort(c: Context) = sp(c).getInt("ui_pct_port", 0)
    fun uiPctLand(c: Context) = sp(c).getInt("ui_pct_land", 0)
    fun setUiPct(c: Context, port: Int, land: Int) = sp(c).edit().putInt("ui_pct_port", port).putInt("ui_pct_land", land).apply()
    fun rightOff(c: Context): Set<String> = (sp(c).getString("right_off", "") ?: "").split(",").filter { it.isNotBlank() }.toSet()
    fun setRightOff(c: Context, v: Set<String>) = sp(c).edit().putString("right_off", v.joinToString(",")).apply()
    /** Build 192 (Settings 2.18): size (50..200 %) and up/down move (dp) of the right buttons, one value each for portrait and landscape. */
    fun rbSize(c: Context, land: Boolean) = sp(c).getInt(if (land) "rb_size_land" else "rb_size_port", 100)
    fun rbMove(c: Context, land: Boolean) = sp(c).getInt(if (land) "rb_move_land" else "rb_move_port", 0)
    fun rbCols(c: Context) = sp(c).getBoolean("rb_cols", true)
    fun setRb(c: Context, sizePort: Int, sizeLand: Int, movePort: Int, moveLand: Int, cols: Boolean) = sp(c).edit()
        .putInt("rb_size_port", sizePort).putInt("rb_size_land", sizeLand).putInt("rb_move_port", movePort).putInt("rb_move_land", moveLand).putBoolean("rb_cols", cols).apply()
    fun linkSpeedShow(c: Context) = sp(c).getBoolean("link_speed_show", true)
    fun setLinkSpeedShow(c: Context, v: Boolean) = sp(c).edit().putBoolean("link_speed_show", v).apply()
    fun carLinkOn(c: Context) = sp(c).getBoolean("carlink_on", false)
    fun setCarLinkOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("carlink_on", v).apply()
    /** "auto" (both search; default since build 55), "host" (waits) or "join" (connects to the chosen phone). Older choices move to auto once. */
    fun carLinkRole(c: Context): String {
        if (!sp(c).getBoolean("carlink_v55", false)) sp(c).edit().putBoolean("carlink_v55", true).putString("carlink_role", "auto").apply()
        return sp(c).getString("carlink_role", "auto") ?: "auto"
    }
    /** Phones linked with a code (address, name, secret), kept encrypted. */
    fun carLinkQr(c: Context): String = secretGet(c, "carlink_qr").ifEmpty { "[]" }
    fun setCarLinkQr(c: Context, v: String) = secretSet(c, "carlink_qr", v)
    /** Build 116: the Car link room (id, name, key, members), kept encrypted. Empty = no room. */
    fun autoSaveTrips(c: Context) = sp(c).getBoolean("auto_save_trips", true)
    fun setAutoSaveTrips(c: Context, v: Boolean) = sp(c).edit().putBoolean("auto_save_trips", v).apply()
    fun shareTrips(c: Context) = sp(c).getBoolean("share_trips", true)
    fun setShareTrips(c: Context, v: Boolean) = sp(c).edit().putBoolean("share_trips", v).apply()
    fun carRoom(c: Context): String = secretGet(c, "carlink_room")
    fun setCarRoom(c: Context, v: String) = secretSet(c, "carlink_room", v)
    fun carSend(c: Context) = sp(c).getBoolean("car_send", true)
    fun setCarSend(c: Context, v: Boolean) = sp(c).edit().putBoolean("car_send", v).apply()
    fun carUse(c: Context) = sp(c).getBoolean("car_use", true)
    fun setCarUse(c: Context, v: Boolean) = sp(c).edit().putBoolean("car_use", v).apply()
    fun carLinkLast(c: Context) = sp(c).getString("carlink_last", "") ?: ""
    fun setCarLinkLast(c: Context, addr: String) = sp(c).edit().putString("carlink_last", addr).apply()
    fun setCarLinkRole(c: Context, v: String) = sp(c).edit().putString("carlink_role", v).apply()
    fun carLinkAddr(c: Context) = sp(c).getString("carlink_addr", "") ?: ""
    fun carLinkName(c: Context) = sp(c).getString("carlink_name", "") ?: ""
    fun setCarLinkPhone(c: Context, addr: String, name: String) = sp(c).edit().putString("carlink_addr", addr).putString("carlink_name", name).apply()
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
    fun autoReturn(c: Context) = sp(c).getInt("auto_return", 0)
    fun setAutoReturn(c: Context, v: Int) = sp(c).edit().putInt("auto_return", v).apply()
    /** Build 65: the + and - buttons and drag never bring the map back by themselves: new installs "Never" (0); saved values are kept. */
    fun autoReturnDefault() = 0
    /** Tunnel mode: keep the place on the route up to 10 minutes without GPS and dim the screen (Settings 6.18). */
    fun tunnelMode(c: Context) = sp(c).getBoolean("tunnel_mode", true)
    fun setTunnelMode(c: Context, v: Boolean) = sp(c).edit().putBoolean("tunnel_mode", v).apply()
    /** Build 72: the saved Edit layout (JSON). */
    fun layoutJson(c: Context): String = sp(c).getString("layout_v1", "") ?: ""
    fun setLayoutJson(c: Context, v: String) = sp(c).edit().putString("layout_v1", v).apply()
    /** Build 70: download updates by itself on Wi-Fi (Settings 20.3); the install always asks. */
    fun autoWifiUpdate(c: Context) = sp(c).getBoolean("auto_wifi_update", true)
    fun setAutoWifiUpdate(c: Context, v: Boolean) = sp(c).edit().putBoolean("auto_wifi_update", v).apply()
    /** Build 70: floating picture-in-picture window while driving (Settings 6.20). */
    fun pipOn(c: Context) = sp(c).getBoolean("pip_on", true)
    fun setPipOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("pip_on", v).apply()
    /** Traffic lights ahead (Settings 6.19): drawn bigger and announced about 10 seconds before. */
    fun trafficLights(c: Context) = sp(c).getBoolean("traffic_lights", true)
    fun setTrafficLights(c: Context, v: Boolean) = sp(c).edit().putBoolean("traffic_lights", v).apply()
    /** Route area update during a trip: auto, ask or off (Settings 5.11). */
    fun routeAreaMode(c: Context) = sp(c).getString("route_area_mode", "auto") ?: "auto"
    fun setRouteAreaMode(c: Context, v: String) = sp(c).edit().putString("route_area_mode", v).apply()
    fun recordTrips(c: Context) = sp(c).getBoolean("record_trips", true)
    fun setRecordTrips(c: Context, v: Boolean) = sp(c).edit().putBoolean("record_trips", v).apply()
    fun simInTotals(c: Context) = sp(c).getBoolean("sim_in_totals", false)
    fun setSimInTotals(c: Context, v: Boolean) = sp(c).edit().putBoolean("sim_in_totals", v).apply()
    fun savedJson(c: Context): String = sp(c).getString("saved_places", "[]") ?: "[]"
    fun setSavedJson(c: Context, v: String) = sp(c).edit().putString("saved_places", v).apply()
    fun aiProvider(c: Context): String {
        val v = sp(c).getString("ai_provider", "gemini") ?: "gemini"
        return if (Ai.providers.any { it.first == v }) v else "gemini"
    }
    fun setAiProvider(c: Context, v: String) = sp(c).edit().putString("ai_provider", v).apply()

    /** One key of an assistant: a name, the key, when its limit ends (ms, 0 = not limited) and whether it was refused. */
    class AiKey(val name: String, val key: String, val coolUntil: Long = 0L, val refused: Boolean = false)

    fun aiKeys(c: Context, p: String): List<AiKey> {
        val sec = secure(c) ?: return emptyList()
        val raw = sec.getString("ai_keys_$p", null)
        if (raw == null) {
            val old = sec.getString("ai_key_$p", "") ?: ""
            return if (old.isNotBlank()) listOf(AiKey("Key 1", old)).also { setAiKeys(c, p, it) } else emptyList()
        }
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                AiKey(o.optString("n"), o.optString("k"), o.optLong("c", 0L), o.optBoolean("r", false))
            }.filter { it.key.isNotBlank() }
        } catch (_: Throwable) { emptyList() }
    }

    fun setAiKeys(c: Context, p: String, list: List<AiKey>) {
        val a = JSONArray()
        list.take(Ai.MAX_KEYS).forEach { a.put(JSONObject().put("n", it.name).put("k", it.key).put("c", it.coolUntil).put("r", it.refused)) }
        secure(c)?.edit()?.putString("ai_keys_$p", a.toString())?.apply()
    }

    /** Chosen model; empty means Auto (the recommended chat model from the list the provider gave). */
    fun aiModel(c: Context, p: String): String = sp(c).getString("ai_model_$p", "") ?: ""
    fun setAiModel(c: Context, p: String, v: String) = sp(c).edit().putString("ai_model_$p", v.trim()).apply()
    fun aiModelList(c: Context, p: String): List<String> = try {
        val a = JSONArray(sp(c).getString("ai_models_$p", "[]"))
        (0 until a.length()).map { a.getString(it) }
    } catch (_: Throwable) { emptyList() }
    fun setAiModelList(c: Context, p: String, v: List<String>) =
        sp(c).edit().putString("ai_models_$p", JSONArray(v).toString()).apply()
    /** Ask before using another assistant when the chosen one has no working key left. */
    fun boxAutoStartS(c: Context): Int = sp(c).getInt("box_autostart_s", 5).coerceIn(3, 30)
    fun setBoxAutoStartS(c: Context, v: Int) = sp(c).edit().putInt("box_autostart_s", v.coerceIn(3, 30)).apply()
    fun aiAskSwitch(c: Context) = sp(c).getBoolean("ai_ask_switch", false)   // build 210: default is automatic switching
    fun setAiAskSwitch(c: Context, v: Boolean) = sp(c).edit().putBoolean("ai_ask_switch", v).apply()
    /** Short card on the driving screen when Nova detects a real problem (nothing is spoken). */
    fun aiCard(c: Context) = sp(c).getBoolean("ai_card", true)
    fun setAiCard(c: Context, v: Boolean) = sp(c).edit().putBoolean("ai_card", v).apply()
    fun voiceAi(c: Context) = sp(c).getBoolean("voice_ai", true)
    fun setVoiceAi(c: Context, v: Boolean) = sp(c).edit().putBoolean("voice_ai", v).apply()
    /** Build 140: how far from the road a place can be and still be listed by "all the mosques on my way" (metres). */
    fun routeSearchM(c: Context): Int = sp(c).getInt("route_search_m", 1000).let { if (it == 500 || it == 2000 || it == 3000) it else 1000 }
    fun setRouteSearchM(c: Context, v: Int) = sp(c).edit().putInt("route_search_m", v).apply()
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

    /** Build 88: settings that belong to one device (screen, Car link, offline maps, update state). A backup from another device does not replace them. */
    private val DEVICE_PLAIN = setOf(
        "badge_pos", "box_orient", "box_scale", "carlink_addr", "carlink_last", "carlink_name", "carlink_on", "carlink_qr", "carlink_role", "carlink_v55",
        "car_cmd_on", "link_speed_show", "ui_auto", "ui_pct_port", "ui_pct_land", "right_off", "rb_size_port", "rb_size_land", "rb_move_port", "rb_move_land", "rb_cols", "ft_on", "ft_wifi", "net_share", "net_share_force", "vpn_serve", "car_send", "car_use", "ft_sent", "car_expire", "car_secure_only", "linked_phones", "phone_pos_first", "layout_v1", "offline_meta", "offline_asked_day",
        "auto_map_state", "connector_notice", "connector_until", "defaults_v50", "last_lat", "last_lon", "shut_off",
        "auto_boot", "auto_boot_open", "update_notified", "update_seen", "update_snooze", "pip_on", "saved_full", "storage_asked", "defaults_v100", "defaults_v105"
    )
    /** Build 95: values that describe this device's state right now; never copied from a backup, even when device settings are ticked. */
    private val TRANSIENT = setOf("connector_until", "connector_notice", "shut_off", "update_notified", "update_seen", "update_snooze", "defaults_v50",
        "auto_map_state", "offline_asked_day", "last_lat", "last_lon", "storage_asked", "offline_meta", "defaults_v100", "defaults_v105")
    fun isTransient(k: String) = k in TRANSIENT

    /** Build 95: which tick-box part of a backup a setting belongs to. */
    fun partOfPref(k: String): String = when (k) {
        "saved_places" -> "places"
        "recents" -> "recents"
        "search_history" -> "search"
        "sim_history" -> "sim"
        "my_cams" -> "cams"
        "layout_v1" -> "layout"
        "offline_meta" -> "offline"
        else -> if (k in DEVICE_PLAIN) "device" else "settings"
    }

    /** Build 95: restores only the ticked parts (see partOfPref); other values on this device stay as they are. Returns how many values were skipped. */
    fun importPick(c: Context, o: JSONObject, sel: Set<String>): Int {
        var skipped = 0
        val prefs = o.getJSONObject("prefs")
        val ed = sp(c).edit()
        for (k in prefs.keys()) {
            if (k in TRANSIENT || partOfPref(k) !in sel) continue
            try { putEntry(ed, k, prefs.getJSONObject(k)) } catch (e: Throwable) { skipped++; NovaLog.warn("BACKUP", "Skipped setting $k: ${e.message}") }
        }
        ed.commit()
        val so = o.optJSONObject("secure")
        val sec = secure(c)
        if (so != null && sec != null) {
            val se = sec.edit()
            for (k in so.keys()) {
                val part = when {
                    k == "mapbox_token" || k == "tomtom_key" || k == "google_key" -> "keys"
                    k == "relay_token" -> "token"
                    k.startsWith("ai_keys_") -> "ai"
                    k.startsWith("pkeys_") -> "keys"
                    else -> ""
                }
                if (part.isEmpty() || part !in sel) continue
                try { putEntry(se, k, so.getJSONObject(k)) } catch (e: Throwable) { skipped++; NovaLog.warn("BACKUP", "Skipped secret $k: ${e.message}") }
            }
            se.commit()
        }
        sanitize(c)
        return skipped
    }
    private val SECURE_OK = setOf("mapbox_token", "tomtom_key", "google_key", "relay_token")

    private fun putEntry(ed: android.content.SharedPreferences.Editor, k: String, e: JSONObject) {
        when (e.getString("t")) {
            "s" -> ed.putString(k, e.getString("v"))
            "i" -> ed.putInt(k, e.getInt("v"))
            "l" -> ed.putLong(k, e.getLong("v"))
            "f" -> ed.putFloat(k, e.getDouble("v").toFloat())
            "b" -> ed.putBoolean(k, e.getBoolean("v"))
            "ss" -> { val a = e.getJSONArray("v"); ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
        }
    }

    /**
     * Restore for a backup made on another device (or this one): every value is read on its own, a bad value is skipped and logged,
     * and unless [withDevice] the device's own settings (see DEVICE_PLAIN) are kept. Returns how many values were skipped.
     */
    fun importSafe(c: Context, o: JSONObject, withDevice: Boolean): Int {
        if (withDevice) { importAll(c, o); sanitize(c); return 0 }
        var skipped = 0
        val prefs = o.getJSONObject("prefs")
        val ed = sp(c).edit()
        for (k in sp(c).all.keys.toList()) if (k !in DEVICE_PLAIN) ed.remove(k)
        for (k in prefs.keys()) {
            if (k in DEVICE_PLAIN) continue
            try { putEntry(ed, k, prefs.getJSONObject(k)) } catch (e: Throwable) { skipped++; NovaLog.warn("BACKUP", "Skipped setting $k: ${e.message}") }
        }
        ed.commit()
        val so = o.optJSONObject("secure")
        val sec = secure(c)
        if (so != null && sec != null) {
            val se = sec.edit()
            for (k in so.keys()) {
                if (!(k in SECURE_OK || k.startsWith("ai_keys_") || k.startsWith("pkeys_"))) continue
                try { putEntry(se, k, so.getJSONObject(k)) } catch (e: Throwable) { skipped++; NovaLog.warn("BACKUP", "Skipped secret $k: ${e.message}") }
            }
            se.commit()
        }
        sanitize(c)
        return skipped
    }

    /** Build 88: values that would break the screens are removed (defaults are then used). Runs after a restore and at every start. */
    fun sanitize(c: Context) {
        val p = sp(c)
        val ed = p.edit()
        try { val s = p.getInt("box_scale", 100); if (s !in 60..250) ed.remove("box_scale") } catch (_: Throwable) { ed.remove("box_scale") }
        try { if (p.getString("box_orient", "auto") !in setOf("auto", "landscape", "portrait")) ed.remove("box_orient") } catch (_: Throwable) { ed.remove("box_orient") }
        for (k in listOf("recents", "saved_places", "sim_history", "my_cams", "layout_v1", "offline_meta", "linked_phones")) {
            try {
                val v = p.getString(k, null)
                if (!v.isNullOrEmpty()) org.json.JSONTokener(v).nextValue()
            } catch (_: Throwable) { ed.remove(k); NovaLog.warn("BACKUP", "Setting $k could not be read and was reset") }
        }
        ed.commit()
    }

    fun importAll(c: Context, o: JSONObject) {
        load(sp(c).edit(), o.getJSONObject("prefs"))
        secure(c)?.let { load(it.edit(), o.getJSONObject("secure")) }
    }

    // ---- trip recorder (build 68, Settings 21)
    fun posLog(c: Context): Boolean = sp(c).getBoolean("pos_log", true)
    fun setPosLog(c: Context, v: Boolean) = sp(c).edit().putBoolean("pos_log", v).apply()
    fun recShow(c: Context): Boolean = sp(c).getBoolean("rec_show", false)
    fun setRecShow(c: Context, v: Boolean) = sp(c).edit().putBoolean("rec_show", v).apply()
    fun recAll(c: Context): Boolean = sp(c).getBoolean("rec_all", true)
    fun setRecAll(c: Context, v: Boolean) = sp(c).edit().putBoolean("rec_all", v).apply()
    /** The checked items 1..9 (used when "Record everything" is off). */
    fun recItems(c: Context): Set<Int> = sp(c).getString("rec_items", "1,2,3,4,5,6,7,8,9")!!.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..9 }.toSet()
    fun setRecItems(c: Context, s: Set<Int>) = sp(c).edit().putString("rec_items", s.sorted().joinToString(",")).apply()
    fun recChosen(c: Context): Set<Int> = if (recAll(c)) (1..9).toSet() else recItems(c)

    /** Build 122: the room owner shares the connector token; the member's phone remembers that it came from the room. */
    fun relayShared(c: Context): Boolean = sp(c).getBoolean("relay_shared", false)
    fun setRelayShared(c: Context, v: Boolean) = sp(c).edit().putBoolean("relay_shared", v).apply()
    /** Owner: what switch 9.0 starts as on the phones of the room. */
    fun roomConnectorDefault(c: Context): Boolean = sp(c).getBoolean("room_c9", false)
    fun setRoomConnectorDefault(c: Context, v: Boolean) = sp(c).edit().putBoolean("room_c9", v).apply()
    /** Member: the last default received from the owner (-1 none, 0 off, 1 on). */
    fun roomC9Applied(c: Context): Int = sp(c).getInt("room_c9_applied", -1)
    fun setRoomC9Applied(c: Context, v: Int) = sp(c).edit().putInt("room_c9_applied", v).apply()

    /** Claude connector switch: epoch ms when it switches itself off; 0 = off. Always off after a fresh install or update. */
    fun connectorUntil(c: Context): Long = sp(c).getLong("connector_until", 0L)
    fun connectorActive(c: Context): Boolean = connectorUntil(c) > System.currentTimeMillis()
    fun setConnectorOn(c: Context, on: Boolean) =
        sp(c).edit().putLong("connector_until", if (on) System.currentTimeMillis() + 24L * 3600 * 1000 else 0L).apply()
    /** True once, when the 24 hours ended: the switch is then turned off and a notice is waiting. */
    fun connectorCheckExpiry(c: Context): Boolean {
        val u = connectorUntil(c)
        if (u != 0L && u <= System.currentTimeMillis()) {
            sp(c).edit().putLong("connector_until", 0L).putBoolean("connector_notice", true).apply()
            return true
        }
        return false
    }
    fun connectorNoticePending(c: Context): Boolean = sp(c).getBoolean("connector_notice", false)
    fun clearConnectorNotice(c: Context) = sp(c).edit().putBoolean("connector_notice", false).apply()

    /** Offline map records (countries, route areas, areas); the map files themselves stay in the Mapbox tile store. */
    fun offlineMeta(c: Context): String = sp(c).getString("offline_meta", "[]") ?: "[]"
    fun setOfflineMeta(c: Context, v: String) = sp(c).edit().putString("offline_meta", v).apply()
    /** Half-width of the strip downloaded around a route: 2, 5 or 10 km. */
    fun offlineRouteKm(c: Context): Int = sp(c).getInt("offline_route_km", 2).let { if (it == 5 || it == 10) it else 2 }
    fun setOfflineRouteKm(c: Context, v: Int) = sp(c).edit().putInt("offline_route_km", v).apply()
    /** Day number (epoch days) when the 30-day update card was last shown. */
    fun offlineAskedDay(c: Context): Long = sp(c).getLong("offline_asked_day", 0L)
    fun setOfflineAskedDay(c: Context, v: Long) = sp(c).edit().putLong("offline_asked_day", v).apply()

    fun earlyWarning(c: Context) = sp(c).getBoolean("early_warning", true)
    fun setEarlyWarning(c: Context, v: Boolean) = sp(c).edit().putBoolean("early_warning", v).apply()
    fun tomtomKeyForIncidents(c: Context) = tomtomKey(c)

    /** Where the person dragged the satellite badge: share of the screen width and height ("" = default place). */
    fun badgePos(c: Context): String = sp(c).getString("badge_pos", "") ?: ""
    fun setBadgePos(c: Context, v: String) = sp(c).edit().putString("badge_pos", v).apply()

    fun shutOff(c: Context) = sp(c).getBoolean("shut_off", false)
    fun setShutOff(c: Context, v: Boolean) = sp(c).edit().putBoolean("shut_off", v).commit().let { }
    fun boxScale(c: Context) = sp(c).getInt("box_scale", 100)
    fun setBoxScale(c: Context, v: Int) = sp(c).edit().putInt("box_scale", v).apply()
    fun boxOrient(c: Context) = sp(c).getString("box_orient", "auto") ?: "auto"
    fun setBoxOrient(c: Context, v: String) = sp(c).edit().putString("box_orient", v).apply()
    fun phonePosFirst(c: Context) = sp(c).getBoolean("phone_pos_first", false)
    fun setPhonePosFirst(c: Context, v: Boolean) = sp(c).edit().putBoolean("phone_pos_first", v).apply()
    fun dlNet(c: Context) = sp(c).getString("dl_net", "any") ?: "any"
    fun setDlNet(c: Context, v: String) = sp(c).edit().putString("dl_net", v).apply()
    /** Build 107: file transfer on this phone (Settings 23.1), off until switched on. */
    fun ftOn(c: Context) = sp(c).getBoolean("ft_on", false)
    fun setFtOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("ft_on", v).apply()
    /** Build 172: the offline Nova map is always drawn in day colours (default on). */
    fun offlineDay(c: Context) = sp(c).getBoolean("offline_day", true)
    fun setOfflineDay(c: Context, v: Boolean) = sp(c).edit().putBoolean("offline_day", v).apply()
    fun netShareForce(c: Context) = sp(c).getBoolean("net_share_force", false)
    fun setNetShareForce(c: Context, v: Boolean) = sp(c).edit().putBoolean("net_share_force", v).apply()
    fun vpnServe(c: Context) = sp(c).getBoolean("vpn_serve", false)
    fun setVpnServe(c: Context, v: Boolean) = sp(c).edit().putBoolean("vpn_serve", v).apply()
    /** Build 164: this phone uses internet through Nova (Settings 16.8); off until pressed. */
    fun useNova(c: Context) = sp(c).getBoolean("use_nova", false)
    fun setUseNova(c: Context, v: Boolean) = sp(c).edit().putBoolean("use_nova", v).apply()
    /** Build 164: take internet from Nova only when this phone has none of its own (16.11), on by default. */
    fun useNovaOnlyNoNet(c: Context) = sp(c).getBoolean("use_nova_only_no_net", true)
    fun setUseNovaOnlyNoNet(c: Context, v: Boolean) = sp(c).edit().putBoolean("use_nova_only_no_net", v).apply()
    /** Build 165: this phone is seen by other Nova phones nearby (14.35), on by default. */
    fun nearbyVisible(c: Context) = sp(c).getBoolean("nearby_visible", true)
    fun setNearbyVisible(c: Context, v: Boolean) = sp(c).edit().putBoolean("nearby_visible", v).apply()
    /** Build 200: this device receives files from nearby Nova devices on the same Wi-Fi (14.36), on by default; every file still needs the 6-digit code. */
    fun nearbyRecv(c: Context) = sp(c).getBoolean("nearby_recv", true)
    /** Build 203: Settings 22.5, the stress test: stalls over 0.7 s (instead of 2 s) are logged. */
    fun stressTest(c: Context) = sp(c).getBoolean("stress_test", false)
    fun setStressTest(c: Context, v: Boolean) = sp(c).edit().putBoolean("stress_test", v).apply()
    /** Build 201: the Link panel. GPS = share the position over Bluetooth; data = internet, files, routes, commands and nearby sending over Wi-Fi. */
    fun linkGps(c: Context) = sp(c).getBoolean("link_gps", true)
    fun linkData(c: Context) = sp(c).getBoolean("link_data", true)
    fun setLinkParts(c: Context, gps: Boolean, data: Boolean) = sp(c).edit().putBoolean("link_gps", gps).putBoolean("link_data", data).apply()
    fun setNearbyRecv(c: Context, v: Boolean) = sp(c).edit().putBoolean("nearby_recv", v).apply()
    fun netShareOn(c: Context) = sp(c).getBoolean("net_share", false)
    fun setNetShareOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("net_share", v).apply()
    fun ftWifi(c: Context) = sp(c).getBoolean("ft_wifi", true)
    fun setFtWifi(c: Context, v: Boolean) = sp(c).edit().putBoolean("ft_wifi", v).apply()
    fun ftSentJson(c: Context): String = sp(c).getString("ft_sent", "{}") ?: "{}"
    fun setFtSentJson(c: Context, v: String) = sp(c).edit().putString("ft_sent", v).apply()
    fun carCmdOn(c: Context) = sp(c).getBoolean("car_cmd_on", false)
    fun setCarCmdOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("car_cmd_on", v).apply()
    fun ttsEngine(c: Context) = sp(c).getString("tts_engine", "") ?: ""
    fun setTtsEngine(c: Context, v: String) = sp(c).edit().putString("tts_engine", v).apply()
    fun ttsVoice(c: Context, lang: String) = sp(c).getString("tts_voice_$lang", "") ?: ""
    fun setTtsVoice(c: Context, lang: String, v: String) = sp(c).edit().putString("tts_voice_$lang", v).apply()
    fun ttsRate(c: Context) = sp(c).getInt("tts_rate", 100)
    fun setTtsRate(c: Context, v: Int) = sp(c).edit().putInt("tts_rate", v).apply()
    fun ttsPitch(c: Context) = sp(c).getInt("tts_pitch", 100)
    fun setTtsPitch(c: Context, v: Int) = sp(c).edit().putInt("tts_pitch", v).apply()
    fun arNames(c: Context) = sp(c).getString("ar_names", "script") ?: "script"
    fun setArNames(c: Context, v: String) = sp(c).edit().putString("ar_names", v).apply()
    fun updateSeen(c: Context): Int = sp(c).getInt("update_seen", 0)
    fun setUpdateSeen(c: Context, v: Int) { sp(c).edit().putInt("update_seen", v).apply() }

    fun autoMapOn(c: Context): Boolean = sp(c).getBoolean("auto_map_on", true)
    fun setAutoMapOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("auto_map_on", v).apply() }
    fun autoMapNet(c: Context): String = sp(c).getString("auto_map_net", "any").let { if (it == "wifi") "wifi" else "any" }
    fun setAutoMapNet(c: Context, v: String) { sp(c).edit().putString("auto_map_net", v).apply() }
    fun autoMapState(c: Context): String = sp(c).getString("auto_map_state", "") ?: ""
    fun setAutoMapState(c: Context, v: String) { sp(c).edit().putString("auto_map_state", v).apply() }

    fun routeMax(c: Context) = sp(c).getInt("route_max", 6)
    fun setRouteMax(c: Context, v: Int) = sp(c).edit().putInt("route_max", v).apply()
    fun routeSrc(c: Context, p: String) = sp(c).getBoolean("route_src_$p", true)
    fun setRouteSrc(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("route_src_$p", v).apply()
    fun routeVariants(c: Context) = sp(c).getBoolean("route_variants", true)
    fun setRouteVariants(c: Context, v: Boolean) = sp(c).edit().putBoolean("route_variants", v).apply()
    fun routeCorridors(c: Context) = sp(c).getBoolean("route_corridors", true)
    fun setRouteCorridors(c: Context, v: Boolean) = sp(c).edit().putBoolean("route_corridors", v).apply()
    fun smoothMove(c: Context) = sp(c).getBoolean("smooth_move", true)
    fun setSmoothMove(c: Context, v: Boolean) = sp(c).edit().putBoolean("smooth_move", v).apply()
    fun fasterRoute(c: Context) = sp(c).getBoolean("faster_route", true)
    fun setFasterRoute(c: Context, v: Boolean) = sp(c).edit().putBoolean("faster_route", v).apply()

    /** After "Later" the update search pauses until this time (one day). */
    fun updateSnoozeUntil(c: Context): Long = sp(c).getLong("update_snooze", 0L)
    fun setUpdateSnoozeUntil(c: Context, t: Long) = sp(c).edit().putLong("update_snooze", t).apply()
    fun lastNotifiedBuild(c: Context): Int = sp(c).getInt("update_notified", 0)
    fun setLastNotifiedBuild(c: Context, b: Int) = sp(c).edit().putInt("update_notified", b).apply()
    fun lastUpdateCheck(c: Context): Long = sp(c).getLong("update_check", 0L)
    fun setLastUpdateCheck(c: Context, t: Long) = sp(c).edit().putLong("update_check", t).apply()
    fun lastUpdateCheckText(c: Context): String {
        val t = lastUpdateCheck(c)
        return if (t == 0L) "never" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))
    }

    // ---- base map and layers (Settings 2)
    // build 131: satellite sources, the Map / Satellite button and the sound mode
    fun satSource(c: Context): String = sp(c).getString("sat_source", "mb_satstreets") ?: "mb_satstreets"
    fun setSatSource(c: Context, v: String) = sp(c).edit().putString("sat_source", v).apply()
    fun satButton(c: Context): Boolean = sp(c).getBoolean("sat_button", true)
    fun setSatButton(c: Context, v: Boolean) = sp(c).edit().putBoolean("sat_button", v).apply()
    fun btnNormal(c: Context): String = sp(c).getString("btn_normal", "") ?: ""
    fun setBtnNormal(c: Context, v: String) = sp(c).edit().putString("btn_normal", v).apply()
    fun lastNormal(c: Context): String = sp(c).getString("last_normal", "") ?: ""
    fun setLastNormal(c: Context, v: String) = sp(c).edit().putString("last_normal", v).apply()
    fun s2Year(c: Context): Int = sp(c).getInt("s2_year", 2024)
    fun setS2Year(c: Context, v: Int) = sp(c).edit().putInt("s2_year", v).putLong("s2_probe", System.currentTimeMillis()).apply()
    fun s2ProbeAt(c: Context): Long = sp(c).getLong("s2_probe", 0L)
    fun s2LatestKey(c: Context): String = rawSecret(c, "sat_s2l").trim()
    fun setS2LatestKey(c: Context, v: String) = putSecret(c, "sat_s2l", v.trim())
    /** "voice", "beep" or "mute". It also drives the old voice switch, so older code keeps working. */
    fun soundMode(c: Context): String = sp(c).getString("sound_mode", null) ?: (if (voiceOn(c)) "voice" else "mute")
    fun setSoundMode(c: Context, m: String) { sp(c).edit().putString("sound_mode", m).apply(); setVoiceOn(c, m == "voice") }

    fun baseMap(c: Context): String = sp(c).getString("base_map", "auto") ?: "auto"
    fun setBaseMap(c: Context, v: String) = sp(c).edit().putString("base_map", v).apply()
    fun mbTraffic(c: Context): Boolean = sp(c).getBoolean("mb_traffic", false)
    fun setMbTraffic(c: Context, v: Boolean) = sp(c).edit().putBoolean("mb_traffic", v).apply()
    fun ttFlow(c: Context): Boolean = sp(c).getBoolean("tt_flow", false)
    fun setTtFlow(c: Context, v: Boolean) = sp(c).edit().putBoolean("tt_flow", v).apply()
    fun ttIncidents(c: Context): Boolean = sp(c).getBoolean("tt_inc", false)
    fun setTtIncidents(c: Context, v: Boolean) = sp(c).edit().putBoolean("tt_inc", v).apply()
    fun layerOpacity(c: Context): Int = sp(c).getInt("layer_opacity", 70)
    fun setLayerOpacity(c: Context, v: Int) = sp(c).edit().putInt("layer_opacity", v).apply()

    /** Build 100, Settings 2.5: TomTom traffic flow shows only slow and jammed roads (slow) or every road (all). */
    fun flowStyle(c: Context): String = sp(c).getString("flow_style", "all").let { if (it == "slow") "slow" else "all" }
    fun setFlowStyle(c: Context, v: String) = sp(c).edit().putString("flow_style", v).apply()
    /** Settings 2.6: the flow tiles are blurry when zoomed in, so the layer is hidden above zoom 17. */
    fun flowHideZoom(c: Context): Boolean = sp(c).getBoolean("flow_hide_zoom", false)
    fun setFlowHideZoom(c: Context, v: Boolean) = sp(c).edit().putBoolean("flow_hide_zoom", v).apply()

    /** Settings 6.22: cards about a problem further away than this many minutes of driving stay silent. 0 = any distance. */
    fun warnWithinMin(c: Context): Int = sp(c).getInt("warn_within_min", 20)
    fun setWarnWithinMin(c: Context, v: Int) = sp(c).edit().putInt("warn_within_min", v).apply()
}
