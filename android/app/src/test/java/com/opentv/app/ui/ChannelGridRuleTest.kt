package com.opentv.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelGridRuleTest {
    @Test
    fun aPhoneHeldUprightAlwaysShowsThree() {
        for (width in listOf(260f, 300f, 340f, 392f, 440f, 599f)) assertEquals(3, ChannelGridRule.columns(width))
    }

    @Test
    fun aWideScreenShowsMoreButNeverFewerThanThree() {
        assertEquals(4, ChannelGridRule.columns(600f))
        assertEquals(6, ChannelGridRule.columns(800f))
    }
}
