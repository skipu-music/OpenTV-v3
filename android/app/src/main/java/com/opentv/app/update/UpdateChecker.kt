package com.opentv.app.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Parses update.json. Returns null for anything malformed or if the APK URL is not https. */
fun parseUpdateInfo(text: String): UpdateInfo? = try {
    val o = JSONObject(text)
    val apkUrl = o.getString("apkUrl")
    if (!apkUrl.startsWith("https://")) {
        null
    } else {
        UpdateInfo(
            versionCode = o.getLong("versionCode"),
            versionName = o.optString("versionName", ""),
            apkUrl = apkUrl,
            sha256 = o.optString("sha256", "").ifBlank { null },
            notes = o.optString("notes", ""),
            force = o.optBoolean("force", true),
        )
    }
} catch (e: Exception) {
    null
}

object UpdateChecker {
    private const val TIMEOUT_MS = 3_000

    /**
     * Downloads update.json. Returns null on any failure (offline, no release published yet = 404, ...)
     * so a failed check never locks anybody out of the app.
     */
    suspend fun fetch(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.instanceFollowRedirects = true // GitHub's "latest" URL redirects to the release asset
                conn.setRequestProperty("Cache-Control", "no-cache")
                if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            null
        }
    }
}
