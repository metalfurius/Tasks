package es.codeoverdose.taskify.client

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Foreground display clock only. Neither task timestamps nor due dates are rewritten. */
data class TaskCalendarClock(val instant: Instant, val zone: ZoneId) {
    val today: LocalDate get() = instant.atZone(zone).toLocalDate()
    companion object {
        fun system() = TaskCalendarClock(Instant.now(), ZoneId.systemDefault())
    }
}

/** One next-midnight callback, cancelled in background; resume also re-reads zone/date. */
@Composable
internal fun rememberCalendarClock(source: () -> TaskCalendarClock, enabled: Boolean): MutableState<TaskCalendarClock> {
    val latest by rememberUpdatedState(source)
    val value = remember { mutableStateOf(source()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, enabled) {
        val handler = Handler(Looper.getMainLooper())
        val refresh = object : Runnable {
            override fun run() {
                if (!enabled || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                val now = latest()
                value.value = now
                val midnight = now.today.plusDays(1).atStartOfDay(now.zone).toInstant()
                handler.postDelayed(this, (Duration.between(now.instant, midnight).toMillis() + 1L).coerceAtLeast(1L))
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                handler.removeCallbacks(refresh); refresh.run()
            } else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) handler.removeCallbacks(refresh)
        }
        lifecycle.addObserver(observer)
        if (enabled && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) refresh.run()
        onDispose { lifecycle.removeObserver(observer); handler.removeCallbacks(refresh) }
    }
    return value
}

internal fun calendarMonthLabel(month: YearMonth, locale: Locale = SPANISH_LOCALE): String =
    month.format(DateTimeFormatter.ofPattern("LLLL uuuu", locale))

internal fun calendarDayLabel(day: LocalDate, locale: Locale = SPANISH_LOCALE): String =
    day.format(DateTimeFormatter.ofPattern("EEEE d", locale))

@Composable
internal fun TaskCalendarControls(
    month: YearMonth, range: TaskCalendarRange, clock: TaskCalendarClock,
    undatedCount: Int, showUndated: Boolean, known: Boolean,
    onMonth: (YearMonth) -> Unit, onToday: () -> Unit, onUndated: () -> Unit,
) {
    var monthMenu by remember { mutableStateOf(false) }
    val locale = taskUiLocale()
    val label = calendarMonthLabel(month, locale)
    val previous = stringResource(R.string.calendar_previous, calendarMonthLabel(month.minusMonths(1), locale))
    val next = stringResource(R.string.calendar_next, calendarMonthLabel(month.plusMonths(1), locale))
    Column(Modifier.fillMaxWidth().testTag("calendar-controls"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onMonth(month.minusMonths(1)) }, enabled = month > range.min,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("calendar-previous")
                    .semantics { contentDescription = previous }) { Text("‹", fontSize = 28.sp) }
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { monthMenu = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("calendar-month")) {
                    Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                DropdownMenu(expanded = monthMenu, onDismissRequest = { monthMenu = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                    for (choice in (range.jumpMonths + month).distinct().sorted()) {
                        DropdownMenuItem(text = { Text(calendarMonthLabel(choice, locale)) },
                            onClick = { monthMenu = false; onMonth(choice) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("calendar-jump-" + choice)
                                .semantics { selected = choice == month })
                    }
                }
            }
            IconButton(onClick = { onMonth(month.plusMonths(1)) }, enabled = month < range.max,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("calendar-next")
                    .semantics { contentDescription = next }) { Text("›", fontSize = 28.sp) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onToday, modifier = Modifier.heightIn(min = 48.dp).testTag("calendar-today")) {
                Text(stringResource(R.string.calendar_today))
            }
            TextButton(onClick = onUndated, enabled = known,
                modifier = Modifier.heightIn(min = 48.dp).testTag("calendar-undated").semantics { selected = showUndated }) {
                Text(if (known) stringResource(R.string.calendar_undated_count, undatedCount) else stringResource(R.string.calendar_undated_unknown))
            }
        }
        Text(stringResource(if (showUndated) R.string.calendar_undated_scope else R.string.calendar_month_scope, clock.zone.id),
            Modifier.testTag("calendar-scope"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
