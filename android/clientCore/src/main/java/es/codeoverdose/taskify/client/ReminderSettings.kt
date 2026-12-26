package es.codeoverdose.taskify.client

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

@Composable
internal fun ReminderSettingsDialog(port: ClientReminderUi, close: () -> Unit) {
    val state by port.state.collectAsStateWithLifecycle()
    fun time(value: Int) = String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60)
    fun parse(value: String): Int? {
        if (!Regex("[0-9]{2}:[0-9]{2}").matches(value)) return null
        val hour = value.take(2).toInt(); val minute = value.takeLast(2).toInt()
        return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else null
    }
    var start by rememberSaveable(state.startMinute) { mutableStateOf(time(state.startMinute)) }
    var end by rememberSaveable(state.endMinute) { mutableStateOf(time(state.endMinute)) }
    val beginning = parse(start); val ending = parse(end)
    val valid = beginning != null && ending != null && beginning != ending
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.reminder_settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("reminder-dialog"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.reminder_disclosure), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(when {
                    state.failed -> R.string.reminder_failure
                    state.blocked -> R.string.reminder_blocked
                    state.enabled && state.preparing -> R.string.reminder_preparing
                    state.enabled && state.scheduled -> R.string.reminder_prepared
                    state.enabled && !state.canEnable -> R.string.reminder_waiting
                    state.enabled -> R.string.reminder_enabled
                    else -> R.string.reminder_disabled
                }), Modifier.testTag("reminder-status").semantics { liveRegion = LiveRegionMode.Polite }, color =
                    if (state.failed || state.blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                if (!state.enabled && !state.canEnable) Text(stringResource(R.string.reminder_needs_sync), style = MaterialTheme.typography.bodySmall)
                if (state.enabled) OutlinedButton(onClick = port::disable, modifier = Modifier.fillMaxWidth().testTag("reminder-disable")) {
                    Text(stringResource(R.string.reminder_disable))
                } else Button(onClick = port::enable, enabled = state.canEnable, modifier = Modifier.fillMaxWidth().testTag("reminder-enable")) {
                    Text(stringResource(R.string.reminder_enable))
                }
                HorizontalDivider()
                Text(stringResource(R.string.reminder_quiet), style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(start, { start = it.take(5) }, singleLine = true, label = { Text(stringResource(R.string.reminder_quiet_start)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), modifier = Modifier.fillMaxWidth().testTag("reminder-start"))
                OutlinedTextField(end, { end = it.take(5) }, singleLine = true, label = { Text(stringResource(R.string.reminder_quiet_end)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), modifier = Modifier.fillMaxWidth().testTag("reminder-end"))
                Text(stringResource(R.string.reminder_quiet_detail), style = MaterialTheme.typography.bodySmall)
                if (!valid) Text(stringResource(R.string.reminder_quiet_invalid), color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { port.quietHours(checkNotNull(beginning), checkNotNull(ending)) },
                    enabled = valid && (beginning != state.startMinute || ending != state.endMinute),
                    modifier = Modifier.fillMaxWidth().testTag("reminder-save-quiet")) { Text(stringResource(R.string.reminder_save_hours)) }
                TextButton(onClick = port::systemSettings, modifier = Modifier.fillMaxWidth().testTag("reminder-system")) {
                    Text(stringResource(R.string.reminder_system_settings))
                }
            }
        },
        confirmButton = { TextButton(onClick = close, modifier = Modifier.testTag("reminder-close")) { Text(stringResource(R.string.reminder_close)) } },
    )
}
