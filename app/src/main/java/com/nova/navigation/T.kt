package com.nova.navigation

import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * The app language (screens, tutorials, Ask AI). The spoken directions have their own setting (Prefs.voiceLang).
 * English is the source text. Arabic and French come from assets/i18n.tsv: one line per text,
 * English, tab, Arabic, tab, French. A {} in the English text matches any value (for example "{} km"), and
 * {} or {1} {2} in the translation put those values back. Anything without a translation stays English.
 * Digits are always 0-9 and units stay km, km/h.
 */
object T {
    @Volatile var cur = "en"
        private set
    /** Goes up every time the language changes, so open screens know to redraw. */
    @Volatile var version = 0
        private set

    private class Pat(val re: Regex, val ar: String, val fr: String, val weight: Int)

    private var exact: HashMap<String, Array<String>> = HashMap()
    private var pats: List<Pat> = emptyList()
    private var loaded = false
    private val cache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 700
    }

    val rtl: Boolean get() = cur == "ar"

    /** The phone language (not the app language): English, Arabic or French; English for anything else. */
    fun phoneLang(): String = systemLang()

    /** The language chosen in Settings 16.1; "auto" follows the phone (English if the phone is another language). */
    fun resolve(c: Context): String = when (val s = Prefs.appLangRaw(c)) {
        "en", "ar", "fr" -> s
        else -> systemLang()
    }

    private fun systemLang(): String {
        val l = try { android.content.res.Resources.getSystem().configuration.let { cf -> if (android.os.Build.VERSION.SDK_INT >= 24) cf.locales[0].language else @Suppress("DEPRECATION") cf.locale.language } } catch (_: Throwable) { "en" }
        return when (l) { "ar" -> "ar"; "fr" -> "fr"; else -> "en" }
    }

    fun init(c: Context) {
        load(c)
        setLang(resolve(c))
        Locale.setDefault(Locale.forLanguageTag("$cur-u-nu-latn"))
    }

    fun refresh(c: Context) {
        val n = resolve(c)
        if (n != cur) { setLang(n); version++ }
    }

    private fun setLang(l: String) {
        synchronized(cache) { cache.clear() }
        cur = l
    }

    private fun load(c: Context) {
        if (loaded) return
        try {
            val ex = HashMap<String, Array<String>>()
            val ps = ArrayList<Pat>()
            val am = c.applicationContext.assets
            val files = (am.list("i18n") ?: emptyArray()).filter { it.endsWith(".tsv") }.sorted()
            for (fn in files) am.open("i18n/$fn").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (raw in lines) {
                    if (raw.isBlank() || raw.startsWith("#")) continue
                    val f = raw.split('\t')
                    if (f.size < 3) continue
                    val en = f[0].replace("\\n", "\n")
                    val ar = f[1].replace("\\n", "\n").ifBlank { en }
                    val fr = f[2].replace("\\n", "\n").ifBlank { en }
                    if (en.contains("{}")) {
                        val parts = en.split("{}")
                        val sb = StringBuilder("^")
                        parts.forEachIndexed { i, s ->
                            sb.append(Regex.escape(s))
                            if (i < parts.size - 1) sb.append("(.+?)")
                        }
                        sb.append("$")
                        ps.add(Pat(Regex(sb.toString(), RegexOption.DOT_MATCHES_ALL), ar, fr, en.length - 2 * (parts.size - 1)))
                    } else ex[en] = arrayOf(ar, fr)
                }
            }
            exact = ex
            pats = ps.sortedByDescending { it.weight }
            loaded = true
        } catch (e: Throwable) {
            NovaLog.error("LANG", "Could not read the translation table", e)
        }
    }

    private fun fill(tpl: String, groups: List<String>): String {
        var i = 0
        return Regex("\\{(\\d*)\\}").replace(tpl) { m ->
            val n = m.groupValues[1]
            val g = if (n.isEmpty()) groups.getOrNull(i++) else groups.getOrNull(n.toInt() - 1)
            g ?: ""
        }
    }

    /** Translates one UI text into the app language. Safe to call with any string. */
    fun t(s: String): String {
        if (cur == "en") return s
        if (cur == "ar") when (s) { "←" -> return "→"; "→" -> return "←"; "‹" -> return "›"; "›" -> return "‹" }
        if (s.length < 2) return s
        return tr(s, cur)
    }

    private fun tr(s: String, lang: String): String {
        if (!s.any { it in 'A'..'Z' || it in 'a'..'z' }) return s
        synchronized(cache) { cache[s]?.let { return it } }
        val idx = if (lang == "ar") 0 else 1
        var out = exact[s]?.get(idx)
        if (out == null) {
            val trimmed = s.trim()
            if (trimmed != s && trimmed.isNotEmpty()) {
                exact[trimmed]?.get(idx)?.let { out = s.substring(0, s.indexOf(trimmed)) + it + s.substring(s.indexOf(trimmed) + trimmed.length) }
            }
        }
        if (out == null) {
            for (p in pats) {
                val m = p.re.matchEntire(s) ?: continue
                val groups = m.groupValues.drop(1).map { tr(it, lang) }
                out = fill(if (idx == 0) p.ar else p.fr, groups)
                break
            }
        }
        if (out == null && s.contains('\n')) {
            // text made of several lines: translate line by line
            out = s.split('\n').joinToString("\n") { tr(it, lang) }
        }
        val r = out ?: s
        synchronized(cache) { cache[s] = r }
        return r
    }

    fun tc(s: CharSequence?): CharSequence? = if (s is String) t(s) else s

    fun arr(a: Array<String>): Array<String> = Array(a.size) { t(a[it]) }

    fun toast(c: Context, text: CharSequence, duration: Int): NovaNotice = NovaNotice(c, tc(text) ?: "", duration)

    /** Context in the app language: sets the locale (digits stay 0-9) and the layout direction (Arabic is right to left). */
    fun wrap(base: Context): Context {
        val lang = try { resolve(base) } catch (_: Throwable) { "en" }
        val loc = Locale.forLanguageTag("$lang-u-nu-latn")
        Locale.setDefault(loc)
        val conf = Configuration(base.resources.configuration)
        conf.setLocale(loc)
        conf.setLayoutDirection(loc)
        return base.createConfigurationContext(conf)
    }
}

/** Every Nova screen: shows in the app language and redraws itself when the language is changed. */
open class NovaActivity : AppCompatActivity() {
    private var seen = T.version

    private var scaleSeen = 100

    override fun attachBaseContext(newBase: Context) {
        val wrapped = T.wrap(newBase)
        val pct = try { Prefs.boxScale(newBase) } catch (_: Throwable) { 100 }
        scaleSeen = pct
        if (pct == 100) { super.attachBaseContext(wrapped); return }
        val conf = Configuration(wrapped.resources.configuration)
        conf.densityDpi = conf.densityDpi * pct / 100
        super.attachBaseContext(wrapped.createConfigurationContext(conf))
    }

    private fun applyOrientation() {
        requestedOrientation = when (Prefs.boxOrient(this)) {
            "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        if (overrideConfiguration != null) {
            val ui = overrideConfiguration.uiMode
            overrideConfiguration.setTo(baseContext.resources.configuration)
            overrideConfiguration.uiMode = ui
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    /** False while something that must not restart is running (a trip). */
    open fun canRedraw(): Boolean = true

    override fun onResume() {
        super.onResume()
        try { applyOrientation() } catch (_: Throwable) {}
        if (Prefs.boxScale(this) != scaleSeen && canRedraw()) { recreate(); return }
        if (seen != T.version && canRedraw()) {
            seen = T.version
            recreate()
        }
    }
}

open class NTextView(c: Context) : TextView(c) {
    override fun setText(text: CharSequence?, type: TextView.BufferType?) {
        super.setText(EmojiFont.fix(T.tc(text)), type)
    }
}

open class NButton(c: Context) : Button(c) {
    override fun setText(text: CharSequence?, type: TextView.BufferType?) {
        super.setText(EmojiFont.fix(T.tc(text)), type)
    }
}

open class NEditText @JvmOverloads constructor(c: Context, a: android.util.AttributeSet? = null) : EditText(c, a) {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val h = hint
        if (h != null) { val t = T.tc(h); if (t != h.toString()) hint = t }
    }
}

/** Dialog builder that translates titles, messages and buttons. */
open class TBuilder(c: Context) : AlertDialog.Builder(c) {
    override fun setTitle(title: CharSequence?): AlertDialog.Builder = super.setTitle(T.tc(title))
    override fun setMessage(message: CharSequence?): AlertDialog.Builder = super.setMessage(T.tc(message))
    override fun setPositiveButton(text: CharSequence?, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        super.setPositiveButton(T.tc(text), listener)
    override fun setNegativeButton(text: CharSequence?, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        super.setNegativeButton(T.tc(text), listener)
    override fun setNeutralButton(text: CharSequence?, listener: DialogInterface.OnClickListener?): AlertDialog.Builder =
        super.setNeutralButton(T.tc(text), listener)
}

