package es.codeoverdose.taskify.emulator

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class EmulatorActivity : ComponentActivity() {
    private val model: FirebaseViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF6DDAC5), background = Color(0xFF101820), surface = Color(0xFF18232D),
            )) {
                val state by model.state.collectAsStateWithLifecycle()
                // A new session receives new drafts/dialogs as well as a cleared task list.
                key(state.uid) { Surface(Modifier.fillMaxSize()) { FirebaseTasks(state, model) } }
            }
        }
    }
}
private fun dateText(task: TaskRecord): String = task.dueDate?.let {
    Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong()).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))
} ?: ""

@Composable
private fun FirebaseTasks(state: FirebaseUiState, model: FirebaseViewModel) {
    var draft by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var completed by rememberSaveable { mutableStateOf(false) }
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
    val enabled = state.loaded && !state.loading && !state.saving && acknowledged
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
    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().testTag("firebase-list"),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.subtitle), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text(stringResource(R.string.disclaimer), style = MaterialTheme.typography.bodySmall)
        }
        item {
            if (state.uid == null) {
                Text(stringResource(R.string.signed_out), Modifier.testTag("signed-out"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (account in listOf("A", "B")) Button(
                        onClick = { model.login(account) }, enabled = !state.loading,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("login-" + account),
                    ) { Text(stringResource(if (account == "A") R.string.account_a else R.string.account_b)) }
                }
            } else {
                Text(stringResource(R.string.signed_in, state.account ?: "?"), Modifier.testTag("account"))
                TextButton(onClick = model::signOut, modifier = Modifier.heightIn(min = 48.dp).testTag("sign-out")) {
                    Text(stringResource(R.string.sign_out))
                }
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
            if (state.loading || state.saving) Text(stringResource(if (state.saving) R.string.saving else R.string.loading), Modifier.testTag("busy"))
            if (state.confirmed && !state.saving) Text(stringResource(R.string.confirmed), Modifier.testTag("confirmed"))
        }
        if (state.uid != null) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        draft, { if (it.length <= 500) draft = it }, label = { Text(stringResource(R.string.draft_label)) },
                        modifier = Modifier.fillMaxWidth().testTag("draft"), enabled = enabled,
                        isError = state.error == R.string.validation_error, minLines = 1, maxLines = 3,
                    )
                    OutlinedTextField(
                        date, { if (it.length <= 16) date = it }, label = { Text(stringResource(R.string.date_label)) },
                        modifier = Modifier.fillMaxWidth().testTag("date"), enabled = enabled, singleLine = true,
                    )
                    Button(
                        onClick = {
                            val id = editId
                            if (id == null) model.create(draft, date) else model.edit(id, draft, date, originalDate)
                        }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save"),
                    ) { Text(stringResource(if (editId == null) R.string.add else R.string.save_edit)) }
                    if (editId != null) TextButton(
                        onClick = { editId = null; draft = ""; date = "" }, enabled = !state.saving,
                    ) { Text(stringResource(R.string.cancel_edit)) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!completed, { completed = false }, label = { Text(stringResource(R.string.pending)) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pending"))
                    FilterChip(completed, { completed = true }, label = { Text(stringResource(R.string.completed)) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("completed"))
                }
            }
            val shown = state.tasks.filter { it.completed == completed }
            if (state.loaded && !state.loading && shown.isEmpty()) item {
                Text(stringResource(R.string.empty), Modifier.testTag("empty"))
            }
            items(shown, key = { it.id }) { task ->
                Card(Modifier.fillMaxWidth().testTag("task-" + task.id)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editId = task.id; draft = task.text; date = dateText(task); originalDate = date },
                                enabled = enabled, modifier = Modifier.testTag("edit-" + task.id)) { Text(stringResource(R.string.edit)) }
                            TextButton(onClick = { deleteId = task.id }, enabled = enabled,
                                modifier = Modifier.testTag("delete-" + task.id)) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }
}
