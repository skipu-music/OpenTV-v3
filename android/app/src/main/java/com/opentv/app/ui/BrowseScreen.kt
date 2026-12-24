package com.opentv.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelOrder
import com.opentv.app.ui.theme.LocalDarkTheme
import kotlinx.coroutines.launch

/** One choice of the strip at the top of the page. */
private class SourceChoice(val source: BrowseSource, val badge: String, val label: String)

/**
 * The "Countries" tab: round flags to choose the country, a category selector under them, then every channel of that
 * choice in a grid of cards. Search and the order of the cards are at the top right.
 */
@Composable
fun BrowseScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var pickGenre by remember { mutableStateOf(false) }
    val source = vm.browseSource
    val order = vm.browseOrder
    val genresHere = remember(vm.offer, source) { vm.genresIn(source) }
    // a remembered category that this country does not have counts as "All"
    val genre = vm.browseGenre?.takeIf { id -> genresHere.any { it.id == id } }
    val genreName = genre?.let { id -> genresHere.firstOrNull { it.id == id }?.name }
    val favorites = vm.library.favorites.toList()
    val favoriteIds = remember(favorites) { favorites.mapTo(HashSet()) { it.id } }
    val shown = remember(vm.offer, source, genre, filter, order, favoriteIds) {
        CatalogFilter.ordered(CatalogFilter.select(vm.offer, source, genre, filter), order, favoriteIds)
    }
    val showLogo = !vm.playback.dataSaver
    val playingId = vm.playback.channel?.id

    val choices = remember(vm.countries, vm.otherSportsCount) {
        buildList {
            add(SourceChoice(BrowseSource.All, BADGE_ALL, "All"))
            vm.countries.forEach { c ->
                add(SourceChoice(BrowseSource.ByCountry(c.code), c.code, if (c.code == "US") "USA" else c.name))
            }
            if (vm.otherSportsCount > 0) add(SourceChoice(BrowseSource.OtherSports, BADGE_SPORTS, "World sports"))
        }
    }
    val sourceName = choices.firstOrNull { it.source == source }?.label ?: "Channels"
    // the name of this list, shown in the player
    val listName = if (source == BrowseSource.All) "All channels" else sourceName

    // Another country, category, order or search text: show the new list from its first card.
    val gridState = rememberLazyGridState()
    val listKey = "${source.code}|$genre|${order.id}|${filter.trim()}"
    var shownKey by rememberSaveable { mutableStateOf(listKey) }
    LaunchedEffect(listKey) {
        if (listKey != shownKey) {
            gridState.scrollToItem(0)
            shownKey = listKey
        }
    }

    fun closeSearch() {
        searching = false
        filter = ""
    }
    BackHandler(enabled = searching) { closeSearch() }

    Column(Modifier.fillMaxSize()) {
        if (searching) {
            SearchHeader(filter, { filter = it }, onClose = { closeSearch() })
        } else {
            ScreenHeader("Countries", subtitle = if (vm.dataReady) "${shown.size} channels" else null, onBack = { vm.back() }) {
                IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, contentDescription = "Search") }
                MoreMenu(vm)
            }
        }

        HorizontalDivider(color = cs.outlineVariant)
        val stripState = rememberLazyListState()
        LaunchedEffect(source, choices.size) {
            val at = choices.indexOfFirst { it.source == source }
            // keep the chosen country in view, with a bit of the one before it
            if (at >= 0) stripState.animateScrollToItem((at - 1).coerceAtLeast(0))
        }
        LazyRow(
            state = stripState,
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(choices) { choice ->
                CountryChip(choice.badge, choice.label, selected = choice.source == source) { vm.browseSource = choice.source }
            }
        }
        HorizontalDivider(color = cs.outlineVariant)

        CategorySelector(genreName ?: "All", onClick = { pickGenre = true })
        HorizontalDivider(color = cs.outlineVariant)

        when {
            !vm.dataReady -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                if (vm.dataLoading) CircularProgressIndicator()
                else Text("Channel data is missing from this build.", color = cs.onSurfaceVariant)
            }
            shown.isEmpty() -> EmptyState(Icons.Filled.Search, "No channel here right now", "Try another country or category.")
            else -> Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 100.dp),
                    state = gridState,
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // the catalogue lists every channel once, so its id identifies the card
                    items(shown, key = { it.id }) { ref ->
                        ChannelCard(
                            ref = ref,
                            showLogo = showLogo,
                            isPlaying = ref.id == playingId,
                            isFavorite = ref.id in favoriteIds,
                            onClick = { vm.open(ref, shown, listName) },
                            onToggleFavorite = { vm.library.toggleFavorite(ref) },
                            width = null,
                        )
                    }
                }
                val farDown by remember(gridState) { derivedStateOf { gridState.firstVisibleItemIndex > 11 } }
                if (farDown) {
                    val scope = rememberCoroutineScope()
                    SmallFloatingActionButton(
                        onClick = { scope.launch { gridState.scrollToItem(0) } },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ) {
                        Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Back to top")
                    }
                }
            }
        }
    }

    if (pickGenre) {
        GenrePickerDialog(
            genres = genresHere,
            selected = genre,
            onSelect = { id ->
                vm.browseGenre = id
                pickGenre = false
            },
            onDismiss = { pickGenre = false },
        )
    }
}

/** The top of the page while searching: back closes it, the keyboard opens by itself. */
@Composable
private fun SearchHeader(value: String, onValueChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // only when the search has just been opened, not again after coming back from the player
        if (!focused) {
            focus.requestFocus()
            focused = true
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search") }
        SearchField(value, onValueChange, "Search channels", Modifier.weight(1f).focusRequester(focus))
    }
}

/** The three dots: the order of the channels, the theme and the settings. */
@Composable
private fun MoreMenu(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    val dark = LocalDarkTheme.current
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (order in ChannelOrder.values()) {
                DropdownMenuItem(
                    text = { Text(order.label) },
                    onClick = {
                        vm.browseOrder = order
                        open = false
                    },
                    leadingIcon = {
                        if (vm.browseOrder == order) Icon(Icons.Filled.Check, contentDescription = "Chosen")
                        else Spacer(Modifier.size(24.dp))
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(if (dark) "Light theme" else "Dark theme") },
                onClick = {
                    open = false
                    vm.setDarkTheme(!dark)
                },
                leadingIcon = { Icon(if (dark) Icons.Filled.LightMode else Icons.Filled.DarkMode, contentDescription = null) },
            )
            DropdownMenuItem(
                text = { Text("Settings") },
                onClick = {
                    open = false
                    vm.navigate(Screen.Settings)
                },
                leadingIcon = { Icon(Icons.Filled.Settings, contentDescription = null) },
            )
        }
    }
}

/** A round flag and the country's name; the chosen one is outlined and has a small pointer under it. */
@Composable
private fun CountryChip(badge: String, label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(if (selected) cs.primaryContainer else cs.surface)
                .border(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant, CircleShape)
                .selectable(selected = selected, role = Role.Tab, onClick = onClick)
                .padding(start = 7.dp, end = 18.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CountryBadge(badge, 34.dp)
            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                maxLines = 1,
            )
        }
        val pointer = cs.primary
        Canvas(Modifier.padding(bottom = 2.dp).size(width = 16.dp, height = 8.dp)) {
            if (selected) {
                val triangle = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width / 2f, size.height)
                    close()
                }
                drawPath(triangle, pointer)
            }
        }
    }
}

/** The wide "All (Category)" field that opens the list of categories. */
@Composable
private fun CategorySelector(name: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clip(CircleShape)
            .border(1.dp, cs.outline, CircleShape)
            .clickable(onClickLabel = "Choose a category", onClick = onClick)
            .padding(start = 20.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$name (Category)",
            Modifier.weight(1f).ticker(),
            style = MaterialTheme.typography.bodyLarge,
            color = cs.onBackground,
            maxLines = 1,
        )
        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = cs.onSurfaceVariant)
    }
}
