package com.opentv.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opentv.app.ui.ScaleChoice
import com.opentv.app.ui.SizeTrial
import com.opentv.app.ui.ScaleRule
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogEntry
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelOrder
import com.opentv.app.data.ChannelRef
import com.opentv.app.data.ChannelRepository
import com.opentv.app.data.Country
import com.opentv.app.data.Genre
import com.opentv.app.data.Library
import com.opentv.app.data.Prefs
import com.opentv.app.data.StreamHealth
import com.opentv.app.data.StreamStatus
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

    /** Which channels do not work right now (a list downloaded from GitHub each time the app opens). */
    val health = StreamHealth(app, viewModelScope)
    private val stats = StatsReporter(app, prefs)

    /** Recording lives in the application (see OpenTvApplication) so it carries on when the app is closed. */
    val recorder: RecordingManager = (app as OpenTvApplication).recorder

    /** Clap to change channel: two claps = next channel, three = previous (same list as swiping). */
    val clap = ClapController(app, prefs, viewModelScope) { action ->
        playback.step(if (action == ClapAction.NEXT_CHANNEL) 1 else -1)
    }

    /** "Display and text size" from Settings. */
    var scaleChoice by mutableStateOf(ScaleChoice(ScaleRule.display(prefs.displaySize), ScaleRule.text(prefs.textScale)))
        private set

    fun updateScale(display: Float, text: Float) {
        val next = ScaleChoice(ScaleRule.display(display), ScaleRule.text(text))
        scaleChoice = next
        prefs.displaySize = next.display
        prefs.textScale = next.text
    }

    /** While a size slider is being moved: what the Countries page would look like (see SizeTrialOverlay). */
    var sizeTrial by mutableStateOf<SizeTrial?>(null)

    /** True while the app is on screen (between onStart and onStop); the microphone is used only then. */
    var appVisible by mutableStateOf(false); private set

    /** The opening video has played to its end (or could not be played): it is not shown again until the app is started anew. */
    var introFinished by mutableStateOf(false); private set

    fun finishIntro() {
        introFinished = true
    }

    fun onAppVisibleChanged(visible: Boolean) {
        appVisible = visible
        recorder.onScreen(visible)
        // The viewer may have switched "Display over other apps" on (or off) in Android's settings meanwhile.
        if (visible) {
            overlayGranted = floating.canDraw()
            leavingForOverlayPage = false
        }
    }

    // ---- the small floating window (see FloatingPlayer) -----------------------------------------------------
    private val floating = FloatingPlayer(
        app,
        prefs,
        playback.player,
        onOpen = { openFloatingTap() },
        onClose = { playback.stop() },
        onStep = { playback.step(it) },
    )

    /** The viewer's switch for the small window. */
    var floatingEnabled by mutableStateOf(prefs.floatingWindow); private set

    /** Android's "Display over other apps" is on for this app. */
    var overlayGranted by mutableStateOf(floating.canDraw()); private set
    private var overlayAsked by mutableStateOf(prefs.askedFloating)

    /** The small window is on screen now: the picture and sound go on when the app is left. */
    var floatingActive by mutableStateOf(false); private set

    private fun somethingPlays(): Boolean = playback.channel != null || playback.recording != null

    /**
     * The small window is (or is about to be) showing what plays, so the "now playing" bar is not needed. When the
     * small window is switched off or not allowed, that bar takes its job instead, so the viewer is never left with
     * a channel that plays and cannot be seen or stopped.
     */
    val smallWindowCoversPlayback: Boolean
        get() = floatingActive || (floatingEnabled && overlayGranted && somethingPlays() && !floatingFailed)

    /** Android refused to draw the small window although the permission reads as given: the "now playing" bar stands in. */
    var floatingFailed by mutableStateOf(false); private set

    /** The app is on its way to Android's "Display over other apps" page: what plays carries on when the viewer is back. */
    var leavingForOverlayPage = false

    private fun onBigPlayer(): Boolean = current is Screen.Player || current is Screen.RecordingPlayer
    private fun appBlocked(): Boolean = updater.shouldShow || updater.isChecking || updater.mustConnect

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
        leavingForOverlayPage = true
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
                leavingForOverlayPage = false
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
        if (!want) floatingFailed = false
        if (want) {
            if (floating.show(floatingTitle())) {
                floatingActive = true
                playback.keepAwakeInBackground(true)
                startFloatingService()
            } else {
                overlayGranted = floating.canDraw()
                floatingFailed = true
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

    fun setDarkTheme(dark: Boolean?) {
        darkOverride = dark
        prefs.darkTheme = dark
    }

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()

    // ---- what the app offers: four countries + the sports of the others, minus the channels that do not work ----
    private var catalog by mutableStateOf<List<CatalogEntry>>(emptyList())
    private var countryNames by mutableStateOf<Map<String, String>>(emptyMap())
    private var genreNames by mutableStateOf<Map<String, String>>(emptyMap())

    /** The channels to show: the offer without those on the dead list (a list that would hide nearly everything is ignored). */
    val offer: List<CatalogEntry> by derivedStateOf {
        val dead = health.dead
        CatalogFilter.visible(catalog, if (StreamStatus.isPlausible(dead, catalog.size)) dead else emptySet())
    }
    private val offerIds: Set<String> by derivedStateOf { offer.mapTo(HashSet()) { it.ref.id } }

    /** Bangladesh, India, USA and Pakistan with the number of channels that work. */
    val countries: List<Country> by derivedStateOf { CatalogFilter.countries(offer, countryNames) }

    /** The genres that have a working channel, biggest first. */
    val genres: List<Genre> by derivedStateOf { CatalogFilter.genres(offer, genreNames) }

    val otherSportsCount: Int by derivedStateOf { CatalogFilter.otherSportsCount(offer) }

    /** [list] (favorites, recent ...) without the channels that are not offered or do not work. */
    fun visible(list: List<ChannelRef>): List<ChannelRef> = if (!dataReady) list else CatalogFilter.keep(list, offerIds)

    // The Countries page's choices (the home screen sets them too); remembered between starts.
    var browseSource by mutableStateOf(BrowseSource.of(prefs.browseSource))
    var browseGenre by mutableStateOf(prefs.browseGenre)
    var browseOrder by mutableStateOf(ChannelOrder.of(prefs.browseOrder))

    /** The categories that have a working channel in [source], with how many there. */
    fun genresIn(source: BrowseSource): List<Genre> = CatalogFilter.genres(CatalogFilter.inSource(offer, source), genreNames)

    /** Open the Browse tab showing [source] (and [genre], null = every genre). */
    fun showBrowse(source: BrowseSource, genre: String? = null) {
        browseSource = source
        browseGenre = genre
        selectTab(Tab.BROWSE)
    }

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
        // "‹ ›" on the small window: only for a live channel (a saved recording has no other channels).
        viewModelScope.launch {
            snapshotFlow { FloatingRules.canChangeChannel(playback.channel != null, playback.recording != null) }
                .distinctUntilChanged()
                .collect { floating.offerChannelChange(it) }
        }
        // A newer release (or a missing update check) blocks the whole app: whatever plays, also in the small window, stops at once.
        viewModelScope.launch {
            snapshotFlow { updater.shouldShow || updater.mustConnect }
                .distinctUntilChanged()
                .collect { blocked -> if (blocked) playback.stop() }
        }
        viewModelScope.launch {
            snapshotFlow { Triple(browseSource.code, browseGenre, browseOrder.id) }
                .distinctUntilChanged()
                .collect { (source, genre, order) ->
                    prefs.browseSource = source
                    prefs.browseGenre = genre
                    prefs.browseOrder = order
                }
        }
        recorder.refresh()
        recorder.resume() // server recordings that are still running or still to be saved on the phone
        // Anonymous install statistics: at most once a day, silently, and only if the owner set them up.
        viewModelScope.launch { stats.reportIfDue() }
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) { repo.hasData() }
            if (present) {
                countryNames = repo.countries().associate { it.code to it.name }
                genreNames = repo.genres().associate { it.id to it.name }
                catalog = repo.catalog()
                dataReady = catalog.isNotEmpty()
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

    /** A tab of the bottom bar: the back stack becomes "Home, then the tab" (so Back from a tab goes Home). */
    fun selectTab(tab: Tab) {
        val target = NavTabs.stackFor(tab)
        if (stack.toList() == target) return
        stack.clear()
        stack.addAll(target)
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

    override fun onCleared() {
        FloatingHub.onCloseRequested = null
        applyFloating(false)
        clap.release()
        updater.release()
        health.release()
        playback.release()
    }
}
