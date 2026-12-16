package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityPickerTest {
    private fun o(track: Int, height: Int, bitrate: Int = 1000, group: Int = 0) = QualityPicker.Option(group, track, height, bitrate)

    private val ladder = listOf(o(0, 360), o(1, 480), o(2, 720), o(3, 1080))

    @Test
    fun exactHeightIsChosen() {
        assertEquals(2, QualityPicker.pick(ladder, 720)!!.track)
        assertEquals(0, QualityPicker.pick(ladder, 360)!!.track)
        assertEquals(3, QualityPicker.pick(ladder, 1080)!!.track)
    }

    @Test
    fun targetBetweenSizesTakesTheNextSmaller() {
        assertEquals(1, QualityPicker.pick(ladder, 600)!!.track)
        assertEquals(3, QualityPicker.pick(ladder, 4000)!!.track)
    }

    @Test
    fun targetSmallerThanEverythingTakesTheSmallest() {
        assertEquals(0, QualityPicker.pick(ladder, 144)!!.track)
    }

    @Test
    fun sameHeightTakesTheBestBitrate() {
        val two = listOf(o(0, 720, 1_500_000), o(1, 720, 2_800_000), o(2, 480, 900_000))
        assertEquals(1, QualityPicker.pick(two, 720)!!.track)
        // and when everything is too tall: the smallest, again with the best bitrate
        val tall = listOf(o(0, 720, 1_500_000), o(1, 720, 2_800_000))
        assertEquals(1, QualityPicker.pick(tall, 360)!!.track)
    }

    @Test
    fun unknownHeightsAreIgnored() {
        assertNull(QualityPicker.pick(listOf(o(0, 0), o(1, -1)), 720))
        assertEquals(1, QualityPicker.pick(listOf(o(0, 0), o(1, 480)), 720)!!.track)
        assertNull(QualityPicker.pick(emptyList(), 720))
    }

    @Test
    fun keepsTheGroupOfTheChosenTrack() {
        val a = listOf(o(0, 360, group = 0), o(0, 720, group = 1))
        assertEquals(1, QualityPicker.pick(a, 720)!!.group)
    }
}
