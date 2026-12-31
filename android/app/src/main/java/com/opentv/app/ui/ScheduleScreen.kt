package com.opentv.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.Screen
import com.opentv.app.data.CatalogFilter
import com.opentv.app.data.ChannelRef
import com.opentv.app.record.ScheduleRules
import com.opentv.app.record.ServerSchedule
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The daily recordings the server makes by itself: the list of them, and the form for a new one. */
@Composable
fun ScheduleScreen(vm: MainViewModel) {
    var adding by remember { mutableStateOf(false) }
    BackHandler(enabled = adding) { adding = false }
    if (adding) NewSchedule(vm, onClose = { adding = false }) else ScheduleList(vm, onAdd = { adding = true })
}

@Composable
private fun ScheduleList(vm: MainViewModel, onAdd: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val recorder = vm.recorder
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<ServerSchedule?>(null) }

    fun change(work: suspend () -> String?) {
        scope.launch {
            busy = true
            problem = work()
            busy = false
        }
    }

    // looked at again now and then, so that "Recording now" appears and goes by itself
    LaunchedEffect(recorder.hasServerCode) {
        while (recorder.hasServerCode) {
            problem = recorder.loadSchedules()
            delay(30_000L)
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Scheduled recording", onBack = { vm.back() })
        val list = recorder.schedules
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!recorder.hasServerCode) {
                item { CodeCard(vm) }
            }
            problem?.let { text ->
                item { Text(text, Modifier.fillMaxWidth().cardStyle().padding(12.dp), color = cs.error, fontSize = 13.sp) }
            }
            if (recorder.hasServerCode && list == null && problem == null) {
                item { SkeletonCards(count = 3, height = 96.dp) }
            }
            if (list != null && list.isEmpty()) {
                item { Text("No schedules yet.", Modifier.padding(vertical = 8.dp), color = cs.onSurfaceVariant) }
            }
            items(list.orEmpty(), key = { it.id }) { schedule ->
                ScheduleCard(
                    schedule = schedule,
                    mine = schedule.owner == recorder.deviceKey,
                    enabled = !busy,
                    onSwitch = { on -> change { recorder.setScheduleOn(schedule.id, on) } },
                    onDelete = { toDelete = schedule },
                    onTake = { change { recorder.takeSchedule(schedule) } },
                )
            }
            item {
                Button(onClick = onAdd, enabled = recorder.hasServerCode && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Add schedule")
                }
            }
            item {
                Text(
                    "The server records even if your phone is off; open the app with internet to save it. It goes on " +
                        "1 minute past the end time, because internet TV runs a little behind. Kept 3 days " +
                        "(4.7 GB in all), 2 recordings at a time.",
                    Modifier.padding(vertical = 4.dp),
                    color = cs.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
    }

    toDelete?.let { schedule ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Scaled { Text("Delete this schedule?") } },
            text = {
                Scaled {
                    Text(
                        "${schedule.name}, ${ScheduleRules.window(schedule.startMinute, schedule.endMinute)}. " +
                            "Recordings already made stay." +
                            (if (schedule.recording) " The one running now carries on until you stop it." else ""),
                    )
                }
            },
            confirmButton = {
                Scaled {
                    TextButton(onClick = {
                        toDelete = null
                        change { recorder.deleteSchedule(schedule.id) }
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { Scaled { TextButton(onClick = { toDelete = null }) { Text("Cancel") } } },
        )
    }
}

@Composable
private fun ScheduleCard(
    schedule: ServerSchedule,
    mine: Boolean,
    enabled: Boolean,
    onSwitch: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onTake: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().cardStyle().padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    schedule.name,
                    color = cs.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(ScheduleRules.window(schedule.startMinute, schedule.endMinute), color = cs.onSurface)
                Text(ScheduleRules.repeats(schedule), color = cs.onSurfaceVariant, fontSize = 13.sp)
            }
            Switch(checked = schedule.enabled, onCheckedChange = onSwitch, enabled = enabled)
            IconButton(onClick = onDelete, enabled = enabled) {
                Icon(Icons.Filled.Delete, "Delete schedule", tint = cs.onSurfaceVariant)
            }
        }
        if (schedule.recording) {
            Text("Recording now", color = cs.primary, fontSize = 13.sp)
        }
        schedule.lastNote?.let { Text("Last time: $it", color = cs.error, fontSize = 12.sp) }
        if (!mine) {
            Text(
                "Made by another phone or install of the app: its recordings are not saved here.",
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
            )
            TextButton(onClick = onTake, enabled = enabled) { Text("Save them on this phone") }
        }
    }
}

/** The server's access code, asked for once (the same one the Record button asks for). */
@Composable
private fun CodeCard(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().cardStyle().padding(14.dp)) {
        Text("Enter the server's access code to use schedules.", color = cs.onSurface)
        TextButton(onClick = { vm.navigate(Screen.Cloud) }) { Text("No code? Use your own free Cloudflare") }
        OutlinedTextField(
            value = code,
            onValueChange = {
                code = it
                problem = null
            },
            label = { Text("Access code") },
            singleLine = true,
            enabled = !checking,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
        problem?.let { Text(it, color = cs.error, fontSize = 12.sp) }
        Button(
            enabled = code.isNotBlank() && !checking,
            onClick = {
                checking = true
                problem = null
                scope.launch {
                    problem = vm.recorder.verifyServerCode(code)
                    checking = false
                }
            },
        ) { Text(if (checking) "Checking the code..." else "Save") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewSchedule(vm: MainViewModel, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var chosen by remember { mutableStateOf<ChannelRef?>(null) }
    var query by remember { mutableStateOf("") }
    var start by remember { mutableIntStateOf(20 * 60) }
    var end by remember { mutableIntStateOf(21 * 60) }
    var everyDay by remember { mutableStateOf(true) }
    var days by remember { mutableIntStateOf(7) }
    var pickingStart by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    val showLogo = !vm.playback.dataSaver
    // favourites until something is typed
    val matches = (
        if (query.trim().length < 2) vm.visible(vm.library.favorites).take(8) else CatalogFilter.search(vm.offer, query, 12)
        ).distinctBy { it.cc + "/" + it.id }
    val timeProblem = ScheduleRules.problem(start, end)

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("New schedule", onBack = onClose)
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val picked = chosen
            if (picked != null) {
                item {
                    Row(
                        Modifier.fillMaxWidth().cardStyle(selected = true).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ChannelLogo(picked, showLogo, Modifier.size(40.dp))
                        Text(picked.name, Modifier.weight(1f), color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { chosen = null }) { Text("Change") }
                    }
                }
            } else {
                item { SearchField(query, { query = it }, "Search a channel to record", Modifier.fillMaxWidth()) }
                items(matches, key = { it.cc + "/" + it.id }) { ref ->
                    Row(
                        Modifier.fillMaxWidth().cardStyle().clickable { chosen = ref }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ChannelLogo(ref, showLogo, Modifier.size(36.dp))
                        Text(ref.name, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimeBox("Start", start, Modifier.weight(1f)) { pickingStart = true }
                    TimeBox("End", end, Modifier.weight(1f)) { pickingEnd = true }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = everyDay, onClick = { everyDay = true }, label = { Text("Every day") })
                    FilterChip(selected = !everyDay, onClick = { everyDay = false }, label = { Text("For some days") })
                }
            }
            if (!everyDay) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        OutlinedButton(onClick = { days = (days - 1).coerceAtLeast(1) }) { Text("−") }
                        Text(if (days == 1) "1 day" else "$days days", color = cs.onSurface)
                        OutlinedButton(onClick = { days = (days + 1).coerceAtMost(60) }) { Text("+") }
                    }
                }
            }
            (timeProblem ?: problem)?.let { text ->
                item { Text(text, color = cs.error, fontSize = 13.sp) }
            }
            item {
                Button(
                    enabled = chosen != null && timeProblem == null && !saving,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val ref = chosen
                        if (ref != null) {
                            saving = true
                            problem = null
                            scope.launch {
                                val channel = vm.repo.resolve(ref)
                                val failed = if (channel == null) {
                                    "This channel is not available now"
                                } else {
                                    vm.recorder.addSchedule(channel, start, end, if (everyDay) 0 else days)
                                }
                                saving = false
                                if (failed == null) onClose() else problem = failed
                            }
                        }
                    },
                ) { Text(if (saving) "Saving..." else "Save schedule") }
            }
        }
    }

    if (pickingStart) {
        TimeDialog("Start time", start, onPick = { start = it; pickingStart = false }, onDismiss = { pickingStart = false })
    }
    if (pickingEnd) {
        TimeDialog("End time", end, onPick = { end = it; pickingEnd = false }, onDismiss = { pickingEnd = false })
    }
}

@Composable
private fun TimeBox(label: String, minute: Int, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.cardStyle().clickable(onClick = onClick).padding(14.dp)) {
        Text(label, color = cs.onSurfaceVariant, fontSize = 12.sp)
        Text(ScheduleRules.clock(minute), color = cs.onSurface, style = MaterialTheme.typography.titleLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(title: String, minute: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = false)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Scaled { Text(title) } },
        text = {
            Scaled {
                Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state = state, layoutType = TimePickerLayoutType.Vertical)
                }
            }
        },
        confirmButton = { Scaled { TextButton(onClick = { onPick(state.hour * 60 + state.minute) }) { Text("OK") } } },
        dismissButton = { Scaled { TextButton(onClick = onDismiss) { Text("Cancel") } } },
    )
}
