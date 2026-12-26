package es.codeoverdose.taskify.client

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun TaskifyApp(model: TaskifyViewModel) {
    MaterialTheme(colorScheme = darkColorScheme(
        // Match the desktop Taskify dark palette, using a lighter accent for legible text.
        primary = Color(0xFFB5A4FF), onPrimary = Color(0xFF24144D),
        primaryContainer = Color(0xFF4B3885), onPrimaryContainer = Color(0xFFECE5FF),
        background = Color(0xFF141625), surface = Color(0xFF1E2139),
        surfaceVariant = Color(0xFF252945), onSurface = Color(0xFFF8F8FB),
        onSurfaceVariant = Color(0xFFDFE3FA), outline = Color(0xFF888EB0),
        error = Color(0xFFFFA4A4),
    )) {
        val state by model.state.collectAsStateWithLifecycle()
        key(state.uid, state.sessionLease) { Surface(Modifier.fillMaxSize()) { TaskifyTasks(state, model) } }
    }
}
private fun dateText(task: TaskRecord): String = task.dueDate?.let {
    Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong()).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
} ?: ""

@Composable
private fun TaskifyTasks(state: TaskifyUiState, model: TaskifyViewModel) {
    val profile = model.profile
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun dismissIme() { focus.clearFocus(); keyboard?.hide() }
    var draft by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("pending") }
    var search by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(state.uid, tab) {
        if (state.uid != null && tab == "history") model.openHistory() else model.closeHistory()
    }
    var originalDate by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var consumedFormReset by rememberSaveable { mutableLongStateOf(0L) }
    var consumedDeleteReset by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(state.formReset) {
        if (consumedFormReset != state.formReset) {
            draft = ""; date = ""; editId = null
            consumedFormReset = state.formReset
        }
    }
    LaunchedEffect(state.deleteReset) {
        if (consumedDeleteReset != state.deleteReset) {
            deleteId = null
            consumedDeleteReset = state.deleteReset
        }
    }
    // Do not accept fresh input while the current composition still owes a save acknowledgement.
    val acknowledged = consumedFormReset == state.formReset && consumedDeleteReset == state.deleteReset
    val enabled = state.loaded && !state.loading && !state.saving && !state.tasksStale && acknowledged
    val selectedDelete = state.tasks.singleOrNull { it.id == deleteId }
    if (selectedDelete != null) AlertDialog(
        onDismissRequest = { if (!state.saving) deleteId = null },
        title = { Text(stringResource(R.string.delete_title)) },
        text = { Text(stringResource(R.string.delete_detail)) },
        confirmButton = {
            TextButton(
                enabled = enabled,
                onClick = { model.delete(selectedDelete.id) },
                modifier = Modifier.testTag("confirm-delete"),
            ) { Text(stringResource(R.string.delete)) }
        },
        dismissButton = { TextButton(enabled = !state.saving, onClick = { deleteId = null }) { Text(stringResource(R.string.cancel)) } },
    )
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()) {
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold, modifier = Modifier.testTag("app-header").semantics { heading() })
                    Text(stringResource(if (profile.configured) R.string.subtitle else R.string.candidate_subtitle), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (state.uid != null) TextButton(onClick = { dismissIme(); model.signOut() }, modifier = Modifier.heightIn(min = 48.dp).testTag("sign-out")) {
                    Text(stringResource(R.string.sign_out))
                }
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("firebase-list"), state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
        item {
            Text(stringResource(if (profile.configured) R.string.disclaimer else R.string.candidate_disclaimer), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            if (!profile.configured) {
                Card(Modifier.fillMaxWidth().testTag("configuration-required"), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.candidate_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(stringResource(R.string.candidate_explanation), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.candidate_web_available), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (state.uid == null) {
                Text(stringResource(R.string.signed_out), Modifier.testTag("signed-out"))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.login_title), style = MaterialTheme.typography.titleLarge)
                        for (account in listOf("A", "B")) Button(
                            onClick = { model.login(account) }, enabled = !state.loading,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("login-" + account),
                        ) { Text(stringResource(if (account == "A") R.string.account_a else R.string.account_b)) }
                    }
                }
            } else {
                Text(stringResource(R.string.signed_in, state.account ?: "?"), Modifier.testTag("account"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
        }
        item {
            state.error?.let { error ->
                Text(stringResource(error), Modifier.testTag("error").semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error)
                if (state.uid != null && !state.loaded) Button(onClick = model::reload, modifier = Modifier.testTag("retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
            if (state.loading || state.saving) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(if (state.saving) R.string.saving else R.string.loading), Modifier.testTag("busy")
                    .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
            }
            if (state.tasksStale) Text(stringResource(R.string.tasks_stale), Modifier.testTag("tasks-stale")
                .semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.confirmed && !state.saving && !state.tasksStale) Text(stringResource(R.string.confirmed), Modifier.testTag("confirmed"))
        }
        if (state.uid != null) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((name, label) in listOf("pending" to R.string.pending, "completed" to R.string.completed, "history" to R.string.history)) {
                        FilterChip(tab == name, { dismissIme(); tab = name }, label = { Text(stringResource(label), style = MaterialTheme.typography.labelMedium) },
                            enabled = !state.saving, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(name))
                    }
                }
            }
            item {
                OutlinedTextField(search, { search = it }, label = { Text(stringResource(R.string.search)) },
                    modifier = Modifier.fillMaxWidth().testTag("search"), singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { dismissIme() }),
                    trailingIcon = {
                        if (search.isNotEmpty()) TextButton(onClick = { search = ""; dismissIme() }, modifier = Modifier.testTag("clear-search")) {
                            Text(stringResource(R.string.clear_search))
                        }
                    })
            }
            if (tab != "history") {
              item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        draft, { if (it.length <= 500) draft = it }, label = { Text(stringResource(if (editId == null) R.string.draft_label else R.string.edit_label)) },
                        modifier = Modifier.fillMaxWidth().testTag("draft"), enabled = enabled,
                        isError = state.error == R.string.validation_error, minLines = 1, maxLines = 3,
                    )
                    OutlinedTextField(
                        date, { if (it.length <= 16) date = it }, label = { Text(stringResource(R.string.date_label)) },
                        modifier = Modifier.fillMaxWidth().testTag("date"), enabled = enabled, singleLine = true,
                    )
                    Button(
                        onClick = {
                            dismissIme()
                            val id = editId
                            if (id == null) model.create(draft, date) else model.edit(id, draft, date, originalDate)
                        }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save"),
                    ) { Text(stringResource(if (editId == null) R.string.add else R.string.save_edit)) }
                    if (editId != null) TextButton(
                        onClick = { dismissIme(); editId = null; draft = ""; date = "" }, enabled = !state.saving,
                    ) { Text(stringResource(R.string.cancel_edit)) }
                }
            }
            }
            if (tab == "history") {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(stringResource(R.string.history_window), Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = model::openHistory, enabled = !state.historyLoading,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("history-retry")) {
                            Text(stringResource(R.string.refresh))
                        }
                    }
                    if (state.historyLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.history_loading), Modifier.testTag("history-busy")
                            .semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (state.historyStale) Text(stringResource(R.string.history_stale), Modifier.testTag("history-stale")
                        .semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.historyError) Text(stringResource(R.string.history_error), Modifier.testTag("history-error")
                        .semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                val shownHistory = TaskifyViews.history(state.history, state.uid, TaskifyViews.cutoff(), search)
                if (state.historyLoaded && !state.historyError) {
                    if (shownHistory.isEmpty() && !state.historyStale) item {
                        EmptyView(if (search.isBlank()) R.string.history_empty else R.string.no_matches, "history-empty")
                    }
                    items(shownHistory, key = { "history-" + it.id }) { row ->
                        Card(Modifier.fillMaxWidth().testTag("history-" + row.id),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(historyAction(row.action), color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                Text(row.taskText, style = MaterialTheme.typography.bodyLarge)
                                Text(formatInstant(row.timestamp), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else {
            val shown = TaskifyViews.tasks(state.tasks, state.uid, tab == "completed", search)
            val orderView = tab == "pending" && search.isBlank() && state.loaded && !state.tasksStale
            val displayedIds = shown.map { it.id }
            if (state.loaded) item {
                Text(pluralStringResource(if (state.tasksStale) R.plurals.stale_result_count else R.plurals.result_count, shown.size, shown.size), Modifier.testTag("result-count").semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (orderView && shown.size > 1) Text(stringResource(R.string.order_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("order-hint"))
                else if (tab == "pending" && search.isNotBlank() && !state.tasksStale) Text(stringResource(R.string.order_filter_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.loaded && !state.loading && !state.tasksStale && shown.isEmpty()) item {
                EmptyView(if (search.isBlank()) R.string.empty else R.string.no_matches, "empty")
            }
            itemsIndexed(shown, key = { _, task -> task.id }) { index, task ->
                Card(Modifier.fillMaxWidth().testTag("task-" + task.id), shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row {
                            val label = stringResource(if (task.completed) R.string.reopen_task else R.string.complete_task, task.text)
                            Checkbox(task.completed, { model.setCompleted(task.id, it) }, enabled = enabled,
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
                                    contentDescription = label
                                })
                            Text(task.text, Modifier.weight(1f).padding(top = 12.dp),
                                textDecoration = if (task.completed) TextDecoration.LineThrough else null)
                        }
                        if (task.dueDate != null) Text(stringResource(R.string.due_date, dateText(task)), style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            if (orderView) {
                                val upLabel = stringResource(R.string.move_up, task.text)
                                val downLabel = stringResource(R.string.move_down, task.text)
                                IconButton(onClick = { dismissIme(); model.movePending(task.id, -1, state.tasks, displayedIds, search) },
                                    enabled = enabled && index > 0, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("move-up-" + task.id).semantics { contentDescription = upLabel }) {
                                    Text("↑", style = MaterialTheme.typography.titleLarge,
                                        color = if (enabled && index > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                                }
                                IconButton(onClick = { dismissIme(); model.movePending(task.id, 1, state.tasks, displayedIds, search) },
                                    enabled = enabled && index < shown.lastIndex, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("move-down-" + task.id).semantics { contentDescription = downLabel }) {
                                    Text("↓", style = MaterialTheme.typography.titleLarge,
                                        color = if (enabled && index < shown.lastIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                                }
                            }
                            TextButton(onClick = { dismissIme();
                                editId = task.id; draft = task.text; date = dateText(task); originalDate = date
                                // Editor follows the five header/status/tab/search list items.
                                scope.launch { listState.scrollToItem(5) }
                            },
                                enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag("edit-" + task.id)) { Text(stringResource(R.string.edit)) }
                            TextButton(onClick = { deleteId = task.id }, enabled = enabled,
                                modifier = Modifier.heightIn(min = 48.dp).testTag("delete-" + task.id)) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
            }
        }
        }
    }
}

@Composable
private fun EmptyView(label: Int, tag: String) {
    Surface(Modifier.fillMaxWidth().testTag(tag), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface) {
        Text(stringResource(label), Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatInstant(value: es.codeoverdose.taskify.demo.TaskInstant): String =
    Instant.ofEpochSecond(value.seconds, value.nanoseconds.toLong()).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))

@Composable
private fun historyAction(action: String): String = when (action) {
    "Task created" -> stringResource(R.string.action_created)
    "Task edited" -> stringResource(R.string.action_edited)
    "Task completed" -> stringResource(R.string.action_completed)
    "Task marked incomplete" -> stringResource(R.string.action_reopened)
    "Task deleted" -> stringResource(R.string.action_deleted)
    "Cleared all pending tasks" -> stringResource(R.string.action_cleared)
    else -> action
}
