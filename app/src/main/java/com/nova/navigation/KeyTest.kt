package com.nova.navigation

import okhttp3.OkHttpClient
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
