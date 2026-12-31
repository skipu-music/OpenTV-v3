package com.opentv.app

sealed interface Screen {
    data object Home : Screen

    /** All countries and genres (a tab of the bottom bar). */
    data object Browse : Screen
    data class Country(val code: String) : Screen
    data class Genre(val id: String) : Screen
    data object Favorites : Screen
    data object Recent : Screen
    data object Player : Screen

    /** Hidden: the owner's install statistics (seven taps on the title of the home screen). */
    data object Admin : Screen

    /** The saved recordings. */
    data object Recordings : Screen

    /** What the recorder server holds, with a way to delete it. */
    data object ServerStorage : Screen

    /** The daily recordings the server makes by itself. */
    data object Schedules : Screen
    /** Connecting the viewer's own Cloudflare account, for a recorder server of their own. */
    data object Cloud : Screen

    /** Full-screen player for one saved recording (nothing but the picture and its controls). */
    data object RecordingPlayer : Screen

    /** App settings, reached from the gear at the top of the main screens. */
    data object Settings : Screen

    /** What the app collects and why (also published on the web for the Play Store). */
    data object Privacy : Screen

    /** The licences of the parts the app is built from. */
    data object Licenses : Screen
}

/** The four tabs of the bottom bar. */
enum class Tab(val label: String) {
    HOME("Home"),
    BROWSE("Countries"),
    FAVORITES("Favorites"),
    RECORDINGS("Recordings"),
}

/** Which screen belongs to which tab (pure, unit-tested). */
object NavTabs {
    fun screenOf(tab: Tab): Screen = when (tab) {
        Tab.HOME -> Screen.Home
        Tab.BROWSE -> Screen.Browse
        Tab.FAVORITES -> Screen.Favorites
        Tab.RECORDINGS -> Screen.Recordings
    }

    /** The tab that is lit up while [screen] is showing; null = the bottom bar is not shown (the player, the hidden statistics page). */
    fun tabOf(screen: Screen): Tab? = when (screen) {
        Screen.Home, Screen.Recent -> Tab.HOME
        Screen.Browse, is Screen.Country, is Screen.Genre -> Tab.BROWSE
        Screen.Favorites -> Tab.FAVORITES
        Screen.Recordings, Screen.ServerStorage -> Tab.RECORDINGS
        Screen.Player, Screen.RecordingPlayer, Screen.Admin, Screen.Settings, Screen.Schedules, Screen.Cloud, Screen.Privacy, Screen.Licenses -> null
    }

    /** The back stack after tapping [tab]: Home first, so Back from a tab goes Home. */
    fun stackFor(tab: Tab): List<Screen> =
        if (tab == Tab.HOME) listOf(Screen.Home) else listOf(Screen.Home, screenOf(tab))

    /** A screen that is the first page of its tab: it has no back arrow (the bar is the way around). */
    fun isTabRoot(screen: Screen): Boolean =
        screen == Screen.Home || screen == Screen.Browse || screen == Screen.Favorites || screen == Screen.Recordings
}
