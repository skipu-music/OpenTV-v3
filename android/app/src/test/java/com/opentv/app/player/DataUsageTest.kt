package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Test

class DataUsageTest {
    @Test fun formatsSizes() {
        assertEquals("0 KB", DataUsage.format(0L))
        assertEquals("0 KB", DataUsage.format(-5L))
        assertEquals("512 KB", DataUsage.format(512_000L))
        assertEquals("999 KB", DataUsage.format(999_999L))
        assertEquals("1.0 MB", DataUsage.format(1_000_000L))
        assertEquals("37.4 MB", DataUsage.format(37_400_000L))
        assertEquals("999.9 MB", DataUsage.format(999_900_000L))
        assertEquals("1.00 GB", DataUsage.format(999_960_000L))
        assertEquals("2.34 GB", DataUsage.format(2_340_000_000L))
    }

    @Test fun formatsSpeedInBits() {
        assertEquals("0 kb/s", DataUsage.formatRate(0L))
        assertEquals("400 kb/s", DataUsage.formatRate(50_000L))
        assertEquals("1.0 Mb/s", DataUsage.formatRate(125_000L))
        assertEquals("2.1 Mb/s", DataUsage.formatRate(262_500L))
    }

    @Test fun labelAddsSpeedOnlyWhenAskedAndKnown() {
        assertEquals("37.4 MB", DataUsage.label(37_400_000L, 262_500L, withRate = false))
        assertEquals("37.4 MB · 2.1 Mb/s", DataUsage.label(37_400_000L, 262_500L, withRate = true))
        assertEquals("37.4 MB", DataUsage.label(37_400_000L, 0L, withRate = true))
    }

    @Test fun rateMeterAveragesOverItsWindow() {
        val m = RateMeter(windowMs = 8_000L)
        assertEquals(0L, m.update(0L, 0L))            // first sample: nothing to compare with
        assertEquals(0L, m.update(0L, 500L))          // under a second of history
        assertEquals(100_000L, m.update(100_000L, 1_000L))
        assertEquals(50_000L, m.update(100_000L, 2_000L)) // 100 kB over 2 s
    }

    @Test fun rateMeterDropsToZeroWhenTheDownloadStops() {
        val m = RateMeter(windowMs = 8_000L)
        m.update(0L, 0L)
        m.update(100_000L, 1_000L)
        assertEquals(0L, m.update(100_000L, 9_000L)) // the 1 s sample is the oldest left; no new bytes since
    }

    @Test fun rateMeterRestartsWhenTheCounterIsReset() {
        val m = RateMeter()
        m.update(0L, 0L)
        m.update(500_000L, 1_000L)
        assertEquals(0L, m.update(0L, 2_000L)) // total went backwards: start over
        assertEquals(10_000L, m.update(10_000L, 3_000L))
    }
}
