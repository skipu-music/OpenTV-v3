package com.opentv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntroGateTest {
    @Test
    fun theVideoIsAlwaysPlayedToTheEndFirst() {
        assertTrue(IntroGate.showing(videoFinished = false, updateCheckRunning = false, updateWaiting = false))
        assertTrue(IntroGate.showing(videoFinished = false, updateCheckRunning = true, updateWaiting = false))
        assertTrue("even when an update is known already", IntroGate.showing(videoFinished = false, updateCheckRunning = false, updateWaiting = true))
    }

    @Test
    fun afterTheVideoTheLastPictureIsHeldWhileTheCheckStillRuns() {
        assertTrue(IntroGate.showing(videoFinished = true, updateCheckRunning = true, updateWaiting = false))
    }

    @Test
    fun whenBothAreDoneTheAppOpens() {
        assertFalse(IntroGate.showing(videoFinished = true, updateCheckRunning = false, updateWaiting = false))
    }

    @Test
    fun anUpdateThatIsWaitingDoesNotWaitForTheCheck() {
        assertFalse(IntroGate.showing(videoFinished = true, updateCheckRunning = true, updateWaiting = true))
    }

    @Test
    fun aVideoThatNeverEndsIsGivenUpAfterAFewSeconds() {
        // the safety limit leaves room for a slow phone but not for ever
        assertTrue("the whole video fits, with room for a slow start", IntroGate.MAX_MS >= IntroGate.VIDEO_MS + 3_000L)
        assertTrue("and nobody waits for ever", IntroGate.MAX_MS <= 15_000L)
    }
}
