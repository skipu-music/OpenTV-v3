package com.opentv.app.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.Tab
import com.opentv.app.data.BrowseSource
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelRef
import com.opentv.app.stats.SecretTaps
import com.opentv.app.ui.theme.Accent
import com.opentv.app.ui.theme.Chocolate
import com.opentv.app.ui.theme.Cream
import com.opentv.app.ui.theme.FavoriteGold
import com.opentv.app.ui.theme.LiveRed

/** How many genres sit on the home screen as tiles (the "All genres" tile opens all of them). */
private const val TOP_GENRES = 8

/**
 * The home screen, in the style of a TV app: a big "continue watching" banner, then rows of channel cards
 * (recent, favorites), genres and the biggest countries. Typing in the search box swaps the rows for results.
 */
@Composable
fun HomeScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var query by rememberSaveable { mutableStateOf("") }
    var pickGenre by remember { mutableStateOf(false) }
    val secretTaps = remember { SecretTaps() }

    val q = query.trim().lowercase()
    val showLogo = !vm.playback.dataSaver
    val playingId = vm.playback.channel?.id
    val recents = vm.visible(vm.library.recents.toList())
    val favorites = vm.visible(vm.library.favorites.toList())
    val favoriteIds = favorites.mapTo(HashSet()) { it.id }
    val results = remember(query, vm.offer) { CatalogFilter.search(vm.offer, query) }
    val matchingCountries = if (q.isEmpty()) emptyList() else vm.countries.filter { it.name.lowercase().contains(q) }
    // a few big genres as tiles; the "All genres" tile opens the list of all of them
    val topGenres = remember(vm.genres) { vm.genres.take(TOP_GENRES) }

    // how many search results go side by side
    val pixelsPerDp = LocalDensity.current.density
    var columns by remember { mutableIntStateOf(3) }

    LazyColumn(
        modifier = Modifier.onSizeChanged { columns = ChannelGridRule.columns(it.width / pixelsPerDp) },
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "top") {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        // Seven quick taps open the owner's statistics screen (it needs the admin key to show anything).
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (secretTaps.tap(System.currentTimeMillis())) vm.navigate(Screen.Admin)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DefaultLogo(Modifier.size(44.dp))
                    Text(
                        buildAnnotatedString {
                            append("Open")
                            withStyle(SpanStyle(color = cs.primary)) { append("TV") }
                        },
                        Modifier.padding(start = 10.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        color = cs.onBackground,
                        maxLines = 1,
                    )
                }
                if (vm.recorder.lives.isNotEmpty()) {
                    RecordingPill { vm.selectTab(Tab.RECORDINGS) }
                }
                HeaderActions(vm)
            }
        }
        item(key = "search") {
            SearchField(query, { query = it }, "Search channels or countries", Modifier.padding(horizontal = 16.dp))
        }

        if (!vm.dataReady) {
            item {
                if (vm.dataLoading) {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SkeletonCards(count = 1, height = 168.dp)
                        SkeletonCards(count = 4)
                    }
                } else {
                    Text(
                        "Channel data is missing from this build. Run node scripts/build-data.mjs, then rebuild.",
                        Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            return@LazyColumn
        }

        if (q.isNotEmpty()) {
            if (results.isNotEmpty()) {
                item { SectionHeader("Channels") }
                items(results.chunked(columns)) { line ->
                    ChannelGridLine(vm, line, columns) { vm.open(it, results, "Search") }
                }
            }
            if (matchingCountries.isNotEmpty()) {
                item { SectionHeader("Countries") }
                items(matchingCountries) { c ->
                    BrowseCard(
                        c.code,
                        c.name,
                        c.count,
                        onClick = { vm.showBrowse(BrowseSource.ByCountry(c.code)) },
                        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    )
                }
            }
            if (results.isEmpty() && matchingCountries.isEmpty()) {
                item { EmptyState(Icons.Filled.Search, "Nothing found", "No channel or country matches \"${query.trim()}\".") }
            }
            return@LazyColumn
        }

        // ---- the banner ----
        item(key = "hero") { Hero(vm, recents, favorites, showLogo) }

        // ---- rows of channel cards ----
        if (recents.isNotEmpty()) {
            item { SectionHeader("Continue watching") { vm.navigate(Screen.Recent) } }
            item {
                ChannelRowOfCards(vm, recents, "Recent", favoriteIds, playingId, showLogo)
            }
        }
        if (favorites.isNotEmpty()) {
            item { SectionHeader("My favorites") { vm.selectTab(Tab.FAVORITES) } }
            item {
                ChannelRowOfCards(vm, favorites, "Favorites", favoriteIds, playingId, showLogo)
            }
        }
        if (vm.genres.isNotEmpty()) {
            item { SectionHeader("Browse by category") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item { AllGenresTile({ pickGenre = true }) }
                    items(topGenres) { g ->
                        GenreTile(g.name, g.id, { vm.showBrowse(BrowseSource.All, g.id) })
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
                            c.code,
                            c.name,
                            c.count,
                            onClick = { vm.showBrowse(BrowseSource.ByCountry(c.code)) },
                            modifier = Modifier.width(230.dp),
                        )
                    }
                    if (vm.otherSportsCount > 0) {
                        item {
                            BrowseCard(
                                BADGE_SPORTS,
                                "Sports of other countries",
                                vm.otherSportsCount,
                                onClick = { vm.showBrowse(BrowseSource.OtherSports) },
                                modifier = Modifier.width(260.dp),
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
                    style = MaterialTheme.typography.bodySmall,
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
    favoriteIds: Set<String>,
    playingId: String?,
    showLogo: Boolean,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(list) { ref ->
            ChannelCard(
                ref = ref,
                showLogo = showLogo,
                isPlaying = ref.id == playingId,
                isFavorite = ref.id in favoriteIds,
                onClick = { vm.open(ref, list, title) },
                onToggleFavorite = { vm.library.toggleFavorite(ref) },
            )
        }
    }
}

/** Red "REC" pill at the top while something is being recorded; it opens the recordings. */
@Composable
private fun RecordingPill(onClick: () -> Unit) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(LiveRed.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.FiberManualRecord, contentDescription = null, modifier = Modifier.size(10.dp), tint = LiveRed)
        Text("REC", Modifier.padding(start = 4.dp), color = LiveRed, style = MaterialTheme.typography.labelMedium)
    }
}

/**
 * The big banner: the channel that plays now, else the one watched last, else a favorite; for a new
 * user a welcome that leads to Browse. It is drawn in the logo's colours in both themes.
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
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF4E2A15), Color(0xFF1D1210))))
            .drawBehind {
                // a soft orange light in the top right corner
                val center = Offset(size.width * 0.92f, 0f)
                val radius = size.width * 0.7f
                drawCircle(
                    brush = Brush.radialGradient(listOf(Accent.copy(alpha = 0.36f), Color.Transparent), center, radius),
                    radius = radius,
                    center = center,
                )
            }
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (playing != null) PlayingBars(Accent)
                Text(label, color = Accent, style = MaterialTheme.typography.labelSmall)
            }
            // a channel's name stays on one line and slides when it is long; the welcome sentence may take two
            Text(
                ref?.name ?: "Live TV from all over the world",
                Modifier.padding(top = 6.dp).then(if (ref != null) Modifier.ticker() else Modifier),
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = if (ref != null) 1 else 2,
            )
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                    colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Chocolate),
                ) {
                    if (ref != null) Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(if (ref != null) "Play" else "Browse channels", Modifier.padding(start = if (ref != null) 4.dp else 0.dp))
                }
                if (ref != null) {
                    val fav = vm.library.isFavorite(ref.id)
                    IconButton(
                        onClick = { vm.library.toggleFavorite(ref) },
                        modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.12f)),
                    ) {
                        Icon(
                            if (fav) Icons.Filled.Star else Icons.Filled.StarBorder,
                            contentDescription = if (fav) "Remove favorite" else "Add favorite",
                            tint = if (fav) FavoriteGold else Color.White,
                        )
                    }
                }
            }
        }
        if (ref != null) {
            Box {
                ChannelLogo(ref, showLogo, Modifier.size(104.dp), shape = RoundedCornerShape(20.dp), contentPadding = 12.dp)
                if (ref.id != playing?.id && ref.id in LocalMaybeOff.current) MaybeOffBadge(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp))
            }
        } else {
            DefaultLogo(Modifier.size(112.dp))
        }
    }
}
