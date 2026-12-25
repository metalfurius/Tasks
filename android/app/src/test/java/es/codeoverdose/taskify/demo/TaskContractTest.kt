package es.codeoverdose.taskify.demo

import java.io.File
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskContractTest {
    private fun fixture() = JSONObject(File(requireNotNull(System.getProperty("taskify.fixtures"))).readText())
    private fun tasks(): List<TaskRecord> = fixture().getJSONArray("tasks").let { array ->
        (0 until array.length()).map { TaskCodec.decodeTask(array.getJSONObject(it)) }
    }
    @Test fun fixtureRoundTripsWithoutLosingDatesIdentityOrText() {
        val owned = TaskOperations.owned(tasks(), DEMO_OWNER)
        assertEquals(7, owned.size)
        assertEquals(owned, TaskCodec.decode(TaskCodec.encode(owned), DEMO_OWNER))
        assertEquals(123456789, owned.first().timestamp.nanoseconds)
        assertEquals("<b>Texto literal</b>", owned.last().text)
        assertEquals("2027-01-01", owned.last().dueDate!!.localDate(ZoneId.of("Europe/Madrid")).toString())
        assertEquals("2026-12-31", owned.last().dueDate!!.localDate(ZoneId.of("UTC")).toString())
        assertEquals(owned.size, owned.map { it.id }.distinct().size)
    }
    @Test fun completionPreservesIdentityDatesAndOtherRecords() {
        val before = TaskOperations.owned(tasks(), DEMO_OWNER)
        val after = TaskOperations.setCompleted(before, DEMO_OWNER, "fixture-7", true)
        val updated = after.single { it.id == "fixture-7" }
        val original = before.single { it.id == "fixture-7" }
        assertTrue(updated.completed)
        assertEquals(original.copy(completed = true, order = 1999.0), updated)
        assertEquals(before.filterNot { it.id == updated.id }, after.filterNot { it.id == updated.id })
        assertEquals(after, TaskOperations.setCompleted(after, DEMO_OWNER, updated.id, true))
        assertFalse(TaskOperations.setCompleted(after, DEMO_OWNER, updated.id, false).single { it.id == updated.id }.completed)
    }
    @Test fun ownerMismatchDuplicatesAndMalformedFieldsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { TaskCodec.decode(TaskCodec.encode(tasks()), DEMO_OWNER) }
        val owned = TaskOperations.owned(tasks(), DEMO_OWNER)
        assertThrows(IllegalArgumentException::class.java) { TaskCodec.decode(TaskCodec.encode(owned + owned.first()), DEMO_OWNER) }
        val badBoolean = TaskCodec.encodeTask(owned.first()).put("completed", "true")
        assertThrows(IllegalStateException::class.java) { TaskCodec.decodeTask(badBoolean) }
        val badNanos = TaskCodec.encodeTask(owned.first()).put("timestamp", JSONObject().put("seconds", 10).put("nanoseconds", 1000000000))
        assertThrows(IllegalArgumentException::class.java) { TaskCodec.decodeTask(badNanos) }
        val badOwner = TaskCodec.encodeTask(owned.first()).put("userId", "")
        assertThrows(IllegalArgumentException::class.java) { TaskCodec.decodeTask(badOwner) }
        assertThrows(IllegalArgumentException::class.java) { TaskOperations.add(owned, DEMO_OWNER, "new", "ab", TaskInstant(10, 0)) }
        assertThrows(IllegalArgumentException::class.java) { TaskOperations.add(owned, DEMO_OWNER, owned.first().id, "Valid", TaskInstant(10, 0)) }
    }
}
