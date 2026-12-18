package com.opentv.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.player.GestureMath
import com.opentv.app.player.LevelKind
import com.opentv.app.ui.theme.Accent

private val PillBackground = Color(0xCC000000)

/**
 * Everything the gestures draw over the picture: the brightness bar (left) and the volume bar (right), the
 * "10 s" flash of a double tap, the name of the channel waiting behind a swipe, and the "Now: ... UNDO" bar.
 * None of it takes touches except the Undo bar.
 */
@Composable
fun GestureOverlays(gestures: PlayerGestures, fullscreen: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().then(if (fullscreen) Modifier.safeDrawingPadding() else Modifier)) {
        LevelBar(
            hud = gestures.level?.takeIf { it.kind == LevelKind.BRIGHTNESS },
            kind = LevelKind.BRIGHTNESS,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 20.dp),
        )
        LevelBar(
            hud = gestures.level?.takeIf { it.kind == LevelKind.VOLUME },
            kind = LevelKind.VOLUME,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 20.dp),
        )
        SeekFlashView(gestures.seek)
        SwipeHintPill(gestures.hint, Modifier.align(Alignment.TopCenter).padding(top = 56.dp))
        SwitchedPill(
            info = gestures.switched,
            onUndo = { gestures.undo() },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (fullscreen) 96.dp else 84.dp),
        )
    }
}

/** A vertical bar that fills up with the level. It keeps its last value while it fades out. */
@Composable
private fun LevelBar(hud: LevelHud?, kind: LevelKind, modifier: Modifier) {
    var last by remember { mutableStateOf<LevelHud?>(null) }
    SideEffect { if (hud != null) last = hud }
    val shown = hud ?: last
    AnimatedVisibility(
        visible = hud != null,
        modifier = modifier,
        enter = fadeIn(tween(100)),
        exit = fadeOut(tween(250)),
    ) {
        if (shown != null) {
            Column(
                Modifier
                    .width(46.dp)
                    .clip(RoundedCornerShape(23.dp))
                    .background(PillBackground)
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    GestureMath.percent(shown.level).toString(),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(
                    Modifier
                        .width(6.dp)
                        .height(84.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(shown.level.coerceIn(0.001f, 1f))
                            .background(Accent),
                    )
                }
                Icon(
                    if (kind == LevelKind.VOLUME) Icons.AutoMirrored.Filled.VolumeUp else Icons.Filled.LightMode,
                    contentDescription = if (kind == LevelKind.VOLUME) "Volume" else "Brightness",
                    modifier = Modifier.size(20.dp),
                    tint = Color.White,
                )
            }
        }
    }
}

/** "« 10 s" on the left half (back), "10 s »" on the right half (forward); it adds up while the taps go on. */
@Composable
private fun BoxScope.SeekFlashView(flash: SeekFlash?) {
    var last by remember { mutableStateOf<SeekFlash?>(null) }
    SideEffect { if (flash != null) last = flash }
    val shown = flash ?: last
    AnimatedVisibility(
        visible = flash != null,
        modifier = Modifier
            .align(if (shown?.forward == true) Alignment.CenterEnd else Alignment.CenterStart)
            .padding(horizontal = 56.dp),
        enter = fadeIn(tween(90)),
        exit = fadeOut(tween(220)),
    ) {
        if (shown != null) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(PillBackground)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (shown.forward) "\u203A\u203A" else "\u2039\u2039",
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    shown.note ?: "${shown.totalMs / 1000L} s",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/** While the picture is dragged: "Next · name", turning blue once letting go would switch. */
@Composable
private fun SwipeHintPill(hint: SwipeHint?, modifier: Modifier) {
    var last by remember { mutableStateOf<SwipeHint?>(null) }
    SideEffect { if (hint != null) last = hint }
    val shown = hint ?: last
    AnimatedVisibility(
        visible = hint != null,
        modifier = modifier,
        enter = fadeIn(tween(90)),
        exit = fadeOut(tween(160)),
    ) {
        if (shown != null) {
            Text(
                (if (shown.next) "Next \u00B7 " else "Previous \u00B7 ") + shown.name,
                Modifier
                    .widthIn(max = 280.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (shown.ready) Accent.copy(alpha = 0.92f) else PillBackground)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** After a swipe changed the channel: its name and a button to go back. */
@Composable
private fun SwitchedPill(info: SwitchedInfo?, onUndo: () -> Unit, modifier: Modifier) {
    var last by remember { mutableStateOf<SwitchedInfo?>(null) }
    SideEffect { if (info != null) last = info }
    val shown = info ?: last
    AnimatedVisibility(
        visible = info != null,
        modifier = modifier,
        enter = fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(200)),
    ) {
        if (shown != null) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xE6101010))
                    .clickable(onClick = onUndo)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Now: " + shown.name,
                    Modifier.widthIn(max = 200.dp),
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "UNDO",
                    Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                    color = Accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
