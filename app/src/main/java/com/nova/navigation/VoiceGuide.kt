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

    fun speak(text0: String) {
        val text = if (lang == "ar") arClean(text0, Prefs.arNames(ctx)) else text0
        if (!enabled || text.isBlank()) return
        if (!ready) { queue.add(text); return }
        say(text)
    }

    private fun say(text: String) {
        try {
            if (focus == null) {
                val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    ).build()
                focus = f
            }
            am.requestAudioFocus(focus!!)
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
        try { focus?.let { am.abandonAudioFocusRequest(it) } } catch (_: Throwable) {}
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
                    }
                    try { tt?.shutdown() } catch (_: Throwable) {}
                }, Prefs.ttsEngine(app).ifBlank { null })
            } catch (_: Throwable) {}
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
            "nogps" -> when (lang) { "ar" -> "لا يوجد GPS - يتم عرض موقعك التقريبي"; "fr" -> "Pas de GPS - position approximative affichée"; else -> "No GPS - showing your approximate location" }
            "light" -> when (lang) { "ar" -> "إشارة مرور أمامك، خفف السرعة"; "fr" -> "Feu de signalisation devant, ralentissez"; else -> "Traffic light ahead, slow down" }
            "proceed" -> when (lang) { "ar" -> "توجه إلى المسار المحدد"; "fr" -> "Rejoignez l'itinéraire en surbrillance"; else -> "Proceed to highlighted route" }
            "gpsdist" -> when (lang) { "ar" -> "إشارة GPS مضطربة"; "fr" -> "Signal GPS perturbé"; else -> "GPS signal disturbed" }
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
