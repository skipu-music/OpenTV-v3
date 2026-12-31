@file:OptIn(UnstableApi::class)

package com.opentv.app.ui

import android.view.LayoutInflater
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.RawResourceDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.opentv.app.IntroGate
import com.opentv.app.R
import kotlinx.coroutines.delay

/** The opening video's own background (it is one flat dark colour at the top and bottom edge); also the system's start screen colour. */
private val IntroBackground = Color(0xFF0A1014)

/**
 * The app's opening: the supplied OpenTV animation (res/raw/opentv_intro.mp4, which has no sound), played once, full
 * screen, with no controls and no other picture. It plays over whatever else is playing (no audio focus is taken, so a
 * song keeps going), pauses if the app is left meanwhile, and tells [onFinished] when it has ended or cannot be played.
 * After the end its last picture simply stays, until the screen is replaced.
 */
@Composable
fun IntroScreen(onFinished: () -> Unit) {
    val context = LocalContext.current
    val finished = rememberUpdatedState(onFinished)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Whether the app is on screen. Read from the lifecycle itself (a Compose effect keyed on a state would not
    // run while the app is stopped, which is exactly when the sound has to stop).
    val onScreen = remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    val player = remember {
        // (a phone whose hardware decoder refuses the portrait 1080p picture gets another decoder instead of no video)
        val renderers = DefaultRenderersFactory(context.applicationContext).setEnableDecoderFallback(true)
        ExoPlayer.Builder(context.applicationContext, renderers).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ false,
            )
            volume = 1f
            repeatMode = Player.REPEAT_MODE_OFF
            setMediaItem(MediaItem.fromUri(RawResourceDataSource.buildRawResourceUri(R.raw.opentv_intro)))
            playWhenReady = onScreen.value
            prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) finished.value()
            }

            override fun onPlayerError(error: PlaybackException) {
                finished.value() // no video: the app simply goes on (dark screen while the update check finishes)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    // Leaving the app while the opening plays silences it at once; coming back goes on.
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    onScreen.value = true
                    if (player.playbackState != Player.STATE_ENDED) player.playWhenReady = true
                }
                Lifecycle.Event.ON_STOP -> {
                    onScreen.value = false
                    player.playWhenReady = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // Never keep the viewer here for ever, whatever happens to the video (only time spent on screen counts).
    LaunchedEffect(Unit) {
        var waited = 0L
        while (waited < IntroGate.MAX_MS) {
            delay(250L)
            if (onScreen.value) waited += 250L
        }
        finished.value()
    }
    Box(Modifier.fillMaxSize().background(IntroBackground)) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_view, null, false) as PlayerView).apply {
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = false
                    setShutterBackgroundColor(IntroBackground.toArgb())
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { it.player = null },
        )
    }
}
