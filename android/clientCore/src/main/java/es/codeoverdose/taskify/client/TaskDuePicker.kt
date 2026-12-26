package es.codeoverdose.taskify.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.ZoneId

/** Modal date and time selections stay provisional until the second dialog's explicit Apply. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskDueControl(
    date: String, zone: ZoneId, enabled: Boolean, stage: String?,
    onStage: (String?) -> Unit, onOpen: () -> Unit, onDate: (String) -> Unit,
) {
    var pendingDay by rememberSaveable { mutableLongStateOf(0L) }
    var pendingHour by rememberSaveable { mutableIntStateOf(0) }
    var pendingMinute by rememberSaveable { mutableIntStateOf(0) }
    var inputMode by rememberSaveable { mutableStateOf(false) }
    var pickerError by rememberSaveable { mutableStateOf<DueDateProblem?>(null) }

    fun discardSelection() {
        pickerError = null
        onStage(null)
    }

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(
                enabled = enabled,
                onClick = {
                    onOpen()
                    val now = LocalDateTime.now(zone)
                    val existing = date.takeIf { it.isNotBlank() }?.let(TaskDatePolicy::civil)
                    val day = existing?.toLocalDate()?.takeIf { TaskDatePolicy.isSelectableDay(it, now) } ?: now.toLocalDate()
                    pendingDay = TaskDatePolicy.pickerDayMillis(day)
                    pendingHour = existing?.hour ?: now.hour
                    pendingMinute = existing?.minute ?: now.minute
                    inputMode = false
                    pickerError = null
                    onStage("date")
                },
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("date"),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium,
            ) {
                CalendarGlyph()
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.date_label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (date.isBlank()) stringResource(R.string.no_date) else TaskDatePolicy.summarize(date),
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("selected-date"))
                }
            }
            if (date.isNotBlank()) {
                val clear = stringResource(R.string.clear_date)
                IconButton(onClick = { onDate("") }, enabled = enabled,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("clear-date").semantics { contentDescription = clear }) {
                    Text("×", style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
        Text(stringResource(R.string.date_local_zone, zone.id), Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (stage == "date") {
        val now = LocalDateTime.now(zone)
        val selectable = remember(zone.id, now.toLocalDate()) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = try {
                    TaskDatePolicy.isSelectableDay(TaskDatePolicy.pickerDay(utcTimeMillis), now)
                } catch (_: DueDateException) { false }
                override fun isSelectableYear(year: Int): Boolean = year in now.year..now.plusYears(1).year
            }
        }
        val initial = pendingDay.takeIf { selectable.isSelectableDate(it) } ?: TaskDatePolicy.pickerDayMillis(now.toLocalDate())
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = initial, initialDisplayedMonthMillis = initial,
            yearRange = now.year..now.plusYears(1).year, selectableDates = selectable,
        )
        DatePickerDialog(
            onDismissRequest = ::discardSelection,
            confirmButton = {
                val focus = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                val chosen = pickerState.selectedDateMillis
                TextButton(
                    onClick = {
                        if (chosen != null && selectable.isSelectableDate(chosen)) {
                            focus.clearFocus(); keyboard?.hide()
                            pendingDay = chosen
                            pickerError = null
                            onStage("time")
                        }
                    },
                    enabled = chosen != null && selectable.isSelectableDate(chosen),
                    modifier = Modifier.testTag("date-next"),
                ) { Text(stringResource(R.string.choose_time)) }
            },
            dismissButton = {
                val focus = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                TextButton(onClick = { focus.clearFocus(); keyboard?.hide(); discardSelection() }, modifier = Modifier.testTag("cancel-date-picker")) {
                    Text(stringResource(R.string.cancel))
                }
            },
        ) {
            DatePicker(state = pickerState, modifier = Modifier.testTag("calendar-picker"),
                title = { Text(stringResource(R.string.choose_date), Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp), style = MaterialTheme.typography.titleMedium) })
        }
    } else if (stage == "time") {
        val timeState = rememberTimePickerState(initialHour = pendingHour, initialMinute = pendingMinute, is24Hour = true)
        AlertDialog(
            onDismissRequest = ::discardSelection,
            title = { Text(stringResource(R.string.choose_time)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("time-picker-dialog"),
                    verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.date_local_zone, zone.id), style = MaterialTheme.typography.bodySmall)
                    Text(TaskDatePolicy.summarize(TaskDatePolicy.pickerCivil(pendingDay, 0, 0)).substringBefore(" · "),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("time-date-summary"))
                    if (inputMode) TimeInput(state = timeState, modifier = Modifier.testTag("time-input"))
                    else TimePicker(state = timeState, modifier = Modifier.testTag("time-clock"))
                    TextButton(onClick = { inputMode = !inputMode; pickerError = null }, modifier = Modifier.testTag("toggle-time-input")) {
                        Text(stringResource(if (inputMode) R.string.use_clock else R.string.use_time_input))
                    }
                    pickerError?.let { problem ->
                        Text(stringResource(dueProblemMessage(problem)), Modifier.testTag("picker-error").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                val focus = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                TextButton(onClick = {
                    try {
                        val chosen = TaskDatePolicy.pickerCivil(pendingDay, timeState.hour, timeState.minute)
                        // A no-op selection keeps the existing exact instant (including seconds,
                        // nanos or an overlap offset). A newly chosen civil time is always validated.
                        if (chosen != date) TaskDatePolicy.parseDue(chosen, zone)
                        focus.clearFocus(); keyboard?.hide()
                        onDate(chosen)
                        discardSelection()
                    } catch (failure: DueDateException) { pickerError = failure.problem }
                }, enabled = !inputMode || timeState.isInputValid, modifier = Modifier.testTag("apply-date")) {
                    Text(stringResource(R.string.apply_date))
                }
            },
            dismissButton = {
                val focus = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                Row {
                    TextButton(onClick = {
                        focus.clearFocus(); keyboard?.hide()
                        if (!inputMode || timeState.isInputValid) { pendingHour = timeState.hour; pendingMinute = timeState.minute }
                        pickerError = null; onStage("date")
                    }, modifier = Modifier.testTag("time-back")) { Text(stringResource(R.string.back_to_date)) }
                    TextButton(onClick = { focus.clearFocus(); keyboard?.hide(); discardSelection() }, modifier = Modifier.testTag("cancel-time-picker")) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            },
        )
    }
}

private fun dueProblemMessage(problem: DueDateProblem): Int = when (problem) {
    DueDateProblem.MALFORMED -> R.string.date_malformed
    DueDateProblem.OUT_OF_RANGE -> R.string.date_out_of_range
    DueDateProblem.NONEXISTENT -> R.string.date_nonexistent
    DueDateProblem.AMBIGUOUS -> R.string.date_ambiguous
}

@Composable
private fun CalendarGlyph() {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val stroke = 2.dp.toPx()
        drawRoundRect(color, topLeft = Offset(w * 0.12f, w * 0.22f), size = Size(w * 0.76f, w * 0.68f),
            cornerRadius = CornerRadius(w * 0.10f), style = Stroke(stroke))
        drawLine(color, Offset(w * 0.12f, w * 0.43f), Offset(w * 0.88f, w * 0.43f), stroke, StrokeCap.Round)
        for (x in listOf(0.32f, 0.68f)) drawLine(color, Offset(w * x, w * 0.12f), Offset(w * x, w * 0.32f), stroke, StrokeCap.Round)
    }
}
