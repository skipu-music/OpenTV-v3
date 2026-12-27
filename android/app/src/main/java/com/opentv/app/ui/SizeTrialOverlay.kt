package com.opentv.app.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.NavTabs
import com.opentv.app.Screen
import kotlin.math.roundToInt

/**
 * The Countries page as it would look at [SizeTrial.choice], over the whole screen, and the slider that is being
 * moved drawn again exactly where it is. The finger stays on the real slider underneath; this is only a picture.
 */
@Composable
fun SizeTrialOverlay(vm: MainViewModel, trial: SizeTrial) {
    val cs = MaterialTheme.colorScheme
    val phone = LocalPhoneDensity.current ?: LocalDensity.current

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalDensity provides phone.scaledBy(trial.choice), LocalScaleChoice provides trial.choice) {
            Surface(Modifier.fillMaxSize(), color = cs.background, contentColor = cs.onBackground) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    Box(Modifier.weight(1f)) { BrowseScreen(vm) }
                    AppTabBar(selected = NavTabs.tabOf(Screen.Browse), recording = vm.recorder.lives.isNotEmpty(), onSelect = {})
                }
            }
        }

        // the floating bar: a little wider than the slider all round, so the slider itself stays where it was
        val pad = 12.dp
        val density = LocalDensity.current
        val padPx = with(density) { pad.roundToPx() }
        Surface(
            Modifier
                // (screen coordinates, whatever the language's reading direction)
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { IntOffset(trial.place.left.roundToInt() - padPx, trial.place.top.roundToInt() - padPx) }
                .width(with(density) { trial.place.width.toDp() } + pad * 2),
            shape = RoundedCornerShape(20.dp),
            color = cs.surface,
            contentColor = cs.onSurface,
            shadowElevation = 12.dp,
        ) {
            SizeSlider(
                textSlider = trial.textSlider,
                value = if (trial.textSlider) trial.choice.text else trial.choice.display,
                color = cs.onSurface,
                onChange = {},
                onDone = {},
                touch = remember { MutableInteractionSource() },
                modifier = Modifier.padding(pad),
            )
        }
    }
}
