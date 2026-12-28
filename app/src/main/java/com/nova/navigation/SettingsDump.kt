package com.nova.navigation

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/**
 * Build 152: two plain tables for the Claude connector (and for the person to open):
 *   settings.csv          every setting and its value now (Download/NovaNavigation/Reports and the relay)
 *   settings-changes.csv  each change with the time, the old value and the new value
 * Keys, tokens, passwords, room data, positions, places, routes and trips are never written: those lines show only "hidden".
 */
object SettingsDump {
    private const val PREFS = "nova_nav"
    private const val CHANGES = "settings-changes.csv"
    private const val MAX_CHANGES = 250_000

    /** Whole key names that are never written. */
    private val HIDDEN = setOf(
        "saved_places", "recents", "search_history", "sim_history", "my_cams", "offline_meta", "saved_full",
        "last_lat", "last_lon", "relay_shared", "relay_token", "linked_phones", "carlink_addr", "carlink_last",
        "room_c9", "room_c9_applied", "user_name", "shared_keys", "keys"
    )
    /** Words inside a key name (split at "_") that mark a secret. */
    private val SECRET_PARTS = setOf("token", "key", "keys", "pass", "password", "secret", "pin", "code", "auth", "bearer", "cred", "apikey", "addr", "relay", "room", "lat", "lon", "lng")
    /** Values that change all the time and say nothing about what the person chose. */
    private val NOISE = setOf("t", "v", "ok", "ft_sent", "auto_map_state", "update_seen", "update_notified", "update_check", "carlink_last", "connector_until", "offline_asked_day", "last_normal", "defaults_v50", "defaults_v100", "defaults_v105", "layout_v1", "s2_probe", "connector_notice", "update_snooze")

    private val coord = Regex("-?\\d{1,3}\\.\\d{4,}")
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private var base: HashMap<String, String> = HashMap()
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val main = Handler(Looper.getMainLooper())
    private var pendingExport: Runnable? = null

    private fun sp(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun hidden(key: String): Boolean {
        if (key in HIDDEN) return true
        if (key.split('_').any { it in SECRET_PARTS }) return true
        return false
    }

    private fun shown(key: String, v: Any?): String {
        if (hidden(key)) return "hidden"
        val s = v?.toString() ?: ""
        if (coord.containsMatchIn(s)) return "hidden"
        if (s.length > 120) return "(long value, ${s.length} characters)"
        return s
    }

    private fun cell(s: String): String = "\"" + s.replace("\"", "\"\"").replace('\n', ' ') + "\""

    private fun now(): String = synchronized(fmt) { fmt.format(Date()) }

    /** Current values of every stored setting (hidden ones show "hidden"). */
    fun snapshot(c: Context): TreeMap<String, String> {
        val m = TreeMap<String, String>()
        try { for ((k, v) in sp(c).all) m[k] = shown(k, v) } catch (_: Throwable) {}
        return m
    }

    /** The table written to Download and sent to the relay. */
    fun csv(c: Context): String {
        val sb = StringBuilder()
        sb.append("Nova Navigation settings,build ").append(BuildInfo.label(c)).append(",made ").append(now()).append('\n')
        sb.append("No keys, tokens, passwords, room data, positions, places, routes or trips are written; those show hidden.\n")
        sb.append("Section,Setting,Value\n")
        fun row(sec: String, name: String, v: String) { sb.append(cell(sec)).append(',').append(cell(name)).append(',').append(cell(v)).append('\n') }
        try {
            row("Voice", "Voice language (chosen)", Prefs.voiceLang(c))
            row("Voice", "Voice language (spoken)", Prefs.voiceLangSpoken(c))
            row("Voice", "Sound mode (voice, beep, mute)", Prefs.soundMode(c))
            row("Voice", "Speech rate %", Prefs.ttsRate(c).toString())
            row("Voice", "Speech pitch %", Prefs.ttsPitch(c).toString())
            row("Voice", "Speech engine", Prefs.ttsEngine(c).ifBlank { "phone default" })
            for (l in listOf("en", "ar", "fr")) {
                row("Voice", "Chosen voice for $l", Prefs.ttsVoice(c, l).ifBlank { "phone default" })
                row("Voice", "No installed voice for $l (found by Nova)", Prefs.ttsMissing(c, l).toString())
            }
            row("Voice", "Arabic street names (all, script, none)", Prefs.arNames(c))
            row("Voice", "Compass direction in North-up voice", Prefs.compassVoice(c).toString())
            row("App", "App language", Prefs.appLangRaw(c))
            row("App", "Theme", Prefs.themeMode(c))
            row("Connector", "Connector on (Settings 20.0)", Prefs.connectorActive(c).toString())
        } catch (e: Throwable) { row("Error", "Section Voice/App", e.message ?: "") }
        sb.append("Section,Key,Value\n")
        for ((k, v) in snapshot(c)) row("Stored", k, v)
        return sb.toString()
    }

    private fun changesFile(c: Context) = File(c.filesDir, CHANGES)

    fun changesCsv(c: Context): String? = try {
        val f = changesFile(c)
        if (f.exists() && f.length() > 0) "Time,Key,Old value,New value\n" + f.readText() else null
    } catch (_: Throwable) { null }

    /** Starts the change record: remembers every value now and writes one line for each later change. */
    fun start(c0: Context) {
        val c = c0.applicationContext
        try {
            base = HashMap(snapshot(c))
            val l = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
                if (key == null || key in NOISE || key.startsWith("tts_missing_")) return@OnSharedPreferenceChangeListener
                try {
                    val nv = shown(key, p.all[key])
                    val ov = base[key] ?: "(not set)"
                    base[key] = nv
                    if (nv != ov) {
                        val line = cell(now()) + "," + cell(key) + "," + cell(ov) + "," + cell(if (p.contains(key)) nv else "(removed)") + "\n"
                        val f = changesFile(c)
                        synchronized(SettingsDump) {
                            if (f.exists() && f.length() > MAX_CHANGES) f.writeText(f.readText().takeLast(MAX_CHANGES / 2).substringAfter('\n'))
                            f.appendText(line)
                        }
                        NovaLog.info("SETTING", "Changed $key: $ov -> $nv")
                        scheduleExport(c)
                    }
                } catch (_: Throwable) {}
            }
            listener = l
            sp(c).registerOnSharedPreferenceChangeListener(l)
            scheduleExport(c)
        } catch (e: Throwable) { NovaLog.warn("SETTING", "Settings record did not start: ${e.message}") }
    }

    private fun scheduleExport(c: Context) {
        pendingExport?.let { main.removeCallbacks(it) }
        val r = Runnable { Thread { export(c) }.start() }
        pendingExport = r
        main.postDelayed(r, 3000)
    }

    /** Writes both tables into Download/NovaNavigation/Reports. */
    fun export(c: Context) {
        try {
            DownloadStore.write(c, "Reports", "settings.csv", csv(c).toByteArray(), "text/csv")
            changesCsv(c)?.let { DownloadStore.write(c, "Reports", CHANGES, it.toByteArray(), "text/csv") }
            SummaryFile.export(c)
        } catch (e: Throwable) { NovaLog.warn("SETTING", "Settings files not written: ${e.message}") }
    }
}
