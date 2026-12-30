package com.nova.navigation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Spoken guidance in English, Arabic or French. Voice data comes from the phone's own text-to-speech. */
class VoiceGuide(private val ctx: Context, private val lang: String) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(ctx, this, Prefs.ttsEngine(ctx).ifBlank { null })
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var ready = false
    var languageOk = false
        private set
    var enabled = true
    private val queue = ArrayList<String>()
    private var focus: AudioFocusRequest? = null

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            NovaLog.error("VOICE", "Text-to-speech engine did not start (status $status)")
            return
        }
        val loc = when (lang) { "ar" -> Locale("ar"); "fr" -> Locale.FRENCH; else -> Locale.US }
        val r = tts.setLanguage(loc)
        languageOk = r >= TextToSpeech.LANG_AVAILABLE
        try { if (lang != "en") Prefs.setTtsMissing(ctx, lang, !languageOk) } catch (_: Throwable) {}
        if (!languageOk) NovaLog.warn("VOICE", "No voice installed for '$lang' (result $r). Install it in Android settings › Text-to-speech.")
        try {
            val vn = Prefs.ttsVoice(ctx, lang)
            if (vn.isNotBlank()) tts.voices?.firstOrNull { it.name == vn }?.let { tts.setVoice(it) }
            tts.setSpeechRate(Prefs.ttsRate(ctx) / 100f)
            tts.setPitch(Prefs.ttsPitch(ctx) / 100f)
        } catch (e: Throwable) { NovaLog.warn("VOICE", "Voice settings not applied: ${e.message}") }
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        ready = true
        queue.forEach { say(it) }
        queue.clear()
    }

    private var noVoiceTold = false

    fun speak(text0: String) {
        var text = if (lang == "ar") arClean(text0, Prefs.arNames(ctx)) else text0
        text = oneLanguage(lang, text)
        if (!enabled || text.isBlank()) return
        if (ready && !languageOk && lang != "en") {
            // Build 152: never switch to another language; say once that the voice is missing
            if (!noVoiceTold) {
                noVoiceTold = true
                NovaLog.warn("VOICE", "Not spoken: no '$lang' voice is installed on this phone (Android Settings › Text-to-speech)")
                try { android.os.Handler(android.os.Looper.getMainLooper()).post { T.toast(ctx, "No voice for this language is installed. Install it in Settings › 5 · Voice and sound, or choose another voice language.", android.widget.Toast.LENGTH_LONG).show() } } catch (_: Throwable) {}
            }
            return
        }
        if (!ready) { queue.add(text); return }
        say(text)
    }

    private fun say(text: String) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26 && focus == null) {
                val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    ).build()
                focus = f
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) am.requestAudioFocus(focus!!)
            NovaLog.info("VOICE", "Said [$lang]: $text")
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nova-${System.nanoTime()}")
        } catch (e: Throwable) {
            NovaLog.warn("VOICE", "Could not speak: ${e.message}")
        }
    }

    /** Stops whatever is being said right now. */
    fun silence() {
        queue.clear()
        try { tts.stop() } catch (_: Throwable) {}
    }

    fun shutdown() {
        try { tts.stop(); tts.shutdown() } catch (_: Throwable) {}
        try { if (android.os.Build.VERSION.SDK_INT >= 26) focus?.let { am.abandonAudioFocusRequest(it) } } catch (_: Throwable) {}
    }

    companion object {
        /** Once per start: finds out which of Arabic and French this device can speak (silent). */
        fun probe(c: Context) {
            try {
                val app = c.applicationContext
                var t: TextToSpeech? = null
                t = TextToSpeech(app, { st ->
                    val tt = t
                    if (st == TextToSpeech.SUCCESS && tt != null) {
                        for ((l, loc) in listOf("ar" to Locale("ar"), "fr" to Locale.FRENCH)) {
                            val ok = try { tt.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE } catch (_: Throwable) { true }
                            Prefs.setTtsMissing(app, l, !ok)
                            if (!ok) NovaLog.warn("VOICE", "This device has no '$l' voice: spoken directions use English until one is installed")
                        }
                        // Build 173: does the voice you use speak with no internet? (some voices are fetched online)
                        try {
                            val vl = Prefs.voiceLang(app)
                            val loc = when (vl) { "ar" -> Locale("ar"); "fr" -> Locale.FRENCH; else -> Locale.US }
                            val vs = tt.voices?.filter { it.locale.language == loc.language } ?: emptyList()
                            val off = vs.any { !it.isNetworkConnectionRequired && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                            NovaLog.info("VOICE", "Offline voice check for '$vl': ${if (off) "a voice that works without internet is installed" else "no voice that works without internet (${vs.size} voice(s) found)"}")
                            if (!off && vs.isNotEmpty() && System.currentTimeMillis() - app.getSharedPreferences("nova_auto", Context.MODE_PRIVATE).getLong("voice_off_note", 0L) > 7L * 86_400_000L) {
                                app.getSharedPreferences("nova_auto", Context.MODE_PRIVATE).edit().putLong("voice_off_note", System.currentTimeMillis()).apply()
                                NovaTiles.notifyPublic(app, T.t("The voice may stay silent without internet. Install the voice data in Android settings, Text-to-speech."))
                            }
                        } catch (_: Throwable) {}
                    }
                    try { tt?.shutdown() } catch (_: Throwable) {}
                }, Prefs.ttsEngine(app).ifBlank { null })
            } catch (_: Throwable) {}
        }

        private val ARABIC = Regex("[\\u0600-\\u06FF\\u0750-\\u077F]")
        private val LATIN = Regex("[A-Za-z\\u00C0-\\u00FF]")
        private val ARABIC_RUN = Regex("[\\u0600-\\u06FF\\u0750-\\u077F]+(\\s+[\\u0600-\\u06FF\\u0750-\\u077F]+)*")

        /** Build 152: keeps a spoken line in one language: English and French lines lose Arabic-script words, Arabic lines lose Latin words. */
        fun oneLanguage(lang: String, text: String): String {
            var t = text
            if (lang != "ar") {
                if (!ARABIC.containsMatchIn(t)) return t
                t = t.replace(ARABIC_RUN, "")
                t = t.replace(Regex("(\\s*\\b(onto|on|to|at|towards|toward|sur|vers|à|au)\\b\\s*)+[,.]*\\s*$", RegexOption.IGNORE_CASE), "")
            } else {
                if (!LATIN.containsMatchIn(t)) return t
                t = t.replace(Regex("[A-Za-z\\u00C0-\\u00FF][A-Za-z\\u00C0-\\u00FF0-9'’.\\-/&]*(\\s+[A-Za-z\\u00C0-\\u00FF][A-Za-z\\u00C0-\\u00FF0-9'’.\\-/&]*)*"), "")
                t = t.replace(Regex("(\\s*(إلى|على|نحو|باتجاه|في|عند)\\s*)+[،,.]*\\s*$"), "")
            }
            return t.replace(Regex("\\s{2,}"), " ").trim().trimEnd('،', ',')
        }

        /** A street name is spoken only when it is written in the same script as the voice. */
        private fun nameFor(lang: String, name: String): String {
            val n = name.trim()
            if (n.isEmpty()) return ""
            return if (lang == "ar") { if (ARABIC.containsMatchIn(n) && !LATIN.containsMatchIn(n)) n else "" }
                   else { if (!ARABIC.containsMatchIn(n)) n else "" }
        }

        private fun distPhrase(lang: String, m: Double): String {
            if (m >= 950.0) {
                val km = Math.round(m / 100.0) / 10.0
                val k = if (km == km.toLong().toDouble()) km.toLong().toString() else km.toString()
                return when (lang) { "ar" -> "بعد $k كيلومتر"; "fr" -> "Dans ${k.replace('.', ',')} kilomètre" + (if (km >= 2) "s" else ""); else -> "In $k kilometre" + (if (km != 1.0) "s" else "") }
            }
            val r = (Math.round(m / 50.0) * 50).toInt().coerceAtLeast(50)
            return when (lang) { "ar" -> "بعد $r متر"; "fr" -> "Dans $r mètres"; else -> "In $r metres" }
        }

        /** Build 152: the spoken turn instruction is made here in the chosen language from the next step (type, side, exit, name), never taken from the route provider's own text. */
        fun maneuver(lang: String, dist: Double, nxt: Routing.Step): String {
            val side = when (nxt.modifier) { "left", "slight left", "sharp left" -> "L"; "right", "slight right", "sharp right" -> "R"; else -> "" }
            val sharp = nxt.modifier.startsWith("sharp"); val slight = nxt.modifier.startsWith("slight")
            val nm = nameFor(lang, nxt.name)
            val ex = nxt.exit.coerceAtLeast(1)
            val act: String
            var onto = true
            when {
                nxt.type == "arrive" -> { onto = false; act = when (lang) { "ar" -> if (side == "L") "ستصل إلى وجهتك على يسارك" else if (side == "R") "ستصل إلى وجهتك على يمينك" else "ستصل إلى وجهتك"
                    "fr" -> if (side == "L") "vous arriverez à destination, sur votre gauche" else if (side == "R") "vous arriverez à destination, sur votre droite" else "vous arriverez à destination"
                    else -> if (side == "L") "you will arrive at your destination, on the left" else if (side == "R") "you will arrive at your destination, on the right" else "you will arrive at your destination" } }
                nxt.isRoundabout -> { onto = false; act = when (lang) { "ar" -> "ادخل الدوار وخذ المخرج $ex"; "fr" -> "entrez dans le rond-point et prenez la sortie $ex"; else -> "enter the roundabout and take exit $ex" } }
                nxt.modifier == "uturn" -> { onto = false; act = when (lang) { "ar" -> "قم بالدوران للخلف"; "fr" -> "faites demi-tour"; else -> "make a U-turn" } }
                nxt.type == "fork" -> act = when (lang) { "ar" -> if (side == "L") "ابق على اليسار عند التفرع" else "ابق على اليمين عند التفرع"; "fr" -> if (side == "L") "gardez la gauche à la bifurcation" else "gardez la droite à la bifurcation"; else -> if (side == "L") "keep left at the fork" else "keep right at the fork" }
                nxt.type == "merge" -> act = when (lang) { "ar" -> if (side == "L") "اندمج إلى اليسار" else "اندمج إلى اليمين"; "fr" -> if (side == "L") "insérez-vous à gauche" else "insérez-vous à droite"; else -> if (side == "L") "merge left" else "merge right" }
                nxt.type == "off ramp" -> act = when (lang) { "ar" -> if (side == "L") "اتخذ المخرج على اليسار" else "اتخذ المخرج على اليمين"; "fr" -> if (side == "L") "prenez la sortie à gauche" else "prenez la sortie à droite"; else -> if (side == "L") "take the exit on the left" else "take the exit on the right" }
                nxt.type == "on ramp" -> act = when (lang) { "ar" -> if (side == "L") "اتخذ المنحدر على اليسار" else "اتخذ المنحدر على اليمين"; "fr" -> if (side == "L") "prenez la bretelle à gauche" else "prenez la bretelle à droite"; else -> if (side == "L") "take the ramp on the left" else "take the ramp on the right" }
                side == "L" -> act = when (lang) {
                    "ar" -> if (sharp) "انعطف بحدة إلى اليسار" else if (slight) "انعطف قليلًا إلى اليسار" else "انعطف يسارًا"
                    "fr" -> if (sharp) "tournez franchement à gauche" else if (slight) "tournez légèrement à gauche" else "tournez à gauche"
                    else -> if (sharp) "turn sharp left" else if (slight) "bear left" else "turn left" }
                side == "R" -> act = when (lang) {
                    "ar" -> if (sharp) "انعطف بحدة إلى اليمين" else if (slight) "انعطف قليلًا إلى اليمين" else "انعطف يمينًا"
                    "fr" -> if (sharp) "tournez franchement à droite" else if (slight) "tournez légèrement à droite" else "tournez à droite"
                    else -> if (sharp) "turn sharp right" else if (slight) "bear right" else "turn right" }
                else -> act = when (lang) { "ar" -> "تابع مستقيمًا"; "fr" -> "continuez tout droit"; else -> "continue straight" }
            }
            val tail = if (onto && nm.isNotEmpty()) when (lang) { "ar" -> (if (act.contains("إلى")) " نحو $nm" else " إلى $nm"); "fr" -> " sur $nm"; else -> " onto $nm" } else ""
            return distPhrase(lang, dist) + (if (lang == "ar") "، " else ", ") + act + tail
        }

        /** Arabic voice and street names: mode all keeps everything, script drops names written in Latin letters, none drops the name after "to". */
        fun arClean(text: String, mode: String): String {
            if (mode == "all") return text
            var t = text
            if (mode == "none") {
                val m = Regex("\\s(إلى|باتجاه|نحو)\\s").find(t)
                if (m != null) t = t.substring(0, m.range.first)
            } else {
                t = t.replace(Regex("[A-Za-z][A-Za-z0-9'’.\\-/&]*(\\s+[A-Za-z][A-Za-z0-9'’.\\-/&]*)*"), "")
            }
            if (t == text) return text
            t = t.replace(Regex("(\\s*(إلى|على|نحو|باتجاه|في|عند)\\s*)+[،,.]*\\s*$"), "")
            return t.replace(Regex("\\s{2,}"), " ").trim().trimEnd('،', ',')
        }

        /** Voices and speech engines installed on the phone (for the pickers in Settings 9). */
        fun withVoices(c: Context, engine: String?, cb: (List<android.speech.tts.Voice>, List<TextToSpeech.EngineInfo>) -> Unit) {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            var t: TextToSpeech? = null
            t = TextToSpeech(c.applicationContext, { st ->
                val tt = t
                if (st == TextToSpeech.SUCCESS && tt != null) {
                    val v = try { tt.voices?.toList() ?: emptyList() } catch (_: Throwable) { emptyList() }
                    val e = try { tt.engines ?: emptyList() } catch (_: Throwable) { emptyList() }
                    main.post { cb(v, e) }
                    try { tt.shutdown() } catch (_: Throwable) {}
                } else main.post { cb(emptyList(), emptyList()) }
            }, engine)
        }

        fun phrase(lang: String, key: String): String = when (key) {
            "reroute" -> when (lang) { "ar" -> "إعادة حساب المسار"; "fr" -> "Recalcul de l'itinéraire"; else -> "Recalculating the route" }
            "rerouted" -> when (lang) { "ar" -> "تم تحديث المسار"; "fr" -> "Itinéraire mis à jour"; else -> "Route updated" }
            "arrive" -> when (lang) { "ar" -> "لقد وصلت إلى وجهتك"; "fr" -> "Vous êtes arrivé"; else -> "You have arrived" }
            "overspeed" -> when (lang) { "ar" -> "تجاوز السرعة المحددة"; "fr" -> "Vitesse limite dépassée"; else -> "Speed limit exceeded" }
            "camera" -> when (lang) { "ar" -> "كاميرا سرعة أمامك"; "fr" -> "Radar de vitesse devant"; else -> "Speed camera ahead" }
            "faster" -> when (lang) { "ar" -> "يوجد طريق أسرع"; "fr" -> "Un itinéraire plus rapide est disponible"; else -> "A faster route is available" }
            "test" -> when (lang) { "ar" -> "هذا اختبار للصوت"; "fr" -> "Ceci est un test de la voix"; else -> "This is a voice test" }
            "nogps" -> when (lang) { "ar" -> "لا يوجد تحديد للموقع بالأقمار الصناعية - يتم عرض موقعك التقريبي"; "fr" -> "Pas de GPS - position approximative affichée"; else -> "No GPS - showing your approximate location" }
            "light" -> when (lang) { "ar" -> "إشارة مرور أمامك، خفف السرعة"; "fr" -> "Feu de signalisation devant, ralentissez"; else -> "Traffic light ahead, slow down" }
            "proceed" -> when (lang) { "ar" -> "توجه إلى المسار المحدد"; "fr" -> "Rejoignez l'itinéraire en surbrillance"; else -> "Proceed to highlighted route" }
            "gpsdist" -> when (lang) { "ar" -> "إشارة الأقمار الصناعية مضطربة"; "fr" -> "Signal GPS perturbé"; else -> "GPS signal disturbed" }
            else -> ""
        }

        /** Lane advice. kind: right, left, one (lane a of m), range (a to b), list (a, b, ... with %s). */
        /** Advice for lanes that are only a guess (the map gives the lane count but not where each lane goes). */
        fun continueStraight(lang: String): String = when (lang) { "ar" -> "تابع مستقيمًا"; "fr" -> "Continuez tout droit"; else -> "Continue straight" }

    fun skipHint(lang: String, right: Boolean, skip: Int): String = when (lang) {
        "ar" -> if (right) { if (skip == 1) "تجاوز أول تقاطع يمين، ثم انعطف يمينًا" else "تجاوز الطرق الجانبية على اليمين، ثم انعطف يمينًا" }
                else { if (skip == 1) "تجاوز أول تقاطع يسار، ثم انعطف يسارًا" else "تجاوز الطرق الجانبية على اليسار، ثم انعطف يسارًا" }
        "fr" -> if (right) { if (skip == 1) "Ignorez la première à droite, puis tournez à droite" else "Ignorez les routes latérales à droite, puis tournez à droite" }
                else { if (skip == 1) "Ignorez la première à gauche, puis tournez à gauche" else "Ignorez les routes latérales à gauche, puis tournez à gauche" }
        else -> if (right) { if (skip == 1) "Skip the first right, then turn right" else "Skip the side roads on the right, then turn right" }
                else { if (skip == 1) "Skip the first left, then turn left" else "Skip the side roads on the left, then turn left" }
    }

    fun laneProbably(lang: String, fam: String, n: Int): String = when (lang) {
            "ar" -> if (fam == "right") (if (n == 1) "على الأرجح ابق في المسار الأيمن" else "على الأرجح ابق في المسارات اليمنى")
                    else (if (n == 1) "على الأرجح ابق في المسار الأيسر" else "على الأرجح ابق في المسارات اليسرى")
            "fr" -> if (fam == "right") (if (n == 1) "Probablement, restez sur la voie de droite" else "Probablement, restez sur les voies de droite")
                    else (if (n == 1) "Probablement, restez sur la voie de gauche" else "Probablement, restez sur les voies de gauche")
            else -> if (fam == "right") (if (n == 1) "Probably keep to the right lane" else "Probably keep to the right lanes")
                    else (if (n == 1) "Probably keep to the left lane" else "Probably keep to the left lanes")
        }

        fun laneText(lang: String, kind: String, a: Int, b: Int, m: Int): String = when (lang) {
            "ar" -> when (kind) {
                "right" -> "ابق في المسار الأيمن"; "left" -> "ابق في المسار الأيسر"
                "one" -> "ابق في المسار $a من $m"; "range" -> "ابق في المسارات من $a إلى $b"
                else -> "ابق في المسارات %s"
            }
            "fr" -> when (kind) {
                "right" -> "Restez sur la voie de droite"; "left" -> "Restez sur la voie de gauche"
                "one" -> "Restez sur la voie $a sur $m"; "range" -> "Restez sur les voies $a à $b"
                else -> "Restez sur les voies %s"
            }
            else -> when (kind) {
                "right" -> "Stay in the right lane"; "left" -> "Stay in the left lane"
                "one" -> "Stay in lane $a of $m"; "range" -> "Stay in lanes $a to $b"
                else -> "Stay in lanes %s"
            }
        }

        /** Early warning: what is ahead and, when mins > 0, that a different road saves that many minutes. */
        fun warning(lang: String, type: String, mins: Int): String {
            val what = when (type) {
                "accident" -> when (lang) { "ar" -> "حادث أمامك"; "fr" -> "Accident devant"; else -> "Accident ahead" }
                "closure" -> when (lang) { "ar" -> "الطريق مغلق أمامك"; "fr" -> "Route fermée devant"; else -> "Road closed ahead" }
                "jam_severe" -> when (lang) { "ar" -> "توقف في حركة المرور أمامك"; "fr" -> "Circulation arrêtée devant"; else -> "Stopped traffic ahead" }
                else -> when (lang) { "ar" -> "ازدحام شديد أمامك"; "fr" -> "Fort trafic devant"; else -> "Heavy traffic ahead" }
            }
            val tail = if (mins > 0) when (lang) {
                "ar" -> "طريق آخر يوفر $mins دقيقة"
                "fr" -> "Une autre route fait gagner $mins minutes"
                else -> "A different road saves $mins minutes"
            } else when (lang) {
                "ar" -> "لا يوجد طريق أسرع"
                "fr" -> "Aucun itinéraire plus rapide"
                else -> "No faster road found"
            }
            return "$what. $tail"
        }

        private val dirs = listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")

        /** Compass word for a bearing in degrees, in the chosen language. */
        fun compass(lang: String, deg: Double): String {
            val i = (((deg % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8
            return when (lang) {
                "ar" -> listOf("الشمال", "الشمال الشرقي", "الشرق", "الجنوب الشرقي", "الجنوب", "الجنوب الغربي", "الغرب", "الشمال الغربي")[i]
                "fr" -> listOf("le nord", "le nord-est", "l'est", "le sud-est", "le sud", "le sud-ouest", "l'ouest", "le nord-ouest")[i]
                else -> dirs[i]
            }
        }

        /** " heading north" added to a spoken instruction when the map is North-up. */
        fun heading(lang: String, deg: Double): String = when (lang) {
            "ar" -> "، باتجاه ${compass(lang, deg)}"
            "fr" -> ", cap vers ${compass(lang, deg)}"
            else -> ", heading ${compass(lang, deg)}"
        }
    }
}
