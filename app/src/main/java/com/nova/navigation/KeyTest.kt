package com.nova.navigation

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** "Test key" buttons. Return a plain sentence for the user; every result is also logged. */
object KeyTest {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun mapbox(token: String): String {
        val t = token.trim()
        if (t.isEmpty()) return "Paste a Mapbox public token first."
        if (t.startsWith("sk.")) return "That is a SECRET token (sk.). Use the PUBLIC token that starts with pk."
        if (!t.startsWith("pk.")) return "A Mapbox public token starts with pk. Check what you pasted."
        return try {
            http.newCall(Request.Builder().url("https://api.mapbox.com/styles/v1/mapbox/streets-v12?access_token=$t").build())
                .execute().use { r ->
                    NovaLog.info("KEYTEST", "Mapbox: HTTP ${r.code}")
                    when {
                        r.isSuccessful -> "✓ The Mapbox token works."
                        r.code == 401 -> "✗ Mapbox refused this token (401). Copy it again from your Access tokens page."
                        else -> "Mapbox answered HTTP ${r.code}. Try again later."
                    }
                }
        } catch (e: Throwable) {
            NovaLog.warn("KEYTEST", "Mapbox test failed: ${e.javaClass.simpleName} ${e.message}")
            "No internet connection or Mapbox is unreachable. Check your connection and try again."
        }
    }

    fun tomtom(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return "Paste the TomTom key first."
        return try {
            http.newCall(Request.Builder().url("https://api.tomtom.com/search/2/search/london.json?limit=1&key=$k").build()).execute().use { r ->
                NovaLog.info("KEYTEST", "TomTom: HTTP ${r.code}")
                when {
                    r.isSuccessful -> "✓ The TomTom key works for Search. Routing must also be enabled for the key."
                    r.code == 401 || r.code == 403 -> "✗ TomTom refused this key (${r.code}). Check it in your TomTom dashboard."
                    else -> "TomTom answered HTTP ${r.code}. Try again later."
                }
            }
        } catch (e: Throwable) {
            NovaLog.warn("KEYTEST", "TomTom test failed: ${e.javaClass.simpleName} ${e.message}")
            "No internet connection or TomTom is unreachable."
        }
    }

    fun google(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return "Paste the Google key first."
        return try {
            val body = """{"textQuery":"london"}""".toRequestBody("application/json".toMediaType())
            http.newCall(Request.Builder().url("https://places.googleapis.com/v1/places:searchText")
                .header("X-Goog-Api-Key", k).header("X-Goog-FieldMask", "places.displayName").post(body).build()).execute().use { r ->
                NovaLog.info("KEYTEST", "Google: HTTP ${r.code}")
                when {
                    r.isSuccessful -> "✓ The Google key works for Places. The Routes API must also be enabled."
                    r.code == 400 || r.code == 403 -> "✗ Google refused this key (${r.code}). Enable Places API (New) and Routes API, and check billing."
                    else -> "Google answered HTTP ${r.code}. Try again later."
                }
            }
        } catch (e: Throwable) {
            NovaLog.warn("KEYTEST", "Google test failed: ${e.javaClass.simpleName} ${e.message}")
            "No internet connection or Google is unreachable."
        }
    }

    fun github(token: String): String {
        val t = token.trim()
        if (t.isEmpty()) return "Paste the GitHub token first."
        return try {
            http.newCall(
                Request.Builder()
                    .url("https://api.github.com/repos/thescorpio007/nova-test-relay/contents/navigation")
                    .header("Authorization", "Bearer $t")
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "NovaNavigation")
                    .build()
            ).execute().use { r ->
                NovaLog.info("KEYTEST", "GitHub: HTTP ${r.code}")
                when {
                    r.isSuccessful -> "✓ The connector token works."
                    r.code == 401 -> "✗ GitHub refused this token (401). It may be wrong or expired."
                    r.code == 403 || r.code == 404 -> "✗ The token cannot reach nova-test-relay. Select that repository and Contents: Read and write."
                    else -> "GitHub answered HTTP ${r.code}. Try again later."
                }
            }
        } catch (e: Throwable) {
            NovaLog.warn("KEYTEST", "GitHub test failed: ${e.javaClass.simpleName} ${e.message}")
            "No internet connection or GitHub is unreachable. Check your connection and try again."
        }
    }
}
