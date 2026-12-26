package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.data.ChannelRef

/** The space between two channel cards (and half of what is kept at the sides). */
private val CardGap = 10.dp

/** Three cards side by side on a phone held upright; on a wide screen as many as fit, never fewer than three. */
object ChannelColumns : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = ChannelGridRule.columns(availableSize / density)
        val free = (availableSize - spacing * (count - 1)).coerceAtLeast(0)
        return List(count) { free / count + if (it < free % count) 1 else 0 }
    }
}

/** Every list of channels in the app: cards in [ChannelColumns]. [list] (named [title]) becomes the next/previous playlist. */
@Composable
fun ChannelGrid(
    vm: MainViewModel,
    shown: List<ChannelRef>,
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    onClick: (ChannelRef) -> Unit,
) {
    val playingId = vm.playback.channel?.id
    val showLogo = !vm.playback.dataSaver
    LazyVerticalGrid(
        columns = ChannelColumns,
        modifier = modifier,
        state = state,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = CardGap, end = CardGap, top = 12.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(CardGap),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(shown) { ref ->
            ChannelCard(
                ref = ref,
                showLogo = showLogo,
                isPlaying = ref.id == playingId,
                isFavorite = vm.library.isFavorite(ref.id),
                onClick = { onClick(ref) },
                onToggleFavorite = { vm.library.toggleFavorite(ref) },
                width = null,
            )
        }
    }
}

/** One line of up to [columns] cards, for a list that is not a grid itself (the search results on the home page). */
@Composable
fun ChannelGridLine(vm: MainViewModel, line: List<ChannelRef>, columns: Int, onClick: (ChannelRef) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = CardGap), horizontalArrangement = Arrangement.spacedBy(CardGap)) {
        line.forEach { ref ->
            ChannelCard(
                ref = ref,
                showLogo = !vm.playback.dataSaver,
                isPlaying = ref.id == vm.playback.channel?.id,
                isFavorite = vm.library.isFavorite(ref.id),
                onClick = { onClick(ref) },
                onToggleFavorite = { vm.library.toggleFavorite(ref) },
                modifier = Modifier.weight(1f),
                width = null,
            )
        }
        repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
    }
}
