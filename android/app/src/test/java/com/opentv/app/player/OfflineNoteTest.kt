package com.opentv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineNoteTest {
    @Test fun nothingToSayWhileOnline() {
        assertNull(OfflineNote.message(online = true, bufferedMs = 0L))
        assertNull(OfflineNote.message(online = true, bufferedMs = 45_000L))
    }

    @Test fun countsDownTheBufferWhileOffline() {
        assertEquals("No internet · playing from buffer · 0:45 left", OfflineNote.message(false, 45_300L))
        assertEquals("No internet · playing from buffer · 1:05 left", OfflineNote.message(false, 65_000L))
    }

    @Test fun waitsWhenTheBufferIsEmpty() {
        assertEquals("No internet · waiting for connection…", OfflineNote.message(false, 0L))
        assertEquals("No internet · waiting for connection…", OfflineNote.message(false, 1_999L))
    }
}
