package es.codeoverdose.taskify.emulator

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import es.codeoverdose.taskify.demo.TaskOperations
import es.codeoverdose.taskify.demo.TaskRecord
import es.codeoverdose.taskify.firebase.FirebaseTaskProjection
import es.codeoverdose.taskify.firebase.confirmed
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual EmulatorActivity and local Firebase SDK only, with an isolated synthetic
 * E account. No shared A/B/C/D fixtures or deployed rules are changed. */
class FirebaseKanbanJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val targetId = "kanban-e-move"
    private val pendingId = "kanban-e-pending"
    private val doneId = "kanban-e-done"
    private val targetText = "Kanban E mover A+B <b>literal</b>"
    private val pendingText = "Kanban E restante"
    private val doneText = "Kanban E terminada A+B"
    private val stamp = Timestamp(1_798_196_400L, 123_456_000)
    private val due = Timestamp(1_799_999_900L, 654_321_000)

    private suspend fun owned(db: FirebaseFirestore, collection: String, uid: String): List<DocumentSnapshot> =
        db.collection(collection).whereEqualTo("userId", uid).get(Source.SERVER).confirmed().also {
            assertFalse(it.metadata.isFromCache)
            assertFalse(it.metadata.hasPendingWrites())
        }.documents

    private fun fields(uid: String, text: String, completed: Boolean, order: Double, dueDate: Timestamp?): Map<String, Any?> =
        mapOf("userId" to uid, "text" to text, "completed" to completed, "order" to order,
            "timestamp" to stamp, "dueDate" to dueDate, "priority" to "none")

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(20_000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
    private fun ready() = compose.waitUntil(20_000) {
        compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun scroll(matcher: SemanticsMatcher) = compose.onNodeWithTag("firebase-list").performScrollToNode(matcher)
    private fun click(tag: String, inList: Boolean = false) {
        if (inList || compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) scroll(hasTestTag(tag))
        waitFor(hasTestTag(tag) and isEnabled())
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }
    private fun view(tag: String) {
        click("view-mode"); click(tag)
    }

    private fun imeHidden(scenario: ActivityScenario<EmulatorActivity>): Boolean {
        var hidden = false
        scenario.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            hidden = insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom == 0
        }
        return hidden
    }

    /** Check actual full, stable geometry inside the real visible list and
     * outside the dock. The physical touch never uses a semantic checkbox
     * activation or a repeated tap to hide a failed first mutation. */
    private fun settled(scenario: ActivityScenario<EmulatorActivity>, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        fun geometry(): Pair<Rect, Rect>? {
            if (!imeHidden(scenario)) return null
            val viewport = compose.onNodeWithTag("firebase-list").fetchSemanticsNode().boundsInRoot
            val node = compose.onNode(matcher).assertIsDisplayed().fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val dock = compose.onAllNodesWithTag("gravity-dock").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
            return if (bounds.height >= node.size.height - 1f && bounds.width >= node.size.width - 1f &&
                bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f &&
                (dock == null || bounds.bottom <= dock.top || bounds.top >= dock.bottom)) viewport to bounds else null
        }
        var previous: Pair<Rect, Rect>? = null
        compose.waitUntil(20_000) {
            try {
                scroll(matcher)
                compose.waitForIdle()
                val current = geometry()
                val stable = current != null && current == previous
                previous = current
                stable
            } catch (_: AssertionError) { previous = null; false }
        }
        compose.waitForIdle()
        assertNotNull(previous)
        assertEquals(previous, geometry())
        return compose.onNode(matcher).assertIsDisplayed()
    }

    private fun card(scenario: ActivityScenario<EmulatorActivity>, lane: String, id: String) {
        settled(scenario, hasTestTag("kanban-card-$lane-$id"))
        compose.onAllNodesWithTag("task-$id").assertCountEquals(1)
        compose.onAllNodesWithTag("kanban-card-${if (lane == "pending") "completed" else "pending"}-$id").assertCountEquals(0)
    }

    private fun count(scenario: ActivityScenario<EmulatorActivity>, lane: String, expected: Int) {
        settled(scenario, hasTestTag("kanban-count-$lane")).assertTextEquals(expected.toString())
    }

    private fun submitSearch(scenario: ActivityScenario<EmulatorActivity>, query: String) {
        if (compose.onAllNodesWithTag("search").fetchSemanticsNodes().isEmpty()) click("toggle-search")
        scroll(hasTestTag("search"))
        compose.onNodeWithTag("search").performTextClearance()
        compose.onNodeWithTag("search").performTextInput(query)
        compose.onNodeWithTag("search").performImeAction()
        compose.waitUntil(20_000) { imeHidden(scenario) }
        scroll(hasTestTag("search"))
        assertEquals(query, compose.onNodeWithTag("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    private fun tapMovement(scenario: ActivityScenario<EmulatorActivity>, label: String) {
        val checkbox = settled(scenario, hasContentDescription(label)).assertIsEnabled()
        checkbox.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        checkbox.performTouchInput { click(center) }
    }

    private fun expectedData(initial: Map<String, Map<String, Any>?>, expected: List<TaskRecord>): Map<String, Map<String, Any>?> =
        initial.mapValues { (id, raw) ->
            val row = expected.single { it.id == id }
            checkNotNull(raw) + mapOf("completed" to row.completed, "order" to row.order)
        }

    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            val dir = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(dir, name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun actualBoardMovesAndReopensOnlyTheConfirmedOwnerTask(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.session.current()?.let(clients.session::signOut)
        val identity = clients.session.login("E")
        assertEquals("E", identity.loginKey)
        val uid = identity.uid
        val db = clients.db
        try {
            assertTrue(owned(db, "tasks", uid).isEmpty())
            assertTrue(owned(db, "history", uid).isEmpty())
            // Exact documented local-rule fields only (no privileged extension seed).
            db.batch().apply {
                set(db.collection("tasks").document(targetId), fields(uid, targetText, false, 10.0, due))
                set(db.collection("tasks").document(pendingId), fields(uid, pendingText, false, 20.0, null))
                set(db.collection("tasks").document(doneId), fields(uid, doneText, true, 30.0, null))
            }.commit().confirmed()
            val seeded = owned(db, "tasks", uid)
            assertEquals(setOf(targetId, pendingId, doneId), seeded.map { it.id }.toSet())
            val original = seeded.associate { it.id to it.data }
            val originalRecords = TaskOperations.owned(seeded.map { FirebaseTaskProjection.read(it, uid) }, uid)
            assertEquals(stamp, seeded.single { it.id == targetId }.getTimestamp("timestamp"))
            assertEquals(due, seeded.single { it.id == targetId }.getTimestamp("dueDate"))
            assertTrue(owned(db, "history", uid).isEmpty())
            try {
                db.collection("tasks").document("fixture-2").get(Source.SERVER).confirmed()
                fail("Foreign A task read succeeded under isolated E identity")
            } catch (denied: FirebaseFirestoreException) {
                assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }

            ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
                ready()
                assertEquals(uid, clients.session.current()?.uid)
                assertEquals("E", clients.session.current()?.loginKey)
                view("view-kanban")
                settled(scenario, hasTestTag("kanban-title"))
                compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
                count(scenario, "pending", 2); count(scenario, "completed", 1)
                card(scenario, "pending", targetId); card(scenario, "pending", pendingId); card(scenario, "completed", doneId)
                // Dock navigation changes focus, not data; both lanes remain present.
                click("completed")
                card(scenario, "completed", doneId); card(scenario, "pending", targetId)
                click("pending")
                view("view-list")
                settled(scenario, hasTestTag("task-$targetId"))
                compose.onNodeWithTag("kanban-title").assertDoesNotExist()
                view("view-kanban")
                submitSearch(scenario, "  a+b  ")
                count(scenario, "pending", 1); count(scenario, "completed", 1)
                card(scenario, "pending", targetId); card(scenario, "completed", doneId)
                compose.onNodeWithTag("task-$pendingId").assertDoesNotExist()
                click("clear-search", inList = true)
                compose.waitUntil(20_000) { imeHidden(scenario) }
                count(scenario, "pending", 2); count(scenario, "completed", 1)
                assertEquals(original, owned(db, "tasks", uid).associate { it.id to it.data })
                assertTrue(owned(db, "history", uid).isEmpty())

                // One physical click. Both fresh UI projection and authoritative SDK
                // readback must agree before advancing the journey.
                card(scenario, "pending", targetId)
                tapMovement(scenario, "Completar: $targetText")
                card(scenario, "completed", targetId)
                ready()
                count(scenario, "pending", 1); count(scenario, "completed", 2)
                card(scenario, "completed", targetId)
                val expectedCompleted = TaskOperations.setCompleted(originalRecords, uid, targetId, true)
                val afterCompleted = owned(db, "tasks", uid)
                assertEquals(expectedCompleted, TaskOperations.owned(afterCompleted.map { FirebaseTaskProjection.read(it, uid) }, uid))
                assertEquals(expectedData(original, expectedCompleted), afterCompleted.associate { it.id to it.data })
                assertEquals(29.0, afterCompleted.single { it.id == targetId }.getDouble("order")!!, 0.0)
                val historyCompleted = owned(db, "history", uid)
                val completedReceipt = historyCompleted.single()
                assertEquals("Task completed", completedReceipt.getString("action"))
                assertEquals(targetText, completedReceipt.getString("taskText"))
                assertEquals(uid, completedReceipt.getString("userId"))
                assertNotNull(completedReceipt.getTimestamp("timestamp"))

                // Reopen from the actual completed lane via another physical click.
                click("completed")
                card(scenario, "completed", targetId)
                tapMovement(scenario, "Volver a pendiente: $targetText")
                card(scenario, "pending", targetId)
                ready()
                count(scenario, "pending", 2); count(scenario, "completed", 1)
                card(scenario, "pending", targetId)
                val expectedReopened = TaskOperations.setCompleted(expectedCompleted, uid, targetId, false)
                val afterReopened = owned(db, "tasks", uid)
                assertEquals(expectedReopened, TaskOperations.owned(afterReopened.map { FirebaseTaskProjection.read(it, uid) }, uid))
                assertEquals(expectedData(original, expectedReopened), afterReopened.associate { it.id to it.data })
                assertEquals(19.0, afterReopened.single { it.id == targetId }.getDouble("order")!!, 0.0)
                val historyReopened = owned(db, "history", uid)
                assertEquals(2, historyReopened.size)
                assertEquals(completedReceipt.data, historyReopened.single { it.id == completedReceipt.id }.data)
                val reopenedReceipt = historyReopened.single { it.id != completedReceipt.id }
                assertEquals("Task marked incomplete", reopenedReceipt.getString("action"))
                assertEquals(targetText, reopenedReceipt.getString("taskText"))
                assertEquals(uid, reopenedReceipt.getString("userId"))
                assertNotNull(reopenedReceipt.getTimestamp("timestamp"))

                click("pending")
                card(scenario, "pending", targetId)
                capture("firebase-kanban.png")
                val dir = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
                File(dir, "firebase-kanban-contract.json").writeText(JSONObject()
                    .put("actualSdkOwner", "E")
                    .put("foreignReadDenied", true)
                    .put("actualBoardBothLanes", true)
                    .put("literalSearchBothLanes", true)
                    .put("navigationWritesZero", true)
                    .put("physicalCompleteAndReopen", true)
                    .put("exactServerProjection", true)
                    .put("canonicalCompletionOrder", true)
                    .put("unchangedTaskFields", true)
                    .put("historyExactlyTwo", true)
                    .put("productionData", false).toString())
            }
        } finally {
            // E remains isolated for the independent Web SDK oracle; never
            // delete append-only history or alter another synthetic owner.
            clients.session.current()?.let(clients.session::signOut)
        }
    }
}
