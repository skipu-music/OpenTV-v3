package com.opentv.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.player.ScaleMode
import com.opentv.app.ui.theme.Accent

/** Icon for a scaling mode. 100% has no stock icon, so it is drawn as "1:1". */
@Composable
fun ScaleIcon(mode: ScaleMode, size: Dp = 24.dp, tint: Color = Color.White) {
    when (mode) {
        ScaleMode.FIT -> Icon(Icons.Filled.FitScreen, null, Modifier.size(size), tint)
        ScaleMode.FILL -> Icon(Icons.Filled.Crop, null, Modifier.size(size), tint)
        ScaleMode.STRETCH -> Icon(Icons.Filled.ZoomOutMap, null, Modifier.size(size), tint)
        ScaleMode.ORIGINAL -> Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Text("1:1", color = tint, fontSize = (size.value * 0.5f).sp, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * The aspect-ratio / screen-size toggle that sits in the bottom-right of the controls.
 * Each tap advances Fit → Fill/Crop → Stretch → 100% → Fit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScaleToggleButton(mode: ScaleMode, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = "Screen size: ${mode.label}. Tap to change." },
        shape = RoundedCornerShape(50),
        color = Color.White.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
    ) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
            ScaleIcon(mode, size = 24.dp)
        }
    }
}

/** What the on-screen toast shows. [id] changes on every show so re-showing the same text restarts it. */
data class Hud(
    val title: String,
    val detail: String? = null,
    val mode: ScaleMode? = null,
    val id: Long = System.nanoTime(),
    /** How long it stays on screen. */
    val holdMs: Long = 1300L,
)

/** Brief centred toast: current scaling mode (icon + name + detail) or a volume/brightness readout. */
@Composable
fun HudToast(hud: Hud?, modifier: Modifier = Modifier) {
    // Keep the last non-null value so the exit animation still has content to fade out.
    var last by remember { mutableStateOf<Hud?>(null) }
    SideEffect { if (hud != null) last = hud }
    val shown = hud ?: last
    AnimatedVisibility(
        visible = hud != null,
        modifier = modifier,
        enter = fadeIn(tween(120)) + scaleIn(tween(160), initialScale = 0.92f),
        exit = fadeOut(tween(280)),
    ) {
        if (shown != null) {
            Row(
                Modifier
                    .background(Color(0xCC000000), RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (shown.mode != null) {
                    Box(
                        Modifier.size(44.dp).background(Accent.copy(alpha = 0.25f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { ScaleIcon(shown.mode, size = 26.dp, tint = Color.White) }
                }
                Column {
                    Text(shown.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    if (shown.detail != null) {
                        Text(shown.detail, color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
