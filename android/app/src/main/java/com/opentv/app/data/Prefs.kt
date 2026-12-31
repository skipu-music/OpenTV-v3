package com.opentv.app.data

import android.content.Context
import com.opentv.app.player.ScaleMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Thin SharedPreferences wrapper. Everything the user chose survives restarts. */
class Prefs(context: Context) {
    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences("opentv", Context.MODE_PRIVATE)

    var scaleMode: ScaleMode
        get() = ScaleMode.fromId(sp.getString(K_SCALE, null))
        set(value) = sp.edit().putString(K_SCALE, value.id).apply()

    var dataSaver: Boolean
        get() = sp.getBoolean(K_DATA_SAVER, false)
        set(value) = sp.edit().putBoolean(K_DATA_SAVER, value).apply()

    /** Show the live data-usage readout on the player. */
    var showDataUsage: Boolean
        get() = sp.getBoolean(K_SHOW_DATA, true)
        set(value) = sp.edit().putBoolean(K_SHOW_DATA, value).apply()

    /** "Clap to change channel" switch (off until the viewer turns it on and allows the microphone). */
    var clapToChange: Boolean
        get() = sp.getBoolean(K_CLAP, false)
        set(value) = sp.edit().putBoolean(K_CLAP, value).apply()

    /** How easily claps are picked up: 0 = low, 1 = medium, 2 = high. */
    var clapSensitivity: Int
        get() = sp.getInt(K_CLAP_SENS, 1).coerceIn(0, 2)
        set(value) = sp.edit().putInt(K_CLAP_SENS, value).apply()

    /**
     * "Smooth playback" cushion in seconds: how far behind live the player stays (as far as the stream's
     * own history allows), so a short loss of internet does not stop the picture. 0 = play at live.
     */
    var bufferCushionSec: Int
        get() = sp.getInt(K_CUSHION, DEFAULT_CUSHION_SEC)
        set(value) = sp.edit().putInt(K_CUSHION, value).apply()

    /** Show the playing channel in a small floating window when the viewer leaves the big player. */
    var floatingWindow: Boolean
        get() = sp.getBoolean(K_FLOATING, true)
        set(value) = sp.edit().putBoolean(K_FLOATING, value).apply()

    /** "Display over other apps" was asked for once (and the viewer said "Not now"): do not ask again by itself. */
    var askedFloating: Boolean
        get() = sp.getBoolean(K_ASKED_FLOATING, false)
        set(value) = sp.edit().putBoolean(K_ASKED_FLOATING, value).apply()

    /** Where the small window was left (pixels from the top left of the screen; -1 = not moved yet). */
    var floatX: Int
        get() = sp.getInt(K_FLOAT_X, -1)
        set(value) = sp.edit().putInt(K_FLOAT_X, value).apply()

    var floatY: Int
        get() = sp.getInt(K_FLOAT_Y, -1)
        set(value) = sp.edit().putInt(K_FLOAT_Y, value).apply()

    /** How wide the small window was left (pixels; 0 = never resized, it starts at its normal size). */
    var floatW: Int
        get() = sp.getInt(K_FLOAT_W, 0)
        set(value) = sp.edit().putInt(K_FLOAT_W, value).apply()

    /** Quality of recordings: 0 = same as the picture on screen, 1 = best available, 2 = data saver (max 480p). */
    var recordQuality: Int
        get() = sp.getInt(K_REC_QUALITY, 0).coerceIn(0, 2)
        set(value) = sp.edit().putInt(K_REC_QUALITY, value).apply()

    /** While the server records, bring the file over only on Wi-Fi (finished recordings are saved on any network). */
    var wifiOnlyDownload: Boolean
        get() = sp.getBoolean(K_WIFI_ONLY, false)
        set(value) = sp.edit().putBoolean(K_WIFI_ONLY, value).apply()

    /** Server recordings (job ids) whose download the viewer paused while they are still recording. */
    var pausedDownloads: Set<String>
        get() = sp.getStringSet(K_PAUSED_DOWNLOADS, null)?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet(K_PAUSED_DOWNLOADS, value).apply()

    /** Names this install to the recorder server, so that it brings home only the recordings of its own schedules. */
    val deviceKey: String
        get() = sp.getString("device_key", null)
            ?: java.util.UUID.randomUUID().toString().replace("-", "").also { sp.edit().putString("device_key", it).apply() }

    /** The channels of the schedules made here (see ScheduledChannels). */
    var scheduledChannels: String?
        get() = sp.getString("scheduled_channels", null)
        set(value) = sp.edit().putString("scheduled_channels", value).apply()

    /** "Display and text size" (1 = the app's normal size). */
    var displaySize: Float
        get() = sp.getFloat("display_size", 1f)
        set(value) = sp.edit().putFloat("display_size", value).apply()

    var textScale: Float
        get() = sp.getFloat("text_scale", 1f)
        set(value) = sp.edit().putFloat("text_scale", value).apply()

    /** The notification permission was asked for once (Android 13+), so recording does not keep asking. */
    var askedNotifications: Boolean
        get() = sp.getBoolean(K_ASKED_NOTIF, false)
        set(value) = sp.edit().putBoolean(K_ASKED_NOTIF, value).apply()

    /**
     * Random id of this installation (not linked to the person, the phone's serial number or any account),
     * created on first use. Kept in a file that Android does not copy into backups, so a phone that restores
     * a backup gets its own id instead of sharing the old phone's.
     */
    val installId: String
        get() {
            val file = File(appContext.noBackupFilesDir, "install_id")
            readLine(file)?.takeIf { it.length >= 32 }?.let { return it }
            return UUID.randomUUID().toString().also { writeLine(file, it) }
        }

    /** Wall-clock time of the last successful install-statistics report (0 = never). */
    var lastStatsReport: Long
        get() = sp.getLong(K_STATS_AT, 0L)
        set(value) = sp.edit().putLong(K_STATS_AT, value).apply()

    /** The owner's admin key, kept only if they chose to stay signed in on the admin screen (never backed up). */
    var adminKey: String?
        get() = readLine(File(appContext.noBackupFilesDir, "admin_key"))?.takeIf { it.isNotEmpty() }
        set(value) {
            val file = File(appContext.noBackupFilesDir, "admin_key")
            if (value.isNullOrEmpty()) file.delete() else writeLine(file, value)
        }

    /** Secret access code of the recorder server, typed once on the "Record" choice (never backed up). */
    var serverCode: String?
        get() = readLine(File(appContext.noBackupFilesDir, "recorder_code"))?.takeIf { it.isNotEmpty() }
        set(value) {
            val file = File(appContext.noBackupFilesDir, "recorder_code")
            if (value.isNullOrEmpty()) file.delete() else writeLine(file, value)
        }

    /** The viewer's own recorder server (their Cloudflare account): address, access code, account (never backed up). */
    var cloudServer: String?
        get() = readLine(File(appContext.noBackupFilesDir, "cloud_server"))?.takeIf { it.isNotEmpty() }
        set(value) {
            val file = File(appContext.noBackupFilesDir, "cloud_server")
            if (value.isNullOrEmpty()) file.delete() else writeLine(file, value)
        }

    /** Recordings made on the server that still have to be brought to the phone (JSON; never backed up). */
    var serverJobs: String?
        get() = readLine(File(appContext.noBackupFilesDir, "server_jobs"))
        set(value) {
            val file = File(appContext.noBackupFilesDir, "server_jobs")
            if (value.isNullOrEmpty()) {
                file.delete()
                return
            }
            try {
                // Write beside it and rename, so a crash never leaves half a list behind.
                val tmp = File(appContext.noBackupFilesDir, "server_jobs.tmp")
                tmp.writeText(value)
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            } catch (e: IOException) {
                // not fatal: the recordings stay on the server until it forgets them
            }
        }

    /** Max video height in px; 0 = automatic. */
    var qualityCap: Int
        get() = sp.getInt(K_QUALITY, 0)
        set(value) = sp.edit().putInt(K_QUALITY, value).apply()

    /** true = dark, false = light, null = follow the system setting. */
    var darkTheme: Boolean?
        get() = if (sp.contains(K_THEME)) sp.getBoolean(K_THEME, true) else null
        set(value) {
            val editor = sp.edit()
            if (value == null) editor.remove(K_THEME) else editor.putBoolean(K_THEME, value)
            editor.apply()
        }

    /** Last update.json received from the server (kept so a pending update still blocks offline). */
    var updateJson: String?
        get() = sp.getString(K_UPDATE, null)
        set(value) = sp.edit().putString(K_UPDATE, value).apply()

    /**
     * True once this install has heard from GitHub about releases (also when GitHub said "no release yet").
     * Not set on a new install or after the app's data was cleared: then the app waits for the internet once.
     */
    var updateVerified: Boolean
        get() = sp.getBoolean(K_UPDATE_VERIFIED, false)
        set(value) = sp.edit().putBoolean(K_UPDATE_VERIFIED, value).apply()

    /** The last choices on the Countries page, so that it opens the way it was left. */
    var browseSource: String?
        get() = sp.getString("browse_source", null)
        set(value) = sp.edit().putString("browse_source", value).apply()

    var browseGenre: String?
        get() = sp.getString("browse_genre", null)
        set(value) = sp.edit().putString("browse_genre", value).apply()

    var browseOrder: String?
        get() = sp.getString("browse_order", null)
        set(value) = sp.edit().putString("browse_order", value).apply()

    var favorites: List<ChannelRef>
        get() = readRefs(K_FAVORITES)
        set(value) = writeRefs(K_FAVORITES, value)

    var recents: List<ChannelRef>
        get() = readRefs(K_RECENTS)
        set(value) = writeRefs(K_RECENTS, value)

    private fun readLine(file: File): String? = try {
        if (file.isFile) file.readText().trim() else null
    } catch (e: IOException) {
        null
    }

    private fun writeLine(file: File, text: String) {
        try {
            file.writeText(text)
        } catch (e: IOException) {
            // not fatal: the value is simply created again next time
        }
    }

    private fun readRefs(key: String): List<ChannelRef> = try {
        val arr = JSONArray(sp.getString(key, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ChannelRef(o.getString("cc"), o.getString("id"), o.getString("n"), o.optString("l", ""))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun writeRefs(key: String, refs: List<ChannelRef>) {
        val arr = JSONArray()
        refs.forEach { r ->
            arr.put(JSONObject().put("cc", r.cc).put("id", r.id).put("n", r.name).put("l", r.logo))
        }
        sp.edit().putString(key, arr.toString()).apply()
    }

    companion object {
        const val DEFAULT_CUSHION_SEC = 60

        private const val K_SHOW_DATA = "show_data_usage"
        private const val K_CLAP = "clap_to_change"
        private const val K_REC_QUALITY = "record_quality"
        private const val K_ASKED_NOTIF = "asked_notifications"
        private const val K_WIFI_ONLY = "wifi_only_download"
        private const val K_PAUSED_DOWNLOADS = "paused_downloads"
        private const val K_FLOATING = "floating_window"
        private const val K_ASKED_FLOATING = "asked_floating"
        private const val K_FLOAT_X = "floating_x"
        private const val K_FLOAT_Y = "floating_y"
        private const val K_FLOAT_W = "floating_w"
        private const val K_CLAP_SENS = "clap_sensitivity"
        private const val K_CUSHION = "buffer_cushion_sec"
        private const val K_STATS_AT = "stats_reported_at"
        private const val K_SCALE = "scale_mode"
        private const val K_DATA_SAVER = "data_saver"
        private const val K_QUALITY = "quality_cap"
        private const val K_THEME = "dark_theme"
        private const val K_UPDATE = "update_json"
        private const val K_UPDATE_VERIFIED = "update_verified"
        private const val K_FAVORITES = "favorites"
        private const val K_RECENTS = "recents"
    }
}
