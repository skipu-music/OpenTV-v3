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
import androidx.compose.ui.graphics.Color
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
 * The "Countries" tab: one line of round buttons - first the category (it shows the chosen one and opens the list),
 * then the countries (tap the chosen country again for all of them) - and every channel of that choice in a grid of
 * cards. Search and the order of the cards are at the top right. The whole top slides away while the list is pushed up.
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

    BringBarsBack(vm.dataReady && shown.isEmpty())

    Column(Modifier.fillMaxSize()) {
        HidingTop(keep = searching) {
            if (searching) {
                SearchHeader(filter, { filter = it }, onClose = { closeSearch() })
            } else {
                ScreenHeader("Countries", subtitle = if (vm.dataReady) "${shown.size} channels" else null, onBack = { vm.back() }) {
                    IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, contentDescription = "Search") }
                    MoreMenu(vm)
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
        }

        // (kept outside the hiding part, so the line of buttons is where it was when it comes back)
        val stripState = rememberLazyListState()
        LaunchedEffect(source, choices.size) {
            val at = choices.indexOfFirst { it.source == source }
            // keep the chosen country in view, with a bit of the one before it (the category button is item 0)
            stripState.animateScrollToItem(at.coerceAtLeast(0))
        }
        HidingTop(keep = shown.isEmpty()) {
            LazyRow(
                state = stripState,
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    CategoryChip(genre, genreName ?: "All", selected = source == BrowseSource.All) { pickGenre = true }
                }
                items(choices) { choice ->
                    CountryChip(choice.badge, choice.label, selected = choice.source == source) {
                        vm.browseSource = if (choice.source == source) BrowseSource.All else choice.source
                    }
                }
            }
            HorizontalDivider(color = cs.outlineVariant)
        }

        when {
            !vm.dataReady -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                if (vm.dataLoading) CircularProgressIndicator()
                else Text("Channel data is missing from this build.", color = cs.onSurfaceVariant)
            }
            shown.isEmpty() -> EmptyState(Icons.Filled.Search, "No channel here right now", "Try another country or category.")
            else -> Box(Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    columns = ChannelColumns,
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
                    text = { Scaled { Text(order.label) } },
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
                text = { Scaled { Text(if (dark) "Light theme" else "Dark theme") } },
                onClick = {
                    open = false
                    vm.setDarkTheme(!dark)
                },
                leadingIcon = { Icon(if (dark) Icons.Filled.LightMode else Icons.Filled.DarkMode, contentDescription = null) },
            )
            DropdownMenuItem(
                text = { Scaled { Text("Settings") } },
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
        ChipPointer(selected)
    }
}

/**
 * The first button of the line: the category. It shows the chosen one ("All" = every category) and opens the list.
 * [selected]: no country is chosen, so this is the list on screen; a chosen category keeps its outline either way.
 */
@Composable
private fun CategoryChip(genreId: String?, label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(if (selected) cs.primaryContainer else cs.surface)
                .border(
                    if (selected) 2.dp else 1.dp,
                    if (selected || genreId != null) cs.primary else cs.outlineVariant,
                    CircleShape,
                )
                .clickable(onClickLabel = "Choose a category", onClick = onClick)
                .padding(start = 7.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (genreId == null) {
                CountryBadge(BADGE_ALL, 34.dp)
            } else {
                val style = genreStyle(genreId)
                Box(Modifier.size(34.dp).background(style.color, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(style.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = Color.White)
                }
            }
            Text(
                label,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) cs.onPrimaryContainer else cs.onSurface,
                maxLines = 1,
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = cs.onSurfaceVariant)
        }
        ChipPointer(selected)
    }
}

/** The small pointer under the chosen button. */
@Composable
private fun ChipPointer(selected: Boolean) {
    val pointer = MaterialTheme.colorScheme.primary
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
