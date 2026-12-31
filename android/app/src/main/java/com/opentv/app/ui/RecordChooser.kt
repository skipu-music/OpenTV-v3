package com.opentv.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opentv.app.record.RecordMode
import com.opentv.app.record.RecordPlan
import com.opentv.app.record.RecordPlanForm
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
    onChoose: (RecordMode, RecordPlan) -> Unit,
    /** Opens the page for connecting the viewer's own Cloudflare account. */
    onConnect: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var askCode by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { recorder.checkServer() } // a brand new server may have started meanwhile

    var timerOpen by remember { mutableStateOf(false) }
    var stopHours by remember { mutableStateOf("") }
    var stopMinutes by remember { mutableStateOf("") }
    val breakRows = remember { mutableStateListOf<Pair<String, String>>() }
    val form = RecordPlanForm.fromTexts(stopHours, stopMinutes, breakRows.toList())
    val plan = form.plan ?: RecordPlan.NONE
    val formOk = form.problem == null
    // The code check can take a while: what is typed meanwhile counts, so the plan is read again afterwards.
    val latestForm by rememberUpdatedState(form)
    // Android ends a phone recording after about 6 hours, so only the server can run to a longer stop time.
    val phoneOk = plan.stopAfterMs <= RecordingManager.MAX_RECORDING_MS

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        TimerSection(
            open = timerOpen,
            summary = form.problem ?: RecordPlanForm.describe(plan) ?: "Off. Stop at a time you choose and leave parts out.",
            problem = form.problem != null,
            stopHours = stopHours,
            stopMinutes = stopMinutes,
            breakRows = breakRows,
            onToggle = { timerOpen = !timerOpen },
            onStop = { h, m ->
                stopHours = h
                stopMinutes = m
            },
            text = text,
            muted = muted,
            accent = accent,
            error = error,
        )
        ChoiceRow(
            icon = Icons.Filled.PhoneAndroid,
            accent = accent,
            title = "On this phone",
            detail = if (phoneOk) {
                "Needs internet the whole time. Saved in the Movies/OpenTV folder of your phone."
            } else {
                "A stop time longer than 5 h 30 min needs the server: Android ends long recordings on the phone."
            },
            enabled = !checking && formOk && phoneOk,
            text = text,
            muted = muted,
            onClick = { onChoose(RecordMode.LOCAL, plan) },
        )
        ChoiceRow(
            icon = Icons.Filled.Cloud,
            accent = accent,
            title = "On the server",
            detail = when {
                !recorder.serverConfigured -> "Connect your own free Cloudflare account to use it."
                !recorder.hasServerCode -> "Keeps recording even if your phone goes offline. Asks for the access code once."
                recorder.cloudStarting -> "Your new server is still starting. If this fails, try again in a few minutes."
                plan.stopAfterMs > 0L -> "Records until your stop time, even offline. Saved to your phone when it is online."
                else -> "Goes on up to 30 minutes if your phone is offline. Saved to your phone when it is online."
            },
            enabled = !checking && formOk,
            text = text,
            muted = muted,
            onClick = {
                when {
                    !recorder.serverConfigured -> onConnect()
                    recorder.hasServerCode -> onChoose(RecordMode.SERVER, plan)
                    else -> askCode = true
                }
            },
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
                enabled = code.isNotBlank() && !checking && formOk,
                onClick = {
                    checking = true
                    problem = null
                    scope.launch {
                        val failure = recorder.verifyServerCode(code)
                        checking = false
                        if (failure != null) {
                            problem = failure
                        } else {
                            val now = latestForm
                            if (now.problem == null) onChoose(RecordMode.SERVER, now.plan ?: RecordPlan.NONE)
                        }
                    }
                },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text(if (checking) "Checking the code..." else "Save and record", color = accent, fontWeight = FontWeight.SemiBold)
            }
            TextButton(enabled = !checking, onClick = onConnect, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text("No code? Use your own free Cloudflare", color = accent)
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    detail: String,
    enabled: Boolean,
    text: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    // Only a thin outline, no fill: in full screen the picture stays visible behind the choices.
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .border(1.dp, muted.copy(alpha = 0.35f), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = accent)
        Column(Modifier.weight(1f)) {
            Text(title, color = text, fontWeight = FontWeight.Bold)
            Text(detail, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

/**
 * The "Timer & breaks" part of the Record panel. Closed it is one line (what is set, or "Off"); open it has the
 * quick stop times, the hours and minutes boxes and the list of breaks. Everything typed lives in the caller, so the
 * plan can be read once for both choices.
 */
@Composable
private fun TimerSection(
    open: Boolean,
    summary: String,
    problem: Boolean,
    stopHours: String,
    stopMinutes: String,
    breakRows: MutableList<Pair<String, String>>,
    onToggle: () -> Unit,
    onStop: (String, String) -> Unit,
    text: Color,
    muted: Color,
    accent: Color,
    error: Color,
) {
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(if (open) "Timer & breaks \u25B4" else "Timer & breaks \u25BE", color = text, fontWeight = FontWeight.SemiBold)
            Text(summary, color = if (problem) error else muted, fontSize = 12.sp)
        }
        if (open) {
            val chosen = RecordPlanForm.fromTexts(stopHours, stopMinutes, emptyList()).plan?.stopAfterMs?.div(60_000L)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (min in RecordPlanForm.STOP_PRESETS_MIN) {
                    PlanChip(
                        label = if (min == 0L) "No stop time" else RecordPlanForm.minutes(min),
                        selected = chosen == min,
                        text = text,
                        muted = muted,
                        accent = accent,
                        onClick = {
                            if (min == 0L) onStop("", "") else onStop((min / 60).takeIf { it > 0 }?.toString() ?: "", (min % 60).takeIf { it > 0 }?.toString() ?: "")
                        },
                    )
                }
            }
            Text(
                "Stop after (any time up to 24 hours)",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                color = muted,
                fontSize = 12.sp,
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                NumberField(stopHours, "Hours", { onStop(it, stopMinutes) }, text, muted, accent, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                NumberField(stopMinutes, "Minutes", { onStop(stopHours, it) }, text, muted, accent, Modifier.weight(1f))
            }
            Text(
                "Nothing is recorded during a break. Times count from the start; breaks count towards the stop time.",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                color = muted,
                fontSize = 12.sp,
            )
            breakRows.forEachIndexed { i, row ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    NumberField(row.first, "Start (min)", { if (i in breakRows.indices) breakRows[i] = it to breakRows[i].second }, text, muted, accent, Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    NumberField(row.second, "Length (min)", { if (i in breakRows.indices) breakRows[i] = breakRows[i].first to it }, text, muted, accent, Modifier.weight(1f))
                    IconButton(onClick = { if (i in breakRows.indices) breakRows.removeAt(i) }) { Icon(Icons.Filled.Close, "Remove break ${i + 1}", tint = muted) }
                }
            }
            TextButton(
                enabled = breakRows.size < RecordPlan.MAX_BREAKS,
                onClick = { breakRows.add("" to "") },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                Text("+ Add a break", color = accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PlanChip(label: String, selected: Boolean, text: Color, muted: Color, accent: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        label,
        Modifier
            .clip(shape)
            .border(BorderStroke(1.dp, if (selected) accent else muted.copy(alpha = 0.6f)), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = if (selected) accent else text,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
    )
}

@Composable
private fun NumberField(
    value: String,
    label: String,
    onChange: (String) -> Unit,
    text: Color,
    muted: Color,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        // digits only, so what is typed is always a whole number
        onValueChange = { v -> onChange(v.filter { it in '0'..'9' }.take(6)) },
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = text,
            unfocusedTextColor = text,
            cursorColor = accent,
            focusedBorderColor = accent,
            unfocusedBorderColor = muted,
            focusedLabelColor = accent,
            unfocusedLabelColor = muted,
        ),
        modifier = modifier,
    )
}
