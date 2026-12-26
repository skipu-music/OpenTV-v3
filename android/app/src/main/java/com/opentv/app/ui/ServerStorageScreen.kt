package com.opentv.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.MainViewModel
import com.opentv.app.player.DataUsage
import com.opentv.app.record.RecordingFormat
import com.opentv.app.record.ServerJob
import com.opentv.app.record.ServerStorage
import kotlinx.coroutines.launch

/** How full the recorder server is, what is on it, and deleting one recording or all of them. */
@Composable
fun ServerStorageScreen(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val recorder = vm.recorder
    val scope = rememberCoroutineScope()
    var storage by remember { mutableStateOf<ServerStorage?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }
    var toDelete by remember { mutableStateOf<ServerJob?>(null) }
    var deleteAll by remember { mutableStateOf<List<ServerJob>?>(null) }

    suspend fun load() {
        busy = true
        val answer = recorder.serverStorage()
        storage = answer.storage ?: storage
        problem = answer.problem
        busy = false
    }

    fun delete(files: List<ServerJob>) {
        scope.launch {
            busy = true
            val failed = recorder.deleteFromServer(files.map { it.id })
            load()
            if (failed != null) problem = failed
        }
    }

    LaunchedEffect(Unit) { load() }

    val recordingHere = recorder.recordingHereOnServer()
    // Recordings this phone still has to save: deleting one of these loses it.
    val unsaved = recorder.serverJobs.filter { !it.dead }.mapTo(HashSet()) { it.id }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Server storage", onBack = { vm.back() }) {
            IconButton(onClick = { scope.launch { load() } }, enabled = !busy) {
                Icon(Icons.Filled.Refresh, "Look again")
            }
        }

        problem?.let { text ->
            Text(
                text,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).cardStyle().padding(12.dp),
                color = cs.error,
                fontSize = 13.sp,
            )
        }

        val now = storage
        when {
            now == null && busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(40.dp))
            }

            now == null -> EmptyState(Icons.Filled.CloudOff, "The server cannot be read", "Check the internet, then look again.") {
                Button(onClick = { scope.launch { load() } }) { Text("Try again") }
            }

            else -> {
                val finished = now.deletable(recordingHere)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).cardStyle().padding(14.dp)) {
                    Text(
                        "${DataUsage.format(now.usedBytes)} used of ${DataUsage.format(now.totalBytes)}",
                        color = cs.onSurface,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(
                        progress = { now.usedFraction },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${DataUsage.format(now.freeBytes)} free",
                            Modifier.weight(1f),
                            color = cs.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                        if (finished.isNotEmpty()) {
                            OutlinedButton(onClick = { deleteAll = finished }, enabled = !busy) { Text("Delete all") }
                        }
                    }
                }

                if (now.files.isEmpty()) {
                    EmptyState(
                        Icons.Filled.Cloud,
                        "Nothing on the server",
                        "Recordings made on the server appear here until your phone has saved them.",
                        Modifier.verticalScroll(rememberScrollState()),
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(now.files, key = { it.id }) { file ->
                            ServerFileRow(
                                file = file,
                                recordingHere = file.id in recordingHere,
                                unsaved = file.id in unsaved,
                                enabled = !busy,
                                onDelete = { toDelete = file },
                            )
                        }
                        item {
                            Text(
                                "The server removes finished recordings by itself after 3 days.",
                                Modifier.padding(top = 4.dp, bottom = 12.dp),
                                color = cs.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    toDelete?.let { file ->
        ConfirmDelete(
            title = "Delete from the server?",
            message = "${file.name.ifEmpty { "This recording" }} (${DataUsage.format(file.bytes)}) will be removed from the server." +
                (if (!file.isFinished) " It is still recording: deleting it stops the recording." else "") +
                (if (file.id in unsaved) " It has not been saved on your phone yet, so it will be lost." else "") +
                " This cannot be undone.",
            onConfirm = {
                toDelete = null
                delete(listOf(file))
            },
            onDismiss = { toDelete = null },
        )
    }

    deleteAll?.let { files ->
        val lost = files.count { it.id in unsaved }
        ConfirmDelete(
            title = "Delete all from the server?",
            message = "${files.size} ${if (files.size == 1) "recording" else "recordings"} " +
                "(${DataUsage.format(files.sumOf { it.bytes })}) will be removed from the server." +
                (if (lost > 0) " $lost of them ${if (lost == 1) "is" else "are"} not saved on your phone yet and will be lost." else "") +
                " Recordings already on your phone stay. This cannot be undone.",
            onConfirm = {
                deleteAll = null
                delete(files)
            },
            onDismiss = { deleteAll = null },
        )
    }
}

@Composable
private fun ServerFileRow(file: ServerJob, recordingHere: Boolean, unsaved: Boolean, enabled: Boolean, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().cardStyle(selected = !file.isFinished).padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                file.name.ifEmpty { "Recording" },
                Modifier.ticker(),
                color = cs.onSurface,
                maxLines = 1,
                style = MaterialTheme.typography.titleSmall,
            )
            if (file.createdAtMs > 0L) {
                Text(RecordingFormat.dateTime(file.createdAtMs), color = cs.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
            }
            Text(
                RecordingFormat.duration(file.durationMs) + " · " + DataUsage.format(file.bytes),
                color = cs.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
            )
            val note = when {
                recordingHere -> "Recording now. Stop it from the recordings list"
                !file.isFinished -> "Recording now"
                file.state == ServerJob.FAILED -> file.detail ?: "Nothing was recorded"
                unsaved -> "Not saved on your phone yet"
                else -> null
            }
            if (note != null) {
                Text(note, color = if (file.isFinished) cs.onSurfaceVariant else cs.primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (!recordingHere) {
            IconButton(onClick = onDelete, enabled = enabled) {
                Icon(Icons.Filled.Delete, "Delete from the server", tint = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ConfirmDelete(title: String, message: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Scaled { Text(title) } },
        text = { Scaled { Text(message) } },
        confirmButton = { Scaled { TextButton(onClick = onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) } } },
        dismissButton = { Scaled { TextButton(onClick = onDismiss) { Text("Cancel") } } },
    )
}
