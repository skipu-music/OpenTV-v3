package com.opentv.app.player

/**
 * "Rewind live TV": seeking back from the live edge, up to [MAX_BACK_MS].
 *
 * Pure maths (no Android / Media3 types) so it can be unit-tested. All positions are in milliseconds
 * inside the player's live window, where 0 is the oldest moment the stream still offers and
 * [livePositionMs] is the moment that counts as "live" (the window's default position).
 *
 * The stream decides how much history exists: an HLS channel only lets us go back as far as the segments
 * its server still lists. [availableBackMs] therefore returns the smaller of two minutes and what the
 * stream really has (minus a small safety margin), and 0 when there is nothing worth showing.
 */
object TimeShift {
    const val MAX_BACK_MS = 120_000L

    /** Below this a seek bar is pointless, so none is shown. */
    const val MIN_USEFUL_MS = 10_000L

    /** Stay this far away from the oldest segment: the server may delete it at any moment. */
    const val SAFETY_MS = 8_000L

    /** Closer to live than this counts as "live". */
    const val LIVE_SNAP_MS = 3_000L

    /** How far back from live the viewer may go. */
    fun availableBackMs(livePositionMs: Long): Long = (livePositionMs - SAFETY_MS).coerceIn(0L, MAX_BACK_MS)

    /** How far behind live playback currently is (0 when at or ahead of live). */
    fun behindMs(livePositionMs: Long, positionMs: Long): Long = (livePositionMs - positionMs).coerceAtLeast(0L)

    fun isLive(behindMs: Long): Boolean = behindMs < LIVE_SNAP_MS

    /**
     * How far behind live to play for a "smooth playback" cushion of [wantedMs] (0 = none): as much of the
     * cushion as the stream's history allows, or 0 when it has too little for it to be worth moving.
     */
    fun cushionBackMs(wantedMs: Long, livePositionMs: Long): Long {
        val available = availableBackMs(livePositionMs)
        return if (wantedMs <= 0L || available < MIN_USEFUL_MS) 0L else wantedMs.coerceAtMost(available)
    }

    /** Window position to seek to for "[backMs] behind live"; never further back than is available. */
    fun seekPositionMs(livePositionMs: Long, backMs: Long): Long =
        (livePositionMs - backMs.coerceIn(0L, availableBackMs(livePositionMs))).coerceAtLeast(0L)

    /** Seek-bar position: 1 = live (right end), 0 = as far back as allowed (left end). */
    fun fractionOf(backMs: Long, availableMs: Long): Float =
        if (availableMs <= 0L) 1f else (1f - backMs.toFloat() / availableMs).coerceIn(0f, 1f)

    /** Inverse of [fractionOf]. */
    fun backFromFraction(fraction: Float, availableMs: Long): Long =
        ((1f - fraction.coerceIn(0f, 1f)) * availableMs).toLong().coerceIn(0L, availableMs.coerceAtLeast(0L))

    /** "-1:05" (Latin digits whatever the phone's language). */
    fun format(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        return "-${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }
}
