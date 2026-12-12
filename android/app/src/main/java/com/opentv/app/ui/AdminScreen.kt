package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.stats.AdminResult
import com.opentv.app.stats.DeviceRow
import com.opentv.app.stats.StatsAdmin
import com.opentv.app.stats.StatsPolicy
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * The owner's view of the install statistics: how many phones, and (under "Details") each phone's model and
 * install time. Reached by tapping the "OpenTV" title on the home screen seven times; the admin key from the
 * Apps Script is needed to read anything, so other users who find this screen see nothing.
 */
@Composable
fun AdminScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val enabled = vm.statsEnabled
    var key by remember { mutableStateOf(vm.savedAdminKey().orEmpty()) }
    // On by default: the key is typed once and then remembered on this phone (see below).
    var stay by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<AdminResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    val zone = remember { ZoneId.systemDefault() }

    fun load() {
        val k = key.trim()
        if (k.isEmpty() || loading || !enabled) return
        loading = true
        scope.launch {
            val r = StatsAdmin.load(k)
            result = r
            loading = false
            // Remember the key on this phone (in a file that is not backed up), so it is typed only once - also
            // across app updates. Forget it only if the server says it is wrong, or if "Stay signed in" is off:
            // a failed connection says nothing about the key.
            vm.saveAdminKey(if (r is AdminResult.WrongKey || !stay) null else k)
        }
    }
    LaunchedEffect(Unit) { if (key.isNotBlank()) load() }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(
                "Install statistics",
                Modifier.weight(1f),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = cs.onBackground,
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!enabled) {
                item {
                    Text(
                        "Statistics are not set up in this build. Put your Apps Script address in stats-url.txt " +
                            "(see README, \"Install statistics\") and publish a new version.",
                        color = cs.onSurfaceVariant,
                    )
                }
                return@LazyColumn
            }
            item {
                Column(Modifier.fillMaxWidth().cardStyle().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Admin key") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { load() }),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = stay, onCheckedChange = { stay = it })
                        Text("Stay signed in on this phone", Modifier.weight(1f), color = cs.onSurface)
                    }
                    Button(onClick = { load() }, enabled = key.isNotBlank() && !loading, modifier = Modifier.fillMaxWidth()) {
                        Text(if (loading) "Loading…" else if (result == null) "Show statistics" else "Refresh")
                    }
                }
            }
            when (val r = result) {
                is AdminResult.Ok -> {
                    item {
                        Column(Modifier.fillMaxWidth().cardStyle().padding(16.dp)) {
                            Text(r.data.count.toString(), fontSize = 44.sp, fontWeight = FontWeight.Bold, color = cs.primary)
                            Text(
                                if (r.data.count == 1) "phone has installed OpenTV" else "phones have installed OpenTV",
                                color = cs.onSurface,
                            )
                            Text(
                                "${r.data.active7d} opened it in the last 7 days",
                                Modifier.padding(top = 2.dp),
                                color = cs.onSurfaceVariant,
                                fontSize = 13.sp,
                            )
                            Text(
                                "A phone is counted once it has opened the app. Phones that later uninstall it are not removed.",
                                Modifier.padding(top = 6.dp),
                                color = cs.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = { showDetails = !showDetails }) {
                                Text(if (showDetails) "Hide details" else "Details")
                            }
                        }
                    }
                    items(if (showDetails) r.data.devices else emptyList()) { d -> DeviceCard(d, zone) }
                }
                AdminResult.WrongKey -> item { Text("Wrong key.", color = cs.error) }
                is AdminResult.Failed -> item { Text(r.message, color = cs.error) }
                null -> Unit
            }
        }
    }
}

@Composable
private fun DeviceCard(d: DeviceRow, zone: ZoneId) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().cardStyle().padding(12.dp)) {
        Text(d.model.ifBlank { "Unknown phone" }, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
        Text(
            "Android ${d.android.ifBlank { "?" }} · app ${d.appVersion.ifBlank { "?" }}",
            color = cs.onSurfaceVariant,
            fontSize = 13.sp,
        )
        Text("Installed: ${StatsPolicy.formatTime(d.installedAt, zone)}", color = cs.onSurface, fontSize = 13.sp)
        Text("Last opened: ${StatsPolicy.formatTime(d.lastSeen, zone)}", color = cs.onSurfaceVariant, fontSize = 13.sp)
    }
}
