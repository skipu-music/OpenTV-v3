package com.opentv.app.ui

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.opentv.app.player.VideoLayout
import com.opentv.app.ui.theme.Accent
import com.opentv.app.ui.theme.Glass
import com.opentv.app.ui.theme.LocalDarkTheme
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class Panel { None, Settings, Channels }

private const val CONTROLS_TIMEOUT_MS = 3500L
private const val HUD_TIMEOUT_MS = 1300L
private const val SWIPE_CHANNEL_PX = 160f

@Composable
fun PlayerScreen(
    vm: MainViewModel,
    inPip: Boolean,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
) {
    val pm = vm.playback
    val lib = vm.library
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableLongStateOf(0L) }
    var panel by remember { mutableStateOf(Panel.None) }
    var hud by remember { mutableStateOf<Hud?>(null) }
    var brightnessTouched by remember { mutableStateOf(false) }

    // Landscape + immersive while the player is on screen; restored on exit.
    DisposableEffect(Unit) {
        val window = activity?.window
        val previous = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            activity?.requestedOrientation = previous
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (brightnessTouched && window != null) {
                window.attributes = window.attributes.also {
                    it.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }
    }

    // Auto-hide the controls while playing and no panel is open.
    LaunchedEffect(controlsVisible, interaction, pm.playWhenReady, panel) {
        if (controlsVisible && pm.playWhenReady && panel == Panel.None) {
            delay(CONTROLS_TIMEOUT_MS)
            controlsVisible = false
        }
    }
    // Auto-dismiss the toast.
    LaunchedEffect(hud?.id) {
        if (hud != null) {
            delay(HUD_TIMEOUT_MS)
            hud = null
        }
    }

    BackHandler(enabled = panel != Panel.None) { panel = Panel.None }

    fun poke() {
        controlsVisible = true
        interaction++
    }

    // ---- the feature: cycle the video scaling mode and flash its name ----
    fun cycleScale() {
        val mode = pm.cycleScaleMode()
        hud = Hud(
            title = mode.label,
            detail = VideoLayout.toastDetail(mode, pm.videoWidth, pm.videoHeight, pm.pixelRatio),
            mode = mode,
        )
        poke()
    }

    // Volume / brightness gestures
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volumeLevel by remember { mutableFloatStateOf(0f) }
    var brightnessLevel by remember { mutableFloatStateOf(0.5f) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VideoSurface(
            player = pm.player,
            mode = pm.scaleMode,
            videoWidth = pm.videoWidth,
            videoHeight = pm.videoHeight,
            pixelRatio = pm.pixelRatio,
        )

        if (inPip) return@Box

        // ---- gesture layer: tap = controls, double tap = play/pause,
        //      swipe left/right = channel, swipe up/down = volume (right) / brightness (left) ----
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { if (panel != Panel.None) panel = Panel.None else controlsVisible = !controlsVisible },
                        onDoubleTap = { pm.togglePlay(); poke() },
                    )
                }
                .pointerInput(Unit) {
                    var axis = 0 // 0 undecided, 1 horizontal, 2 vertical
                    var accX = 0f
                    var accY = 0f
                    var startLeft = false
                    detectDragGestures(
                        onDragStart = { start ->
                            axis = 0; accX = 0f; accY = 0f
                            startLeft = start.x < size.width / 2f
                            volumeLevel = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
                            if (!brightnessTouched) {
                                val current = activity?.window?.attributes?.screenBrightness ?: -1f
                                brightnessLevel = if (current >= 0f) current else try {
                                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                                } catch (e: Settings.SettingNotFoundException) {
                                    0.5f
                                }
                            }
                        },
                        onDragEnd = {
                            if (axis == 1 && abs(accX) > SWIPE_CHANNEL_PX) {
                                pm.step(if (accX < 0) 1 else -1)
                                hud = Hud(if (accX < 0) "Next channel" else "Previous channel")
                            }
                            axis = 0
                        },
                        onDragCancel = { axis = 0 },
                    ) { change, drag ->
                        change.consume()
                        accX += drag.x; accY += drag.y
                        if (axis == 0 && (abs(accX) > 24f || abs(accY) > 24f)) axis = if (abs(accX) > abs(accY)) 1 else 2
                        if (axis == 2) {
                            val delta = -drag.y / size.height * 1.3f
                            if (startLeft) {
                                brightnessLevel = (brightnessLevel + delta).coerceIn(0.02f, 1f)
                                brightnessTouched = true
                                activity?.window?.let { w ->
                                    w.attributes = w.attributes.also { it.screenBrightness = brightnessLevel }
                                }
                                hud = Hud("Brightness ${(brightnessLevel * 100).roundToInt()}%")
                            } else {
                                volumeLevel = (volumeLevel + delta).coerceIn(0f, 1f)
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (volumeLevel * maxVolume).roundToInt(), 0)
                                hud = Hud("Volume ${(volumeLevel * 100).roundToInt()}%")
                            }
                        }
                    }
                },
        )

        // ---- status: spinner / error ----
        if (pm.errorMessage != null) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(pm.errorMessage ?: "", color = Color.White, textAlign = TextAlign.Center)
                Button(onClick = { pm.retry() }) { Text("Retry") }
            }
        } else if (pm.isLoading || pm.isBuffering) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Accent)
        }

        // ---- toast with the current scaling mode (also used for volume / brightness / channel) ----
        HudToast(hud, Modifier.align(Alignment.Center))

        // ---- controls ----
        AnimatedVisibility(
            visible = controlsVisible && panel == Panel.None,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                // top bar
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                    Text(
                        pm.channel?.name ?: "",
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val ch = pm.channel
                    if (ch != null) {
                        val fav = lib.isFavorite(ch.id)
                        IconButton(onClick = { lib.toggleFavorite(ch.toRef()); poke() }) {
                            Icon(
                                if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                                if (fav) "Remove favorite" else "Add favorite",
                                tint = if (fav) Accent else Color.White,
                            )
                        }
                    }
                    IconButton(onClick = { panel = if (panel == Panel.Settings) Panel.None else Panel.Settings; poke() }) {
                        Icon(Icons.Filled.Settings, "Settings", tint = Color.White)
                    }
                }

                // centre transport
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    IconButton(onClick = { pm.step(-1); poke() }, Modifier.size(52.dp)) {
                        Icon(Icons.Filled.SkipPrevious, "Previous channel", Modifier.size(34.dp), Color.White)
                    }
                    IconButton(
                        onClick = { pm.togglePlay(); poke() },
                        Modifier.size(68.dp).background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(50)),
                    ) {
                        Icon(
                            if (pm.playWhenReady) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            if (pm.playWhenReady) "Pause" else "Play",
                            Modifier.size(42.dp),
                            Color.White,
                        )
                    }
                    IconButton(onClick = { pm.step(1); poke() }, Modifier.size(52.dp)) {
                        Icon(Icons.Filled.SkipNext, "Next channel", Modifier.size(34.dp), Color.White)
                    }
                }

                // bottom bar: badges on the left, actions on the right (scale toggle is the last, bottom-right item)
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Badge("LIVE", Accent)
                        if (pm.videoHeight > 0) Badge("${pm.videoHeight}p", Color.White.copy(alpha = 0.7f))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        IconButton(onClick = { panel = if (panel == Panel.Channels) Panel.None else Panel.Channels; poke() }) {
                            Icon(Icons.AutoMirrored.Filled.List, "Channels", tint = Color.White)
                        }
                        IconButton(onClick = onEnterPip) {
                            Icon(Icons.Filled.PictureInPictureAlt, "Picture in picture", tint = Color.White)
                        }
                        ScaleToggleButton(mode = pm.scaleMode, onClick = { cycleScale() })
                    }
                }
            }
        }

        // ---- side panels: translucent "water glass" so the picture stays visible underneath ----
        // Remember the last panel so its content is still drawn while it slides out.
        var lastPanel by remember { mutableStateOf(Panel.Settings) }
        SideEffect { if (panel != Panel.None) lastPanel = panel }
        val shownPanel = if (panel != Panel.None) panel else lastPanel
        val dark = LocalDarkTheme.current
        val panelShape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp)
        AnimatedVisibility(
            visible = panel != Panel.None,
            enter = fadeIn() + slideInHorizontally(initialOffsetX = { it / 3 }),
            exit = fadeOut() + slideOutHorizontally(targetOffsetX = { it / 3 }),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Column(
                Modifier
                    .width(340.dp)
                    .fillMaxHeight()
                    .clip(panelShape)
                    .background(Glass.water(dark))
                    .border(1.dp, Glass.Border, panelShape)
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                Column(Modifier.safeDrawingPadding()) {
                    PanelHeader(if (shownPanel == Panel.Settings) "Settings" else "Channels") { panel = Panel.None }
                    when (shownPanel) {
                        Panel.Settings -> SettingsPanel(vm, onToast = { hud = it })
                        Panel.Channels -> ChannelsPanel(vm)
                        Panel.None -> Spacer(Modifier.size(0.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

// ------------------------------------------------------------------------------------------
// Panels (all text is white: they sit on translucent glass over the video)
// ------------------------------------------------------------------------------------------

@Composable
private fun PanelHeader(title: String, onClose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = Glass.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Glass.Text) }
    }
}

@Composable
private fun SettingsPanel(vm: MainViewModel, onToast: (Hud) -> Unit) {
    val pm = vm.playback
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        if (pm.videoHeights.isNotEmpty()) {
            SectionTitle("Quality")
            OptionRow("Auto", pm.qualityCap == 0) { pm.updateQualityCap(0) }
            pm.videoHeights.forEach { h -> OptionRow("${h}p", pm.qualityCap == h) { pm.updateQualityCap(h) } }
        }
        if (pm.audioOptions.size > 1) {
            SectionTitle("Audio")
            OptionRow("Auto", pm.audioOptions.none { it.selected }) { pm.selectAudio(null) }
            pm.audioOptions.forEachIndexed { i, o -> OptionRow(o.label, o.selected) { pm.selectAudio(i) } }
        }
        if (pm.captionOptions.isNotEmpty()) {
            SectionTitle("Captions")
            OptionRow("Off", !pm.captionsOn) { pm.selectCaption(null) }
            pm.captionOptions.forEachIndexed { i, o -> OptionRow(o.label, pm.captionsOn && o.selected) { pm.selectCaption(i) } }
        }
        SectionTitle("Playback")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Data saver (max 480p, no logos)", Modifier.weight(1f), color = Glass.Text)
            Switch(
                checked = pm.dataSaver,
                onCheckedChange = { pm.updateDataSaver(it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Glass.Accent,
                    checkedBorderColor = Glass.Accent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color.White.copy(alpha = 0.25f),
                    uncheckedBorderColor = Color.White.copy(alpha = 0.6f),
                ),
            )
        }
        SectionTitle("Sleep timer")
        listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min").forEach { (m, label) ->
            OptionRow(label, pm.sleepMinutes == m) {
                pm.setSleepTimer(m) { onToast(Hud("Sleep timer ended")) }
            }
        }
    }
}

@Composable
private fun ChannelsPanel(vm: MainViewModel) {
    val pm = vm.playback
    val lib = vm.library
    // Open scrolled to the channel that is playing.
    val current = pm.playlist.indexOfFirst { it.id == pm.channel?.id }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = current)
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 8.dp),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(pm.playlist) { ref ->
            ChannelRow(
                ref = ref,
                isPlaying = ref.id == pm.channel?.id,
                isFavorite = lib.isFavorite(ref.id),
                showLogo = !pm.dataSaver,
                onClick = { pm.play(ref) },
                onToggleFavorite = { lib.toggleFavorite(ref) },
                glass = true,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = Glass.Muted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun OptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .pointerInput(onClick) { detectTapGestures { onClick() } }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            color = if (selected) Glass.Accent else Glass.Text,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (selected) Icon(Icons.Filled.Check, null, tint = Glass.Accent)
    }
}
