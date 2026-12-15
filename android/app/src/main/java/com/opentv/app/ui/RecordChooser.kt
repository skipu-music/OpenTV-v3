package com.opentv.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.record.RecordMode
import com.opentv.app.record.RecordingManager
import kotlinx.coroutines.launch

/**
 * What the Record panel shows (the panel's title and close button are drawn by the player): record on this phone, or
 * on the server (which carries on even when the phone goes offline). The server's access code is asked for once,
 * checked with the server, and remembered.
 *
 * Like the other full-screen panels it has no background of its own: only text, so the caller passes the colours
 * (white over the picture in full screen, the app's colours in the small player) and the full-screen caller adds the
 * soft text shadow. It scrolls, so both choices are reachable in a short landscape screen.
 */
@Composable
fun RecordChooserPanel(
    recorder: RecordingManager,
    text: Color,
    muted: Color,
    accent: Color,
    error: Color,
    onChoose: (RecordMode) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var askCode by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        ChoiceRow(
            title = "On this phone",
            detail = "Needs internet the whole time. Saved in the Movies/OpenTV folder of your phone.",
            enabled = !checking,
            text = text,
            muted = muted,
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
            text = text,
            muted = muted,
            onClick = { if (recorder.hasServerCode) onChoose(RecordMode.SERVER) else askCode = true },
        )
        if (askCode && recorder.serverConfigured && !recorder.hasServerCode) {
            OutlinedTextField(
                value = code,
                onValueChange = {
                    code = it
                    problem = null
                },
                label = { Text("Access code") },
                singleLine = true,
                enabled = !checking,
                visualTransformation = VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = text,
                    unfocusedTextColor = text,
                    cursorColor = accent,
                    focusedBorderColor = accent,
                    unfocusedBorderColor = muted,
                    focusedLabelColor = accent,
                    unfocusedLabelColor = muted,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            problem?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = error, fontSize = 12.sp) }
            TextButton(
                enabled = code.isNotBlank() && !checking,
                onClick = {
                    checking = true
                    problem = null
                    scope.launch {
                        val failure = recorder.verifyServerCode(code)
                        checking = false
                        if (failure == null) onChoose(RecordMode.SERVER) else problem = failure
                    }
                },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text(if (checking) "Checking the code..." else "Save and record", color = accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, detail: String, enabled: Boolean, text: Color, muted: Color, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, color = text, fontWeight = FontWeight.SemiBold)
        Text(detail, color = muted, fontSize = 12.sp)
    }
}
