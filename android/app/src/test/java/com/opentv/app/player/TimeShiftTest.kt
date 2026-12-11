package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeShiftTest {
    @Test fun neverOffersMoreThanTwoMinutes() {
        assertEquals(120_000L, TimeShift.availableBackMs(600_000L))
        assertEquals(120_000L, TimeShift.availableBackMs(128_000L))
    }

    @Test fun shortServerWindowLimitsTheRewind() {
        // 30 s of history minus the 8 s safety margin
        assertEquals(22_000L, TimeShift.availableBackMs(30_000L))
        assertEquals(0L, TimeShift.availableBackMs(5_000L))
        assertEquals(0L, TimeShift.availableBackMs(0L))
    }

    @Test fun behindIsDistanceToLiveAndNeverNegative() {
        assertEquals(15_000L, TimeShift.behindMs(100_000L, 85_000L))
        assertEquals(0L, TimeShift.behindMs(100_000L, 101_000L))
    }

    @Test fun nearLiveCountsAsLive() {
        assertTrue(TimeShift.isLive(0L))
        assertTrue(TimeShift.isLive(2_999L))
        assertFalse(TimeShift.isLive(3_000L))
    }

    @Test fun seekPositionIsClampedToWhatIsAvailable() {
        assertEquals(40_000L, TimeShift.seekPositionMs(100_000L, 60_000L))
        // asked for 5 minutes with a 60 s window: stop at (60 s - 8 s safety) behind live
        assertEquals(8_000L, TimeShift.seekPositionMs(60_000L, 300_000L))
        assertEquals(100_000L, TimeShift.seekPositionMs(100_000L, 0L))
        assertEquals(100_000L, TimeShift.seekPositionMs(100_000L, -5L))
    }

    @Test fun fractionsRoundTrip() {
        assertEquals(1f, TimeShift.fractionOf(0L, 120_000L), 0.0001f)
        assertEquals(0f, TimeShift.fractionOf(120_000L, 120_000L), 0.0001f)
        assertEquals(0.5f, TimeShift.fractionOf(60_000L, 120_000L), 0.0001f)
        assertEquals(1f, TimeShift.fractionOf(10_000L, 0L), 0.0001f)
        assertEquals(60_000L, TimeShift.backFromFraction(0.5f, 120_000L))
        assertEquals(0L, TimeShift.backFromFraction(1f, 120_000L))
        assertEquals(120_000L, TimeShift.backFromFraction(0f, 120_000L))
        assertEquals(120_000L, TimeShift.backFromFraction(-3f, 120_000L))
    }

    @Test fun formatsMinutesAndSeconds() {
        assertEquals("-0:00", TimeShift.format(0L))
        assertEquals("-0:07", TimeShift.format(7_400L))
        assertEquals("-1:05", TimeShift.format(65_000L))
        assertEquals("-2:00", TimeShift.format(120_000L))
    }

    @Test fun cushionIsAsMuchAsTheStreamAllows() {
        assertEquals(60_000L, TimeShift.cushionBackMs(60_000L, 300_000L))
        // a 50 s window offers 42 s after the safety margin
        assertEquals(42_000L, TimeShift.cushionBackMs(60_000L, 50_000L))
        // too little history to be worth moving, or the cushion is switched off
        assertEquals(0L, TimeShift.cushionBackMs(60_000L, 15_000L))
        assertEquals(0L, TimeShift.cushionBackMs(0L, 300_000L))
        // never more than the two-minute maximum
        assertEquals(120_000L, TimeShift.cushionBackMs(600_000L, 900_000L))
    }
}
