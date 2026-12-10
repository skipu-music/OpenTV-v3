@file:OptIn(UnstableApi::class)

package com.opentv.app.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.opentv.app.data.Channel
import com.opentv.app.data.ChannelRef
import com.opentv.app.data.ChannelRepository
import com.opentv.app.data.Library
import com.opentv.app.data.LogoCache
import com.opentv.app.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** One selectable audio or caption track shown in the settings panel. */
data class TrackOption(val label: String, val selected: Boolean)

/**
 * Owns the ExoPlayer and exposes its state as Compose state.
 *
 * - Plays a channel's streams in order; if one fails (after one retry) the next is tried.
 * - Keeps the channel list the user came from so next/previous step through it.
 * - Applies the quality cap / data saver through the track selector.
 */
class PlaybackManager(
    context: Context,
    private val prefs: Prefs,
    private val library: Library,
    private val repo: ChannelRepository,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    private val trackSelector = DefaultTrackSelector(appContext).apply {
        // Captions are opt-in from the settings panel.
        parameters = buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    val player: ExoPlayer = run {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 30_000, 1_500, 3_000)
            .build()
        ExoPlayer.Builder(appContext)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(appContext, http)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    // ---- observable state ------------------------------------------------------------
    var channel by mutableStateOf<Channel?>(null); private set
    var isLoading by mutableStateOf(false); private set
    var isBuffering by mutableStateOf(false); private set
    var playWhenReady by mutableStateOf(true); private set
    var errorMessage by mutableStateOf<String?>(null); private set

    var videoWidth by mutableIntStateOf(0); private set
    var videoHeight by mutableIntStateOf(0); private set
    var pixelRatio by mutableStateOf(1f); private set

    var videoHeights by mutableStateOf<List<Int>>(emptyList()); private set
    var audioOptions by mutableStateOf<List<TrackOption>>(emptyList()); private set
    var captionOptions by mutableStateOf<List<TrackOption>>(emptyList()); private set
    var captionsOn by mutableStateOf(false); private set

    var scaleMode by mutableStateOf(prefs.scaleMode); private set
    var qualityCap by mutableIntStateOf(prefs.qualityCap); private set
    var dataSaver by mutableStateOf(prefs.dataSaver); private set
    var sleepMinutes by mutableIntStateOf(0); private set

    /**
     * Rewind live TV: how far back from live the viewer can go (at most two minutes, less if the stream's
     * server keeps less history); 0 = not a live stream or too little history, so no seek bar is shown.
     */
    var timeShiftMs by mutableLongStateOf(0L); private set

    /** How far behind live playback is right now (0 = live). */
    var behindLiveMs by mutableLongStateOf(0L); private set

    /** Channels that next/previous step through (the list the user opened the channel from). */
    var playlist by mutableStateOf<List<ChannelRef>>(emptyList()); private set

    /** Name of that list ("India", "Favorites", ...), shown above the channel list in the player. */
    var playlistTitle by mutableStateOf(""); private set
    private var sourceIndex = 0
    private var retried = false
    private var tuneJob: Job? = null
    private var sleepJob: Job? = null
    private var timeShiftJob: Job? = null
    private val liveWindow = Timeline.Window()

    /** True from the moment a channel is requested until the user stops playback. */
    val hasSession: Boolean get() = channel != null || isLoading || errorMessage != null

    init {
        applyVideoConstraints()
        // The live window slides all the time, so refresh the rewind range twice a second.
        timeShiftJob = scope.launch {
            while (true) {
                refreshTimeShift()
                delay(TIME_SHIFT_REFRESH_MS)
            }
        }
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    isLoading = false
                    errorMessage = null
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                this@PlaybackManager.playWhenReady = playWhenReady
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
                pixelRatio = if (videoSize.pixelWidthHeightRatio > 0f) videoSize.pixelWidthHeightRatio else 1f
            }

            override fun onTracksChanged(tracks: Tracks) = readTracks(tracks)

            override fun onPlayerError(error: PlaybackException) = handleError(error)
        })
    }

    // ---- tuning ----------------------------------------------------------------------
    /** Start [ref]. [list] (named [title]) becomes the next/previous playlist when non-empty. */
    fun play(ref: ChannelRef, list: List<ChannelRef> = emptyList(), title: String? = null) {
        if (list.isNotEmpty()) {
            playlist = list
            playlistTitle = title ?: ""
        }
        if (ref.id == channel?.id && errorMessage == null) {
            player.playWhenReady = true // already tuned, just resume
            return
        }
        tuneJob?.cancel()
        isLoading = true
        errorMessage = null
        tuneJob = scope.launch {
            val ch = repo.resolve(ref)
            if (ch == null || ch.streams.isEmpty()) {
                channel = ch
                isLoading = false
                errorMessage = "No playable stream for this channel."
            } else {
                start(ch)
            }
        }
    }

    fun step(delta: Int) {
        val list = playlist
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.id == channel?.id }
        val next = list[((if (i < 0) 0 else i) + delta + list.size) % list.size]
        play(next)
    }

    fun retry() {
        val ch = channel ?: return
        start(ch)
    }

    fun stop() {
        tuneJob?.cancel()
        player.stop()
        player.clearMediaItems()
        channel = null
        isLoading = false
        isBuffering = false
        errorMessage = null
        videoWidth = 0
        videoHeight = 0
        cancelSleep()
        clearTimeShift()
    }

    private fun start(ch: Channel) {
        channel = ch
        sourceIndex = 0
        retried = false
        isLoading = true
        errorMessage = null
        videoWidth = 0
        videoHeight = 0
        videoHeights = emptyList()
        audioOptions = emptyList()
        captionOptions = emptyList()
        library.addRecent(ch.toRef())
        // Keep this channel's logo for offline use. Only channels that are really played are stored.
        if (!dataSaver) LogoCache.pin(appContext, ch.logo)
        loadSource()
    }

    private fun loadSource() {
        val ch = channel ?: return
        val url = ch.streams[sourceIndex].url
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (!url.contains(".mpd", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8) }
            // No automatic speed-up to catch up with live: after the viewer rewinds, playback must stay where they put it.
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setMinPlaybackSpeed(1f)
                    .setMaxPlaybackSpeed(1f)
                    .build()
            )
            .build()
        clearTimeShift()
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
    }

    private fun handleError(error: PlaybackException) {
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        val ch = channel ?: return
        when {
            !retried -> { // one retry on the same source: most failures are transient
                retried = true
                player.prepare()
            }
            sourceIndex + 1 < ch.streams.size -> {
                sourceIndex++
                retried = false
                loadSource()
            }
            else -> {
                isLoading = false
                isBuffering = false
                errorMessage = "This stream is offline or blocked. Try another channel."
            }
        }
    }

    // ---- scaling (the aspect-ratio toggle) --------------------------------------------
    /** Advance to the next scaling mode, remember it, and return it. */
    fun cycleScaleMode(): ScaleMode {
        val next = scaleMode.next()
        scaleMode = next
        prefs.scaleMode = next
        return next
    }

    // ---- playback controls ------------------------------------------------------------
    fun togglePlay() {
        if (errorMessage != null) retry() else player.playWhenReady = !player.playWhenReady
    }

    fun pause() {
        player.playWhenReady = false
    }

    // ---- rewind live TV (time shift) ----------------------------------------------------
    /** Jump to [backMs] behind live; 0 (or close to it) goes back to live. */
    fun seekBehindLive(backMs: Long) {
        val livePos = liveEdgePositionMs() ?: return
        if (TimeShift.isLive(backMs)) {
            player.seekToDefaultPosition()
        } else {
            player.seekTo(TimeShift.seekPositionMs(livePos, backMs))
        }
        refreshTimeShift()
    }

    fun goLive() = seekBehindLive(0L)

    /** Position that counts as "live" inside the current live window, or null if this is not a live stream. */
    private fun liveEdgePositionMs(): Long? {
        val p = player
        val timeline = p.currentTimeline
        if (timeline.isEmpty || !p.isCurrentMediaItemLive || p.playbackState == Player.STATE_IDLE) return null
        timeline.getWindow(p.currentMediaItemIndex, liveWindow)
        val pos = liveWindow.defaultPositionMs
        return if (pos == C.TIME_UNSET) null else pos
    }

    private fun refreshTimeShift() {
        val livePos = liveEdgePositionMs()
        if (livePos == null) {
            clearTimeShift()
            return
        }
        timeShiftMs = TimeShift.availableBackMs(livePos)
        behindLiveMs = TimeShift.behindMs(livePos, player.currentPosition)
    }

    private fun clearTimeShift() {
        timeShiftMs = 0L
        behindLiveMs = 0L
    }

    // ---- quality / tracks / settings ----------------------------------------------------
    fun updateQualityCap(height: Int) {
        qualityCap = height
        prefs.qualityCap = height
        applyVideoConstraints()
    }

    fun updateDataSaver(on: Boolean) {
        dataSaver = on
        prefs.dataSaver = on
        applyVideoConstraints()
    }

    private fun applyVideoConstraints() {
        val cap = listOfNotNull(qualityCap.takeIf { it > 0 }, DATA_SAVER_MAX_HEIGHT.takeIf { dataSaver })
            .minOrNull() ?: Int.MAX_VALUE
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setMaxVideoSize(Int.MAX_VALUE, cap)
            .build()
    }

    fun selectAudio(index: Int?) = selectTrack(C.TRACK_TYPE_AUDIO, index)

    fun selectCaption(index: Int?) {
        selectTrack(C.TRACK_TYPE_TEXT, index)
        captionsOn = index != null
    }

    private fun groupsOf(type: Int): List<Tracks.Group> =
        player.currentTracks.groups.filter { it.type == type && it.isSupported }

    /** [index] null = automatic (audio) / off (captions). */
    private fun selectTrack(type: Int, index: Int?) {
        val groups = groupsOf(type)
        val params = trackSelector.buildUponParameters().clearOverridesOfType(type)
        if (index != null && index in groups.indices) {
            params.addOverride(TrackSelectionOverride(groups[index].mediaTrackGroup, 0))
        }
        params.setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && index == null)
        trackSelector.parameters = params.build()
    }

    private fun readTracks(tracks: Tracks) {
        val heights = sortedSetOf<Int>()
        tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.forEach { g ->
            for (i in 0 until g.length) g.getTrackFormat(i).height.takeIf { it > 0 }?.let(heights::add)
        }
        videoHeights = heights.sortedDescending()
        audioOptions = optionsOf(tracks, C.TRACK_TYPE_AUDIO)
        captionOptions = optionsOf(tracks, C.TRACK_TYPE_TEXT)
    }

    private fun optionsOf(tracks: Tracks, type: Int): List<TrackOption> =
        tracks.groups.filter { it.type == type && it.isSupported }.mapIndexed { i, g ->
            val f = g.getTrackFormat(0)
            val name = f.label
                ?: f.language?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
                ?: "Track ${i + 1}"
            TrackOption(name, g.isSelected)
        }

    // ---- sleep timer --------------------------------------------------------------------
    fun setSleepTimer(minutes: Int, onFire: () -> Unit = {}) {
        sleepJob?.cancel()
        sleepMinutes = minutes
        if (minutes > 0) {
            sleepJob = scope.launch {
                delay(minutes * 60_000L)
                player.playWhenReady = false
                sleepMinutes = 0
                onFire()
            }
        }
    }

    private fun cancelSleep() {
        sleepJob?.cancel()
        sleepMinutes = 0
    }

    fun release() {
        tuneJob?.cancel()
        sleepJob?.cancel()
        timeShiftJob?.cancel()
        player.release()
    }

    private companion object {
        const val DATA_SAVER_MAX_HEIGHT = 480
        const val TIME_SHIFT_REFRESH_MS = 500L
    }
}
