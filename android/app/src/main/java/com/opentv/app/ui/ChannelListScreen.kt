package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.NavTabs
import com.opentv.app.Screen
import com.opentv.app.Tab
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelRef

/** One channel row wired to playback + favorites; [list] (named [title]) becomes the next/previous playlist. */
@Composable
fun MainViewModel.channelRow(ref: ChannelRef, list: List<ChannelRef>, title: String) {
    ChannelRow(
        ref = ref,
        isPlaying = ref.id == playback.channel?.id,
        isFavorite = library.isFavorite(ref.id),
        showLogo = !playback.dataSaver,
        onClick = { open(ref, list, title) },
        onToggleFavorite = { library.toggleFavorite(ref) },
    )
}

/** A country, genre, favorites or recent list with a text filter (and genre pills for countries). */
@Composable
fun ChannelListScreen(vm: MainViewModel, screen: Screen) {
    val title: String
    // Lists come from what the app offers and what works right now (vm.offer); favorites / recent are filtered the same way.
    val loaded: List<ChannelRef> = when (screen) {
        is Screen.Country -> {
            title = vm.countries.firstOrNull { it.code == screen.code }?.name ?: screen.code
            remember(screen, vm.offer) { CatalogFilter.select(vm.offer, BrowseSource.ByCountry(screen.code), null, "") }
        }
        is Screen.Genre -> {
            title = vm.genres.firstOrNull { it.id == screen.id }?.name ?: screen.id
            remember(screen, vm.offer) { CatalogFilter.select(vm.offer, BrowseSource.All, screen.id, "") }
        }
        Screen.Favorites -> { title = "Favorites"; vm.visible(vm.library.favorites.toList()) }
        Screen.Recent -> { title = "Recent"; vm.visible(vm.library.recents.toList()) }
        else -> { title = ""; emptyList() }
    }

    // Genre pills only make sense on a country page.
    val categoriesByChannel: Map<String, List<String>> = if (screen is Screen.Country) {
        remember(screen, vm.offer) {
            vm.offer.filter { it.ref.cc == screen.code }.associate { it.ref.id to it.categories }
        }
    } else emptyMap()
    val categories = categoriesByChannel.values.flatten().distinct().sorted()

    var filter by remember(screen) { mutableStateOf("") }
    var category by remember(screen) { mutableStateOf<String?>(null) }

    val shown = loaded.filter { ref ->
        (filter.isBlank() || ref.name.contains(filter.trim(), ignoreCase = true)) &&
            (category == null || categoriesByChannel[ref.id]?.contains(category) == true)
    }

    Column(Modifier.fillMaxWidth()) {
        ScreenHeader(
            title,
            subtitle = if (shown.size == 1) "1 channel" else "${shown.size} channels",
            onBack = if (NavTabs.isTabRoot(screen)) null else ({ vm.back() }),
        ) {
            HeaderActions(vm)
        }
        SearchField(filter, { filter = it }, "Filter this list", Modifier.padding(horizontal = 16.dp))
        if (categories.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { FilterPill("All", category == null, { category = null }) }
                items(categories) { id ->
                    FilterPill(
                        vm.genres.firstOrNull { it.id == id }?.name ?: id,
                        category == id,
                        { category = if (category == id) null else id },
                    )
                }
            }
        }
        when {
            shown.isNotEmpty() -> LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(shown) { ref -> vm.channelRow(ref, shown, title) }
            }
            screen == Screen.Favorites && loaded.isEmpty() -> EmptyState(
                Icons.Filled.Star,
                "No favorites yet",
                "Tap the star next to a channel to keep it here.",
            ) {
                Button(onClick = { vm.selectTab(Tab.BROWSE) }) { Text("Browse channels") }
            }
            screen == Screen.Recent && loaded.isEmpty() ->
                EmptyState(Icons.Filled.History, "Nothing watched yet", "Channels you watch appear here.")
            else -> EmptyState(Icons.Filled.Search, "No channels", "Nothing in this list matches.")
        }
    }
}
