package com.opentv.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkTest {
    @Test fun channelRoute() {
        assertEquals(DeepLink.Channel("IN", "ZeeBangla.in"), DeepLink.parse("/w/IN/ZeeBangla.in"))
    }

    @Test fun channelIdIsPercentDecoded() {
        assertEquals(DeepLink.Channel("IN", "Zee@SD"), DeepLink.parse("/w/IN/Zee%40SD"))
        assertEquals(DeepLink.Channel("UK", "A+B"), DeepLink.parse("/w/UK/A+B"))
    }

    @Test fun countryGenreAndFavorites() {
        assertEquals(DeepLink.Country("BD"), DeepLink.parse("/c/BD"))
        assertEquals(DeepLink.Genre("news"), DeepLink.parse("/g/news"))
        assertEquals(DeepLink.Favorites, DeepLink.parse("/fav"))
    }

    @Test fun leadingAndTrailingSlashesAreIgnored() {
        assertEquals(DeepLink.Country("BD"), DeepLink.parse("c/BD/"))
        assertEquals(DeepLink.Favorites, DeepLink.parse("/fav/"))
    }

    @Test fun emptyOrUnknownRoutesGiveNull() {
        assertNull(DeepLink.parse(null))
        assertNull(DeepLink.parse(""))
        assertNull(DeepLink.parse("/"))
        assertNull(DeepLink.parse("/x/1"))
        assertNull(DeepLink.parse("/w/IN"))
        assertNull(DeepLink.parse("/c"))
    }

    @Test fun malformedOrHostileLinksAreRejected() {
        assertNull(DeepLink.parse("/c/../../secret"))
        assertNull(DeepLink.parse("/c/%2E%2E"))
        assertNull(DeepLink.parse("/g/a%2Fb"))
        assertNull(DeepLink.parse("/w/IN/%E0%A4%A")) // truncated escape
        assertNull(DeepLink.parse("/w/IN/${"x".repeat(500)}"))
        assertNull(DeepLink.parse("/w/IN/a/b"))
    }
}
