package com.opentv.app.player

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where on the picture a tap landed: the outer thirds are "seek" zones, the middle is "play / pause". */
enum class TapZone { LEFT, CENTER, RIGHT }

/** Left half of the picture adjusts the brightness, the right half the volume. */
enum class LevelKind { BRIGHTNESS, VOLUME }

/**
 * Sizes for the gesture rules, all in pixels (the screen converts from dp). Built again at the start
 * of every touch, so rotating the phone or switching to full screen needs nothing special.
 */
class GestureConfig(
    val width: Float,
    val height: Float,
    /** Movement below this is finger jitter, not a drag. */
    val slop: Float,
    /** Touches this close to the left / right screen edge are ignored (palm, Android's back gesture). */
    val edgeX: Float,
    /** The same for the top / bottom edge (only meaningful when the picture is the whole screen). */
    val edgeY: Float,
    /** A second tap must land within this distance of the first to count as a double tap. */
    val doubleTapRadius: Float,
    /** A quick flick of at least this length ... */
    val flickDistance: Float,
    /** ... and at least this speed (pixels per second) switches the channel even if it was short. */
    val flickVelocity: Float,
    val doubleTapMs: Long = 350L,
    /** A press held longer than this is not a tap. */
    val tapMaxMs: Long = 600L,
    /** Dragging this fraction of the width switches the channel even when slow. */
    val commitFraction: Float = 0.18f,
    /** A drag over the full height moves the volume / brightness by this much (1 = the whole range). */
    val levelSpan: Float = 1.3f,
)

/** What the gesture engine reports; the player turns it into volume, brightness, seeking and so on. */
interface GestureListener {
    /** A tap: act at once (the controls appear immediately). If it turns out to be a double tap, [onMultiTap] follows. */
    fun onTap(zone: TapZone)

    /** The 2nd, 3rd ... tap of a quick row on the same spot ([count] >= 2). */
    fun onMultiTap(zone: TapZone, count: Int)

    /** The finger moves sideways: the picture follows. [dx] is the offset (px) since the swipe was recognised. */
    fun onSwipeMove(dx: Float)

    /** The finger was lifted. [direction] +1 = finger went left (next channel), -1 = went right (previous). */
    fun onSwipeEnd(direction: Int, commit: Boolean)

    fun onLevelStart(kind: LevelKind)

    /** [delta] is a fraction of the range: positive = louder / brighter. */
    fun onLevelDelta(kind: LevelKind, delta: Float)

    fun onLevelEnd(kind: LevelKind)
}

/**
 * The player's touch rules as a small state machine (pure Kotlin, no Android types): it gets "finger down /
 * moved / up" and says what the touch meant. Unit-tested; the screen only forwards pointer events to it.
 *
 *  - Touches in the edge strips do nothing at all.
 *  - A short press that barely moves is a tap. Rapid taps on the same spot are counted (double tap, triple tap ...).
 *  - Otherwise the finger decides the direction once it has moved a little: mostly sideways = channel swipe
 *    (the picture follows the finger), mostly up/down = volume or brightness. After that the other direction is ignored.
 *  - A channel swipe switches on release if it went far enough, or was a quick flick in the same direction.
 */
class PlayerGestureEngine(var config: GestureConfig, private val listener: GestureListener) {
    private enum class Mode { IDLE, PENDING, IGNORED, SWIPE, LEVEL }

    private var mode = Mode.IDLE
    private var downT = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var originX = 0f
    private var lastY = 0f
    private var levelKind = LevelKind.VOLUME

    private var tapCount = 0
    private var lastTapT = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    private val sampleT = LongArray(SAMPLES)
    private val sampleX = FloatArray(SAMPLES)
    private var samples = 0

    /** True while a swipe or a volume / brightness drag is going on (the screen then consumes the touch). */
    val dragging: Boolean get() = mode == Mode.SWIPE || mode == Mode.LEVEL

    fun down(t: Long, x: Float, y: Float) {
        if (mode != Mode.IDLE) cancel()
        downT = t
        downX = x
        downY = y
        lastX = x
        samples = 0
        addSample(t, x)
        mode = if (GestureMath.isEdge(x, y, config)) Mode.IGNORED else Mode.PENDING
    }

    fun move(t: Long, x: Float, y: Float) {
        addSample(t, x)
        lastX = x
        when (mode) {
            Mode.PENDING -> lockDirection(x, y)
            Mode.SWIPE -> listener.onSwipeMove(x - originX)
            Mode.LEVEL -> {
                val delta = -(y - lastY) / config.height * config.levelSpan
                lastY = y
                if (delta != 0f) listener.onLevelDelta(levelKind, delta)
            }
            else -> Unit
        }
    }

    fun up(t: Long, x: Float, y: Float) {
        addSample(t, x)
        when (mode) {
            Mode.PENDING -> if (t - downT <= config.tapMaxMs) registerTap(t, x, y)
            Mode.SWIPE -> {
                val dx = x - originX
                listener.onSwipeEnd(GestureMath.direction(dx), GestureMath.commitSwipe(dx, velocityX(), config))
            }
            Mode.LEVEL -> listener.onLevelEnd(levelKind)
            else -> Unit
        }
        mode = Mode.IDLE
    }

    /** The touch was taken away (another view consumed it, the window lost focus ...). */
    fun cancel() {
        when (mode) {
            Mode.SWIPE -> listener.onSwipeEnd(GestureMath.direction(lastX - originX), false)
            Mode.LEVEL -> listener.onLevelEnd(levelKind)
            else -> Unit
        }
        mode = Mode.IDLE
    }

    private fun lockDirection(x: Float, y: Float) {
        val adx = abs(x - downX)
        val ady = abs(y - downY)
        val far = max(adx, ady)
        if (far < config.slop) return
        when {
            adx >= ady * AXIS_RATIO -> startSwipe(x)
            ady >= adx * AXIS_RATIO -> startLevel(y)
            // diagonal: wait a little longer for the finger to make up its mind, then take the larger one
            far >= config.slop * UNDECIDED_FACTOR -> if (adx >= ady) startSwipe(x) else startLevel(y)
        }
    }

    private fun startSwipe(x: Float) {
        mode = Mode.SWIPE
        originX = x
        listener.onSwipeMove(0f)
    }

    private fun startLevel(y: Float) {
        mode = Mode.LEVEL
        levelKind = if (downX < config.width / 2f) LevelKind.BRIGHTNESS else LevelKind.VOLUME
        lastY = y
        listener.onLevelStart(levelKind)
    }

    private fun registerTap(t: Long, x: Float, y: Float) {
        val again = tapCount > 0 &&
            downT - lastTapT <= config.doubleTapMs &&
            hypot(x - lastTapX, y - lastTapY) <= config.doubleTapRadius
        tapCount = if (again) tapCount + 1 else 1
        lastTapT = t
        lastTapX = x
        lastTapY = y
        val zone = GestureMath.zoneOf(x, config.width)
        if (tapCount == 1) listener.onTap(zone) else listener.onMultiTap(zone, tapCount)
    }

    private fun addSample(t: Long, x: Float) {
        if (samples == SAMPLES) {
            for (i in 1 until SAMPLES) {
                sampleT[i - 1] = sampleT[i]
                sampleX[i - 1] = sampleX[i]
            }
            samples--
        }
        sampleT[samples] = t
        sampleX[samples] = x
        samples++
    }

    /** Sideways speed (pixels per second) over the last 100 ms of the touch. */
    private fun velocityX(): Float {
        if (samples < 2) return 0f
        val newestT = sampleT[samples - 1]
        var first = samples - 1
        while (first > 0 && newestT - sampleT[first - 1] <= VELOCITY_WINDOW_MS) first--
        val dt = newestT - sampleT[first]
        if (dt <= 0L) return 0f
        return (sampleX[samples - 1] - sampleX[first]) / dt * 1000f
    }

    private companion object {
        const val SAMPLES = 8
        const val VELOCITY_WINDOW_MS = 100L

        /** One direction must beat the other by this factor to be chosen right away. */
        const val AXIS_RATIO = 1.25f
        const val UNDECIDED_FACTOR = 3f
    }
}

/** The small calculations behind the gestures (pure, unit-tested). */
object GestureMath {
    /** How far a double tap seeks, each tap in the row adds one step. */
    const val SEEK_STEP_MS = 10_000L

    private const val SHIFT_FACTOR = 0.6f
    private const val LEFT_ZONE_END = 0.35f
    private const val RIGHT_ZONE_START = 0.65f

    fun zoneOf(x: Float, width: Float): TapZone {
        if (width <= 0f) return TapZone.CENTER
        val f = x / width
        return when {
            f < LEFT_ZONE_END -> TapZone.LEFT
            f > RIGHT_ZONE_START -> TapZone.RIGHT
            else -> TapZone.CENTER
        }
    }

    fun isEdge(x: Float, y: Float, config: GestureConfig): Boolean =
        (config.edgeX > 0f && (x < config.edgeX || x > config.width - config.edgeX)) ||
            (config.edgeY > 0f && (y < config.edgeY || y > config.height - config.edgeY))

    /** +1 when the finger moved left (next channel), -1 when it moved right (previous channel). */
    fun direction(dx: Float): Int = if (dx < 0f) 1 else -1

    fun commitSwipe(dx: Float, vx: Float, config: GestureConfig): Boolean {
        val adx = abs(dx)
        if (adx >= config.width * config.commitFraction) return true
        return adx >= config.flickDistance && abs(vx) >= config.flickVelocity && vx * dx > 0f
    }

    /** 0 = just started, 1 = far enough to switch on release. */
    fun swipeProgress(dx: Float, config: GestureConfig): Float {
        val needed = config.width * config.commitFraction
        return if (needed <= 0f) 1f else min(1f, abs(dx) / needed)
    }

    /** The picture follows the finger, but with some resistance. */
    fun swipeShift(dx: Float): Float = dx * SHIFT_FACTOR

    /** The finger offset at which the picture is completely off the screen (it slides on after the switch from the other side). */
    fun exitDx(direction: Int, width: Float): Float = -direction * (width / SHIFT_FACTOR)

    /** The picture fades a little as it is dragged away (never completely invisible while the finger is down). */
    fun swipeAlpha(dx: Float, width: Float): Float {
        if (width <= 0f) return 1f
        return 1f - 0.65f * min(1f, abs(dx) / (width * 0.5f))
    }

    fun swipeScale(dx: Float, width: Float): Float {
        if (width <= 0f) return 1f
        return 1f - 0.05f * min(1f, abs(dx) / (width * 0.5f))
    }

    /** Index of the channel [delta] steps away in a list of [size] channels (wraps around); -1 when the list is empty. */
    fun neighbour(size: Int, index: Int, delta: Int): Int {
        if (size <= 0) return -1
        val base = if (index < 0) 0 else index
        return (((base + delta) % size) + size) % size
    }

    /** New "behind live" position after seeking back by [backDeltaMs] (negative = forward), kept inside what the stream allows. */
    fun seekBehind(behindMs: Long, availableMs: Long, backDeltaMs: Long): Long =
        (behindMs + backDeltaMs).coerceIn(0L, max(availableMs, 0L))

    /** True when the level has passed one of the [steps] equal marks between [old] and [new] (for a small tick of the vibrator). */
    fun tickCrossed(old: Float, new: Float, steps: Int): Boolean =
        steps > 0 && floor(old * steps).toInt() != floor(new * steps).toInt()

    /** True when the level has just run into the bottom or the top of its range. */
    fun reachedLimit(old: Float, new: Float, low: Float, high: Float): Boolean =
        (new <= low && old > low) || (new >= high && old < high)

    fun percent(level: Float): Int = (level.coerceIn(0f, 1f) * 100f).roundToInt()
}
