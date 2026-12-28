package com.opentv.app.data

/** One channel the app offers: its reference plus its genres (ids such as "news", "sports"). */
data class CatalogEntry(val ref: ChannelRef, val categories: List<String>)

/** Which part of the offer the Browse grid shows. */
sealed interface BrowseSource {
    /** Everything: the four countries plus the sports channels of the other countries. */
    data object All : BrowseSource

    /** One of the four countries. */
    data class ByCountry(val countryCode: String) : BrowseSource

    /** Only the sports channels of all the other countries. */
    data object OtherSports : BrowseSource

    /** The text this choice is remembered by. */
    val code: String
        get() = when (this) {
            All -> "all"
            OtherSports -> "sports"
            is ByCountry -> "cc:$countryCode"
        }

    companion object {
        /** The choice remembered as [code]; [All] when nothing (or something no longer offered) was remembered. */
        fun of(code: String?): BrowseSource = when {
            code == "sports" -> OtherSports
            code != null && code.startsWith("cc:") && code.substring(3) in ChannelPolicy.COUNTRIES -> ByCountry(code.substring(3))
            else -> All
        }
    }
}

/** The order of the channels on the Countries page. */
enum class ChannelOrder(val id: String, val label: String) {
    A_TO_Z("az", "Name: A to Z"),
    Z_TO_A("za", "Name: Z to A"),
    FAVORITES_FIRST("fav", "Favorites first");

    companion object {
        fun of(id: String?): ChannelOrder = values().firstOrNull { it.id == id } ?: A_TO_Z
    }
}

/** What the app offers at all (viewers here watch Bangladesh, India, USA and Pakistan; from the rest of the world only sports). */
object ChannelPolicy {
    val COUNTRIES: List<String> = listOf("BD", "IN", "US", "PK")
    const val SPORTS = "sports"

    fun isOffered(countryCode: String, categories: Collection<String>): Boolean =
        countryCode in COUNTRIES || SPORTS in categories
}

/**
 * The list of channels whose streams did not play in the last check, made every few hours by a GitHub job (scripts/check-streams.mjs) and
 * downloaded by the app each time it opens. The check runs far from the viewer and can be wrong, so the channels on it
 * stay in every list and only carry a mark; once a later run no longer lists a channel, the mark goes. Text format (one id per line, so the app needs no JSON for it):
 *
 *     OPENTV-STREAM-STATUS 1
 *     generated=2026-12-19T03:00:00Z
 *     checked=2500
 *     dead=120
 *     ---
 *     SomeChannel.us
 *     Other.in
 */
object StreamStatus {
    const val MAGIC = "OPENTV-STREAM-STATUS 1"

    /** The channel ids listed as dead, or null when [text] is not in this format (then nothing is marked). */
    fun parseDead(text: String): Set<String>? {
        val lines = text.lineSequence().map { it.trim() }.iterator()
        if (!lines.hasNext() || lines.next() != MAGIC) return null
        var sawSeparator = false
        val dead = LinkedHashSet<String>()
        while (lines.hasNext()) {
            val line = lines.next()
            if (!sawSeparator) {
                if (line == "---") sawSeparator = true
            } else if (line.isNotEmpty()) {
                dead.add(line)
            }
        }
        return if (sawSeparator) dead else null
    }

    /**
     * A list that names nearly everything is a failed check, not the truth: it is ignored.
     * [offered] is how many channels the app has.
     */
    fun isPlausible(dead: Set<String>, offered: Int): Boolean = offered <= 0 || dead.size.toLong() * 10 <= offered.toLong() * 9

    /** The ids to mark "may be off": the listed ones, or none when the list cannot be true. */
    fun marks(dead: Set<String>, offered: Int): Set<String> = if (isPlausible(dead, offered)) dead else emptySet()
}

/** The rules that turn the offer into the lists on screen (pure, unit-tested). */
object CatalogFilter {
    /** [refs] (favorites, recent ...) without what is not offered any more: only ids in [visibleIds] stay. */
    fun keep(refs: List<ChannelRef>, visibleIds: Set<String>): List<ChannelRef> = refs.filter { it.id in visibleIds }

    /** The part of the offer that belongs to [source]. */
    fun inSource(entries: List<CatalogEntry>, source: BrowseSource): List<CatalogEntry> = when (source) {
        BrowseSource.All -> entries
        is BrowseSource.ByCountry -> entries.filter { it.ref.cc == source.countryCode }
        BrowseSource.OtherSports -> entries.filter { it.ref.cc !in ChannelPolicy.COUNTRIES }
    }

    /** [byName] (sorted A to Z) in the order the viewer chose; [favoriteIds] are the starred channels. */
    fun ordered(byName: List<ChannelRef>, order: ChannelOrder, favoriteIds: Set<String>): List<ChannelRef> = when (order) {
        ChannelOrder.A_TO_Z -> byName
        ChannelOrder.Z_TO_A -> byName.asReversed()
        ChannelOrder.FAVORITES_FIRST -> byName.sortedBy { if (it.id in favoriteIds) 0 else 1 } // the sort keeps A to Z inside each part
    }

    /** The Browse grid: [source] and [genre] (null = any) and the [query] typed in the box, sorted by name. */
    fun select(entries: List<CatalogEntry>, source: BrowseSource, genre: String?, query: String): List<ChannelRef> {
        val q = query.trim()
        return inSource(entries, source).asSequence()
            .filter { genre == null || genre in it.categories }
            .filter { q.isEmpty() || it.ref.name.contains(q, ignoreCase = true) }
            .map { it.ref }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    /** Name search for the home screen's box. */
    fun search(entries: List<CatalogEntry>, query: String, limit: Int = 80): List<ChannelRef> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        return entries.asSequence().map { it.ref }.filter { it.name.contains(q, ignoreCase = true) }.take(limit).toList()
    }

    /** The four countries with how many channels each has (in the order of [ChannelPolicy.COUNTRIES]); [names] maps code -> name. */
    fun countries(entries: List<CatalogEntry>, names: Map<String, String>): List<Country> =
        ChannelPolicy.COUNTRIES.map { code ->
            Country(code, names[code] ?: code, entries.count { it.ref.cc == code })
        }.filter { it.count > 0 }

    fun otherSportsCount(entries: List<CatalogEntry>): Int = entries.count { it.ref.cc !in ChannelPolicy.COUNTRIES }

    /** The genres that have at least one channel in the offer, biggest first ([names] maps id -> name). */
    fun genres(entries: List<CatalogEntry>, names: Map<String, String>): List<Genre> {
        val counts = HashMap<String, Int>()
        for (e in entries) for (g in e.categories.distinct()) counts[g] = (counts[g] ?: 0) + 1
        return counts.map { (id, n) -> Genre(id, names[id] ?: id, n) }
            .sortedWith(compareByDescending<Genre> { it.count }.thenBy { it.name.lowercase() })
    }
}
