package com.opentv.app.data

import android.content.Context
import com.opentv.app.player.ScaleMode
import org.json.JSONArray
import org.json.JSONObject

/** Thin SharedPreferences wrapper. Everything the user chose survives restarts. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("opentv", Context.MODE_PRIVATE)

    var scaleMode: ScaleMode
        get() = ScaleMode.fromId(sp.getString(K_SCALE, null))
        set(value) = sp.edit().putString(K_SCALE, value.id).apply()

    var dataSaver: Boolean
        get() = sp.getBoolean(K_DATA_SAVER, false)
        set(value) = sp.edit().putBoolean(K_DATA_SAVER, value).apply()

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

    var favorites: List<ChannelRef>
        get() = readRefs(K_FAVORITES)
        set(value) = writeRefs(K_FAVORITES, value)

    var recents: List<ChannelRef>
        get() = readRefs(K_RECENTS)
        set(value) = writeRefs(K_RECENTS, value)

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

    private companion object {
        const val K_SCALE = "scale_mode"
        const val K_DATA_SAVER = "data_saver"
        const val K_QUALITY = "quality_cap"
        const val K_THEME = "dark_theme"
        const val K_UPDATE = "update_json"
        const val K_FAVORITES = "favorites"
        const val K_RECENTS = "recents"
    }
}
