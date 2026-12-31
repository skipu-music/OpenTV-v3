package com.opentv.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.opentv.app.BuildConfig
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import kotlinx.coroutines.delay

/**
 * The app's settings: the same playback settings the player's gear shows, with the theme on top and the privacy
 * policy, licences and version underneath.
 */
@Composable
fun SettingsScreen(vm: MainViewModel) {
    val colors = themeColors()
    var hud by remember { mutableStateOf<Hud?>(null) }
    LaunchedEffect(hud?.id) {
        val shown = hud
        if (shown != null) {
            delay(maxOf(1300L, shown.holdMs))
            hud = null
        }
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Settings", onBack = { vm.back() })
            SettingsPanel(
                vm = vm,
                c = colors,
                glass = false,
                onToast = { hud = it },
                header = {
                    SettingsGroup("Server recording", Icons.Filled.Cloud, colors, glass = false) {
                        LinkRow(
                            Icons.Filled.CloudUpload,
                            if (vm.recorder.ownServer != null) "Your Cloudflare server (connected)" else "Use your own free Cloudflare",
                        ) { vm.navigate(Screen.Cloud) }
                        if (vm.recorder.serverConfigured) {
                            LinkRow(Icons.Filled.Schedule, "Scheduled recording") { vm.navigate(Screen.Schedules) }
                        }
                    }
                    SettingsGroup("Appearance", Icons.Filled.Palette, colors, glass = false) {
                        OptionRow("Same as the phone", vm.darkOverride == null, colors) { vm.setDarkTheme(null) }
                        OptionRow("Dark", vm.darkOverride == true, colors) { vm.setDarkTheme(true) }
                        OptionRow("Light", vm.darkOverride == false, colors) { vm.setDarkTheme(false) }
                    }
                    SettingsGroup("Display and text size", Icons.Filled.FormatSize, colors, glass = false) {
                        ScaleSettings(vm, colors)
                    }
                },
                footer = {
                    SettingsGroup("About", Icons.Filled.Info, colors, glass = false) {
                        LinkRow(Icons.Filled.Lock, "Privacy policy") { vm.navigate(Screen.Privacy) }
                        LinkRow(Icons.Filled.Info, "Open-source licences") { vm.navigate(Screen.Licenses) }
                    }
                    Text(
                        "OpenTV ${BuildConfig.APP_VERSION_NAME}",
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.muted,
                    )
                },
            )
        }
        HudToast(hud, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
    }
}

@Composable
private fun LinkRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = cs.primary)
        Text(label, Modifier.weight(1f), color = cs.onBackground)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = cs.onSurfaceVariant)
    }
}
