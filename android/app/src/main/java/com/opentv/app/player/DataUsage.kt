package com.opentv.app.player

import java.util.Locale

/**
 * Text for the live data-usage readout on the player ("37.4 MB · 2.1 Mb/s").
 *
 * Pure Kotlin so it can be unit-tested. Sizes use the decimal units (1 MB = 1,000,000 bytes), the same
 * as Android's own data-usage screen, so the numbers can be compared with it. Digits are always Latin.
 */
object DataUsage {
    private const val KB = 1_000L
    private const val MB = 1_000_000L
    private const val GB = 1_000_000_000L

    /** 0 -> "0 KB", 512_000 -> "512 KB", 37_400_000 -> "37.4 MB", 2_340_000_000 -> "2.34 GB". */
    fun format(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        if (b < MB) return String.format(Locale.US, "%d KB", b / KB)
        val mb = b / MB.toDouble()
        if (mb < 999.95) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", b / GB.toDouble())
    }

    /** Speed in bits per second, the way video apps show it: "400 kb/s", "2.1 Mb/s". */
    fun formatRate(bytesPerSecond: Long): String {
        val bits = bytesPerSecond.coerceAtLeast(0L) * 8L
        return if (bits >= 1_000_000L) {
            String.format(Locale.US, "%.1f Mb/s", bits / 1_000_000.0)
        } else {
            String.format(Locale.US, "%d kb/s", bits / 1_000L)
        }
    }

    /** "37.4 MB" or, when [rateBytesPerSecond] is above zero and [withRate] is set, "37.4 MB · 2.1 Mb/s". */
    fun label(totalBytes: Long, rateBytesPerSecond: Long, withRate: Boolean): String =
        if (withRate && rateBytesPerSecond > 0L) {
            format(totalBytes) + " · " + formatRate(rateBytesPerSecond)
        } else {
            format(totalBytes)
        }
}

/**
 * Download speed from a running byte total. HLS fetches a segment every few seconds in a burst, so the
 * speed is the average over the last [windowMs] (not the last tick), which keeps the number steady.
 */
class RateMeter(private val windowMs: Long = 8_000L) {
    private val times = ArrayDeque<Long>()
    private val totals = ArrayDeque<Long>()

    /** Feed the running total at [nowMs]; returns bytes per second (0 until about a second of data exists). */
    fun update(totalBytes: Long, nowMs: Long): Long {
        if (totals.isNotEmpty() && totalBytes < totals.last()) reset() // the counter was reset
        times.addLast(nowMs)
        totals.addLast(totalBytes)
        while (times.size > 2 && nowMs - times.first() > windowMs) {
            times.removeFirst()
            totals.removeFirst()
        }
        val span = nowMs - times.first()
        if (span < MIN_SPAN_MS) return 0L
        return (totalBytes - totals.first()) * 1_000L / span
    }

    fun reset() {
        times.clear()
        totals.clear()
    }

    private companion object {
        const val MIN_SPAN_MS = 1_000L
    }
}
