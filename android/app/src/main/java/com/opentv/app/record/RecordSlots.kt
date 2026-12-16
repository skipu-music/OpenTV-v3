package com.opentv.app.record

/** What happened when a recording was asked to start. */
enum class StartResult {
    /** It is running now. */
    STARTED,

    /** Two recordings are running and one is being stopped: this one starts as soon as that one is saved. */
    QUEUED,

    /** This channel is being recorded already. */
    ALREADY,

    /** Two recordings are running: the viewer has to stop one first. */
    FULL,

    /** Server recording is chosen but the server is not set up (or has no access code yet). */
    NOT_READY,
}

/** A recording that is running (or saving what it has after Stop). */
class Slot(val channelId: String, val stopping: Boolean)

/**
 * How many recordings may run at the same time, and what to do with one more. Any mix of "on this phone" and "on the
 * server" is fine; the limit counts both together.
 */
object RecordSlots {
    const val MAX = 2

    /** [STARTED] here means "may start right now". */
    fun decide(running: List<Slot>, channelId: String): StartResult {
        val same = running.filter { it.channelId == channelId }
        if (same.any { !it.stopping }) return StartResult.ALREADY
        // The same channel is still saving its last recording: begin the new one only when that is finished.
        if (same.isNotEmpty()) return StartResult.QUEUED
        if (running.size < MAX) return StartResult.STARTED
        // Full: when one of them is on its way out, the new one takes its place right after.
        return if (running.any { it.stopping }) StartResult.QUEUED else StartResult.FULL
    }
}

/** The wording of the "Recording..." notification, for one or two recordings. */
object RecordingSummary {
    class Line(val channelName: String, val onServer: Boolean, val durationMs: Long, val bytes: Long, val status: String?)

    fun title(lines: List<Line>): String = when {
        lines.isEmpty() -> "Recording"
        lines.size == 1 -> {
            val l = lines[0]
            val name = l.channelName
            when {
                name.isEmpty() -> "Recording"
                l.onServer -> "Recording $name on the server"
                else -> "Recording $name"
            }
        }
        else -> "Recording ${lines.size} channels"
    }

    /** [format] turns the numbers into "1:25 · 12.4 MB". */
    fun text(lines: List<Line>, format: (Long, Long) -> String): String {
        if (lines.size == 1) {
            val l = lines[0]
            val numbers = format(l.durationMs, l.bytes)
            return l.status?.let { "$numbers\n$it" } ?: numbers
        }
        return lines.joinToString("\n") { l ->
            val where = if (l.onServer) " (server)" else ""
            val name = l.channelName.ifEmpty { "Recording" }
            "$name$where: ${format(l.durationMs, l.bytes)}" + (l.status?.let { " · $it" } ?: "")
        }
    }
}
