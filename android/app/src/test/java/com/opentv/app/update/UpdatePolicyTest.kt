package com.opentv.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private fun info(code: Long, force: Boolean = true) =
        UpdateInfo(code, "1.0.$code", "https://example.com/a.apk", null, "", force)

    @Test fun newerVersionIsAvailable() {
        assertTrue(UpdatePolicy.isAvailable(5, info(6)))
    }

    @Test fun sameOrOlderVersionIsNotAvailable() {
        assertFalse(UpdatePolicy.isAvailable(5, info(5)))
        assertFalse(UpdatePolicy.isAvailable(5, info(4)))
    }

    @Test fun nothingKnownMeansNoUpdate() {
        assertFalse(UpdatePolicy.isAvailable(5, null))
        assertFalse(UpdatePolicy.shouldShow(5, null))
    }

    @Test fun everyNewerReleaseBlocksTheAppWhateverTheForceFlagSays() {
        assertTrue(UpdatePolicy.shouldShow(5, info(6, force = true)))
        assertTrue(UpdatePolicy.shouldShow(5, info(6, force = false)))
        assertTrue(UpdatePolicy.shouldShow(1, info(14, force = false)))
    }

    @Test fun upToDateNeverShows() {
        assertFalse(UpdatePolicy.shouldShow(6, info(6)))
        assertFalse(UpdatePolicy.shouldShow(7, info(6)))
    }

    @Test fun aFreshInstallOrClearedDataWaitsForTheInternetOnce() {
        // Nothing saved, GitHub not reached yet: the app cannot know if it is old, so it does not start.
        assertEquals(Gate.CONNECT, UpdatePolicy.gate(5, null, verified = false))
    }

    @Test fun onceGitHubWasReachedAnUpToDateAppOpens() {
        assertEquals(Gate.OPEN, UpdatePolicy.gate(5, null, verified = true))       // "no release yet" answer
        assertEquals(Gate.OPEN, UpdatePolicy.gate(6, info(6), verified = true))
        assertEquals(Gate.OPEN, UpdatePolicy.gate(7, info(6), verified = true))
    }

    @Test fun aNewerReleaseAlwaysMeansTheUpdateScreen() {
        assertEquals(Gate.UPDATE, UpdatePolicy.gate(5, info(6), verified = true))
        assertEquals(Gate.UPDATE, UpdatePolicy.gate(5, info(6), verified = false))
    }

    @Test fun savedDataThenClearedDataGoesBackToWaiting() {
        val saved = info(14)
        assertEquals(Gate.UPDATE, UpdatePolicy.gate(7, saved, verified = true))
        // after "Clear data": nothing saved any more
        assertEquals(Gate.CONNECT, UpdatePolicy.gate(7, null, verified = false))
        // internet comes back, the file is downloaded again
        assertEquals(Gate.UPDATE, UpdatePolicy.gate(7, saved, verified = true))
    }

    @Test fun aSavedReleaseBlocksOlderInstallsWithoutAnyInternet() {
        // What the phone keeps between launches is just the last UpdateInfo: the decision needs nothing else.
        val saved = info(14, force = false)
        assertTrue(UpdatePolicy.shouldShow(7, saved))
        assertTrue(UpdatePolicy.shouldShow(13, saved))
        assertFalse(UpdatePolicy.shouldShow(14, saved))
    }
}
