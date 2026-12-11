package com.opentv.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the channel JSON that `scripts/build-data.mjs` produces (bundled under assets/data):
 *   countries.json, categories.json, search.json, {CC}.json, g/{genre}.json
 * All parsing happens on Dispatchers.IO and results are cached in memory.
 */
class ChannelRepository(private val context: Context) {

    private val byCountry = ConcurrentHashMap<String, List<Channel>>()
    private val byGenre = ConcurrentHashMap<String, List<ChannelRef>>()

    @Volatile private var countryList: List<Country>? = null
    @Volatile private var genreList: List<Genre>? = null
    @Volatile private var searchIndex: List<ChannelRef>? = null

    /** False when the APK was built without running build-data.mjs. */
    fun hasData(): Boolean = try {
        context.assets.list("data")?.contains("countries.json") == true
    } catch (e: IOException) {
        false
    }

    private fun readAsset(path: String): String? = try {
        context.assets.open("data/$path").use { it.readBytes().toString(Charsets.UTF_8) }
    } catch (e: IOException) {
        null
    }

    private inline fun <T> JSONArray.mapObjects(f: (JSONObject) -> T): List<T> {
        val out = ArrayList<T>(length())
        for (i in 0 until length()) out.add(f(getJSONObject(i)))
        return out
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    suspend fun countries(): List<Country> = countryList ?: withContext<List<Country>>(Dispatchers.IO) {
        val text = readAsset("countries.json") ?: return@withContext emptyList()
        JSONArray(text).mapObjects { Country(it.getString("code"), it.getString("name"), it.optInt("count")) }
    }.also { if (it.isNotEmpty()) countryList = it }

    suspend fun genres(): List<Genre> = genreList ?: withContext<List<Genre>>(Dispatchers.IO) {
        val text = readAsset("categories.json") ?: return@withContext emptyList()
        JSONArray(text).mapObjects { Genre(it.getString("id"), it.getString("name"), it.optInt("count")) }
    }.also { if (it.isNotEmpty()) genreList = it }

    suspend fun channels(cc: String): List<Channel> = byCountry[cc] ?: withContext<List<Channel>>(Dispatchers.IO) {
        val text = readAsset("$cc.json") ?: return@withContext emptyList()
        JSONArray(text).mapObjects { o ->
            Channel(
                cc = cc,
                id = o.getString("id"),
                name = o.getString("n"),
                logo = o.optString("l", ""),
                categories = o.optJSONArray("c").strings(),
                streams = (o.optJSONArray("s") ?: JSONArray()).mapObjects {
                    StreamSource(it.getString("u"), it.optString("q", ""))
                },
            )
        }
    }.also { if (it.isNotEmpty()) byCountry[cc] = it }

    suspend fun genreChannels(id: String): List<ChannelRef> = byGenre[id] ?: withContext<List<ChannelRef>>(Dispatchers.IO) {
        val text = readAsset("g/$id.json") ?: return@withContext emptyList()
        JSONArray(text).mapObjects {
            ChannelRef(it.getString("cc"), it.getString("id"), it.getString("n"), it.optString("l", ""))
        }
    }.also { if (it.isNotEmpty()) byGenre[id] = it }

    /** Case-insensitive substring search over every channel name. */
    suspend fun search(query: String, limit: Int = 60): List<ChannelRef> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        val index = searchIndex ?: withContext<List<ChannelRef>>(Dispatchers.IO) {
            val text = readAsset("search.json") ?: return@withContext emptyList()
            val arr = JSONArray(text)
            (0 until arr.length()).map { i ->
                val e = arr.getJSONArray(i) // [name, countryCode, id]
                ChannelRef(e.getString(1), e.getString(2), e.getString(0), "")
            }
        }.also { if (it.isNotEmpty()) searchIndex = it }
        val hits = withContext(Dispatchers.Default) {
            index.asSequence().filter { it.name.lowercase().contains(q) }.take(limit).toList()
        }
        // The search index has no logos (it would make the file much bigger): look them up now.
        return withLogos(hits)
    }

    /**
     * Returns [refs] with name and logo taken from the current channel data (matched by country + id).
     * Refs that are not found, or whose data has no logo, keep what they had.
     */
    suspend fun withLogos(refs: List<ChannelRef>): List<ChannelRef> {
        if (refs.isEmpty()) return refs
        val byCc = HashMap<String, Map<String, Channel>>()
        for (cc in refs.map { it.cc }.distinct()) byCc[cc] = channels(cc).associateBy { it.id }
        return refs.map { ref ->
            val fresh = byCc[ref.cc]?.get(ref.id) ?: return@map ref
            ref.copy(name = fresh.name.ifBlank { ref.name }, logo = fresh.logo.ifBlank { ref.logo })
        }
    }

    /** Full channel (with stream URLs) for a reference coming from a genre/search/recent list. */
    suspend fun resolve(ref: ChannelRef): Channel? = channels(ref.cc).firstOrNull { it.id == ref.id }
}
