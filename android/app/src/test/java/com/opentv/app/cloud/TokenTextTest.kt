package com.opentv.app.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenTextTest {
    private val token = "cfut_" + "Ab3_-".repeat(8) + "0f9a1c2d"

    @Test fun `a token is found in what was copied`() {
        assertEquals(token, TokenText.fromClipboard(token))
        assertEquals(token, TokenText.fromClipboard("  $token\n"))
        assertEquals(token, TokenText.fromClipboard("curl -H \"Authorization: Bearer $token\""))
    }

    @Test fun `other copied things are left alone`() {
        assertNull(TokenText.fromClipboard(null))
        assertNull(TokenText.fromClipboard("hello"))
        assertNull(TokenText.fromClipboard("a".repeat(40)))
        assertNull(TokenText.fromClipboard("cfk_" + "a".repeat(48)))
        assertTrue(TokenText.isGlobalKey("cfk_" + "a".repeat(48)))
    }

    @Test fun `a typed token may be of the older form`() {
        assertEquals("a".repeat(40), TokenText.fromInput(" " + "a".repeat(40) + " "))
        assertNull(TokenText.fromInput("too short"))
        assertNull(TokenText.fromInput("a".repeat(20) + " " + "a".repeat(20)))
    }
}
