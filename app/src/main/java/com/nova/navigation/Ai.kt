package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

typealias Ctx = android.content.Context

/**
 * Ask AI: Gemini, Groq or Mistral, with the keys you enter in Settings (up to 5 per assistant).
 * Nova starts with key 1 and moves to key 2, 3... only when a key reaches its limit, is overloaded or is refused.
 * When a model is full it first tries another model of the same key. Never throws.
 */
object Ai {
    const val MAX_KEYS = 10
    val providers = listOf("gemini" to "Gemini", "groq" to "Groq", "mistral" to "Mistral")

    fun label(p: String) = providers.firstOrNull { it.first == p }?.second ?: p

    /** Used only until a model list has been read from the provider. */
    fun defaultModel(p: String) = when (p) {
        "groq" -> "llama-3.3-70b-versatile"
        "mistral" -> "mistral-small-latest"
        else -> "gemini-flash-latest"
    }

    fun keyUrl(p: String) = when (p) {
        "groq" -> "https://console.groq.com/keys"
        "mistral" -> "https://console.mistral.ai/api-keys"
        else -> "https://aistudio.google.com/apikey"
    }

    /** Live facts the assistant may use: position and the current trip. Set by the screens. */
    object Context {
        var where: (() -> String)? = null
        var trip: (() -> String)? = null
        /** Destination of the trip in progress (null when not navigating). */
        var dest: (() -> Pair<Point, String>?)? = null
        /** Facts about the road ahead while navigating (jams, incidents, remaining time). */
        var aheadFacts: (() -> String)? = null
        fun text(): String = listOfNotNull(
            try { where?.invoke() } catch (_: Throwable) { null },
            try { trip?.invoke() } catch (_: Throwable) { null }
        ).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** answer or error; allFailed is true when this assistant has no working key left (limit reached, refused or none). */
    data class Outcome(val answer: String?, val error: String?, val allFailed: Boolean = false)

    private fun system(lang: String, extra: String? = null): String {
        val l = when (lang) { "ar" -> "Arabic"; "fr" -> "French"; else -> "English" }
        return "You are the assistant inside Nova Navigation, a driving navigation app. The user may be driving: answer in the language the user wrote or spoke in their last message (Arabic, French or English; if it is mixed, use the main one), and if unclear in $l, " +
            "in at most three short sentences, without lists, and never ask them to read or tap anything while driving. " +
            "Use the trip facts below when they help. You cannot see live traffic, speed cameras or business hours; say so rather than guess. " +
            "Distances are in km and speeds in km/h.\n" + (extra?.let { "$it\n" } ?: "") + Context.text()
    }

    // ------------------------------------------------------------------ models

    private val badWords = listOf(
        "embed", "image", "imagen", "tts", "live", "audio", "aqa", "veo", "whisper", "guard", "orpheus", "playai",
        "safeguard", "moderation", "ocr", "transcribe", "voxtral", "robotics", "computer-use", "learnlm", "vision", "codestral", "compound", "gemma"
    )

    private fun score(p: String, id: String): Double {
        val s = id.lowercase()
        var v = 0.0
        when (p) {
            "gemini" -> {
                val ver = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(s)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
                v += ver * 5
                if (s.contains("flash")) v += 50
                if (s.contains("flash-latest")) v += 30
                if (s.contains("lite")) v -= 40
                if (s.contains("preview") || s.contains("exp") || s.contains("thinking")) v -= 20
            }
            "groq" -> {
                if (s == "llama-3.3-70b-versatile") v += 100
                if (s.contains("versatile")) v += 30
                if (s.contains("70b")) v += 20
                if (s.contains("instant")) v += 10
                if (s.contains("gpt-oss")) v += 15
            }
            else -> {
                if (s == "mistral-small-latest") v += 100
                if (s == "mistral-medium-latest") v += 80
                if (s == "mistral-large-latest") v += 60
                if (s.contains("ministral")) v += 40
                if (s.contains("open-mistral")) v += 30
                if (s.contains("latest")) v += 5
            }
        }
        return v
    }

    /** Chat models only, best first. The first one is the recommended (Auto) model. */
    fun rank(p: String, ids: List<String>): List<String> =
        ids.filter { id -> badWords.none { id.lowercase().contains(it) } }
            .let { if (p == "gemini") it.filter { id -> id.lowercase().startsWith("gemini") } else it }
            .sortedByDescending { score(p, it) }

    fun autoModel(c: Ctx, p: String): String = rank(p, Prefs.aiModelList(c, p)).firstOrNull() ?: defaultModel(p)

    fun currentModel(c: Ctx, p: String): String {
        val chosen = Prefs.aiModel(c, p)
        val list = Prefs.aiModelList(c, p)
        return if (chosen.isNotBlank() && (list.isEmpty() || list.contains(chosen))) chosen else autoModel(c, p)
    }

    private fun modelsToTry(c: Ctx, p: String): List<String> {
        val first = currentModel(c, p)
        val others = rank(p, Prefs.aiModelList(c, p)).filter { it != first }
        return (listOf(first) + others).take(3)
    }

    class ModelList(val ids: List<String>?, val error: String?, val code: Int)

    /** Asks the provider which models this key can use. Costs no tokens. */
    fun fetchModels(p: String, key: String): ModelList {
        val r = try {
            when (p) {
                "gemini" -> Net.getJsonH("AI", "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200", mapOf("x-goog-api-key" to key))
                "groq" -> Net.getJsonH("AI", "https://api.groq.com/openai/v1/models", mapOf("Authorization" to "Bearer $key"))
                else -> Net.getJsonH("AI", "https://api.mistral.ai/v1/models", mapOf("Authorization" to "Bearer $key"))
            }
        } catch (e: Throwable) {
            NovaLog.error("AI", "Model list request failed", e)
            return ModelList(null, "The list could not be requested.", -1)
        }
        if (r.error != null) return ModelList(null, "No connection.", -1)
        val j = r.json
        if (r.code !in 200..299 || j == null) return ModelList(null, errorText(r.json, r.body), r.code)
        val out = ArrayList<String>()
        try {
            if (p == "gemini") {
                val a = j.optJSONArray("models") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val methods = o.optJSONArray("supportedGenerationMethods")
                    var gen = methods == null
                    if (methods != null) for (k in 0 until methods.length()) if (methods.getString(k) == "generateContent") gen = true
                    if (gen) out.add(o.optString("name").removePrefix("models/"))
                }
            } else {
                val a = j.optJSONArray("data") ?: JSONArray()
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val caps = o.optJSONObject("capabilities")
                    if (p == "mistral" && caps != null && !caps.optBoolean("completion_chat", true)) continue
                    out.add(o.optString("id"))
                }
            }
        } catch (e: Throwable) {
            NovaLog.warn("AI", "Unreadable model list: ${e.message}")
        }
        val chat = rank(p, out.filter { it.isNotBlank() })
        return ModelList(chat, null, r.code)
    }

    class TestResult(val ok: Boolean, val message: String, val refused: Boolean = false)

    /** Checks a key and, when it works, remembers the model list. */
    fun testKey(c: Ctx, p: String, key: String): TestResult {
        val k = key.trim()
        if (k.isEmpty()) return TestResult(false, "Paste the ${label(p)} key first.")
        val m = fetchModels(p, k)
        if (m.ids != null) {
            if (m.ids.isEmpty()) return TestResult(false, "The key works but ${label(p)} lists no chat model for it.")
            Prefs.setAiModelList(c, p, m.ids)
            NovaLog.info("AI", "${label(p)} key tested: ${m.ids.size} chat models")
            return TestResult(true, "✓ The ${label(p)} key works. ${m.ids.size} chat models found. Auto uses ${m.ids.first()}.")
        }
        NovaLog.warn("AI", "${label(p)} key test: HTTP ${m.code} ${m.error}")
        return when {
            m.code == -1 -> TestResult(false, "No internet connection or ${label(p)} is unreachable.")
            m.code == 401 || m.code == 403 || isBadKey(m.error) -> TestResult(false, "✗ ${label(p)} refused this key (${m.code}). Copy it again from its key page.", true)
            m.code == 429 -> TestResult(true, "The key is valid but its limit is reached now. Nova will use another key meanwhile.")
            m.code == 402 -> TestResult(false, "✗ ${label(p)} needs a paid plan for this key (HTTP 402).")
            else -> TestResult(false, "${label(p)} answered HTTP ${m.code}. ${m.error.orEmpty().take(120)}")
        }
    }

    private fun isBadKey(msg: String?): Boolean {
        val s = msg.orEmpty().lowercase()
        return s.contains("api key not valid") || s.contains("api_key_invalid") || s.contains("invalid api key") || s.contains("incorrect api key")
    }

    private fun errorText(j: JSONObject?, body: String): String {
        val e = j?.opt("error")
        return when (e) {
            is JSONObject -> e.optString("message")
            is String -> e
            else -> j?.optString("message").orEmpty().ifEmpty { body.take(160) }
        }
    }

    // ------------------------------------------------------------------ asking

    private enum class Kind { OK, LIMIT, OVERLOAD, REFUSED, NOMODEL, OTHER, NETWORK }
    private class Reply(val kind: Kind, val text: String? = null, val msg: String = "", val coolMs: Long = 0L)

    private fun call(p: String, key: String, model: String, sys: String, q: String): Reply {
        val r = try {
            when (p) {
                "gemini" -> Net.postJson("AI", "https://generativelanguage.googleapis.com/v1beta/models/${Net.enc(model)}:generateContent",
                    mapOf("x-goog-api-key" to key),
                    JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", q)))))
                        .put("generationConfig", JSONObject().put("maxOutputTokens", 1024)).toString())
                else -> Net.postJson("AI",
                    if (p == "groq") "https://api.groq.com/openai/v1/chat/completions" else "https://api.mistral.ai/v1/chat/completions",
                    mapOf("Authorization" to "Bearer $key"),
                    JSONObject().put("model", model).put("max_tokens", 800).put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", sys))
                        .put(JSONObject().put("role", "user").put("content", q))).toString())
            }
        } catch (e: Throwable) {
            NovaLog.error("AI", "Request failed", e)
            return Reply(Kind.OTHER, msg = "The question could not be sent.")
        }
        if (r.error != null) return Reply(Kind.NETWORK)
        val j = r.json
        if (r.code in 200..299 && j != null) {
            val text = try {
                if (p == "gemini") {
                    val parts = j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    (0 until parts.length()).map { parts.getJSONObject(it) }.filter { !it.optBoolean("thought", false) }
                        .joinToString("") { it.optString("text") }
                } else j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
            } catch (e: Throwable) {
                NovaLog.warn("AI", "Unreadable answer: ${e.message}")
                ""
            }
            return if (text.isBlank()) Reply(Kind.OTHER, msg = "The answer was empty.") else Reply(Kind.OK, text.trim())
        }
        val msg = errorText(j, r.body)
        NovaLog.warn("AI", "${label(p)} answered ${r.code}: ${msg.take(160)}")
        return when {
            r.code == 429 -> Reply(Kind.LIMIT, msg = msg, coolMs = cooldown(p, r, msg))
            r.code in listOf(500, 502, 503, 504, 529) -> Reply(Kind.OVERLOAD, msg = msg, coolMs = 30_000L)
            r.code == 401 || r.code == 403 || isBadKey(msg) -> Reply(Kind.REFUSED, msg = msg)
            r.code == 404 -> Reply(Kind.NOMODEL, msg = msg)
            r.code == 402 -> Reply(Kind.OTHER, msg = "${label(p)} needs a paid plan for this key (HTTP 402). Use another assistant or add a paid plan.")
            else -> Reply(Kind.OTHER, msg = "${label(p)} error ${r.code}. ${msg.take(120)}")
        }
    }

    /** How long a key rests after a 429: until the daily reset for a daily limit, otherwise the time the provider gave (at least 1 minute). */
    private fun cooldown(p: String, r: Net.Result, msg: String): Long {
        val t = (r.body + " " + msg).lowercase()
        val daily = t.contains("perday") || t.contains("per day") || t.contains("daily") || t.contains("tpd") || t.contains("rpd")
        if (daily) {
            return if (p == "gemini") {
                val pac = Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles")).apply {
                    add(Calendar.DAY_OF_YEAR, 1)
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 1); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }
                (pac.timeInMillis - System.currentTimeMillis()).coerceAtLeast(60_000L)
            } else 60 * 60_000L
        }
        val delay = Regex("\"retryDelay\"\\s*:\\s*\"(\\d+(?:\\.\\d+)?)s\"").find(r.body)?.groupValues?.get(1)?.toDoubleOrNull()?.toLong() ?: 0L
        val s = maxOf(r.retryAfterS, delay, 60L).coerceAtMost(900L)
        return s * 1000L
    }

    private fun mark(c: Ctx, p: String, key: String, coolUntil: Long, refused: Boolean) {
        val list = Prefs.aiKeys(c, p).map { if (it.key == key) Prefs.AiKey(it.name, it.key, coolUntil, refused) else it }
        Prefs.setAiKeys(c, p, list)
    }

    fun clearMarks(c: Ctx, p: String, key: String) = mark(c, p, key, 0L, false)

    fun timeText(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    /** Returns the answer or an error; allFailed means no key of this assistant could answer. */
    fun ask(c: Ctx, question: String, provider: String = Prefs.aiProvider(c), extra: String? = null): Outcome {
        if (NovaFlavor.A5) return Outcome(null, "Ask AI is switched off in Nova A5 (test app for Android 5).", true)
        val all = Prefs.aiKeys(c, provider)
        if (all.isEmpty()) return Outcome(null, "No ${label(provider)} key yet. Add it in Settings › Ask AI.", true)
        val keys = KeyGuard.order(c, all) { it.key }.ifEmpty { all }
        val sys = system(Prefs.guideLang(c), extra)
        val now = System.currentTimeMillis()
        var tried = 0
        var lastMsg: String? = null
        for (k in keys) {
            if (k.refused || k.coolUntil > now) continue
            tried++
            var limited: Reply? = null
            var refused = false
            for (m in modelsToTry(c, provider)) {
                val rep = call(provider, k.key, m, sys, question)
                when (rep.kind) {
                    Kind.OK -> {
                        if (k.coolUntil != 0L) clearMarks(c, provider, k.key)
                        KeyGuard.setValid(c, k.key, true, "ok")
                        NovaLog.info("AI", "${label(provider)} key '${k.name}' answered with $m")
                        return Outcome(rep.text, null)
                    }
                    Kind.NETWORK -> return Outcome(null, "No connection. Check the internet and try again.")
                    Kind.OTHER -> return Outcome(null, rep.msg)
                    Kind.REFUSED -> { refused = true; lastMsg = rep.msg }
                    Kind.NOMODEL -> {
                        if (Prefs.aiModel(c, provider).isNotBlank() && Prefs.aiModel(c, provider) == m) Prefs.setAiModel(c, provider, "")
                        lastMsg = rep.msg
                        continue
                    }
                    Kind.LIMIT, Kind.OVERLOAD -> { limited = rep; lastMsg = rep.msg; continue }
                }
                if (refused) break
            }
            if (refused) {
                mark(c, provider, k.key, 0L, true)
                KeyGuard.setValid(c, k.key, false, "refused")
                NovaLog.warn("AI", "${label(provider)} key '${k.name}' was refused")
                KeyGuard.blocked(c, label(provider), k.name, keys.firstOrNull { it.key != k.key && !it.refused && it.coolUntil <= System.currentTimeMillis() && KeyGuard.valid(c, it.key) != false }?.name, "refused")
            } else if (limited != null) {
                mark(c, provider, k.key, System.currentTimeMillis() + limited.coolMs, false)
                KeyGuard.blocked(c, label(provider), k.name, keys.firstOrNull { it.key != k.key && !it.refused && it.coolUntil <= System.currentTimeMillis() && KeyGuard.valid(c, it.key) != false }?.name, "limit")
                NovaLog.info("AI", "${label(provider)} key '${k.name}' rests until ${timeText(System.currentTimeMillis() + limited.coolMs)}")
            }
        }
        val after = Prefs.aiKeys(c, provider)
        val resting = after.filter { !it.refused && it.coolUntil > System.currentTimeMillis() }
        val msg = when {
            tried == 0 && resting.isNotEmpty() -> "All ${label(provider)} keys are at their limit until ${timeText(resting.minOf { it.coolUntil })}."
            after.all { it.refused } -> "${label(provider)} refused the key. Check it in Settings › Ask AI."
            resting.isNotEmpty() -> "All ${label(provider)} keys are at their limit until ${timeText(resting.minOf { it.coolUntil })}."
            else -> "${label(provider)} could not answer. ${lastMsg.orEmpty().take(100)}"
        }
        return Outcome(null, msg, true)
    }

    class Auto(val out: Outcome, val by: String?)

    /** Build 210: asks the chosen assistant; when it fails (limit, refused, empty answer) and "ask before switching" is off, the next assistant with a working key answers. */
    fun askAuto(c: Ctx, question: String, provider: String = Prefs.aiProvider(c), extra: String? = null): Auto {
        // build 213: no internet or no key here: the linked device answers over Bluetooth
        try { BtService.askViaPhone(c, question, provider, extra)?.let { return it } } catch (_: Throwable) {}
        val o = ask(c, question, provider, extra)
        if (o.answer != null) return Auto(o, null)
        val retry = o.allFailed || (o.error?.contains("empty", true) == true)
        if (!retry || Prefs.aiAskSwitch(c)) return Auto(o, null)
        for (a in alternatives(c, provider)) {
            val o2 = ask(c, question, a, extra)
            if (o2.answer != null) { NovaLog.info("AI", "${label(provider)} failed; ${label(a)} answered"); return Auto(o2, a) }
        }
        return Auto(o, null)
    }

    /** Other assistants that have at least one key that is not refused or resting. */
    fun alternatives(c: Ctx, current: String): List<String> {
        val now = System.currentTimeMillis()
        return providers.map { it.first }.filter { it != current }
            .filter { p -> Prefs.aiKeys(c, p).any { !it.refused && it.coolUntil <= now } }
    }
}
