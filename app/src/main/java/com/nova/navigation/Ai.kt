package com.nova.navigation

import org.json.JSONArray
import org.json.JSONObject

/** Ask AI: Claude, ChatGPT or Gemini, with the key you enter in Settings. Never throws. */
object Ai {
    val providers = listOf("claude" to "Claude", "openai" to "ChatGPT", "gemini" to "Gemini")

    fun label(p: String) = providers.firstOrNull { it.first == p }?.second ?: p

    fun defaultModel(p: String) = when (p) {
        "openai" -> "gpt-4o-mini"
        "gemini" -> "gemini-2.0-flash"
        else -> "claude-sonnet-5-5"
    }

    fun keyUrl(p: String) = when (p) {
        "openai" -> "https://platform.openai.com/api-keys"
        "gemini" -> "https://aistudio.google.com/apikey"
        else -> "https://console.anthropic.com/settings/keys"
    }

    /** Live facts the assistant may use: position and the current trip. Set by the screens. */
    object Context {
        var where: (() -> String)? = null
        var trip: (() -> String)? = null
        fun text(): String = listOfNotNull(
            try { where?.invoke() } catch (_: Throwable) { null },
            try { trip?.invoke() } catch (_: Throwable) { null }
        ).filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun system(c: android.content.Context, lang: String): String {
        val l = when (lang) { "ar" -> "Arabic"; "fr" -> "French"; else -> "English" }
        return "You are the assistant inside Nova Navigation, a driving navigation app. The user may be driving: answer in $l, " +
            "in at most three short sentences, without lists, and never ask them to read or tap anything while driving. " +
            "Use the trip facts below when they help. You cannot see live traffic, speed cameras or business hours; say so rather than guess. " +
            "Distances are in km and speeds in km/h.\n" + Context.text()
    }

    /** Returns the answer, or an error message in second place. */
    fun ask(c: android.content.Context, question: String, provider: String = Prefs.aiProvider(c)): Pair<String?, String?> {
        val key = Prefs.aiKey(c, provider)
        if (key.isBlank()) return Pair(null, "No ${label(provider)} key yet. Add it in Settings › Ask AI.")
        val model = Prefs.aiModel(c, provider)
        val sys = system(c, Prefs.guideLang(c))
        val r = try {
            when (provider) {
                "openai" -> Net.postJson("AI", "https://api.openai.com/v1/chat/completions",
                    mapOf("Authorization" to "Bearer $key"),
                    JSONObject().put("model", model).put("max_tokens", 300).put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", sys))
                        .put(JSONObject().put("role", "user").put("content", question))).toString())
                "gemini" -> Net.postJson("AI", "https://generativelanguage.googleapis.com/v1beta/models/${Net.enc(model)}:generateContent",
                    mapOf("x-goog-api-key" to key),
                    JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
                        .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", question)))))
                        .put("generationConfig", JSONObject().put("maxOutputTokens", 300)).toString())
                else -> Net.postJson("AI", "https://api.anthropic.com/v1/messages",
                    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
                    JSONObject().put("model", model).put("max_tokens", 300).put("system", sys)
                        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", question))).toString())
            }
        } catch (e: Throwable) {
            NovaLog.error("AI", "Request failed", e)
            return Pair(null, "The question could not be sent.")
        }
        if (r.error != null) return Pair(null, "No connection. Check the internet and try again.")
        val j = r.json
        if (r.code !in 200..299 || j == null) {
            val msg = try { j?.optJSONObject("error")?.optString("message").orEmpty() } catch (_: Throwable) { "" }
            NovaLog.warn("AI", "${label(provider)} answered ${r.code}: $msg")
            return Pair(null, when (r.code) {
                401, 403 -> "${label(provider)} refused the key. Check it in Settings › Ask AI."
                404 -> "${label(provider)} does not know the model \"$model\". Change it in Settings › Ask AI."
                429 -> "${label(provider)} says too many requests or no credit left."
                else -> "${label(provider)} error ${r.code}. ${msg.take(120)}"
            })
        }
        val text = try {
            when (provider) {
                "openai" -> j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
                "gemini" -> j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
                else -> j.getJSONArray("content").getJSONObject(0).getString("text")
            }
        } catch (e: Throwable) {
            NovaLog.warn("AI", "Unreadable answer: ${e.message}")
            null
        }
        return if (text.isNullOrBlank()) Pair(null, "The answer was empty.") else Pair(text.trim(), null)
    }
}
