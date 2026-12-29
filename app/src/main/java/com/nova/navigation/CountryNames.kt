package com.nova.navigation

import android.content.Context
import java.util.Locale

/**
 * Build 185: the exact (official short) name of a country with its flag, for every map and routing pack shown to the person.
 * Stored names and file names do not change (no re-download); only what is shown does. Countries are matched by ISO code.
 */
object CountryNames {
    private val official = mapOf(
        "BA" to "Bosnia and Herzegovina", "CI" to "Côte d'Ivoire", "CD" to "Democratic Republic of the Congo", "CG" to "Republic of the Congo",
        "MM" to "Myanmar", "PS" to "Palestine", "CZ" to "Czechia", "TR" to "Türkiye", "MK" to "North Macedonia", "SZ" to "Eswatini",
        "CV" to "Cabo Verde", "KM" to "Comoros", "GB" to "United Kingdom", "US" to "United States", "KR" to "South Korea", "LA" to "Laos",
        "SY" to "Syria", "IR" to "Iran", "RU" to "Russia", "VN" to "Vietnam", "MD" to "Moldova", "TZ" to "Tanzania", "BO" to "Bolivia",
        "VE" to "Venezuela", "BN" to "Brunei", "AE" to "United Arab Emirates", "GW" to "Guinea-Bissau", "HK" to "Hong Kong", "MO" to "Macao"
    )

    // pack names written by the pack builder (from the download-server file names) that are not the country name; one pack can hold several countries
    private val packNames = mapOf(
        "bosnia herzegovina" to listOf("BA"), "czech republic" to listOf("CZ"), "macedonia" to listOf("MK"), "isle of man" to listOf("IM"),
        "ireland and northern ireland" to listOf("IE", "GB:Northern Ireland"), "azores" to listOf("PT:Azores"), "faroe islands" to listOf("FO"),
        "israel and palestine" to listOf("IL", "PS"), "malaysia singapore brunei" to listOf("MY", "SG", "BN"), "congo brazzaville" to listOf("CG"),
        "congo democratic republic" to listOf("CD"), "comores" to listOf("KM"), "cape verde" to listOf("CV"), "ivory coast" to listOf("CI"),
        "senegal and gambia" to listOf("SN", "GM"), "swaziland" to listOf("SZ"), "turkey" to listOf("TR"), "guinea bissau" to listOf("GW"),
        "united arab emirates" to listOf("AE")
    )

    private fun norm(t: String): String = java.text.Normalizer.normalize(t.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

    private val byName: Map<String, String> by lazy {
        val m = HashMap<String, String>()
        for (iso in Locale.getISOCountries()) {
            m[norm(Locale("", iso).getDisplayCountry(Locale.ENGLISH))] = iso
            m[norm(name(iso))] = iso
        }
        m
    }

    fun name(iso: String): String = official[iso] ?: try { Locale("", iso).getDisplayCountry(Locale.ENGLISH).ifBlank { iso } } catch (_: Throwable) { iso }

    fun flag(iso: String): String {
        if (iso.length != 2 || !iso.all { it in 'A'..'Z' }) return ""
        return String(Character.toChars(0x1F1E6 + (iso[0] - 'A'))) + String(Character.toChars(0x1F1E6 + (iso[1] - 'A')))
    }

    private fun one(code: String): String {
        val iso = code.substringBefore(':'); val own = code.substringAfter(':', "")
        val f = flag(iso)
        return (if (f.isEmpty()) "" else "$f ") + (if (own.isNotEmpty()) own else name(iso))
    }

    /** "🇦🇪 United Arab Emirates" for "United Arab Emirates", "United Arab Emirates (auto)", "UAE"-like stored names; null when it is not a country. */
    fun isoOf(stored: String): String? {
        val n = norm(stored.replace(Regex("\\((auto|[0-9]+ km)\\)"), "").trim())
        packNames[n]?.firstOrNull()?.let { return it.substringBefore(':') }
        return byName[n]
    }

    /** The shown name of a country map. */
    fun mapLabel(stored: String): String {
        val iso = isoOf(stored) ?: return stored
        val n = norm(stored.replace(Regex("\\((auto|[0-9]+ km)\\)"), "").trim())
        return if (packNames[n] != null && packNames[n]!!.size > 1) packNames[n]!!.joinToString(" · ") { one(it) } else one(iso)
    }

    /** The shown name of a routing pack (one pack may hold several countries). */
    fun packLabel(stored: String): String {
        val n = norm(stored)
        packNames[n]?.let { return it.joinToString(" · ") { c -> one(c) } }
        val iso = byName[n] ?: return stored
        return one(iso)
    }

    /** Build 188: the ISO codes of the countries a routing pack holds (from its name); empty when the name is not known. */
    fun isosOfPack(stored: String): List<String> {
        val n = norm(stored)
        packNames[n]?.let { return it.map { c -> c.substringBefore(':') } }
        return byName[n]?.let { listOf(it) } ?: emptyList()
    }

    /** "Route 1798470692289" -> "Route to Yas Island"; "Saved 1798..." the same; other names unchanged (country names get flags). */
    fun display(c: Context, stored: String): String {
        val m = Regex("^(?:Route|Saved)(?: route:?)? (\\d{8,})$").find(stored.trim())
        if (m != null) {
            val id = m.groupValues[1]
            val item = try { SavedRoutes.list(c).firstOrNull { it.id == id } } catch (_: Throwable) { null }
            val d = SimpleDate.of(id)
            return if (item != null) T.t("Route to") + " " + item.destName else T.t("Trip map strip") + (if (d.isNotEmpty()) " · $d" else "")
        }
        val rp = T.t("Routing pack") + " "
        if (stored.startsWith(rp)) return rp + packLabel(stored.removePrefix(rp))
        if (stored.startsWith("Routing pack ")) return "Routing pack " + packLabel(stored.removePrefix("Routing pack "))
        return mapLabel(stored)
    }

    private object SimpleDate {
        fun of(id: String): String = try { java.text.SimpleDateFormat("d MMM yyyy", Locale.US).format(java.util.Date(id.toLong())) } catch (_: Throwable) { "" }
    }
}
