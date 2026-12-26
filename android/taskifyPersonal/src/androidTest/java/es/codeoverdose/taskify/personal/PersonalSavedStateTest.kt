package es.codeoverdose.taskify.personal

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Actual Compose save/restore: an identical account/lease in a fresh model is not
 * sufficient to restore a prior editor. Same retained model still restores rotation. */
class PersonalSavedStateTest {
    @get:Rule val compose = createComposeRule()

    private val identity = ClientIdentity("synthetic-restoration-owner", PERSONAL_GOOGLE_KEY, 1)

    private class FixedSession(private val identity: ClientIdentity) : ClientSession {
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            changed(identity)
            return ClientSubscription {}
        }
        override suspend fun login(key: String): ClientIdentity = error("Only an established fixture lease")
        override fun signOut(expected: ClientIdentity) = Unit
        override fun authStatus() = ClientAuthStatus(ClientAuthPhase.SIGNED_IN)
    }

    private class FixedRows(private val owner: String) : ClientTaskRepository {
        private val row = TaskRecord("restoration-row", "Tarea sintética original", false, owner, 1.0, TaskInstant(1, 0), null)
        override fun hasRecovery(ticket: SessionTicket) = false
        override fun recover(ticket: SessionTicket) = false
        override suspend fun list(ticket: SessionTicket) = listOf(row)
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = error("No writes")
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { error("No writes") }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) { error("No writes") }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { error("No writes") }
        override suspend fun delete(ticket: SessionTicket, id: String) { error("No writes") }
    }

    private fun makeModel(store: ViewModelStore): TaskifyViewModel = ViewModelProvider.create(store, viewModelFactory {
        initializer {
            TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = {
                ClientBackend(FixedSession(identity), FixedRows(identity.uid))
            }) { error("No cold connection") }
        }
    })[TaskifyViewModel::class]

    @Test fun coldModelWithIdenticalUidAndLeaseCannotConsumeSavedEditor() {
        val firstStore = ViewModelStore()
        val nextStore = ViewModelStore()
        lateinit var first: TaskifyViewModel
        lateinit var next: TaskifyViewModel
        compose.runOnIdle {
            first = makeModel(firstStore)
            next = makeModel(nextStore)
        }
        var chosen = first // Deliberately not observable: switch only on forced restoration.
        val restoration = StateRestorationTester(compose)
        try {
            restoration.setContent { TaskifyApp(chosen) }
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                assertEquals(first.state.value.uid, next.state.value.uid)
                assertEquals(first.state.value.sessionLease, next.state.value.sessionLease)
            }
            compose.onNodeWithTag("add-task").performClick()
            compose.onNodeWithTag("draft").performTextInput("Borrador sintético anterior")
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("draft").assertTextContains("Borrador sintético anterior")
            compose.runOnIdle { chosen = next }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("editor-sheet").assertDoesNotExist()
            compose.onNodeWithTag("draft").assertDoesNotExist()
            compose.onNodeWithTag("task-restoration-row").assertIsDisplayed()
            compose.onNodeWithTag("add-task").performClick()
            compose.onNodeWithTag("draft").assertExists()
            compose.onNodeWithText("Borrador sintético anterior").assertDoesNotExist()
        } finally {
            compose.runOnIdle { firstStore.clear(); nextStore.clear() }
        }
    }
}
