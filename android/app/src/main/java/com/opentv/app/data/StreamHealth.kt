package com.opentv.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opentv.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Which channels did not play in the last check. A GitHub job tests every stream every few hours and publishes the list of
 * dead channels (see [StreamStatus]); this class downloads it each time the app opens (also when the app comes back
 * to the screen and when the internet comes back), keeps the last copy on the phone and exposes the ids in [dead].
 * Channels on the list are marked "may be off"; once a later list no longer has them the mark goes. With no list at all
 * (a new install without internet) nothing is marked.
 */
class StreamHealth(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "stream-status.txt")

    /** Ids of the channels the last check found dead. */
    var dead by mutableStateOf<Set<String>>(emptySet())
        private set

    private var fetching = false
    private var lastSuccess = 0L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { this@StreamHealth.refresh() }
        }
    }

    init {
        // the copy from last time: a few ten kilobytes of text
        try {
            if (file.exists()) StreamStatus.parseDead(file.readText())?.let { dead = it }
        } catch (e: Exception) {
            // unreadable: start without a list
        }
        try {
            appContext.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // no callback: opening the app and coming back to it still refresh
        }
    }

    fun release() {
        try {
            appContext.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // was not registered
        }
    }

    /** Download the list now (at most once every 30 s after a success; a failed attempt may be repeated at once). */
    fun refresh() {
        if (BuildConfig.STATUS_URL.isBlank() || fetching) return
        val now = SystemClock.elapsedRealtime()
        if (lastSuccess != 0L && now - lastSuccess < MIN_GAP_MS) return
        fetching = true
        scope.launch {
            val text = withContext(Dispatchers.IO) { download(BuildConfig.STATUS_URL) }
            fetching = false
            val parsed = text?.let { StreamStatus.parseDead(it) } ?: return@launch
            dead = parsed
            lastSuccess = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) {
                try {
                    file.writeText(text)
                } catch (e: Exception) {
                    // the next start downloads it again
                }
            }
        }
    }

    private fun download(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode == 200) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size <= MAX_BYTES) bytes.toString(Charsets.UTF_8) else null
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TIMEOUT_MS = 6_000
        const val MIN_GAP_MS = 30_000L
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}
