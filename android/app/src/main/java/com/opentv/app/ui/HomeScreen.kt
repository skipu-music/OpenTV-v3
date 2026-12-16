package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.data.ChannelRef
import com.opentv.app.stats.SecretTaps

@Composable
fun HomeScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ChannelRef>>(emptyList()) }
    val secretTaps = remember { SecretTaps() }
    LaunchedEffect(query) { results = vm.repo.search(query) }

    val q = query.trim().lowercase()
    val countries = if (q.isEmpty()) vm.countries else vm.countries.filter { it.name.lowercase().contains(q) }

    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "OpenTV",
                    Modifier
                        .weight(1f)
                        // Seven quick taps open the owner's statistics screen (it needs the admin key to show anything).
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (secretTaps.tap(System.currentTimeMillis())) vm.navigate(Screen.Admin)
                        },
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = cs.primary,
                )
                ThemeToggle(vm)
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text("Search channels or countries", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                shape = RoundedCornerShape(14.dp),
            )
        }

        if (!vm.dataReady) {
            item {
                Text(
                    if (vm.dataLoading) "Loading channels…"
                    else "Channel data is missing from this build. Run node scripts/build-data.mjs, then rebuild.",
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
            return@LazyColumn
        }

        if (results.isNotEmpty()) {
            item { Header("Channels") }
            items(results) { ref -> vm.channelRow(ref, results, "Search") }
        }

        if (q.isEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShortcutCard("Favorites", vm.library.favorites.size, Icons.Filled.Star, Modifier.weight(1f)) {
                        vm.navigate(Screen.Favorites)
                    }
                    ShortcutCard("Recent", vm.library.recents.size, Icons.Filled.History, Modifier.weight(1f)) {
                        vm.navigate(Screen.Recent)
                    }
                }
            }
            item {
                // Saved recordings; the dot is red while a channel is being recorded.
                val running = vm.recorder.lives.size
                val recording = running > 0
                ShortcutCard(
                    if (running > 1) "Recordings · recording $running now" else if (recording) "Recordings · recording now" else "Recordings",
                    vm.recorder.recordings.count { it.bytes > 0L },
                    Icons.Filled.FiberManualRecord,
                    Modifier.fillMaxWidth(),
                    iconTint = if (recording) Color(0xFFFF4D4D) else null,
                ) { vm.navigate(Screen.Recordings) }
            }
            if (vm.library.recents.isNotEmpty()) {
                item { Header("Continue watching") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(vm.library.recents) { ref ->
                            RecentTile(ref, !vm.playback.dataSaver) { vm.open(ref, vm.library.recents.toList(), "Recent") }
                        }
                    }
                }
            }
            if (vm.genres.isNotEmpty()) {
                item { Header("Genres") }
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(vm.genres) { g ->
                            Text(
                                g.name,
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(cs.surfaceVariant)
                                    .clickable { vm.navigate(Screen.Genre(g.id)) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                color = cs.onSurface,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        item { Header("Countries") }
        items(countries) { c ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .cardStyle()
                    .clickable { vm.navigate(Screen.Country(c.code)) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(flagEmoji(c.code), fontSize = 22.sp)
                Text(
                    c.name,
                    Modifier.weight(1f).padding(start = 12.dp),
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(c.count.toString(), color = cs.onSurfaceVariant)
            }
        }

        if (vm.statsEnabled) {
            item {
                Text(
                    "Installs are counted anonymously (phone model and Android version only).",
                    Modifier.padding(top = 12.dp),
                    color = cs.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        Modifier.padding(top = 12.dp),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

/** Favorites / Recent shortcut. Label and count are stacked so a long label never wraps mid-word. */
@Composable
private fun ShortcutCard(
    label: String,
    count: Int,
    icon: ImageVector,
    modifier: Modifier,
    iconTint: Color? = null,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .cardStyle()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = iconTint ?: cs.primary)
        Column(Modifier.padding(start = 10.dp)) {
            Text(
                label,
                color = cs.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Text(count.toString(), color = cs.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

/** Small tile used in the "Continue watching" row. */
@Composable
private fun RecentTile(ref: ChannelRef, showLogo: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ChannelLogo(ref, showLogo, Modifier.size(64.dp))
        Text(
            ref.name,
            Modifier.padding(top = 6.dp),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
