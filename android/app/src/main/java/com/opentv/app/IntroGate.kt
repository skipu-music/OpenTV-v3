package com.opentv.app

/**
 * When the app opens, the OpenTv opening video plays (with its sound) instead of a still picture. Behind it the update
 * check runs exactly as before. Pure Kotlin so it can be unit-tested.
 */
object IntroGate {
    /** How long the opening video (res/raw/opentv_intro.mp4) is. Change this together with the file. */
    const val VIDEO_MS = 9_500L

    /** If the video has neither ended nor failed after this long (slow start included), go on anyway. */
    const val MAX_MS = 14_000L

    /**
     * Whether the opening screen is still on.
     *  - until the video has ended (or failed, or [MAX_MS] ran out) it stays;
     *  - after that it stays only while the update check is still running (the last picture of the video is held),
     *    unless an update is already waiting - then the update screen can come at once.
     */
    fun showing(videoFinished: Boolean, updateCheckRunning: Boolean, updateWaiting: Boolean): Boolean =
        !videoFinished || (updateCheckRunning && !updateWaiting)
}
