package com.opentv.app.data

data class StreamSource(val url: String, val quality: String)

/** Lightweight reference stored in favorites / recents / lists. */
data class ChannelRef(val cc: String, val id: String, val name: String, val logo: String)

data class Channel(
    val cc: String,
    val id: String,
    val name: String,
    val logo: String,
    val categories: List<String>,
    val streams: List<StreamSource>,
) {
    fun toRef() = ChannelRef(cc, id, name, logo)
}

data class Country(val code: String, val name: String, val count: Int)
data class Genre(val id: String, val name: String, val count: Int)
