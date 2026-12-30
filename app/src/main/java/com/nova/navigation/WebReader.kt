package com.nova.navigation

import android.content.Context
import org.json.JSONObject

/**
 * Build 210: Ask AI can read the web as plain text. Nova itself fetches Wikipedia and a text-only search page, strips scripts, styles,
 * pictures and menus, keeps a few KB of text and gives only that text to the assistant, which must answer from it and name the source.
 * No Google pages (they need scripts and forbid scraping) and no Google key. If nothing readable is found, the answer says so.
 */
object WebReader {
    class Src(val title: String, val url: String)
    class Answer(val text: String?, val error: String?, val sources: List<Src>, val allFailed: Boolean = false)

    private const val MAX_TOTAL = 24_000
    private const val PER_SOURCE = 5_000

    fun strip(html: String): String {
        var s = html
        s = Regex("(?is)<(script|style|noscript|svg|nav|header|footer|form|iframe|head)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?is)<!--.*?-->").replace(s, " ")
        s = Regex("(?is)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>").replace(s, "\n")
        s = Regex("(?is)<[^>]+>").replace(s, " ")
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        s = Regex("[ \\t\\u00a0]+").replace(s, " ")
        s = Regex("\\s*\\n\\s*").replace(s, "\n")
        return s.trim()
    }

    private fun wiki(q: String): List<Pair<Src, String>> {
        val out = ArrayList<Pair<Src, String>>()
        for (lang in listOf("en")) {
            val r = Net.getJson("WEB", "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=${Net.enc(q)}&format=json&srlimit=2")
            val arr = r.json?.optJSONObject("query")?.optJSONArray("search") ?: continue
            for (i in 0 until arr.length()) {
                val title = arr.optJSONObject(i)?.optString("title") ?: continue
                val e = Net.getJson("WEB", "https://$lang.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exintro=1&titles=${Net.enc(title)}&format=json&redirects=1")
                val pages = e.json?.optJSONObject("query")?.optJSONObject("pages") ?: continue
                val key = pages.keys().asSequence().firstOrNull() ?: continue
                val txt = pages.optJSONObject(key)?.optString("extract")?.trim().orEmpty()
                if (txt.length > 40) out.add(Src("Wikipedia: $title", "https://$lang.wikipedia.org/wiki/" + title.replace(' ', '_')) to txt.take(PER_SOURCE))
            }
        }
        return out
    }

    private fun duck(q: String): List<Pair<Src, String>> {
        val out = ArrayList<Pair<Src, String>>()
        val html = Net.getText("WEB", "https://html.duckduckgo.com/html/?q=${Net.enc(q)}", 250_000) ?: return out
        val links = Regex("(?is)<a[^>]+class=\"result__a\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>").findAll(html).toList()
        val snips = Regex("(?is)<a[^>]+class=\"result__snippet\"[^>]*>(.*?)</a>").findAll(html).map { strip(it.groupValues[1]) }.toList()
        var pagesRead = 0
        for ((i, m) in links.take(5).withIndex()) {
            var u = m.groupValues[1].replace("&amp;", "&")
            val up = Regex("uddg=([^&]+)").find(u)
            if (up != null) u = java.net.URLDecoder.decode(up.groupValues[1], "UTF-8")
            if (u.startsWith("//")) u = "https:$u"
            if (!u.startsWith("https://") || u.contains("duckduckgo.com")) continue
            val title = strip(m.groupValues[2]).take(90)
            var text = snips.getOrNull(i).orEmpty()
            if (pagesRead < 2) {
                Net.getText("WEB", u, 200_000)?.let { h ->
                    val body = strip(Regex("(?is)<body[^>]*>(.*)").find(h)?.groupValues?.get(1) ?: h)
                    if (body.length > 200) { text = body.take(PER_SOURCE); pagesRead++ }
                }
            }
            if (text.length > 30) out.add(Src(title.ifBlank { u }, u) to text)
        }
        return out
    }

    /** Blocking. */
    fun ask(c: Context, question: String): Answer {
        val prov = Prefs.aiProvider(c)
        // 1. a short search phrase
        var q = question.trim()
        val sq = Ai.askAuto(c, "Write ONE short web search phrase (2 to 7 words, English, no quotes, no other words) for this question: \"$question\"", prov, "Reply with the phrase only. This overrides the length rules.").out
        sq.answer?.lines()?.firstOrNull { it.isNotBlank() }?.trim()?.trim('"')?.takeIf { it.length in 3..90 }?.let { q = it }
        if (sq.answer == null && sq.error != null && sq.allFailed) return Answer(null, sq.error, emptyList(), true)
        NovaLog.info("WEB", "Web question searched as: ${q.take(60)}")
        // 2. read
        val srcs = ArrayList<Pair<Src, String>>()
        try { srcs.addAll(wiki(q)) } catch (e: Throwable) { NovaLog.warn("WEB", "Wikipedia failed: ${e.javaClass.simpleName}") }
        try { srcs.addAll(duck(q)) } catch (e: Throwable) { NovaLog.warn("WEB", "Text search failed: ${e.javaClass.simpleName}") }
        if (srcs.isEmpty()) return Answer(null, "I could not read any web page now. Check the internet, or ask without the web.", emptyList())
        val sb = StringBuilder()
        val used = ArrayList<Src>()
        for ((i, p) in srcs.withIndex()) {
            val chunk = "[${i + 1}] ${p.first.title} (${p.first.url})\n${p.second}\n\n"
            if (sb.length + chunk.length > MAX_TOTAL) break
            sb.append(chunk); used.add(p.first)
        }
        val prompt = "Answer the question ONLY from the numbered texts below. Name the source numbers like [1]. If the texts do not contain the answer, say exactly: not found in the texts I read. " +
            "Never use your own memory for facts, numbers, times, prices or opening hours.\nQuestion: $question\n\nTEXTS:\n$sb"
        val o = Ai.askAuto(c, prompt, prov, "Answer in at most 5 short sentences. This overrides the length rules.").out
        val t = o.answer ?: return Answer(null, o.error ?: "No answer.", used, o.allFailed)
        return Answer(t, null, used)
    }
}
