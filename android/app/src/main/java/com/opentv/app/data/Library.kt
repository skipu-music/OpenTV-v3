package com.opentv.app.data

import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Observable favorites + recently watched, persisted through [Prefs]. */
class Library(
    private val prefs: Prefs,
    private val repo: ChannelRepository,
    private val scope: CoroutineScope,
) {
    val favorites = mutableStateListOf<ChannelRef>().apply { addAll(prefs.favorites) }
    val recents = mutableStateListOf<ChannelRef>().apply { addAll(prefs.recents) }

    fun isFavorite(id: String): Boolean = favorites.any { it.id == id }

    fun toggleFavorite(ref: ChannelRef) {
        val i = favorites.indexOfFirst { it.id == ref.id }
        if (i >= 0) {
            favorites.removeAt(i)
        } else {
            favorites.add(0, ref)
            // A ref that came from a search/genre list may carry no logo: fill it in from the data.
            if (ref.logo.isBlank()) scope.launch { refresh() }
        }
        prefs.favorites = favorites.toList()
    }

    fun addRecent(ref: ChannelRef) {
        recents.removeAll { it.id == ref.id }
        recents.add(0, ref)
        while (recents.size > MAX_RECENTS) recents.removeAt(recents.lastIndex)
        prefs.recents = recents.toList()
    }

    /**
     * Re-reads every saved channel from the bundled data, so a favorite saved with a blank (or since
     * changed) logo shows the current one. Call once the channel data is available.
     */
    suspend fun refresh() {
        val saved = favorites.toList() + recents.toList()
        if (saved.isEmpty()) return
        val fresh = repo.withLogos(saved.distinctBy { key(it) }).associateBy { key(it) }
        if (update(favorites, fresh)) prefs.favorites = favorites.toList()
        if (update(recents, fresh)) prefs.recents = recents.toList()
    }

    /** Applies [fresh] to [list] in place (the user may have changed it while we were reading data). */
    private fun update(list: SnapshotStateList<ChannelRef>, fresh: Map<String, ChannelRef>): Boolean {
        var changed = false
        for (i in list.indices) {
            val f = fresh[key(list[i])] ?: continue
            if (f != list[i]) {
                list[i] = f
                changed = true
            }
        }
        return changed
    }

    private fun key(ref: ChannelRef) = ref.cc + "/" + ref.id

    private companion object {
        const val MAX_RECENTS = 12
    }
}
