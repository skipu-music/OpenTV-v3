package com.opentv.app.update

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
        assertFalse(UpdatePolicy.shouldShow(5, null, dismissed = false))
    }

    @Test fun mandatoryUpdateAlwaysShowsEvenIfDismissed() {
        assertTrue(UpdatePolicy.shouldShow(5, info(6, force = true), dismissed = false))
        assertTrue(UpdatePolicy.shouldShow(5, info(6, force = true), dismissed = true))
    }

    @Test fun optionalUpdateHidesAfterLater() {
        assertTrue(UpdatePolicy.shouldShow(5, info(6, force = false), dismissed = false))
        assertFalse(UpdatePolicy.shouldShow(5, info(6, force = false), dismissed = true))
    }

    @Test fun upToDateNeverShows() {
        assertFalse(UpdatePolicy.shouldShow(6, info(6), dismissed = false))
    }
}
