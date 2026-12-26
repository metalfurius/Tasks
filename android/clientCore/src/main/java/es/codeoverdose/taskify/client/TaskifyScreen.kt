package es.codeoverdose.taskify.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.flow.first
import java.time.Duration
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun TaskifyApp(model: TaskifyViewModel, reminders: ClientReminderUi? = null, onThemeMode: (Boolean) -> Unit = {}) {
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
            TaskifyTasks(state, model, theme, touchFeedback, touchRevision, reminders,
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
            Glyph.MORE -> for (y in listOf(0.23f, 0.5f, 0.77f)) drawCircle(color, w * 0.075f, Offset(w * 0.5f, w * y))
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
    touchFeedback: Boolean, touchRevision: LongState, reminders: ClientReminderUi?, onTouchFeedback: (Boolean) -> Unit, onTheme: (TaskTheme) -> Unit) {
    val profile = model.profile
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
    var lastTaskTab by rememberSaveable { mutableStateOf("pending") }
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
    var accountMenu by remember { mutableStateOf(false) }
    var reminderDialog by rememberSaveable { mutableStateOf(false) }
    var themeDialog by rememberSaveable { mutableStateOf(false) }
    var consumedFormReset by rememberSaveable { mutableLongStateOf(0L) }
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
        editorZoneId = ZoneId.systemDefault().id
        editId = task?.id; draft = task?.text.orEmpty(); date = task?.let { dateText(it, ZoneId.of(editorZoneId)) }.orEmpty()
        originalDate = date; originalText = draft; submitted = false; editorOpen = true
    }

    fun selectTab(next: String) {
        hapticArm = null
        dismissIme(); retireShownFeedback()
        if (next != "history") lastTaskTab = next
        tab = next
        scope.launch { listState.scrollToItem(0) }
    }

    LaunchedEffect(state.uid, tab) {
        if (state.uid != null && tab == "history") model.openHistory() else model.closeHistory()
    }
    LaunchedEffect(state.formReset) {
        if (consumedFormReset != state.formReset) {
            closeEditor()
            consumedFormReset = state.formReset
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
    val currentProjection = state.uid != null && enabled && state.error == null
    val showFocus = currentProjection && tab == "pending" && !showSearch
    val focusEntrance = GravityMotion.accent(state.uid to state.sessionLease, visible = showFocus)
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
    var focusTarget by remember { mutableStateOf<String?>(null) }
    val taskHeaderItems = (if (showStatus) 1 else 0) + (if (gravityFocus != null) 1 else 0) +
        (if (tab != "history") 1 else 0) + (if (showSearch) 1 else 0) + (if (state.loaded) 1 else 0)
    LaunchedEffect(focusTarget, gravityFocus?.next?.id, shownTasks, taskHeaderItems, tab, search) {
        val id = focusTarget ?: return@LaunchedEffect
        val index = shownTasks.indexOfFirst { it.id == id }
        if (showFocus && gravityFocus?.next?.id == id && index >= 0) {
            // Use the existing stable canonical row, not a second task control or
            // modified manual ordering. A concurrent projection change cancels this effect.
            listState.scrollToItem(taskHeaderItems + index)
        }
        focusTarget = null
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

    val selectedDelete = state.tasks.singleOrNull { it.id == deleteId }
    if (selectedDelete != null) AlertDialog(
        onDismissRequest = { if (!state.saving) deleteId = null },
        title = { Text(stringResource(taskCopy.deleteTitle)) },
        text = { Text(stringResource(taskCopy.deleteDetail)) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { performTaskAction { model.delete(selectedDelete.id) } }, modifier = Modifier.testTag("confirm-delete")) {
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
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("visual-theme-" + theme.id),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
          // M3 TopAppBar otherwise tweens its container when the palette changes,
          // briefly placing new-theme text on the previous theme's background.
          Column(Modifier.background(MaterialTheme.colorScheme.background)) {
            TopAppBar(
                modifier = Modifier.testTag("gravity-header-region"),
                expandedHeight = maxOf(64.dp, ((if (expandedHeader) 82 else 58) * fontScale).dp),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                      GravityMark()
                      Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.title), style = MaterialTheme.typography.headlineSmall.copy(letterSpacing = (-0.6).sp, fontFeatureSettings = "tnum,zero"),
                            fontWeight = FontWeight.ExtraBold, modifier = Modifier.testTag("app-header").semantics { heading() }, maxLines = 1)
                        Text(
                            when {
                                profile == ClientProfile.PERSONAL_CONFIGURATION_INVALID -> stringResource(R.string.personal_invalid_badge)
                                profile.fixture -> stringResource(R.string.personal_fixture_badge)
                                profile.personal && state.uid == null -> stringResource(R.string.personal_ready_badge)
                                profile.personal -> stringResource(R.string.personal_account_badge)
                                !profile.configured -> stringResource(R.string.candidate_subtitle)
                                state.uid == null -> stringResource(R.string.subtitle)
                                else -> stringResource(R.string.account_badge, state.account ?: "?")
                            },
                            modifier = Modifier.testTag(if (state.uid != null) "account" else "profile-badge"),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall,
                            maxLines = if (expandedHeader) 3 else 1, overflow = TextOverflow.Ellipsis,
                        )
                      }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                actions = {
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
                        ) { TaskGlyph(Glyph.SEARCH, if (search.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }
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
                                DropdownMenuItem(text = { Text(stringResource(R.string.sign_out)) }, onClick = { accountMenu = false; model.signOut() },
                                    modifier = Modifier.testTag("sign-out"))
                            }
                        }
                    }
                },
            )
            val displayedFeedback = visibleFeedback
            if (eligibleFeedback && displayedFeedback != null && displayedFeedback == feedback && displayedFeedback.lease == state.sessionLease) {
                // Only an applied eligible strip consumes the receipt, not an effect that merely
                // scheduled a presentation before another stale/current-state transition.
                SideEffect {
                    if (consumedFeedback < displayedFeedback.operationId) {
                        // Consume first, even when opted out, backgrounded or the
                        // lease/receipt changed before this frame. Never replay on return.
                        consumedFeedback = displayedFeedback.operationId
                        val armed = hapticArm
                        hapticArm = null
                        if (touchAllowed() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                            armed != null && armed.preferenceRevision == touchRevision.longValue &&
                            runCatching { model.currentFeedback(displayedFeedback, armed.marker) }.getOrDefault(false)) {
                            // Standard action feedback follows Android's touch setting.
                            // A missing motor or platform error is not a task error.
                            runCatching { haptic.performHapticFeedback(HapticFeedbackType.Confirm) }
                        }
                    }
                }
                Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).testTag("personality-feedback")
                    .semantics { liveRegion = LiveRegionMode.Polite }, shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GravityReceiptMark(displayedFeedback, Color(theme.palette.success))
                        Text(stringResource(displayedFeedback.kind.message), Modifier.weight(1f).padding(vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium, color = Color(theme.palette.success))
                        val dismiss = stringResource(R.string.dismiss_feedback)
                        IconButton(onClick = { retireShownFeedback() }, modifier = Modifier.semantics { contentDescription = dismiss }) {
                            TaskGlyph(Glyph.CLOSE, MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
            }
          }
        },
        bottomBar = {
            if (state.uid != null) GravityDock(
                history = tab == "history", canNavigate = !state.saving, canAdd = enabled,
                onTasks = { selectTab(lastTaskTab) },
                onAdd = { if (tab != "pending") selectTab("pending"); openEditor() },
                onHistory = { selectTab("history") },
            )
        },
     ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding().testTag("firebase-list"), state = listState,
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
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
            }

            if (showStatus) item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.error?.let { error ->
                        Text(stringResource(error), Modifier.testTag("error").semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                        if (state.uid != null && !state.loaded) TextButton(onClick = model::reload, modifier = Modifier.testTag("retry")) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                    if (state.loading || state.saving) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(if (state.saving) taskCopy.saving else taskCopy.loading), Modifier.testTag("busy").semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.tasksStale) Text(stringResource(R.string.tasks_stale), Modifier.testTag("tasks-stale").semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (state.confirmed && state.feedback == null && !state.saving && !state.tasksStale) Text(stringResource(taskCopy.confirmed), Modifier.testTag("confirmed"), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (state.uid != null) {
                gravityFocus?.let { projection ->
                    item(key = "gravity-focus-card") {
                        GravityFocusCard(projection, projection.next?.let { TaskDatePolicy.summarize(dateText(it)) },
                            state.tasks.count { it.userId == state.uid && !it.completed }, theme, focusEntrance,
                            onOpen = { id ->
                                val current = model.state.value
                                if (current.uid == state.uid && current.sessionLease == state.sessionLease &&
                                    current.loaded && !current.loading && !current.saving && !current.tasksStale && current.error == null &&
                                    TaskifyViews.gravityFocus(current.tasks, checkNotNull(current.uid), Instant.now()).next?.id == id) {
                                    focusTarget = id
                                }
                            })
                    }
                }
                if (tab != "history") item(key = "task-filter") {
                    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((name, label) in listOf("pending" to R.string.pending, "completed" to R.string.completed)) {
                            GravityFilter(stringResource(label), tag = name, selected = tab == name,
                                enabled = !state.saving, modifier = Modifier.weight(1f), onClick = { selectTab(name) })
                        }
                    }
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
                            TextButton(onClick = { retireShownFeedback(); model.openHistory() }, enabled = !state.historyLoading, modifier = Modifier.heightIn(min = 48.dp).testTag("history-retry")) {
                                Text(stringResource(R.string.refresh))
                            }
                        }
                        if (state.historyLoading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(stringResource(R.string.history_loading), Modifier.testTag("history-busy").semantics { liveRegion = LiveRegionMode.Polite })
                        }
                        if (state.historyStale) Text(stringResource(R.string.history_stale), Modifier.testTag("history-stale").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (state.historyError) Text(stringResource(taskCopy.historyError), Modifier.testTag("history-error").semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error)
                    }
                    val shownHistory = TaskifyViews.history(state.history, state.uid, TaskifyViews.cutoff(), search)
                    if (state.historyLoaded && !state.historyError) {
                        if (shownHistory.isEmpty() && !state.historyStale) item { EmptyView(if (search.isBlank()) R.string.history_empty else R.string.no_matches, "history-empty") }
                        items(shownHistory, key = { "history-" + it.id }) { row ->
                            Surface(Modifier.fillMaxWidth().testTag("history-" + row.id), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(historyAction(row.action), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                    Text(row.taskText, style = MaterialTheme.typography.bodyMedium)
                                    Text(formatInstant(row.timestamp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                } else {
                    val shown = shownTasks
                    val orderView = tab == "pending" && search.isBlank() && state.loaded && !state.tasksStale
                    val displayedIds = shown.map { it.id }
                    if (state.loaded) item {
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(pluralStringResource(if (state.tasksStale) R.plurals.stale_result_count else R.plurals.result_count, shown.size, shown.size),
                                Modifier.weight(1f).testTag("result-count").semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (orderView && shown.size > 1) Text(stringResource(R.string.order_hint), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("order-hint"))
                        }
                        if (gravityFocus != null) {
                            Text(stringResource(R.string.personality_welcome), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("personality-welcome"),
                                maxLines = if (fontScale >= 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (tab == "pending" && search.isNotBlank() && !state.tasksStale) Text(stringResource(R.string.order_filter_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (state.loaded && !state.loading && !state.tasksStale && shown.isEmpty()) item { EmptyView(if (search.isBlank()) R.string.empty else R.string.no_matches, "empty") }
                    itemsIndexed(shown, key = { _, task -> task.id }) { index, task ->
                        var menuOpen by remember { mutableStateOf(false) }
                        // Snapshot the full visible order when the user opens its action menu.
                        // The VM checks it again at execution even if a remote update arrives meanwhile.
                        var menuOrder by remember { mutableStateOf<List<TaskRecord>>(emptyList()) }
                        var menuIds by remember { mutableStateOf<List<String>>(emptyList()) }
                        var menuSearch by remember { mutableStateOf("") }
                        var menuIndex by remember { mutableIntStateOf(-1) }
                        Surface(
                            Modifier.fillMaxWidth().animateItem(fadeInSpec = null, fadeOutSpec = null,
                                placementSpec = tween(GravityMotion.ACCENT_MS, easing = FastOutSlowInEasing)).testTag("task-" + task.id),
                            shape = RoundedCornerShape(
                                topStart = if (index == 0) 16.dp else 5.dp, topEnd = if (index == 0) 16.dp else 5.dp,
                                bottomStart = if (index == shown.lastIndex) 16.dp else 5.dp,
                                bottomEnd = if (index == shown.lastIndex) 16.dp else 5.dp,
                            ), color = MaterialTheme.colorScheme.surface,
                        ) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                val label = stringResource(if (task.completed) R.string.reopen_task else R.string.complete_task, task.text)
                                // Reset only M3's visual color animation on a palette
                                // switch, not the task, checked state, row/menu or action.
                                key(theme.id) {
                                    Checkbox(task.completed, { dismissIme(); retireShownFeedback(); performTaskAction { model.setCompleted(task.id, it) } }, enabled = enabled,
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = label })
                                }
                                val editAction = stringResource(R.string.edit)
                                Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = enabled, onClickLabel = editAction, onClick = { openEditor(task) })
                                    .padding(vertical = 4.dp, horizontal = 2.dp)) {
                                    Text(task.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        textDecoration = if (task.completed) TextDecoration.LineThrough else null)
                                    if (task.dueDate != null) Text(TaskDatePolicy.summarize(dateText(task)),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = if (task.completed) MaterialTheme.colorScheme.onSurfaceVariant else Color(theme.palette.due),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box {
                                    val menuLabel = stringResource(R.string.task_actions, task.text)
                                    IconButton(
                                        onClick = {
                                            dismissIme(); retireShownFeedback(); menuOrder = state.tasks; menuIds = displayedIds; menuSearch = search; menuIndex = index; menuOpen = true
                                        },
                                        enabled = enabled, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("task-menu-" + task.id)
                                            .semantics { contentDescription = menuLabel },
                                    ) { TaskGlyph(Glyph.MORE, if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)) }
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
                                            onClick = { menuOpen = false; deleteId = task.id }, enabled = enabled, modifier = Modifier.testTag("delete-" + task.id))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (editorOpen && state.uid != null) {
        // A pending or uncertain save must be reconciled before the sheet can be dismissed.
        val blockDismiss = state.saving || (submitted && !state.loaded)
        val dirty = draft != originalText || date != originalDate
        TaskEditor(
            editing = editId != null, draft = draft, date = date, zone = ZoneId.of(editorZoneId), enabled = enabled, blockDismiss = blockDismiss, dirty = dirty,
            state = state, onDraft = { if (it.length <= 500) draft = it }, onDate = { date = it },
            onDismiss = { if (!blockDismiss) closeEditor() }, onRetry = model::reload,
            onSave = {
                submitted = true
                val id = editId
                performTaskAction {
                    if (id == null) model.create(draft, date, ZoneId.of(editorZoneId)) else model.edit(id, draft, date, originalDate, ZoneId.of(editorZoneId))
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
                    modifier = Modifier.testTag("cancel-editor").semantics { contentDescription = cancel }) { TaskGlyph(Glyph.CLOSE) }
            }
            OutlinedTextField(draft, onDraft, label = { Text(stringResource(R.string.editor_task_label)) }, modifier = Modifier.fillMaxWidth().focusRequester(requester).testTag("draft"),
                enabled = !blockDismiss && !explicitDismiss && !state.loading, isError = state.error == R.string.validation_error, minLines = 1, maxLines = 4)
            TaskDueControl(
                date = date, zone = zone, enabled = !blockDismiss && !explicitDismiss && !state.loading,
                stage = pickerStage, onStage = { pickerStage = it }, onOpen = ::hideKeyboard, onDate = onDate,
            )
            state.error?.let {
                Text(stringResource(it), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("editor-error").semantics { liveRegion = LiveRegionMode.Polite })
                if (!state.loaded && !state.loading) TextButton(onClick = onRetry, modifier = Modifier.testTag("editor-retry")) { Text(stringResource(R.string.retry)) }
            }
            if (state.tasksStale) Text(stringResource(R.string.tasks_stale), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("editor-stale").semantics { liveRegion = LiveRegionMode.Polite })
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
