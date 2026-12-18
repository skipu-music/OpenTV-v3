package com.opentv.app

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.opentv.app.ui.AdminScreen
import com.opentv.app.ui.AppTabBar
import com.opentv.app.ui.BrowseScreen
import com.opentv.app.ui.ChannelListScreen
import com.opentv.app.ui.HomeScreen
import com.opentv.app.ui.NowPlayingBar
import com.opentv.app.ui.PlayerScreen
import com.opentv.app.ui.RecordingPlayerScreen
import com.opentv.app.ui.RecordingsScreen
import com.opentv.app.update.CheckingScreen
import com.opentv.app.update.ConnectScreen
import com.opentv.app.update.UpdateScreen

@Composable
fun OpenTvApp(vm: MainViewModel, inPip: Boolean, onEnterPip: () -> Unit) {
    val screen = vm.current
    val playback = vm.playback
    val updater = vm.updater

    // A pending update blocks everything: stop any stream and show only the update screen.
    LaunchedEffect(updater.shouldShow) { if (updater.shouldShow) playback.stop() }
    if (updater.shouldShow) {
        UpdateScreen(updater)
        return
    }
    if (updater.isChecking) {
        CheckingScreen()
        return
    }
    // Nothing saved from GitHub yet (new install / cleared data) and no internet: wait here until it arrives.
    if (updater.mustConnect) {
        ConnectScreen(updater)
        return
    }

    BackHandler(enabled = vm.stack.size > 1) { vm.back() }

    // Leaving the big player while a channel plays: offer the small floating window (asked once).
    if (vm.shouldAskOverlay) {
        AlertDialog(
            onDismissRequest = { vm.declineOverlay() },
            title = { Text("Keep watching in a small window?") },
            text = {
                Text(
                    "The channel can go on in a small window on top of the app's other screens, and on top of other " +
                        "apps. For that, Android needs \"Display over other apps\" switched on for OpenTV: tap Allow, then " +
                        "switch it on on the page that opens and come back. You can turn the small window off in the " +
                        "player's settings.",
                )
            },
            confirmButton = { TextButton(onClick = { vm.requestOverlayPermission() }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { vm.declineOverlay() }) { Text("Not now") } },
        )
    }

    // Playback was stopped while the player was showing: leave it.
    LaunchedEffect(screen, playback.hasSession) {
        if ((screen is Screen.Player || screen is Screen.RecordingPlayer) && !playback.hasSession) vm.back()
    }

    if (screen is Screen.Player) {
        PlayerScreen(vm, inPip = inPip, onBack = { vm.back() }, onEnterPip = onEnterPip)
    } else if (screen is Screen.RecordingPlayer) {
        RecordingPlayerScreen(vm, inPip = inPip, onEnterPip = onEnterPip)
    } else {
        // Surface sets the default text/icon colour (onBackground) for everything inside; without it
        // Compose falls back to black, which is invisible on the dark theme.
        Surface(
            Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            // The bottom bar (Home, Browse, Favorites, Recordings) draws under the system navigation bar itself;
            // screens without it keep clear of that bar by padding.
            val tab = NavTabs.tabOf(screen)
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .then(if (tab == null) Modifier.navigationBarsPadding() else Modifier),
            ) {
                Box(Modifier.weight(1f)) {
                    when (screen) {
                        Screen.Home -> HomeScreen(vm)
                        Screen.Browse -> BrowseScreen(vm)
                        Screen.Admin -> AdminScreen(vm)
                        Screen.Recordings -> RecordingsScreen(vm)
                        else -> ChannelListScreen(vm, screen)
                    }
                }
                if (playback.hasSession) {
                    NowPlayingBar(
                        title = playback.channel?.name ?: playback.recording?.channelName ?: "Loading…",
                        label = if (playback.recording != null) "▶ REC" else "● LIVE",
                        onOpen = { vm.navigate(if (playback.recording != null) Screen.RecordingPlayer else Screen.Player) },
                        onClose = { playback.stop() },
                    )
                }
                if (tab != null) {
                    AppTabBar(selected = tab, recording = vm.recorder.lives.isNotEmpty(), onSelect = { vm.selectTab(it) })
                }
            }
        }
    }
}
