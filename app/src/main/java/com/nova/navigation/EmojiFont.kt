package com.nova.navigation

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.MetricAffectingSpan

/**
 * Build 219 (Nova A5 only): Android 5 does not know most emoji, so they appear as empty boxes. In Nova A5 the emoji are drawn with a
 * small black-and-white icon font that is inside the app (assets/NovaEmoji.ttf), in the colour of the text. The other apps are not changed.
 */
object EmojiFont {
    @Volatile private var tf: Typeface? = null
    @Volatile private var cov: HashSet<Int>? = null
    @Volatile private var failed = false

    private class Face(private val f: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(p: TextPaint) { p.typeface = f }
        override fun updateMeasureState(p: TextPaint) { p.typeface = f }
    }

    private fun load(): Boolean {
        if (tf != null && cov != null) return true
        if (failed) return false
        return try {
            val a = NovaApp.instance?.assets ?: return false
            val t = Typeface.createFromAsset(a, "NovaEmoji.ttf")
            val set = HashSet<Int>()
            a.open("emoji_cmap.txt").bufferedReader().use { r -> r.readText().split(' ').forEach { if (it.isNotEmpty()) set.add(it.toInt(16)) } }
            cov = set; tf = t; true
        } catch (e: Throwable) { failed = true; NovaLog.warn("UI", "Icon font not loaded: ${e.message}"); false }
    }

    private fun wanted(cp: Int): Boolean =
        cp >= 0x1F000 || cp in 0x2600..0x26FF || cp in 0x2B00..0x2BFF || cp in 0x2300..0x23FF ||
            cp == 0x2705 || cp == 0x2728 || cp == 0x274C || cp == 0x274E || cp in 0x2753..0x2755 || cp == 0x2757 || cp in 0x2795..0x2797 || cp == 0x27A1 || cp == 0x2764

    fun fix(t: CharSequence?): CharSequence? {
        if (!NovaFlavor.A5 || t == null || t.isEmpty()) return t
        var any = false
        var i = 0
        while (i < t.length) { val cp = Character.codePointAt(t, i); if (cp == 0x2630 || (cp >= 0x2300 && wanted(cp))) { any = true; break }; i += Character.charCount(cp) }
        if (!any || !load()) return t
        val sb = SpannableStringBuilder(t)
        // the three-bar menu sign is not in Android 5's fonts: use the equal-sign with three bars that it has
        i = 0
        while (i < sb.length) {
            val cp = Character.codePointAt(sb, i); val n = Character.charCount(cp)
            if (cp == 0x2630) { sb.replace(i, i + 1, "\u2261") }
            else if (wanted(cp) && cov!!.contains(cp)) sb.setSpan(Face(tf!!), i, i + n, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            i += n
        }
        return sb
    }
}
