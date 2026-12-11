package com.opentv.app.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class StatsPolicyTest {
    private val hour = 3_600_000L

    @Test fun reportsOnFirstRunAndRoughlyOnceADay() {
        assertTrue(StatsPolicy.isDue(0L, 1_000L))
        assertFalse(StatsPolicy.isDue(1_000_000L, 1_000_000L + 3 * hour))
        assertFalse(StatsPolicy.isDue(1_000_000L, 1_000_000L + 19 * hour))
        assertTrue(StatsPolicy.isDue(1_000_000L, 1_000_000L + 20 * hour))
    }

    @Test fun reportsAgainIfTheClockWasSetBack() {
        assertTrue(StatsPolicy.isDue(5_000_000L, 1_000_000L))
    }

    @Test fun deviceNameJoinsMakerAndModelWithoutRepeating() {
        assertEquals("Samsung SM-A546E", StatsPolicy.deviceName("samsung", "SM-A546E"))
        assertEquals("Xiaomi 12", StatsPolicy.deviceName("Xiaomi", "Xiaomi 12"))
        assertEquals("Google Pixel 8", StatsPolicy.deviceName("Google", "Pixel 8"))
        assertEquals("Pixel 8", StatsPolicy.deviceName("", "Pixel 8"))
        assertEquals("OPPO", StatsPolicy.deviceName("OPPO", null))
        assertEquals("Unknown", StatsPolicy.deviceName(null, null))
        assertEquals("Unknown", StatsPolicy.deviceName("  ", " "))
    }

    @Test fun formatsTimesInTheGivenZone() {
        val dhaka = ZoneId.of("Asia/Dhaka")
        assertEquals("11 Dec 2026, 17:58", StatsPolicy.formatTime("2026-12-11T11:58:00Z", dhaka))
        assertEquals("11 Dec 2026, 17:58", StatsPolicy.formatTime("2026-12-11T11:58:00.123Z", dhaka))
        assertEquals("11 Dec 2026, 11:58", StatsPolicy.formatTime("2026-12-11T11:58:00Z", ZoneId.of("UTC")))
    }

    @Test fun badOrMissingTimesShowADash() {
        assertEquals("-", StatsPolicy.formatTime(null, ZoneId.of("UTC")))
        assertEquals("-", StatsPolicy.formatTime("", ZoneId.of("UTC")))
        assertEquals("-", StatsPolicy.formatTime("yesterday", ZoneId.of("UTC")))
    }

    @Test fun sevenQuickTapsOpenTheAdminScreen() {
        val taps = SecretTaps()
        for (i in 0 until 6) assertFalse(taps.tap(i * 300L))
        assertTrue(taps.tap(6 * 300L))
        // and it starts counting from zero again
        assertFalse(taps.tap(3_000L))
    }

    @Test fun aPauseRestartsTheCount() {
        val taps = SecretTaps()
        for (i in 0 until 5) assertFalse(taps.tap(i * 200L))
        assertFalse(taps.tap(10_000L))   // too late: counts as tap 1
        for (i in 1 until 6) assertFalse(taps.tap(10_000L + i * 200L))
        assertTrue(taps.tap(10_000L + 6 * 200L))
    }
}
