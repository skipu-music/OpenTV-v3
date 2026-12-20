package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter

/**
 * The "Browse" tab: every channel in a grid of cards (rows and columns), nothing folded away behind a country page.
 * Chips choose the source (all, one of the four countries, the sports of the other countries), a small genre pill
 * opens the list of all genres, and the box filters by name.
 */
@Composable
fun BrowseScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var filter by remember { mutableStateOf("") }
    var pickGenre by remember { mutableStateOf(false) }
    val source = vm.browseSource
    val genre = vm.browseGenre
    val genreName = genre?.let { id -> vm.genres.firstOrNull { it.id == id }?.name ?: id }
    val shown = remember(vm.offer, source, genre, filter) { CatalogFilter.select(vm.offer, source, genre, filter) }
    val showLogo = !vm.playback.dataSaver
    val playingId = vm.playback.channel?.id
    val favorites = vm.library.favorites.toList()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Browse",
                Modifier.weight(1f),
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = cs.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ThemeToggle(vm)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item { SourceChip("All", source == BrowseSource.All) { vm.browseSource = BrowseSource.All } }
            items(vm.countries) { c ->
                SourceChip(c.name, source == BrowseSource.ByCountry(c.code)) { vm.browseSource = BrowseSource.ByCountry(c.code) }
            }
            if (vm.otherSportsCount > 0) {
                item { SourceChip("Sports of other countries", source == BrowseSource.OtherSports) { vm.browseSource = BrowseSource.OtherSports } }
            }
        }
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GenreChip(genreName ?: "Genres", genre != null, onClick = { pickGenre = true })
            if (genre != null) {
                Text(
                    "Clear",
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.browseGenre = null }.padding(horizontal = 6.dp, vertical = 4.dp),
                    color = cs.primary,
                    fontSize = 13.sp,
                )
            }
            Text(
                if (vm.dataReady) "${shown.size} channels" else "",
                Modifier.weight(1f),
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
            )
        }
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            placeholder = { Text("Search in this list", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            shape = RoundedCornerShape(28.dp),
        )
        when {
            !vm.dataReady -> Text(
                if (vm.dataLoading) "Loading channels…" else "Channel data is missing from this build.",
                Modifier.padding(24.dp),
                color = cs.onSurfaceVariant,
            )
            shown.isEmpty() -> Text("No channel here right now.", Modifier.padding(24.dp), color = cs.onSurfaceVariant)
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 100.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shown) { ref ->
                    ChannelCard(
                        ref = ref,
                        showLogo = showLogo,
                        isPlaying = ref.id == playingId,
                        isFavorite = favorites.any { it.id == ref.id },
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

@Composable
private fun SourceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Text(
        label,
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) cs.primary.copy(alpha = 0.22f) else cs.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = if (selected) cs.primary else cs.onSurface,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
    )
}
