package com.opentv.app.player

/**
 * Which picture size to hold on to when the viewer chooses a fixed quality (not "Auto"). Pure, so it can be tested.
 */
object QualityPicker {
    /** One video size the stream offers: the [track] number inside track group [group]. */
    class Option(val group: Int, val track: Int, val height: Int, val bitrate: Int)

    /**
     * The tallest picture that is not taller than [targetHeight] (the best bitrate when several have that height).
     * If every picture is taller than the target, the smallest one. Null when there is nothing to choose from.
     */
    fun pick(options: List<Option>, targetHeight: Int): Option? {
        val known = options.filter { it.height > 0 }
        if (known.isEmpty()) return null
        val within = known.filter { it.height <= targetHeight }
        return if (within.isNotEmpty()) {
            within.maxWithOrNull(compareBy<Option> { it.height }.thenBy { it.bitrate })
        } else {
            known.minWithOrNull(compareBy<Option> { it.height }.thenByDescending { it.bitrate })
        }
    }
}
