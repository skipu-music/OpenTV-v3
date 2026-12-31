package com.opentv.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.cloud.CloudStep
import com.opentv.app.cloud.TokenText
import kotlinx.coroutines.delay

/**
 * Connecting the viewer's own Cloudflare account. The viewer makes a token on Cloudflare's page (the permissions are
 * chosen already), copies it and comes back; the app picks it up and installs the recorder server by itself.
 */
@Composable
fun CloudScreen(vm: MainViewModel) {
    val recorder = vm.recorder
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val server = recorder.ownServer
    val step = recorder.cloudStep
    var waiting by rememberSaveable { mutableStateOf(false) } // the viewer went to make a token
    var copied by rememberSaveable { mutableStateOf(false) } // a copied token is in use: clear it once connected
    var renew by rememberSaveable { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") } // not saved anywhere: it is a secret
    var hint by remember { mutableStateOf<String?>(null) }
    var askDisconnect by remember { mutableStateOf(false) }

    fun connect(token: String) {
        hint = null
        waiting = false
        renew = false
        typed = ""
        recorder.connectCloud(token)
    }

    fun useCopied(sayWhy: Boolean) {
        val text = copiedText(context)
        val token = TokenText.fromClipboard(text)
        if (token != null) {
            copied = true
            connect(token)
        } else if (TokenText.isGlobalKey(text)) {
            hint = "That is the Global API Key, which opens your whole account. Please create a token instead"
        } else if (sayWhy) {
            hint = "No Cloudflare token is copied yet"
        }
    }

    // Back from the browser: the clipboard can be read only once the window has the focus again.
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused, waiting) {
        if (focused && waiting && recorder.cloudStep == null) {
            delay(300)
            useCopied(sayWhy = false)
        }
    }
    LaunchedEffect(copied, step, server) {
        if (copied && step == null && server != null && recorder.cloudProblem == null) {
            forgetCopied(context)
            copied = false
        }
    }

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
                    Text("Server recordings and schedules now use your own server.", color = cs.onSurface)
                    if (recorder.cloudStarting) {
                        Text(
                            "It is installed but does not answer yet. A new address can take a few minutes.",
                            color = cs.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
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
                    Text("This can take a minute or two.", color = cs.onSurfaceVariant, fontSize = 12.sp)
                }
            }

            (recorder.cloudProblem ?: hint)?.takeIf { step == null }?.let {
                Card { Text(it, color = cs.error) }
            }

            if ((server == null || renew) && step == null) {
                Card {
                    Text("1. Create a token", color = cs.onSurface, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Sign in on Cloudflare's page, or sign up first (Google works). Create the token there and " +
                            "tap Copy. Change nothing else.",
                        color = cs.onSurface,
                    )
                    Button(
                        onClick = {
                            hint = null
                            if (openPage(context, TokenText.CREATE_URL)) {
                                waiting = true
                            } else {
                                hint = "This device has no web browser. Make the token on a phone or computer and type it below"
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Cloudflare") }
                    Text(
                        "New account? If you do not land on the token page after signing up, come back and tap the " +
                            "button again.",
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
                Card {
                    Text("2. Come back here", color = cs.onSurface, style = MaterialTheme.typography.titleSmall)
                    Text("The app picks up the copied token by itself.", color = cs.onSurface)
                    TextButton(onClick = { useCopied(sayWhy = true) }) { Text("Use the copied token") }
                    OutlinedTextField(
                        value = typed,
                        onValueChange = {
                            typed = it
                            hint = null
                        },
                        label = { Text("Or paste the token here") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = typed.isNotBlank(),
                        onClick = {
                            val token = TokenText.fromInput(typed)
                            if (token != null) connect(token) else hint = "That does not look like a Cloudflare token"
                        },
                    ) { Text("Connect") }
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

private fun openPage(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (e: ActivityNotFoundException) {
    false
}

private fun clipboard(context: Context) = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

private fun copiedText(context: Context): String? =
    clipboard(context)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

/** The token should not stay on the clipboard for other apps to read. */
private fun forgetCopied(context: Context) {
    val manager = clipboard(context) ?: return
    if (Build.VERSION.SDK_INT >= 28) manager.clearPrimaryClip() else manager.setPrimaryClip(ClipData.newPlainText("", ""))
}
