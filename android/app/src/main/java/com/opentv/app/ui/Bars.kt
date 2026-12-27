package com.opentv.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.opentv.app.ScrollHider

/**
 * Whether the bars around a list are on screen: the page's own top and the tab bar at the bottom. They go while the
 * list is pushed up and come back when it is pulled down (see [ScrollHider]).
 */
class BarsState(private val hider: ScrollHider) {
    var shown by mutableStateOf(true)
        private set

    fun scrolled(pixels: Float) {
        shown = hider.onScroll(pixels)
    }

    fun show() {
        hider.reset()
        shown = true
    }
}

val LocalBars = staticCompositionLocalOf<BarsState?> { null }

/** The top of a list page: it slides away with the tab bar. [keep] holds it, whatever the list does. */
@Composable
fun HidingTop(keep: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val bars = LocalBars.current
    AnimatedVisibility(visible = keep || bars?.shown != false, enter = expandVertically(), exit = shrinkVertically()) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

/** A page with nothing to pull down must not be left without its bars. */
@Composable
fun BringBarsBack(whenever: Boolean) {
    val bars = LocalBars.current
    LaunchedEffect(whenever) { if (whenever) bars?.show() }
}
