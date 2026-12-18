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

/** What asking GitHub for update.json came back with. */
sealed interface FetchResult {
    /** GitHub sent the file. */
    data class Body(val text: String) : FetchResult

    /** GitHub answered "not found": the project has not published a release yet, so there is nothing newer. */
    data object NoRelease : FetchResult

    /** No answer: offline, timeout, or any other reply. The next attempt comes soon. */
    data object Failed : FetchResult
}

object UpdateChecker {
    private const val TIMEOUT_MS = 3_000

    suspend fun fetch(url: String): FetchResult = withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.instanceFollowRedirects = true // GitHub's "latest" URL redirects to the release asset
                conn.setRequestProperty("Cache-Control", "no-cache")
                when (conn.responseCode) {
                    200 -> FetchResult.Body(conn.inputStream.bufferedReader().use { it.readText() })
                    404 -> FetchResult.NoRelease
                    else -> FetchResult.Failed
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            FetchResult.Failed
        }
    }
}
