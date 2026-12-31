package com.opentv.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opentv.app.MainViewModel

/** One heading and the paragraph under it. */
private class Section(val title: String, val body: String)

/**
 * What OpenTV collects, sends and keeps. The same text is kept in site/privacy.html for the web page the
 * Play Store asks for: change both together.
 */
private val PrivacySections = listOf(
    Section(
        "In short",
        "OpenTV has no accounts, no adverts and no tracking libraries. It does not ask for your name, e-mail, " +
            "contacts, location or files.",
    ),
    Section(
        "Install statistics",
        "If the developer has switched statistics on, the app sends at most once a day: a random number made on " +
            "your phone, the phone model, the Android version, the app version and the date the app was first " +
            "installed. It is used only to count how many phones use OpenTV. It is stored in the developer's " +
            "Google Sheet (Google Apps Script).",
    ),
    Section(
        "Recording on the server",
        "Only when you choose \"On the server\": the address of the channel you record, your recording settings " +
            "and the access code are sent to the developer's recording server (hosted on Cloudflare). The recording " +
            "stays there until your phone has saved it or you delete it, and finished recordings are deleted after " +
            "72 hours at most. For a scheduled recording, the channel's address, the times, your time zone and a " +
            "random number that names your installation are kept on that server until you delete the schedule.",
    ),
    Section(
        "Your own Cloudflare server",
        "Only if you connect your Cloudflare account: the app uses the token you give it to install the recording " +
            "server in your account and to update it. While the connecting page is open, the app looks at the clipboard " +
            "for a copied Cloudflare token and ignores anything else. The token is kept encrypted on your phone and is sent only to " +
            "Cloudflare. Your server recordings then go to your own account, not to the developer.",
    ),
    Section(
        "Microphone",
        "Used only if you turn on clap control. The app measures how loud it is while a channel plays. Nothing " +
            "is recorded, stored or sent.",
    ),
    Section(
        "Channels, logos and updates",
        "Video streams and channel logos come from other companies' servers, and the app downloads its channel " +
            "status (and, outside the Play Store, its updates) from GitHub. Like any website, those servers see " +
            "your IP address.",
    ),
    Section(
        "What stays on your phone",
        "Favourites, recently watched channels, settings and recordings. Android may include settings and " +
            "favourites in your Google backup. Uninstalling the app removes them; recordings in Movies/OpenTV stay " +
            "until you delete them.",
    ),
    Section(
        "Children",
        "OpenTV is not directed at children under 13.",
    ),
    Section(
        "Contact",
        "Questions or a request to delete your statistics record: use the developer contact on the page where " +
            "you got the app.",
    ),
)

@Composable
fun PrivacyScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Privacy policy", onBack = { vm.back() })
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(PrivacySections) { section ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(section.title, style = MaterialTheme.typography.titleMedium, color = cs.onBackground)
                    Text(section.body, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}

/** A part the app is built from. [asset] is the file with the licence's full text. */
private class Part(val name: String, val licence: String, val asset: String)

private val Parts = listOf(
    Part("Android Jetpack, Compose and Material components", "Apache License 2.0", "apache-2.0.txt"),
    Part("AndroidX Media3 (ExoPlayer)", "Apache License 2.0", "apache-2.0.txt"),
    Part("Kotlin and kotlinx.coroutines", "Apache License 2.0", "apache-2.0.txt"),
    Part("Coil image loading, OkHttp and Okio", "Apache License 2.0", "apache-2.0.txt"),
    Part("Material icons", "Apache License 2.0", "apache-2.0.txt"),
    Part("Manrope typeface", "SIL Open Font License 1.1", "manrope-OFL.txt"),
)

@Composable
fun LicensesScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    var open by remember { mutableStateOf<Part?>(null) }
    val shown = open
    // The licence text is read from the app's own files only when it is asked for.
    val lines = remember(shown) {
        if (shown == null) {
            emptyList()
        } else {
            runCatching { context.assets.open("licenses/${shown.asset}").bufferedReader().use { it.readLines() } }
                .getOrDefault(listOf("The licence text could not be read."))
        }
    }
    BackHandler(enabled = shown != null) { open = null }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(
            title = shown?.licence ?: "Licences",
            subtitle = shown?.name,
            onBack = { if (shown != null) open = null else vm.back() },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
        ) {
            if (shown == null) {
                items(Parts) { part ->
                    Column(Modifier.fillMaxWidth().clickable { open = part }.padding(vertical = 12.dp)) {
                        Text(part.name, style = MaterialTheme.typography.titleSmall, color = cs.onBackground)
                        Text(part.licence, style = MaterialTheme.typography.bodySmall, color = cs.primary)
                    }
                }
            } else {
                items(lines) { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}
