package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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

    BringBarsBack(shown.isEmpty())
    // (kept here, so the line of categories is where it was when the top comes back)
    val pillState = rememberLazyListState()

    Column(Modifier.fillMaxWidth()) {
        HidingTop(keep = shown.isEmpty()) {
            ScreenHeader(
                title,
                // the cards have no star button: holding one down adds it to or takes it out of the favorites
                subtitle = (if (shown.size == 1) "1 channel" else "${shown.size} channels") +
                    (if (screen == Screen.Favorites && shown.isNotEmpty()) " · hold one to remove it" else ""),
                onBack = if (NavTabs.isTabRoot(screen)) null else ({ vm.back() }),
            ) {
                HeaderActions(vm)
            }
            SearchField(filter, { filter = it }, "Filter this list", Modifier.padding(horizontal = 16.dp))
            if (categories.isNotEmpty()) {
                LazyRow(
                    state = pillState,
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
        }
        when {
            shown.isNotEmpty() -> ChannelGrid(vm, shown) { vm.open(it, shown, title) }
            screen == Screen.Favorites && loaded.isEmpty() -> EmptyState(
                Icons.Filled.Star,
                "No favorites yet",
                "Hold a channel down to keep it here.",
            ) {
                Button(onClick = { vm.selectTab(Tab.BROWSE) }) { Text("Browse channels") }
            }
            screen == Screen.Recent && loaded.isEmpty() ->
                EmptyState(Icons.Filled.History, "Nothing watched yet", "Channels you watch appear here.")
            else -> EmptyState(Icons.Filled.Search, "No channels", "Nothing in this list matches.")
        }
    }
}
