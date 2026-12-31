package com.opentv.app

import androidx.compose.runtime.CompositionLocalProvider
import com.opentv.app.ui.LocalBars
import com.opentv.app.ui.BarsState
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.opentv.app.ui.Scaled
import com.opentv.app.ui.AdminScreen
import com.opentv.app.ui.AppTabBar
import com.opentv.app.ui.BrowseScreen
import com.opentv.app.ui.CloudScreen
import com.opentv.app.ui.ChannelListScreen
import com.opentv.app.ui.HomeScreen
import com.opentv.app.ui.IntroScreen
import com.opentv.app.ui.LicensesScreen
import com.opentv.app.ui.NowPlayingBar
import com.opentv.app.ui.OfflineBanner
import com.opentv.app.ui.PlayerScreen
import com.opentv.app.ui.PrivacyScreen
import com.opentv.app.ui.RecordingPlayerScreen
import com.opentv.app.ui.RecordingsScreen
import com.opentv.app.ui.ScheduleScreen
import com.opentv.app.ui.ServerStorageScreen
import com.opentv.app.ui.SettingsScreen
import com.opentv.app.update.ConnectScreen
import com.opentv.app.update.UpdateScreen

@Composable
fun OpenTvApp(vm: MainViewModel, inPip: Boolean, onEnterPip: () -> Unit) {
    val screen = vm.current
    val playback = vm.playback
    val updater = vm.updater

    // A pending update blocks everything: stop any stream and show only the update screen.
    LaunchedEffect(updater.shouldShow) { if (updater.shouldShow) playback.stop() }

    // The opening: only the video (with its sound), no still icon, no text. The update check runs behind it exactly
    // as before; when the video has ended and the check is still running, the video's last picture stays.
    if (IntroGate.showing(vm.introFinished, updater.isChecking, updater.shouldShow)) {
        IntroScreen(onFinished = { vm.finishIntro() })
        return
    }
    if (updater.shouldShow) {
        UpdateScreen(updater)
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
            title = { Scaled { Text("Keep watching in a small window?") } },
            text = {
                Scaled { Text(
                    "The channel can keep playing in a small window, also over other apps. Android needs " +
                        "\"Display over other apps\" on for OpenTV: tap Allow and switch it on.",
                ) }
            },
            confirmButton = { Scaled { TextButton(onClick = { vm.requestOverlayPermission() }) { Text("Allow") } } },
            dismissButton = { Scaled { TextButton(onClick = { vm.declineOverlay() }) { Text("Not now") } } },
        )
    }

    // Playback was stopped while the player was showing: leave it.
    LaunchedEffect(screen, playback.hasSession) {
        if ((screen is Screen.Player || screen is Screen.RecordingPlayer) && !playback.hasSession) vm.back()
    }

    // Each page keeps its place (scroll position, typed search) while the player or another page is on top of it.
    val pages = rememberSaveableStateHolder()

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

            // Scrolling a list on (finger up) slides the bar away so the whole list shows; a small scroll back brings it again.
            val density = LocalDensity.current
            val hider = remember(density) { ScrollHider(hideAfterPx = with(density) { 28.dp.toPx() }, showAfterPx = with(density) { 12.dp.toPx() }) }
            val bars = remember(hider) { BarsState(hider) }
            val scrollWatcher = remember(bars) {
                object : NestedScrollConnection {
                    // Finger down (any amount, even at the top of the list): the bars come back.
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (available.y > 0f) bars.scrolled(available.y)
                        return Offset.Zero // only watching: the list scrolls as usual
                    }

                    // Finger up: hide the bars only when the list really moved (a list that fits the screen keeps them).
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        if (consumed.y < 0f) bars.scrolled(consumed.y)
                        return Offset.Zero
                    }
                }
            }
            LaunchedEffect(screen) {
                bars.show()
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .then(if (tab == null) Modifier.navigationBarsPadding() else Modifier),
            ) {
                AnimatedVisibility(visible = !playback.isOnline, enter = expandVertically(), exit = shrinkVertically()) {
                    OfflineBanner()
                }
                Box(Modifier.weight(1f).nestedScroll(scrollWatcher)) {
                    CompositionLocalProvider(LocalBars provides bars) {
                        // A page comes in with a short fade and a small rise instead of jumping into place.
                        AnimatedContent(
                            targetState = screen,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = {
                                (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(tween(260)) { it / 48 }) togetherWith
                                    fadeOut(tween(60))
                            },
                            contentKey = { it.toString() },
                            label = "page",
                        ) { page ->
                            pages.SaveableStateProvider(page.toString()) {
                                when (page) {
                                    Screen.Home -> HomeScreen(vm)
                                    Screen.Browse -> BrowseScreen(vm)
                                    Screen.Admin -> AdminScreen(vm)
                                    Screen.Recordings -> RecordingsScreen(vm)
                                    Screen.ServerStorage -> ServerStorageScreen(vm)
                                    Screen.Settings -> SettingsScreen(vm)
                                    Screen.Schedules -> ScheduleScreen(vm)
                                    Screen.Cloud -> CloudScreen(vm)
                                    Screen.Privacy -> PrivacyScreen(vm)
                                    Screen.Licenses -> LicensesScreen(vm)
                                    else -> ChannelListScreen(vm, page)
                                }
                            }
                        }
                    }
                }
                // Something plays and the small window is not there to show it (switched off, or Android does not allow
                // it): this bar is then the way back to the player and the way to stop it. With the small window on,
                // the space is left to the list.
                if (playback.hasSession && !vm.smallWindowCoversPlayback) {
                    NowPlayingBar(
                        title = playback.channel?.name ?: playback.recording?.channelName ?: "Loading…",
                        recording = playback.recording != null,
                        onOpen = { vm.navigate(if (playback.recording != null) Screen.RecordingPlayer else Screen.Player) },
                        onClose = { playback.stop() },
                    )
                }
                if (tab != null) {
                    AnimatedVisibility(visible = bars.shown, enter = expandVertically(), exit = shrinkVertically()) {
                        AppTabBar(selected = tab, recording = vm.recorder.lives.isNotEmpty(), onSelect = { vm.selectTab(it) })
                    }
                    // While the bar is away the list still ends above the system's own navigation bar.
                    AnimatedVisibility(visible = !bars.shown, enter = expandVertically(), exit = shrinkVertically()) {
                        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                    }
                }
            }
        }
    }
}
