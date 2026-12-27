package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.platform.taskLocaleContext
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Actual shared native UI at 320dp and 150% font scale, with a local synthetic
 * owner and a literal task/history fixture. No sign-in, real data or external writes. */
@OptIn(ExperimentalTestApi::class, ExperimentalMaterial3Api::class)
class PersonalLocaleJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-locale-owner", PERSONAL_GOOGLE_KEY, 1)
    private val literal = "A+B <b>literal</b> 🐙"
    private val literalDone = "Hecha Ω"
    private val literalHistory = "Historial <script>literal</script> 🐙"

    private data class Copy(
        val tag: String, val languageTag: String, val pending: String, val completed: String,
        val history: String, val account: String, val search: String, val views: String,
        val list: String, val calendar: String, val board: String, val complete: String,
        val delete: String, val deleteTitle: String, val deleteDetail: String, val cancel: String,
        val edited: String, val today: String, val tomorrow: String, val count: String,
        val chooseDate: String, val chooseTime: String, val saveEdit: String, val add: String, val invalid: String,
    )
    private val spanish = Copy("es", "es-ES", "Pendientes", "Completadas", "Historial",
        "Menú de cuenta", "Buscar tareas o actividad", "Vistas", "Lista", "Calendario", "Tablero",
        "Completar: ", "Eliminar", "¿Eliminar esta tarea sintética?",
        "Se eliminará solo de esta prueba local. No afecta a ninguna tarea real.", "Cancelar",
        "Tarea editada", "Hoy,", "Mañana,", "2 tareas",
        "Elegir fecha", "Elegir hora", "Guardar cambios", "Añadir tarea",
        "Escribe entre 3 y 500 caracteres y una fecha válida entre hoy y un año.")
    private val english = Copy("en", "en-US", "Pending", "Completed", "History",
        "Account menu", "Search tasks or activity", "Views", "List", "Calendar", "Board",
        "Complete: ", "Delete", "Delete this synthetic task?",
        "It will be deleted only from this local test. No real tasks are affected.", "Cancel",
        "Task edited", "Today,", "Tomorrow,", "2 tasks",
        "Choose date", "Choose time", "Save changes", "Add task",
        "Enter 3 to 500 characters and a valid date between today and one year from now.")
    private val french = Copy("fr", "fr-FR", "À faire", "Terminées", "Historique",
        "Menu du compte", "Rechercher des tâches ou de l’activité", "Vues", "Liste", "Calendrier", "Tableau",
        "Terminer : ", "Supprimer", "Supprimer cette tâche synthétique ?",
        "Elle sera supprimée uniquement de ce test local. Aucune tâche réelle n’est affectée.", "Annuler",
        "Tâche modifiée", "Aujourd’hui,", "Demain,", "2 tâches",
        "Choisir la date", "Choisir l’heure", "Enregistrer", "Ajouter une tâche",
        "Saisissez entre 3 et 500 caractères et une date valide entre aujourd’hui et dans un an.")

    private class Session(private var identity: ClientIdentity?) : ClientSession {
        private val observers = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers += changed; changed(identity)
            return ClientSubscription { observers.remove(changed) }
        }
        override fun authStatus() = ClientAuthStatus(if (identity == null) ClientAuthPhase.READY else ClientAuthPhase.SIGNED_IN)
        override suspend fun login(key: String): ClientIdentity = error("No external login")
        override fun signOut(expected: ClientIdentity) {
            if (identity == expected) { identity = null; observers.toList().forEach { it(null) } }
        }
    }

    private class Rows(private val identity: ClientIdentity, val records: List<TaskRecord>,
        val activity: HistoryRecord) : ClientTaskRepository {
        var writes = 0
            private set
        private fun admit(ticket: SessionTicket) = check(ticket.uid == identity.uid && ticket.lease == identity.lease)
        private fun mutation(): Nothing { writes++; error("A language change or canceled dialog cannot write") }
        override fun hasRecovery(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override fun recover(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> { admit(ticket); return records.toList() }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); return ClientSubscription {}
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            admit(ticket); return listOf(activity)
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); return ClientSubscription {}
        }
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
            admit(ticket); require(after == null && validHistorySegmentLimit(limit))
            return HistorySegment(listOf(activity), false, null)
        }
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); require(after == null && validHistorySegmentLimit(limit))
            changed(HistorySegment(listOf(activity), false, null), null, false)
            return ClientSubscription {}
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = mutation()
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) = mutation()
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) = mutation()
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = mutation()
        override suspend fun delete(ticket: SessionTicket, id: String) = mutation()
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun scroll(tag: String): SemanticsNodeInteraction {
        var previous: Pair<Rect, Rect>? = null
        compose.waitUntil(20_000) {
            try {
                node("firebase-list").performScrollToNode(hasTestTag(tag))
                compose.waitForIdle()
                val viewport = node("firebase-list").fetchSemanticsNode().boundsInRoot
                val current = node(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val stable = previous == (viewport to current)
                previous = viewport to current
                stable
            } catch (_: AssertionError) { previous = null; false }
        }
        return node(tag).assertIsDisplayed()
    }
    private fun target(n: SemanticsNodeInteraction, density: Float) {
        val bounds = n.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Full 48dp target: " + bounds, bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1)
    }
    private fun chooseView(copy: Copy, tag: String, label: String, density: Float) {
        val views = scroll("view-mode").assertTextEquals(copy.views)
        target(views, density)
        views.performClick()
        val choice = node(tag).assertTextEquals(label).assertIsDisplayed()
        target(choice, density)
        choice.performClick()
    }
    private fun evidence() = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
    private fun capture(name: String, target: SemanticsNodeInteraction = compose.onRoot()) {
        compose.waitForIdle()
        val bitmap = target.captureToImage().asAndroidBitmap()
        File(evidence(), name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    @Test fun languageSwitchesKeepTheSameTasksWithRealTranslatedSemanticControls() {
        val zone = ZoneId.systemDefault()
        val dueDay = LocalDate.now(zone).plusDays(1)
        val dueInstant = dueDay.atTime(12, 0).atZone(zone).toInstant()
        val stamp = TaskInstant.now()
        val due = TaskInstant(dueInstant.epochSecond, 123456789)
        val records = listOf(
            TaskRecord("locale-pending", literal, false, owner.uid, 1.0, stamp, due),
            TaskRecord("locale-completed", literalDone, true, owner.uid, 2.0, stamp, null),
        )
        val history = HistoryRecord("locale-history", owner.uid, "Task edited", literalHistory, stamp)
        val rows = Rows(owner, records, history)
        val session = Session(owner)
        val store = ViewModelStore()
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider.create(store, viewModelFactory { initializer {
                TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold backend") }
            } })[TaskifyViewModel::class]
        }
        val original = TaskThemePreferences.read(context)
        val requested = mutableStateOf(spanish.languageTag)
        var density = 1f
        TaskThemePreferences.write(context, TaskTheme.DARK)
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f) then
                    DeviceConfigurationOverride.Locales(LocaleList(requested.value))) {
                    val actual = LocalDensity.current.density
                    SideEffect { density = actual }
                    TaskifyApp(vm, calendarTime = { TaskCalendarClock(dueInstant, zone) }, localeContextFactory = ::taskLocaleContext)
                }
            }
            compose.waitUntil(20_000) {
                vm.state.value.loaded && !vm.state.value.tasksStale && !vm.state.value.loading && !vm.state.value.saving
            }
            val accepted = vm.state.value.tasks.toList()
            val lease = vm.state.value.sessionLease
            for ((index, copy) in listOf(spanish, english, french, spanish.copy(tag = "fallback", languageTag = "de-DE")).withIndex()) {
                compose.runOnIdle { requested.value = copy.languageTag }
                compose.waitUntil(20_000) {
                    compose.onAllNodes(hasTestTag("pending") and hasContentDescription(copy.pending)).fetchSemanticsNodes().isNotEmpty()
                }
                target(node("pending").assertContentDescriptionEquals(copy.pending), density)
                target(node("completed").assertContentDescriptionEquals(copy.completed), density)
                target(node("history").assertContentDescriptionEquals(copy.history), density)
                target(node("account-menu").assertContentDescriptionEquals(copy.account), density)
                target(node("toggle-search").assertContentDescriptionEquals(copy.search), density)
                target(node("add-task").assertIsEnabled(), density)
                if (index != 0) {
                    scroll("kanban-title").assertTextEquals(copy.board)
                    chooseView(copy, "view-list", copy.list, density)
                }
                scroll("gravity-focus")
                compose.onNodeWithTag("gravity-focus-date", useUnmergedTree = true).assertIsDisplayed().assertTextContains(
                    if (dueDay == LocalDate.now(zone)) copy.today else copy.tomorrow, substring = true)
                compose.onNodeWithTag("gravity-focus-title", useUnmergedTree = true).assertTextEquals(literal).assertIsDisplayed()

                chooseView(copy, "view-calendar", copy.calendar, density)
                val displayLocale = Locale.forLanguageTag(if (copy.tag == "fallback") "es-ES" else copy.languageTag)
                target(scroll("calendar-month").assertTextEquals(
                    dueDay.month.getDisplayName(TextStyle.FULL_STANDALONE, displayLocale) + " " + dueDay.year), density)
                scroll("calendar-day-$dueDay").assertTextEquals(
                    dueDay.dayOfWeek.getDisplayName(TextStyle.FULL, displayLocale) + " " + dueDay.dayOfMonth)
                scroll("task-locale-pending")
                compose.onNodeWithText(literal).assertIsDisplayed()

                node("history").performClick()
                compose.waitUntil(20_000) {
                    vm.state.value.historyLoaded && !vm.state.value.historyStale && !vm.state.value.historyLoading
                }
                scroll("history-locale-history")
                compose.onNodeWithText(copy.edited).assertIsDisplayed()
                compose.onNodeWithText(literalHistory).assertIsDisplayed()
                assertEquals(history, vm.state.value.history.single())

                node("pending").performClick()
                chooseView(copy, "view-kanban", "Kanban", density)
                scroll("result-count").assertTextEquals(copy.count)
                scroll("kanban-title").assertTextEquals(copy.board)
                if (copy.tag != "fallback") capture("locale-${copy.tag}-320.png")
                scroll("kanban-card-pending-locale-pending")
                compose.onNodeWithText(literal).assertIsDisplayed()
                target(compose.onNodeWithContentDescription(copy.complete + literal).assertIsEnabled(), density)
                target(node("task-menu-locale-pending"), density)
                node("task-menu-locale-pending").performClick()
                node("delete-locale-pending").assertTextEquals(copy.delete).assertIsDisplayed().performClick()
                compose.onNodeWithText(copy.deleteTitle).assertIsDisplayed()
                compose.onNodeWithText(copy.deleteDetail).assertIsDisplayed()
                node("confirm-delete").assertTextEquals(copy.delete).assertIsEnabled()
                compose.onNodeWithText(copy.cancel).assertIsDisplayed().performClick()
                node("confirm-delete").assertDoesNotExist()

                // Open the existing exact due date in the real Material picker.
                // Culture-specific full day semantics, not a fake month label.
                scroll("kanban-card-pending-locale-pending")
                node("task-menu-locale-pending").performClick()
                node("edit-locale-pending").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("draft").fetchSemanticsNodes().isNotEmpty() }
                assertEquals(literal, node("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                target(node("save").performScrollTo().assertTextEquals(copy.saveEdit), density)
                node("date").performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("calendar-picker").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(copy.chooseDate).assertIsDisplayed()
                val dayDescription = checkNotNull(DatePickerDefaults.dateFormatter().formatDate(
                    TaskDatePolicy.pickerDayMillis(dueDay), displayLocale, forContentDescription = true))
                val inPicker = hasAnyAncestor(hasTestTag("calendar-picker"))
                val selectedDay = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and hasClickAction() and inPicker
                // The picker has its own Android dialog/Compose root. Wait for
                // the actual selected cell and settled geometry, not just the
                // parent calendar tag while the dialog is being laid out.
                var previousSelected: Rect? = null
                try {
                    compose.waitUntil(20_000) {
                        try {
                            val nodes = compose.onAllNodes(selectedDay).fetchSemanticsNodes()
                            if (nodes.size != 1) { previousSelected = null; false }
                            else {
                                val current = compose.onNode(selectedDay).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                                val stable = previousSelected == current
                                previousSelected = current
                                stable
                            }
                        } catch (_: AssertionError) { previousSelected = null; false }
                    }
                } finally {
                    // No real-user data: archive actual picker semantic tree
                    // and pixels even if the strict localized assertion fails.
                    val picker = node("calendar-picker")
                    val diagnostic = buildString {
                        appendLine("Requested: ${copy.languageTag}; expected effective: ${displayLocale.toLanguageTag()}")
                        appendLine("Expected selected civil day: $dueDay; full description: $dayDescription")
                        for (unmerged in listOf(false, true)) {
                            appendLine("unmerged=$unmerged")
                            for (child in compose.onAllNodes(inPicker, useUnmergedTree = unmerged).fetchSemanticsNodes()) {
                                appendLine("${child.boundsInRoot}: ${child.config}")
                            }
                        }
                    }
                    File(evidence(), "locale-picker-${copy.tag}-semantics.txt").writeText(diagnostic)
                    capture("locale-picker-${copy.tag}.png", picker)
                }
                val selectedCell = (hasText(dayDescription, substring = true) or hasContentDescription(dayDescription, substring = true)) and
                    hasClickAction() and inPicker
                compose.onAllNodes(selectedDay).assertCountEquals(1)
                compose.onAllNodes(selectedCell).assertCountEquals(1)
                compose.onNode(selectedCell).assertIsSelected().assertIsDisplayed()
                target(node("date-next").assertTextEquals(copy.chooseTime), density)
                target(node("cancel-date-picker").assertTextEquals(copy.cancel), density)
                node("cancel-date-picker").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("calendar-picker").fetchSemanticsNodes().isEmpty() }
                assertEquals(literal, node("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                node("cancel-editor").performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() }

                // An invalid empty draft goes through the actual validation
                // route without any repository mutation, in each language.
                node("add-task").assertIsEnabled().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("save").fetchSemanticsNodes().isNotEmpty() }
                target(node("save").performScrollTo().assertTextEquals(copy.add).assertIsEnabled(), density)
                node("save").performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-error").fetchSemanticsNodes().isNotEmpty() }
                node("editor-error").performScrollTo().assertTextEquals(copy.invalid).assertIsDisplayed()
                node("cancel-editor").performScrollTo().assertIsDisplayed().performClick()
                compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() }
                scroll("kanban-card-completed-locale-completed")
                compose.onNodeWithText(literalDone).assertIsDisplayed()
                compose.runOnIdle {
                    assertEquals(owner.uid, vm.state.value.uid)
                    assertEquals(lease, vm.state.value.sessionLease)
                    assertEquals(accepted, vm.state.value.tasks)
                    assertEquals(records, rows.records)
                    assertEquals(0, rows.writes)
                }
            }
            File(evidence(), "locale-contract.json").writeText(
                """{"languages":["es","en","fr"],"unsupportedRequested":"de-DE","unsupportedFallsBackToSpanish":true,"compactWidthDp":320,"fontScale":1.5,"translatedDateAndRelativeLabels":true,"nativePickerDayAndAccessibilityLocalized":true,"localizedValidationNoWrite":true,"nativeAccessible48DpTargets":true,"literalTaskAndHistoryPreserved":true,"sameOwnerAndLease":true,"destructiveDialogCanceledInAllLanguages":true,"writes":0}""")
        } finally {
            compose.runOnUiThread { store.clear() }
            TaskThemePreferences.write(context, original)
        }
    }
}
