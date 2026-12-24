package com.opentv.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee

/**
 * A news ticker for a name that is too long for its place: it rests a moment, then slides by, again and again. A name
 * that fits does not move. Use it on a one-line text (no "..." then).
 */
@OptIn(ExperimentalFoundationApi::class)
fun androidx.compose.ui.Modifier.ticker(): androidx.compose.ui.Modifier = basicMarquee(iterations = Int.MAX_VALUE)
