package com.opentv.app.player

import kotlin.math.max
import kotlin.math.min

/**
 * Pure layout math for the video surface (no Android types so it is unit-testable).
 *
 * The Compose layer sizes the video view to [contentSize] and centres it inside a
 * clipped container, which gives every mode with one code path:
 *  - FIT      : largest size that fits inside the container, aspect kept
 *  - FILL     : smallest size that covers the container, aspect kept (overflow is clipped)
 *  - STRETCH  : exactly the container size, aspect ignored
 *  - ORIGINAL : the video's own pixel size (may be smaller or larger than the container)
 */
object VideoLayout {

    data class Size(val width: Float, val height: Float)

    /** Display width of the video in pixels, honouring non-square pixels. */
    fun displayWidth(videoWidth: Int, pixelRatio: Float): Float =
        videoWidth * (if (pixelRatio > 0f) pixelRatio else 1f)

    fun contentSize(
        mode: ScaleMode,
        containerWidth: Float,
        containerHeight: Float,
        videoWidth: Int,
        videoHeight: Int,
        pixelRatio: Float = 1f,
    ): Size {
        val cw = max(containerWidth, 0f)
        val ch = max(containerHeight, 0f)
        // Video size not known yet (still loading): occupy the container.
        if (videoWidth <= 0 || videoHeight <= 0 || cw == 0f || ch == 0f) return Size(cw, ch)

        val vw = displayWidth(videoWidth, pixelRatio)
        val vh = videoHeight.toFloat()
        return when (mode) {
            ScaleMode.FIT -> scaled(vw, vh, min(cw / vw, ch / vh))
            ScaleMode.FILL -> scaled(vw, vh, max(cw / vw, ch / vh))
            ScaleMode.STRETCH -> Size(cw, ch)
            ScaleMode.ORIGINAL -> Size(vw, vh)
        }
    }

    private fun scaled(vw: Float, vh: Float, factor: Float) = Size(vw * factor, vh * factor)

    /** Text under the mode name in the on-screen toast. */
    fun toastDetail(mode: ScaleMode, videoWidth: Int, videoHeight: Int, pixelRatio: Float = 1f): String =
        if (mode == ScaleMode.ORIGINAL && videoWidth > 0 && videoHeight > 0)
            "${displayWidth(videoWidth, pixelRatio).toInt()} × $videoHeight px"
        else mode.hint
}
