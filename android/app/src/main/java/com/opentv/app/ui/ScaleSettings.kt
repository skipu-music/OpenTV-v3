package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel

/** A size slider is being moved: show the app at [choice]; [place] is where that slider is on the screen. */
data class SizeTrial(val choice: ScaleChoice, val textSlider: Boolean, val place: Rect)

/**
 * Two sliders, display size and text size. While a finger moves one of them, Settings gives way to the Countries page
 * at that size with only the slider left floating over it (like the brightness slider of the phone). When the finger
 * is lifted, Settings is back and the whole app has the new size.
 */
@Composable
internal fun ScaleSettings(vm: MainViewModel, c: PanelColors) {
    val applied = vm.scaleChoice
    var display by remember(applied) { mutableFloatStateOf(applied.display) }
    var text by remember(applied) { mutableFloatStateOf(applied.text) }
    val cs = MaterialTheme.colorScheme

    val displayTouch = remember { MutableInteractionSource() }
    val textTouch = remember { MutableInteractionSource() }
    val movingDisplay by displayTouch.collectIsDraggedAsState()
    val movingText by textTouch.collectIsDraggedAsState()
    var displayPlace by remember { mutableStateOf(Rect.Zero) }
    var textPlace by remember { mutableStateOf(Rect.Zero) }

    // (worked out while composing, so that lifting or putting down the finger draws this again)
    val choice = ScaleChoice(ScaleRule.display(display), ScaleRule.text(text))
    val trial = when {
        movingDisplay -> SizeTrial(choice, false, displayPlace)
        movingText -> SizeTrial(choice, true, textPlace)
        else -> null
    }
    SideEffect { vm.sizeTrial = trial }
    DisposableEffect(Unit) { onDispose { vm.sizeTrial = null } }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        SizeSlider(
            textSlider = false,
            value = display,
            color = c.text,
            onChange = { display = it },
            onDone = { vm.updateScale(display, text) },
            touch = displayTouch,
            modifier = Modifier.onGloballyPositioned { displayPlace = it.boundsInRoot() },
        )
        SizeSlider(
            textSlider = true,
            value = text,
            color = c.text,
            onChange = { text = it },
            onDone = { vm.updateScale(display, text) },
            touch = textTouch,
            modifier = Modifier.onGloballyPositioned { textPlace = it.boundsInRoot() },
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

/** The name, the percentage and the slider; drawn the same in Settings and floating over the trial page. */
@Composable
internal fun SizeSlider(
    textSlider: Boolean,
    value: Float,
    color: Color,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    touch: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    val min = if (textSlider) ScaleRule.TEXT_MIN else ScaleRule.DISPLAY_MIN
    val max = if (textSlider) ScaleRule.TEXT_MAX else ScaleRule.DISPLAY_MAX
    val percent = ScaleRule.percent(if (textSlider) ScaleRule.text(value) else ScaleRule.display(value))
    Column(modifier.fillMaxWidth()) {
        Text("${if (textSlider) "Text size" else "Display size"}: $percent%", color = color)
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = min..max,
            steps = ScaleRule.stops(min, max),
            interactionSource = touch,
        )
    }
}
