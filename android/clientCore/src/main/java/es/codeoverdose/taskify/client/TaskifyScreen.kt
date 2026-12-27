package es.codeoverdose.taskify.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.os.Handler
import android.os.Looper
import android.os.Build
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.flow.first
import java.time.Duration
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun TaskifyApp(model: TaskifyViewModel, reminders: ClientReminderUi? = null,
    calendarTime: () -> TaskCalendarClock = { TaskCalendarClock.system() },
    localeContextFactory: TaskLocaleContextFactory? = null,
    onLanguageSettings: (() -> Unit)? = null, onThemeMode: (Boolean) -> Unit = {}) {
    TaskLocaleContent(localeContextFactory) {
        TaskifyLocalizedApp(model, reminders, calendarTime, onLanguageSettings, onThemeMode)
    }
}

@Composable
private fun TaskifyLocalizedApp(model: TaskifyViewModel, reminders: ClientReminderUi?,
    calendarTime: () -> TaskCalendarClock, onLanguageSettings: (() -> Unit)?, onThemeMode: (Boolean) -> Unit) {
    val context = LocalContext.current.applicationContext
    var themeId by rememberSaveable { mutableStateOf(TaskThemePreferences.read(context).id) }
    // The durable per-device opt-out is authoritative, not a restored Compose
    // boolean from an earlier window. Refresh from it on resume and changes.
    var touchFeedback by remember(context) { mutableStateOf(TaskThemePreferences.touchFeedback(context)) }
    val touchRevision = remember(context) { mutableLongStateOf(0L) }
    val appLifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context, appLifecycle) {
        val unsubscribe = runCatching {
            TaskThemePreferences.observeTouchFeedback(context) { allowed ->
                touchFeedback = allowed
                // Even an off→on pair before a frame invalidates an earlier arm.
                touchRevision.longValue++
            }
        }.getOrElse { touchFeedback = false; touchRevision.longValue++; {} }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val allowed = TaskThemePreferences.touchFeedback(context)
                if (allowed != touchFeedback) { touchFeedback = allowed; touchRevision.longValue++ }
            }
        }
        appLifecycle.addObserver(observer)
        onDispose { appLifecycle.removeObserver(observer); unsubscribe() }
    }
    val theme = TaskTheme.fromId(themeId)
    val scheme = remember(theme) { theme.colorScheme() }
    SideEffect { onThemeMode(theme.dark) }
    MaterialTheme(colorScheme = scheme) {
        val state by model.state.collectAsStateWithLifecycle()
        key(model.saveableSessionNamespace, state.uid, state.sessionLease) {
            TaskifyTasks(state, model, theme, touchFeedback, touchRevision, reminders, calendarTime, onLanguageSettings,
                onTouchFeedback = { allowed ->
                    touchRevision.longValue++
                    touchFeedback = allowed
                    TaskThemePreferences.writeTouchFeedback(context, allowed)
                },
                onTheme = { selection ->
                    themeId = selection.id
                    TaskThemePreferences.write(context, selection)
                })
        }
    }
}

private fun dateText(task: TaskRecord, zone: ZoneId = ZoneId.systemDefault()): String =
    task.dueDate?.let { TaskDatePolicy.format(it, zone) }.orEmpty()

private enum class Glyph { SEARCH, MORE, CLOSE }

@Composable
private fun TaskGlyph(glyph: Glyph, color: Color = MaterialTheme.colorScheme.onSurface) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val stroke = 2.dp.toPx()
        when (glyph) {
            Glyph.SEARCH -> {
                drawCircle(color, radius = w * 0.27f, center = Offset(w * 0.43f, w * 0.43f), style = Stroke(stroke))
                drawLine(color, Offset(w * 0.63f, w * 0.63f), Offset(w * 0.83f, w * 0.83f), stroke, StrokeCap.Round)
            }
            Glyph.MORE -> for (y in listOf(0.23f, 0.5f, 0.77f)) drawCircle(color, w * 0.06f, Offset(w * 0.5f, w * y))
            Glyph.CLOSE -> {
                drawLine(color, Offset(w * 0.25f, w * 0.25f), Offset(w * 0.75f, w * 0.75f), stroke, StrokeCap.Round)
                drawLine(color, Offset(w * 0.75f, w * 0.25f), Offset(w * 0.25f, w * 0.75f), stroke, StrokeCap.Round)
            }
        }
    }
}

private data class ArmedFeedback(val marker: FeedbackMarker, val preferenceRevision: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskifyTasks(state: TaskifyUiState, model: TaskifyViewModel, theme: TaskTheme,
    touchFeedback: Boolean, touchRevision: LongState, reminders: ClientReminderUi?, calendarTime: () -> TaskCalendarClock, onLanguageSettings: (() -> Unit)?, onTouchFeedback: (Boolean) -> Unit, onTheme: (TaskTheme) -> Unit) {
    val profile = model.profile
    val locale = taskUiLocale()
    val taskCopy = profile.taskCopy()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val preferenceContext = LocalContext.current.applicationContext
    fun touchAllowed() = touchFeedback && TaskThemePreferences.touchFeedback(preferenceContext)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Only a deliberate operation accepted in this foreground composition can arm
    // a tactile receipt. Never save the arm across rotation/process/account changes.
    var hapticArm by remember { mutableStateOf<ArmedFeedback?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) hapticArm = null
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun performTaskAction(action: () -> Unit) {
        hapticArm = null
        val preferenceRevision = touchRevision.longValue
        val canArm = touchAllowed() && lifecycle.currentState == Lifecycle.State.RESUMED
        val before = if (canArm) runCatching { model.feedbackMarker() }.getOrNull() else null
        action()
        if (canArm && touchAllowed() && lifecycle.currentState == Lifecycle.State.RESUMED &&
            touchRevision.longValue == preferenceRevision) {
            val after = runCatching { model.feedbackMarker() }.getOrNull()
            if (after != null && after != before) hapticArm = ArmedFeedback(after, preferenceRevision)
        }
    }
    fun dismissIme() { focus.clearFocus(); keyboard?.hide() }
    var draft by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("pending") }
    var viewMode by rememberSaveable { mutableStateOf("list") }
    val calendarView = viewMode == "calendar" && tab != "history"
    val kanbanView = viewMode == "kanban" && tab != "history"
    val calendarClock = rememberCalendarClock(calendarTime, calendarView)
    var calendarMonth by rememberSaveable { mutableStateOf(YearMonth.from(calendarClock.value.today).toString()) }
    var calendarUndated by rememberSaveable { mutableStateOf(false) }
    var calendarVisited by rememberSaveable { mutableStateOf(false) }
    val selectedMonth = runCatching { YearMonth.parse(calendarMonth) }.getOrElse { YearMonth.from(calendarClock.value.today) }
    var viewMenu by remember { mutableStateOf(false) }
    var orderMode by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    var originalDate by rememberSaveable { mutableStateOf("") }
    var editorZoneId by rememberSaveable { mutableStateOf(ZoneId.systemDefault().id) }
    var originalText by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteReadEpoch by rememberSaveable { mutableLongStateOf(-1L) }
    var accountMenu by remember { mutableStateOf(false) }
    var reminderDialog by rememberSaveable { mutableStateOf(false) }
    var themeDialog by rememberSaveable { mutableStateOf(false) }
    var consumedFormReset by rememberSaveable { mutableLongStateOf(0L) }
    var consumedCreateRefusal by rememberSaveable { mutableLongStateOf(0L) }
    var consumedDeleteReset by rememberSaveable { mutableLongStateOf(0L) }
    var consumedFeedback by rememberSaveable { mutableLongStateOf(0L) }
    var visibleFeedback by remember { mutableStateOf<TaskFeedback?>(null) }

    fun retireShownFeedback() {
        val shown = visibleFeedback ?: model.state.value.feedback
        visibleFeedback = null
        if (shown != null && shown.operationId <= consumedFeedback) model.retireFeedback(shown.lease, shown.operationId)
    }

    fun closeEditor() {
        dismissIme(); model.clearEditorValidation()
        editorOpen = false; submitted = false; editId = null; draft = ""; date = ""; originalDate = ""; originalText = ""
    }
    fun openEditor(task: TaskRecord? = null) {
        hapticArm = null
        dismissIme(); model.clearEditorValidation(); retireShownFeedback()
        editorZoneId = (if (calendarView) calendarClock.value.zone else ZoneId.systemDefault()).id
        editId = task?.id; draft = task?.text.orEmpty(); date = task?.let { dateText(it, ZoneId.of(editorZoneId)) }.orEmpty()
        originalDate = date; originalText = draft; submitted = false; editorOpen = true
    }

    fun selectTab(next: String) {
        hapticArm = null
        dismissIme(); retireShownFeedback()
        orderMode = false
        tab = next
        scope.launch { listState.scrollToItem(0) }
    }

    LaunchedEffect(state.uid, tab) {
        if (state.uid != null && tab == "history") model.enterHistory() else model.closeHistory()
    }
    DisposableEffect(lifecycle, tab) {
        val observer = LifecycleEventObserver { _, event ->
            if (tab == "history" && (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP)) model.pauseHistory()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.formReset) {
        if (consumedFormReset != state.formReset) {
            closeEditor()
            consumedFormReset = state.formReset
        }
    }
    LaunchedEffect(state.historySegment) {
        if (tab == "history") listState.scrollToItem(0)
    }
    LaunchedEffect(state.createRefusedReset) {
        if (consumedCreateRefusal != state.createRefusedReset) {
            if (editId == null) submitted = false
            consumedCreateRefusal = state.createRefusedReset
        }
    }
    LaunchedEffect(state.deleteReset) {
        if (consumedDeleteReset != state.deleteReset) {
            deleteId = null
            consumedDeleteReset = state.deleteReset
        }
    }
    val acknowledged = consumedFormReset == state.formReset && consumedDeleteReset == state.deleteReset
    val enabled = state.loaded && !state.loading && !state.saving && !state.tasksStale && acknowledged
    val showStatus = state.error != null || state.loading || state.saving || state.tasksStale ||
        (state.confirmed && state.feedback == null)
    val showSearch = searchExpanded || search.isNotEmpty()
    val shownTasks = state.uid?.let { TaskifyViews.tasks(state.tasks, it, tab == "completed", search) }.orEmpty()
    // A focus preview is a read-only current projection, never a stale/cached task
    // or an item outside the full pending list. Search/history own their own space.
    val currentProjection = state.uid != null && state.loaded && !state.loading && !state.tasksStale && state.error == null
    val showFocus = currentProjection && tab == "pending" && !showSearch && !orderMode && !calendarView && !kanbanView
    var focusTick by remember { mutableLongStateOf(0L) }
    val previewNow = remember(focusTick, showFocus, state.tasks) { Instant.now() }
    val gravityFocus = if (showFocus) TaskifyViews.gravityFocus(state.tasks, checkNotNull(state.uid), previewNow) else null
    // Actual wall-clock deadlines, refreshed on foreground entry and at the
    // next deadline/minute while visible. No perpetual Compose animation/clock
    // work; scheduled callbacks are removed when the screen is not active.
    DisposableEffect(showFocus, state.uid, state.tasks, lifecycle) {
        if (!showFocus) onDispose {} else {
            val owner = checkNotNull(state.uid)
            val handler = Handler(Looper.getMainLooper())
            val refresh = object : Runnable {
                override fun run() {
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                    val now = Instant.now()
                    focusTick++
                    val due = TaskifyViews.gravityFocus(state.tasks, owner, now).next?.dueDate
                    val until = due?.let { Duration.between(now, Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong())).toMillis() + 1L }
                    handler.postDelayed(this, (until ?: 60_000L).coerceIn(1L, 60_000L))
                }
            }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    handler.removeCallbacks(refresh)
                    refresh.run()
                } else if (event == Lifecycle.Event.ON_STOP) {
                    handler.removeCallbacks(refresh)
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                handler.removeCallbacks(refresh)
            }
        }
    }
    val gravityLayout = state.uid?.let { owner ->
        TaskifyViews.gravityLayout(state.tasks, owner, previewNow, tab == "completed", search,
            orderMode, showFocus)
    }
    val featuredTask = gravityLayout?.featured
    val displayedRows = gravityLayout?.rows.orEmpty()
    val fullPendingIds = state.uid?.let { TaskifyViews.tasks(state.tasks, it, false, "").map { row -> row.id } }.orEmpty()
    val orderView = orderMode && tab == "pending" && search.isBlank() && state.loaded && !state.tasksStale && !calendarView && !kanbanView
    val displayedIds = if (orderView) fullPendingIds else emptyList()
    val kanban = if (kanbanView) state.uid?.let { TaskifyViews.kanban(state.tasks, it, search) } else null
    val calendar = state.uid?.let { TaskifyViews.calendar(state.tasks, it, tab == "completed", search, selectedMonth, calendarClock.value.zone) }
    val calendarRange = state.uid?.let { TaskifyViews.calendarRange(state.tasks, it, calendarClock.value.today, calendarClock.value.zone) }
    val knownTasks = state.loaded || (state.tasksStale && state.lastConfirmedAt != null)
    val renderTask: @Composable (TaskRecord, Boolean, Boolean, Boolean) -> Unit = { task, featured, first, last ->
        var menuOpen by remember { mutableStateOf(false) }
        var menuOrder by remember { mutableStateOf<List<TaskRecord>>(emptyList()) }
        var menuIds by remember { mutableStateOf<List<String>>(emptyList()) }
        var menuSearch by remember { mutableStateOf("") }
        var menuIndex by remember { mutableIntStateOf(-1) }
        val controls: @Composable () -> Unit = {
            val label = stringResource(if (task.completed) R.string.reopen_task else R.string.complete_task, task.text)
            val heroInk = Color(theme.gravityPalette().onHero)
            GravityCompletion(task.completed, label, enabled,
                color = if (featured) heroInk else Color(theme.gravityPalette().secondaryInk),
                checkedColor = if (featured) Color(theme.gravityPalette().heroStart) else MaterialTheme.colorScheme.surface,
                onChecked = { checked ->
                    dismissIme(); retireShownFeedback(); performTaskAction {
                        if (kanbanView) model.moveBoardTask(task, checked, state.sessionLease, state.readInvalidationEpoch)
                        else model.setCompleted(task.id, checked)
                    }
                })
            Box {
                val menuLabel = stringResource(R.string.task_actions, task.text)
                IconButton(onClick = {
                    dismissIme(); retireShownFeedback(); menuOrder = state.tasks; menuIds = displayedIds
                    menuSearch = search; menuIndex = if (orderView) menuIds.indexOf(task.id) else -1; menuOpen = true
                }, enabled = enabled, modifier = Modifier.size(48.dp).testTag("task-menu-" + task.id)
                    .semantics { contentDescription = menuLabel }) {
                    TaskGlyph(Glyph.MORE, (if (featured) heroInk else Color(theme.gravityPalette().secondaryInk)).copy(alpha = if (enabled) 1f else 0.6f))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.edit)) }, onClick = { menuOpen = false; openEditor(task) },
                        enabled = enabled, modifier = Modifier.testTag("edit-" + task.id))
                    if (orderView && menuSearch.isBlank()) {
                        val upLabel = stringResource(R.string.move_up, task.text)
                        val downLabel = stringResource(R.string.move_down, task.text)
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_up_short)) },
                            onClick = { menuOpen = false; performTaskAction { model.movePending(task.id, -1, menuOrder, menuIds, menuSearch) } },
                            enabled = enabled && menuIndex > 0,
                            modifier = Modifier.testTag("move-up-" + task.id).semantics { contentDescription = upLabel })
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_down_short)) },
                            onClick = { menuOpen = false; performTaskAction { model.movePending(task.id, 1, menuOrder, menuIds, menuSearch) } },
                            enabled = enabled && menuIndex in 0 until menuIds.lastIndex,
                            modifier = Modifier.testTag("move-down-" + task.id).semantics { contentDescription = downLabel })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; deleteReadEpoch = state.readInvalidationEpoch; deleteId = task.id }, enabled = enabled, modifier = Modifier.testTag("delete-" + task.id))
                }
            }
        }
        Box(Modifier.fillMaxWidth().testTag("task-" + task.id)) {
            if (featured) GravityHero(task, relativeDueSummary(dateText(task), previewNow), theme,
                enabled = enabled, updating = state.saving, onEdit = { openEditor(task) }, actions = controls)
            else if (kanbanView) GravityKanbanCard(task, task.dueDate?.let { TaskDatePolicy.summarize(dateText(task), locale) },
                theme, enabled = enabled, onEdit = { openEditor(task) }, actions = controls)
            else GravityTaskPill(task, task.dueDate?.let { TaskDatePolicy.summarize(dateText(task, if (calendarView) calendarClock.value.zone else ZoneId.systemDefault()), locale) }, theme,
                first = first, last = last, enabled = enabled,
                onEdit = { openEditor(task) }, actions = controls)
        }
    }

    val feedback = state.feedback
    val eligibleFeedback = !editorOpen && state.confirmed && !state.tasksStale && state.error == null && !state.saving
    LaunchedEffect(feedback?.operationId, eligibleFeedback) {
        if (!eligibleFeedback || feedback == null) {
            // Do not retire an undisplayed ACK during transient stale metadata. A displayed,
            // consumed receipt has already served its purpose and must not create later alerts.
            retireShownFeedback()
        } else if (feedback.lease == state.sessionLease) {
            if (feedback.operationId > consumedFeedback) visibleFeedback = feedback
            else if (visibleFeedback != feedback) model.retireFeedback(feedback.lease, feedback.operationId)
        }
    }
    LaunchedEffect(state.tasksStale, state.error, touchFeedback) {
        if (state.tasksStale || state.error != null || !touchFeedback) hapticArm = null
    }
    LaunchedEffect(state.error) {
        if (state.error != null && state.error in setOf(R.string.operation_superseded, R.string.operation_unverified, R.string.order_changed_after, R.string.recovered_unknown)) {
            listState.scrollToItem(0)
        }
    }

    LaunchedEffect(state.readInvalidationEpoch) {
        if (deleteReadEpoch != state.readInvalidationEpoch) deleteId = null
    }
    // The immutable generation makes an old prompt absent immediately, even if
    // StateFlow conflates stale→fresh into one Compose frame. The model checks
    // the captured generation again when a queued confirm callback is invoked.
    val expectedDeleteEpoch = deleteReadEpoch
    val selectedDelete = if (expectedDeleteEpoch == state.readInvalidationEpoch)
        state.tasks.singleOrNull { it.id == deleteId } else null
    if (selectedDelete != null) AlertDialog(
        onDismissRequest = { if (!state.saving) deleteId = null },
        title = { Text(stringResource(taskCopy.deleteTitle)) },
        text = { Text(stringResource(taskCopy.deleteDetail)) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { performTaskAction { model.delete(selectedDelete.id, expectedDeleteEpoch) } }, modifier = Modifier.testTag("confirm-delete")) {
                Text(stringResource(R.string.delete))
            }
        },
        dismissButton = { TextButton(enabled = !state.saving, onClick = { deleteId = null }) { Text(stringResource(R.string.cancel)) } },
    )

    if (reminderDialog && reminders != null && profile.configured) ReminderSettingsDialog(reminders) { reminderDialog = false }
    if (themeDialog && state.uid != null) TaskThemeDialog(theme, touchFeedback,
        onTouchFeedback = { allowed -> if (!allowed) hapticArm = null; onTouchFeedback(allowed) },
        onSelect = { choice -> onTheme(choice); themeDialog = false }, onClose = { themeDialog = false })

    // Keep the profile disclosure readable when the header is narrow or text is enlarged.
    val fontScale = LocalDensity.current.fontScale
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val windowWidth = with(LocalDensity.current) { windowWidthPx.toDp() }
    val expandedHeader = fontScale >= 1.3f || windowWidth < 360.dp
    val inlineViews = !expandedHeader && state.uid != null
    // A real two-column board at comfortable width. Compact/enlarged Android
    // keeps both lanes in one virtualized list, with the selected dock lane
    // first instead of squeezing text or introducing nested vertical scrollers.
    val wideKanban = windowWidth >= 640.dp && fontScale < 1.3f
    val canOrder = state.loaded && tab == "pending" && search.isBlank() && currentProjection && shownTasks.size > 1 && !kanbanView
    val viewsButton: @Composable () -> Unit = {
        Box {
            TextButton(onClick = { dismissIme(); retireShownFeedback(); viewMenu = true },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("view-mode"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                Text(stringResource(R.string.view_menu), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.view_list)) },
                    onClick = { viewMenu = false; viewMode = "list"; orderMode = false; retireShownFeedback(); scope.launch { listState.scrollToItem(0) } },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("view-list").semantics { selected = viewMode == "list" && !orderMode })
                DropdownMenuItem(text = { Text(stringResource(R.string.view_calendar)) },
                    onClick = {
                        if (!calendarVisited) {
                            val now = calendarTime(); calendarClock.value = now
                            calendarMonth = YearMonth.from(now.today).toString(); calendarVisited = true
                        }
                        viewMenu = false; viewMode = "calendar"; orderMode = false; retireShownFeedback(); scope.launch { listState.scrollToItem(0) }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("view-calendar").semantics { selected = viewMode == "calendar" })
                DropdownMenuItem(text = { Text(stringResource(R.string.view_kanban)) },
                    onClick = { viewMenu = false; viewMode = "kanban"; orderMode = false; retireShownFeedback(); scope.launch { listState.scrollToItem(0) } },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("view-kanban").semantics { selected = viewMode == "kanban" })
                DropdownMenuItem(text = { Text(stringResource(if (orderMode) R.string.gravity_order_done else R.string.gravity_order)) },
                    enabled = canOrder,
                    onClick = { viewMenu = false; orderMode = if (viewMode == "list") !orderMode else true; viewMode = "list"; retireShownFeedback(); scope.launch { listState.scrollToItem(0) } },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("order-mode").semantics { selected = orderMode && viewMode == "list" })
            }
        }
    }
    val disclosure: @Composable () -> Unit = {
        Text(when {
                profile == ClientProfile.PERSONAL_CONFIGURATION_INVALID -> stringResource(R.string.personal_invalid_badge)
                profile.fixture -> stringResource(R.string.personal_fixture_badge)
                profile.personal && state.uid == null -> stringResource(R.string.personal_ready_badge)
                profile.personal -> stringResource(R.string.personal_account_badge)
                !profile.configured -> stringResource(R.string.candidate_subtitle)
                state.uid == null -> stringResource(R.string.subtitle)
                else -> stringResource(R.string.account_badge, state.account ?: "?")
            },
            modifier = Modifier.testTag(if (state.uid != null) "account" else "profile-badge"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp, letterSpacing = 0.15.sp))
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().gravityBackdrop(theme).testTag("visual-theme-" + theme.id),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            // Content-measured transparent header: no fixed oversized app bar,
            // uninformative spacer, or cross-theme color transition. The full
            // disclosure can wrap; always preserve the real 48dp actions.
            Column(Modifier.fillMaxWidth().testTag("gravity-header-region")
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(buildAnnotatedString {
                            append("Task")
                            withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) { append("0s") }
                        }, fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = (-0.8).sp,
                            fontWeight = FontWeight.Bold, modifier = Modifier.testTag("app-header").semantics { heading() }, maxLines = 1)
                        if (!expandedHeader) disclosure()
                    }
                    if (inlineViews && tab != "history") viewsButton()
                    if (state.uid != null) {
                        val searchLabel = stringResource(R.string.search)
                        IconButton(
                            onClick = {
                                hapticArm = null
                                retireShownFeedback()
                                if (search.isNotEmpty()) searchExpanded = true else searchExpanded = !searchExpanded
                                if (!searchExpanded) dismissIme()
                                else { focusSearch = true; scope.launch { listState.scrollToItem(0) } }
                            },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("toggle-search")
                                .semantics { contentDescription = searchLabel },
                        ) {
                            Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f), CircleShape)
                                .border(0.7.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                                TaskGlyph(Glyph.SEARCH, if (search.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Box {
                            val accountLabel = stringResource(R.string.account_menu)
                            IconButton(onClick = { hapticArm = null; dismissIme(); retireShownFeedback(); accountMenu = true }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("account-menu").semantics { contentDescription = accountLabel }) {
                                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(34.dp)) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(if (profile.personal) "G" else state.account ?: "?", color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                                Text(when {
                                    profile.fixture -> stringResource(R.string.personal_fixture_account)
                                    profile.personal -> stringResource(R.string.personal_account_title)
                                    else -> stringResource(R.string.signed_in, state.account ?: "?")
                                }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                                Text(stringResource(when {
                                    profile.fixture -> R.string.personal_fixture_disclaimer
                                    profile.personal -> R.string.personal_account_note
                                    else -> R.string.account_local_only
                                }), Modifier.widthIn(max = 240.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                DropdownMenuItem(text = { Text(stringResource(R.string.appearance)) },
                                    onClick = { accountMenu = false; themeDialog = true }, modifier = Modifier.testTag("appearance-settings"))
                                if (reminders != null) DropdownMenuItem(text = { Text(stringResource(R.string.reminder_settings)) },
                                    onClick = { accountMenu = false; reminderDialog = true }, modifier = Modifier.testTag("reminder-settings"))
                                if (onLanguageSettings != null) DropdownMenuItem(
                                    text = { Text(stringResource(R.string.language_settings)) },
                                    onClick = { accountMenu = false; onLanguageSettings() },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("language-settings"))
                                DropdownMenuItem(text = { Text(stringResource(R.string.sign_out)) }, onClick = { accountMenu = false; model.signOut() },
                                    modifier = Modifier.testTag("sign-out"))
                            }
                        }
                    }
                }
                if (expandedHeader) Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)) { disclosure() }
            }
        },
        bottomBar = {
            if (state.uid != null) Column {
                // One distinct personality capsule; an actual ACK temporarily
                // replaces workload copy, never inventing task progress. Compact/
                // enlarged views reserve space for tasks, not idle decoration;
                // the actual applied receipt remains visible at every size.
                val displayedFeedback = visibleFeedback?.takeIf {
                    eligibleFeedback && it == feedback && it.lease == state.sessionLease
                }
                if (currentProjection && (displayedFeedback != null || (!expandedHeader && !showSearch && tab != "history" && !calendarView && !kanbanView))) {
                    val pending = state.tasks.count { it.userId == state.uid && !it.completed }
                    Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        .then(if (displayedFeedback != null) Modifier.testTag("personality-feedback")
                            .semantics { liveRegion = LiveRegionMode.Polite } else Modifier)) {
                        if (displayedFeedback != null) SideEffect {
                            if (consumedFeedback < displayedFeedback.operationId) {
                                // Consume before requesting standard haptics, at the
                                // same eligible capsule composition in every tab/filter.
                                consumedFeedback = displayedFeedback.operationId
                                val armed = hapticArm
                                hapticArm = null
                                if (touchAllowed() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                                    armed != null && armed.preferenceRevision == touchRevision.longValue &&
                                    runCatching { model.currentFeedback(displayedFeedback, armed.marker) }.getOrDefault(false)) {
                                    runCatching { haptic.performHapticFeedback(HapticFeedbackType.Confirm) }
                                }
                            }
                        }
                        val workload = pluralStringResource(R.plurals.gravity_personality, pending, pending)
                        GravityPersonality(if (displayedFeedback != null) stringResource(displayedFeedback.kind.message)
                            else if (state.saving) stringResource(R.string.gravity_last_confirmed, workload) else workload, theme, displayedFeedback, onDismiss = { hapticArm = null; retireShownFeedback() })
                    }
                }
                GravityDock(tab, theme, canNavigate = !state.saving, canAdd = enabled && state.canCreate,
                    onPending = { selectTab("pending") }, onCompleted = { selectTab("completed") },
                    onAdd = { if (tab != "pending") selectTab("pending"); openEditor() },
                    onHistory = { selectTab("history") })
            }
        },
     ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding().testTag("firebase-list"), state = listState,
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (!profile.configured || state.uid == null) {
                item {
                    Text(stringResource(when {
                        profile == ClientProfile.PERSONAL_CONFIGURATION_INVALID -> R.string.personal_invalid_disclaimer
                        profile.fixture -> R.string.personal_fixture_disclaimer
                        profile.personal -> R.string.personal_disclaimer
                        profile.configured -> R.string.disclaimer
                        else -> R.string.candidate_disclaimer
                    }),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    if (!profile.configured) {
                        Card(Modifier.fillMaxWidth().testTag("configuration-required"), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(if (profile.personal) R.string.personal_invalid_title else R.string.candidate_title),
                                    Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                Text(stringResource(if (profile.personal) R.string.personal_invalid_explanation else R.string.candidate_explanation), style = MaterialTheme.typography.bodyLarge)
                                Text(stringResource(if (profile.personal) R.string.personal_invalid_web else R.string.candidate_web_available), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else if (profile.personal) {
                        Text(stringResource(R.string.personal_signed_out), Modifier.testTag("signed-out"))
                        if (reminders != null && profile.configured) TextButton(onClick = { reminderDialog = true },
                            modifier = Modifier.testTag("reminder-settings")) { Text(stringResource(R.string.reminder_settings)) }
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.personal_login_title), style = MaterialTheme.typography.titleLarge)
                                Button(onClick = { model.login(PERSONAL_GOOGLE_KEY) },
                                    enabled = !state.loading && state.authStatus.canChoose,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("login-google")) {
                                    Text(stringResource(if (profile.fixture) R.string.personal_fixture_login else R.string.personal_google_login))
                                }
                                personalAuthMessage(state.authStatus)?.let { message ->
                                    Text(stringResource(message), Modifier.testTag("personal-auth-status")
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                        color = if (state.authStatus.issue != null && state.authStatus.issue != ClientAuthIssue.CANCELLED)
                                            MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                if (state.authStatus.canRetryCleanup) {
                                    TextButton(onClick = model::retryAuthCleanup, enabled = !state.loading,
                                        modifier = Modifier.testTag("retry-credential-cleanup")) {
                                        Text(stringResource(R.string.personal_retry_cleanup))
                                    }
                                }
                            }
                        }
                    } else {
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
                    }
                }
                if (onLanguageSettings != null) item(key = "language") {
                    TextButton(onClick = onLanguageSettings,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("language-settings")) {
                        Text(stringResource(R.string.language_settings))
                    }
                    Text(stringResource(if (Build.VERSION.SDK_INT >= 33) R.string.language_settings_detail else R.string.language_device_detail),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (showStatus) item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.error?.let { error ->
                        Text(stringResource(error), Modifier.testTag("error").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.loading || state.saving) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(if (state.saving) taskCopy.saving else taskCopy.loading), Modifier.testTag("busy").semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.uid != null && (!state.loaded || state.tasksStale) && !state.loading && !state.saving) {
                        TextButton(onClick = model::reload, modifier = Modifier.heightIn(min = 48.dp).testTag("retry")) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                    if (state.tasksStale) {
                        Text(stringResource(R.string.tasks_stale), Modifier.testTag("tasks-stale").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LastConfirmedStatus(state, "last-confirmed")
                    }
                    if (state.confirmed && state.feedback == null && !state.saving && !state.tasksStale) Text(stringResource(taskCopy.confirmed), Modifier.testTag("confirmed"), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (state.uid != null) {
                if (state.taskCapacityFull || state.taskOverflowAtLeast != null) item(key = "task-capacity") {
                    TaskCapacityStatus(state, "task", editing = false)
                }
                if (showSearch) item(key = "task-search") {
                    val searchRequester = remember { FocusRequester() }
                    LaunchedEffect(focusSearch) {
                        if (focusSearch) {
                            searchRequester.requestFocus()
                            keyboard?.show()
                            focusSearch = false
                        }
                    }
                    OutlinedTextField(search, { search = it; retireShownFeedback() }, label = { Text(stringResource(R.string.search)) },
                        modifier = Modifier.fillMaxWidth().focusRequester(searchRequester).testTag("search"), singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { dismissIme() }),
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                val clear = stringResource(R.string.clear_search)
                                IconButton(onClick = { search = ""; searchExpanded = false; focusSearch = false; retireShownFeedback(); dismissIme(); scope.launch { listState.scrollToItem(0) } },
                                    modifier = Modifier.testTag("clear-search").semantics { contentDescription = clear }) { TaskGlyph(Glyph.CLOSE) }
                            }
                        })
                }
                if (tab == "history") {
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.history_window), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = { retireShownFeedback(); model.openHistory(); scope.launch { listState.scrollToItem(0) } },
                                enabled = !state.historyLoading && !state.saving, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("history-retry")) {
                                Text(stringResource(if (state.historySegment > 1 || state.historyChanged || state.historyStale) R.string.history_restart else R.string.refresh))
                            }
                        }
                    }
                    if (state.historyLoading) item(key = "history-loading") {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.history_loading), Modifier.testTag("history-busy").semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    state.historyCutoff?.let { cutoff -> item(key = "history-cutoff") {
                        val acceptedZone = state.historyCutoffZone?.let(ZoneId::of) ?: ZoneId.systemDefault()
                        Text(stringResource(R.string.history_fixed_cutoff, historyLocalLabel(cutoff, acceptedZone) + " · " + acceptedZone.id), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                    if (state.historyStale) item(key = "history-stale") {
                        Text(stringResource(R.string.history_stale), Modifier.testTag("history-stale").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (state.historyError) item(key = "history-error") {
                        Text(stringResource(taskCopy.historyError), Modifier.testTag("history-error").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    }
                    if (state.historyChanged) item(key = "history-changed") {
                        Text(stringResource(R.string.history_changed), Modifier.testTag("history-changed").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error)
                    }
                    state.historyLastConfirmedAt?.let { stamp -> item(key = "history-last-confirmed") {
                        Text(stringResource(if (state.historyStale) R.string.history_last_confirmed else R.string.history_confirmed_at,
                            confirmationLabel(stamp)), Modifier.testTag(if (state.historyStale) "history-last-confirmed" else "history-confirmed-at"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                    if (!state.historyLoaded && !state.historyLoading && state.historyLastConfirmedAt == null) item(key = "history-unavailable") {
                        Text(stringResource(R.string.history_unavailable), Modifier.testTag("history-unavailable"))
                    }
                    val shownHistory = state.historyCutoff?.let { cutoff -> TaskifyViews.historySegment(state.history, state.uid, cutoff, search) }.orEmpty()
                    if (state.historyLoaded || state.historyLastConfirmedAt != null) {
                        item(key = "history-scope") {
                            Text(stringResource(R.string.history_scope, state.historySegment, state.history.size), Modifier.testTag("history-scope").semantics { heading() },
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.history_scope_detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (shownHistory.isEmpty() && state.historyLoaded && !state.historyError && !state.historyStale) item(key = "history-empty-state") {
                            if (state.history.isEmpty() && state.historySegment == 1) EmptyView(R.string.history_empty, "history-empty")
                            else Text(stringResource(R.string.history_segment_no_matches), Modifier.testTag("history-segment-no-matches"))
                        }
                        if (shownHistory.isEmpty() && state.historyStale && state.historyLastConfirmedAt != null) item {
                            Text(stringResource(R.string.history_last_known_empty), Modifier.testTag("history-last-known-empty"))
                        }
                        items(shownHistory, key = { "history-" + it.id }) { row ->
                            Surface(Modifier.fillMaxWidth().testTag("history-" + row.id), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(historyAction(row.action), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                    Text(row.taskText, style = MaterialTheme.typography.bodyMedium)
                                    Text(historyLocalLabel(row.timestamp, state.historyCutoffZone?.let(ZoneId::of) ?: ZoneId.systemDefault()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (state.historyHasMore && !state.historyStale) item(key = "history-more") {
                            TextButton(onClick = { retireShownFeedback(); model.loadOlderHistory() }, enabled = state.canLoadOlderHistory,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("history-more")) {
                                Text(stringResource(if (state.historyLimit == HISTORY_SEGMENT_MAX) R.string.history_older_segment else R.string.history_load_more))
                            }
                        }
                        if (state.historyLoaded && !state.historyLoading && !state.historyStale && !state.historyHasMore) item(key = "history-end") {
                            Text(stringResource(R.string.history_end), Modifier.testTag("history-end"), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val shown = if (kanbanView) kanban?.let { it.pending + it.completed }.orEmpty()
                    else if (calendarView) {
                        if (calendarUndated) calendar?.undated.orEmpty() else calendar?.days.orEmpty().flatMap { it.tasks }
                    } else shownTasks
                    if (!knownTasks && !inlineViews) item(key = "task-view-selector") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { viewsButton() }
                    }
                    if (knownTasks) item(key = "task-count-order") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (calendarView) pluralStringResource(
                                        if (state.tasksStale) R.plurals.calendar_old_count else if (calendarUndated) R.plurals.calendar_no_date_count else R.plurals.calendar_month_count, shown.size, shown.size)
                                    else if (orderView) stringResource(R.string.gravity_order_title)
                                    else pluralStringResource(if (state.tasksStale) R.plurals.stale_result_count else R.plurals.result_count, shown.size, shown.size),
                                    Modifier.testTag("result-count").semantics { heading() },
                                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (featuredTask != null && gravityFocus != null && gravityFocus.overdue > 0 && !state.saving)
                                    Text(pluralStringResource(R.plurals.gravity_overdue_count, gravityFocus.overdue, gravityFocus.overdue),
                                        Modifier.testTag("gravity-overdue-count"), style = MaterialTheme.typography.labelSmall,
                                        color = Color(theme.palette.due))
                            }
                            // At compact width / enlarged text the order
                            // control retains its separate full-size target here.
                            if (!inlineViews) viewsButton()
                        }
                        if (orderView) Text(stringResource(R.string.gravity_order_detail), Modifier.testTag("order-hint"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!calendarView && !kanbanView && tab == "pending" && search.isNotBlank() && !state.tasksStale) Text(stringResource(R.string.order_filter_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (kanbanView) {
                        item(key = "kanban-summary") {
                            Column(Modifier.fillMaxWidth().testTag(if (wideKanban) "kanban-layout-wide" else "kanban-layout-compact"),
                                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.kanban_title), Modifier.testTag("kanban-title").semantics { heading() },
                                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                if (knownTasks && enabled) Text(stringResource(R.string.kanban_move_hint),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (!knownTasks || kanban == null) item(key = "kanban-unavailable") {
                            Text(stringResource(R.string.kanban_unavailable), Modifier.testTag("kanban-unavailable"),
                                style = MaterialTheme.typography.bodyMedium)
                        } else {
                            val emptyLane: @Composable (String) -> Unit = { lane ->
                                Text(stringResource(if (state.tasksStale) R.string.kanban_lane_last_empty
                                    else if (search.isBlank()) R.string.kanban_lane_empty else R.string.kanban_lane_no_matches),
                                    Modifier.fillMaxWidth().padding(vertical = 9.dp).testTag("kanban-empty-$lane"),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (wideKanban) {
                                item(key = "kanban-columns") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Box(Modifier.weight(1f)) { KanbanLaneHeader(false, kanban.pending.size, tab == "pending") }
                                        Box(Modifier.weight(1f)) { KanbanLaneHeader(true, kanban.completed.size, tab == "completed") }
                                    }
                                }
                                // Virtualized pairs keep both real columns aligned and bounded,
                                // rather than composing up to 200 cards in one unbounded item.
                                items(maxOf(1, kanban.pending.size, kanban.completed.size), key = { index -> "kanban-pair:$index" }) { index ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.Top) {
                                        Box(Modifier.weight(1f)) {
                                            val task = kanban.pending.getOrNull(index)
                                            if (task != null) key(task.id, false) { renderTask(task, false, index == 0, index == kanban.pending.lastIndex) }
                                            else if (index == 0) emptyLane("pending")
                                        }
                                        Box(Modifier.weight(1f)) {
                                            val task = kanban.completed.getOrNull(index)
                                            if (task != null) key(task.id, true) { renderTask(task, false, index == 0, index == kanban.completed.lastIndex) }
                                            else if (index == 0) emptyLane("completed")
                                        }
                                    }
                                }
                            } else {
                                val lanes = if (tab == "completed") listOf(true, false) else listOf(false, true)
                                for (completed in lanes) {
                                    val lane = if (completed) "completed" else "pending"
                                    val rows = if (completed) kanban.completed else kanban.pending
                                    item(key = "kanban-lane:$lane") { KanbanLaneHeader(completed, rows.size, completed == (tab == "completed")) }
                                    if (rows.isEmpty()) item(key = "kanban-empty:$lane") { emptyLane(lane) }
                                    itemsIndexed(rows, key = { _, task -> "kanban:$lane:" + task.id }) { index, task ->
                                        renderTask(task, false, index == 0, index == rows.lastIndex)
                                    }
                                }
                            }
                        }
                    } else if (calendarView && calendar != null && calendarRange != null) {
                        item(key = "calendar-controls") {
                            Text(stringResource(R.string.calendar_agenda), Modifier.testTag("calendar-title").semantics { heading() },
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val range = TaskCalendarRange(minOf(calendarRange.min, selectedMonth), maxOf(calendarRange.max, selectedMonth), calendarRange.jumpMonths)
                            TaskCalendarControls(selectedMonth, range, calendarClock.value, calendar.undated.size, calendarUndated, knownTasks,
                                onMonth = { month -> calendarMonth = range.clamp(month).toString(); calendarUndated = false; retireShownFeedback() },
                                onToday = { val now = calendarTime(); calendarClock.value = now; calendarMonth = YearMonth.from(now.today).toString(); calendarUndated = false; retireShownFeedback() },
                                onUndated = { calendarUndated = !calendarUndated; retireShownFeedback() })
                        }
                        if (!knownTasks) item(key = "calendar-unavailable") {
                            Text(stringResource(R.string.calendar_unavailable), Modifier.testTag("calendar-unavailable"), style = MaterialTheme.typography.bodyMedium)
                        } else if (calendarUndated) {
                            item(key = "calendar-undated-heading") { Text(stringResource(R.string.calendar_undated_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium) }
                            if (calendar.undated.isEmpty()) item(key = "calendar-empty") {
                                Text(stringResource(if (state.tasksStale) R.string.calendar_last_undated_empty else R.string.calendar_undated_empty), Modifier.testTag("calendar-empty"))
                            }
                            itemsIndexed(calendar.undated, key = { _, task -> "task:" + task.id }) { index, task -> renderTask(task, false, index == 0, index == calendar.undated.lastIndex) }
                        } else {
                            if (calendar.days.isEmpty()) item(key = "calendar-empty") {
                                Text(stringResource(if (state.tasksStale) R.string.calendar_last_month_empty else if (search.isNotBlank()) R.string.calendar_month_no_matches else R.string.calendar_month_empty), Modifier.testTag("calendar-empty"))
                            }
                            for (day in calendar.days) {
                                item(key = "calendar-day:" + day.date) {
                                    Text(calendarDayLabel(day.date, locale), Modifier.testTag("calendar-day-" + day.date).semantics { heading() },
                                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                itemsIndexed(day.tasks, key = { _, task -> "task:" + task.id }) { index, task -> renderTask(task, false, index == 0, index == day.tasks.lastIndex) }
                            }
                        }
                    } else {
                    if (featuredTask != null) item(key = "task:" + featuredTask.id) { renderTask(featuredTask, true, true, true) }
                    else if (showFocus && gravityFocus != null) item(key = "gravity-summary") {
                        GravitySummary(if (gravityFocus.overdue > 0)
                            pluralStringResource(R.plurals.gravity_overdue_count, gravityFocus.overdue, gravityFocus.overdue)
                            else stringResource(R.string.gravity_no_due), theme)
                    }
                    if (state.tasksStale && state.lastConfirmedAt != null && shown.isEmpty()) item(key = "last-known-empty") {
                        Text(stringResource(if (search.isBlank()) R.string.last_confirmed_empty else R.string.last_confirmed_no_matches),
                            Modifier.testTag("last-known-empty"), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (state.loaded && !state.loading && !state.tasksStale && shown.isEmpty()) item { EmptyView(if (search.isBlank()) R.string.empty else R.string.no_matches, "empty") }
                    itemsIndexed(displayedRows, key = { _, task -> "task:" + task.id }) { index, task ->
                        Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null,
                            placementSpec = tween(GravityMotion.ACCENT_MS, easing = FastOutSlowInEasing))) { renderTask(task, false, index == 0, index == displayedRows.lastIndex) }
                    }
                    }

                }
            }
        }
    }

    if (editorOpen && state.uid != null) {
        // A pending or uncertain save must be reconciled before the sheet can be dismissed.
        val blockDismiss = state.saving || (submitted && !state.loaded && (editId != null || consumedCreateRefusal == state.createRefusedReset))
        val dirty = draft != originalText || date != originalDate
        TaskEditor(
            editing = editId != null, draft = draft, date = date, zone = ZoneId.of(editorZoneId), enabled = enabled && (editId != null || state.canCreate), blockDismiss = blockDismiss, dirty = dirty,
            state = state, onDraft = { if (it.length <= 500) draft = it }, onDate = { date = it },
            onDismiss = { if (!blockDismiss) closeEditor() }, onRetry = model::reload,
            onSave = {
                val id = editId
                performTaskAction {
                    submitted = if (id == null) model.create(draft, date, ZoneId.of(editorZoneId))
                        else model.edit(id, draft, date, originalDate, ZoneId.of(editorZoneId))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskEditor(
    editing: Boolean, draft: String, date: String, zone: ZoneId, enabled: Boolean, blockDismiss: Boolean, dirty: Boolean, state: TaskifyUiState,
    onDraft: (String) -> Unit, onDate: (String) -> Unit, onDismiss: () -> Unit, onRetry: () -> Unit, onSave: () -> Unit,
) {
    // A dirty draft can only be discarded through its explicit Cancel button, not the scrim or swipe.
    val blocked by rememberUpdatedState(blockDismiss || dirty)
    var explicitDismiss by remember { mutableStateOf(false) }
    var pickerStage by rememberSaveable { mutableStateOf<String?>(null) }
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { it != SheetValue.Hidden || explicitDismiss || !blocked })
    ModalBottomSheet(onDismissRequest = { if (!blockDismiss && !dirty) onDismiss() }, sheetState = sheetState, sheetGesturesEnabled = !blockDismiss && !dirty,
        containerColor = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val requester = remember { FocusRequester() }
        val closeScope = rememberCoroutineScope()
        fun hideKeyboard() { focus.clearFocus(); keyboard?.hide() }
        LaunchedEffect(Unit) {
            snapshotFlow { sheetState.currentValue }.first { it == SheetValue.Expanded }
            if (enabled && !explicitDismiss && pickerStage == null) { requester.requestFocus(); keyboard?.show() }
        }
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp)
            .testTag("editor-sheet"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().then(if (imeVisible) Modifier.testTag("editor-ime-visible") else Modifier),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(if (editing) R.string.edit_label else R.string.draft_label), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                val cancel = stringResource(R.string.cancel)
                IconButton(onClick = {
                    if (!blockDismiss && !explicitDismiss) {
                        explicitDismiss = true
                        hideKeyboard()
                        closeScope.launch {
                            // Dismiss the actual modal/IME before returning control to the home.
                            // Rotation during this animation retains the saved, unsent draft.
                            sheetState.hide()
                            hideKeyboard()
                            onDismiss()
                        }
                    }
                }, enabled = !blockDismiss && !explicitDismiss,
                    modifier = Modifier.size(48.dp).testTag("cancel-editor").semantics { contentDescription = cancel }) { TaskGlyph(Glyph.CLOSE) }
            }
            OutlinedTextField(draft, onDraft, label = { Text(stringResource(R.string.editor_task_label)) }, modifier = Modifier.fillMaxWidth().focusRequester(requester).testTag("draft"),
                enabled = !blockDismiss && !explicitDismiss && !state.loading, isError = state.error == R.string.validation_error, minLines = 1, maxLines = 4)
            TaskDueControl(
                date = date, zone = zone, enabled = !blockDismiss && !explicitDismiss && !state.loading,
                stage = pickerStage, onStage = { pickerStage = it }, onOpen = ::hideKeyboard, onDate = onDate,
            )
            TaskCapacityStatus(state, "editor", editing)
            state.error?.let {
                Text(stringResource(it), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("editor-error").semantics { liveRegion = LiveRegionMode.Polite })
            }
            if ((!state.loaded || state.tasksStale) && !state.loading && !state.saving) {
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-retry")) { Text(stringResource(R.string.retry)) }
            }
            if (state.tasksStale) {
                Text(stringResource(R.string.tasks_stale), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("editor-stale").semantics { liveRegion = LiveRegionMode.Polite })
                LastConfirmedStatus(state, "editor-last-confirmed")
            }
            if (state.saving || state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            val saveSource = remember { MutableInteractionSource() }
            val saveScale = GravityMotion.pressed(saveSource, contraction = 0.97f)
            Button(onClick = { hideKeyboard(); onSave() }, enabled = enabled && !explicitDismiss && pickerStage == null,
                interactionSource = saveSource, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save")) {
                Text(stringResource(if (editing) R.string.save_edit else R.string.add),
                    Modifier.graphicsLayer { scaleX = saveScale.value; scaleY = saveScale.value })
            }
        }
    }
}

@Composable
private fun confirmationLabel(confirmed: Instant) = confirmed.atZone(ZoneId.systemDefault()).format(
    DateTimeFormatter.ofPattern("d MMM uuuu · HH:mm:ss z", taskUiLocale()))

@Composable
private fun relativeDueSummary(input: String, now: Instant): String = when (TaskDatePolicy.relativeDay(input, now)) {
    RelativeDueDay.TODAY -> stringResource(R.string.relative_today, TaskDatePolicy.clockLabel(input))
    RelativeDueDay.TOMORROW -> stringResource(R.string.relative_tomorrow, TaskDatePolicy.clockLabel(input))
    RelativeDueDay.OTHER -> TaskDatePolicy.summarize(input, taskUiLocale())
}

@Composable
private fun CapacityWebLink(tag: String) {
    val uri = LocalUriHandler.current
    TextButton(onClick = { runCatching { uri.openUri("https://codeoverdose.es/Tasks/") } },
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
        Text(stringResource(R.string.capacity_web))
    }
}

@Composable
private fun TaskCapacityStatus(state: TaskifyUiState, prefix: String, editing: Boolean) {
    val lowerBound = state.taskOverflowAtLeast
    if (lowerBound != null) {
        Text(pluralStringResource(R.plurals.task_capacity_overflow, lowerBound, lowerBound, es.codeoverdose.taskify.demo.MAX_DEMO_TASKS),
            Modifier.testTag(prefix + "-capacity-overflow").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        CapacityWebLink(prefix + "-capacity-web")
    } else if (state.taskCapacityFull && !editing) {
        Text(pluralStringResource(R.plurals.task_capacity_full, es.codeoverdose.taskify.demo.MAX_DEMO_TASKS, es.codeoverdose.taskify.demo.MAX_DEMO_TASKS),
            Modifier.testTag(prefix + "-capacity-full").semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LastConfirmedStatus(state: TaskifyUiState, tag: String) {
    state.lastConfirmedAt?.let { confirmed ->
        val stamp = confirmationLabel(confirmed)
        Text(stringResource(R.string.last_confirmed_at, stamp), Modifier.testTag(tag),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyView(label: Int, tag: String) {
    Surface(Modifier.fillMaxWidth().testTag(tag), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface) {
        Text(stringResource(label), Modifier.padding(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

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


private fun personalAuthMessage(status: ClientAuthStatus): Int? = when (status.phase) {
    ClientAuthPhase.SELECTING -> R.string.personal_choosing
    ClientAuthPhase.EXCHANGING -> R.string.personal_confirming
    ClientAuthPhase.WAITING -> R.string.personal_waiting
    ClientAuthPhase.CLEARING -> R.string.personal_clearing
    ClientAuthPhase.SIGNED_IN -> R.string.personal_other_session
    ClientAuthPhase.CLEANUP_FAILED -> when (status.issue) {
        ClientAuthIssue.LOCAL_SIGN_OUT_FAILED -> R.string.personal_local_signout_failed
        ClientAuthIssue.PROCESS_UNAVAILABLE -> R.string.personal_restart_required
        else -> R.string.personal_clear_failed
    }
    ClientAuthPhase.READY -> when (status.issue) {
        null -> null
        ClientAuthIssue.CANCELLED -> R.string.personal_cancelled
        ClientAuthIssue.NO_CREDENTIAL -> R.string.personal_no_account
        ClientAuthIssue.PROVIDER_UNAVAILABLE -> R.string.personal_provider_unavailable
        ClientAuthIssue.WRONG_ACCOUNT -> R.string.personal_wrong_account
        ClientAuthIssue.AUTH_DEADLINE -> R.string.personal_auth_deadline
        ClientAuthIssue.PROCESS_UNAVAILABLE -> R.string.personal_restart_required
        else -> R.string.personal_auth_error
    }
}
