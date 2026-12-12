package com.opentv.app.stats

import android.content.Context
import android.os.Build
import com.opentv.app.BuildConfig
import com.opentv.app.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/**
 * Anonymous install statistics, so the owner can see how many phones use the app.
 *
 * What is sent (once a day at most, only when the owner has set up a statistics address, see README):
 *  - a random id made on the phone (no link to the person, an account or the phone's serial number),
 *  - the phone model and Android version, the app version, and when the app was first installed.
 * Nothing else: no name, location, channel history or advertising id.
 */
class StatsReporter(private val context: Context, private val prefs: Prefs) {

    val enabled: Boolean get() = BuildConfig.STATS_URL.isNotEmpty()

    /** Sends this phone's record if it has not been sent today. Silent: any failure is retried at the next launch. */
    suspend fun reportIfDue() {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (!StatsPolicy.isDue(prefs.lastStatsReport, now)) return
        withContext(Dispatchers.IO) {
            try {
                val installedAt = context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
                val body = JSONObject()
                    .put("action", "register")
                    .put("id", prefs.installId)
                    .put("model", StatsPolicy.deviceName(Build.MANUFACTURER, Build.MODEL))
                    .put("android", Build.VERSION.RELEASE ?: "")
                    .put("appVersion", BuildConfig.APP_VERSION_NAME)
                    .put("installedAt", Instant.ofEpochMilli(installedAt).toString())
                val reply = StatsApi.post(BuildConfig.STATS_URL, body)
                if (reply.optBoolean("ok")) prefs.lastStatsReport = now
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // offline, server busy, ...: try again next time the app starts
            }
        }
    }
}

// ---- admin side: what the hidden admin screen shows ---------------------------------------

data class DeviceRow(
    val model: String,
    val android: String,
    val appVersion: String,
    val installedAt: String?,
    val lastSeen: String?,
)

data class AdminData(val count: Int, val active7d: Int, val devices: List<DeviceRow>)

sealed interface AdminResult {
    data class Ok(val data: AdminData) : AdminResult
    data object WrongKey : AdminResult
    data class Failed(val message: String) : AdminResult
}

object StatsAdmin {
    /** Asks the statistics server for the list. [key] is the ADMIN_KEY the owner put into the Apps Script. */
    suspend fun load(key: String): AdminResult = withContext(Dispatchers.IO) {
        try {
            val reply = StatsApi.post(
                BuildConfig.STATS_URL,
                JSONObject().put("action", "list").put("key", key),
            )
            if (!reply.optBoolean("ok")) {
                return@withContext when (reply.optString("error")) {
                    "forbidden" -> AdminResult.WrongKey
                    "key-not-set" -> AdminResult.Failed("Set ADMIN_KEY in the Apps Script first (see README).")
                    else -> AdminResult.Failed("The server refused the request.")
                }
            }
            val list = reply.optJSONArray("devices") ?: JSONArray()
            val rows = (0 until list.length()).map { i ->
                val o = list.getJSONObject(i)
                DeviceRow(
                    model = o.optString("model"),
                    android = o.optString("android"),
                    appVersion = o.optString("appVersion"),
                    installedAt = o.optString("installedAt").ifEmpty { null },
                    lastSeen = o.optString("lastSeen").ifEmpty { null },
                )
            }
            AdminResult.Ok(AdminData(reply.optInt("count", rows.size), reply.optInt("active7d", 0), rows))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            AdminResult.Failed("Could not read the statistics server (" + (e.message ?: e.javaClass.simpleName) + "). Check the internet connection.")
        } catch (e: Exception) {
            AdminResult.Failed("Unexpected problem: " + e.javaClass.simpleName + " " + (e.message ?: ""))
        }
    }
}
