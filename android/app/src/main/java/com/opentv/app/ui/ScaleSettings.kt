package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.ui.theme.FavoriteGold

/**
 * Two sliders, display size and text size. The preview shows the new size while the slider is being moved; the whole
 * app takes it when the finger is lifted (so the slider does not move away under the finger).
 */
@Composable
internal fun ScaleSettings(vm: MainViewModel, c: PanelColors) {
    val applied = vm.scaleChoice
    var display by remember(applied) { mutableFloatStateOf(applied.display) }
    var text by remember(applied) { mutableFloatStateOf(applied.text) }
    val cs = MaterialTheme.colorScheme

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        ScalePreview(ScaleChoice(ScaleRule.display(display), ScaleRule.text(text)))

        Text(
            "Display size: ${ScaleRule.percent(ScaleRule.display(display))}%",
            Modifier.padding(top = 12.dp),
            color = c.text,
        )
        Slider(
            value = display,
            onValueChange = { display = it },
            onValueChangeFinished = { vm.updateScale(display, text) },
            valueRange = ScaleRule.DISPLAY_MIN..ScaleRule.DISPLAY_MAX,
            steps = ScaleRule.stops(ScaleRule.DISPLAY_MIN, ScaleRule.DISPLAY_MAX),
        )
        Text("Text size: ${ScaleRule.percent(ScaleRule.text(text))}%", color = c.text)
        Slider(
            value = text,
            onValueChange = { text = it },
            onValueChangeFinished = { vm.updateScale(display, text) },
            valueRange = ScaleRule.TEXT_MIN..ScaleRule.TEXT_MAX,
            steps = ScaleRule.stops(ScaleRule.TEXT_MIN, ScaleRule.TEXT_MAX),
        )
        if (applied != ScaleChoice()) {
            Text(
                "Back to normal size",
                Modifier
                    .clip(CircleShape)
                    .background(cs.surfaceContainerHigh)
                    .clickable { vm.updateScale(1f, 1f) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                color = c.accent,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** A small piece of the app drawn at [choice], whatever size the rest of the screen has at the moment. */
@Composable
private fun ScalePreview(choice: ScaleChoice) {
    val phone = LocalPhoneDensity.current ?: LocalDensity.current
    CompositionLocalProvider(LocalDensity provides phone.scaledBy(choice)) {
        val cs = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(14.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(cs.surfaceContainer)
                .border(1.dp, cs.outlineVariant, shape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Preview", color = cs.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(52.dp).background(cs.surfaceContainerHighest, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.LiveTv, contentDescription = null, modifier = Modifier.size(28.dp), tint = cs.primary)
                }
                Column(Modifier.weight(1f)) {
                    Text("Channel name", color = cs.onSurface, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    Text("বাংলা লেখা এমন দেখাবে", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(22.dp), tint = FavoriteGold)
            }
            Text(
                "Menus, buttons and lists get this size.",
                color = cs.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
