package com.opentv.app

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opentv.app.data.ChannelRef
import com.opentv.app.data.ChannelRepository
import com.opentv.app.data.Country
import com.opentv.app.data.DeepLink
import com.opentv.app.data.Genre
import com.opentv.app.data.Library
import com.opentv.app.data.Prefs
import com.opentv.app.player.ClapAction
import com.opentv.app.player.ClapController
import com.opentv.app.player.PlaybackManager
import com.opentv.app.record.Recording
import com.opentv.app.record.RecordingManager
import com.opentv.app.stats.StatsReporter
import com.opentv.app.update.UpdateManager
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data class Country(val code: String) : Screen
    data class Genre(val id: String) : Screen
    data object Favorites : Screen
    data object Recent : Screen
    data object Player : Screen

    /** Hidden: the owner's install statistics (seven taps on the title of the home screen). */
    data object Admin : Screen

    /** The saved recordings. */
    data object Recordings : Screen

    /** Full-screen player for one saved recording (nothing but the picture and its controls). */
    data object RecordingPlayer : Screen
}

/**
 * Holds everything that must survive configuration changes: the ExoPlayer (so playback
 * continues while browsing), the library, and a tiny navigation back stack.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = Prefs(app)
    val repo = ChannelRepository(app)
    val library = Library(prefs, repo, viewModelScope)
    val playback = PlaybackManager(app, prefs, library, repo, viewModelScope)
    val updater = UpdateManager(app, prefs, viewModelScope)
    private val stats = StatsReporter(app, prefs)

    /** Recording lives in the application (see OpenTvApplication) so it carries on when the app is closed. */
    val recorder: RecordingManager = (app as OpenTvApplication).recorder

    /** Clap to change channel: two claps = next channel, three = previous (same list as swiping). */
    val clap = ClapController(app, prefs, viewModelScope) { action ->
        playback.step(if (action == ClapAction.NEXT_CHANNEL) 1 else -1)
    }

    /** True while the app is on screen (between onStart and onStop); the microphone is used only then. */
    var appVisible by mutableStateOf(false); private set

    fun onAppVisibleChanged(visible: Boolean) {
        appVisible = visible
    }

    /** True when this build has an address for the install statistics (see README). */
    val statsEnabled: Boolean get() = stats.enabled

    fun savedAdminKey(): String? = prefs.adminKey
    fun saveAdminKey(key: String?) { prefs.adminKey = key }

    /** User's theme choice; null follows the system. */
    var darkOverride by mutableStateOf<Boolean?>(prefs.darkTheme); private set

    fun setDarkTheme(dark: Boolean) {
        darkOverride = dark
        prefs.darkTheme = dark
    }

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()

    var countries by mutableStateOf<List<Country>>(emptyList()); private set
    var genres by mutableStateOf<List<Genre>>(emptyList()); private set
    var dataReady by mutableStateOf(false); private set
    var dataLoading by mutableStateOf(true); private set

    init {
        // Listen for claps only while the switch is on, the app is on screen and a channel is playing.
        viewModelScope.launch {
            snapshotFlow { clap.enabled && appVisible && playback.channel != null && playback.errorMessage == null }
                .distinctUntilChanged()
                .collect { clap.sync(it) }
        }
        recorder.refresh()
        recorder.resume() // server recordings that are still running or still to be saved on the phone
        // Anonymous install statistics: at most once a day, silently, and only if the owner set them up.
        viewModelScope.launch { stats.reportIfDue() }
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) { repo.hasData() }
            if (present) {
                countries = repo.countries()
                genres = repo.genres()
                dataReady = countries.isNotEmpty()
            }
            dataLoading = false
            // Favorites saved earlier (e.g. from search results) may have no logo: fill them in.
            if (dataReady) library.refresh()
        }
    }

    fun navigate(screen: Screen) {
        if (stack.last() != screen) stack.add(screen)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** Tune [ref] (using [list], named [title], for next/previous and the player's channel list) and show the player. */
    fun open(ref: ChannelRef, list: List<ChannelRef>, title: String? = null) {
        playback.play(ref, list, title)
        navigate(Screen.Player)
    }

    /** Play the saved [rec] on the clean full-screen recording player. */
    fun openRecording(rec: Recording) {
        playback.playRecording(rec)
        navigate(Screen.RecordingPlayer)
    }

    /** Leave the recording player: the recording stops playing and the previous screen comes back. */
    fun closeRecording() {
        playback.stop()
        back()
    }

    /** Replace the back stack with Home followed by [screens]. */
    private fun resetTo(vararg screens: Screen) {
        stack.clear()
        stack.add(Screen.Home)
        screens.forEach { stack.add(it) }
    }

    /**
     * Opens a link to the web version, e.g. https://skipu-music.github.io/OpenTV-v3/#/w/IN/ZeeBangla.in
     * (that is what Android's "Open by default" sends to this app). The route lives in the URL fragment.
     */
    fun handleLink(uri: Uri) {
        val link = DeepLink.parse(uri.encodedFragment) ?: return
        viewModelScope.launch {
            when (link) {
                is DeepLink.Channel -> {
                    val channels = repo.channels(link.cc)
                    val channel = channels.firstOrNull { it.id == link.id } ?: return@launch
                    val title = countries.firstOrNull { it.code == link.cc }?.name ?: link.cc
                    resetTo(Screen.Country(link.cc))
                    open(channel.toRef(), channels.map { it.toRef() }, title)
                }
                is DeepLink.Country -> resetTo(Screen.Country(link.cc))
                is DeepLink.Genre -> resetTo(Screen.Genre(link.id))
                DeepLink.Favorites -> resetTo(Screen.Favorites)
            }
        }
    }

    override fun onCleared() {
        clap.release()
        updater.release()
        playback.release()
    }
}
