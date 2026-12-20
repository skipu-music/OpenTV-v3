package com.opentv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.Tab
import com.opentv.app.data.ChannelRef

/** Light tile behind channel logos: most logos are drawn for a white background, so they read on both themes. */
val LogoTile = Color(0xFFF2F4F8)

private val RecordingRed = Color(0xFFFF4D4D)
private val FavoriteGold = Color(0xFFFFC107)

/**
 * A channel as a "poster": the logo on a light tile, the name underneath. Rows of these are the home screen.
 * A star marks a favorite, a blue frame and "LIVE" mark the channel that is playing now.
 */
@Composable
fun ChannelCard(
    ref: ChannelRef,
    showLogo: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = 136.dp,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    // a row of cards has a fixed width; in a grid (width = null) the card fills its cell
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).clip(shape).clickable(onClick = onClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(shape)
                .then(if (isPlaying) Modifier.border(2.dp, cs.primary, shape) else Modifier),
        ) {
            ChannelLogo(ref, showLogo, Modifier.fillMaxSize(), shape = shape, background = LogoTile, contentPadding = 16.dp)
            if (isFavorite) {
                Icon(
                    Icons.Filled.Star,
                    contentDescription = "Favorite",
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(16.dp),
                    tint = FavoriteGold,
                )
            }
            if (isPlaying) {
                Text(
                    "\u25CF LIVE",
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(cs.primary)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = cs.onPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            ref.name,
            Modifier.padding(start = 2.dp, end = 2.dp, top = 6.dp),
            color = cs.onBackground,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A country (flag + name + number of channels) or a genre ([leading] = null). */
@Composable
fun BrowseCard(leading: String?, title: String, count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .cardStyle()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) Text(leading, fontSize = 24.sp, modifier = Modifier.padding(end = 10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = cs.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("$count channels", color = cs.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
        }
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
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = cs.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onSeeAll != null) {
            Text(
                "See all",
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSeeAll)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                color = cs.primary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun tabIcon(tab: Tab): ImageVector = when (tab) {
    Tab.HOME -> Icons.Filled.Home
    Tab.BROWSE -> Icons.AutoMirrored.Filled.List
    Tab.FAVORITES -> Icons.Filled.Star
    Tab.RECORDINGS -> Icons.Filled.FiberManualRecord
}

/** The bottom bar: Home, Browse, Favorites, Recordings (its icon is red while something is being recorded). */
@Composable
fun AppTabBar(selected: Tab?, recording: Boolean, onSelect: (Tab) -> Unit) {
    val cs = MaterialTheme.colorScheme
    NavigationBar(containerColor = cs.surface, contentColor = cs.onSurface) {
        for (tab in Tab.values()) {
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = {
                    if (tab == Tab.RECORDINGS && recording) {
                        Icon(tabIcon(tab), contentDescription = tab.label, tint = RecordingRed)
                    } else {
                        Icon(tabIcon(tab), contentDescription = tab.label)
                    }
                },
                label = { Text(tab.label, fontSize = 11.sp, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = cs.primary,
                    selectedTextColor = cs.primary,
                    indicatorColor = cs.primary.copy(alpha = 0.18f),
                    unselectedIconColor = cs.onSurfaceVariant,
                    unselectedTextColor = cs.onSurfaceVariant,
                ),
            )
        }
    }
}
