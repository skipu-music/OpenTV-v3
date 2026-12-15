package com.opentv.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.record.RecordMode
import com.opentv.app.record.RecordingManager
import kotlinx.coroutines.launch

/**
 * Shown when the viewer taps Record: record on this phone, or on the server (which carries on even when the phone
 * goes offline). The server's access code is asked for once, checked with the server, and remembered.
 */
@Composable
fun RecordChooserDialog(recorder: RecordingManager, onDismiss: () -> Unit, onChoose: (RecordMode) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var askCode by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        title = { Text("Record") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceRow(
                    title = "On this phone",
                    detail = "Needs internet the whole time. Saved in the Movies/OpenTV folder of your phone.",
                    enabled = !checking,
                    onClick = { onChoose(RecordMode.LOCAL) },
                )
                ChoiceRow(
                    title = "On the server",
                    detail = when {
                        !recorder.serverConfigured -> "Not set up in this app yet."
                        !recorder.hasServerCode -> "Keeps recording even if your phone goes offline. Asks for the access code once."
                        else -> "Keeps recording even if your phone goes offline (up to 30 minutes). Then it is saved on your phone."
                    },
                    enabled = recorder.serverConfigured && !checking,
                    onClick = { if (recorder.hasServerCode) onChoose(RecordMode.SERVER) else askCode = true },
                )
                if (askCode && recorder.serverConfigured && !recorder.hasServerCode) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = {
                            code = it
                            error = null
                        },
                        label = { Text("Access code") },
                        singleLine = true,
                        enabled = !checking,
                        visualTransformation = VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let { Text(it, color = cs.error, fontSize = 12.sp) }
                    Button(
                        enabled = code.isNotBlank() && !checking,
                        onClick = {
                            checking = true
                            error = null
                            scope.launch {
                                val problem = recorder.verifyServerCode(code)
                                checking = false
                                if (problem == null) onChoose(RecordMode.SERVER) else error = problem
                            }
                        },
                    ) { Text(if (checking) "Checking the code..." else "Save and record") }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss, enabled = !checking) { Text("Cancel") } },
    )
}

@Composable
private fun ChoiceRow(title: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .cardStyle()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(12.dp),
    ) {
        Text(title, color = cs.onSurface, fontWeight = FontWeight.SemiBold)
        Text(detail, color = cs.onSurfaceVariant, fontSize = 12.sp)
    }
}
