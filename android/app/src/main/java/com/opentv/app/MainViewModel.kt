package com.opentv.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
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
import com.opentv.app.player.FloatingHub
import com.opentv.app.player.FloatingPlayer
import com.opentv.app.player.FloatingRules
import com.opentv.app.player.FloatingService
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
        // The viewer may have switched "Display over other apps" on (or off) in Android's settings meanwhile.
        if (visible) overlayGranted = floating.canDraw()
    }

    // ---- the small floating window (see FloatingPlayer) -----------------------------------------------------
    private val floating = FloatingPlayer(
        app,
        prefs,
        playback.player,
        onOpen = { openFloatingTap() },
        onClose = { playback.stop() },
    )

    /** The viewer's switch for the small window. */
    var floatingEnabled by mutableStateOf(prefs.floatingWindow); private set

    /** Android's "Display over other apps" is on for this app. */
    var overlayGranted by mutableStateOf(floating.canDraw()); private set
    private var overlayAsked by mutableStateOf(prefs.askedFloating)

    /** The small window is on screen now: the picture and sound go on when the app is left. */
    var floatingActive by mutableStateOf(false); private set

    private fun somethingPlays(): Boolean = playback.channel != null || playback.recording != null
    private fun onBigPlayer(): Boolean = current is Screen.Player || current is Screen.RecordingPlayer
    private fun appBlocked(): Boolean = updater.shouldShow || updater.isChecking

    /** True when the "show the channel in a small window?" question should be on screen. */
    val shouldAskOverlay: Boolean
        get() = FloatingRules.shouldAsk(floatingEnabled, overlayGranted, overlayAsked, somethingPlays(), onBigPlayer(), appBlocked())

    fun updateFloating(on: Boolean) {
        floatingEnabled = on
        prefs.floatingWindow = on
        if (on && !overlayGranted) requestOverlayPermission()
    }

    /** "Allow" in the question: opens Android's page where "Display over other apps" is switched on. */
    fun requestOverlayPermission() {
        overlayAsked = true
        prefs.askedFloating = true
        val context = getApplication<Application>()
        try {
            context.startActivity(FloatingPlayer.permissionIntent(context))
        } catch (e: RuntimeException) {
            // some phones have no such page: the app's own settings page has the same switch
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            } catch (e2: RuntimeException) {
                // nothing to open
            }
        }
    }

    /** "Not now" in the question: the app does not ask again by itself (the settings switch still works). */
    fun declineOverlay() {
        overlayAsked = true
        prefs.askedFloating = true
    }

    /** The small window (or its notification) was tapped: show the big player of what plays now. */
    fun openNowPlaying() {
        when {
            playback.recording != null -> navigate(Screen.RecordingPlayer)
            playback.channel != null -> navigate(Screen.Player)
        }
    }

    private fun openFloatingTap() {
        val context = getApplication<Application>()
        // The window may be tapped while another app is on top: bring this app to the front, then open the player.
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(MainActivity.EXTRA_OPEN_PLAYER, true),
        )
    }

    private fun floatingTitle(): String = playback.channel?.name ?: playback.recording?.channelName ?: ""

    private fun applyFloating(want: Boolean) {
        if (want) {
            if (floating.show(floatingTitle())) {
                floatingActive = true
                playback.keepAwakeInBackground(true)
                startFloatingService()
            } else {
                overlayGranted = floating.canDraw()
            }
        } else if (floating.isShowing) {
            floating.hide()
            floatingActive = false
            playback.keepAwakeInBackground(false)
            stopFloatingService()
        }
    }

    private fun startFloatingService() {
        val context = getApplication<Application>()
        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, FloatingService::class.java).putExtra(FloatingService.EXTRA_TITLE, floatingTitle()),
            )
        } catch (e: RuntimeException) {
            // Not allowed right now: the window still shows, it just may not survive long in the background.
        }
    }

    private fun stopFloatingService() {
        val context = getApplication<Application>()
        try {
            context.stopService(Intent(context, FloatingService::class.java))
        } catch (e: RuntimeException) {
            // already stopped
        }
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
        // The small window: on whenever something plays and the big player is not on screen (and it is allowed).
        FloatingHub.onCloseRequested = { playback.stop() }
        viewModelScope.launch {
            snapshotFlow {
                FloatingRules.wanted(floatingEnabled, overlayGranted, somethingPlays(), onBigPlayer(), appBlocked())
            }
                .distinctUntilChanged()
                .collect { applyFloating(it) }
        }
        viewModelScope.launch {
            snapshotFlow { floatingTitle() }
                .distinctUntilChanged()
                .collect { floating.updateTitle(it) }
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
        FloatingHub.onCloseRequested = null
        applyFloating(false)
        clap.release()
        updater.release()
        playback.release()
    }
}
