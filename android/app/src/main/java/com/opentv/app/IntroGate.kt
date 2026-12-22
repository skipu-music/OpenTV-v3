package com.opentv.app

/**
 * When the app opens, the OpenTv opening video plays (with its sound) instead of a still picture. Behind it the update
 * check runs exactly as before. Pure Kotlin so it can be unit-tested.
 */
object IntroGate {
    /** The video is about 4 seconds; if it has neither ended nor failed after this long, go on anyway. */
    const val MAX_MS = 9_000L

    /**
     * Whether the opening screen is still on.
     *  - until the video has ended (or failed, or [MAX_MS] ran out) it stays;
     *  - after that it stays only while the update check is still running (the last picture of the video is held),
     *    unless an update is already waiting - then the update screen can come at once.
     */
    fun showing(videoFinished: Boolean, updateCheckRunning: Boolean, updateWaiting: Boolean): Boolean =
        !videoFinished || (updateCheckRunning && !updateWaiting)
}
