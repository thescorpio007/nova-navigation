package com.nova.navigation

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Build 93: Nova records the voice itself and an AI turns it into text (Groq Whisper first, then Gemini). */
object VoiceRec {
    private var rec: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L

    private val http = OkHttpClient.Builder().addInterceptor(NetShare.interceptor).connectTimeout(15, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

    val recording: Boolean get() = rec != null
    fun seconds(): Int = if (rec == null) 0 else ((System.currentTimeMillis() - startedAt) / 1000).toInt()

    /** Starts recording at once. Returns false when the microphone could not be opened. */
    fun start(c: Context): Boolean {
        stopQuiet()
        return try {
            val f = File(c.cacheDir, "nova-voice.m4a"); if (f.exists()) f.delete()
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(16000); r.setAudioChannels(1); r.setAudioEncodingBitRate(48000)
            r.setOutputFile(f.absolutePath)
            r.prepare(); r.start()
            rec = r; file = f; startedAt = System.currentTimeMillis()
            NovaLog.info("VOICE", "Recording started")
            true
        } catch (e: Throwable) {
            NovaLog.warn("VOICE", "Recording could not start: ${e.javaClass.simpleName} ${e.message}")
            stopQuiet(); false
        }
    }

    /** Stops and returns the audio file, or null when it was too short or failed. */
    fun stop(): File? {
        val r = rec ?: return null
        val ms = System.currentTimeMillis() - startedAt
        rec = null
        return try {
            r.stop(); r.release()
            val f = file
            NovaLog.info("VOICE", "Recording stopped after ${ms / 100 / 10.0} s, ${f?.length() ?: 0} bytes")
            if (ms < 600 || f == null || !f.exists() || f.length() < 800) null else f
        } catch (e: Throwable) {
            try { r.release() } catch (_: Throwable) {}
            NovaLog.warn("VOICE", "Recording stop failed: ${e.message}"); null
        }
    }

    fun cancel() { stopQuiet(); try { file?.delete() } catch (_: Throwable) {} }

    private fun stopQuiet() {
        val r = rec ?: return
        rec = null
        try { r.stop() } catch (_: Throwable) {}
        try { r.release() } catch (_: Throwable) {}
    }

    class Out(val text: String?, val error: String?)

    /** Turns the recording into text. Never logs keys or the text itself. */
    fun transcribe(c: Context, f: File, lang: String): Out {
        var lastErr = "No AI key for voice. Add a Groq or Gemini key in Settings 12."
        val order = listOf("groq", "gemini")
        for (p in order) {
            val now = System.currentTimeMillis()
            val keys = KeyGuard.order(c, Prefs.aiKeys(c, p).filter { !it.refused && it.coolUntil < now }) { it.key }
            for (k in keys) {
                try {
                    val r = if (p == "groq") viaGroq(c, k.key, f, lang) else viaGemini(c, k.key, f, lang)
                    if (r.first != null) { KeyGuard.setValid(c, k.key, true, "ok"); NovaLog.info("VOICE", "${Ai.label(p)} understood the voice (${f.length() / 1024} KB)"); return Out(r.first, null) }
                    lastErr = r.second
                    if (r.second.contains("HTTP 401") || r.second.contains("HTTP 403")) KeyGuard.setValid(c, k.key, false, r.second)
                    NovaLog.warn("VOICE", "${Ai.label(p)}: ${r.second}")
                } catch (e: Throwable) {
                    lastErr = "No connection or ${Ai.label(p)} is unreachable."
                    NovaLog.warn("VOICE", "${Ai.label(p)}: ${e.javaClass.simpleName} ${e.message}")
                    return Out(null, lastErr)
                }
            }
        }
        return Out(null, lastErr)
    }

    /** Build 159: the language is never forced; Whisper detects it, and a hint lists the words you use (places, Gulf Arabic, French). */
    private fun hint(c: Context): String {
        val v = try { VoiceLearn.vocabulary(c).joinToString(", ") } catch (_: Throwable) { "" }
        return ("مرحبا، وين أبوظبي؟ Je veux aller à Dubai. Navigate to Fujairah. $v").take(400)
    }

    private fun viaGroq(c: Context, key: String, f: File, lang: String): Pair<String?, String> {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "voice.m4a", f.asRequestBody("audio/mp4".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3")
            .addFormDataPart("prompt", hint(c))
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")
            .build()
        val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $key").header("User-Agent", "NovaNavigation").post(body).build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (r.code in 200..299) {
                val t = try { JSONObject(s).optString("text").trim() } catch (_: Throwable) { "" }
                return if (t.isEmpty()) null to "Groq heard no words." else t to ""
            }
            return null to "Groq answered HTTP ${r.code}."
        }
    }

    private fun viaGemini(c: Context, key: String, f: File, lang: String): Pair<String?, String> {
        val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        val vocab = try { VoiceLearn.vocabulary(c).joinToString(", ") } catch (_: Throwable) { "" }
        val j = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
            .put(JSONObject().put("text", "Transcribe this speech exactly as spoken. The speaker may use Arabic (Gulf, Levantine or other), French or English, even mixed in one sentence: write each word in the language it was spoken, Arabic in Arabic script, French and English in Latin letters. Place names that may appear: $vocab. Reply with the spoken words only, no comments, no translation."))
            .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/mp4").put("data", b64))))))
        val model = Prefs.aiModel(c, "gemini").ifEmpty { "gemini-2.0-flash" }
        val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", key).header("User-Agent", "NovaNavigation")
            .post(j.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (r.code in 200..299) {
                val t = try {
                    val parts = JSONObject(s).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                    (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }.trim()
                } catch (_: Throwable) { "" }
                return if (t.isEmpty()) null to "Gemini heard no words." else t to ""
            }
            return null to "Gemini answered HTTP ${r.code}."
        }
    }
}
