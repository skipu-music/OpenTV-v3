package com.opentv.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.data.ChannelRef
import com.opentv.app.player.ClapAction
import com.opentv.app.player.DataUsage
import com.opentv.app.player.GestureMath
import com.opentv.app.player.OfflineNote
import com.opentv.app.player.PlaybackManager
import com.opentv.app.player.TimeShift
import com.opentv.app.player.VideoLayout
import com.opentv.app.record.RecordMode
import com.opentv.app.record.RecordPlan
import com.opentv.app.record.RecordPlanForm
import com.opentv.app.record.RecordQuality
import com.opentv.app.record.RecordingFormat
import com.opentv.app.record.RecordingManager
import com.opentv.app.record.StartResult
import com.opentv.app.record.ServerPhase
import com.opentv.app.ui.theme.Accent
import com.opentv.app.ui.theme.FavoriteGold
import com.opentv.app.ui.theme.Glass
import com.opentv.app.ui.theme.LiveRed
import com.opentv.app.ui.theme.PausedAmber
import com.opentv.app.ui.theme.PlayingGreen
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class Panel { None, Settings, Channels, Quality, Record }

private const val CONTROLS_TIMEOUT_MS = 3500L
private const val HUD_TIMEOUT_MS = 1300L

/** The dark of the icon on the orange play button. */
private val OnAccent = Color(0xFF240E00)
private val TileWidth = 84.dp

/** The full-screen panels have no background; this soft shadow keeps their text readable on any picture. */
private val OverlayShadow = Shadow(color = Color.Black.copy(alpha = 0.9f), offset = Offset(0f, 2f), blurRadius = 8f)

/** State shared by the two layouts (inline and full screen), so switching between them loses nothing. */
@Stable
private class PlayerUi {
    var fullscreen by mutableStateOf(false)
    var panel by mutableStateOf(Panel.None)
    var controlsVisible by mutableStateOf(true)
    var interaction by mutableLongStateOf(0L)
    var hud by mutableStateOf<Hud?>(null)
    var brightnessTouched by mutableStateOf(false)

    /** Starts the recording the viewer chose in the Record panel (set by the video, which owns the permission prompt). */
    var recordHandler: (RecordMode, RecordPlan) -> Unit = { _, _ -> }

    fun poke() {
        controlsVisible = true
        interaction++
    }
}

/**
 * The player. It opens "inline" like the web version: the video on top and the channel list below,
 * in portrait. The full-screen button switches to a landscape, immersive layout where the channels
 * are a strip along the bottom edge.
 */
@Composable
fun PlayerScreen(
    vm: MainViewModel,
    inPip: Boolean,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
) {
    val pm = vm.playback
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current
    val ui = remember { PlayerUi() }

    // Leaving the player: give back the orientation, the system bars and the screen brightness.
    DisposableEffect(Unit) {
        val previous = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            val window = activity?.window
            activity?.requestedOrientation = previous
            if (window != null) {
                WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
                if (ui.brightnessTouched) {
                    window.attributes = window.attributes.also {
                        it.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                }
            }
        }
    }
    // Inline = portrait with the system bars; full screen = landscape and immersive.
    DisposableEffect(ui.fullscreen) {
        val fullscreen = ui.fullscreen
        activity?.requestedOrientation =
            if (fullscreen) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val window = activity?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            if (fullscreen) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }

    // Auto-hide the controls while playing (not while a full-screen panel is open).
    LaunchedEffect(ui.controlsVisible, ui.interaction, pm.playWhenReady, ui.panel, ui.fullscreen) {
        val blocked = ui.fullscreen && ui.panel != Panel.None
        if (ui.controlsVisible && pm.playWhenReady && !blocked) {
            delay(CONTROLS_TIMEOUT_MS)
            ui.controlsVisible = false
        }
    }
    // Auto-dismiss the toast.
    LaunchedEffect(ui.hud?.id) {
        val hud = ui.hud
        if (hud != null) {
            delay(maxOf(HUD_TIMEOUT_MS, hud.holdMs))
            ui.hud = null
        }
    }
    // What happened to a recording ("Recording saved", "... storage is almost full"): said once, whichever screen it ends on.
    LaunchedEffect(vm.recorder.notice, inPip) {
        // (In the floating window nothing but the picture is drawn: keep the message for when the app is back.)
        if (!inPip) vm.recorder.consumeNotice()?.let { ui.hud = Hud(it, holdMs = 3500L) }
    }
    // Clap control: MainViewModel changes the channel; here we only flash what happened.
    var clapsSeen by remember { mutableIntStateOf(vm.clap.actionCount) }
    LaunchedEffect(vm.clap.actionCount) {
        if (vm.clap.actionCount == clapsSeen) return@LaunchedEffect
        clapsSeen = vm.clap.actionCount
        when (vm.clap.lastAction) {
            ClapAction.NEXT_CHANNEL -> ui.hud = Hud("Clap: next channel")
            ClapAction.PREVIOUS_CHANNEL -> ui.hud = Hud("Clap: previous channel")
            null -> Unit
        }
    }

    // Back: close an open panel first; in full screen leave full screen; inline falls through to the app's navigation.
    BackHandler(enabled = ui.panel != Panel.None) { ui.panel = Panel.None }
    BackHandler(enabled = ui.fullscreen && ui.panel == Panel.None) { ui.fullscreen = false }

    when {
        inPip -> Box(Modifier.fillMaxSize().background(Color.Black)) { PlayerVideo(pm) }
        ui.fullscreen -> FullscreenLayout(vm, ui, onBack, onEnterPip)
        else -> InlineLayout(vm, ui, onBack, onEnterPip)
    }
}

@Composable
private fun PlayerVideo(pm: PlaybackManager) {
    VideoSurface(
        player = pm.player,
        mode = pm.scaleMode,
        videoWidth = pm.videoWidth,
        videoHeight = pm.videoHeight,
        pixelRatio = pm.pixelRatio,
    )
}

// ------------------------------------------------------------------------------------------
// Layouts
// ------------------------------------------------------------------------------------------

/** Video on top, channel list underneath (side by side if the window happens to be wide). */
@Composable
private fun InlineLayout(vm: MainViewModel, ui: PlayerUi, onBack: () -> Unit, onEnterPip: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    // Surface sets the default text colour for everything below the video.
    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize().systemBarsPadding()) {
                    VideoStage(vm, ui, onBack, onEnterPip, Modifier.weight(1.6f).fillMaxHeight())
                    InlineBrowser(vm, ui, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    VideoStage(vm, ui, onBack, onEnterPip, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    InlineBrowser(vm, ui, Modifier.weight(1f).fillMaxWidth().navigationBarsPadding().imePadding())
                }
            }
        }
    }
}

/**
 * Landscape, immersive. Settings slide in from the right; the channels come up along the bottom.
 * Neither has a panel behind it: only icons, logos and text over the picture.
 */
@Composable
private fun FullscreenLayout(vm: MainViewModel, ui: PlayerUi, onBack: () -> Unit, onEnterPip: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VideoStage(vm, ui, onBack, onEnterPip, Modifier.fillMaxSize())

        // ---- settings, quality and record: panels from the right edge (text only, no background) ----
        SidePanel(ui.panel == Panel.Settings, Modifier.align(Alignment.CenterEnd)) {
            PanelHeader("Settings", GlassColors) { ui.panel = Panel.None }
            SettingsPanel(vm, GlassColors, glass = true, onToast = { ui.hud = it })
        }
        SidePanel(ui.panel == Panel.Quality, Modifier.align(Alignment.CenterEnd)) {
            PanelHeader("Quality", GlassColors) { ui.panel = Panel.None }
            QualityPanel(vm.playback, GlassColors) { ui.panel = Panel.None }
        }
        SidePanel(ui.panel == Panel.Record, Modifier.align(Alignment.CenterEnd)) {
            PanelHeader("Record", GlassColors) { ui.panel = Panel.None }
            RecordChooserPanel(
                recorder = vm.recorder,
                text = GlassColors.text,
                muted = GlassColors.muted,
                accent = GlassColors.accent,
                error = Color(0xFFFFB4AB),
                onChoose = { mode, plan -> ui.recordHandler(mode, plan) },
                onConnect = {
                    ui.panel = Panel.None
                    vm.navigate(Screen.Cloud)
                },
            )
        }

        // ---- channels: strip along the bottom edge ----
        AnimatedVisibility(
            visible = ui.panel == Panel.Channels,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ChannelStrip(vm) { ui.panel = Panel.None }
        }
    }
}

/** A full-screen panel that slides in from the right edge: no background, text with a soft shadow. */
@Composable
private fun SidePanel(visible: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInHorizontally(initialOffsetX = { it / 3 }),
        exit = fadeOut() + slideOutHorizontally(targetOffsetX = { it / 3 }),
        modifier = modifier,
    ) {
        ProvideTextStyle(TextStyle(shadow = OverlayShadow)) {
            Column(
                Modifier
                    .width(340.dp)
                    .fillMaxHeight()
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                Column(Modifier.safeDrawingPadding()) { content() }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// The video with its gestures, status and controls (used by both layouts)
// ------------------------------------------------------------------------------------------

@Composable
private fun VideoStage(
    vm: MainViewModel,
    ui: PlayerUi,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
    modifier: Modifier,
) {
    val pm = vm.playback
    val lib = vm.library
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val fullscreen = ui.fullscreen
    // Live stream with enough history: show the rewind bar.
    val shiftShown = pm.timeShiftMs >= TimeShift.MIN_USEFUL_MS

    // Touch gestures (the rules are in player/GestureEngine.kt; PlayerGestures does what they ask for)
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val controlsBridge = remember(ui) {
        object : ControlsBridge {
            private var panelBefore = Panel.None
            private var visibleBefore = true

            override fun singleTap() {
                panelBefore = ui.panel
                visibleBefore = ui.controlsVisible
                if (ui.fullscreen && ui.panel != Panel.None) ui.panel = Panel.None
                else ui.controlsVisible = !ui.controlsVisible
            }

            override fun restoreAfterDoubleTap() {
                ui.panel = panelBefore
                ui.controlsVisible = visibleBefore
            }

            override fun poke() = ui.poke()

            override fun toast(hud: Hud) {
                ui.hud = hud
            }

            override fun brightnessTouched() {
                ui.brightnessTouched = true
            }
        }
    }
    val gestures = remember(pm, view, scope, controlsBridge) {
        PlayerGestures(
            pm = pm,
            scope = scope,
            view = view,
            audio = audio,
            window = { activity?.window },
            systemBrightness = {
                try {
                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                } catch (e: Settings.SettingNotFoundException) {
                    0.5f
                }
            },
            controls = controlsBridge,
        )
    }

    // ---- the aspect-ratio feature: cycle the video scaling mode and flash its name ----
    fun cycleScale() {
        val mode = pm.cycleScaleMode()
        ui.hud = Hud(
            title = mode.label,
            detail = VideoLayout.toastDetail(mode, pm.videoWidth, pm.videoHeight, pm.pixelRatio),
            mode = mode,
        )
        ui.poke()
    }

    // ---- record: saves the stream itself (not the screen), whatever way the picture is shown ----
    val recorder = vm.recorder
    var pendingRecord by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        // Recording works with or without the notification, so it starts whatever the answer was.
        pendingRecord?.invoke()
        pendingRecord = null
    }

    fun beginRecording(mode: RecordMode, plan: RecordPlan) {
        ui.panel = Panel.None
        val ch = pm.channel ?: return
        val url = pm.currentStreamUrl ?: return
        val height = pm.videoHeight
        val behind = pm.behindLiveMs
        val begin = {
            val result = recorder.start(ch, url, height, behind, mode, plan)
            ui.hud = when (result) {
                StartResult.FULL -> Hud("Two recordings are already running", "Stop one first, then start this one", holdMs = 3200L)
                StartResult.ALREADY -> Hud("This channel is already being recorded", holdMs = 2600L)
                StartResult.NOT_READY -> Hud("Server recording is not ready", "Choose \"On the server\" again and enter the access code", holdMs = 3200L)
                else -> {
                    val timer = RecordPlanForm.describe(plan)
                    if (mode == RecordMode.SERVER) {
                        Hud("Recording on the server", timer ?: "It keeps going even if your phone goes offline", holdMs = 2600L)
                    } else {
                        Hud("Recording started", timer ?: "Saved in the Movies/OpenTV folder of your phone", holdMs = 2600L)
                    }
                }
            }
            ui.poke()
        }
        if (recorder.shouldAskNotificationPermission()) {
            recorder.markNotificationPermissionAsked()
            pendingRecord = begin
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            begin()
        }
    }

    fun toggleRecord() {
        val ch = pm.channel ?: return
        if (recorder.isRecording(ch.id)) {
            recorder.stop(ch.id)
            ui.poke()
            return
        }
        if (pm.currentStreamUrl == null) return
        // Two recordings are the most: say so before the viewer picks where to record.
        if (recorder.canStart(ch.id) == StartResult.FULL) {
            ui.hud = Hud("Two recordings are already running", "Stop one first, then start this one", holdMs = 3200L)
            ui.poke()
            return
        }
        // "On this phone" or "On the server": a panel like the settings (beside the picture in full screen, under it otherwise)
        ui.panel = if (ui.panel == Panel.Record) Panel.None else Panel.Record
        ui.poke()
    }
    SideEffect { ui.recordHandler = { mode, plan -> beginRecording(mode, plan) } }

    Box(modifier.background(Color.Black).clipToBounds()) {
        // The picture follows the finger while it is dragged sideways (a channel swipe), fading and shrinking a little.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val dx = gestures.swipeDx
                    translationX = GestureMath.swipeShift(dx)
                    alpha = GestureMath.swipeAlpha(dx, size.width)
                    scaleX = GestureMath.swipeScale(dx, size.width)
                    scaleY = scaleX
                },
        ) {
            PlayerVideo(pm)
        }

        // ---- gesture layer: tap = controls, double tap = +-10 s (sides) or play / pause (middle),
        //      swipe left/right = channel, swipe up/down = volume (right) / brightness (left) ----
        Box(Modifier.fillMaxSize().playerGestures(gestures, ignoreTopBottomEdges = fullscreen))

        // ---- status: loading / error. While a channel is being opened its own logo is shown ----
        val controlsShown = ui.controlsVisible && !(fullscreen && ui.panel != Panel.None)
        val opening = if (pm.isLoading && pm.errorMessage == null && pm.recording == null) {
            pm.tuning ?: pm.channel?.toRef()
        } else {
            null
        }
        if (pm.errorMessage != null) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // (the small picture has no room for the icon)
                if (fullscreen) Icon(Icons.Filled.ErrorOutline, null, Modifier.size(36.dp), Accent)
                val name = pm.channel?.name
                if (!controlsShown && name != null) {
                    Text(name, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(pm.errorMessage ?: "", color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { pm.retry() }) { Text("Retry") }
                    if (pm.recording == null && pm.playlist.size > 1) {
                        OutlinedButton(onClick = { pm.step(1) }) { Text("Next channel", color = Color.White) }
                    }
                }
            }
        } else if (opening != null) {
            // With the controls up the logo sits in the middle button's place (below).
            if (!controlsShown && ui.hud == null) {
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ChannelLogo(opening, !pm.dataSaver, Modifier.size(64.dp))
                    Text(opening.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    CircularProgressIndicator(Modifier.size(24.dp), color = Accent, strokeWidth = 3.dp)
                }
            }
        } else if (pm.isLoading || pm.isBuffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Accent)
        }

        // ---- toast with the current scaling mode (also used for volume / brightness / channel) ----
        HudToast(ui.hud, Modifier.align(Alignment.Center))

        // ---- controls ----
        AnimatedVisibility(
            visible = controlsShown,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().then(if (fullscreen) Modifier.safeDrawingPadding() else Modifier)) {
                // top bar: back (inline) / leave full screen, title, favourite, settings
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = {
                        if (fullscreen) {
                            ui.panel = Panel.None
                            ui.fullscreen = false
                        } else onBack()
                    }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            if (fullscreen) "Exit full screen" else "Back",
                            tint = Color.White,
                        )
                    }
                    Text(
                        pm.channel?.name ?: "",
                        Modifier.weight(1f).padding(horizontal = 4.dp).ticker(),
                        color = Color.White,
                        fontSize = if (fullscreen) 18.sp else 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    val ch = pm.channel
                    if (ch != null) {
                        // data used so far (with the controls hidden it floats in the corner instead, see below)
                        if (pm.showDataUsage) DataUsageText(pm, withRate = fullscreen, Modifier.padding(horizontal = 4.dp))
                        val fav = lib.isFavorite(ch.id)
                        IconButton(onClick = { lib.toggleFavorite(ch.toRef()); ui.poke() }) {
                            Icon(
                                if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                                if (fav) "Remove favorite" else "Add favorite",
                                tint = if (fav) FavoriteGold else Color.White,
                            )
                        }
                    }
                    IconButton(onClick = {
                        ui.panel = if (ui.panel == Panel.Settings) Panel.None else Panel.Settings
                        ui.poke()
                    }) {
                        Icon(Icons.Filled.Settings, "Settings", tint = Color.White)
                    }
                }

                // centre transport. It fades out while a toast is showing, so the toast is never drawn
                // on top of / underneath the play-pause buttons.
                AnimatedVisibility(
                    visible = ui.hud == null && pm.errorMessage == null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    // In the small inline picture the transport moves up a little to make room for the rewind bar.
                    modifier = Modifier
                        .align(Alignment.Center)
                        .then(if (!fullscreen && shiftShown) Modifier.offset(y = (-14).dp) else Modifier),
                ) {
                    val side = if (fullscreen) 52.dp else 40.dp
                    val middle = if (fullscreen) 68.dp else 48.dp
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (fullscreen) 28.dp else 20.dp),
                    ) {
                        IconButton(
                            onClick = { pm.step(-1); ui.poke() },
                            Modifier.size(side).background(Color.Black.copy(alpha = 0.38f), CircleShape),
                        ) {
                            Icon(Icons.Filled.SkipPrevious, "Previous channel", Modifier.size(side - 18.dp), Color.White)
                        }
                        if (opening != null) {
                            Box(Modifier.size(middle + 8.dp), contentAlignment = Alignment.Center) {
                                ChannelLogo(opening, !pm.dataSaver, Modifier.size(middle - 8.dp), shape = CircleShape)
                                CircularProgressIndicator(Modifier.fillMaxSize(), color = Accent, strokeWidth = 3.dp)
                            }
                        } else {
                            IconButton(
                                onClick = { pm.togglePlay(); ui.poke() },
                                Modifier.size(middle).background(Accent, CircleShape),
                            ) {
                                Icon(
                                    if (pm.playWhenReady) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    if (pm.playWhenReady) "Pause" else "Play",
                                    Modifier.size(middle - 22.dp),
                                    OnAccent,
                                )
                            }
                        }
                        IconButton(
                            onClick = { pm.step(1); ui.poke() },
                            Modifier.size(side).background(Color.Black.copy(alpha = 0.38f), CircleShape),
                        ) {
                            Icon(Icons.Filled.SkipNext, "Next channel", Modifier.size(side - 18.dp), Color.White)
                        }
                    }
                }

                // bottom: the rewind bar (when the stream allows it), then badges on the left and actions on the
                // right (the scale toggle is the last, bottom-right item)
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))),
                ) {
                    if (shiftShown) TimeShiftBar(pm, ui)
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (shiftShown && !TimeShift.isLive(pm.behindLiveMs)) {
                                Badge("GO LIVE", Color.White) { pm.goLive(); ui.poke() }
                            } else {
                                Badge("\u25CF LIVE", Color.White, fill = LiveRed)
                            }
                            // (the small inline picture is narrow: with GO LIVE showing, the quality badge makes way for the buttons)
                            val crowded = !fullscreen && shiftShown && !TimeShift.isLive(pm.behindLiveMs)
                            // tapping the resolution opens the quality list (it used to be in the settings)
                            val qualityLabel = if (pm.videoHeight > 0) "${pm.videoHeight}p" else if (pm.videoHeights.isNotEmpty()) "Auto" else null
                            if (qualityLabel != null && !crowded) {
                                Badge(qualityLabel, Color.White.copy(alpha = 0.9f)) {
                                    ui.panel = if (ui.panel == Panel.Quality) Panel.None else Panel.Quality
                                    ui.poke()
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (fullscreen) {
                                val previous = previousChannel(vm)
                                if (previous != null) {
                                    IconButton(onClick = { pm.play(previous); ui.poke() }) {
                                        Icon(Icons.Filled.SwapHoriz, "Last channel: ${previous.name}", tint = Color.White)
                                    }
                                }
                                IconButton(onClick = {
                                    ui.panel = if (ui.panel == Panel.Channels) Panel.None else Panel.Channels
                                    ui.poke()
                                }) {
                                    Icon(Icons.AutoMirrored.Filled.List, "Channels", tint = Color.White)
                                }
                            }
                            if (pm.channel != null) {
                                RecordButton(active = recorder.isRecording(pm.channel?.id ?: ""), onClick = { toggleRecord() })
                            }
                            IconButton(onClick = onEnterPip) {
                                Icon(Icons.Filled.PictureInPictureAlt, "Picture in picture", tint = Color.White)
                            }
                            IconButton(onClick = {
                                ui.panel = Panel.None
                                ui.fullscreen = !fullscreen
                                ui.poke()
                            }) {
                                Icon(
                                    if (fullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                    if (fullscreen) "Exit full screen" else "Full screen",
                                    tint = Color.White,
                                )
                            }
                            ScaleToggleButton(mode = pm.scaleMode, onClick = { cycleScale() })
                        }
                    }
                }
            }
        }

        // ---- recording: a small "REC" pill under the top bar (also when the controls are hidden) ----
        if (recorder.lives.isNotEmpty() && !(fullscreen && ui.panel != Panel.None)) {
            Box(
                Modifier.fillMaxSize().then(if (fullscreen) Modifier.safeDrawingPadding() else Modifier),
                contentAlignment = Alignment.TopStart,
            ) {
                RecPill(recorder, pm.channel?.id, Modifier.padding(start = 12.dp, top = if (controlsShown) 50.dp else 8.dp))
            }
        }

        // ---- status pills over the picture (not while a full-screen panel is open) ----
        if (pm.channel != null && !(fullscreen && ui.panel != Panel.None)) {
            val insets = if (fullscreen) Modifier.safeDrawingPadding() else Modifier
            // Data used: top-right corner, shown here only while the controls are hidden
            // (with the controls it sits in their top bar).
            if (pm.showDataUsage && !controlsShown) {
                Box(Modifier.fillMaxSize().then(insets), contentAlignment = Alignment.TopEnd) {
                    DataUsageText(pm, withRate = fullscreen, Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
            // No internet: say so, and how long the stored video will last.
            val offlineNote = OfflineNote.message(pm.isOnline, pm.bufferedMs)
            if (offlineNote != null) {
                Box(Modifier.fillMaxSize().then(insets), contentAlignment = Alignment.TopCenter) {
                    Text(
                        offlineNote,
                        Modifier
                            .padding(top = 52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // ---- gesture feedback: volume / brightness bars, seek flash, swipe hint, "Undo" (on top of everything) ----
        GestureOverlays(gestures, fullscreen)
    }
}

/** Red dot = start recording; red square = stop (the channel being watched is being recorded). */
@Composable
private fun RecordButton(active: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (active) {
            Box(Modifier.size(26.dp).background(LiveRed, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Stop, "Stop recording", Modifier.size(17.dp), Color.White)
            }
        } else {
            Icon(Icons.Filled.FiberManualRecord, "Record", tint = LiveRed)
        }
    }
}

/** One "● REC 1:25 · 12.4 MB" pill for each recording that runs (they name their channel when it is not the one on screen). */
@Composable
private fun RecPill(recorder: RecordingManager, watchedChannelId: String?, modifier: Modifier = Modifier) {
    val lives = recorder.lives
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (live in lives) {
            RecPillRow(
                live,
                showName = live.channelId != watchedChannelId || lives.size > 1,
                onTogglePause = { recorder.setPaused(live.channelId, !live.paused) },
            )
        }
    }
}

@Composable
private fun RecPillRow(live: RecordingManager.Live, showName: Boolean, onTogglePause: () -> Unit) {
    val blink = rememberInfiniteTransition(label = "rec")
    val dotAlpha by blink.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "recDot",
    )
    Row(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The dot blinks while recording; it stops (amber) while nothing is being kept: paused or on a break.
        val dotColor = if (live.skipping || live.paused) PausedAmber else LiveRed.copy(alpha = dotAlpha)
        Box(Modifier.size(8.dp).background(dotColor, CircleShape))
        val where = if (live.mode == RecordMode.SERVER) "REC server " else "REC "
        val phase = when (live.serverPhase) {
            ServerPhase.STARTING -> " · starting"
            ServerPhase.OFFLINE -> " · phone offline, server keeps recording"
            ServerPhase.UNREACHABLE -> " · server not answering"
            else -> ""
        }
        val timer = when {
            live.paused -> " · paused"
            live.skipping -> " · on a break"
            else -> ""
        }
        val countdown = RecordPlanForm.countdown(live.plan, live.timelineMs)?.let { " · $it" } ?: ""
        Text(
            where + RecordingFormat.duration(live.durationMs) + " · " + DataUsage.format(live.bytes) + timer + countdown + phase +
                if (showName) " · ${live.channelName}" else "",
            Modifier.padding(start = 6.dp).weight(1f, fill = false),
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (live.pausable && !live.stopping) {
            Text(
                if (live.paused) "Resume" else "Pause",
                Modifier
                    .padding(start = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.18f))
                    .clickable(onClick = onTogglePause)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/** "37.4 MB" (fullscreen adds the speed: "37.4 MB · 2.1 Mb/s"): how much data the picture has used. */
@Composable
private fun DataUsageText(pm: PlaybackManager, withRate: Boolean, modifier: Modifier = Modifier) {
    Text(
        DataUsage.label(pm.dataBytes, pm.dataRateBps, withRate),
        modifier,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        style = LocalTextStyle.current.copy(shadow = OverlayShadow),
    )
}

@Composable
private fun Badge(text: String, color: Color, fill: Color = Color.White.copy(alpha = 0.16f), onClick: (() -> Unit)? = null) {
    val shape = CircleShape
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .background(fill, shape)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

/**
 * Rewind live TV: drag left to go back up to two minutes (less if the channel's server keeps less history),
 * drag to the right end, tap LIVE or tap GO LIVE to return to live.
 */
@Composable
private fun TimeShiftBar(pm: PlaybackManager, ui: PlayerUi) {
    val available = pm.timeShiftMs
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: TimeShift.fractionOf(pm.behindLiveMs, available)
    val back = TimeShift.backFromFraction(fraction, available)
    val atLive = TimeShift.isLive(back)
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(TimeShift.format(available), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        SeekBar(
            fraction = fraction,
            onChange = { dragFraction = it; ui.poke() },
            onFinish = {
                dragFraction?.let { pm.seekBehindLive(TimeShift.backFromFraction(it, available)) }
                dragFraction = null
                ui.poke()
            },
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
        )
        Text(
            if (atLive) "LIVE" else TimeShift.format(back),
            color = if (atLive) Accent else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { pm.goLive(); ui.poke() }
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
    }
}

/** Thin seek bar: left end = as far back as allowed, right end = live. Tap to jump or drag. */
@Composable
internal fun SeekBar(fraction: Float, onChange: (Float) -> Unit, onFinish: () -> Unit, modifier: Modifier = Modifier) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val thumbPx = with(LocalDensity.current) { 14.dp.toPx() }
    val f = fraction.coerceIn(0f, 1f)
    val change by rememberUpdatedState(onChange)
    val finish by rememberUpdatedState(onFinish)
    Box(
        modifier
            .height(32.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { pos ->
                    change((pos.x / widthPx).coerceIn(0f, 1f))
                    finish()
                })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { pos -> change((pos.x / widthPx).coerceIn(0f, 1f)) },
                    onDragEnd = { finish() },
                    onDragCancel = { finish() },
                ) { pointer, _ ->
                    pointer.consume()
                    change((pointer.position.x / widthPx).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f)))
        Box(Modifier.fillMaxWidth(f).height(4.dp).clip(CircleShape).background(Accent))
        Box(
            Modifier
                .offset { IntOffset((f * widthPx - thumbPx / 2f).coerceIn(0f, (widthPx - thumbPx).coerceAtLeast(0f)).roundToInt(), 0) }
                .size(14.dp)
                .background(Accent, CircleShape),
        )
    }
}

// ------------------------------------------------------------------------------------------
// Inline: the channel list under the video (or the settings, when the gear is tapped)
// ------------------------------------------------------------------------------------------

@Composable
private fun InlineBrowser(vm: MainViewModel, ui: PlayerUi, modifier: Modifier) {
    val pm = vm.playback
    val lib = vm.library
    val cs = MaterialTheme.colorScheme
    val title = pm.playlistTitle.ifBlank { "Channels" }
    val list = pm.playlist

    var filter by remember { mutableStateOf("") }
    val shown = if (filter.isBlank()) list else list.filter { it.name.contains(filter.trim(), ignoreCase = true) }
    val playingId = pm.channel?.id
    val playingIndex = shown.indexOfFirst { it.id == playingId }

    // Always bring the channel that is playing into view, however long the list is.
    val listState = rememberLazyGridState()
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(playingIndex, ui.panel) {
        if (ui.panel != Panel.None || playingIndex < 0) return@LaunchedEffect
        if (placed) {
            listState.animateScrollToItem(playingIndex)
        } else {
            listState.scrollToItem(playingIndex)
            placed = true
        }
    }

    Column(modifier) {
        if (ui.panel == Panel.Settings) {
            val colors = themeColors()
            PanelHeader("Settings", colors) { ui.panel = Panel.None }
            SettingsPanel(vm, colors, glass = false, onToast = { ui.hud = it })
        } else if (ui.panel == Panel.Quality) {
            val colors = themeColors()
            PanelHeader("Quality", colors) { ui.panel = Panel.None }
            QualityPanel(pm, colors) { ui.panel = Panel.None }
        } else if (ui.panel == Panel.Record) {
            val colors = themeColors()
            PanelHeader("Record", colors) { ui.panel = Panel.None }
            RecordChooserPanel(
                recorder = vm.recorder,
                text = colors.text,
                muted = colors.muted,
                accent = colors.accent,
                error = cs.error,
                onChoose = { mode, plan -> ui.recordHandler(mode, plan) },
                onConnect = {
                    ui.panel = Panel.None
                    vm.navigate(Screen.Cloud)
                },
            )
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    Modifier.weight(1f).ticker(),
                    style = MaterialTheme.typography.titleLarge,
                    color = cs.onBackground,
                    maxLines = 1,
                )
                Text(
                    "${shown.size}",
                    Modifier.clip(CircleShape).background(cs.surfaceContainerHigh).padding(horizontal = 10.dp, vertical = 2.dp),
                    color = cs.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            val previous = previousChannel(vm)
            if (previous != null) {
                Row(
                    Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .clip(CircleShape)
                        .background(cs.surfaceContainerHigh)
                        .clickable { pm.play(previous) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.primary)
                    Text(
                        "Last channel: ${previous.name}",
                        Modifier.weight(1f, fill = false).ticker(),
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.onSurface,
                        maxLines = 1,
                    )
                }
            }
            SearchField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = "Filter",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (shown.isEmpty()) {
                Text(
                    if (filter.isBlank()) "No channels." else "No channel matches.",
                    Modifier.padding(24.dp),
                    color = cs.onSurfaceVariant,
                )
            } else {
                ChannelGrid(
                    vm,
                    shown,
                    Modifier.fillMaxWidth().weight(1f),
                    state = listState,
                ) { pm.play(it, list, title) }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------
// Full screen: channel strip (round logos, green ring on the channel that is playing)
// ------------------------------------------------------------------------------------------

/** The channel watched before this one (for the "last channel" button), when it still works. */
private fun previousChannel(vm: MainViewModel): ChannelRef? {
    val current = vm.playback.channel?.id ?: return null
    return vm.visible(vm.library.recents.toList()).firstOrNull { it.id != current }
}

/** What the strip over the picture shows. */
private sealed interface StripSource {
    data object Playlist : StripSource
    data object Recent : StripSource
    data object Favorites : StripSource
    data class Category(val id: String) : StripSource
}

@Composable
private fun ChannelStrip(vm: MainViewModel, onClose: () -> Unit) {
    val pm = vm.playback
    val lib = vm.library

    var menu by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf<StripSource>(StripSource.Playlist) }

    val playlistName = pm.playlistTitle.ifBlank { "Channels" }
    val chosen = source
    val categoryId = (chosen as? StripSource.Category)?.id
    val inCategory = remember(categoryId, vm.offer) {
        if (categoryId == null) emptyList() else CatalogFilter.select(vm.offer, BrowseSource.All, categoryId, "")
    }
    val sourceName = when (chosen) {
        StripSource.Playlist -> playlistName
        StripSource.Recent -> "Recent"
        StripSource.Favorites -> "Favorites"
        is StripSource.Category -> vm.genres.firstOrNull { it.id == chosen.id }?.name ?: chosen.id
    }
    val title = if (menu) "Live TV" else sourceName
    val items: List<ChannelRef> = when (chosen) {
        StripSource.Playlist -> pm.playlist
        StripSource.Recent -> lib.recents.toList()
        StripSource.Favorites -> lib.favorites.toList()
        is StripSource.Category -> inCategory
    }
    val playingId = pm.channel?.id

    // No panel behind it: only the icons, logos and names over the picture.
    ProvideTextStyle(TextStyle(shadow = OverlayShadow)) {
        Column(Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }) {
            Column(Modifier.safeDrawingPadding()) {
                // header: "<"  title  X
                Row(
                    Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!menu) {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to menu", tint = Glass.Text)
                        }
                    } else {
                        Box(Modifier.size(12.dp))
                    }
                    Text(
                        title,
                        Modifier.weight(1f).padding(horizontal = 4.dp),
                        color = Glass.Text,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Glass.Text) }
                }

                when {
                    menu -> LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            MenuTile(Icons.AutoMirrored.Filled.List, playlistName, pm.playlist.size) {
                                source = StripSource.Playlist; menu = false
                            }
                        }
                        item {
                            MenuTile(Icons.Filled.History, "Recent", lib.recents.size) {
                                source = StripSource.Recent; menu = false
                            }
                        }
                        item {
                            MenuTile(Icons.Filled.Star, "Favorites", lib.favorites.size) {
                                source = StripSource.Favorites; menu = false
                            }
                        }
                        // every category, the biggest first
                        items(vm.genres, key = { it.id }) { genre ->
                            MenuTile(genreStyle(genre.id).icon, genre.name, genre.count) {
                                source = StripSource.Category(genre.id); menu = false
                            }
                        }
                    }
                    items.isEmpty() -> Text(
                        "Nothing here yet.",
                        Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                        color = Glass.Muted,
                    )
                    else -> BoxWithConstraints(Modifier.fillMaxWidth()) {
                        // Padding of half the free width lets any tile, even the first or last, sit in the centre.
                        val sidePad = ((maxWidth - TileWidth) / 2).coerceAtLeast(12.dp)
                        val state = rememberLazyListState()
                        val playingIndex = items.indexOfFirst { it.id == playingId }

                        // The channel that is playing always comes into view, however long the list is.
                        var placed by remember { mutableStateOf(false) }
                        LaunchedEffect(playingIndex, items.size) {
                            if (playingIndex < 0) return@LaunchedEffect
                            if (placed) {
                                state.animateScrollToItem(playingIndex)
                            } else {
                                state.scrollToItem(playingIndex)
                                placed = true
                            }
                        }

                        LazyRow(
                            state = state,
                            contentPadding = PaddingValues(start = sidePad, end = sidePad, top = 6.dp, bottom = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(items) { ref ->
                                StripTile(
                                    ref = ref,
                                    playing = ref.id == playingId,
                                    showLogo = !pm.dataSaver,
                                    onClick = { pm.play(ref, items, sourceName) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Round white logo with the channel name under it; the playing channel gets a green ring. */
@Composable
private fun StripTile(ref: ChannelRef, playing: Boolean, showLogo: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .width(TileWidth)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(68.dp)
                .border(3.dp, if (playing) PlayingGreen else Color.Transparent, CircleShape)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            ChannelLogo(
                ref,
                showLogo,
                Modifier.fillMaxSize(),
                shape = CircleShape,
                background = Color.White,
                contentPadding = 8.dp,
            )
            if (!playing && ref.id in LocalMaybeOff.current) MaybeOffBadge(Modifier.align(Alignment.BottomCenter))
        }
        Text(
            ref.name,
            Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp).ticker(),
            color = if (playing) PlayingGreen else Glass.Text,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = if (playing) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** Entry of the strip's top-level menu (current list, Recent, Favorites). */
@Composable
private fun MenuTile(icon: ImageVector, label: String, count: Int, onClick: () -> Unit) {
    Column(
        Modifier
            .width(TileWidth)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(68.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(38.dp), tint = Glass.Text)
        }
        Text(
            label,
            Modifier.padding(top = 4.dp).ticker(),
            color = Glass.Text,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text("$count", color = Glass.Muted, fontSize = 10.sp)
    }
}

// ------------------------------------------------------------------------------------------
// Settings (drawn on glass in full screen, on the normal theme colours when inline)
// ------------------------------------------------------------------------------------------

internal class PanelColors(val text: Color, val muted: Color, val accent: Color)

private val GlassColors = PanelColors(Glass.Text, Glass.Muted, Glass.Accent)

@Composable
internal fun themeColors(): PanelColors {
    val cs = MaterialTheme.colorScheme
    return PanelColors(cs.onSurface, cs.onSurfaceVariant, cs.primary)
}

@Composable
private fun PanelHeader(title: String, colors: PanelColors, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = colors.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = colors.text) }
    }
}

@Composable
internal fun SettingsPanel(
    vm: MainViewModel,
    c: PanelColors,
    glass: Boolean,
    onToast: (Hud) -> Unit,
    header: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable ColumnScope.() -> Unit = {},
) {
    val pm = vm.playback
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.clap.updateEnabled(true) else onToast(Hud("Allow the microphone to use clap control"))
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        header()
        if (pm.audioOptions.size > 1) {
            SettingsGroup("Audio", Icons.AutoMirrored.Filled.VolumeUp, c, glass) {
                OptionRow("Auto", pm.audioOptions.none { it.selected }, c) { pm.selectAudio(null) }
                pm.audioOptions.forEachIndexed { i, o -> OptionRow(o.label, o.selected, c) { pm.selectAudio(i) } }
            }
        }
        if (pm.captionOptions.isNotEmpty()) {
            SettingsGroup("Captions", Icons.Filled.ClosedCaption, c, glass) {
                OptionRow("Off", !pm.captionsOn, c) { pm.selectCaption(null) }
                pm.captionOptions.forEachIndexed { i, o -> OptionRow(o.label, pm.captionsOn && o.selected, c) { pm.selectCaption(i) } }
            }
        }
        SettingsGroup("Playback", Icons.Filled.PlayCircle, c, glass) {
            SwitchRow("Data saver (max 480p, no logos)", pm.dataSaver, c, glass) { pm.updateDataSaver(it) }
            SwitchRow("Show data used on the picture", pm.showDataUsage, c, glass) { pm.updateShowDataUsage(it) }
            SwitchRow("Small floating window", vm.floatingEnabled, c, glass) { vm.updateFloating(it) }
            if (vm.floatingEnabled && !vm.overlayGranted) {
                Text(
                    "Switch on \"Display over other apps\" for OpenTV, then come back.",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    color = c.accent,
                    fontSize = 12.sp,
                )
            }
            Details(
                "Leaving this screen keeps the channel playing in a small window; leaving the app from the big screen " +
                    "pauses it. Drag to move, pinch to resize, \u2039 \u203A to change channel, tap to return, \u2715 to stop. " +
                    "Over other apps it needs \"Display over other apps\".",
                c,
            )
        }
        SettingsGroup("Smooth playback", Icons.Filled.Speed, c, glass) {
            listOf(0 to "Off (always at live)", 30 to "30 seconds behind live", 60 to "1 minute behind live", 120 to "2 minutes behind live")
                .forEach { (sec, label) ->
                    OptionRow(label, pm.bufferCushionSec == sec, c) { pm.updateBufferCushion(sec) }
                }
            Details("Plays a little behind live, so short internet drops do not stop the picture. Depends on the channel.", c)
        }
        SettingsGroup("Clap control", Icons.Filled.Mic, c, glass) {
            SwitchRow("Clap to change channel", vm.clap.enabled, c, glass) { on ->
                when {
                    !on -> vm.clap.updateEnabled(false)
                    vm.clap.hasPermission() -> vm.clap.updateEnabled(true)
                    else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            if (vm.clap.enabled) {
                listOf(0 to "Low sensitivity (firm claps)", 1 to "Medium sensitivity", 2 to "High sensitivity (soft claps)")
                    .forEach { (level, label) ->
                        OptionRow(label, vm.clap.sensitivity == level, c) { vm.clap.updateSensitivity(level) }
                    }
            }
            Details(
                "Clap twice for the next channel, three times for the previous one. The microphone only measures " +
                    "loudness; nothing is recorded or sent. Headphones work best, as loud speaker sound can trigger it.",
                c,
            )
            vm.clap.problem?.let { problem ->
                Text(problem, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Color(0xFFFFB4AB), fontSize = 12.sp)
            }
        }
        SettingsGroup("Recording", Icons.Filled.FiberManualRecord, c, glass) {
            listOf(
                RecordQuality.SAME_AS_PLAYING to "Same quality as the picture",
                RecordQuality.BEST to "Best available",
                RecordQuality.DATA_SAVER to "Data saver (max 480p)",
            ).forEach { (q, label) ->
                OptionRow(label, vm.recorder.quality == q, c) { vm.recorder.updateQuality(q) }
            }
            Details(
                "Saves the channel itself (not the screen) on your phone (Movies/OpenTV) or on the server, also in " +
                    "the background. It uses extra data while you watch. You find them under Recordings.",
                c,
            )
            if (vm.recorder.serverConfigured) {
                SwitchRow("Wi-Fi only download (server recording)", vm.recorder.wifiOnlyDownload, c, glass) {
                    vm.recorder.updateWifiOnlyDownload(it)
                }
                Details(
                    "While the server is still recording, downloading waits for Wi-Fi. A finished recording is always " +
                        "saved, on mobile data too.",
                    c,
                )
            }
        }
        SettingsGroup("Sleep timer", Icons.Filled.Bedtime, c, glass) {
            listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min").forEach { (m, label) ->
                OptionRow(label, pm.sleepMinutes == m, c) {
                    pm.setSleepTimer(m) { onToast(Hud("Sleep timer ended")) }
                }
            }
        }
        footer()
    }
}

/** The picture quality list: opened by the resolution badge ("720p") at the bottom of the picture. */
@Composable
private fun QualityPanel(pm: PlaybackManager, c: PanelColors, onPicked: () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        if (pm.videoHeights.isEmpty()) {
            Text(
                "This channel has only one quality.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                color = c.muted,
            )
        } else {
            OptionRow("Auto", pm.qualityCap == 0, c) {
                pm.updateQualityCap(0)
                onPicked()
            }
            pm.videoHeights.forEach { h ->
                OptionRow("${h}p", pm.qualityCap == h, c) {
                    pm.updateQualityCap(h)
                    onPicked()
                }
            }
        }
    }
}

/** A long explanation that stays out of the way until "Details" is tapped. */
@Composable
internal fun Details(text: String, c: PanelColors) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            Modifier.clip(CircleShape).clickable { open = !open }.padding(vertical = 8.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(if (open) "Hide details" else "Details", color = c.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = c.accent,
            )
        }
        if (open) Text(text, Modifier.padding(bottom = 6.dp), color = c.muted, fontSize = 12.sp)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, c: PanelColors, glass: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = c.text)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = if (glass) {
                SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Glass.Accent,
                    checkedBorderColor = Glass.Accent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color.White.copy(alpha = 0.25f),
                    uncheckedBorderColor = Color.White.copy(alpha = 0.6f),
                )
            } else {
                SwitchDefaults.colors()
            },
        )
    }
}

@Composable
internal fun OptionRow(label: String, selected: Boolean, c: PanelColors, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            color = if (selected) c.accent else c.text,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (selected) Icon(Icons.Filled.Check, null, tint = c.accent)
    }
}
