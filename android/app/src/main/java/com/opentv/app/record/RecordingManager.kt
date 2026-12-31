package com.opentv.app.record

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.opentv.app.BuildConfig
import com.opentv.app.cloud.CloudProblem
import com.opentv.app.cloud.CloudResult
import com.opentv.app.cloud.CloudServer
import com.opentv.app.cloud.CloudSetup
import com.opentv.app.cloud.CloudStep
import com.opentv.app.cloud.CloudflareApi
import com.opentv.app.cloud.ReadyWatch
import com.opentv.app.cloud.ServerBundle
import com.opentv.app.cloud.TokenVault
import com.opentv.app.data.Channel
import com.opentv.app.data.Prefs
import com.opentv.app.player.DataUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.TimeZone

/** Where a recording is made. */
enum class RecordMode {
    /** On this phone: the phone downloads the channel itself (needs internet the whole time). */
    LOCAL,

    /** On the recorder server: it carries on even when the phone has no internet; the phone fetches the file later. */
    SERVER,
}

/** A recording being brought from the server to the phone. */
class DownloadInfo(val jobId: String, val name: String, val bytes: Long, val total: Long)

/**
 * Records channels (see [StreamRecorder] for local recording, [ServerWorker] for the server) and keeps the list of
 * saved recordings. Recordings are saved in the phone's own storage, not inside the app (see PhoneStorage.kt).
 *
 * Up to two recordings run at the same time (any mix of "on this phone" and "on the server", see [RecordSlots]).
 * Each lives in the app process, not in a screen: it carries on in the background (a foreground service shows the
 * notification), whatever the player is doing (playing, paused, stopped, another channel, app closed to the
 * background).
 */
class RecordingManager(context: Context) {
    private val app = context.applicationContext
    private val prefs = Prefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val appFiles = File(app.noBackupFilesDir, "recordings")

    /** New recordings go to the phone's Movies folder (Android 10+); older recordings stay where they are. */
    val store = RecordingStore(
        appFiles,
        RoutingBackend(
            if (Build.VERSION.SDK_INT >= 29) MediaStoreBackend(app)
            else FileBackend(app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: appFiles),
            listOf(FileBackend(appFiles)),
        ),
    )

    /** A channel being recorded right now, and what the screens show about it. */
    class Live(val channelId: String, val channelName: String, val mode: RecordMode, val plan: RecordPlan = RecordPlan.NONE) {
        var bytes by mutableLongStateOf(0L); internal set

        /** Length of the video that was kept (breaks and pauses are not in it). */
        var durationMs by mutableLongStateOf(0L); internal set

        /** Where the recording is on its own clock: the kept video plus what was left out. The stop time counts on it. */
        var timelineMs by mutableLongStateOf(0L); internal set

        /** The viewer pressed Pause (it stays so until they press Resume). */
        var paused by mutableStateOf(false); internal set

        /** Nothing is being kept right now: paused, or inside one of the breaks. */
        var skipping by mutableStateOf(false); internal set

        /** False once it is known that this recording cannot be paused or have breaks (a channel kind, an older server). */
        var pausable by mutableStateOf(true); internal set

        /** For a server recording: what is going on ("Phone offline: the server keeps recording ..."). */
        var serverStatus by mutableStateOf<String?>(null); internal set

        /** The same in short, for the small "REC" pill. */
        var serverPhase by mutableStateOf<ServerPhase?>(null); internal set

        /** For a server recording: how much of it is already on this phone (it is fetched while the server records). */
        var phoneBytes by mutableLongStateOf(0L); internal set

        /** For a server recording: the Wi-Fi only setting is holding the download back right now. */
        var waitingForWifi by mutableStateOf(false); internal set

        /** Stop was pressed: what was recorded is being saved. */
        var stopping by mutableStateOf(false); internal set

        /** The second line of the notification and the recording lists: server news, paused / break, time to stop. */
        fun statusNote(): String? =
            listOfNotNull(
                serverStatus,
                if (mode == RecordMode.SERVER && phoneBytes > 0L) "On your phone: ${DataUsage.format(phoneBytes)}" else null,
                if (waitingForWifi) "Download waits for Wi-Fi" else null,
                RecordPlanForm.liveNote(plan, paused, skipping, timelineMs),
            ).joinToString(" · ").ifEmpty { null }
    }

    /** The recordings running right now (empty = nothing is being recorded), oldest first. */
    var lives by mutableStateOf<List<Live>>(emptyList()); private set

    /** Set while a recording is being brought from the server to the phone. */
    var downloading by mutableStateOf<DownloadInfo?>(null); private set

    /** The saved recordings, newest first; refreshed by [refresh]. */
    var recordings by mutableStateOf<List<Recording>>(emptyList()); private set

    /** What happened last ("Recording saved"); shown once by the screen, then cleared with [consumeNotice]. */
    var notice by mutableStateOf<String?>(null); private set

    var quality by mutableStateOf(RecordQuality.values()[prefs.recordQuality]); private set

    /** The recorder server's address was built into this app (recorder-url.txt). */
    private val sharedServer: Boolean = BuildConfig.RECORDER_URL.isNotEmpty()
    private var hasSharedCode by mutableStateOf(!prefs.serverCode.isNullOrEmpty())

    /** The viewer's own server in their Cloudflare account; used instead of the shared one while it is there. */
    var ownServer by mutableStateOf(CloudServer.fromJson(prefs.cloudServer)); private set

    /** Set while the viewer's own server is being installed. */
    var cloudStep by mutableStateOf<CloudStep?>(null); private set

    /** What did not work, the last time the viewer tried to connect. */
    var cloudProblem by mutableStateOf<String?>(null); private set

    /** The own server was installed but has not answered yet (a new address can take some minutes). */
    val cloudStarting: Boolean get() = ownServer?.ready == false

    /** The app is looking, now and then, whether the new server answers. */
    var cloudChecking by mutableStateOf(false); private set

    private val vault = TokenVault(app)
    private var cloudUpdate: Job? = null
    private var readyWatch: Job? = null

    /** There is a server to record on (the viewer's own, or the one built into the app). */
    val serverConfigured: Boolean get() = ownServer != null || sharedServer

    val hasServerCode: Boolean get() = ownServer != null || (sharedServer && hasSharedCode)

    private val lock = Any()
    private var pendingList: List<PendingJob> = PendingJobs.decode(prefs.serverJobs)

    /** Recordings made on the server that are not on the phone yet. */
    var serverJobs by mutableStateOf(pendingList); private set

    /** The daily recordings the server makes by itself, as it last reported them; null until asked. */
    var schedules by mutableStateOf<List<ServerSchedule>?>(null); private set

    private var scheduledChannels = ScheduledChannels.decode(prefs.scheduledChannels)
    private var watching: Job? = null

    /** The setting "download on Wi-Fi only" (only about the download while the server records). */
    var wifiOnlyDownload by mutableStateOf(prefs.wifiOnlyDownload); private set

    /** Job ids whose download the viewer paused. Forgotten when the job leaves the list. */
    var pausedDownloads by mutableStateOf(prefs.pausedDownloads); private set

    @Volatile private var wifiCheckedAt = 0L
    @Volatile private var wifiSeen = false

    private class Request(
        val mode: RecordMode,
        val channelId: String,
        val countryCode: String,
        val channelName: String,
        val logo: String,
        val url: String,
        val playingHeight: Int,
        val behindLiveMs: Long,
        /** A job that is still running on the server (the app was closed and opened again). */
        val adopt: ServerJob? = null,
        val startedAtMs: Long = System.currentTimeMillis(),
        /** The viewer's timer: when to stop and which stretches to leave out. */
        val plan: RecordPlan = RecordPlan.NONE,
    )

    /** One recording that runs: what the screens see ([live]) and what only the recorder needs. */
    private inner class Session(val request: Request, val live: Live) {
        @Volatile var stopRequested = false

        /** The viewer wants the recording paused (the recorder, or the server, leaves out what comes by). */
        @Volatile var pausedWanted = false

        @Volatile var fetcher: HttpFetcher? = null

        /** Id of the file being written (a recording on this phone). */
        @Volatile var activeId: String? = null

        /** Id of the server job the recording belongs to. */
        @Volatile var liveJobId: String? = null
        val awake = Awake("OpenTV:recording")
    }

    /** Written on the main thread only, read from anywhere. */
    @Volatile
    private var sessions: List<Session> = emptyList()

    /** Server jobs the app is about to take over as live recordings (the sync loop must leave them alone). */
    private val adopting: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The next recording, waiting for one of the two running ones to finish saving. */
    private var pending: Request? = null
    private var noticeAt = 0L
    private var syncJob: Job? = null
    private val downloadAwake = Awake("OpenTV:download")
    private val discarded = Collections.synchronizedSet(HashSet<String>())
    private val nextTry = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var lastProgressPost = 0L

    private fun replaceSessions(next: List<Session>) {
        sessions = next
        lives = next.map { it.live }
    }

    private fun slots(): List<Slot> = sessions.map { Slot(it.request.channelId, it.live.stopping) }

    private fun liveJobIds(): Set<String> = sessions.mapNotNullTo(HashSet()) { it.liveJobId } + adopting

    /** True while [channelId] is being recorded (also while it saves what it has after Stop). */
    fun isRecording(channelId: String): Boolean = lives.any { it.channelId == channelId }

    /** The running recording that writes the file [recordingId] (a recording on this phone). */
    fun liveOfRecording(recordingId: String): Live? =
        // (reading [lives] tells a screen that asks when the list changes)
        if (lives.isEmpty()) null else sessions.firstOrNull { it.activeId == recordingId }?.live

    /** The running recording that belongs to the server recording [job]. */
    fun liveOfJob(job: PendingJob): Live? =
        if (lives.isEmpty()) null else sessions.firstOrNull { it.liveJobId == job.id }?.live

    /** What would happen if [channelId] was started now ([StartResult.STARTED] = it would run right away). */
    fun canStart(channelId: String): StartResult = RecordSlots.decide(slots(), channelId)

    /**
     * Starts recording [channel] from [url] (the stream that is playing). [playingHeight] picks the same picture
     * quality, [behindLiveMs] starts a local recording at the picture the viewer sees. Two recordings may run at
     * once; a third is refused ([StartResult.FULL]) and the viewer has to stop one first.
     */
    fun start(
        channel: Channel,
        url: String,
        playingHeight: Int,
        behindLiveMs: Long,
        mode: RecordMode = RecordMode.LOCAL,
        plan: RecordPlan = RecordPlan.NONE,
    ): StartResult {
        if (mode == RecordMode.SERVER && !(serverConfigured && hasServerCode)) return StartResult.NOT_READY
        val result = canStart(channel.id)
        val request = Request(mode, channel.id, channel.cc, channel.name, channel.logo, url, playingHeight, behindLiveMs, plan = plan)
        when (result) {
            StartResult.STARTED -> launch(request)
            StartResult.QUEUED -> pending = request
            else -> {}
        }
        return result
    }

    /** Stops every recording (and cancels one that was waiting to start); what was recorded is kept. */
    fun stop() {
        pending = null
        sessions.forEach { stopSession(it) }
    }

    /** Stops the recording of [channelId] (and cancels one of it that was waiting to start); what was recorded is kept. */
    fun stop(channelId: String) {
        if (pending?.channelId == channelId) pending = null
        sessions.filter { it.request.channelId == channelId }.forEach { stopSession(it) }
    }

    /** Pauses or resumes the recording of [channelId]: while paused nothing is kept, and the stop time keeps counting. */
    fun setPaused(channelId: String, paused: Boolean) {
        sessions.filter { it.request.channelId == channelId && !it.live.stopping && it.live.pausable }.forEach {
            it.pausedWanted = paused
            it.live.paused = paused
        }
    }

    private fun stopSession(s: Session) {
        s.stopRequested = true
        s.live.stopping = true
        s.fetcher?.abort()
    }

    fun updateWifiOnlyDownload(on: Boolean) {
        wifiOnlyDownload = on
        prefs.wifiOnlyDownload = on
        if (!on) lives.forEach { it.waitingForWifi = false }
    }

    /** Pause or resume bringing a running server recording to the phone. The recording itself is not touched. */
    fun setDownloadPaused(jobId: String, paused: Boolean) {
        pausedDownloads = if (paused) pausedDownloads + jobId else pausedDownloads - jobId
        prefs.pausedDownloads = pausedDownloads
    }

    private fun downloadBlock(jobId: String): DownloadBlock? =
        LiveDownloadRule.block(jobId in pausedDownloads, wifiOnlyDownload) { onWifi() }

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

    private fun postNotice(text: String) {
        main.post { addNotice(text) }
    }

    /** Main thread. Two recordings that end together both get their say. */
    private fun addNotice(text: String) {
        val old = notice
        val fresh = old != null && SystemClock.elapsedRealtime() - noticeAt < NOTICE_FRESH_MS
        notice = if (fresh && old != text) old + "\n" + text else text
        noticeAt = SystemClock.elapsedRealtime()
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
        val active = sessions.mapNotNullTo(HashSet()) { it.activeId }
        // A server recording that is being brought over is still in progress (not "cut off", not for the gallery yet).
        snapshot().filter { !it.dead }.mapNotNullTo(active) { it.recId }
        scope.launch {
            val all = withContext(Dispatchers.IO) { store.list(active) }
            // A recording that is still being downloaded from the server is shown with the server jobs, not here.
            val partial = snapshot().mapNotNull { it.recId }.toSet()
            recordings = all.filter { it.id !in partial }
        }
    }

    fun delete(rec: Recording) {
        if (sessions.any { it.activeId == rec.id }) return
        scope.launch {
            withContext(Dispatchers.IO) { store.delete(rec.id) }
            refresh()
        }
    }

    /** Picks up unfinished business after the app was opened: server recordings still running or to be downloaded. */
    fun resume() {
        startSync()
        checkServer()
        updateOwnServer()
    }

    // ---- the viewer's own server (their Cloudflare account) ---------------------------------------------------
    /** Why the server cannot be changed right now (a recording would be left behind on it), or null. */
    fun serverChangeBlock(): String? = when {
        sessions.any { it.request.mode == RecordMode.SERVER } || pending?.mode == RecordMode.SERVER ->
            "Stop the server recording first"
        serverJobs.any { !it.dead } -> "First let your server recordings be saved to this phone (or delete them)"
        else -> null
    }

    /** Installs the server with [token] into the viewer's account and records there from then on. */
    fun connectCloud(token: String) {
        if (cloudStep != null) return
        // Running it again for the account in use changes nothing about where the recordings are.
        val blocked = if (ownServer == null) serverChangeBlock() else null
        if (blocked != null) {
            cloudProblem = blocked
            return
        }
        cloudProblem = null
        cloudStep = CloudStep.TOKEN
        val before = ownServer
        cloudUpdate?.cancel()
        scope.launch {
            var problem: String? = null
            val result = withContext(Dispatchers.IO) {
                try {
                    installServer(token, before?.accountId) { step -> main.post { if (cloudStep != null) cloudStep = step } }
                        .also { vault.save(token) }
                } catch (e: Exception) {
                    problem = if (e is CloudProblem || e is IllegalStateException) e.message else "Could not install the server: ${e.message}"
                    null
                }
            }
            cloudStep = null
            if (result == null) {
                cloudProblem = problem
                return@launch
            }
            // A token of another account would leave the recordings of the present one behind.
            val moved = before != null && before.url != result.server.url
            val stop = if (moved) serverChangeBlock() else null
            if (stop != null) {
                cloudProblem = "That token is for another account. $stop"
                return@launch
            }
            useOwnServer(result.server)
            watchServer(result.newAddress)
        }
    }

    /** Looks at a server that has not answered yet, unless that is going on already. */
    fun checkServer() {
        if (readyWatch?.isActive != true) watchServer(newAddress = false)
    }

    private fun watchServer(newAddress: Boolean) {
        stopWatchingServer()
        val server = ownServer?.takeIf { !it.ready } ?: return
        cloudChecking = true
        readyWatch = scope.launch {
            val watch = ReadyWatch(newAddress)
            var next = ReadyWatch.Next.AGAIN
            while (next == ReadyWatch.Next.AGAIN) {
                delay(watch.pauseMs())
                val error = withContext(Dispatchers.IO) {
                    try {
                        ServerClient(server.url, server.code).check()
                        null
                    } catch (e: Exception) {
                        e
                    }
                }
                next = watch.looked(error)
            }
            cloudChecking = false
            if (ownServer?.url != server.url) return@launch
            if (next == ReadyWatch.Next.READY) {
                val ready = server.withReady()
                prefs.cloudServer = ready.toJson()
                ownServer = ready
                startSync()
            } else if (next == ReadyWatch.Next.REFUSED) {
                cloudProblem = "Your server did not accept its own access code. Tap Repair"
            }
        }
    }

    private fun stopWatchingServer() {
        readyWatch?.cancel()
        readyWatch = null
        cloudChecking = false
    }

    /** Installs the server again with the token kept on this phone. */
    fun repairCloud() {
        val token = vault.load()
        if (token == null) cloudProblem = "Connect again with a new token" else connectCloud(token)
    }

    /** Stops using the own server. It stays, with its recordings, in the viewer's Cloudflare account. */
    fun disconnectCloud(): String? {
        serverChangeBlock()?.let { return it }
        cloudUpdate?.cancel()
        vault.clear()
        useOwnServer(null)
        cloudProblem = null
        return null
    }

    private fun useOwnServer(server: CloudServer?) {
        stopWatchingServer()
        prefs.cloudServer = server?.toJson()
        ownServer = server
        schedules = null
        startSync()
    }

    /** After an app update that brought newer server files: puts them into the viewer's account, between recordings. */
    private fun updateOwnServer() {
        val server = ownServer ?: return
        if (server.build >= BuildConfig.APP_VERSION_CODE || cloudStep != null || cloudUpdate?.isActive == true) return
        cloudUpdate = scope.launch {
            val updated = withContext(Dispatchers.IO) {
                try {
                    val token = vault.load()
                    // Not while it records: new files restart the server.
                    if (token == null || serverFiles().hash == server.bundleHash ||
                        ServerClient(server.url, server.code).info().running > 0
                    ) {
                        null
                    } else {
                        installServer(token, server.accountId) {}.server.withReady() // it answered just now
                    }
                } catch (e: Exception) {
                    null // tried again the next time; the server that is there keeps working
                }
            }
            if (updated != null && ownServer?.url == updated.url) useOwnServer(updated)
        }
    }

    private fun installServer(token: String, accountId: String?, progress: (CloudStep) -> Unit): CloudResult {
        val random = SecureRandom()
        return CloudSetup(
            CloudflareApi(token),
            serverFiles(),
            BuildConfig.APP_VERSION_CODE,
            randomText = { length ->
                val bytes = ByteArray(length).also(random::nextBytes)
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).take(length)
            },
        ).run(accountId, progress)
    }

    /** The recorder server packed into the app (see syncServerFiles in build.gradle.kts). */
    private fun serverFiles(): ServerBundle {
        fun read(name: String) = app.assets.open("server/$name").use { it.readBytes() }
        val names = app.assets.list("server").orEmpty()
        check("wrangler.jsonc" in names) { "The server files are missing from this app" }
        return ServerBundle.parse(
            String(read("wrangler.jsonc"), Charsets.UTF_8),
            names.filter { it.endsWith(".js") }.associateWith { read(it) },
        )
    }

    // ---- daily recordings the server makes by itself --------------------------------------------------------------
    /** This install's name on the server: it brings home the recordings of the schedules that carry it. */
    val deviceKey: String get() = prefs.deviceKey

    /** The app came on screen or left it. While it is on screen, look for recordings that schedules have made. */
    fun onScreen(visible: Boolean) {
        if (visible) checkServer()
        watching?.cancel()
        watching = if (!visible) {
            null
        } else {
            scope.launch {
                while (true) {
                    val online = hasInternet()
                    if (online) pickUpScheduled()
                    delay(if (online) LOOK_EVERY_MS else LOOK_OFFLINE_MS)
                }
            }
        }
    }

    /**
     * Main thread. Puts what the schedules recorded (or are recording right now) into the list of server recordings;
     * from there it is shown, downloaded and controlled like any other.
     */
    private suspend fun pickUpScheduled() {
        if (scheduledChannels.isEmpty()) return
        val api = serverApi() ?: return
        val jobs = withContext(Dispatchers.IO) {
            try {
                api.list()
            } catch (e: Exception) {
                null // not reachable now: looked at again in a moment
            }
        } ?: return
        val known = HashSet<String>()
        snapshot().forEach { known.add(it.id) }
        known.addAll(liveJobIds())
        synchronized(discarded) { known.addAll(discarded) }
        val found = ScheduleRules.toPickUp(jobs, prefs.deviceKey, known)
        if (found.isNotEmpty()) {
            changePending { list ->
                list + found.filter { job -> list.none { it.id == job.id } }.map { ScheduleRules.pending(it, scheduledChannels) }
            }
        }
        startSync()
    }

    /** Asks the server something for the schedules: the answer, or a sentence saying what did not work. */
    private suspend fun <T : Any> askServer(question: (ServerApi) -> T): Pair<T?, String?> = withContext(Dispatchers.IO) {
        val api = serverApi()
        if (api == null) {
            Pair(null, "The server is not set up")
        } else {
            try {
                Pair(question(api), null)
            } catch (e: ServerException) {
                Pair(null, ScheduleRules.message(e))
            } catch (e: IOException) {
                Pair(null, "Could not reach the server. Check the internet and try again")
            }
        }
    }

    /** Fills [schedules]. Returns null, or what did not work. */
    suspend fun loadSchedules(): String? {
        val (list, problem) = askServer { it.schedules() }
        if (list != null) schedules = list
        return problem
    }

    suspend fun addSchedule(channel: Channel, startMinute: Int, endMinute: Int, days: Int): String? {
        val request = ScheduleRequest(
            owner = prefs.deviceKey,
            urls = channel.streams.map { it.url }.take(4),
            quality = qualityName(),
            height = SCHEDULE_HEIGHT,
            name = channel.name,
            channelId = channel.id,
            startMinute = startMinute,
            endMinute = endMinute,
            timeZone = TimeZone.getDefault().id,
            days = days,
        )
        if (request.urls.isEmpty()) return "This channel has no address to record"
        val (made, problem) = askServer { it.createSchedule(request) }
        if (made == null) return problem
        remember(ScheduledChannel(made.id, channel.id, channel.cc, channel.name, channel.logo))
        schedules = schedules.orEmpty() + made
        loadSchedules()
        return null
    }

    suspend fun setScheduleOn(id: String, on: Boolean): String? {
        val (_, problem) = askServer { it.setScheduleOn(id, on) }
        loadSchedules()
        return problem
    }

    suspend fun deleteSchedule(id: String): String? {
        val (_, problem) = askServer { it.deleteSchedule(id) }
        loadSchedules()
        return problem
    }

    /** A schedule made by another install (a reinstalled app, the preview app): bring its recordings here from now on. */
    suspend fun takeSchedule(schedule: ServerSchedule): String? {
        val (taken, problem) = askServer { it.takeSchedule(schedule.id, prefs.deviceKey) }
        if (taken == null) return problem
        if (scheduledChannels.none { it.scheduleId == taken.id }) {
            remember(ScheduledChannel(taken.id, taken.channelId, "", taken.name, ""))
        }
        loadSchedules()
        pickUpScheduled()
        return null
    }

    private fun remember(channel: ScheduledChannel) {
        scheduledChannels = ScheduledChannels.add(scheduledChannels, channel)
        prefs.scheduledChannels = ScheduledChannels.encode(scheduledChannels)
    }

    private fun qualityName(): String = when (quality) {
        RecordQuality.SAME_AS_PLAYING -> "SAME"
        RecordQuality.BEST -> "BEST"
        RecordQuality.DATA_SAVER -> "SAVER"
    }

    // ---- the server's access code -----------------------------------------------------------------------------
    /**
     * Checks [code] with the server and, if it is accepted, remembers it. Returns null on success, otherwise a
     * sentence for the viewer. May take about a minute while a sleeping free server wakes up.
     */
    suspend fun verifyServerCode(code: String): String? = withContext(Dispatchers.IO) {
        val clean = code.trim()
        if (clean.isEmpty()) return@withContext "Enter the access code"
        try {
            ServerClient(BuildConfig.RECORDER_URL, clean).info()
            prefs.serverCode = clean
            main.post {
                hasSharedCode = true
                startSync() // recordings that were waiting for a working code
            }
            null
        } catch (e: ServerException) {
            ServerMessages.forError(e)
        } catch (e: IOException) {
            "Could not reach the server. Check the internet, wait a little and try again"
        }
    }

    private fun forgetServerCode() {
        if (ownServer != null) return // its code is the app's own; "Repair" on the Cloudflare page sets it right
        prefs.serverCode = null
        main.post { hasSharedCode = false }
    }

    private fun serverApi(): ServerApi? {
        ownServer?.let { return ServerClient(it.url, it.code) }
        val code = prefs.serverCode
        if (!sharedServer || code.isNullOrEmpty()) return null
        return ServerClient(BuildConfig.RECORDER_URL, code)
    }

    // ---- running a recording ------------------------------------------------------------------------------
    private fun launch(r: Request) {
        val live = Live(r.channelId, r.channelName, r.mode, r.plan)
        if (r.mode == RecordMode.SERVER) {
            live.serverStatus = "Starting on the server"
            live.serverPhase = ServerPhase.STARTING
        }
        val s = Session(r, live)
        s.liveJobId = r.adopt?.id
        r.adopt?.let {
            s.pausedWanted = it.paused
            live.paused = it.paused
        }
        s.awake.acquire(r.plan.ceilingMs(MAX_RECORDING_MS) + 10 * 60_000L)
        replaceSessions(sessions + s)
        ensureService()
        scope.launch {
            if (r.mode == RecordMode.SERVER) {
                val result = withContext(Dispatchers.IO) { runServer(s) }
                serverFinished(s, result)
            } else {
                val (saved, outcome) = withContext(Dispatchers.IO) { runRecording(s) }
                finished(s, saved, outcome)
            }
        }
    }

    private fun ensureService() {
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordingService::class.java))
        } catch (e: RuntimeException) {
            // Not allowed right now: the work still runs, it just may not survive in the background.
        }
    }

    /** On a background thread: blocks until the recording is over. Returns whether any video was kept, and how it ended. */
    private fun runRecording(s: Session): Pair<Boolean, RecordOutcome> {
        val r = s.request
        val http = HttpFetcher(null, readTimeoutMs = READ_TIMEOUT_MS)
        s.fetcher = http
        var created: Recording? = null
        var lastBytes = 0L
        var lastDuration = 0L
        var lastSaved = SystemClock.elapsedRealtime()
        val recorder = StreamRecorder(
            http,
            RealClock,
            freeSpace = { store.freeBytes() },
            isPaused = { s.pausedWanted },
            timeline = TimelineListener { t, skipping, canSkip -> main.post { applyTimeline(s, t, skipping, canSkip) } },
            isCancelled = { s.stopRequested },
        )
        val options = RecordOptions(
            quality = quality,
            playingHeight = r.playingHeight,
            behindLiveMs = r.behindLiveMs,
            maxDurationMs = r.plan.ceilingMs(MAX_RECORDING_MS),
            plan = r.plan,
        )
        val outcome = try {
            recorder.record(
                r.url,
                options,
                RecordingSink { ext ->
                    val rec = store.create(r.channelId, r.countryCode, r.channelName, r.logo, ext, System.currentTimeMillis())
                    created = rec
                    s.activeId = rec.id
                    main.post { refresh() }
                    try {
                        store.open(rec)
                    } catch (e: IOException) {
                        store.delete(rec.id)
                        s.activeId = null
                        created = null
                        throw e
                    }
                },
                RecordListener { b, d ->
                    lastBytes = b
                    lastDuration = d
                    main.post {
                        s.live.bytes = b
                        s.live.durationMs = d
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
            RecordOutcome(StopReason.ERROR, c?.let { store.size(it) } ?: 0L, lastDuration, e.message, c?.extension)
        } catch (e: OutOfMemoryError) {
            val c = created
            RecordOutcome(StopReason.ERROR, c?.let { store.size(it) } ?: 0L, lastDuration, "Out of memory", c?.extension)
        }
        s.fetcher = null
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

    /** Main thread: the recorder tells where the recording is on its clock, and whether this part is being left out. */
    private fun applyTimeline(s: Session, timelineMs: Long, skipping: Boolean, canSkip: Boolean) {
        val live = s.live
        live.timelineMs = timelineMs
        live.skipping = skipping
        if (!canSkip && live.pausable) {
            // Only tell the viewer when they asked for something that cannot be done; otherwise just hide the Pause button.
            val asked = s.pausedWanted || s.request.plan.breaks.isNotEmpty()
            live.pausable = false
            live.paused = false
            s.pausedWanted = false
            if (asked) {
                addNotice(
                    if (s.request.plan.breaks.isEmpty()) "This channel cannot be paused while recording"
                    else "This channel cannot have parts cut out, so it is recorded without breaks",
                )
            }
        }
    }

    /** Back on the main thread. */
    private fun finished(s: Session, saved: Boolean, outcome: RecordOutcome) {
        val name = s.request.channelName
        val message = RecordingMessages.forOutcome(outcome.reason, saved, outcome.detail, name)
        cleanUpAfterRecording(s, message, notify = outcome.reason != StopReason.USER, name = name)
    }

    private fun cleanUpAfterRecording(s: Session, message: String, notify: Boolean, name: String) {
        replaceSessions(sessions - s)
        s.awake.release()
        refresh()
        addNotice(message)
        if (notify) RecordingNotifications.finished(app, name, message)
        startPending()
        startSync()
    }

    /** A recording that was waiting for a free place starts now (if there is one). */
    private fun startPending() {
        val next = pending ?: return
        when (RecordSlots.decide(slots(), next.channelId)) {
            StartResult.STARTED -> {
                pending = null
                launch(next)
            }
            StartResult.QUEUED -> {} // still waiting for the one that is saving
            else -> {
                pending = null
                addNotice("Could not start recording ${next.channelName}: two recordings are already running")
            }
        }
    }

    // ---- a recording on the server ------------------------------------------------------------------------
    /** On a background thread: blocks until the live part is over (see [ServerWorker]). */
    private fun runServer(s: Session): LiveResult {
        val r = s.request
        val api = serverApi() ?: return LiveResult(null, LiveResult.How.FAILED, "The server is not set up", null)
        val worker = ServerWorker(
            api,
            RealClock,
            { System.currentTimeMillis() },
            { hasInternet() },
            { s.stopRequested },
            object : ServerListener {
                override fun onPauseUnsupported() {
                    main.post {
                        s.live.pausable = false
                        s.live.paused = false
                        s.pausedWanted = false
                        addNotice("Pause needs a newer version of the recorder server. It keeps recording")
                    }
                }

                override fun onCreated(job: ServerJob) {
                    s.liveJobId = job.id
                    changePending { it + PendingJob(job.id, r.channelId, r.countryCode, r.channelName, r.logo, r.startedAtMs) }
                }

                override fun onUpdate(phase: ServerPhase, job: ServerJob?, awayLeftMs: Long?) {
                    val text = statusText(phase, awayLeftMs, job?.awayIgnored == true)
                    main.post {
                        s.live.serverStatus = text
                        s.live.serverPhase = phase
                        if (job != null) {
                            s.live.bytes = job.bytes
                            s.live.durationMs = job.durationMs
                            s.live.timelineMs = job.elapsedMs
                            s.live.skipping = job.paused || job.onBreak
                        }
                    }
                }
            },
            { s.pausedWanted },
            serverTail(api, s),
        )
        val name = qualityName()
        return try {
            worker.run(ServerRequest(r.url, name, r.playingHeight, r.channelName, r.channelId, r.plan), r.startedAtMs, r.adopt)
        } catch (e: Exception) {
            LiveResult(null, LiveResult.How.FAILED, e.message ?: "The recording on the server failed", null)
        }
    }

    /**
     * Brings what the server has recorded so far to the phone, round by round, while the server records
     * (see [ServerTail]); the recording on the phone is the one named by the job's [PendingJob.recId].
     */
    private fun serverTail(api: ServerApi, s: Session): LiveFetch {
        var latest = 0L
        var lastPost = 0L
        val tail = ServerTail(
            api,
            store,
            { hasInternet() },
            onChange = { p -> changePending { list -> list.map { if (it.id == p.id) p else it } } },
            onProgress = { onPhone, _ ->
                latest = onPhone
                val now = SystemClock.elapsedRealtime()
                if (now - lastPost >= PROGRESS_EVERY_MS) {
                    lastPost = now
                    main.post { s.live.phoneBytes = onPhone }
                }
            },
            mayFetch = { id -> downloadBlock(id) == null },
        )
        return LiveFetch { job, cancelled ->
            val p = snapshot().firstOrNull { it.id == job.id }
            if (p == null) {
                false
            } else {
                val more = tail.step(p, job, cancelled).more
                val waiting = downloadBlock(job.id) == DownloadBlock.WAITING_FOR_WIFI
                main.post { s.live.waitingForWifi = waiting }
                val last = latest
                main.post { s.live.phoneBytes = last } // the throttle may have skipped the final value of this round
                more
            }
        }
    }

    private fun statusText(phase: ServerPhase, awayLeftMs: Long?, stopTimeRules: Boolean): String = when (phase) {
        ServerPhase.STARTING -> "Starting on the server"
        ServerPhase.RECORDING -> "Recording on the server"
        ServerPhase.OFFLINE ->
            "Phone offline: the server keeps recording" +
                when {
                    stopTimeRules -> " until the stop time you set"
                    awayLeftMs != null -> " (it stops in ${RecordingFormat.duration(awayLeftMs)} if you stay offline)"
                    else -> ""
                }
        ServerPhase.UNREACHABLE -> "The server is not answering, trying again"
    }

    /** Back on the main thread. */
    private fun serverFinished(s: Session, result: LiveResult) {
        val name = s.request.channelName
        val sj = result.job
        var message = ""
        var notify = true
        var download = false
        when (result.how) {
            LiveResult.How.CANCELLED_EARLY -> {
                message = "Recording cancelled"
                notify = false
            }
            LiveResult.How.FAILED -> {
                message = result.message ?: "Could not record on the server"
                if (message == ServerMessages.UNAUTHORIZED) forgetServerCode()
            }
            LiveResult.How.TIMER_UNSUPPORTED -> {
                // The job was stopped and removed on the server: it is not something to download later.
                if (sj != null) changePending { list -> list.filter { it.id != sj.id } }
                message = result.message ?: ServerWorker.TIMER_UNSUPPORTED_TEXT
            }
            LiveResult.How.LOST -> {
                val pending = sj?.let { j -> snapshot().firstOrNull { it.id == j.id } }
                if (pending?.recId != null) {
                    // Part of it is already on the phone (fetched while the server recorded): keep that as a recording.
                    changePending { list -> list.filter { it.id != pending.id } }
                    message = "The server lost this recording"
                    scope.launch {
                        val kept = withContext(Dispatchers.IO) { ServerSync.salvage(store, pending) }
                        postNotice(if (kept != null) ServerSync.lostButKept(kept, name) else "Nothing of $name was saved")
                        refresh()
                    }
                } else {
                    if (sj != null) changePending { list -> list.map { if (it.id == sj.id) it.copy(dead = true, status = LOST_TEXT) else it } }
                    message = "The server lost this recording, so nothing was saved"
                }
            }
            LiveResult.How.STOP_PENDING -> {
                if (sj != null) {
                    changePending { list -> list.map { if (it.id == sj.id) it.copy(stopWanted = true, stopKeepMs = result.keepMs) else it } }
                }
                message = "Recording stopped. The server will be told as soon as the internet is back"
                notify = false
            }
            LiveResult.How.STOPPED, LiveResult.How.ENDED_BY_SERVER -> {
                if (sj != null && sj.state == ServerJob.DONE && sj.bytes > 0L) {
                    download = true
                    val reason = ServerSync.reasonOf(sj.reason)
                    message = RecordingMessages.forOutcome(reason, true, sj.detail, name) + ". Saving it to your phone..."
                    notify = result.how == LiveResult.How.ENDED_BY_SERVER
                } else {
                    val why = sj?.detail ?: "no video arrived"
                    if (sj != null) changePending { list -> list.map { if (it.id == sj.id) it.copy(dead = true, status = why) else it } }
                    message = "Could not record $name on the server: $why"
                }
            }
        }
        // The service stays alive while the file is brought over: show that before the recording is cleared.
        if (download && sj != null) {
            downloading = DownloadInfo(sj.id, name, minOf(s.live.phoneBytes, sj.bytes), sj.bytes)
            downloadAwake.acquire(DOWNLOAD_WAKE_MS)
        }
        cleanUpAfterRecording(s, message, notify, name)
    }

    // ---- bringing server recordings to the phone ---------------------------------------------------------------
    private val syncListener = object : SyncListener {
        override fun onChange(job: PendingJob) {
            changePending { list -> list.map { if (it.id == job.id) job else it } }
        }

        override fun onProgress(job: PendingJob, bytes: Long, total: Long) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressPost < PROGRESS_EVERY_MS && bytes < total) return
            lastProgressPost = now
            main.post {
                if (downloading == null) {
                    downloadAwake.acquire(DOWNLOAD_WAKE_MS)
                    ensureService()
                }
                downloading = DownloadInfo(job.id, job.name, bytes, total)
            }
        }
    }

    /** Starts (or continues) bringing server recordings to the phone. Safe to call at any time. */
    fun startSync() {
        if (syncJob?.isActive == true) return
        if (snapshot().none { !it.dead }) return
        syncJob = scope.launch(Dispatchers.IO) { syncLoop() }
    }

    private suspend fun syncLoop() {
        val api = serverApi()
        if (api != null) {
            val sync = ServerSync(api, store, { hasInternet() }, { discarded.contains(it.id) }, syncListener)
            while (true) {
                val open = snapshot().filter { !it.dead && it.id !in liveJobIds() && it.id !in discarded }
                if (open.isEmpty()) break
                val now = SystemClock.elapsedRealtime()
                for (p in open) {
                    if ((nextTry[p.id] ?: 0L) > now) continue
                    val res = try {
                        sync.advance(p)
                    } catch (e: Exception) {
                        SyncResult(p.copy(status = "Something went wrong: ${e.message}"))
                    }
                    if (p.id in discarded) continue
                    val after = res.job
                    when {
                        res.adopt != null -> adopt(p, res.adopt)
                        after == null -> {
                            changePending { list -> list.filter { it.id != p.id } }
                            res.notice?.let { postNotice(it) }
                        }
                        else -> {
                            changePending { list -> list.map { if (it.id == p.id) after else it } }
                            // Waiting for the internet is checked often; other problems a little less.
                            val wait = if (after.status == WAITING_TEXT) 5_000L else 20_000L
                            nextTry[p.id] = SystemClock.elapsedRealtime() + wait
                        }
                    }
                    main.post {
                        downloading = null
                        downloadAwake.release()
                        refresh()
                    }
                }
                delay(2_000L)
            }
        }
        main.post {
            downloading = null
            downloadAwake.release()
            refresh()
        }
    }

    /** The server is still recording a channel the phone had started (app closed and opened again): carry on live. */
    private fun adopt(p: PendingJob, sj: ServerJob) {
        adopting.add(sj.id)
        main.post {
            if (RecordSlots.decide(slots(), p.channelId) == StartResult.STARTED) {
                addNotice("Continuing the recording of ${p.name} on the server")
                launch(
                    Request(
                        RecordMode.SERVER, p.channelId, p.countryCode, p.name, p.logo, "", 0, 0L,
                        adopt = sj, startedAtMs = p.startedAtMs,
                        // the stop time is kept by the server; the breaks are not told back, so only the countdown can be shown
                        plan = RecordPlan(stopAfterMs = sj.stopAfterMs ?: 0L),
                    ),
                )
            }
            // (busy with other recordings: the sync loop tries again later)
            adopting.remove(sj.id)
        }
    }

    /** The viewer asks to try a stuck server recording again right now. */
    fun retryServerJob(job: PendingJob) {
        nextTry.remove(job.id)
        changePending { list -> list.map { if (it.id == job.id) it.copy(status = null) else it } }
        startSync()
    }

    /** The viewer removes a server recording (and whatever of it was already downloaded). */
    fun discardServerJob(job: PendingJob) {
        if (liveOfJob(job) != null) return
        discarded.add(job.id)
        changePending { list -> list.filter { it.id != job.id } }
        val api = serverApi()
        scope.launch(Dispatchers.IO) {
            job.recId?.let { store.delete(it) }
            try {
                api?.delete(job.id)
            } catch (e: Exception) {
                // gone already, or the server is not reachable: it removes old recordings by itself
            }
            discarded.remove(job.id)
            main.post { refresh() }
        }
    }

    // ---- what the server holds (the "Server storage" page) --------------------------------------------------------
    /** Server jobs this phone is recording right now: they are stopped from the recordings list, not deleted here. */
    fun recordingHereOnServer(): Set<String> = if (lives.isEmpty()) emptySet() else liveJobIds()

    suspend fun serverStorage(): StorageAnswer = withContext(Dispatchers.IO) {
        val api = serverApi() ?: return@withContext StorageAnswer(null, "The server is not set up")
        try {
            StorageAnswer(ServerStorage.load(api), null)
        } catch (e: ServerException) {
            StorageAnswer(null, ServerMessages.forError(e))
        } catch (e: IOException) {
            StorageAnswer(null, "Could not reach the server. Check the internet and try again")
        }
    }

    /**
     * Removes recordings from the server (and whatever the phone had already fetched of one it has not saved yet).
     * Returns null, or a sentence saying what did not work.
     */
    suspend fun deleteFromServer(ids: List<String>): String? =
        // In the recorder's own scope: leaving the page must not stop the work half way.
        scope.async { removeFromServer(ids) }.await()

    /** Main thread. */
    private suspend fun removeFromServer(ids: List<String>): String? {
        val api = serverApi() ?: return "The server is not set up"
        val busy = liveJobIds()
        val wanted = ids.filter { it !in busy }
        val unsaved = snapshot().filter { it.id in wanted }
        unsaved.forEach { discarded.add(it.id) } // stops a download that is under way
        val result = withContext(Dispatchers.IO) { ServerStorage.delete(api, wanted) }
        val gone = snapshot().filter { it.id in result.deleted } // (read again: a download may just have made its file)
        changePending { list -> list.filter { it.id !in result.deleted } }
        withContext(Dispatchers.IO) { gone.forEach { job -> job.recId?.let { store.delete(it) } } }
        unsaved.forEach { discarded.remove(it.id) }
        refresh()
        startSync()
        return result.problem
    }

    // ---- the list of server jobs (saved, so a closed app finds it again) ----------------------------------------
    private fun snapshot(): List<PendingJob> = synchronized(lock) { pendingList }

    private fun changePending(change: (List<PendingJob>) -> List<PendingJob>) {
        val updated = synchronized(lock) {
            val next = change(pendingList)
            pendingList = next
            prefs.serverJobs = if (next.isEmpty()) null else PendingJobs.encode(next)
            next
        }
        main.post {
            serverJobs = updated
            // a pause only belongs to a job that is still in the list
            val known = snapshot().mapTo(HashSet()) { it.id }
            if (pausedDownloads.any { it !in known }) {
                pausedDownloads = pausedDownloads.filterTo(HashSet()) { it in known }
                prefs.pausedDownloads = pausedDownloads
            }
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------
    /** Whether the phone has some network that claims to reach the internet (a failed request tells the rest). */
    private fun hasInternet(): Boolean = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork
        val caps = if (network != null) cm.getNetworkCapabilities(network) else null
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: RuntimeException) {
        true
    }

    /** Whether the phone is on Wi-Fi (or a cable) now. Looked up at most once a second: it is asked for every piece. */
    private fun onWifi(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (wifiCheckedAt == 0L || now - wifiCheckedAt >= 1_000L) {
            wifiSeen = try {
                val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                when {
                    caps == null -> false
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> false
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> true
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> true
                    // a VPN that does not say what it runs over
                    else -> caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            } catch (e: RuntimeException) {
                false
            }
            wifiCheckedAt = now
        }
        return wifiSeen
    }

    /** A partial wake lock (the CPU keeps running with the screen off), always with a timeout. */
    private inner class Awake(private val tag: String) {
        private var lock: PowerManager.WakeLock? = null

        @SuppressLint("WakelockTimeout")
        fun acquire(timeoutMs: Long) {
            release()
            try {
                val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
                lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply {
                    setReferenceCounted(false)
                    acquire(timeoutMs)
                }
            } catch (e: RuntimeException) {
                lock = null
            }
        }

        fun release() {
            try {
                lock?.takeIf { it.isHeld }?.release()
            } catch (e: RuntimeException) {
                // already released
            }
            lock = null
        }
    }

    companion object {
        /** Android 15 ends a "data sync" service after 6 hours; stop a little before that. */
        const val MAX_RECORDING_MS = 5 * 3_600_000L + 30 * 60_000L
        private const val READ_TIMEOUT_MS = 10_000
        private const val SAVE_EVERY_MS = 15_000L
        private const val NOTICE_FRESH_MS = 60_000L
        private const val PROGRESS_EVERY_MS = 500L
        private const val DOWNLOAD_WAKE_MS = 3 * 3_600_000L
        private const val LOOK_EVERY_MS = 60_000L
        private const val LOOK_OFFLINE_MS = 5_000L

        /** "Same as playing" has no player to look at for a schedule: take the quality nearest to this. */
        private const val SCHEDULE_HEIGHT = 720
        private const val WAITING_TEXT = "Waiting for the internet"
        private const val LOST_TEXT = "The server no longer has this recording"
    }
}
