package com.opentv.app.record

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.opentv.app.data.Channel
import com.opentv.app.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Records channels (see [StreamRecorder]) and keeps the list of saved recordings.
 *
 * One recording runs at a time. It lives in the app process, not in a screen: it carries on in the background
 * (a foreground service shows the "Recording..." notification), while the picture is shown inline, full screen
 * or in a floating window, and while the viewer switches to other channels.
 */
class RecordingManager(context: Context) {
    private val app = context.applicationContext
    private val prefs = Prefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Kept out of Android's backups (they would be far too big for one). */
    val store = RecordingStore(File(app.noBackupFilesDir, "recordings"))

    /** The channel being recorded right now (null = nothing is being recorded). */
    class Live(val channelId: String, val channelName: String)

    var current by mutableStateOf<Live?>(null); private set
    var bytes by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set

    /** The saved recordings, newest first; refreshed by [refresh]. */
    var recordings by mutableStateOf<List<Recording>>(emptyList()); private set

    /** What happened last ("Recording saved"); shown once by the screen, then cleared with [consumeNotice]. */
    var notice by mutableStateOf<String?>(null); private set

    var quality by mutableStateOf(RecordQuality.values()[prefs.recordQuality]); private set

    private class Request(val channel: Channel, val url: String, val playingHeight: Int, val behindLiveMs: Long)

    private var pending: Request? = null
    private var noticeAt = 0L
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var stopRequested = false

    @Volatile
    private var fetcher: HttpFetcher? = null

    @Volatile
    private var activeId: String? = null

    fun isRecording(channelId: String): Boolean = current?.channelId == channelId

    /**
     * Starts recording [channel] from [url] (the stream that is playing). [playingHeight] picks the same picture
     * quality, [behindLiveMs] starts the recording at the picture the viewer sees. If another channel is being
     * recorded it is stopped (and saved) first.
     */
    fun start(channel: Channel, url: String, playingHeight: Int, behindLiveMs: Long) {
        val request = Request(channel, url, playingHeight, behindLiveMs)
        if (current != null) {
            pending = request
            stopCurrent()
        } else {
            launch(request)
        }
    }

    /** Stops the recording (and cancels a recording of another channel that was waiting to start); what was recorded is kept. */
    fun stop() {
        pending = null
        stopCurrent()
    }

    private fun stopCurrent() {
        stopRequested = true
        fetcher?.abort()
    }

    fun updateQuality(value: RecordQuality) {
        quality = value
        prefs.recordQuality = value.ordinal
    }

    /** Takes the pending message (null if there is none, or it is old news): each message is shown once. */
    fun consumeNotice(): String? {
        val text = notice
        notice = null
        return if (text != null && SystemClock.elapsedRealtime() - noticeAt < NOTICE_FRESH_MS) text else null
    }

    /**
     * Android 13+ shows the "Recording..." notification (and its Stop button) only with a permission.
     * It is asked for once, before the first recording; recording works either way.
     */
    fun shouldAskNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || prefs.askedNotifications) return false
        return ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    }

    fun markNotificationPermissionAsked() {
        prefs.askedNotifications = true
    }

    /** Reads the list of recordings again (in the background). */
    fun refresh() {
        val active = activeId
        scope.launch { recordings = withContext(Dispatchers.IO) { store.list(active) } }
    }

    fun delete(rec: Recording) {
        if (rec.id == activeId) return
        scope.launch {
            withContext(Dispatchers.IO) { store.delete(rec.id) }
            recordings = withContext(Dispatchers.IO) { store.list(activeId) }
        }
    }

    // ---- running a recording ------------------------------------------------------------------------------
    private fun launch(r: Request) {
        stopRequested = false
        current = Live(r.channel.id, r.channel.name)
        bytes = 0L
        durationMs = 0L
        activeId = null
        acquireWakeLock()
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordingService::class.java))
        } catch (e: RuntimeException) {
            // Not allowed right now: the recording still runs, it just may not survive in the background.
        }
        job = scope.launch {
            val (saved, outcome) = withContext(Dispatchers.IO) { runRecording(r) }
            finished(saved, outcome)
        }
    }

    /** On a background thread: blocks until the recording is over. Returns whether any video was kept, and how it ended. */
    private fun runRecording(r: Request): Pair<Boolean, RecordOutcome> {
        val http = HttpFetcher(null, readTimeoutMs = READ_TIMEOUT_MS)
        fetcher = http
        var created: Recording? = null
        var lastBytes = 0L
        var lastDuration = 0L
        var lastSaved = SystemClock.elapsedRealtime()
        val recorder = StreamRecorder(http, RealClock, { store.freeBytes() }, { stopRequested })
        val options = RecordOptions(
            quality = quality,
            playingHeight = r.playingHeight,
            behindLiveMs = r.behindLiveMs,
            maxDurationMs = MAX_RECORDING_MS,
        )
        val outcome = try {
            recorder.record(
                r.url,
                options,
                RecordingSink { ext ->
                    val rec = store.create(r.channel.id, r.channel.cc, r.channel.name, r.channel.logo, ext, System.currentTimeMillis())
                    created = rec
                    activeId = rec.id
                    main.post { refresh() }
                    FileOutputStream(rec.file)
                },
                RecordListener { b, d ->
                    lastBytes = b
                    lastDuration = d
                    main.post {
                        bytes = b
                        durationMs = d
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSaved > SAVE_EVERY_MS) {
                        lastSaved = now
                        created?.let {
                            try {
                                store.update(it, d, b)
                            } catch (e: IOException) {
                                // the notes are only a convenience; the video file is what matters
                            }
                        }
                    }
                },
            )
        } catch (e: Exception) {
            // A bug here must never take the app down, and must not lose what was already saved.
            val c = created
            RecordOutcome(StopReason.ERROR, c?.file?.length() ?: 0L, lastDuration, e.message, c?.file?.extension)
        } catch (e: OutOfMemoryError) {
            val c = created
            RecordOutcome(StopReason.ERROR, c?.file?.length() ?: 0L, lastDuration, "Out of memory", c?.file?.extension)
        }
        fetcher = null
        // Close the entry on this background thread too (a recording without any video is removed here).
        var saved = false
        val entry = created
        if (entry != null) {
            saved = outcome.bytes > 0L
            try {
                store.finish(entry, outcome.durationMs, outcome.bytes, outcome.reason)
            } catch (e: IOException) {
                // the video file is there; the list will show it as "cut short"
            }
        }
        return saved to outcome
    }

    /** Back on the main thread. */
    private fun finished(saved: Boolean, outcome: RecordOutcome) {
        val name = current?.channelName ?: ""
        current = null
        bytes = 0L
        durationMs = 0L
        activeId = null
        releaseWakeLock()
        refresh()
        val message = RecordingMessages.forOutcome(outcome.reason, saved, outcome.detail, name)
        noticeAt = SystemClock.elapsedRealtime()
        notice = message
        if (outcome.reason != StopReason.USER) RecordingNotifications.finished(app, name, message)
        val next = pending
        pending = null
        if (next != null) launch(next)
    }

    // ---- keep the phone awake while recording ---------------------------------------------------------------
    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        releaseWakeLock()
        try {
            val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenTV:recording").apply {
                setReferenceCounted(false)
                acquire(MAX_RECORDING_MS + 10 * 60_000L)
            }
        } catch (e: RuntimeException) {
            wakeLock = null
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (e: RuntimeException) {
            // already released
        }
        wakeLock = null
    }

    companion object {
        /** Android 15 ends a "data sync" service after 6 hours; stop a little before that. */
        const val MAX_RECORDING_MS = 5 * 3_600_000L + 30 * 60_000L
        private const val READ_TIMEOUT_MS = 10_000
        private const val SAVE_EVERY_MS = 15_000L
        private const val NOTICE_FRESH_MS = 60_000L
    }
}
