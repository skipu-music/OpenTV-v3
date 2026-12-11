package com.opentv.app.player

/** The "no internet" pill shown over the video while the phone is offline. Pure, so it is unit-tested. */
object OfflineNote {
    /** Below this much buffered video there is nothing worth counting down. */
    const val MIN_BUFFER_MS = 2_000L

    /** Text for the pill, or null while the phone is online. */
    fun message(online: Boolean, bufferedMs: Long): String? = when {
        online -> null
        bufferedMs >= MIN_BUFFER_MS -> "No internet · playing from buffer · ${clock(bufferedMs)} left"
        else -> "No internet · waiting for connection…"
    }

    /** "0:45", "1:05" (Latin digits). */
    fun clock(ms: Long): String {
        val total = (ms / 1000L).coerceAtLeast(0L)
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }
}
