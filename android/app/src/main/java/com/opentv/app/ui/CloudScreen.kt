package com.opentv.app.ui

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainActivity
import com.opentv.app.MainViewModel
import com.opentv.app.R
import com.opentv.app.Screen
import com.opentv.app.cloud.CloudStep
import com.opentv.app.cloud.TokenText
import kotlinx.coroutines.delay

/**
 * Connecting the viewer's own Cloudflare account. The viewer makes a token on Cloudflare's page (the permissions are
 * chosen already), copies it and comes back; the app picks it up and installs the recorder server by itself. There is
 * nothing to paste.
 */
@Composable
fun CloudScreen(vm: MainViewModel) {
    val recorder = vm.recorder
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val server = recorder.ownServer
    val step = recorder.cloudStep
    var auto by rememberSaveable { mutableStateOf(true) } // take a copied token unasked (not right after Disconnect)
    var away by rememberSaveable { mutableStateOf(false) } // "Open Cloudflare" was tapped
    var left by remember { mutableStateOf(false) } // ... and the browser came up
    var copied by rememberSaveable { mutableStateOf(false) } // a copied token is in use: clear it once connected
    var renew by rememberSaveable { mutableStateOf(false) }
    var lastToken by remember { mutableStateOf<String?>(null) } // only in memory: it is a secret
    var hint by remember { mutableStateOf<String?>(null) }
    var askDisconnect by remember { mutableStateOf(false) }

    fun connect(token: String) {
        hint = null
        away = false
        renew = false
        copied = true
        lastToken = token
        recorder.connectCloud(token)
    }

    // The clipboard can be read only while the window has the focus: on opening this page and on coming back to it.
    val focused = LocalWindowInfo.current.isWindowFocused
    val wanted = (server == null || renew) && step == null
    LaunchedEffect(focused, wanted, auto) {
        if (!focused) {
            if (away) left = true
        } else if (wanted && auto) {
            delay(300)
            val text = copiedText(context)
            val token = TokenText.fromClipboard(text)
            when {
                // the same one again only with "Try again": it would fail the same way over and over
                token != null -> if (token != lastToken) connect(token)
                TokenText.isGlobalKey(text) ->
                    hint = "That is the Global API Key, which opens your whole account. Please create a token instead"
                left -> hint = "No token copied yet. On Cloudflare's page tap Copy next to the token, then come back"
            }
            left = false
        }
    }
    LaunchedEffect(copied, step, server) {
        if (copied && step == null && server != null && recorder.cloudProblem == null) {
            forgetCopied(context)
            copied = false
            lastToken = null
        }
    }
    LaunchedEffect(server?.url) { recorder.checkServer() }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Your Cloudflare server", onBack = { vm.back() })
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (server != null) {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = cs.primary)
                        Text("Connected", color = cs.onSurface, style = MaterialTheme.typography.titleMedium)
                    }
                    if (server.accountName.isNotEmpty()) Text(server.accountName, color = cs.onSurface, fontSize = 13.sp)
                    Text(server.url, color = cs.onSurfaceVariant, fontSize = 12.sp)
                    if (!server.ready && recorder.cloudChecking) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(
                                "Starting up. A new address can take a few minutes. You do not have to wait here.",
                                color = cs.onSurface,
                                fontSize = 13.sp,
                            )
                        }
                    } else if (!server.ready) {
                        Text("Your server has not answered yet.", color = cs.onSurface, fontSize = 13.sp)
                        TextButton(onClick = { recorder.checkServer() }) { Text("Check again") }
                    }
                    Text("Server recordings and schedules now use your own server.", color = cs.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.navigate(Screen.Schedules) }) { Text("Schedules") }
                        TextButton(onClick = { vm.navigate(Screen.ServerStorage) }) { Text("Storage") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = step == null, onClick = { recorder.repairCloud() }) { Text("Repair") }
                        TextButton(enabled = step == null, onClick = { renew = !renew }) { Text("New token") }
                        TextButton(enabled = step == null, onClick = { askDisconnect = true }) { Text("Disconnect") }
                    }
                }
            } else {
                Card {
                    Text("Your own recording server, free", color = cs.onSurface, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "It is set up in your Cloudflare account: your own 4.7 GB and recording time, shared with " +
                            "nobody. No bank card needed. You do this once.",
                        color = cs.onSurface,
                    )
                }
            }

            if (step != null) {
                Card {
                    CloudStep.values().forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                when {
                                    item == step -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                    item < step -> Icon(Icons.Filled.CheckCircle, contentDescription = "Done", tint = cs.primary)
                                    else -> Icon(Icons.Filled.RadioButtonUnchecked, contentDescription = null, tint = cs.outline)
                                }
                            }
                            Text(item.label, color = if (item <= step) cs.onSurface else cs.onSurfaceVariant)
                        }
                    }
                    Text("This takes a few seconds.", color = cs.onSurfaceVariant, fontSize = 12.sp)
                }
            }

            (recorder.cloudProblem ?: hint)?.takeIf { step == null }?.let {
                Card {
                    Text(it, color = cs.error)
                    val again = lastToken
                    if (recorder.cloudProblem != null && again != null) {
                        TextButton(onClick = { connect(again) }) { Text("Try again") }
                    }
                }
            }

            if (wanted) {
                Card {
                    Text("Create a token", color = cs.onSurface, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Sign in on Cloudflare's page, or sign up first (Google works). Create the token there, tap " +
                            "Copy, then tap \"Back to OpenTV\" at the bottom. The app connects by itself.",
                        color = cs.onSurface,
                    )
                    Button(
                        onClick = {
                            hint = null
                            auto = true
                            if (openPage(context, TokenText.CREATE_URL)) {
                                away = true
                            } else {
                                hint = "No web browser was found on this device. Install one (Chrome, for example) and try again"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Cloudflare") }
                    Text(
                        "New account? If you do not land on the token page after signing up, close the page and tap " +
                            "the button again.",
                        color = cs.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    Text(
                        "If nothing is chosen on that page, add these two: Workers Scripts (Edit) and Account " +
                            "Settings (Read).",
                        color = cs.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }
            }

            Text(
                "The token stays only on this phone, encrypted. It lets the app manage Workers in your Cloudflare " +
                    "account, so never send it to anyone.",
                Modifier.padding(vertical = 4.dp),
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
    }

    if (askDisconnect) {
        AlertDialog(
            onDismissRequest = { askDisconnect = false },
            title = { Scaled { Text("Disconnect?") } },
            text = {
                Scaled {
                    Text(
                        "Your server and its recordings stay in your Cloudflare account, and its schedules keep " +
                            "running there. Turn them off first if you do not want that. This phone forgets the token.",
                    )
                }
            },
            confirmButton = {
                Scaled {
                    TextButton(onClick = {
                        askDisconnect = false
                        auto = false // or a token still copied would connect it again at once
                        lastToken = null
                        hint = recorder.disconnectCloud()
                    }) { Text("Disconnect") }
                }
            },
            dismissButton = { Scaled { TextButton(onClick = { askDisconnect = false }) { Text("Cancel") } } },
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().cardStyle().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

/**
 * Cloudflare's page in a browser tab on top of the app (a Custom Tab: the viewer's own browser, with its sign-ins),
 * with a button at the bottom that closes it. An app behind the browser cannot see that something was copied, so the
 * tab cannot close by itself. A browser without such tabs just opens the page.
 */
private fun openPage(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder()
        .setShowTitle(true)
        .setUrlBarHidingEnabled(false) // or the bars, button included, slide away on scrolling
        .setSecondaryToolbarViews(
            RemoteViews(context.packageName, R.layout.browser_back_bar), intArrayOf(R.id.back_to_app), backToApp(context),
        )
        .build()
        .launchUrl(context, Uri.parse(url))
    true
} catch (e: ActivityNotFoundException) {
    false
}

/** What the button does. MainActivity is singleTask: starting it again closes the tab that lies on top of it. */
private fun backToApp(context: Context): PendingIntent {
    // the action keeps this apart from the notifications' intents for the same activity
    val intent = Intent(context, MainActivity::class.java)
        .setAction("com.opentv.app.BACK_FROM_BROWSER")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // Android 15: the browser may open the app with it only if the app says so
    @Suppress("DEPRECATION")
    val options = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
    } else {
        null
    }
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    return PendingIntent.getActivity(context, 0, intent, flags, options)
}

private fun clipboard(context: Context) = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

private fun copiedText(context: Context): String? =
    clipboard(context)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

/** The token should not stay on the clipboard for other apps to read. */
private fun forgetCopied(context: Context) {
    val manager = clipboard(context) ?: return
    if (Build.VERSION.SDK_INT >= 28) manager.clearPrimaryClip() else manager.setPrimaryClip(ClipData.newPlainText("", ""))
}
