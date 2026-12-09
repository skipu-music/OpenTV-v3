@file:OptIn(UnstableApi::class)

package com.opentv.app.ui

import android.view.LayoutInflater
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.opentv.app.R
import com.opentv.app.player.ScaleMode
import com.opentv.app.player.VideoLayout

/**
 * Renders [player] using the selected [mode].
 *
 * The PlayerView itself always stretches to its own bounds (resize_mode="fill" in XML);
 * this composable computes the bounds with [VideoLayout.contentSize] and centres them inside a
 * clipped box. Fit/Fill/Stretch/100% therefore share one code path, and size changes animate.
 */
@Composable
fun VideoSurface(
    player: Player,
    mode: ScaleMode,
    videoWidth: Int,
    videoHeight: Int,
    pixelRatio: Float,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier.fillMaxSize().clipToBounds().background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val target = VideoLayout.contentSize(
            mode,
            constraints.maxWidth.toFloat(),
            constraints.maxHeight.toFloat(),
            videoWidth,
            videoHeight,
            pixelRatio,
        )
        val width by animateDpAsState(with(density) { target.width.toDp() }, tween(200), label = "videoW")
        val height by animateDpAsState(with(density) { target.height.toDp() }, tween(200), label = "videoH")

        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_view, null, false) as PlayerView).also {
                    it.player = player
                }
            },
            update = { if (it.player !== player) it.player = player },
            onRelease = { it.player = null },
            // requiredSize lets the view overflow the container (Fill / 100%); the parent clips it.
            modifier = Modifier.requiredSize(width, height),
        )
    }
}
