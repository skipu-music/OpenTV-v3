package com.opentv.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.opentv.app.MainViewModel
import com.opentv.app.data.ChannelRef
import com.opentv.app.ui.theme.Glass
import com.opentv.app.ui.theme.LocalDarkTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** 🇧🇩-style flag from a country code (iptv-org uses "UK" for the United Kingdom). */
fun flagEmoji(code: String): String {
    val c = if (code.equals("UK", ignoreCase = true)) "GB" else code.uppercase()
    if (c.length != 2 || !c.all { it in 'A'..'Z' }) return "🌐"
    fun cp(ch: Char) = String(Character.toChars(0x1F1E6 + (ch - 'A')))
    return cp(c[0]) + cp(c[1])
}

/** Card background + hairline border that reads well on both the light and the dark theme. */
@Composable
fun Modifier.cardStyle(selected: Boolean = false, shape: Shape = RoundedCornerShape(12.dp)): Modifier {
    val cs = MaterialTheme.colorScheme
    return this
        .clip(shape)
        .background(if (selected) cs.primary.copy(alpha = 0.16f) else cs.surface)
        .border(1.dp, if (selected) cs.primary.copy(alpha = 0.5f) else cs.outline.copy(alpha = 0.35f), shape)
}

/** Sun / moon button that switches between the light and dark theme (choice is remembered). */
@Composable
fun ThemeToggle(vm: MainViewModel) {
    val dark = LocalDarkTheme.current
    IconButton(onClick = { vm.setDarkTheme(!dark) }) {
        Icon(
            if (dark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
            contentDescription = if (dark) "Switch to light theme" else "Switch to dark theme",
        )
    }
}

@Composable
fun ChannelLogo(
    ref: ChannelRef,
    showLogo: Boolean,
    modifier: Modifier = Modifier.size(44.dp),
    glass: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val tile = if (glass) Glass.Row else cs.surfaceVariant
    val initial: @Composable () -> Unit = {
        Box(Modifier.background(tile), contentAlignment = Alignment.Center) {
            Text(
                ref.name.take(1).uppercase(),
                color = if (glass) Glass.Text else cs.onSurfaceVariant,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )
        }
    }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(tile), contentAlignment = Alignment.Center) {
        if (showLogo && ref.logo.isNotBlank()) {
            // Served from the persistent disk cache (see OpenTvApplication) when offline.
            SubcomposeAsyncImage(
                model = ref.logo,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(44.dp).padding(4.dp),
                loading = { initial() },
                error = { initial() },
            )
        } else initial()
    }
}

@Composable
fun ChannelRow(
    ref: ChannelRef,
    isPlaying: Boolean,
    isFavorite: Boolean,
    showLogo: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    glass: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val base = modifier.fillMaxWidth()
    val shaped = if (glass) {
        base.clip(RoundedCornerShape(12.dp)).background(if (isPlaying) Glass.RowOn else Glass.Row)
    } else {
        base.cardStyle(selected = isPlaying)
    }
    Row(
        shaped
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogo(ref, showLogo, glass = glass)
        Text(
            ref.name,
            Modifier.weight(1f).padding(horizontal = 14.dp),
            color = when {
                glass -> if (isPlaying) Glass.Accent else Glass.Text
                isPlaying -> cs.primary
                else -> cs.onSurface
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onToggleFavorite) {
            Icon(
                if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                tint = when {
                    isFavorite -> if (glass) Glass.Accent else cs.primary
                    else -> if (glass) Glass.Muted else cs.onSurfaceVariant
                },
            )
        }
    }
}

/** Compact "now playing" bar shown on browse screens while a channel is tuned. */
@Composable
fun NowPlayingBar(title: String, onOpen: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .background(cs.surfaceVariant)
            .clickable(onClick = onOpen)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("● LIVE", color = cs.primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 12.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = cs.onSurface,
        )
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Stop", tint = cs.onSurface) }
    }
}

/**
 * Quietly downloads the logos of [refs] into the persistent disk cache while the list is on
 * screen, so they are still there next time even with no connection. Skipped in data saver.
 */
@Composable
fun PrefetchLogos(refs: List<ChannelRef>?, enabled: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(refs, enabled) {
        if (!enabled || refs == null) return@LaunchedEffect
        val urls = refs.asSequence()
            .map { it.logo }
            .filter { it.startsWith("http") }
            .distinct()
            .take(MAX_PREFETCH)
            .toList()
        if (urls.isEmpty()) return@LaunchedEffect
        delay(1200) // let the logos that are actually visible load first
        val loader = context.imageLoader
        for (batch in urls.chunked(6)) {
            coroutineScope {
                batch.map { url ->
                    async {
                        loader.execute(
                            ImageRequest.Builder(context)
                                .data(url)
                                .memoryCachePolicy(CachePolicy.DISABLED) // disk only
                                .build()
                        )
                    }
                }.awaitAll()
            }
        }
    }
}

private const val MAX_PREFETCH = 300
