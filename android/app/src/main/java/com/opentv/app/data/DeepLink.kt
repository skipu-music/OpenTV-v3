package com.opentv.app.data

import java.net.URLDecoder

/**
 * A link into the app, parsed from the routes of the web version
 * (`https://<user>.github.io/<repo>/#/w/IN/ZeeBangla.in`, `#/c/IN`, `#/g/news`, `#/fav`).
 *
 * Pure Kotlin (no Android types) so it can be unit-tested. Links come from outside the app, so every
 * piece is validated before it is used to build an asset file name.
 */
sealed interface DeepLink {
    data class Channel(val cc: String, val id: String) : DeepLink
    data class Country(val cc: String) : DeepLink
    data class Genre(val id: String) : DeepLink
    data object Favorites : DeepLink

    companion object {
        private val CODE = Regex("[A-Za-z0-9_-]{1,12}")
        private val GENRE = Regex("[A-Za-z0-9_-]{1,48}")
        private const val MAX_ID = 200

        /**
         * [encodedFragment] is the part after '#', still percent-encoded (e.g. "/w/IN/Zee%40SD").
         * Returns null for anything that is not a known route; the app then simply opens normally.
         */
        fun parse(encodedFragment: String?): DeepLink? {
            if (encodedFragment.isNullOrBlank()) return null
            val parts = encodedFragment.trim().trim('/').split('/').map { decode(it) ?: return null }
            return when (parts.firstOrNull()) {
                "w" -> {
                    val cc = parts.getOrNull(1) ?: return null
                    val id = parts.getOrNull(2) ?: return null
                    if (parts.size != 3 || !CODE.matches(cc) || id.isBlank() || id.length > MAX_ID) null
                    else Channel(cc, id)
                }
                "c" -> parts.getOrNull(1)?.takeIf { parts.size == 2 && CODE.matches(it) }?.let { Country(it) }
                "g" -> parts.getOrNull(1)?.takeIf { parts.size == 2 && GENRE.matches(it) }?.let { Genre(it) }
                "fav" -> if (parts.size == 1) Favorites else null
                else -> null
            }
        }

        /** Percent-decoding like JavaScript's decodeURIComponent ('+' stays a plus sign). */
        private fun decode(s: String): String? = try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
