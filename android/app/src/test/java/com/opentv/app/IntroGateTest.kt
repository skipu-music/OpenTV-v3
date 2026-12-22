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
        // the video is about 4 s long: the safety limit leaves room for a slow phone but not for ever
        assertTrue(IntroGate.MAX_MS in 6_000L..15_000L)
    }
}
