package com.opentv.app.player

/**
 * Video scaling modes, cycled by the button in the bottom-right corner of the
 * player controls (same idea as MX Player). Order here is the cycle order.
 */
enum class ScaleMode(val id: String, val label: String, val hint: String) {
    FIT("fit", "Fit to Screen", "Whole picture, original proportions"),
    FILL("fill", "Fill / Crop", "Zoom to fill, edges are cropped"),
    STRETCH("stretch", "Stretch", "Fill the screen, picture is distorted"),
    ORIGINAL("original", "100% Original Size", "One video pixel per screen pixel");

    fun next(): ScaleMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromId(id: String?): ScaleMode = entries.firstOrNull { it.id == id } ?: FIT
    }
}
