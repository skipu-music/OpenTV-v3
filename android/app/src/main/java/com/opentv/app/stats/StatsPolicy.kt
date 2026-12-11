package com.opentv.app.stats

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The small pure rules behind the install statistics (unit-tested; no Android types). */
object StatsPolicy {
    /** An installation reports at most about once a day. */
    const val REPORT_EVERY_MS = 20L * 60 * 60 * 1000

    fun isDue(lastReportMs: Long, nowMs: Long): Boolean =
        lastReportMs <= 0L || nowMs < lastReportMs /* clock was set back */ || nowMs - lastReportMs >= REPORT_EVERY_MS

    /** "Samsung SM-A546E", "Xiaomi 12" (not "Xiaomi Xiaomi 12"), "Google Pixel 8". */
    fun deviceName(manufacturer: String?, model: String?): String {
        val maker = manufacturer.orEmpty().trim().replaceFirstChar { it.uppercase() }
        val name = model.orEmpty().trim()
        return when {
            name.isEmpty() -> maker.ifEmpty { "Unknown" }
            maker.isEmpty() || name.startsWith(maker, ignoreCase = true) -> name
            else -> "$maker $name"
        }
    }

    private val TIME_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.US)

    /** "11 Dec 2026, 17:58" for an ISO-8601 instant, in [zone]; "-" when missing or unreadable. */
    fun formatTime(iso: String?, zone: ZoneId): String {
        if (iso.isNullOrBlank()) return "-"
        return try {
            TIME_FORMAT.withZone(zone).format(Instant.parse(iso))
        } catch (e: Exception) {
            "-"
        }
    }
}

/** Opens the admin screen after [needed] quick taps in a row (each within [windowMs] of the one before). */
class SecretTaps(private val needed: Int = 7, private val windowMs: Long = 2_000L) {
    private var count = 0
    private var last = 0L

    /** Register a tap at [nowMs]; true on the tap that completes the sequence. */
    fun tap(nowMs: Long): Boolean {
        if (count > 0 && nowMs - last > windowMs) count = 0
        last = nowMs
        count++
        if (count < needed) return false
        count = 0
        return true
    }
}
