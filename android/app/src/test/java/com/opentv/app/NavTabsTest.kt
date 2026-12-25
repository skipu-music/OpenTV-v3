package com.opentv.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTabsTest {
    @Test fun everyTabHasItsOwnScreenAndLightsItselfUp() {
        for (tab in Tab.values()) {
            assertEquals(tab, NavTabs.tabOf(NavTabs.screenOf(tab)))
        }
    }

    @Test fun screensOpenedFromATabKeepThatTabLit() {
        assertEquals(Tab.BROWSE, NavTabs.tabOf(Screen.Country("BD")))
        assertEquals(Tab.BROWSE, NavTabs.tabOf(Screen.Genre("news")))
        assertEquals(Tab.HOME, NavTabs.tabOf(Screen.Recent))
        assertEquals(Tab.RECORDINGS, NavTabs.tabOf(Screen.ServerStorage))
        assertFalse(NavTabs.isTabRoot(Screen.ServerStorage))
    }

    @Test fun thePlayersAndTheHiddenStatsPageHaveNoBar() {
        assertNull(NavTabs.tabOf(Screen.Player))
        assertNull(NavTabs.tabOf(Screen.RecordingPlayer))
        assertNull(NavTabs.tabOf(Screen.Admin))
        assertNull(NavTabs.tabOf(Screen.Settings))
        assertNull(NavTabs.tabOf(Screen.Privacy))
        assertNull(NavTabs.tabOf(Screen.Licenses))
    }

    @Test fun backFromATabGoesHome() {
        assertEquals(listOf<Screen>(Screen.Home), NavTabs.stackFor(Tab.HOME))
        assertEquals(listOf(Screen.Home, Screen.Browse), NavTabs.stackFor(Tab.BROWSE))
        assertEquals(listOf(Screen.Home, Screen.Favorites), NavTabs.stackFor(Tab.FAVORITES))
        assertEquals(listOf(Screen.Home, Screen.Recordings), NavTabs.stackFor(Tab.RECORDINGS))
    }

    @Test fun onlyTheFirstPageOfATabHasNoBackArrow() {
        for (tab in Tab.values()) assertTrue(NavTabs.isTabRoot(NavTabs.screenOf(tab)))
        assertFalse(NavTabs.isTabRoot(Screen.Country("BD")))
        assertFalse(NavTabs.isTabRoot(Screen.Genre("news")))
        assertFalse(NavTabs.isTabRoot(Screen.Recent))
        assertFalse(NavTabs.isTabRoot(Screen.Player))
    }

    @Test fun tabLabelsAreShortEnoughForTheBar() {
        for (tab in Tab.values()) assertTrue(tab.label.length <= 10)
    }
}
