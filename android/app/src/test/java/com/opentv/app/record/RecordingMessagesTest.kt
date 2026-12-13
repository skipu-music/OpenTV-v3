package com.opentv.app.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingMessagesTest {
    @Test
    fun everyReasonHasAMessageForBothOutcomes() {
        for (reason in StopReason.values()) {
            for (saved in listOf(true, false)) {
                val text = RecordingMessages.forOutcome(reason, saved, null, "Zee Bangla")
                assertTrue("$reason/$saved", text.isNotBlank())
            }
        }
    }

    @Test
    fun theViewerStoppingIsPlain() {
        assertEquals("Recording saved", RecordingMessages.forOutcome(StopReason.USER, true, null, "X"))
        assertEquals("Nothing was recorded", RecordingMessages.forOutcome(StopReason.USER, false, null, "X"))
    }

    @Test
    fun unsupportedStreamsExplainWhy() {
        val text = RecordingMessages.forOutcome(StopReason.UNSUPPORTED, false, "This channel is copy-protected and cannot be recorded", "X")
        assertEquals("This channel is copy-protected and cannot be recorded", text)
        assertEquals("This channel cannot be recorded", RecordingMessages.forOutcome(StopReason.UNSUPPORTED, false, null, "X"))
    }

    @Test
    fun failuresNameTheChannelOrTheCause() {
        assertTrue(RecordingMessages.forOutcome(StopReason.NO_DATA, false, null, "Zee Bangla").contains("Zee Bangla"))
        assertTrue(RecordingMessages.forOutcome(StopReason.ERROR, false, "HTTP 403", "X").endsWith(": HTTP 403"))
        assertTrue(RecordingMessages.forOutcome(StopReason.STORAGE_FULL, true, null, "X").contains("saved"))
    }
}
