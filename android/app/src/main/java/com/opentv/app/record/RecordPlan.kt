package com.opentv.app.record

/**
 * One stretch of a recording during which nothing is kept (an advert break, say). Times are measured from the
 * start of the recording, in milliseconds.
 */
class BreakWindow(val startMs: Long, val lengthMs: Long) {
    val endMs: Long get() = startMs + lengthMs

    override fun equals(other: Any?): Boolean = other is BreakWindow && other.startMs == startMs && other.lengthMs == lengthMs

    override fun hashCode(): Int = (startMs * 31 + lengthMs).hashCode()

    override fun toString(): String = "BreakWindow($startMs..$endMs)"
}

/** What to do with a piece of the stream. */
enum class SegmentAction {
    /** Record it. */
    KEEP,

    /** It falls in a break (or the recording is paused): leave it out, keep following the stream. */
    SKIP,

    /** The stop time has been reached: end the recording. */
    STOP,
}

/**
 * When a recording stops by itself and which parts it leaves out: the viewer's "custom timer".
 *
 * - [stopAfterMs]: stop this long after the recording began (0 = no custom stop; the usual longest length applies).
 * - [breaks]: stretches, counted from the same start, that are not recorded. They count towards the stop time (a
 *   recording set to stop after 60 minutes, with a break from minute 12 to 15, ends at minute 60 and holds 57
 *   minutes of video).
 *
 * The clock is the stream's own time, so it is the same for a live channel and for one that has an end. A stream is
 * cut into pieces of a few seconds, so a break is exact to about one piece.
 */
class RecordPlan(val stopAfterMs: Long = 0L, breaks: List<BreakWindow> = emptyList()) {
    /** Sorted, without overlaps, cut to the stop time. */
    val breaks: List<BreakWindow> = normalise(breaks, stopAfterMs)

    /** Nothing special: no stop time and no breaks. */
    val isPlain: Boolean get() = stopAfterMs <= 0L && breaks.isEmpty()

    fun inBreak(timeMs: Long): Boolean = breaks.any { timeMs >= it.startMs && timeMs < it.endMs }

    /** True once the stop time has been reached at [timeMs]. */
    fun stopDue(timeMs: Long): Boolean = stopAfterMs > 0L && timeMs >= stopAfterMs

    /** What to do with the piece that covers [startMs] until [startMs] + [durationMs]: decided by its middle. */
    fun decide(startMs: Long, durationMs: Long): SegmentAction {
        val middle = startMs + durationMs.coerceAtLeast(0L) / 2
        if (stopDue(middle)) return SegmentAction.STOP
        return if (inBreak(middle)) SegmentAction.SKIP else SegmentAction.KEEP
    }

    /** Total length of the breaks (those before the stop time). */
    val breakMs: Long get() = breaks.sumOf { it.lengthMs }

    /** How much video the plan will hold when it runs to its stop time; null when there is no stop time. */
    fun plannedVideoMs(): Long? = if (stopAfterMs > 0L) (stopAfterMs - breakMs).coerceAtLeast(0L) else null

    /**
     * How long a recording with this plan may run at most: the usual [defaultMs], or the viewer's own stop time when
     * that is longer (plus a minute, so the stop time ends it and not the safety limit).
     */
    fun ceilingMs(defaultMs: Long): Long = if (stopAfterMs > defaultMs) stopAfterMs + 60_000L else defaultMs

    /** For a server: "stopAfterMs" and "breaks" as plain numbers. */
    fun toWire(): Map<String, Any?> = linkedMapOf(
        "stopAfterMs" to stopAfterMs,
        "breaks" to breaks.map { linkedMapOf<String, Any?>("startMs" to it.startMs, "lengthMs" to it.lengthMs) },
    )

    override fun equals(other: Any?): Boolean = other is RecordPlan && other.stopAfterMs == stopAfterMs && other.breaks == breaks

    override fun hashCode(): Int = stopAfterMs.hashCode() * 31 + breaks.hashCode()

    companion object {
        val NONE = RecordPlan()

        /** The longest custom stop time: one day. */
        const val MAX_STOP_MS = 24 * 3_600_000L

        /** Most breaks in one plan. */
        const val MAX_BREAKS = 40

        /** Builds a plan from whole minutes (what the viewer types). */
        fun ofMinutes(stopAfterMin: Long, breaks: List<Pair<Long, Long>>): RecordPlan =
            RecordPlan(stopAfterMin * 60_000L, breaks.map { BreakWindow(it.first * 60_000L, it.second * 60_000L) })

        /** Drops empty breaks, orders them, joins those that touch or overlap, and cuts them to [stopAfterMs]. */
        fun normalise(raw: List<BreakWindow>, stopAfterMs: Long): List<BreakWindow> {
            val cleaned = raw
                .filter { it.lengthMs > 0L }
                .map { BreakWindow(it.startMs.coerceAtLeast(0L), it.endMs - it.startMs.coerceAtLeast(0L)) }
                .filter { it.lengthMs > 0L }
                .sortedBy { it.startMs }
            val joined = ArrayList<BreakWindow>()
            for (b in cleaned) {
                val last = joined.lastOrNull()
                if (last != null && b.startMs <= last.endMs) {
                    joined[joined.size - 1] = BreakWindow(last.startMs, maxOf(last.endMs, b.endMs) - last.startMs)
                } else {
                    joined.add(b)
                }
            }
            val cut = if (stopAfterMs > 0L) {
                joined.filter { it.startMs < stopAfterMs }.map { BreakWindow(it.startMs, minOf(it.endMs, stopAfterMs) - it.startMs) }
            } else {
                joined
            }
            return cut.take(MAX_BREAKS)
        }
    }
}

/**
 * The "custom timer" form, in whole minutes, as the viewer fills it in. Pure text and number logic so it can be
 * tested; the screen only draws what these functions say.
 */
object RecordPlanForm {
    /** The quick choices for the stop time; 0 = "no stop time". */
    val STOP_PRESETS_MIN = listOf(0L, 15L, 30L, 60L, 120L)

    /** "1 h 30 min", "45 min", "2 h". */
    fun minutes(min: Long): String {
        val h = min / 60
        val m = min % 60
        return when {
            h > 0 && m > 0 -> "$h h $m min"
            h > 0 -> "$h h"
            else -> "$m min"
        }
    }

    /**
     * The sentence under the form, or the reason the plan cannot be used. [stopAfterMin] 0 = no stop time.
     * Returns a [Result] with either [Result.problem] or [Result.plan].
     */
    class Result(val plan: RecordPlan?, val problem: String?)

    fun check(stopAfterMin: Long, breaks: List<Pair<Long, Long>>, rowNumbers: List<Int>? = null): Result {
        if (stopAfterMin < 0L) return Result(null, "The stop time cannot be negative")
        if (stopAfterMin * 60_000L > RecordPlan.MAX_STOP_MS) return Result(null, "The longest stop time is 24 hours")
        if (breaks.size > RecordPlan.MAX_BREAKS) return Result(null, "At most ${RecordPlan.MAX_BREAKS} breaks")
        for ((i, b) in breaks.withIndex()) {
            val (start, length) = b
            val n = rowNumbers?.getOrNull(i) ?: (i + 1)
            if (start < 0L) return Result(null, "Break $n: the start cannot be negative")
            if (length <= 0L) return Result(null, "Break $n: the length must be at least 1 minute")
            if (stopAfterMin > 0L && start >= stopAfterMin) {
                return Result(null, "Break $n starts after the stop time (${minutes(stopAfterMin)})")
            }
            // With a stop time a longer break is simply cut to it; without one the 24 hours are the limit.
            if (stopAfterMin <= 0L && (start + length) * 60_000L > RecordPlan.MAX_STOP_MS) {
                return Result(null, "Break $n is later than 24 hours")
            }
        }
        val plan = RecordPlan.ofMinutes(stopAfterMin, breaks)
        if (plan.plannedVideoMs() == 0L) return Result(null, "The breaks cover the whole recording: nothing would be saved")
        return Result(plan, null)
    }

    /** Whole number typed by the viewer: digits only, at most 6 of them. Null for anything else (blank included). */
    fun wholeNumber(text: String): Long? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 6 || !t.all { it in '0'..'9' }) return null
        return t.toLong()
    }

    /**
     * Reads the form as typed: the stop time as hours and minutes (both blank = no stop time; one of them blank counts
     * as 0) and the break rows as (start, length) in minutes. A row with both fields blank is ignored, a row with only
     * one of them filled in or with something that is not a number is reported.
     */
    fun fromTexts(stopHours: String, stopMinutes: String, breakRows: List<Pair<String, String>>): Result {
        var stopMin = 0L
        if (stopHours.isNotBlank() || stopMinutes.isNotBlank()) {
            val h = if (stopHours.isBlank()) 0L else wholeNumber(stopHours)
            val m = if (stopMinutes.isBlank()) 0L else wholeNumber(stopMinutes)
            if (h == null || m == null) return Result(null, "Stop time: type whole numbers for the hours and the minutes")
            stopMin = h * 60L + m
        }
        val breaks = ArrayList<Pair<Long, Long>>()
        val numbers = ArrayList<Int>()
        for ((i, row) in breakRows.withIndex()) {
            if (row.first.isBlank() && row.second.isBlank()) continue
            val start = wholeNumber(row.first)
            val length = wholeNumber(row.second)
            if (start == null || length == null) {
                return Result(null, "Break ${i + 1}: type the start and the length in whole minutes")
            }
            breaks.add(start to length)
            numbers.add(i + 1) // the number the screen shows, even when blank rows are in between
        }
        return check(stopMin, breaks, numbers)
    }

    /** One line about what the plan will do; null for a plan that does nothing special. */
    fun describe(plan: RecordPlan): String? {
        if (plan.isPlain) return null
        val parts = ArrayList<String>()
        if (plan.stopAfterMs > 0L) parts.add("stops after ${minutes(plan.stopAfterMs / 60_000L)}")
        val n = plan.breaks.size
        if (n > 0) parts.add(if (n == 1) "1 break" else "$n breaks")
        val video = plan.plannedVideoMs()
        if (video != null && n > 0) parts.add("about ${minutes(video / 60_000L)} of video")
        return parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
    }

    /**
     * What to tell about a running recording's timer: "Paused · not recording", "On a break · not recording" and the
     * countdown. Null when there is nothing special to say.
     */
    fun liveNote(plan: RecordPlan, paused: Boolean, skipping: Boolean, timelineMs: Long): String? {
        val parts = ArrayList<String>()
        if (paused) parts.add("Paused · not recording")
        else if (skipping) parts.add("On a break · not recording")
        countdown(plan, timelineMs)?.let { parts.add(it) }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /** How the stop countdown reads while recording: "Stops in 12:30", or null without a stop time. */
    fun countdown(plan: RecordPlan, timelineMs: Long): String? {
        if (plan.stopAfterMs <= 0L) return null
        val left = (plan.stopAfterMs - timelineMs).coerceAtLeast(0L)
        return "Stops in " + RecordingFormat.duration(left)
    }
}
