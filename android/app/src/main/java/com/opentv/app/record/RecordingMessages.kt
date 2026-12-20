package com.opentv.app.record

/** The sentence the viewer reads when a recording ends. Pure text logic, so it can be unit-tested. */
object RecordingMessages {
    /** [saved] = some video was kept (the recording appears in the list). */
    fun forOutcome(reason: StopReason, saved: Boolean, detail: String?, channelName: String): String = when (reason) {
        StopReason.USER ->
            if (saved) "Recording saved" else "Nothing was recorded"
        StopReason.ENDED ->
            if (saved) "Recording saved — the stream ended" else "This stream had no video to record"
        StopReason.NO_DATA ->
            if (saved) "Recording stopped — the channel stopped sending video. What was recorded is saved"
            else "Could not record $channelName — no video arrived"
        StopReason.STORAGE_FULL ->
            if (saved) "Recording stopped — the phone is almost out of storage. What was recorded is saved"
            else detail ?: "Could not record — the phone is almost out of storage"
        StopReason.TIME_LIMIT ->
            "Recording stopped — the longest recording time was reached. It is saved"
        StopReason.TIMER ->
            if (saved) "Recording finished — the stop time you set was reached. It is saved"
            else "Nothing was recorded — the stop time came before any video was kept"
        StopReason.UNSUPPORTED ->
            detail ?: "This channel cannot be recorded"
        StopReason.ERROR ->
            if (saved) "Recording stopped because of an error. What was recorded is saved"
            else "Recording failed" + (detail?.let { ": $it" } ?: "")
        StopReason.PHONE_AWAY ->
            if (saved) "The phone was offline for more than 30 minutes, so the server stopped. The recording is saved"
            else "Nothing was recorded"
    }
}
