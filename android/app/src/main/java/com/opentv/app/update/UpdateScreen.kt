package com.opentv.app.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.BuildConfig

/** Shown for a moment at launch while the app asks the server whether a newer version exists. */
@Composable
fun CheckingScreen() {
    val cs = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("OpenTV", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = cs.primary)
            Spacer(Modifier.height(20.dp))
            CircularProgressIndicator(Modifier.size(32.dp))
            Spacer(Modifier.height(12.dp))
            Text("Checking for updates…", color = cs.onSurfaceVariant)
        }
    }
}

/**
 * Full-screen update notice. For a mandatory update it is the ONLY thing the app shows:
 * no channels, no player, until the new version is installed.
 */
@Composable
fun UpdateScreen(updater: UpdateManager) {
    val cs = MaterialTheme.colorScheme
    val info = updater.info ?: return

    val busy = updater.downloading || updater.installing
    val buttonLabel = when {
        updater.downloading && updater.progress in 0..99 -> "Downloading… ${updater.progress}%"
        updater.downloading -> "Downloading…"
        updater.installing -> "Installing…"
        updater.error != null -> "Try again"
        else -> "Install update"
    }

    Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.SystemUpdate, contentDescription = null, modifier = Modifier.size(72.dp), tint = cs.primary)
            Spacer(Modifier.height(16.dp))
            Text(
                if (info.force) "Update required" else "Update available",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = cs.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "OpenTV ${info.versionName} is ready. You are using ${BuildConfig.APP_VERSION_NAME}." +
                    if (info.force) " Please update to keep watching." else "",
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (info.notes.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                Text("What's new", fontWeight = FontWeight.SemiBold, color = cs.onBackground)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                    Text(info.notes, color = cs.onSurface, textAlign = TextAlign.Center)
                }
            }

            Spacer(Modifier.height(24.dp))
            if (busy) {
                if (updater.downloading && updater.progress in 0..100) {
                    LinearProgressIndicator(progress = { updater.progress / 100f }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(12.dp))
                if (updater.installing) {
                    Text(
                        "OpenTV will close while it updates. Open it again when it has finished.",
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }

            updater.error?.let {
                Text(it, color = cs.error, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
            }
            if (updater.needsInstallPermission) {
                Text(
                    "Android needs your permission once: turn on \"Allow from this source\" for OpenTV, " +
                        "then come back. The update starts by itself.",
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
            }

            Button(
                onClick = { updater.install() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text(buttonLabel, fontSize = 16.sp)
            }
            if (!info.force) {
                TextButton(onClick = { updater.dismiss() }) { Text("Later") }
            }
        }
    }
}
