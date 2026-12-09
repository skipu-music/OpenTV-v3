package com.opentv.app.data

import androidx.compose.runtime.mutableStateListOf

/** Observable favorites + recently watched, persisted through [Prefs]. */
class Library(private val prefs: Prefs) {
    val favorites = mutableStateListOf<ChannelRef>().apply { addAll(prefs.favorites) }
    val recents = mutableStateListOf<ChannelRef>().apply { addAll(prefs.recents) }

    fun isFavorite(id: String): Boolean = favorites.any { it.id == id }

    fun toggleFavorite(ref: ChannelRef) {
        val i = favorites.indexOfFirst { it.id == ref.id }
        if (i >= 0) favorites.removeAt(i) else favorites.add(0, ref)
        prefs.favorites = favorites.toList()
    }

    fun addRecent(ref: ChannelRef) {
        recents.removeAll { it.id == ref.id }
        recents.add(0, ref)
        while (recents.size > MAX_RECENTS) recents.removeAt(recents.lastIndex)
        prefs.recents = recents.toList()
    }

    private companion object {
        const val MAX_RECENTS = 12
    }
}
