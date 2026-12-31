package com.opentv.app.cloud

import com.opentv.app.record.ServerException

/**
 * When to look whether a freshly installed server answers. The viewer does not wait for this: a brand new address
 * first needs its certificate from Cloudflare, so the app looks now and then in the background.
 */
class ReadyWatch(private val newAddress: Boolean) {
    enum class Next { READY, AGAIN, REFUSED, GIVE_UP }

    private var looks = 0
    private var refusals = 0
    private var waitedMs = 0L

    /** How long to wait before the next look. */
    fun pauseMs(): Long {
        val pause = when {
            looks == 0 -> if (newAddress) HEAD_START_MS else 0L
            waitedMs < OFTEN_FOR_MS -> OFTEN_MS
            else -> SELDOM_MS
        }
        waitedMs += pause
        return pause
    }

    /** What to do after a look that failed with [error] (null: the server answered and took the code). */
    fun looked(error: Exception?): Next {
        looks++
        if (error == null) return Next.READY
        val refused = error is ServerException && (error.status == 401 || error.error == "not_configured")
        refusals = if (refused) refusals + 1 else 0
        return when {
            refusals >= REFUSALS -> Next.REFUSED
            waitedMs >= GIVE_UP_MS -> Next.GIVE_UP
            else -> Next.AGAIN
        }
    }

    companion object {
        /** Asking a new address straight away only gets errors, which the phone's network may remember for a while. */
        const val HEAD_START_MS = 20_000L
        const val OFTEN_MS = 5_000L
        const val OFTEN_FOR_MS = 3 * 60_000L
        const val SELDOM_MS = 15_000L
        const val GIVE_UP_MS = 30 * 60_000L
        /** A new server may still be answered by nothing for a moment; this many refusals in a row are real. */
        const val REFUSALS = 8
    }
}
