package com.opentv.app.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.opentv.app.data.Prefs
import kotlinx.coroutines.CoroutineScope

/**
 * "Clap to change channel": the setting, the microphone permission check, and the start/stop of [ClapListener].
 * [onAction] is called on the main thread with what the claps asked for.
 *
 * The listener runs only when [sync] is told it should: the switch is on, the app is on screen and a channel
 * plays. Everything the screen needs to show is Compose state.
 */
class ClapController(
    private val context: Context,
    private val prefs: Prefs,
    scope: CoroutineScope,
    private val onAction: (ClapAction) -> Unit,
) {
    /** The Settings switch. */
    var enabled by mutableStateOf(prefs.clapToChange); private set

    /** 0 = low, 1 = medium, 2 = high. */
    var sensitivity by mutableIntStateOf(prefs.clapSensitivity); private set

    /** Why listening is not working (no permission, microphone busy), or null. */
    var problem by mutableStateOf<String?>(null); private set

    /** Counts every clap action, so the player can flash a toast for each. */
    var actionCount by mutableIntStateOf(0); private set
    var lastAction by mutableStateOf<ClapAction?>(null); private set

    private val listener = ClapListener(
        scope,
        onAction = { action ->
            lastAction = action
            actionCount++
            onAction(action)
        },
        onProblem = { message -> problem = message },
    )

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun updateEnabled(on: Boolean) {
        enabled = on
        prefs.clapToChange = on
        if (!on) problem = null
    }

    fun updateSensitivity(level: Int) {
        sensitivity = level
        prefs.clapSensitivity = level
        if (listener.isRunning) { // restart with the new thresholds
            listener.stop()
            listener.start(ClapDetector.forSensitivity(level))
        }
    }

    /** [shouldListen]: the switch is on, the app is visible and a channel is playing. */
    fun sync(shouldListen: Boolean) {
        if (!shouldListen) {
            listener.stop()
            return
        }
        if (!hasPermission()) {
            problem = "Microphone permission is off. Allow it in Android Settings > Apps > OpenTV > Permissions."
            return
        }
        problem = null
        listener.start(ClapDetector.forSensitivity(sensitivity))
    }

    fun release() = listener.stop()
}
