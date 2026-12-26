package com.opentv.app.ui

/** How many channel cards sit side by side in a space [widthDp] wide. */
object ChannelGridRule {
    private const val WIDE_FROM_DP = 600f
    private const val WIDE_CARD_DP = 130f

    fun columns(widthDp: Float): Int =
        if (widthDp < WIDE_FROM_DP) 3 else (widthDp / WIDE_CARD_DP).toInt().coerceAtLeast(3)
}
