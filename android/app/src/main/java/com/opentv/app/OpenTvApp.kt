package com.opentv.app

import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.opentv.app.ui.AdminScreen
import com.opentv.app.ui.ChannelListScreen
import com.opentv.app.ui.HomeScreen
import com.opentv.app.ui.NowPlayingBar
import com.opentv.app.ui.PlayerScreen
import com.opentv.app.update.CheckingScreen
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

    BackHandler(enabled = vm.stack.size > 1) { vm.back() }

    // Playback was stopped while the player was showing: leave it.
    LaunchedEffect(screen, playback.hasSession) {
        if (screen is Screen.Player && !playback.hasSession) vm.back()
    }

    if (screen is Screen.Player) {
        PlayerScreen(vm, inPip = inPip, onBack = { vm.back() }, onEnterPip = onEnterPip)
    } else {
        // Surface sets the default text/icon colour (onBackground) for everything inside; without it
        // Compose falls back to black, which is invisible on the dark theme.
        Surface(
            Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Box(Modifier.weight(1f)) {
                    when (screen) {
                        Screen.Home -> HomeScreen(vm)
                        Screen.Admin -> AdminScreen(vm)
                        else -> ChannelListScreen(vm, screen)
                    }
                }
                if (playback.hasSession) {
                    NowPlayingBar(
                        title = playback.channel?.name ?: "Loading…",
                        onOpen = { vm.navigate(Screen.Player) },
                        onClose = { playback.stop() },
                    )
                }
            }
        }
    }
}
