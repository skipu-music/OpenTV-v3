package com.opentv.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelCatalogTest {
    private fun e(cc: String, id: String, name: String, vararg cats: String) =
        CatalogEntry(ChannelRef(cc, id, name, ""), cats.toList())

    private val entries = listOf(
        e("BD", "Somoy.bd", "Somoy TV", "news"),
        e("BD", "TSports.bd", "T Sports", "sports"),
        e("IN", "AajTak.in", "Aaj Tak", "news"),
        e("IN", "Star.in", "Star Sports 1", "sports", "entertainment"),
        e("US", "CNN.us", "CNN", "news"),
        e("PK", "Geo.pk", "Geo News", "news"),
        e("GB", "Sky.uk", "Sky Sports Main Event", "sports"),
        e("AU", "Fox.au", "Fox Cricket", "sports"),
    )

    @Test fun onlyTheFourCountriesAndSportsAreOffered() {
        assertTrue(ChannelPolicy.isOffered("BD", emptyList()))
        assertTrue(ChannelPolicy.isOffered("PK", listOf("news")))
        assertTrue(ChannelPolicy.isOffered("GB", listOf("news", "sports")))
        assertFalse(ChannelPolicy.isOffered("GB", listOf("news")))
        assertFalse(ChannelPolicy.isOffered("FR", emptyList()))
    }

    @Test fun deadChannelsAreHiddenAndComeBackWhenTheyAreNotListedAnyMore() {
        val hidden = CatalogFilter.visible(entries, setOf("CNN.us", "Fox.au"))
        assertEquals(entries.size - 2, hidden.size)
        assertTrue(hidden.none { it.ref.id == "CNN.us" || it.ref.id == "Fox.au" })
        // a later list without them: back
        assertEquals(entries, CatalogFilter.visible(entries, emptySet()))
    }

    @Test fun anUnknownIdOnTheDeadListChangesNothing() {
        assertEquals(entries, CatalogFilter.visible(entries, setOf("Nobody.xx")))
    }

    @Test fun keepOnlyKeepsWhatIsStillVisible() {
        val refs = listOf(ChannelRef("US", "CNN.us", "CNN", ""), ChannelRef("FR", "TF1.fr", "TF1", ""))
        assertEquals(listOf("CNN.us"), CatalogFilter.keep(refs, setOf("CNN.us", "Geo.pk")).map { it.id })
    }

    @Test fun allShowsEverythingSortedByName() {
        val names = CatalogFilter.select(entries, BrowseSource.All, null, "").map { it.name }
        assertEquals(entries.size, names.size)
        assertEquals(names.sortedBy { it.lowercase() }, names)
    }

    @Test fun aCountryShowsOnlyItsOwnChannels() {
        assertEquals(listOf("Somoy TV", "T Sports"), CatalogFilter.select(entries, BrowseSource.ByCountry("BD"), null, "").map { it.name })
    }

    @Test fun otherSportsAreTheSportsOfTheCountriesThatAreNotOffered() {
        assertEquals(
            listOf("Fox Cricket", "Sky Sports Main Event"),
            CatalogFilter.select(entries, BrowseSource.OtherSports, null, "").map { it.name },
        )
    }

    @Test fun aGenreNarrowsAnySource() {
        assertEquals(listOf("Star Sports 1"), CatalogFilter.select(entries, BrowseSource.ByCountry("IN"), "sports", "").map { it.name })
        assertEquals(
            listOf("Fox Cricket", "Sky Sports Main Event", "Star Sports 1", "T Sports"),
            CatalogFilter.select(entries, BrowseSource.All, "sports", "").map { it.name },
        )
    }

    @Test fun theBoxFiltersByNameIgnoringCase() {
        assertEquals(listOf("Geo News"), CatalogFilter.select(entries, BrowseSource.All, null, "  geo ").map { it.name })
        assertTrue(CatalogFilter.select(entries, BrowseSource.All, null, "zzz").isEmpty())
    }

    @Test fun searchNeedsTwoLettersAndIsLimited() {
        assertTrue(CatalogFilter.search(entries, "s").isEmpty())
        assertEquals(3, CatalogFilter.search(entries, "sport").size)
        assertEquals(1, CatalogFilter.search(entries, "sport", limit = 1).size)
    }

    @Test fun countriesAreTheFourInFixedOrderWithTheirCounts() {
        val list = CatalogFilter.countries(entries, mapOf("BD" to "Bangladesh", "IN" to "India", "US" to "United States", "PK" to "Pakistan"))
        assertEquals(listOf("BD", "IN", "US", "PK"), list.map { it.code })
        assertEquals(listOf(2, 2, 1, 1), list.map { it.count })
        assertEquals("Bangladesh", list[0].name)
    }

    @Test fun aCountryWithNoWorkingChannelDisappears() {
        val visible = CatalogFilter.visible(entries, setOf("Geo.pk"))
        assertEquals(listOf("BD", "IN", "US"), CatalogFilter.countries(visible, emptyMap()).map { it.code })
    }

    @Test fun genresAreCountedOverTheWholeOfferBiggestFirst() {
        val g = CatalogFilter.genres(entries, mapOf("sports" to "Sports", "news" to "News"))
        assertEquals(setOf("sports", "news"), g.take(2).map { it.id }.toSet()) // both have 4; a tie is sorted by name
        assertEquals("news", g[0].id)
        assertEquals(4, g.first { it.id == "sports" }.count)
        assertEquals(1, g.last().count)
        assertEquals("News", g.first { it.id == "news" }.name)
        assertEquals(4, g.first { it.id == "news" }.count)
        assertEquals("entertainment", g.first { it.id == "entertainment" }.name) // no name known: the id shows
    }

    @Test fun otherSportsCount() {
        assertEquals(2, CatalogFilter.otherSportsCount(entries))
    }

    // ---- the dead list file ----

    private val file = """
        OPENTV-STREAM-STATUS 1
        generated=2026-12-19T03:00:00Z
        checked=2500
        dead=2
        ---
        CNN.us
        Fox.au
    """.trimIndent()

    @Test fun theDeadListIsRead() {
        assertEquals(setOf("CNN.us", "Fox.au"), StreamStatus.parseDead(file))
    }

    @Test fun windowsLineEndingsAndBlankLinesAreFine() {
        val text = file.replace("\n", "\r\n") + "\r\n\r\n"
        assertEquals(setOf("CNN.us", "Fox.au"), StreamStatus.parseDead(text))
    }

    @Test fun anEmptyDeadListIsValid() {
        assertEquals(emptySet<String>(), StreamStatus.parseDead("OPENTV-STREAM-STATUS 1\ngenerated=x\n---\n"))
    }

    @Test fun otherTextIsNotADeadList() {
        assertNull(StreamStatus.parseDead(""))
        assertNull(StreamStatus.parseDead("<html>404</html>"))
        assertNull(StreamStatus.parseDead("OPENTV-STREAM-STATUS 2\n---\nA.us"))
        assertNull(StreamStatus.parseDead("OPENTV-STREAM-STATUS 1\ngenerated=x\nA.us")) // no separator: cut off
    }

    @Test fun aListThatHidesAlmostEverythingIsNotTrusted() {
        val many = (1..95).map { "id$it" }.toSet()
        assertFalse(StreamStatus.isPlausible(many, 100))
        assertTrue(StreamStatus.isPlausible((1..90).map { "id$it" }.toSet(), 100))
        assertTrue(StreamStatus.isPlausible(emptySet(), 100))
        assertTrue(StreamStatus.isPlausible(many, 0)) // no data loaded: nothing to protect
    }

    @Test fun theOrderTheViewerChoosesIsApplied() {
        val byName = CatalogFilter.select(entries, BrowseSource.All, null, "")
        val names = byName.map { it.name }
        assertEquals(names, CatalogFilter.ordered(byName, ChannelOrder.A_TO_Z, emptySet()).map { it.name })
        assertEquals(names.reversed(), CatalogFilter.ordered(byName, ChannelOrder.Z_TO_A, emptySet()).map { it.name })
        val star = byName.last()
        val favoritesFirst = CatalogFilter.ordered(byName, ChannelOrder.FAVORITES_FIRST, setOf(star.id)).map { it.name }
        assertEquals(star.name, favoritesFirst.first())
        assertEquals(names.dropLast(1), favoritesFirst.drop(1))
    }

    @Test fun theChoicesOfTheCountriesPageAreRememberedAsText() {
        for (source in listOf(BrowseSource.All, BrowseSource.OtherSports, BrowseSource.ByCountry("BD"), BrowseSource.ByCountry("PK"))) {
            assertEquals(source, BrowseSource.of(source.code))
        }
        assertEquals(BrowseSource.All, BrowseSource.of(null))
        assertEquals(BrowseSource.All, BrowseSource.of("cc:FR"))
        assertEquals(BrowseSource.All, BrowseSource.of("something else"))
        for (order in ChannelOrder.values()) assertEquals(order, ChannelOrder.of(order.id))
        assertEquals(ChannelOrder.A_TO_Z, ChannelOrder.of(null))
    }
}
