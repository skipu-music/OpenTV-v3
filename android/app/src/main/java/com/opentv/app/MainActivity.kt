package com.opentv.app

import com.opentv.app.ui.SizeTrialOverlay
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.opentv.app.ui.AppScale
import com.opentv.app.ui.LocalMaybeOff
import com.opentv.app.ui.theme.OpenTvTheme

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var inPip by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = vm.darkOverride ?: isSystemInDarkTheme()
            OpenTvTheme(dark) {
                AppScale(vm.scaleChoice) {
                    Box(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalMaybeOff provides vm.maybeOff) {
                            OpenTvApp(vm, inPip = inPip, onEnterPip = { enterPip() })
                            // above everything, only while a size slider in Settings is being moved
                            vm.sizeTrial?.let { SizeTrialOverlay(vm, it) }
                        }
                    }
                }
            }
        }
        // Started from the small floating window's notification. Not again after a recreate.
        if (savedInstanceState == null) handleOpenPlayerIntent(intent)
    }

    /** The app is already running (launchMode singleTask) and the small window or its notification is tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenPlayerIntent(intent)
    }

    /** The small floating window (or its notification) was tapped: show the big player. */
    private fun handleOpenPlayerIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) != true) return
        intent?.removeExtra(EXTRA_OPEN_PLAYER) // not again after a recreate
        vm.openNowPlaying()
    }

    /** The channel was playing when the app left for the "Display over other apps" page. */
    private var resumeOnReturn = false

    /** Coming back to the app: look for a newer release (throttled to every 30 minutes). */
    override fun onStart() {
        super.onStart()
        vm.updater.check()
        vm.updater.onAppForeground()
        vm.health.refresh()
        vm.onAppVisibleChanged(true)
        if (resumeOnReturn) {
            resumeOnReturn = false
            vm.playback.player.playWhenReady = true
        }
    }

    private fun enterPip() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val pb = vm.playback
        val ratio = if (pb.videoWidth > 0 && pb.videoHeight > 0) {
            pb.videoWidth * pb.pixelRatio / pb.videoHeight
        } else 16f / 9f
        // Android only accepts ratios between 1:2.39 and 2.39:1.
        val r = ratio.coerceIn(0.5f, 2.3f)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((r * 1000).toInt(), 1000))
            .build()
        try {
            enterPictureInPictureMode(params)
        } catch (e: IllegalStateException) {
            // PiP not allowed right now (e.g. disabled by the user); ignore.
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    /**
     * Leaving the app while the BIG player is open does not play on anywhere (no picture-in-picture, no small window):
     * the stream is paused. Only a channel that was already in the SMALL floating window plays on over the other apps.
     * (The player's own picture-in-picture button still works when the viewer taps it.)
     */
    override fun onStop() {
        super.onStop()
        vm.onAppVisibleChanged(false)
        if (!vm.floatingActive) {
            // A short visit to Android's "Display over other apps" page: carry on when the viewer is back.
            resumeOnReturn = vm.leavingForOverlayPage && vm.playback.player.playWhenReady
            vm.playback.pause()
        }
    }

    companion object {
        /** Extra of the intent that asks for the big player of what plays now. */
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
