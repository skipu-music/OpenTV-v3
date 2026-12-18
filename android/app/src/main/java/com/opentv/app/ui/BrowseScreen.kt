package com.opentv.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen

/** The "Browse" tab: every genre and every country as cards, with a filter box. */
@Composable
fun BrowseScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var filter by remember { mutableStateOf("") }
    val q = filter.trim().lowercase()
    val genres = if (q.isEmpty()) vm.genres else vm.genres.filter { it.name.lowercase().contains(q) }
    val countries = if (q.isEmpty()) vm.countries else vm.countries.filter { it.name.lowercase().contains(q) }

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
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true,
            placeholder = { Text("Search countries and genres", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            shape = RoundedCornerShape(28.dp),
        )
        when {
            !vm.dataReady -> Text(
                if (vm.dataLoading) "Loading channels…" else "Channel data is missing from this build.",
                Modifier.padding(24.dp),
                color = cs.onSurfaceVariant,
            )
            genres.isEmpty() && countries.isEmpty() -> Text(
                "Nothing found.",
                Modifier.padding(24.dp),
                color = cs.onSurfaceVariant,
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 150.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (genres.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { BrowseHeader("Genres") }
                    items(genres) { g ->
                        BrowseCard(null, g.name, g.count, onClick = { vm.navigate(Screen.Genre(g.id)) })
                    }
                }
                if (countries.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { BrowseHeader("Countries") }
                    items(countries) { c ->
                        BrowseCard(flagEmoji(c.code), c.name, c.count, onClick = { vm.navigate(Screen.Country(c.code)) })
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseHeader(text: String) {
    Text(
        text,
        Modifier.padding(top = 6.dp),
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
    )
}
