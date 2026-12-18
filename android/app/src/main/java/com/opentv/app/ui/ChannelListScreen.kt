package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import com.opentv.app.NavTabs
import com.opentv.app.Screen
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

/** A country, genre, favorites or recent list with a text filter (and genre chips for countries). */
@Composable
fun ChannelListScreen(vm: MainViewModel, screen: Screen) {
    val title: String
    val loaded: List<ChannelRef>? = when (screen) {
        is Screen.Country -> {
            title = vm.countries.firstOrNull { it.code == screen.code }?.name ?: screen.code
            produceState<List<ChannelRef>?>(null, screen) {
                value = vm.repo.channels(screen.code).map { it.toRef() }
            }.value
        }
        is Screen.Genre -> {
            title = vm.genres.firstOrNull { it.id == screen.id }?.name ?: screen.id
            produceState<List<ChannelRef>?>(null, screen) { value = vm.repo.genreChannels(screen.id) }.value
        }
        Screen.Favorites -> { title = "Favorites"; vm.library.favorites.toList() }
        Screen.Recent -> { title = "Recent"; vm.library.recents.toList() }
        else -> { title = ""; emptyList<ChannelRef>() }
    }

    // Genre chips only make sense on a country page: need categories, which live on the full Channel.
    val categoriesByChannel = if (screen is Screen.Country) {
        produceState<Map<String, List<String>>>(emptyMap(), screen) {
            value = vm.repo.channels(screen.code).associate { it.id to it.categories }
        }.value
    } else emptyMap()
    val categories = categoriesByChannel.values.flatten().distinct().sorted()

    var filter by remember(screen) { mutableStateOf("") }
    var category by remember(screen) { mutableStateOf<String?>(null) }

    val shown = loaded?.filter { ref ->
        (filter.isBlank() || ref.name.contains(filter.trim(), ignoreCase = true)) &&
            (category == null || categoriesByChannel[ref.id]?.contains(category) == true)
    }

    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (NavTabs.isTabRoot(screen)) {
                Spacer(Modifier.width(12.dp))
            } else {
                IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            }
            Text(
                title,
                Modifier.weight(1f),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ThemeToggle(vm)
        }
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            placeholder = { Text("Filter") },
            shape = RoundedCornerShape(14.dp),
        )
        if (categories.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Chip("All", category == null) { category = null } }
                items(categories) { id ->
                    Chip(vm.genres.firstOrNull { it.id == id }?.name ?: id, category == id) {
                        category = if (category == id) null else id
                    }
                }
            }
        }
        when {
            shown == null -> Text("Loading…", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            shown.isEmpty() -> Text(
                if (screen == Screen.Favorites) "Tap the star next to a channel to save it here." else "No channels.",
                Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(shown) { ref -> vm.channelRow(ref, shown, title) }
            }
        }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Text(
        label,
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) cs.primary.copy(alpha = 0.22f) else cs.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = if (selected) cs.primary else cs.onSurface,
        maxLines = 1,
    )
}
