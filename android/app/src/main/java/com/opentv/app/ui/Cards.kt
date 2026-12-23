package com.opentv.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.Tab
import com.opentv.app.data.ChannelRef
import com.opentv.app.data.Genre
import com.opentv.app.ui.theme.FavoriteGold
import com.opentv.app.ui.theme.LiveRed

/**
 * A channel as a "poster": the logo on a light tile, the name underneath. Rows of these are the home screen.
 * A star marks a favorite; an orange frame and "LIVE" mark the channel that is playing now.
 */
@Composable
fun ChannelCard(
    ref: ChannelRef,
    showLogo: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = 148.dp,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, label = "press")
    // a row of cards has a fixed width; in a grid (width = null) the card fills its cell
    Column(
        modifier
            .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 11f)
                .clip(shape)
                .border(
                    if (isPlaying) 2.5.dp else 1.dp,
                    if (isPlaying) cs.primary else cs.outlineVariant,
                    shape,
                ),
        ) {
            ChannelLogo(ref, showLogo, Modifier.fillMaxSize(), shape = shape, contentPadding = 14.dp)
            if (isFavorite) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Star, contentDescription = "Favorite", modifier = Modifier.size(14.dp), tint = FavoriteGold)
                }
            }
            if (isPlaying) LiveBadge(Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        Text(
            ref.name,
            Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 2.dp),
            color = if (isPlaying) cs.primary else cs.onBackground,
            style = MaterialTheme.typography.labelMedium,
            fontSize = 13.sp,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A country (flag + name + number of channels). */
@Composable
fun BrowseCard(leading: String?, title: String, count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .cardStyle()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Box(
                Modifier.padding(end = 12.dp).size(44.dp).background(cs.surfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(leading, fontSize = 22.sp)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = cs.onSurface,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("$count channels", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp), tint = cs.onSurfaceVariant)
    }
}

/** A genre as a coloured tile with its icon. */
@Composable
fun GenreTile(title: String, id: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val style = genreStyle(id)
    GradientTile(title, style.icon, style.color, onClick, modifier)
}

/** The tile that opens the list of every genre. */
@Composable
fun AllGenresTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    GradientTile("All genres", Icons.Filled.Apps, Color(0xFF3A2315), onClick, modifier)
}

@Composable
private fun GradientTile(title: String, icon: ImageVector, color: Color, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier
            .width(120.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(color, lerp(color, Color.Black, 0.45f))))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(26.dp), tint = Color.White)
        Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A row's title with an optional "See all". */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, onSeeAll: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            color = cs.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onSeeAll != null) {
            Row(
                Modifier.clip(CircleShape).clickable(onClick = onSeeAll).padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("See all", color = cs.primary, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Filled.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp), tint = cs.primary)
            }
        }
    }
}

private fun tabIcon(tab: Tab, selected: Boolean): ImageVector = when (tab) {
    Tab.HOME -> if (selected) Icons.Filled.Home else Icons.Outlined.Home
    Tab.BROWSE -> if (selected) Icons.Filled.Apps else Icons.Outlined.Apps
    Tab.FAVORITES -> if (selected) Icons.Filled.Star else Icons.Outlined.StarBorder
    Tab.RECORDINGS -> if (selected) Icons.Filled.VideoLibrary else Icons.Outlined.VideoLibrary
}

/** The bottom bar: Home, Browse, Favorites, Recordings (its icon is red while something is being recorded). */
@Composable
fun AppTabBar(selected: Tab?, recording: Boolean, onSelect: (Tab) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column {
        HorizontalDivider(color = cs.outlineVariant)
        NavigationBar(containerColor = cs.surface, contentColor = cs.onSurface, tonalElevation = 0.dp) {
            for (tab in Tab.values()) {
                val isSelected = tab == selected
                NavigationBarItem(
                    selected = isSelected,
                    onClick = { onSelect(tab) },
                    icon = {
                        if (tab == Tab.RECORDINGS && recording) {
                            Icon(Icons.Filled.FiberManualRecord, contentDescription = tab.label, tint = LiveRed)
                        } else {
                            Icon(tabIcon(tab, isSelected), contentDescription = tab.label)
                        }
                    },
                    label = { Text(tab.label, style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = cs.onPrimaryContainer,
                        selectedTextColor = cs.primary,
                        indicatorColor = cs.primaryContainer,
                        unselectedIconColor = cs.onSurfaceVariant,
                        unselectedTextColor = cs.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
