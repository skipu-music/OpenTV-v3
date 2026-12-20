package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.Tab
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelRef
import com.opentv.app.stats.SecretTaps

private val RecordingRed = Color(0xFFFF4D4D)
private val HeroTop = Color(0xFF1E5FBF)
private val HeroBottom = Color(0xFF0B1F3F)

/** How many genres sit on the home screen as small pills (the "Genres" pill opens all of them). */
private const val TOP_GENRES = 5

/**
 * The home screen, in the style of a TV app: a big "continue watching" banner, then rows of channel cards
 * (recent, favorites), genres and the biggest countries. Typing in the search box swaps the rows for results.
 */
@Composable
fun HomeScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var pickGenre by remember { mutableStateOf(false) }
    val secretTaps = remember { SecretTaps() }

    val q = query.trim().lowercase()
    val showLogo = !vm.playback.dataSaver
    val playingId = vm.playback.channel?.id
    val recents = vm.visible(vm.library.recents.toList())
    val favorites = vm.visible(vm.library.favorites.toList())
    val results = remember(query, vm.offer) { CatalogFilter.search(vm.offer, query) }
    val matchingCountries = if (q.isEmpty()) emptyList() else vm.countries.filter { it.name.lowercase().contains(q) }
    // a few big genres as small pills; the "Genres" pill opens the list of all of them
    val topGenres = remember(vm.genres) { vm.genres.take(TOP_GENRES) }

    LazyColumn(
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "OpenTV",
                    Modifier
                        .weight(1f)
                        // Seven quick taps open the owner's statistics screen (it needs the admin key to show anything).
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (secretTaps.tap(System.currentTimeMillis())) vm.navigate(Screen.Admin)
                        },
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = cs.primary,
                )
                if (vm.recorder.lives.isNotEmpty()) {
                    RecordingPill { vm.selectTab(Tab.RECORDINGS) }
                }
                ThemeToggle(vm)
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                singleLine = true,
                placeholder = {
                    Text("Search channels or countries", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                shape = RoundedCornerShape(28.dp),
            )
        }

        if (!vm.dataReady) {
            item {
                Text(
                    if (vm.dataLoading) "Loading channels…"
                    else "Channel data is missing from this build. Run node scripts/build-data.mjs, then rebuild.",
                    Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                    color = cs.onSurfaceVariant,
                )
            }
            return@LazyColumn
        }

        if (q.isNotEmpty()) {
            if (results.isNotEmpty()) {
                item { SectionHeader("Channels") }
                items(results) { ref ->
                    Row(Modifier.padding(horizontal = 16.dp)) { vm.channelRow(ref, results, "Search") }
                }
            }
            if (matchingCountries.isNotEmpty()) {
                item { SectionHeader("Countries") }
                items(matchingCountries) { c ->
                    BrowseCard(
                        flagEmoji(c.code),
                        c.name,
                        c.count,
                        onClick = { vm.showBrowse(BrowseSource.ByCountry(c.code)) },
                        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    )
                }
            }
            if (results.isEmpty() && matchingCountries.isEmpty()) {
                item {
                    Text(
                        "Nothing found for \"${query.trim()}\".",
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            return@LazyColumn
        }

        // ---- the banner ----
        item { Hero(vm, recents, favorites, showLogo) }

        // ---- rows of channel cards ----
        if (recents.isNotEmpty()) {
            item { SectionHeader("Continue watching") { vm.navigate(Screen.Recent) } }
            item {
                ChannelRowOfCards(vm, recents, "Recent", favorites, playingId, showLogo)
            }
        }
        if (favorites.isNotEmpty()) {
            item { SectionHeader("My favorites") { vm.selectTab(Tab.FAVORITES) } }
            item {
                ChannelRowOfCards(vm, favorites, "Favorites", favorites, playingId, showLogo)
            }
        }
        if (vm.genres.isNotEmpty()) {
            item { SectionHeader("Genres") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item { GenreChip("Genres", active = false, onClick = { pickGenre = true }) }
                    items(topGenres) { g ->
                        Text(
                            g.name,
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(cs.surfaceVariant)
                                .clickable { vm.showBrowse(BrowseSource.All, g.id) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            color = cs.onSurface,
                            fontSize = 13.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (vm.countries.isNotEmpty() || vm.otherSportsCount > 0) {
            item { SectionHeader("Channels by country") { vm.showBrowse(BrowseSource.All) } }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(vm.countries) { c ->
                        BrowseCard(
                            flagEmoji(c.code),
                            c.name,
                            c.count,
                            onClick = { vm.showBrowse(BrowseSource.ByCountry(c.code)) },
                            modifier = Modifier.width(190.dp),
                        )
                    }
                    if (vm.otherSportsCount > 0) {
                        item {
                            BrowseCard(
                                "\u26BD",
                                "Sports of other countries",
                                vm.otherSportsCount,
                                onClick = { vm.showBrowse(BrowseSource.OtherSports) },
                                modifier = Modifier.width(190.dp),
                            )
                        }
                    }
                }
            }
        }

        if (vm.statsEnabled) {
            item {
                Text(
                    "Installs are counted anonymously (phone model and Android version only).",
                    Modifier.padding(horizontal = 16.dp),
                    color = cs.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }
    }

    if (pickGenre) {
        GenrePickerDialog(
            genres = vm.genres,
            selected = null,
            onSelect = { id ->
                pickGenre = false
                vm.showBrowse(BrowseSource.All, id)
            },
            onDismiss = { pickGenre = false },
        )
    }
}

/** One horizontally scrolling row of channel cards; tapping one plays it with this row as the next / previous list. */
@Composable
private fun ChannelRowOfCards(
    vm: MainViewModel,
    list: List<ChannelRef>,
    title: String,
    favorites: List<ChannelRef>,
    playingId: String?,
    showLogo: Boolean,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(list) { ref ->
            ChannelCard(
                ref = ref,
                showLogo = showLogo,
                isPlaying = ref.id == playingId,
                isFavorite = favorites.any { it.id == ref.id },
                onClick = { vm.open(ref, list, title) },
            )
        }
    }
}

/** Red "REC" pill at the top while something is being recorded; it opens the recordings. */
@Composable
private fun RecordingPill(onClick: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(RecordingRed.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(10.dp), RecordingRed)
        Text("REC", Modifier.padding(start = 4.dp), color = RecordingRed, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * The big banner: the channel that plays now, else the one watched last, else a favorite; for a new
 * user a welcome that leads to Browse.
 */
@Composable
private fun Hero(vm: MainViewModel, recents: List<ChannelRef>, favorites: List<ChannelRef>, showLogo: Boolean) {
    val playing = vm.playback.channel?.toRef()
    val (ref, label) = when {
        playing != null -> playing to "NOW PLAYING"
        recents.isNotEmpty() -> recents.first() to "CONTINUE WATCHING"
        favorites.isNotEmpty() -> favorites.first() to "FROM YOUR FAVORITES"
        else -> null to "WELCOME"
    }
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(HeroTop, HeroBottom)))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ref != null) {
            ChannelLogo(
                ref,
                showLogo,
                Modifier.size(96.dp),
                shape = RoundedCornerShape(18.dp),
                background = LogoTile,
                contentPadding = 10.dp,
            )
        }
        Column(Modifier.weight(1f).padding(start = if (ref != null) 16.dp else 0.dp)) {
            Text(label, color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(
                ref?.name ?: "Watch live TV from all over the world",
                Modifier.padding(top = 2.dp),
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        when {
                            ref == null -> vm.selectTab(Tab.BROWSE)
                            playing != null -> vm.navigate(Screen.Player)
                            else -> {
                                val fromRecents = recents.any { it.id == ref.id }
                                vm.open(ref, if (fromRecents) recents else favorites, if (fromRecents) "Recent" else "Favorites")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = HeroBottom),
                ) {
                    if (ref != null) Icon(Icons.Filled.PlayArrow, null, Modifier.size(20.dp))
                    Text(if (ref != null) "Play" else "Browse channels", Modifier.padding(start = if (ref != null) 4.dp else 0.dp))
                }
                if (ref != null) {
                    val fav = vm.library.isFavorite(ref.id)
                    IconButton(onClick = { vm.library.toggleFavorite(ref) }) {
                        Icon(
                            if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                            if (fav) "Remove favorite" else "Add favorite",
                            tint = if (fav) Color(0xFFFFC107) else Color.White,
                        )
                    }
                }
            }
        }
    }
}
