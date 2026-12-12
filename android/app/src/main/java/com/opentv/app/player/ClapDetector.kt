package com.opentv.app.player

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** What a run of claps asks for. */
enum class ClapAction { NEXT_CHANNEL, PREVIOUS_CHANNEL }

/**
 * Finds claps in a stream of loudness readings and turns a run of them into a channel change:
 * **two claps = next channel, three claps = previous channel**. One clap, or four and more (applause on the
 * TV, a noisy room), does nothing, which keeps false triggers rare.
 *
 * Feed one reading per short audio frame (about 20 ms) to [onLevel]: the loudness in dB (see [levelDb]; 0 is
 * the loudest possible, a quiet room is about -60) and the time in milliseconds. The detector keeps a slowly
 * moving "background" level; a clap is a sudden rise of [riseDb] above it that is also at least [minLevelDb]
 * and is over again within [MAX_CLAP_MS]. Longer loud sounds (speech, music, a loud scene) are not claps
 * and simply become the new background. Pure Kotlin, so it is unit-tested.
 */
class ClapDetector(
    private val riseDb: Double = 14.0,
    private val minLevelDb: Double = -38.0,
) {
    private var background = Double.NaN
    private var inSpike = false
    private var spikeStartMs = 0L
    private var spikeBaseDb = 0.0
    private var runCount = 0
    private var lastClapMs = 0L
    private var cooldownUntilMs = 0L

    fun reset() {
        background = Double.NaN
        inSpike = false
        runCount = 0
        cooldownUntilMs = 0L
    }

    /** One loudness reading; returns an action once a run of claps has finished and counts as 2 or 3. */
    fun onLevel(levelDb: Double, nowMs: Long): ClapAction? {
        val action = settle(nowMs)
        if (background.isNaN()) background = levelDb
        if (inSpike) {
            val duration = nowMs - spikeStartMs
            if (levelDb < spikeBaseDb + END_DB) {
                inSpike = false
                if (duration <= MAX_CLAP_MS) registerClap(spikeStartMs)
            } else if (duration > MAX_CLAP_MS) {
                // Too long to be a clap: this is the new loudness of the room.
                inSpike = false
                background = levelDb
            }
        } else if (levelDb >= background + riseDb && levelDb >= minLevelDb) {
            inSpike = true
            spikeStartMs = nowMs
            spikeBaseDb = background
        } else {
            // Follow the background: slowly upwards (a loud scene must not look like a stream of claps), quickly downwards.
            background += (levelDb - background) * (if (levelDb > background) RISE_RATE else FALL_RATE)
        }
        return action
    }

    private fun registerClap(startMs: Long) {
        if (startMs < cooldownUntilMs) return
        if (runCount > 0 && startMs - lastClapMs < MIN_GAP_MS) return // the tail or echo of the same clap
        runCount++
        lastClapMs = startMs
    }

    /** The run is over when it has been quiet for [SETTLE_MS]; then its claps are counted. */
    private fun settle(nowMs: Long): ClapAction? {
        if (runCount == 0 || inSpike || nowMs - lastClapMs < SETTLE_MS) return null
        val count = runCount
        runCount = 0
        val action = when (count) {
            2 -> ClapAction.NEXT_CHANNEL
            3 -> ClapAction.PREVIOUS_CHANNEL
            else -> null
        }
        // After a channel change the new channel's own sound must not be read as claps.
        if (action != null) cooldownUntilMs = nowMs + COOLDOWN_MS
        return action
    }

    companion object {
        const val MAX_CLAP_MS = 150L
        const val MIN_GAP_MS = 150L
        const val SETTLE_MS = 650L
        const val COOLDOWN_MS = 1_500L
        private const val END_DB = 6.0
        private const val RISE_RATE = 0.05
        private const val FALL_RATE = 0.2

        /** The three choices in Settings: 0 = low (needs a firm clap), 1 = medium, 2 = high (picks up soft claps). */
        fun forSensitivity(level: Int): ClapDetector = when (level) {
            0 -> ClapDetector(riseDb = 18.0, minLevelDb = -30.0)
            2 -> ClapDetector(riseDb = 10.0, minLevelDb = -45.0)
            else -> ClapDetector(riseDb = 14.0, minLevelDb = -38.0)
        }

        /** Loudness of the first [length] samples of 16-bit audio in dB relative to full scale (silence is about -90). */
        fun levelDb(samples: ShortArray, length: Int = samples.size): Double {
            val n = length.coerceIn(0, samples.size)
            if (n == 0) return -90.0
            var sum = 0.0
            for (i in 0 until n) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val rms = sqrt(sum / n)
            return 20.0 * log10(max(rms, 1.0) / 32768.0)
        }
    }
}
