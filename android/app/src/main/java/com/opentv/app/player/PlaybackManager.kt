@file:OptIn(UnstableApi::class)

package com.opentv.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import com.opentv.app.record.Recording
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

    /** Bytes downloaded for the picture since playback was last stopped (shown on the player). */
    val dataCounter = DataCounter()
    private val rateMeter = RateMeter()

    val player: ExoPlayer = run {
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
        val dataSources = DefaultDataSource.Factory(appContext, http).setTransferListener(dataCounter)
        // Keep loading until up to BUFFER_MS of video is stored (live TV can only be loaded up to the live
        // edge, so this matters most when playing a little behind it). The byte cap protects phone memory.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(BUFFER_MS, BUFFER_MS, 1_500, 3_000)
            .setTargetBufferBytes(BUFFER_MAX_BYTES)
            .build()
        ExoPlayer.Builder(appContext)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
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
    /** The channel asked for, while it is still being looked up ([channel] is still the one before). */
    var tuning by mutableStateOf<ChannelRef?>(null); private set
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

    /** Live data-usage readout. [dataBytes] counts the picture's traffic since playback was last stopped. */
    var showDataUsage by mutableStateOf(prefs.showDataUsage); private set
    var dataBytes by mutableLongStateOf(0L); private set
    var dataRateBps by mutableLongStateOf(0L); private set

    /** "Smooth playback": how many seconds behind live to play (0 = off). See [updateBufferCushion]. */
    var bufferCushionSec by mutableIntStateOf(prefs.bufferCushionSec); private set

    /** False while the phone has no network. Playback carries on from the buffer; see [bufferedMs]. */
    var isOnline by mutableStateOf(true); private set

    /** Video already downloaded ahead of the playhead; only tracked while offline (for the countdown). */
    var bufferedMs by mutableLongStateOf(0L); private set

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

    /** The cushion still has to be applied to the stream that was just loaded. */
    private var cushionPending = false

    /** After [reloadNow]: how far behind live to start again (-1 = not set: use the smooth-playback cushion). */
    private var resumeBackMs = -1L
    private var defaultNetwork: Network? = null
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            defaultNetwork = network
            updateOnline(true)
        }

        override fun onLost(network: Network) {
            // When the phone switches Wi-Fi <-> mobile data the old network may be reported lost after the
            // new one is available: only the network that is currently the default counts.
            if (network == defaultNetwork) {
                defaultNetwork = null
                updateOnline(false)
            }
        }
    }

    /**
     * A saved recording is playing instead of a live channel (then [channel] is null). Its position and length
     * come from the file; see [playRecording].
     */
    var recording by mutableStateOf<Recording?>(null); private set
    var filePositionMs by mutableLongStateOf(0L); private set
    var fileDurationMs by mutableLongStateOf(0L); private set
    var fileSeekable by mutableStateOf(true); private set

    /** The recording has played to its end (the controls then offer "play again"). */
    var ended by mutableStateOf(false); private set

    /** Address of the stream that is playing now (what the Record button saves); null if no live channel is tuned. */
    val currentStreamUrl: String? get() = channel?.streams?.getOrNull(sourceIndex)?.url

    /** True from the moment a channel or recording is requested until the user stops playback. */
    val hasSession: Boolean get() = channel != null || recording != null || isLoading || errorMessage != null

    init {
        applyVideoConstraints()
        isOnline = connectivity.activeNetwork != null
        try {
            // On the main thread, because it touches the player. Calls onAvailable at once if a network exists.
            connectivity.registerDefaultNetworkCallback(networkCallback, Handler(Looper.getMainLooper()))
        } catch (e: RuntimeException) {
            // Rare ("too many requests"): we simply never learn about network changes.
        }
        // The live window slides all the time, so refresh the rewind range (and the meters) twice a second.
        timeShiftJob = scope.launch {
            while (true) {
                applyCushion() // normally done on the first timeline; this is the fallback
                refreshTimeShift()
                refreshMeters()
                refreshFile()
                delay(TIME_SHIFT_REFRESH_MS)
            }
        }
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                ended = playbackState == Player.STATE_ENDED && recording != null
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

            override fun onTimelineChanged(timeline: Timeline, reason: Int) = applyCushion()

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
        leaveRecording()
        isLoading = true
        errorMessage = null
        tuning = ref
        tuneJob = scope.launch {
            val ch = repo.resolve(ref)
            if (ch == null || ch.streams.isEmpty()) {
                channel = ch
                tuning = null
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
        recording?.let { playRecording(it); return }
        val ch = channel ?: return
        start(ch)
    }

    fun stop() {
        tuneJob?.cancel()
        player.stop()
        player.clearMediaItems()
        leaveRecording()
        channel = null
        tuning = null
        isLoading = false
        isBuffering = false
        errorMessage = null
        videoWidth = 0
        videoHeight = 0
        cancelSleep()
        clearTimeShift()
        cushionPending = false
        dataCounter.reset()
        rateMeter.reset()
        dataBytes = 0L
        dataRateBps = 0L
        bufferedMs = 0L
    }

    private fun start(ch: Channel) {
        leaveRecording()
        channel = ch
        tuning = null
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
        resumeBackMs = -1L
        cushionPending = bufferCushionSec > 0
        player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
    }

    private fun handleError(error: PlaybackException) {
        if (recording != null) {
            // A file on this phone: nothing to retry on other sources.
            isLoading = false
            isBuffering = false
            errorMessage = "This recording could not be played. The file may be damaged."
            return
        }
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        val ch = channel ?: return
        if (!isOnline && error.errorCode in IO_ERROR_CODES) {
            // No connection: this stream is not at fault, so do not burn through the other sources or show
            // "offline or blocked". Wait; onNetworkBack() restarts playback.
            isLoading = true
            isBuffering = false
            errorMessage = null
            return
        }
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
        when {
            errorMessage != null -> retry()
            recording != null && player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0L) // played to the end: start again
                player.playWhenReady = true
            }
            else -> player.playWhenReady = !player.playWhenReady
        }
    }

    // ---- saved recordings ------------------------------------------------------------------------------
    /** Plays a saved recording from its start (replaces whatever is playing). */
    fun playRecording(rec: Recording) {
        tuneJob?.cancel()
        channel = null
        recording = rec
        ended = false
        isLoading = true
        isBuffering = false
        errorMessage = null
        videoWidth = 0
        videoHeight = 0
        videoHeights = emptyList()
        audioOptions = emptyList()
        captionOptions = emptyList()
        clearTimeShift()
        cushionPending = false
        filePositionMs = 0L
        fileDurationMs = rec.durationMs
        fileSeekable = true
        // The location is a file address (older recordings) or an item in the phone's Movies folder.
        player.setMediaItem(MediaItem.fromUri(Uri.parse(rec.location)))
        player.prepare()
        player.playWhenReady = true
    }

    /** Jump to [positionMs] in the playing recording. */
    fun seekRecording(positionMs: Long) {
        if (recording == null) return
        // Length unknown (0): do not squash every jump to the start.
        val target = positionMs.coerceIn(0L, if (fileDurationMs > 0L) fileDurationMs else Long.MAX_VALUE)
        player.seekTo(target)
        filePositionMs = target
    }

    /** Skip forward ([deltaMs] > 0) or back in the playing recording. */
    fun skipRecording(deltaMs: Long) = seekRecording(player.currentPosition + deltaMs)

    private fun leaveRecording() {
        recording = null
        ended = false
        filePositionMs = 0L
        fileDurationMs = 0L
    }

    private fun refreshFile() {
        val rec = recording ?: return
        filePositionMs = player.currentPosition.coerceAtLeast(0L)
        val d = player.duration
        // A file that is written by this app may not state its length (transport streams): use the noted one.
        fileDurationMs = if (d != C.TIME_UNSET && d > 0L) d else rec.durationMs
        fileSeekable = player.isCurrentMediaItemSeekable
    }

    fun pause() {
        player.playWhenReady = false
    }

    /**
     * Plays on with the screen off or another app on top (the small floating window): keeps the processor and the
     * network awake while it plays. Switched off again when the window goes.
     */
    fun keepAwakeInBackground(on: Boolean) {
        player.setWakeMode(if (on) C.WAKE_MODE_NETWORK else C.WAKE_MODE_NONE)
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
        // Until the playlist has been loaded the player shows a placeholder window whose numbers mean nothing.
        if (liveWindow.isPlaceholder) return null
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

    // ---- smooth playback: stay a little behind live, so a dropped connection does not stop the picture ----
    /** Called when the stream's live window first becomes known: start [bufferCushionSec] behind live. */
    private fun applyCushion() {
        if (!cushionPending) return
        val livePos = liveEdgePositionMs()
        if (livePos == null) {
            if (player.playbackState == Player.STATE_READY && !player.isCurrentMediaItemLive) cushionPending = false
            return
        }
        cushionPending = false
        val wanted = if (resumeBackMs >= 0L) resumeBackMs else bufferCushionSec * 1000L
        resumeBackMs = -1L
        val back = TimeShift.cushionBackMs(wanted, livePos)
        // Done before the first picture is shown, so there is no jump; if the stream keeps too little history, it plays at live.
        if (back > 0L) player.seekTo(TimeShift.seekPositionMs(livePos, back))
    }

    /** The viewer picked a new cushion in Settings: remember it and apply it to the current channel right away. */
    fun updateBufferCushion(seconds: Int) {
        bufferCushionSec = seconds
        prefs.bufferCushionSec = seconds
        val livePos = liveEdgePositionMs() ?: return
        seekBehindLive(TimeShift.cushionBackMs(seconds * 1000L, livePos))
    }

    // ---- network + data usage ----------------------------------------------------------------
    private fun updateOnline(value: Boolean) {
        if (isOnline == value) return
        isOnline = value
        if (value) onNetworkBack()
        else bufferedMs = player.totalBufferedDuration
    }

    /** The connection is back: if the player gave up while it was gone, start it again. */
    private fun onNetworkBack() {
        if (channel == null || player.playerError == null) return
        errorMessage = null
        isLoading = true
        retried = false
        player.prepare()
    }

    private fun refreshMeters() {
        val total = dataCounter.bytes
        dataBytes = total
        dataRateBps = rateMeter.update(total, SystemClock.elapsedRealtime())
        bufferedMs = if (!isOnline && channel != null) player.totalBufferedDuration else 0L
    }

    fun updateShowDataUsage(on: Boolean) {
        showDataUsage = on
        prefs.showDataUsage = on
    }

    // ---- quality / tracks / settings ----------------------------------------------------
    /** [height] 0 = Auto (the player steps up and down with the connection); anything else = exactly that quality. */
    fun updateQualityCap(height: Int) {
        val changed = qualityCap != height
        qualityCap = height
        prefs.qualityCap = height
        applyVideoConstraints()
        // The new quality shows right away, not after the minute or two of picture that is already stored.
        if (changed) reloadNow()
    }

    fun updateDataSaver(on: Boolean) {
        val changed = dataSaver != on
        dataSaver = on
        prefs.dataSaver = on
        applyVideoConstraints()
        if (changed) reloadNow()
    }

    /**
     * Auto (no fixed quality): only an upper limit, the player adapts below it. A fixed quality is pinned to exactly one
     * picture size ([pinVideoQuality]), so a weak connection makes the picture wait instead of dropping to a lower one.
     */
    private fun applyVideoConstraints() {
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setMaxVideoSize(Int.MAX_VALUE, heightLimit())
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()
        pinVideoQuality(player.currentTracks)
    }

    /** The tallest picture allowed: the fixed quality and/or the data saver's limit. */
    private fun heightLimit(): Int =
        listOfNotNull(qualityCap.takeIf { it > 0 }, DATA_SAVER_MAX_HEIGHT.takeIf { dataSaver }).minOrNull() ?: Int.MAX_VALUE

    /** With a fixed quality, holds the player on the matching picture size of [tracks] (nothing to do in Auto). */
    private fun pinVideoQuality(tracks: Tracks) {
        if (qualityCap <= 0) return
        val options = ArrayList<QualityPicker.Option>()
        tracks.groups.forEachIndexed { gi, g ->
            if (g.type != C.TRACK_TYPE_VIDEO || !g.isSupported) return@forEachIndexed
            for (ti in 0 until g.length) {
                if (!g.isTrackSupported(ti)) continue
                val f = g.getTrackFormat(ti)
                options.add(QualityPicker.Option(gi, ti, f.height, f.bitrate))
            }
        }
        val chosen = QualityPicker.pick(options, heightLimit()) ?: return
        val group = tracks.groups[chosen.group].mediaTrackGroup
        val override = TrackSelectionOverride(group, listOf(chosen.track))
        // Already pinned (this runs again after every track change): leave it, or the two would keep re-triggering.
        if (trackSelector.parameters.overrides[group] == override) return
        trackSelector.parameters = trackSelector.buildUponParameters()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .addOverride(override)
            .build()
    }

    /**
     * Loads the channel again, at the same place in the live window: the picture that is already stored (up to
     * [BUFFER_MS]) is thrown away, so a new quality shows at once instead of when the old picture runs out.
     */
    private fun reloadNow() {
        if (channel == null || recording != null || errorMessage != null) return
        val state = player.playbackState
        if (player.currentMediaItem == null || state == Player.STATE_IDLE || state == Player.STATE_ENDED) return
        val back = behindLiveMs
        val wasPlaying = player.playWhenReady
        loadSource()
        player.playWhenReady = wasPlaying // (loading starts playback: a paused channel stays paused)
        // Back to where the viewer was (right at live counts as live): the same cushion logic as at tuning moves it there.
        resumeBackMs = if (TimeShift.isLive(back)) 0L else back
        cushionPending = true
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
        pinVideoQuality(tracks)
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
        try {
            connectivity.unregisterNetworkCallback(networkCallback)
        } catch (e: RuntimeException) {
            // never registered
        }
        player.release()
    }

    private companion object {
        const val DATA_SAVER_MAX_HEIGHT = 480
        const val TIME_SHIFT_REFRESH_MS = 500L

        /** Video to keep stored ahead of the playhead (live TV is limited by the live edge), capped in bytes. */
        const val BUFFER_MS = 120_000
        const val BUFFER_MAX_BYTES = 64 * 1024 * 1024

        /** PlaybackException codes 2000..2999 are all I/O (network) problems. */
        val IO_ERROR_CODES = PlaybackException.ERROR_CODE_IO_UNSPECIFIED..2999
    }
}
