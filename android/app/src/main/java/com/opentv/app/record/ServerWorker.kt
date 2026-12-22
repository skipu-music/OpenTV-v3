package com.opentv.app.record

import java.io.IOException

/** What the viewer is told while a recording runs on the server. */
enum class ServerPhase {
    /** Asking the server to start (a sleeping free server needs about a minute). */
    STARTING,

    /** Recording on the server, and the phone is in touch with it. */
    RECORDING,

    /** The phone has no internet. The server keeps recording on its own. */
    OFFLINE,

    /** The phone has internet, but the server does not answer right now. */
    UNREACHABLE,
}

/** Called on the worker's thread. */
interface ServerListener {
    /** The server accepted the job: remember it, so the recording can be found again if the app is closed. */
    fun onCreated(job: ServerJob)

    /** [awayLeftMs]: how long the server waits for the phone before it stops by itself (null = unknown). */
    fun onUpdate(phase: ServerPhase, job: ServerJob?, awayLeftMs: Long?)

    /** Pause cannot be done: the server is an older version that does not know it. */
    fun onPauseUnsupported() {}
}

class LiveResult(
    /** The job as the server last reported it; null if it was never created. */
    val job: ServerJob?,
    val how: How,
    /** Sentence for the viewer when something went wrong. */
    val message: String?,
    /** For [How.STOP_PENDING]: cut the file to this length when the stop finally reaches the server. */
    val keepMs: Long?,
) {
    enum class How {
        /** The server finished the recording itself (stream ended, phone away too long, time or disk limit ...). */
        ENDED_BY_SERVER,

        /** The viewer stopped it and the server confirmed. */
        STOPPED,

        /** The viewer stopped it, but the server could not be told yet (no internet). */
        STOP_PENDING,

        /** The server no longer knows the job (it restarted: a free server forgets everything). */
        LOST,

        /** The job could not be started, or the server stopped answering the phone's code. */
        FAILED,

        /** The viewer stopped before the server had even answered. */
        CANCELLED_EARLY,

        /** The server is an older version that would ignore the viewer's timer; the job was stopped and removed. */
        TIMER_UNSUPPORTED,
    }
}

/** The sentences for errors the server reports. */
object ServerMessages {
    const val UNAUTHORIZED = "The server did not accept the access code"

    fun forError(e: ServerException): String = when (e.error) {
        "unauthorized" -> UNAUTHORIZED
        "too_many_attempts" -> "Too many wrong codes. Wait a minute and try again"
        "busy" -> "The server is already recording two channels. Try again later"
        "forbidden_address" -> "The server cannot record this channel (its address is not allowed)"
        "disk_full" -> "The server is out of space"
        "bad_request" -> e.detail ?: "The server did not accept this channel address"
        else -> e.detail ?: "The server answered with an error (${e.status})"
    }
}

/**
 * The phone's side of a recording that runs on the server: asks the server to start, then keeps telling it "I am
 * still here" (the server stops by itself after 30 minutes without that, and keeps the file), and finally stops it.
 * Losing the internet changes nothing for the recording, only what the viewer is told.
 *
 * [clock] is only used to wait; [wall] is the phone's calendar time (used to work out how long the viewer recorded).
 * [run] blocks until the live part is over; run it on a background thread.
 */
class ServerWorker(
    private val api: ServerApi,
    private val clock: Clock,
    private val wall: () -> Long,
    private val isOnline: () -> Boolean,
    private val isCancelled: () -> Boolean,
    private val listener: ServerListener,
    /** True while the viewer wants the recording paused. */
    private val wantPaused: () -> Boolean = { false },
    /** Brings over what the server has recorded so far, round by round, while it records (null = only at the end). */
    private val tail: LiveFetch? = null,
) {
    /** How long to wait between two contacts: shorter when the file is being fetched on the way. */
    private val beatMs = if (tail != null) TAIL_BEAT_MS else BEAT_MS

    /**
     * [startedAtMs] is when the viewer pressed record (phone calendar time). [existing] continues a job that is
     * already running on the server (the app was closed and opened again within the 30 minutes).
     */
    fun run(request: ServerRequest, startedAtMs: Long, existing: ServerJob? = null): LiveResult {
        var job = existing
        if (job == null) {
            val giveUpAt = clock.now() + CREATE_BUDGET_MS
            while (job == null) {
                if (isCancelled()) return LiveResult(null, LiveResult.How.CANCELLED_EARLY, null, null)
                if (!isOnline()) return LiveResult(null, LiveResult.How.FAILED, "No internet connection", null)
                listener.onUpdate(ServerPhase.STARTING, null, null)
                try {
                    job = api.create(request)
                } catch (e: ServerException) {
                    // 5xx: the host answers "waking up" pages while a sleeping server starts. A full disk will not clear by waiting.
                    if (e.status >= 500 && e.error != "disk_full" && clock.now() < giveUpAt) pause(RETRY_MS)
                    else return LiveResult(null, LiveResult.How.FAILED, ServerMessages.forError(e), null)
                } catch (e: IOException) {
                    if (clock.now() >= giveUpAt) {
                        return LiveResult(null, LiveResult.How.FAILED, "Could not reach the server. It may still be waking up: try again in a minute", null)
                    }
                    pause(RETRY_MS)
                }
            }
            listener.onCreated(job)
            if (!request.plan.isPlain && job.stopAfterMs == null) {
                // An older server ignores the timer and would record until something else stops it: do not let that happen.
                try {
                    api.stop(job.id, null)
                    api.delete(job.id)
                } catch (e: Exception) {
                    // it stops by itself when the phone is away
                }
                return LiveResult(job, LiveResult.How.TIMER_UNSUPPORTED, TIMER_UNSUPPORTED_TEXT, null)
            }
        }

        var current: ServerJob = job
        var sentPaused = current.paused
        var pauseSupported = true
        var lastContact = clock.now()
        var awayLeft: Long? = awayLeftOf(current)
        listener.onUpdate(phaseOf(current), current, awayLeft)
        pause(beatMs, sentPaused)

        while (!isCancelled()) {
            try {
                val want = wantPaused()
                val j = if (pauseSupported && want != sentPaused) {
                    try {
                        api.setPaused(current.id, want).also { sentPaused = want }
                    } catch (e: ServerException) {
                        // "no such job" is a real loss; any other "not found" means the server has no pause.
                        if (e.status == 404 && e.detail != NO_SUCH_JOB) {
                            pauseSupported = false
                            listener.onPauseUnsupported()
                            api.get(current.id)
                        } else {
                            throw e
                        }
                    }
                } else {
                    api.get(current.id)
                }
                current = j
                lastContact = clock.now()
                awayLeft = if (j.awayIgnored) null else j.awayLeftMs
                if (j.isFinished) return LiveResult(j, LiveResult.How.ENDED_BY_SERVER, null, null)
                listener.onUpdate(phaseOf(j), j, awayLeft)
                var more = false
                if (tail != null && j.state == ServerJob.RECORDING && !isCancelled()) {
                    more = try {
                        tail.fetch(j) { isCancelled() || (pauseSupported && wantPaused() != sentPaused) }
                    } catch (e: RuntimeException) {
                        false
                    }
                }
                // (still behind: go straight on; every round starts with the server's answer, which is also the sign of life)
                pause(if (more) 0L else beatMs, if (pauseSupported) sentPaused else null)
            } catch (e: ServerException) {
                if (e.status == 404) return LiveResult(current, LiveResult.How.LOST, null, null)
                if (e.status == 401 || e.status == 403) {
                    return LiveResult(current, LiveResult.How.FAILED, ServerMessages.forError(e), null)
                }
                listener.onUpdate(ServerPhase.UNREACHABLE, current, remaining(awayLeft, lastContact))
                pause(BEAT_MS)
            } catch (e: IOException) {
                val offline = !isOnline()
                listener.onUpdate(if (offline) ServerPhase.OFFLINE else ServerPhase.UNREACHABLE, current, remaining(awayLeft, lastContact))
                pause(if (offline) OFFLINE_BEAT_MS else BEAT_MS)
            }
        }

        // The viewer pressed stop.
        val keepMs = (wall() - startedAtMs).coerceAtLeast(0L) + SLACK_MS
        return try {
            LiveResult(api.stop(current.id, null), LiveResult.How.STOPPED, null, null)
        } catch (e: ServerException) {
            if (e.status == 404) LiveResult(current, LiveResult.How.LOST, null, null)
            else LiveResult(current, LiveResult.How.STOP_PENDING, null, keepMs)
        } catch (e: IOException) {
            LiveResult(current, LiveResult.How.STOP_PENDING, null, keepMs)
        }
    }

    /** The server's countdown to giving up on the phone; none when the viewer's stop time rules. */
    private fun awayLeftOf(job: ServerJob): Long? = if (job.awayIgnored) null else job.awayLeftMs ?: job.awayLimitMs

    private fun phaseOf(job: ServerJob) = if (job.state == ServerJob.STARTING) ServerPhase.STARTING else ServerPhase.RECORDING

    /** The server's countdown, run down by the time since it last answered. */
    private fun remaining(awayLeftAtContact: Long?, lastContact: Long): Long? =
        awayLeftAtContact?.let { (it - (clock.now() - lastContact)).coerceAtLeast(0L) }

    /** Waits, but wakes up quickly when the viewer presses stop (or Pause / Resume). */
    private fun pause(ms: Long, sentPaused: Boolean? = null) {
        var left = ms
        while (left > 0 && !isCancelled() && (sentPaused == null || wantPaused() == sentPaused)) {
            val slice = minOf(SLICE_MS, left)
            try {
                clock.sleep(slice)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            left -= slice
        }
    }

    companion object {
        /** How often the phone tells the server it is there (and learns the size so far). */
        const val BEAT_MS = 15_000L

        /** While the file is fetched on the way, the phone looks at the server this often. */
        const val TAIL_BEAT_MS = 5_000L
        const val OFFLINE_BEAT_MS = 5_000L
        const val RETRY_MS = 3_000L

        /** A sleeping free server needs about a minute to wake: keep trying for a few. */
        const val CREATE_BUDGET_MS = 4 * 60_000L

        /** The server's recording starts a few seconds before and after the press; keep a little extra when cutting. */
        const val SLACK_MS = 20_000L
        private const val SLICE_MS = 250L
        private const val NO_SUCH_JOB = "no such job"
        const val TIMER_UNSUPPORTED_TEXT =
            "The recorder server is an older version and does not know the timer yet. " +
                "Update the server, or record without a timer"
    }
}
