package com.nova.navigation

/** Spoken and banner instructions for providers that do not supply them (OpenStreetMap, TomTom, Google). */
object Instr {
    private fun t(lang: String, en: String, ar: String, fr: String) = when (lang) { "ar" -> ar; "fr" -> fr; else -> en }

    private fun ord(lang: String, n: Int): String = when (lang) {
        "ar" -> listOf("الأول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن").getOrNull(n - 1) ?: n.toString()
        "fr" -> if (n == 1) "1re" else "${n}e"
        else -> when {
            n % 100 in 11..13 -> "${n}th"
            n % 10 == 1 -> "${n}st"
            n % 10 == 2 -> "${n}nd"
            n % 10 == 3 -> "${n}rd"
            else -> "${n}th"
        }
    }

    private fun dir(lang: String, mod: String): String = when (mod) {
        "left" -> t(lang, "Turn left", "انعطف يسارًا", "Tournez à gauche")
        "right" -> t(lang, "Turn right", "انعطف يمينًا", "Tournez à droite")
        "slight left" -> t(lang, "Bear left", "انحرف قليلًا إلى اليسار", "Tournez légèrement à gauche")
        "slight right" -> t(lang, "Bear right", "انحرف قليلًا إلى اليمين", "Tournez légèrement à droite")
        "sharp left" -> t(lang, "Turn sharp left", "انعطف بحدة إلى اليسار", "Tournez franchement à gauche")
        "sharp right" -> t(lang, "Turn sharp right", "انعطف بحدة إلى اليمين", "Tournez franchement à droite")
        "uturn" -> t(lang, "Make a U-turn", "قم بالدوران للخلف", "Faites demi-tour")
        else -> t(lang, "Continue straight", "تابع مستقيمًا", "Continuez tout droit")
    }

    fun text(lang: String, type: String, mod: String, name: String, exit: Int): String {
        fun withName(base: String) =
            if (name.isBlank()) base else base + t(lang, " onto ", " إلى ", " sur ") + name
        return when (type) {
            "arrive" -> t(lang, "You will arrive at your destination", "ستصل إلى وجهتك", "Vous arriverez à destination")
            "depart" -> t(lang, "Start driving", "ابدأ القيادة", "Commencez à rouler")
            "roundabout", "rotary", "roundabout turn" ->
                if (exit > 0) {
                    val o = ord(lang, exit)
                    withName(t(lang, "At the roundabout, take the $o exit", "عند الدوار، اتخذ المخرج $o", "Au rond-point, prenez la $o sortie"))
                } else t(lang, "Enter the roundabout", "ادخل الدوار", "Entrez dans le rond-point")
            else -> withName(dir(lang, mod))
        }
    }

    private fun inPhrase(lang: String, d: Int) = when (d) {
        1000 -> t(lang, "In 1 kilometre,", "بعد كيلومتر واحد،", "Dans 1 kilomètre,")
        else -> t(lang, "In $d metres,", "بعد $d متر،", "Dans $d mètres,")
    }

    /**
     * Adds voice and banner instructions to steps that have none. The instructions on step i describe
     * the manoeuvre at the END of step i (the start of step i+1), like Mapbox does.
     * texts[i], when given, is the provider's own wording for the manoeuvre that starts step i.
     */
    fun fill(steps: List<Routing.Step>, lang: String, texts: List<String>? = null): List<Routing.Step> =
        steps.mapIndexed { i, s ->
            val nx = steps.getOrNull(i + 1)
            if (s.voice.isNotEmpty() || nx == null) return@mapIndexed s
            val txt = texts?.getOrNull(i + 1)?.takeIf { it.isNotBlank() } ?: text(lang, nx.type, nx.modifier, nx.name, nx.exit)
            val v = ArrayList<Routing.Voice>()
            if (s.distance > 1300) v.add(Routing.Voice(1000.0, "${inPhrase(lang, 1000)} $txt"))
            if (s.distance > 400) v.add(Routing.Voice(300.0, "${inPhrase(lang, 300)} $txt"))
            if (s.distance > 100) v.add(Routing.Voice(60.0, txt)) else v.add(Routing.Voice(s.distance, txt))
            val banner = Routing.Banner(s.distance, nx.name.takeIf { it.isNotBlank() } ?: txt, nx.type, nx.modifier, emptyList())
            Routing.Step(
                s.distance, s.name, s.type, s.modifier, s.exit, s.bearingBefore, s.bearingAfter,
                s.drivingSide, v, listOf(banner), s.intersections, s.ref, s.toll, s.duration, s.tunnel
            )
        }
}
