package com.opentv.app.ui

import android.content.pm.ActivityInfo
import androidx.compose.ui.draw.clip
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.data.ChannelRef
import com.opentv.app.player.DataUsage
import com.opentv.app.player.VideoLayout
import com.opentv.app.record.PendingJob
import com.opentv.app.record.ServerPhase
import com.opentv.app.record.Recording
import com.opentv.app.record.RecordPlanForm
import com.opentv.app.record.RecordingFormat
import com.opentv.app.record.RecordingState
import com.opentv.app.ui.theme.Accent
import com.opentv.app.ui.theme.LiveRed
import kotlinx.coroutines.delay

private const val SKIP_MS = 10_000L
private const val PLAYER_CONTROLS_TIMEOUT_MS = 3500L

// ------------------------------------------------------------------------------------------
// The list of saved recordings
// ------------------------------------------------------------------------------------------

@Composable
fun RecordingsScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val recorder = vm.recorder
    var toDelete by remember { mutableStateOf<Recording?>(null) }
    var toDiscard by remember { mutableStateOf<PendingJob?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { recorder.refresh() }
    // "Recording saved" and the like: shown at the top, once.
    LaunchedEffect(recorder.notice) { recorder.consumeNotice()?.let { message = it } }

    val list = recorder.recordings
    val jobs = recorder.serverJobs

    val total = remember(list) { list.sumOf { it.bytes } }
    val free = remember(list) { recorder.store.freeBytes() }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            "Recordings",
            subtitle = if (list.isEmpty()) null else
                "${list.size} ${if (list.size == 1) "recording" else "recordings"} · ${DataUsage.format(total)} used · " +
                    "${DataUsage.format(free)} free on the phone",
        ) {
            HeaderActions(vm)
        }

        message?.let { text ->
            Text(
                text,
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .cardStyle()
                    .clickable { message = null }
                    .padding(12.dp),
                color = cs.onSurface,
                fontSize = 13.sp,
            )
        }

        // The way to what the server holds (only for a phone that can use the server).
        if (recorder.serverConfigured && recorder.hasServerCode) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .cardStyle()
                    .clickable { vm.navigate(Screen.ServerStorage) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(Icons.Filled.Cloud, contentDescription = null, tint = cs.primary)
                Text("Server storage", Modifier.weight(1f), color = cs.onSurface, style = MaterialTheme.typography.titleSmall)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = cs.onSurfaceVariant)
            }
        }

        if (list.isEmpty() && jobs.isEmpty()) {
            EmptyState(
                Icons.Filled.VideoLibrary,
                "No recordings yet",
                "While a channel plays, tap the red dot at the bottom of the picture and choose where to record. " +
                    "Recordings are saved in the Movies/OpenTV folder of your phone, not inside the app, even when the app " +
                    "is in the background, and you can watch them here later on a clean full screen.",
                Modifier.verticalScroll(rememberScrollState()),
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Recordings made on the server that are still running or not on the phone yet.
                items(jobs, key = { "server-" + it.id }) { job ->
                    val download = recorder.downloading?.takeIf { it.jobId == job.id }
                    val live = recorder.liveOfJob(job)
                    ServerJobRow(
                        job = job,
                        isLive = live != null,
                        liveStatus = live?.serverStatus,
                        livePhase = live?.serverPhase,
                        liveDuration = live?.durationMs ?: 0L,
                        liveBytes = live?.bytes ?: 0L,
                        livePhoneBytes = live?.phoneBytes ?: 0L,
                        liveTimer = live?.let { RecordPlanForm.liveNote(it.plan, it.paused, it.skipping, it.timelineMs) },
                        livePaused = live?.paused ?: false,
                        livePausable = live != null && live.pausable && !live.stopping,
                        download = download,
                        downloadPaused = job.id in recorder.pausedDownloads,
                        waitingForWifi = live?.waitingForWifi ?: false,
                        // gone once Stop is pressed: what has ended is always saved
                        onToggleDownload = if (live == null || live.stopping) null else {
                            { recorder.setDownloadPaused(job.id, job.id !in recorder.pausedDownloads) }
                        },
                        showLogo = !vm.playback.dataSaver,
                        onTogglePause = { live?.let { recorder.setPaused(it.channelId, !it.paused) } },
                        onStop = { live?.let { recorder.stop(it.channelId) } },
                        onRetry = { recorder.retryServerJob(job) },
                        onDelete = { toDiscard = job },
                    )
                }
                items(list, key = { it.id }) { rec ->
                    val live = if (rec.state == RecordingState.RECORDING) recorder.liveOfRecording(rec.id) else null
                    val isActive = live != null
                    RecordingRow(
                        rec = rec,
                        active = isActive,
                        activeDuration = live?.durationMs ?: 0L,
                        activeBytes = live?.bytes ?: 0L,
                        activeTimer = live?.let { RecordPlanForm.liveNote(it.plan, it.paused, it.skipping, it.timelineMs) },
                        activePaused = live?.paused ?: false,
                        activePausable = live != null && live.pausable && !live.stopping,
                        showLogo = !vm.playback.dataSaver,
                        onPlay = { if (!isActive && rec.isPlayable) vm.openRecording(rec) },
                        onDelete = { toDelete = rec },
                        onTogglePause = { live?.let { recorder.setPaused(it.channelId, !it.paused) } },
                        onStop = { recorder.stop(rec.channelId) },
                    )
                }
            }
        }
    }

    toDiscard?.let { job ->
        AlertDialog(
            onDismissRequest = { toDiscard = null },
            title = { Scaled { Text("Delete this server recording?") } },
            text = {
                Scaled {
                    Text(
                        "${job.name} will be removed from the server and will not be saved on your phone. " +
                            "This cannot be undone.",
                    )
                }
            },
            confirmButton = {
                Scaled {
                    TextButton(onClick = {
                        recorder.discardServerJob(job)
                        toDiscard = null
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { Scaled { TextButton(onClick = { toDiscard = null }) { Text("Cancel") } } },
        )
    }

    toDelete?.let { rec ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Scaled { Text("Delete this recording?") } },
            text = {
                Scaled {
                    Text(
                        "${rec.channelName}, ${RecordingFormat.dateTime(rec.startedAtMs)} (${DataUsage.format(rec.bytes)}) " +
                            "will be removed from the phone. This cannot be undone.",
                    )
                }
            },
            confirmButton = {
                Scaled {
                    TextButton(onClick = {
                        recorder.delete(rec)
                        toDelete = null
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { Scaled { TextButton(onClick = { toDelete = null }) { Text("Cancel") } } },
        )
    }
}

/** A recording that is made on the server: running now, waiting to be saved on the phone, or being downloaded. */
@Composable
private fun ServerJobRow(
    job: PendingJob,
    isLive: Boolean,
    liveStatus: String?,
    livePhase: ServerPhase?,
    liveDuration: Long,
    liveBytes: Long,
    livePhoneBytes: Long,
    liveTimer: String?,
    livePaused: Boolean,
    livePausable: Boolean,
    download: com.opentv.app.record.DownloadInfo?,
    downloadPaused: Boolean,
    waitingForWifi: Boolean,
    onToggleDownload: (() -> Unit)?,
    showLogo: Boolean,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ref = ChannelRef(job.countryCode, job.channelId, job.name, job.logo)
    Row(
        Modifier
            .fillMaxWidth()
            .cardStyle(selected = isLive)
            .padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogo(ref, showLogo, Modifier.size(56.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(job.name, Modifier.ticker(), color = cs.onSurface, maxLines = 1, style = MaterialTheme.typography.titleSmall)
            Text(
                "On the server · " + RecordingFormat.dateTime(job.startedAtMs),
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
            )
            when {
                isLive -> {
                    Text(
                        "● Recording on the server · ${RecordingFormat.duration(liveDuration)} · ${DataUsage.format(liveBytes)}",
                        color = LiveRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                    )
                    if (livePhase != null && livePhase != ServerPhase.RECORDING && liveStatus != null) {
                        Text(liveStatus, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 3)
                    }
                    if (livePhoneBytes > 0L) {
                        // The file is brought to the phone while the server records; only the last moments wait for the end.
                        Text(
                            "On your phone: ${DataUsage.format(livePhoneBytes)} of ${DataUsage.format(liveBytes)}",
                            color = cs.onSurfaceVariant,
                            fontSize = 11.sp,
                            maxLines = 2,
                        )
                    }
                    if (liveTimer != null) {
                        Text(liveTimer, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 2)
                    }
                    // Only the download while it records can be held back; what has ended is always saved.
                    if (onToggleDownload != null) {
                        if (downloadPaused) {
                            Text(
                                "Download paused. The rest is saved when the recording ends.",
                                color = cs.onSurfaceVariant,
                                fontSize = 11.sp,
                                maxLines = 3,
                            )
                        } else if (waitingForWifi) {
                            Text(
                                "Download waits for Wi-Fi (Wi-Fi only is on). The rest is saved when the recording ends.",
                                color = cs.onSurfaceVariant,
                                fontSize = 11.sp,
                                maxLines = 4,
                            )
                        }
                        Text(
                            if (downloadPaused) "Resume download" else "Pause download",
                            Modifier
                                .padding(top = 6.dp)
                                .clip(CircleShape)
                                .background(cs.surfaceContainerHighest)
                                .clickable(onClick = onToggleDownload)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            color = cs.primary,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                }
                download != null -> {
                    val percent = if (download.total > 0L) " · ${(download.bytes * 100 / download.total).coerceIn(0L, 100L)}%" else ""
                    Text(
                        "Saving to your phone$percent (${DataUsage.format(download.bytes)} of ${DataUsage.format(download.total)})",
                        color = cs.onSurface,
                        fontSize = 12.sp,
                        maxLines = 2,
                    )
                }
                else -> Text(
                    job.status ?: "Waiting to be saved on your phone",
                    color = cs.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 3,
                )
            }
        }
        when {
            isLive -> Row(verticalAlignment = Alignment.CenterVertically) {
                if (livePausable) {
                    IconButton(onClick = onTogglePause) {
                        Icon(
                            if (livePaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            if (livePaused) "Resume recording" else "Pause recording",
                            tint = cs.onSurface,
                        )
                    }
                }
                IconButton(onClick = onStop) {
                    Box(Modifier.size(28.dp).background(LiveRed, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Stop, "Stop recording", Modifier.size(18.dp), Color.White)
                    }
                }
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                if (!job.dead && download == null) {
                    IconButton(onClick = onRetry) { Icon(Icons.Filled.Download, "Save on the phone now", tint = cs.onSurfaceVariant) }
                }
                if (download == null) {
                    IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Delete server recording", tint = cs.onSurfaceVariant) }
                }
            }
        }
    }
}

@Composable
private fun RecordingRow(
    rec: Recording,
    active: Boolean,
    activeDuration: Long,
    activeBytes: Long,
    activeTimer: String?,
    activePaused: Boolean,
    activePausable: Boolean,
    showLogo: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val ref = ChannelRef(rec.countryCode, rec.channelId, rec.channelName, rec.logo)
    val duration = if (active) activeDuration else rec.durationMs
    val size = if (active) activeBytes else rec.bytes
    Row(
        Modifier
            .fillMaxWidth()
            .cardStyle(selected = active)
            .clickable(enabled = !active && rec.bytes > 0L, onClick = onPlay)
            .padding(start = 10.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogo(ref, showLogo, Modifier.size(56.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(rec.channelName, Modifier.ticker(), color = cs.onSurface, maxLines = 1, style = MaterialTheme.typography.titleSmall)
            Text(
                RecordingFormat.dateTime(rec.startedAtMs),
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
            )
            if (active) {
                Text(
                    "● Recording now · ${RecordingFormat.duration(duration)} · ${DataUsage.format(size)}",
                    color = LiveRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                )
                if (activeTimer != null) {
                    Text(activeTimer, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 2)
                }
            } else {
                Text(
                    RecordingFormat.duration(duration) + " · " + DataUsage.format(size),
                    color = cs.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
                RecordingFormat.note(rec)?.let {
                    Text(it, color = cs.onSurfaceVariant, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (active) {
            if (activePausable) {
                IconButton(onClick = onTogglePause) {
                    Icon(
                        if (activePaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        if (activePaused) "Resume recording" else "Pause recording",
                        tint = cs.onSurface,
                    )
                }
            }
            IconButton(onClick = onStop) {
                Box(Modifier.size(28.dp).background(LiveRed, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Stop, "Stop recording", Modifier.size(18.dp), Color.White)
                }
            }
        } else {
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, "Delete recording", tint = cs.onSurfaceVariant)
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Playing a recording: the picture on a full, clean screen
// ------------------------------------------------------------------------------------------

/**
 * Landscape, immersive, nothing on the picture but the controls, and those fade away after a few seconds:
 * no data readout, no LIVE or quality badges, no status pills. Tap shows the controls, double-tap on the left or
 * right half skips 10 seconds back or forward.
 */
@Composable
fun RecordingPlayerScreen(vm: MainViewModel, inPip: Boolean, onEnterPip: () -> Unit) {
    val pm = vm.playback
    val rec = pm.recording
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableLongStateOf(0L) }
    var hud by remember { mutableStateOf<Hud?>(null) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }

    fun poke() {
        controlsVisible = true
        interaction++
    }

    // Landscape and immersive while this screen is shown; the previous look comes back afterwards.
    DisposableEffect(Unit) {
        val previous = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity?.requestedOrientation = previous
            if (window != null) WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    LaunchedEffect(controlsVisible, interaction, pm.playWhenReady, pm.ended) {
        if (controlsVisible && pm.playWhenReady && !pm.ended && pm.errorMessage == null) {
            delay(PLAYER_CONTROLS_TIMEOUT_MS)
            controlsVisible = false
        }
    }
    LaunchedEffect(hud?.id) {
        if (hud != null) {
            delay(maxOf(900L, hud?.holdMs ?: 0L))
            hud = null
        }
    }

    // Back leaves the recording: it stops playing and the list comes back.
    BackHandler { vm.closeRecording() }

    if (inPip) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { RecordingVideo(vm) }
        return
    }

    fun skip(delta: Long) {
        if (!pm.fileSeekable) {
            hud = Hud("Skipping is not possible in this recording")
        } else {
            pm.skipRecording(delta)
            hud = Hud(if (delta < 0) "−10 s" else "+10 s")
        }
        poke()
    }

    val duration = pm.fileDurationMs
    val position = pm.filePositionMs

    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
        RecordingVideo(vm)

        // Tap: controls. Double tap: skip back (left half) or forward (right half).
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { controlsVisible = !controlsVisible },
                        onDoubleTap = { at -> skip(if (at.x < size.width / 2f) -SKIP_MS else SKIP_MS) },
                    )
                },
        )

        if (pm.errorMessage != null) {
            Column(
                Modifier.align(Alignment.Center).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(pm.errorMessage ?: "", color = Color.White, textAlign = TextAlign.Center)
                Button(onClick = { vm.closeRecording() }) { Text("Back") }
            }
        } else if (pm.isLoading || pm.isBuffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Accent)
        }

        HudToast(hud, Modifier.align(Alignment.Center))

        AnimatedVisibility(
            visible = (controlsVisible || pm.ended) && pm.errorMessage == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                // top: back, which recording
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { vm.closeRecording() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text(
                            rec?.channelName ?: "",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (rec != null) {
                            Text(RecordingFormat.dateTime(rec.startedAtMs), color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp)
                        }
                    }
                }

                // centre: back 10 s, play / pause / play again, forward 10 s
                if (hud == null) {
                    Row(
                        Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                    ) {
                        IconButton(onClick = { skip(-SKIP_MS) }, Modifier.size(52.dp)) {
                            Icon(Icons.Filled.Replay10, "Back 10 seconds", Modifier.size(34.dp), Color.White)
                        }
                        IconButton(
                            onClick = { pm.togglePlay(); poke() },
                            Modifier.size(68.dp).background(Color.White.copy(alpha = 0.16f), CircleShape),
                        ) {
                            Icon(
                                when {
                                    pm.ended -> Icons.Filled.Replay
                                    pm.playWhenReady -> Icons.Filled.Pause
                                    else -> Icons.Filled.PlayArrow
                                },
                                when {
                                    pm.ended -> "Play again"
                                    pm.playWhenReady -> "Pause"
                                    else -> "Play"
                                },
                                Modifier.size(42.dp),
                                Color.White,
                            )
                        }
                        IconButton(onClick = { skip(SKIP_MS) }, Modifier.size(52.dp)) {
                            Icon(Icons.Filled.Forward10, "Forward 10 seconds", Modifier.size(34.dp), Color.White)
                        }
                    }
                }

                // bottom: position, seek bar, length; then picture-in-picture and screen size
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))),
                ) {
                    val shownFraction = dragFraction ?: if (duration > 0L) position.toFloat() / duration else 0f
                    val shownPosition = dragFraction?.let { (it * duration).toLong() } ?: position
                    Row(
                        Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(RecordingFormat.duration(shownPosition), color = Color.White, fontSize = 12.sp)
                        SeekBar(
                            fraction = shownFraction,
                            onChange = { dragFraction = it; poke() },
                            onFinish = {
                                val f = dragFraction
                                dragFraction = null
                                if (f != null) {
                                    if (pm.fileSeekable && duration > 0L) pm.seekRecording((f * duration).toLong())
                                    else hud = Hud("Skipping is not possible in this recording")
                                }
                                poke()
                            },
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Text(RecordingFormat.duration(duration), color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(onClick = onEnterPip) {
                            Icon(Icons.Filled.PictureInPictureAlt, "Picture in picture", tint = Color.White)
                        }
                        ScaleToggleButton(
                            mode = pm.scaleMode,
                            onClick = {
                                val mode = pm.cycleScaleMode()
                                hud = Hud(
                                    title = mode.label,
                                    detail = VideoLayout.toastDetail(mode, pm.videoWidth, pm.videoHeight, pm.pixelRatio),
                                    mode = mode,
                                )
                                poke()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecordingVideo(vm: MainViewModel) {
    val pm = vm.playback
    VideoSurface(
        player = pm.player,
        mode = pm.scaleMode,
        videoWidth = pm.videoWidth,
        videoHeight = pm.videoHeight,
        pixelRatio = pm.pixelRatio,
    )
}
