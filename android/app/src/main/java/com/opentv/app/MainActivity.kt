package com.opentv.app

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
                OpenTvApp(vm, inPip = inPip, onEnterPip = { enterPip() })
            }
        }
        // Started from a link to the web version ("Open by default"). Not again after a recreate.
        if (savedInstanceState == null) {
            handleLinkIntent(intent)
            handleOpenPlayerIntent(intent)
        }
    }

    /** The app is already running (launchMode singleTask) and a link is tapped. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLinkIntent(intent)
        handleOpenPlayerIntent(intent)
    }

    /** The small floating window (or its notification) was tapped: show the big player. */
    private fun handleOpenPlayerIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) != true) return
        intent?.removeExtra(EXTRA_OPEN_PLAYER) // not again after a recreate
        vm.openNowPlaying()
    }

    private fun handleLinkIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        intent?.data?.let { vm.handleLink(it) }
    }

    /** Coming back to the app: look for a newer release (throttled to every 30 minutes). */
    override fun onStart() {
        super.onStart()
        vm.updater.check()
        vm.updater.onAppForeground()
        vm.onAppVisibleChanged(true)
    }

    /** Pressing Home while a channel is playing shrinks it into a floating window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if ((vm.current is Screen.Player || vm.current is Screen.RecordingPlayer) && vm.playback.player.isPlaying) enterPip()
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
     * The stream is paused when the app leaves the screen (also when PiP is closed), except while the small floating
     * window shows it: that one plays on over the other apps.
     */
    override fun onStop() {
        super.onStop()
        vm.onAppVisibleChanged(false)
        if (!vm.floatingActive) vm.playback.pause()
    }

    companion object {
        /** Extra of the intent that asks for the big player of what plays now. */
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
