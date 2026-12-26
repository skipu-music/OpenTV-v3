package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.opentv.app.data.Genre

/**
 * The window over the app that lists the categories; tap one to choose it ("All categories" clears the choice).
 * [selected] is the id of the chosen genre, or null.
 */
@Composable
fun GenrePickerDialog(genres: List<Genre>, selected: String?, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val sorted = genres.sortedBy { it.name.lowercase() }
    Dialog(onDismissRequest = onDismiss) {
        Scaled {
            Surface(shape = RoundedCornerShape(28.dp), color = cs.surfaceContainer) {
                Column(Modifier.padding(top = 16.dp, bottom = 12.dp)) {
                    Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Categories",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge,
                            color = cs.onSurface,
                        )
                        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Close") }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 140.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            GenreCell(null, "All categories", null, selected == null) { onSelect(null) }
                        }
                        items(sorted) { g ->
                            GenreCell(g.id, g.name, g.count, selected == g.id) { onSelect(g.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GenreCell(id: String?, name: String, count: Int?, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val style = id?.let { genreStyle(it) }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) cs.primaryContainer else cs.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            style?.icon ?: Icons.Filled.Apps,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = style?.color ?: cs.primary,
        )
        Text(
            name,
            Modifier.weight(1f).ticker(),
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) cs.onPrimaryContainer else cs.onSurface,
            maxLines = 1,
        )
        if (count != null) Text(count.toString(), color = cs.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}
