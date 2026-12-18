package com.opentv.app.ui

import android.media.AudioManager
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.opentv.app.data.ChannelRef
import com.opentv.app.player.GestureConfig
import com.opentv.app.player.GestureListener
import com.opentv.app.player.GestureMath
import com.opentv.app.player.LevelKind
import com.opentv.app.player.PlaybackManager
import com.opentv.app.player.PlayerGestureEngine
import com.opentv.app.player.TapZone
import com.opentv.app.player.TimeShift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The volume or brightness bar on screen: [level] is 0..1. */
data class LevelHud(val kind: LevelKind, val level: Float)

/** "« 10 s": what the double tap did. [forward] = right side (towards live). [note] replaces the seconds ("You are live"). */
data class SeekFlash(val forward: Boolean, val totalMs: Long, val note: String? = null, val id: Long = System.nanoTime())

/** The bar under the picture after a swipe changed the channel: it names the new one and offers Undo. */
data class SwitchedInfo(val name: String, val previous: ChannelRef?, val id: Long = System.nanoTime())

/** While the finger drags the picture sideways: which channel is waiting behind it, and whether letting go would switch. */
data class SwipeHint(val name: String, val next: Boolean, val ready: Boolean)

/** What the gestures need from the player screen (the screen's own state lives in a private class there). */
interface ControlsBridge {
    /** A tap on the picture: show or hide the controls (closes an open full-screen panel instead). */
    fun singleTap()

    /** A second tap followed the first: put the controls back the way they were before the first tap. */
    fun restoreAfterDoubleTap()

    /** Show the controls and restart their hide timer. */
    fun poke()

    fun toast(hud: Hud)

    /** The window brightness was changed by a gesture (so it must be given back when the player closes). */
    fun brightnessTouched()
}

/**
 * Everything the player's touch gestures do, apart from deciding what the touch meant (that is the pure
 * [PlayerGestureEngine]). It owns the little bits of state the overlays draw: the volume / brightness bar, the
 * seek flash, the swipe hint, the "switched channel - Undo" bar and how far the picture is dragged.
 */
@Stable
class PlayerGestures(
    private val pm: PlaybackManager,
    private val scope: CoroutineScope,
    private val view: View,
    private val audio: AudioManager,
    private val window: () -> Window?,
    private val systemBrightness: () -> Float,
    private val controls: ControlsBridge,
) : GestureListener {

    val engine = PlayerGestureEngine(GestureConfig(1f, 1f, 1f, 0f, 0f, 1f, 1f, 1f), this)

    /** How far the finger has dragged the picture sideways (px); the picture is drawn shifted by [GestureMath.swipeShift]. */
    var swipeDx by mutableFloatStateOf(0f)
    var level by mutableStateOf<LevelHud?>(null)
    var seek by mutableStateOf<SeekFlash?>(null)
    var hint by mutableStateOf<SwipeHint?>(null)
    var switched by mutableStateOf<SwitchedInfo?>(null)

    private val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    private var swipeJob: Job? = null
    private var levelJob: Job? = null
    private var seekJob: Job? = null
    private var switchedJob: Job? = null

    private var thresholdReached = false
    private var pendingId: String? = null
    private var levelValue = 0f
    private var seekTargetMs = 0L
    private var seekTotalMs = 0L
    private var seekDirection = 0

    // ---- taps -------------------------------------------------------------------------------------------

    override fun onTap(zone: TapZone) {
        controls.singleTap()
    }

    override fun onMultiTap(zone: TapZone, count: Int) {
        // The first tap already switched the controls; the second one makes that undone (it was half of a double tap).
        if (count == 2) controls.restoreAfterDoubleTap()
        when (zone) {
            TapZone.CENTER -> if (count == 2) {
                pm.togglePlay()
                controls.poke()
            }
            TapZone.LEFT -> seekStep(back = true)
            TapZone.RIGHT -> seekStep(back = false)
        }
    }

    private fun seekStep(back: Boolean) {
        val direction = if (back) 1 else -1 // +1 = further behind live
        val available = pm.timeShiftMs
        val continuing = seek != null && seekDirection == direction
        if (!continuing) {
            seekTotalMs = 0L
            seekTargetMs = pm.behindLiveMs
        }
        seekDirection = direction
        if (available < TimeShift.MIN_USEFUL_MS) {
            flashSeek(SeekFlash(forward = !back, totalMs = 0L, note = "Not available on this channel yet"))
            return
        }
        val next = GestureMath.seekBehind(seekTargetMs, available, direction * GestureMath.SEEK_STEP_MS)
        if (next == seekTargetMs) {
            // already at the end of what the stream offers
            buzz(HapticFeedbackConstants.LONG_PRESS)
            flashSeek(SeekFlash(forward = !back, totalMs = seekTotalMs, note = if (back) "Oldest part reached" else "You are live"))
            return
        }
        seekTotalMs += abs(next - seekTargetMs)
        seekTargetMs = next
        pm.seekBehindLive(next)
        buzz(HapticFeedbackConstants.CLOCK_TICK)
        flashSeek(SeekFlash(forward = !back, totalMs = seekTotalMs))
    }

    private fun flashSeek(flash: SeekFlash) {
        seek = flash
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(SEEK_FLASH_MS)
            seek = null
        }
    }

    // ---- volume / brightness ------------------------------------------------------------------------------

    override fun onLevelStart(kind: LevelKind) {
        levelJob?.cancel()
        levelValue = when (kind) {
            LevelKind.VOLUME -> audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
            LevelKind.BRIGHTNESS -> {
                val current = window()?.attributes?.screenBrightness ?: -1f
                if (current >= 0f) current else systemBrightness()
            }
        }.coerceIn(0f, 1f)
        level = LevelHud(kind, levelValue)
    }

    override fun onLevelDelta(kind: LevelKind, delta: Float) {
        val low = if (kind == LevelKind.BRIGHTNESS) MIN_BRIGHTNESS else 0f
        val old = levelValue
        val updated = (old + delta).coerceIn(low, 1f)
        levelValue = updated
        when (kind) {
            LevelKind.VOLUME -> try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (updated * maxVolume).roundToInt(), 0)
            } catch (e: SecurityException) {
                // some phones refuse volume changes in "do not disturb": the bar still moves, nothing else happens
            }
            LevelKind.BRIGHTNESS -> {
                controls.brightnessTouched()
                window()?.let { w -> w.attributes = w.attributes.also { it.screenBrightness = updated } }
            }
        }
        level = LevelHud(kind, updated)
        when {
            GestureMath.reachedLimit(old, updated, low, 1f) -> buzz(HapticFeedbackConstants.LONG_PRESS)
            GestureMath.tickCrossed(old, updated, LEVEL_TICKS) -> buzz(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    override fun onLevelEnd(kind: LevelKind) {
        levelJob?.cancel()
        levelJob = scope.launch {
            delay(LEVEL_HIDE_MS)
            level = null
        }
    }

    // ---- channel swipe ------------------------------------------------------------------------------------

    override fun onSwipeMove(dx: Float) {
        swipeJob?.cancel()
        swipeDx = dx
        if (dx == 0f) {
            thresholdReached = false
            hint = null
            return
        }
        val ready = GestureMath.swipeProgress(dx, engine.config) >= 1f
        if (ready && !thresholdReached) buzz(HapticFeedbackConstants.CLOCK_TICK)
        thresholdReached = ready
        val name = neighbourName(GestureMath.direction(dx))
        hint = if (name == null) null else SwipeHint(name, next = dx < 0f, ready = ready)
    }

    override fun onSwipeEnd(direction: Int, commit: Boolean) {
        hint = null
        thresholdReached = false
        when {
            commit && pm.playlist.size >= 2 -> commitSwitch(direction)
            else -> {
                if (commit) controls.toast(Hud("There is no other channel in this list"))
                springBack()
            }
        }
    }

    private fun springBack() {
        swipeJob?.cancel()
        swipeJob = scope.launch {
            val anim = Animatable(swipeDx)
            anim.animateTo(0f, tween(SPRING_BACK_MS, easing = FastOutSlowInEasing)) { swipeDx = value }
            swipeDx = 0f
        }
    }

    /** Change the channel at once, then slide the old picture out and the new one in from the other side. */
    private fun commitSwitch(direction: Int) {
        val width = engine.config.width.coerceAtLeast(1f)
        val exit = GestureMath.exitDx(direction, width)
        val target = neighbour(direction)
        val previous = effectiveCurrent()?.let { id -> pm.playlist.firstOrNull { it.id == id } }
        buzz(HapticFeedbackConstants.LONG_PRESS)
        if (target != null) {
            // Done before the animation: a new touch during the slide must not be able to cancel the switch.
            pendingId = target.id
            pm.play(target)
            showSwitched(SwitchedInfo(target.name, previous))
        }
        swipeJob?.cancel()
        swipeJob = scope.launch {
            val anim = Animatable(swipeDx)
            anim.animateTo(exit, tween(EXIT_MS)) { swipeDx = value }
            anim.snapTo(-exit * ENTER_FROM)
            swipeDx = anim.value
            anim.animateTo(0f, tween(ENTER_MS, easing = FastOutSlowInEasing)) { swipeDx = value }
            swipeDx = 0f
        }
    }

    private fun showSwitched(info: SwitchedInfo) {
        switched = info
        switchedJob?.cancel()
        switchedJob = scope.launch {
            delay(SWITCHED_MS)
            switched = null
        }
    }

    /** The "Undo" button: go back to the channel the swipe left. */
    fun undo() {
        val info = switched ?: return
        switchedJob?.cancel()
        switched = null
        val back = info.previous ?: return
        buzz(HapticFeedbackConstants.CLOCK_TICK)
        pendingId = back.id
        pm.play(back)
    }

    /**
     * The channel the player is on - or the one a swipe has just asked for, while it is still being tuned
     * (the player only reports it a moment later, and a second swipe must continue from there).
     */
    private fun effectiveCurrent(): String? {
        val pending = pendingId
        val reported = pm.channel?.id
        if (pending != null && reported != pending) return pending
        pendingId = null
        return reported
    }

    private fun neighbour(direction: Int): ChannelRef? {
        val list = pm.playlist
        if (list.size < 2) return null
        val current = effectiveCurrent()
        val index = GestureMath.neighbour(list.size, list.indexOfFirst { it.id == current }, direction)
        return list.getOrNull(index)
    }

    private fun neighbourName(direction: Int): String? = neighbour(direction)?.name

    private fun buzz(constant: Int) {
        view.performHapticFeedback(constant)
    }

    private companion object {
        const val MIN_BRIGHTNESS = 0.02f
        const val LEVEL_TICKS = 10
        const val LEVEL_HIDE_MS = 900L
        const val SEEK_FLASH_MS = 700L
        const val SWITCHED_MS = 3500L
        const val SPRING_BACK_MS = 180
        const val EXIT_MS = 140
        const val ENTER_MS = 220

        /** The new picture starts this far (of the way the old one left) on the other side. */
        const val ENTER_FROM = 0.5f
    }
}

private const val EDGE_X_DP = 20
private const val EDGE_Y_DP = 24
private const val DOUBLE_TAP_RADIUS_DP = 96
private const val FLICK_DISTANCE_DP = 24
private const val FLICK_VELOCITY_DP = 700

/**
 * Feeds the first finger's touches to [PlayerGestures.engine]. The engine's sizes are built again at the start of every
 * touch (so rotating or entering full screen needs nothing). [ignoreTopBottomEdges] is for full screen, where a swipe
 * from the top / bottom edge belongs to the system.
 */
fun Modifier.playerGestures(gestures: PlayerGestures, ignoreTopBottomEdges: Boolean): Modifier =
    pointerInput(gestures, ignoreTopBottomEdges) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val engine = gestures.engine
            engine.config = GestureConfig(
                width = size.width.toFloat(),
                height = size.height.toFloat(),
                slop = viewConfiguration.touchSlop,
                edgeX = if (ignoreTopBottomEdges) EDGE_X_DP.dp.toPx() else 0f,
                edgeY = if (ignoreTopBottomEdges) EDGE_Y_DP.dp.toPx() else 0f,
                doubleTapRadius = DOUBLE_TAP_RADIUS_DP.dp.toPx(),
                flickDistance = FLICK_DISTANCE_DP.dp.toPx(),
                flickVelocity = FLICK_VELOCITY_DP.dp.toPx(),
            )
            val pointer = down.id
            engine.down(down.uptimeMillis, down.position.x, down.position.y)
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == pointer } ?: break
                    if (change.changedToUpIgnoreConsumed()) {
                        engine.up(change.uptimeMillis, change.position.x, change.position.y)
                        break
                    }
                    if (change.isConsumed) {
                        // something else (a button, a panel) has taken the touch
                        engine.cancel()
                        break
                    }
                    engine.move(change.uptimeMillis, change.position.x, change.position.y)
                    if (engine.dragging) change.consume()
                }
            } finally {
                engine.cancel()
            }
        }
    }
