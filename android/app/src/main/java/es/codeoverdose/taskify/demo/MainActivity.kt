package es.codeoverdose.taskify.demo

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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: DemoViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF6DDAC5), background = Color(0xFF101820), surface = Color(0xFF18232D),
            )) {
                val state by model.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize()) {
                    TaskifyDemo(state, model::create, model::setCompleted, model::reload)
                }
            }
        }
    }
}

@Composable
private fun TaskifyDemo(
    state: DemoUiState,
    create: (String, () -> Unit) -> Unit,
    setCompleted: (String, Boolean) -> Unit,
    reload: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var showCompleted by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var persistedCreateAck by remember { mutableIntStateOf(0) }
    // Only a successfully persisted create closes the real input. The effect
    // runs in the current Composition, not a detached Activity callback, and
    // failed validation/writes never trigger this dismissal or draft reset.
    LaunchedEffect(persistedCreateAck) {
        if (persistedCreateAck > 0) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }
    val displayed = state.tasks.filter { it.completed == showCompleted }
    LazyColumn(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding().testTag("task-list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.build_label, "0.1-demo"), style = MaterialTheme.typography.labelMedium)
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.demo_badge), color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.demo_detail), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 500) draft = it },
                    label = { Text(stringResource(R.string.draft_label)) },
                    supportingText = { Text(stringResource(R.string.draft_hint)) },
                    modifier = Modifier.fillMaxWidth().testTag("draft"),
                    enabled = state.loaded && !state.busy,
                    isError = state.error == R.string.invalid_error,
                    minLines = 1, maxLines = 3,
                )
                state.error?.let { error ->
                    Text(
                        stringResource(error), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("error").semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (!state.loaded) Button(onClick = reload, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.retry))
                    }
                }
                Button(
                    onClick = { create(draft) { draft = ""; persistedCreateAck++ } },
                    enabled = state.loaded && !state.busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("add"),
                ) { Text(stringResource(R.string.add)) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showCompleted, onClick = { showCompleted = false },
                    label = { Text(stringResource(R.string.pending)) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pending"),
                )
                FilterChip(
                    selected = showCompleted, onClick = { showCompleted = true },
                    label = { Text(stringResource(R.string.completed)) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("completed"),
                )
            }
        }
        if (state.busy) item {
            Text(stringResource(if (state.loaded) R.string.saving else R.string.loading), Modifier.testTag("busy"))
        }
        if (state.saved && !state.busy) item {
            Text(stringResource(R.string.saved), style = MaterialTheme.typography.labelMedium)
        }
        if (state.loaded && !state.busy && displayed.isEmpty()) item {
            Text(stringResource(R.string.empty), Modifier.testTag("empty"))
        }
        items(displayed, key = { it.id }) { task ->
            Card(Modifier.fillMaxWidth().testTag("task-" + task.id)) {
                Row(Modifier.padding(8.dp)) {
                    val label = stringResource(if (task.completed) R.string.reopen_task else R.string.complete_task, task.text)
                    Checkbox(
                        checked = task.completed,
                        onCheckedChange = { setCompleted(task.id, it) },
                        enabled = state.loaded && !state.busy,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = label },
                    )
                    Text(
                        task.text, modifier = Modifier.weight(1f).padding(top = 12.dp, end = 8.dp),
                        textDecoration = if (task.completed) TextDecoration.LineThrough else null,
                    )
                }
            }
        }
    }
}
