package com.opentv.app.update

/**
 * When the app asks GitHub for update.json. Pure (no Android types) so it can be unit-tested.
 *
 * The file is tiny (a few hundred bytes), so asking often costs nothing; what matters is that a
 * check which failed (no internet) never counts as "done": the next attempt comes soon, and the
 * moment the internet is back the app asks at once.
 */
object CheckSchedule {
    /** Two launches / returns to the app this close together share one check. */
    const val NORMAL_GAP_MS = 60_000L

    /** After a failed attempt (no internet, timeout) the next one may come this soon. */
    const val RETRY_GAP_MS = 15_000L

    /** The internet just came back (or the network changed): ask again unless we asked a moment ago. */
    const val FORCE_GAP_MS = 2_000L

    /** While the app is open and everything works, it asks again this often. */
    const val PERIODIC_MS = 5 * 60_000L

    /** Is a new attempt allowed now? [lastAttemptMs] = 0 means "never asked". */
    fun due(nowMs: Long, lastAttemptMs: Long, lastFailed: Boolean, force: Boolean): Boolean {
        if (lastAttemptMs <= 0L) return true
        val gap = when {
            force -> FORCE_GAP_MS
            lastFailed -> RETRY_GAP_MS
            else -> NORMAL_GAP_MS
        }
        return nowMs - lastAttemptMs >= gap
    }

    /** How long to wait before the next automatic attempt: 5 minutes normally, 15 s, 30 s, 60 s ... (at most 5 minutes) after failures. */
    fun nextDelayMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return PERIODIC_MS
        val steps = (consecutiveFailures - 1).coerceAtMost(10)
        return (RETRY_GAP_MS shl steps).coerceAtMost(PERIODIC_MS)
    }
}
