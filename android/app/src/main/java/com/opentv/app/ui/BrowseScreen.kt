package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter

/**
 * The "Browse" tab: every channel in a grid of cards (rows and columns), nothing folded away behind a country page.
 * Pills choose the source (all, one of the four countries, the sports of the other countries), a genre pill
 * opens the list of all genres, and the box filters by name.
 */
@Composable
fun BrowseScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var filter by rememberSaveable { mutableStateOf("") }
    var pickGenre by remember { mutableStateOf(false) }
    val source = vm.browseSource
    val genre = vm.browseGenre
    val genreName = genre?.let { id -> vm.genres.firstOrNull { it.id == id }?.name ?: id }
    val shown = remember(vm.offer, source, genre, filter) { CatalogFilter.select(vm.offer, source, genre, filter) }
    val showLogo = !vm.playback.dataSaver
    val playingId = vm.playback.channel?.id
    val favorites = vm.library.favorites.toList()
    val favoriteIds = remember(favorites) { favorites.mapTo(HashSet()) { it.id } }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Browse", subtitle = if (vm.dataReady) "${shown.size} channels" else null) {
            HeaderActions(vm)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { FilterPill("All", source == BrowseSource.All, { vm.browseSource = BrowseSource.All }) }
            items(vm.countries) { c ->
                FilterPill(
                    "${flagEmoji(c.code)}  ${c.name}",
                    source == BrowseSource.ByCountry(c.code),
                    { vm.browseSource = BrowseSource.ByCountry(c.code) },
                )
            }
            if (vm.otherSportsCount > 0) {
                item {
                    FilterPill(
                        "\u26BD  Sports of other countries",
                        source == BrowseSource.OtherSports,
                        { vm.browseSource = BrowseSource.OtherSports },
                    )
                }
            }
        }
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterPill(genreName ?: "Genres", genre != null, { pickGenre = true }, trailing = Icons.Filled.KeyboardArrowDown)
            if (genre != null) {
                TextButton(onClick = { vm.browseGenre = null }) { Text("Clear") }
            }
        }
        SearchField(filter, { filter = it }, "Search in this list", Modifier.padding(horizontal = 16.dp))
        when {
            !vm.dataReady -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                if (vm.dataLoading) CircularProgressIndicator()
                else Text("Channel data is missing from this build.", color = cs.onSurfaceVariant)
            }
            shown.isEmpty() -> EmptyState(Icons.Filled.Search, "No channel here right now", "Try another country or genre.")
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // the catalogue lists every channel once, so its id identifies the card
                items(shown, key = { it.id }) { ref ->
                    ChannelCard(
                        ref = ref,
                        showLogo = showLogo,
                        isPlaying = ref.id == playingId,
                        isFavorite = ref.id in favoriteIds,
                        onClick = { vm.open(ref, shown, "Browse") },
                        width = null,
                    )
                }
            }
        }
    }

    if (pickGenre) {
        GenrePickerDialog(
            genres = vm.genres,
            selected = genre,
            onSelect = { id ->
                vm.browseGenre = id
                pickGenre = false
            },
            onDismiss = { pickGenre = false },
        )
    }
}
