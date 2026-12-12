package com.opentv.app.player

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Listens to the microphone and reports clap runs (see [ClapDetector]).
 *
 * Privacy: only the *loudness* of each 20 ms of sound is computed, then the samples are thrown away. Nothing is
 * stored, played back or sent anywhere. It runs only while [start]ed (the app is on screen and a channel plays).
 */
class ClapListener(
    private val scope: CoroutineScope,
    private val onAction: (ClapAction) -> Unit,
    private val onProblem: (String) -> Unit,
) {
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    /** The caller must already hold the RECORD_AUDIO permission. */
    @SuppressLint("MissingPermission")
    fun start(detector: ClapDetector) {
        if (isRunning) return
        val previous = job
        job = scope.launch(Dispatchers.IO) {
            previous?.join() // a listener that was just stopped must have let go of the microphone first
            val frame = SAMPLE_RATE / 50 // 20 ms
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuffer <= 0) return@launch fail("This phone cannot record from the microphone.")
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, // no automatic gain, so a clap stays sharp
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer, frame * 2 * 4),
                )
            } catch (e: Exception) {
                return@launch fail("Could not open the microphone.")
            }
            try {
                if (record.state != AudioRecord.STATE_INITIALIZED) return@launch fail("Could not open the microphone.")
                try {
                    record.startRecording()
                } catch (e: IllegalStateException) {
                    return@launch fail("The microphone is busy (another app may be using it).")
                }
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    return@launch fail("The microphone is busy (another app may be using it).")
                }
                val samples = ShortArray(frame)
                while (isActive) {
                    val n = record.read(samples, 0, frame)
                    if (n < 0) return@launch fail("The microphone stopped.")
                    if (n == 0) continue
                    val action = detector.onLevel(ClapDetector.levelDb(samples, n), SystemClock.elapsedRealtime())
                    if (action != null) withContext(Dispatchers.Main) { onAction(action) }
                }
            } finally {
                try {
                    record.stop()
                } catch (e: IllegalStateException) {
                    // never started
                }
                record.release()
            }
        }
    }

    /** Stops listening. The job is kept so a following [start] can wait for it to finish releasing the microphone. */
    fun stop() {
        job?.cancel()
    }

    private suspend fun fail(message: String) = withContext(Dispatchers.Main) { onProblem(message) }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}
