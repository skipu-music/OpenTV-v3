package com.opentv.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.opentv.app.MainViewModel
import com.opentv.app.R
import com.opentv.app.Screen
import com.opentv.app.data.ChannelRef
import com.opentv.app.data.LogoCache
import com.opentv.app.ui.theme.FavoriteGold
import com.opentv.app.ui.theme.Glass
import com.opentv.app.ui.theme.LiveRed
import com.opentv.app.ui.theme.LocalDarkTheme
import com.opentv.app.ui.theme.LogoTile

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
fun Modifier.cardStyle(selected: Boolean = false, shape: Shape = RoundedCornerShape(16.dp)): Modifier {
    val cs = MaterialTheme.colorScheme
    return this
        .clip(shape)
        .background(if (selected) cs.primaryContainer else cs.surface)
        .border(1.dp, if (selected) cs.primary.copy(alpha = 0.55f) else cs.outlineVariant, shape)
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

/** The two buttons at the top right of every main screen: theme and settings. */
@Composable
fun HeaderActions(vm: MainViewModel) {
    ThemeToggle(vm)
    IconButton(onClick = { vm.navigate(Screen.Settings) }) {
        Icon(Icons.Filled.Settings, contentDescription = "Settings")
    }
}

/** A screen's title block: optional back arrow, title, one line under it, and actions on the right. */
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = if (onBack != null) 4.dp else 20.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        }
        Column(Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 0.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.headlineMedium,
                color = cs.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

/** A pill-shaped search box with a magnifier and, once something is typed, a clear button. */
@Composable
fun SearchField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val clear: (@Composable () -> Unit)? = if (value.isEmpty()) null else {
        {
            IconButton(onClick = { onValueChange("") }) {
                Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = cs.onSurfaceVariant)
            }
        }
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = cs.onSurfaceVariant) },
        trailingIcon = clear,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = cs.surfaceContainerHigh,
            unfocusedContainerColor = cs.surfaceContainerHigh,
            focusedBorderColor = cs.primary,
            unfocusedBorderColor = Color.Transparent,
        ),
    )
}

/** A choice pill: filled when chosen. */
@Composable
fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: ImageVector? = null,
) {
    val cs = MaterialTheme.colorScheme
    val content = if (selected) cs.onPrimary else cs.onSurface
    Row(
        modifier
            .heightIn(min = 38.dp)
            .clip(CircleShape)
            .background(if (selected) cs.primary else cs.surfaceContainerHigh)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (trailing != null) Icon(trailing, contentDescription = null, modifier = Modifier.size(16.dp), tint = content)
    }
}

/** What a screen shows when there is nothing to list: a picture, a title, a sentence and maybe a button. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(72.dp).background(cs.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(34.dp), tint = cs.onPrimaryContainer)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, color = cs.onBackground, textAlign = TextAlign.Center)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) action()
    }
}

/** Three little bars that move like an equalizer: "this is what is playing". */
@Composable
fun PlayingBars(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "playing")
    val first by transition.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "bar1")
    val second by transition.animateFloat(1f, 0.25f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "bar2")
    val third by transition.animateFloat(0.55f, 0.95f, infiniteRepeatable(tween(360), RepeatMode.Reverse), label = "bar3")
    Canvas(modifier.size(11.dp)) {
        val bar = size.width / 5f
        // the values are read here, in the draw step, so the animation never recomposes anything
        for (i in 0 until 3) {
            val level = when (i) {
                0 -> first
                1 -> second
                else -> third
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(i * 2 * bar, size.height * (1f - level)),
                size = Size(bar, size.height * level),
                cornerRadius = CornerRadius(bar / 2),
            )
        }
    }
}

/** "LIVE" with the moving bars, on a red pill. */
@Composable
fun LiveBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.clip(CircleShape).background(LiveRed).padding(horizontal = 7.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayingBars(Color.White, Modifier.size(9.dp))
        Text("LIVE", color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

/** The OpenTV picture, exactly as it is: stands in for any logo that cannot be shown. */
@Composable
fun DefaultLogo(modifier: Modifier = Modifier) {
    val painter = painterResource(R.drawable.default_logo)
    Box(modifier) {
        if (!LocalDarkTheme.current) {
            // The picture is cream: on a light screen a faint shadow under it keeps its outline readable.
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = ColorFilter.tint(Color(0x596B4E2E)),
                modifier = Modifier.fillMaxSize().offset(y = 1.5.dp),
            )
        }
        Image(painter, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
    }
}

/**
 * A channel's logo, or the OpenTV picture when the real logo does not show: the channel has none, it is not loaded
 * (data saver), the phone is offline and it was never cached, or it failed to load. While a logo is still being
 * fetched the tile stays empty, so the icon does not flash on every card.
 *
 * Real logos sit on a light tile (most are drawn for a light background) and the OpenTV picture on the theme's
 * own tile; [background] replaces both. Logos shown here are read from the offline cache but never written to it
 * (see [LogoCache]): only played channels are kept offline.
 */
@Composable
fun ChannelLogo(
    ref: ChannelRef,
    showLogo: Boolean,
    modifier: Modifier = Modifier.size(48.dp),
    shape: Shape = RoundedCornerShape(12.dp),
    background: Color? = null,
    contentPadding: Dp = 5.dp,
) {
    var failed by remember(ref.logo) { mutableStateOf(false) }
    val useDefault = !showLogo || ref.logo.isBlank() || failed
    val tile = background ?: if (useDefault) MaterialTheme.colorScheme.surfaceContainerHigh else LogoTile
    Box(modifier.clip(shape).background(tile), contentAlignment = Alignment.Center) {
        if (useDefault) {
            DefaultLogo(Modifier.fillMaxSize().padding(contentPadding / 2))
        } else {
            val context = LocalContext.current
            val request = remember(ref.logo) { LogoCache.listRequest(context, ref.logo) }
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().padding(contentPadding),
                contentScale = ContentScale.Fit,
                onError = { failed = true },
            )
        }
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
        base.clip(RoundedCornerShape(16.dp)).background(if (isPlaying) Glass.RowOn else Glass.Row)
    } else {
        base.cardStyle(selected = isPlaying)
    }
    Row(
        shaped
            .clickable(onClick = onClick)
            .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelLogo(ref, showLogo)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                ref.name,
                Modifier.ticker(),
                color = when {
                    glass -> if (isPlaying) Glass.Accent else Glass.Text
                    isPlaying -> cs.onPrimaryContainer
                    else -> cs.onSurface
                },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
            )
            if (isPlaying) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    val tint = if (glass) Glass.Accent else cs.primary
                    PlayingBars(tint)
                    Text("Now playing", color = tint, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        IconButton(onClick = onToggleFavorite) {
            Icon(
                if (isFavorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                tint = when {
                    isFavorite -> FavoriteGold
                    else -> if (glass) Glass.Muted else cs.onSurfaceVariant
                },
            )
        }
    }
}

/** A thin strip over the pages while the phone has no internet. */
@Composable
fun OfflineBanner(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().background(cs.errorContainer).padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.WifiOff, contentDescription = null, modifier = Modifier.size(16.dp), tint = cs.onErrorContainer)
        Text("No internet connection", style = MaterialTheme.typography.labelLarge, color = cs.onErrorContainer)
    }
}

/** Compact "now playing" bar shown on browse screens while a channel is tuned. */
@Composable
fun NowPlayingBar(
    title: String,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    recording: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .background(cs.surfaceContainerHigh)
            .clickable(onClick = onOpen)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recording) Box(Modifier.size(9.dp).background(LiveRed, CircleShape)) else PlayingBars(cs.primary)
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 12.dp).ticker(),
            maxLines = 1,
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurface,
        )
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Stop", tint = cs.onSurface) }
    }
}
